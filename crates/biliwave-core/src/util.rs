//! 跨模块内部工具：Python 对齐的 URL 编码/舍入/HTML 反转义与 JSON 宽松解析。

use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use serde_json::Value;
use sha2::{Digest, Sha256};
use uuid::Uuid;

use crate::error::CoreError;

/// 按 Python `urllib.parse.quote` / `quote_plus` 规则做 UTF-8 百分号编码。
///
/// - 永远保留 RFC 3986 unreserved 字符：`A-Z a-z 0-9 _ . - ~`；
/// - `safe_slash` 为真时额外保留 `/`（对应 `quote` 默认 `safe='/'`）；
/// - `space_as_plus` 为真时空格编码为 `+`（对应 `quote_plus`/`urlencode`）。
pub(crate) fn python_percent_encode(input: &str, safe_slash: bool, space_as_plus: bool) -> String {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    let mut out = String::with_capacity(input.len());
    for byte in input.as_bytes() {
        let b = *byte;
        let unreserved = b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-' | b'~');
        if unreserved || (safe_slash && b == b'/') {
            out.push(b as char);
        } else if b == b' ' && space_as_plus {
            out.push('+');
        } else {
            out.push('%');
            out.push(HEX[(b >> 4) as usize] as char);
            out.push(HEX[(b & 0x0f) as usize] as char);
        }
    }
    out
}

/// RFC 3986 查询参数编码：保留 `A-Za-z0-9-_.~`，空格编码为 `%20`（用于 B 站 WBI 签名与请求 URL）。
pub(crate) fn rfc3986_query_encode(input: &str) -> String {
    python_percent_encode(input, false, false)
}

/// 兼容 `urllib.parse.quote(s)`（默认 `safe='/'`，空格编码为 `%20`）。
pub(crate) fn python_quote(input: &str) -> String {
    python_percent_encode(input, true, false)
}

/// 兼容 `urllib.parse.quote_plus(s)`（空格编码为 `+`）。
#[cfg(test)]
pub(crate) fn python_quote_plus(input: &str) -> String {
    python_percent_encode(input, false, true)
}

/// 计算输入字节的小写十六进制 MD5 摘要。
pub(crate) fn md5_hex(input: &[u8]) -> String {
    format!("{:x}", md5::compute(input))
}

/// 按 RFC 2104 计算 HMAC-SHA256 并返回 64 位小写十六进制字符串。
pub fn hmac_sha256_hex(key: &[u8], message: &[u8]) -> String {
    const BLOCK_SIZE: usize = 64;
    let mut key_block = [0u8; BLOCK_SIZE];
    if key.len() > BLOCK_SIZE {
        let digest = Sha256::digest(key);
        key_block[..digest.len()].copy_from_slice(&digest);
    } else {
        key_block[..key.len()].copy_from_slice(key);
    }

    let mut ipad = [0x36u8; BLOCK_SIZE];
    let mut opad = [0x5cu8; BLOCK_SIZE];
    for i in 0..BLOCK_SIZE {
        ipad[i] ^= key_block[i];
        opad[i] ^= key_block[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(message);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let digest = outer.finalize();

    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(64);
    for byte in digest {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

/// Python `round(x)`：四舍六入五成双（银行家舍入）到最近整数。
pub(crate) fn python_round_int(value: f64) -> i64 {
    if !value.is_finite() {
        return 0;
    }
    let floor = value.floor();
    let diff = value - floor;
    let result = if diff > 0.5 {
        floor + 1.0
    } else if diff < 0.5 || (floor as i64) % 2 == 0 {
        floor
    } else {
        floor + 1.0
    };
    result as i64
}

/// Python `round(x, digits)`：四舍六入五成双到指定小数位。
pub(crate) fn python_round_to(value: f64, digits: i32) -> f64 {
    if !value.is_finite() {
        return value;
    }
    let factor = 10f64.powi(digits);
    let scaled = value * factor;
    let floor = scaled.floor();
    let diff = scaled - floor;
    let rounded = if diff > 0.5 {
        floor + 1.0
    } else if diff < 0.5 || (floor as i64) % 2 == 0 {
        floor
    } else {
        floor + 1.0
    };
    rounded / factor
}

/// Python 真值语义（用于对齐 `if value:` / `bool(value)`）。
pub(crate) fn json_truthy(value: &Value) -> bool {
    match value {
        Value::Null => false,
        Value::Bool(flag) => *flag,
        Value::Number(number) => number.as_f64().map(|v| v != 0.0).unwrap_or(false),
        Value::String(text) => !text.is_empty(),
        Value::Array(items) => !items.is_empty(),
        Value::Object(map) => !map.is_empty(),
    }
}

/// 按 JSON 路径逐层取值，缺失或类型不符时返回 `None`。
pub(crate) fn json_get<'a>(value: &'a Value, path: &[&str]) -> Option<&'a Value> {
    let mut current = value;
    for key in path {
        current = current.get(*key)?;
    }
    Some(current)
}

/// Python `int(value)` 宽松解析：整数、浮点截断、数字字符串与布尔值。
pub(crate) fn json_to_i64(value: Option<&Value>) -> i64 {
    match value {
        None | Some(Value::Null) => 0,
        Some(Value::Bool(flag)) => i64::from(*flag),
        Some(Value::Number(number)) => {
            if let Some(v) = number.as_i64() {
                v
            } else if let Some(v) = number.as_u64() {
                i64::try_from(v).unwrap_or(i64::MAX)
            } else {
                number.as_f64().map(|v| v.trunc() as i64).unwrap_or(0)
            }
        }
        Some(Value::String(text)) => text.trim().parse::<i64>().unwrap_or(0),
        Some(_) => 0,
    }
}

/// Python `float(value)` 宽松解析。
pub(crate) fn json_to_f64(value: Option<&Value>) -> f64 {
    match value {
        None | Some(Value::Null) => 0.0,
        Some(Value::Bool(flag)) => {
            if *flag {
                1.0
            } else {
                0.0
            }
        }
        Some(Value::Number(number)) => number.as_f64().unwrap_or(0.0),
        Some(Value::String(text)) => text.trim().parse::<f64>().unwrap_or(0.0),
        Some(_) => 0.0,
    }
}

/// Python `str(value)` 近似：字符串原样、数字转文本、null/缺失为空串。
pub(crate) fn json_to_string(value: Option<&Value>) -> String {
    match value {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(text)) => text.clone(),
        Some(Value::Bool(flag)) => flag.to_string(),
        Some(Value::Number(number)) => number.to_string(),
        Some(other) => other.to_string(),
    }
}

/// HTML 实体反转义（对齐 `html.unescape` 常用命名与数字实体）。
pub(crate) fn html_unescape(input: &str) -> String {
    if !input.contains('&') {
        return input.to_string();
    }
    let mut out = String::with_capacity(input.len());
    let bytes = input.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some(semi_rel) = input[i..].find(';') {
                let semi = i + semi_rel;
                let entity = &input[i + 1..semi];
                if let Some(decoded) = decode_entity(entity) {
                    out.push(decoded);
                    i = semi + 1;
                    continue;
                }
            }
        }
        let ch = input[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn decode_entity(entity: &str) -> Option<char> {
    match entity {
        "amp" => Some('&'),
        "lt" => Some('<'),
        "gt" => Some('>'),
        "quot" => Some('"'),
        "apos" => Some('\''),
        "nbsp" => Some('\u{00a0}'),
        _ => {
            let numeric = entity.strip_prefix('#')?;
            let code = if let Some(hex) = numeric
                .strip_prefix('x')
                .or_else(|| numeric.strip_prefix('X'))
            {
                u32::from_str_radix(hex, 16).ok()?
            } else {
                numeric.parse::<u32>().ok()?
            };
            char::from_u32(code)
        }
    }
}

/// 将字符串中连续空白压缩为单个空格并去除首尾空白（对齐 `re.sub(r"\s+", " ", s).strip()`）。
pub(crate) fn collapse_whitespace(input: &str) -> String {
    input
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// 去除字符串中所有空白字符（对齐 `re.sub(r"\s+", "", s)`）。
pub(crate) fn strip_all_whitespace(input: &str) -> String {
    input.chars().filter(|ch| !ch.is_whitespace()).collect()
}

/// 生成与目标文件同目录、进程+UUID 唯一的临时文件路径，避免并发写互相覆盖。
fn unique_temp_path(path: &Path) -> PathBuf {
    let file_name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("file");
    let temp_name = format!(
        ".{file_name}.{}.{}.tmp",
        std::process::id(),
        Uuid::new_v4().simple()
    );
    match path.parent() {
        Some(parent) if !parent.as_os_str().is_empty() => parent.join(temp_name),
        _ => PathBuf::from(temp_name),
    }
}

/// 跨平台原子文件替换。
///
/// Windows 下直接调用 Win32 `MoveFileExW(MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)`，
/// 消除「先删目标再重命名」的非原子丢失窗口，并对瞬态 `ERROR_SHARING_VIOLATION` / `ERROR_ACCESS_DENIED`
/// 执行 3 次 25ms 重试（`CD-16(f)`）；非 Windows 平台使用 `fs::rename`。
#[cfg(windows)]
#[allow(unsafe_code)]
pub fn replace_file_atomic(tmp: &Path, dst: &Path) -> io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use std::time::Duration;
    use windows_sys::Win32::Storage::FileSystem::{
        MoveFileExW, MOVEFILE_REPLACE_EXISTING, MOVEFILE_WRITE_THROUGH,
    };

    const ERROR_ACCESS_DENIED: i32 = 5;
    const ERROR_SHARING_VIOLATION: i32 = 32;
    const MAX_RETRIES: usize = 3;

    let src_w: Vec<u16> = tmp
        .as_os_str()
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let dst_w: Vec<u16> = dst
        .as_os_str()
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();

    for attempt in 0..=MAX_RETRIES {
        // SAFETY: `src_w` 与 `dst_w` 均为以 NUL 结尾的有效 UTF-16 缓冲区，
        // 并在整个 `MoveFileExW` 调用期间保持存活。
        let ok = unsafe {
            MoveFileExW(
                src_w.as_ptr(),
                dst_w.as_ptr(),
                MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH,
            )
        };
        if ok != 0 {
            return Ok(());
        }
        let err = io::Error::last_os_error();
        let retryable = matches!(
            err.raw_os_error(),
            Some(ERROR_SHARING_VIOLATION | ERROR_ACCESS_DENIED)
        );
        if retryable && attempt < MAX_RETRIES {
            std::thread::sleep(Duration::from_millis(25));
            continue;
        }
        return Err(err);
    }
    unreachable!("loop always returns")
}

#[cfg(not(windows))]
pub fn replace_file_atomic(tmp: &Path, dst: &Path) -> io::Result<()> {
    fs::rename(tmp, dst)
}

/// 原子写入字节到目标文件：先写入同目录唯一临时文件并 `sync_all`，关闭句柄后原子替换目标。
pub fn write_file_atomic(path: &Path, bytes: &[u8]) -> Result<(), CoreError> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent).map_err(|err| CoreError::io(parent, err))?;
        }
    }
    let tmp_path = unique_temp_path(path);

    let write_result = (|| -> io::Result<()> {
        let mut file = fs::File::create(&tmp_path)?;
        file.write_all(bytes)?;
        file.flush()?;
        file.sync_all()?;
        Ok(())
    })();
    if let Err(err) = write_result {
        let _ = fs::remove_file(&tmp_path);
        return Err(CoreError::io(&tmp_path, err));
    }

    if let Err(err) = replace_file_atomic(&tmp_path, path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(CoreError::io(path, err));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn percent_encoding_matches_python_rules() {
        assert_eq!(python_percent_encode("hello world", false, true), "hello+world");
        assert_eq!(rfc3986_query_encode("hello world/a~b-c_d.e"), "hello%20world%2Fa~b-c_d.e");
        assert_eq!(python_quote("a/b c"), "a/b%20c");
        assert_eq!(python_quote_plus("a/b c"), "a%2Fb+c");
        assert_eq!(python_quote("测试"), "%E6%B5%8B%E8%AF%95");
        assert_eq!(python_quote("A_Z-.~"), "A_Z-.~");
    }

    #[test]
    fn md5_and_python_rounding_helpers() {
        assert_eq!(md5_hex(b"abc"), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(python_round_int(192.5), 192);
        assert_eq!(python_round_int(193.5), 194);
        assert_eq!(python_round_int(193.4), 193);
        assert_eq!(python_round_to(2.345, 3), 2.345);
        assert_eq!(python_round_to(1.25, 1), 1.2);
    }

    #[test]
    fn html_unescape_handles_named_and_numeric_entities() {
        assert_eq!(html_unescape("A &amp; B"), "A & B");
        assert_eq!(html_unescape("&lt;b&gt;&quot;x&#39;"), "<b>\"x'");
        assert_eq!(html_unescape("&#20320;&#x597d;"), "你好");
        assert_eq!(html_unescape("no entities"), "no entities");
    }

    #[test]
    fn json_helpers_follow_python_truthiness_and_conversions() {
        assert!(json_truthy(&Value::from(1)));
        assert!(!json_truthy(&Value::from(0)));
        assert!(!json_truthy(&Value::from("")));
        assert!(json_truthy(&Value::from("x")));
        assert_eq!(json_to_i64(Some(&Value::from(95.9))), 95);
        assert_eq!(json_to_i64(Some(&Value::from(" 42 "))), 42);
        assert_eq!(json_to_i64(Some(&Value::Null)), 0);
        assert_eq!(json_to_f64(Some(&Value::from("1.5"))), 1.5);
        assert_eq!(collapse_whitespace("  a \t b  "), "a b");
        assert_eq!(strip_all_whitespace(" a\tb\n"), "ab");
    }

    #[test]
    fn hmac_sha256_matches_rfc4231_test_vector() {
        // RFC 4231 Test Case 2: Key = "Jefe", Data = "what do ya want for nothing?"
        assert_eq!(
            hmac_sha256_hex(b"Jefe", b"what do ya want for nothing?"),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        );
    }
}

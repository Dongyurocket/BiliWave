//! B 站 WBI 签名：混入密钥推导、参数签名与进程内密钥缓存。
//!
//! 按 B 站 Web 端 WBI 签名规范使用 RFC 3986 `%20` 编码（保留 `A-Za-z0-9-_.~`），
//! 确保签名查询串与实际发送的 URL 查询串完全一致。

use std::fmt;
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::error::CoreError;
use crate::util::{md5_hex, rfc3986_query_encode};

/// WBI 混入密钥置换表（64 项，顺序与基线完全一致）。
pub const WBI_MIXIN_KEY_ENC_TAB: [usize; 64] = [
    46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49, 33, 9, 42, 19,
    29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
    22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
];

/// WBI 密钥缓存默认有效期：1800 秒（30 分钟）。
pub const WBI_KEY_TTL: Duration = Duration::from_secs(1800);

/// 从 `img_url` 与 `sub_url` 推导 32 位 WBI mixin key。
///
/// 与基线一致：分别截取 URL 最后一段的文件名主干（去掉查询串/扩展名之外的
/// `/` 前缀后取第一个 `.` 之前的部分），拼接后按 [`WBI_MIXIN_KEY_ENC_TAB`] 重排取前 32 位。
pub fn derive_mixin_key(img_url: &str, sub_url: &str) -> Result<String, CoreError> {
    let img_key = url_file_stem(img_url)?;
    let sub_key = url_file_stem(sub_url)?;
    let raw = format!("{img_key}{sub_key}");
    let chars: Vec<char> = raw.chars().collect();
    if chars.len() < 64 {
        return Err(CoreError::parse(format!(
            "WBI 密钥原文长度不足：期望至少 64 位，实际 {} 位",
            chars.len()
        )));
    }
    let mut out = String::with_capacity(32);
    for index in WBI_MIXIN_KEY_ENC_TAB {
        out.push(chars[index]);
        if out.chars().count() == 32 {
            break;
        }
    }
    Ok(out)
}

fn url_file_stem(url: &str) -> Result<String, CoreError> {
    let without_fragment = url.split('#').next().unwrap_or(url);
    let without_query = without_fragment
        .split('?')
        .next()
        .unwrap_or(without_fragment);
    let last_segment = without_query.rsplit('/').next().unwrap_or(without_query);
    let stem = last_segment.split('.').next().unwrap_or(last_segment);
    if stem.is_empty() {
        return Err(CoreError::parse("WBI 密钥 URL 缺少有效文件名".to_string()));
    }
    Ok(stem.to_string())
}

/// 在指定 `wts` 时间戳下签名 WBI 参数（确定性版本，便于测试与复现）。
///
/// 流程：
/// 1. 过滤值中的 `!'()*` 字符；
/// 2. 写入 `wts`（覆盖入参中的同名键）；
/// 3. 按 key 排序后使用 RFC 3986 百分号编码（保留 `A-Za-z0-9-_.~`，空格编码为 `%20`）并用 `&` 拼接；
/// 4. 对 `qs + mixin_key` 计算 MD5，追加 `&w_rid=<hex>`。
pub fn sign_wbi_params_at(params: &[(String, String)], mixin_key: &str, wts: i64) -> String {
    let mut clean: Vec<(String, String)> = params
        .iter()
        .map(|(key, value)| {
            let filtered: String = value
                .chars()
                .filter(|ch| !matches!(ch, '!' | '\'' | '(' | ')' | '*'))
                .collect();
            (key.clone(), filtered)
        })
        .collect();
    clean.retain(|(key, _)| key != "wts");
    clean.push(("wts".to_string(), wts.to_string()));
    clean.sort_by(|a, b| a.0.cmp(&b.0));

    let query = clean
        .iter()
        .map(|(key, value)| {
            format!(
                "{}={}",
                rfc3986_query_encode(key),
                rfc3986_query_encode(value)
            )
        })
        .collect::<Vec<_>>()
        .join("&");
    let w_rid = md5_hex(format!("{query}{mixin_key}").as_bytes());
    format!("{query}&w_rid={w_rid}")
}

/// 使用当前 Unix 秒时间戳签名 WBI 参数。
pub fn sign_wbi_params(params: &[(String, String)], mixin_key: &str) -> String {
    let wts = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs() as i64)
        .unwrap_or(0);
    sign_wbi_params_at(params, mixin_key, wts)
}

/// WBI mixin key 进程内缓存。
///
/// **仅进程内有效**：进程退出即清空，不落盘、不跨进程共享；默认 TTL 1800 秒。
/// 调试输出不打印密钥内容。
pub struct WbiKeyCache {
    inner: Mutex<Option<CachedWbiKey>>,
    refresh_lock: tokio::sync::Mutex<()>,
    ttl: Duration,
}

struct CachedWbiKey {
    key: String,
    fetched_at: Instant,
}

impl WbiKeyCache {
    /// 创建默认 TTL（1800 秒）的缓存。
    pub fn new() -> Self {
        Self::with_ttl(WBI_KEY_TTL)
    }

    /// 创建指定 TTL 的缓存（便于测试过期语义）。
    pub fn with_ttl(ttl: Duration) -> Self {
        Self {
            inner: Mutex::new(None),
            refresh_lock: tokio::sync::Mutex::new(()),
            ttl,
        }
    }

    /// 读取仍有效的缓存密钥；过期或缺失返回 `None`。
    pub fn get(&self) -> Option<String> {
        let guard = match self.inner.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        let cached = guard.as_ref()?;
        if self.ttl.is_zero() || cached.fetched_at.elapsed() >= self.ttl {
            return None;
        }
        Some(cached.key.clone())
    }

    /// 写入密钥并记录当前时间。
    pub fn set(&self, key: String) {
        let mut guard = match self.inner.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        *guard = Some(CachedWbiKey {
            key,
            fetched_at: Instant::now(),
        });
    }

    /// 清空缓存（登录状态变化或测试隔离时使用）。
    pub fn clear(&self) {
        let mut guard = match self.inner.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        *guard = None;
    }

    /// 仅当当前缓存密钥等于 `stale_key` 时清除，防止并发重签时误清其他任务刚刷新的新密钥。
    pub fn clear_if_matches(&self, stale_key: &str) -> bool {
        let mut guard = match self.inner.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        if guard.as_ref().map(|cached| cached.key.as_str()) == Some(stale_key) {
            *guard = None;
            true
        } else {
            false
        }
    }

    /// 读取有效密钥；缺失或过期时在异步单飞互斥锁保护下执行一次刷新（防并发惊群）。
    pub async fn get_or_refresh<F, Fut>(&self, fetch: F) -> Result<String, CoreError>
    where
        F: FnOnce() -> Fut,
        Fut: std::future::Future<Output = Result<String, CoreError>>,
    {
        if let Some(key) = self.get() {
            return Ok(key);
        }
        let _refresh_guard = self.refresh_lock.lock().await;
        if let Some(key) = self.get() {
            return Ok(key);
        }
        let key = fetch().await?;
        self.set(key.clone());
        Ok(key)
    }

    /// 判断缓存当前是否持有有效密钥。
    pub fn has_valid_key(&self) -> bool {
        self.get().is_some()
    }
}

impl Default for WbiKeyCache {
    fn default() -> Self {
        Self::new()
    }
}

impl fmt::Debug for WbiKeyCache {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let valid = self.has_valid_key();
        f.debug_struct("WbiKeyCache")
            .field("valid", &valid)
            .field("ttl_secs", &self.ttl.as_secs())
            .finish()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pairs(items: &[(&str, &str)]) -> Vec<(String, String)> {
        items
            .iter()
            .map(|(key, value)| (key.to_string(), value.to_string()))
            .collect()
    }

    #[test]
    fn mixin_key_derivation_matches_baseline_permutation_and_strips_query_fragment() {
        let img = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png";
        let sub = "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png";
        assert_eq!(
            derive_mixin_key(img, sub).unwrap(),
            "ea1db124af3c7062474693fa704f4ff8"
        );
        // BW-015: 查询串或锚点中的 `.` / `/` 不得干扰文件名主干提取。
        let img_q = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png?v=1.2/extra#frag.x";
        let sub_q = "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png#section/1";
        assert_eq!(
            derive_mixin_key(img_q, sub_q).unwrap(),
            "ea1db124af3c7062474693fa704f4ff8"
        );
        assert!(derive_mixin_key("https://example.invalid/", sub).is_err());
    }

    #[test]
    fn sign_wbi_params_uses_rfc3986_percent20_and_consistent_w_rid() {
        let params = pairs(&[
            ("bvid", "BV1xx411c7mD"),
            ("cid", "12345"),
            ("qn", "80"),
            ("fnval", "4048"),
            ("keyword", "hello! (world)*'"),
        ]);
        let mixin_key = "0123456789abcdef0123456789abcdef";
        let expected_query =
            "bvid=BV1xx411c7mD&cid=12345&fnval=4048&keyword=hello%20world&qn=80&wts=1700000000";
        let expected_rid = md5_hex(format!("{expected_query}{mixin_key}").as_bytes());
        let expected = format!("{expected_query}&w_rid={expected_rid}");
        let signed = sign_wbi_params_at(&params, mixin_key, 1_700_000_000);
        assert_eq!(signed, expected);
        assert!(!signed.contains('+'), "WBI 签名不得将空格编码为 '+'");
    }

    #[test]
    fn sign_wbi_params_sorts_filters_overrides_wts_and_encodes_spaces_as_percent20() {
        let params = pairs(&[("b", "a!'()*b"), ("a", "中文 空格"), ("wts", "1")]);
        let signed = sign_wbi_params_at(&params, "f".repeat(32).as_str(), 1_700_000_123);
        assert!(
            signed.starts_with("a=%E4%B8%AD%E6%96%87%20%E7%A9%BA%E6%A0%BC&b=ab&wts=1700000123&w_rid="),
            "signed={signed}"
        );
        assert_eq!(signed.matches("wts=").count(), 1);
        assert_ne!(sign_wbi_params_at(&params, &"f".repeat(32), 1), signed);

        // BW-001: 多词中文与英文关键词空格编码为 %20，且保留 RFC 3986 unreserved 字符。
        let search_params = pairs(&[
            ("keyword", "Hi-Res 无损 音乐_~1.0"),
            ("search_type", "video"),
        ]);
        let search_signed = sign_wbi_params_at(&search_params, &"a".repeat(32), 1_700_000_555);
        assert!(
            search_signed.contains("keyword=Hi-Res%20%E6%97%A0%E6%8D%9F%20%E9%9F%B3%E4%B9%90_~1.0"),
            "search_signed={search_signed}"
        );
        assert!(!search_signed.contains('+'));
        let (qs, rid) = search_signed.rsplit_once("&w_rid=").unwrap();
        assert_eq!(rid, md5_hex(format!("{qs}{}", "a".repeat(32)).as_bytes()));
    }

    #[test]
    fn wbi_key_cache_holds_key_until_ttl_expires() {
        let cache = WbiKeyCache::with_ttl(Duration::from_secs(60));
        assert!(cache.get().is_none());
        cache.set("key-a".to_string());
        assert_eq!(cache.get().as_deref(), Some("key-a"));
        assert!(cache.has_valid_key());

        let expired = WbiKeyCache::with_ttl(Duration::from_millis(0));
        expired.set("key-b".to_string());
        assert!(expired.get().is_none());
        assert!(!format!("{cache:?}").contains("key-a"));

        cache.clear();
        assert!(cache.get().is_none());
    }
}

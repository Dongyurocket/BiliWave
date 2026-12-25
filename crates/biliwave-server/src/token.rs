use std::fmt;

use biliwave_core::CoreError;

/// 本地 HTTP 服务的一次性会话令牌。
///
/// 固定 32 字节熵，对外表示为 64 位十六进制文本；
/// 调试输出自动脱敏，避免令牌进入日志。
#[derive(Clone)]
pub struct SessionToken([u8; 32]);

impl SessionToken {
    /// 使用操作系统安全随机源生成 32 字节一次性会话令牌。
    ///
    /// 失败时不退化为可预测的时间/伪随机值，直接返回参数错误。
    pub fn generate() -> Result<Self, CoreError> {
        let mut bytes = [0u8; 32];
        getrandom::fill(&mut bytes).map_err(|err| {
            CoreError::InvalidArgument(format!("生成安全随机会话令牌失败：{err}"))
        })?;
        Ok(Self(bytes))
    }

    /// 从 32 字节原始熵构造令牌。
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    /// 解析 64 位十六进制令牌文本（大小写均可），非法输入返回参数错误。
    pub fn parse_hex(input: &str) -> Result<Self, CoreError> {
        let bytes = input.as_bytes();
        if bytes.len() != 64 {
            return Err(CoreError::InvalidArgument(
                "会话令牌必须为 64 位十六进制文本".to_string(),
            ));
        }
        let mut out = [0u8; 32];
        for (index, chunk) in bytes.as_chunks::<2>().0.iter().enumerate() {
            let high = decode_hex_digit(chunk[0]).ok_or_else(invalid_hex)?;
            let low = decode_hex_digit(chunk[1]).ok_or_else(invalid_hex)?;
            out[index] = (high << 4) | low;
        }
        Ok(Self(out))
    }

    /// 返回原始 32 字节令牌切片（供 HMAC-SHA256 作用域媒体令牌签发使用）。
    pub(crate) fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    /// 返回 64 位小写十六进制文本。
    pub fn to_hex(&self) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut rendered = String::with_capacity(64);
        for byte in self.0 {
            rendered.push(HEX[(byte >> 4) as usize] as char);
            rendered.push(HEX[(byte & 0x0f) as usize] as char);
        }
        rendered
    }

    /// 以常量时间比较候选令牌与当前令牌。
    pub fn matches(&self, candidate: &str) -> bool {
        match Self::parse_hex(candidate) {
            Ok(other) => self.constant_time_eq(&other),
            Err(_) => false,
        }
    }

    /// 校验 `X-BiliWave-Token` 请求头候选值；缺失或空值一律拒绝。
    pub fn matches_header(&self, header_value: Option<&str>) -> bool {
        match header_value {
            Some(value) if !value.is_empty() => self.matches(value),
            _ => false,
        }
    }

    fn constant_time_eq(&self, other: &Self) -> bool {
        let mut diff = 0u8;
        for index in 0..self.0.len() {
            diff |= self.0[index] ^ other.0[index];
        }
        diff == 0
    }
}

impl fmt::Debug for SessionToken {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("SessionToken(\"<redacted>\")")
    }
}

fn invalid_hex() -> CoreError {
    CoreError::InvalidArgument("会话令牌包含非法十六进制字符".to_string())
}

fn decode_hex_digit(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hex_round_trip_and_case_insensitive_matching() {
        let mut bytes = [0u8; 32];
        for (index, byte) in bytes.iter_mut().enumerate() {
            *byte = index as u8;
        }
        let token = SessionToken::from_bytes(bytes);
        let hex = token.to_hex();

        assert_eq!(hex.len(), 64);
        assert!(token.matches(&hex));
        assert!(token.matches(&hex.to_uppercase()));
        assert_eq!(SessionToken::parse_hex(&hex).unwrap().to_hex(), hex);
        assert!(token.matches_header(Some(&hex)));
        assert!(!token.matches_header(None));
        assert!(!token.matches_header(Some("")));
    }

    #[test]
    fn parse_rejects_wrong_length_and_non_hex_input() {
        let short = "a".repeat(63);
        let long = "a".repeat(65);
        let non_hex = "g".repeat(64);

        assert!(matches!(
            SessionToken::parse_hex(&short),
            Err(CoreError::InvalidArgument(_))
        ));
        assert!(matches!(
            SessionToken::parse_hex(&long),
            Err(CoreError::InvalidArgument(_))
        ));
        assert!(matches!(
            SessionToken::parse_hex(&non_hex),
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[test]
    fn wrong_token_is_rejected() {
        let token = SessionToken::from_bytes([0x5a; 32]);
        let other = SessionToken::from_bytes([0x5b; 32]);
        assert!(!token.matches(&other.to_hex()));
        assert!(!token.matches_header(Some(&other.to_hex())));
    }

    #[test]
    fn generate_produces_32_random_bytes_and_hex_text() {
        let first = SessionToken::generate().expect("生成令牌");
        let second = SessionToken::generate().expect("生成令牌");
        assert_eq!(first.to_hex().len(), 64);
        assert!(first.to_hex().chars().all(|ch| ch.is_ascii_hexdigit()));
        assert_ne!(first.to_hex(), second.to_hex());
        let parsed = SessionToken::parse_hex(&first.to_hex()).unwrap();
        assert!(parsed.matches(&first.to_hex()));
    }

    #[test]
    fn debug_output_redacts_token_value() {
        let token = SessionToken::from_bytes([0xab; 32]);
        let hex = token.to_hex();
        let rendered = format!("{token:?}");
        assert_eq!(rendered, "SessionToken(\"<redacted>\")");
        assert!(!rendered.contains(&hex));
    }
}

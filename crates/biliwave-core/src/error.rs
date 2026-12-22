use std::fmt;
use std::io;
use std::path::PathBuf;

/// 共享核心的统一错误类型。
#[derive(Debug)]
pub enum CoreError {
    /// 参数或配置非法。
    InvalidArgument(String),
    /// 请求的曲目、歌单等资源不存在。
    NotFound(String),
    /// JSON 解析或序列化失败。
    Parse(String),
    /// 安装模式所需的平台目录缺失。
    MissingPlatformDir(&'static str),
    /// 文件系统读写失败。
    Io {
        /// 相关路径（若可确定）。
        path: Option<PathBuf>,
        /// 底层 I/O 错误。
        source: io::Error,
    },
    /// 凭据存储操作失败。
    Credential(String),
    /// 上游服务返回未授权或登录失效。
    Unauthorized(String),
    /// B 站或其他上游服务请求/响应失败。
    Upstream(String),
}

impl CoreError {
    /// 构造带路径的 I/O 错误。
    pub fn io(path: impl Into<PathBuf>, source: io::Error) -> Self {
        Self::Io {
            path: Some(path.into()),
            source,
        }
    }

    /// 构造凭据存储错误。
    pub fn credential(message: impl Into<String>) -> Self {
        Self::Credential(message.into())
    }

    /// 构造「资源不存在」错误。
    pub fn not_found(message: impl Into<String>) -> Self {
        Self::NotFound(message.into())
    }

    /// 构造解析失败错误。
    pub fn parse(message: impl Into<String>) -> Self {
        Self::Parse(message.into())
    }

    /// 构造未授权错误。
    pub fn unauthorized(message: impl Into<String>) -> Self {
        Self::Unauthorized(message.into())
    }

    /// 构造上游请求失败错误。
    pub fn upstream(message: impl Into<String>) -> Self {
        Self::Upstream(message.into())
    }
}

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidArgument(message) => write!(f, "参数无效：{message}"),
            Self::NotFound(message) => write!(f, "资源不存在：{message}"),
            Self::Parse(message) => write!(f, "数据解析失败：{message}"),
            Self::MissingPlatformDir(name) => write!(f, "缺少平台目录：{name}"),
            Self::Io {
                path: Some(path),
                source,
            } => write!(f, "文件操作失败（{}）：{source}", path.display()),
            Self::Io { path: None, source } => write!(f, "文件操作失败：{source}"),
            Self::Credential(message) => write!(f, "凭据操作失败：{message}"),
            Self::Unauthorized(message) => write!(f, "未授权：{message}"),
            Self::Upstream(message) => write!(f, "上游请求失败：{message}"),
        }
    }
}

impl std::error::Error for CoreError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            Self::Io { source, .. } => Some(source),
            _ => None,
        }
    }
}

impl From<io::Error> for CoreError {
    fn from(source: io::Error) -> Self {
        Self::Io { path: None, source }
    }
}

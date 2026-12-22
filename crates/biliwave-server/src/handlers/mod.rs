//! 路由处理器公共工具：JSON 响应构造、请求体解析与核心错误状态码映射。

pub(crate) mod auth;
pub(crate) mod extras;
pub(crate) mod library;
pub(crate) mod lyrics;
pub(crate) mod media;
pub(crate) mod static_files;

use axum::body::Bytes;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use biliwave_core::CoreError;
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

/// 以 200 返回 JSON 响应。
pub(crate) fn json_response(value: Value) -> Response {
    Json(value).into_response()
}

/// 以指定状态码返回 JSON 响应。
pub(crate) fn json_status(status: StatusCode, value: Value) -> Response {
    (status, Json(value)).into_response()
}

/// 构造统一错误 JSON：`{"error": "..."}`。
pub(crate) fn error_response(status: StatusCode, message: impl Into<String>) -> Response {
    json_status(status, json!({ "error": message.into() }))
}

/// 解析请求体为 JSON 对象；失败时返回 400 JSON 错误响应。
pub(crate) fn parse_json_object(bytes: &Bytes) -> Result<Map<String, Value>, Response> {
    if bytes.is_empty() {
        return Err(error_response(StatusCode::BAD_REQUEST, "请求体不能为空"));
    }
    match serde_json::from_slice::<Value>(bytes) {
        Ok(Value::Object(map)) => Ok(map),
        Ok(_) => Err(error_response(
            StatusCode::BAD_REQUEST,
            "请求体必须是 JSON 对象",
        )),
        Err(_) => Err(error_response(
            StatusCode::BAD_REQUEST,
            "请求体不是合法 JSON",
        )),
    }
}

/// 读取 JSON 对象中的字符串字段；`null` 视为缺失，其他类型转为字符串。
pub(crate) fn string_field(map: &Map<String, Value>, key: &str) -> Option<String> {
    match map.get(key) {
        None | Some(Value::Null) => None,
        Some(Value::String(text)) => Some(text.clone()),
        Some(other) => Some(other.to_string()),
    }
}

/// 读取查询参数中的整数（缺失或非法时返回默认值）。
pub(crate) fn query_i64(params: &HashMap<String, String>, key: &str, default: i64) -> i64 {
    params
        .get(key)
        .map(|value| value.trim())
        .filter(|value| !value.is_empty())
        .and_then(|value| value.parse::<i64>().ok())
        .unwrap_or(default)
}

/// 读取查询参数中的非空字符串。
pub(crate) fn query_string<'a>(
    params: &'a HashMap<String, String>,
    key: &str,
) -> Option<&'a str> {
    params
        .get(key)
        .map(|value| value.trim())
        .filter(|value| !value.is_empty())
}

/// 提取 `CoreError` 中的面向用户消息（不带“参数无效：”等前缀）。
pub(crate) fn core_error_message(err: &CoreError) -> String {
    match err {
        CoreError::InvalidArgument(message)
        | CoreError::NotFound(message)
        | CoreError::Parse(message)
        | CoreError::Credential(message)
        | CoreError::Unauthorized(message)
        | CoreError::Upstream(message) => message.clone(),
        CoreError::MissingPlatformDir(name) => format!("缺少平台目录：{name}"),
        CoreError::Io {
            path: Some(path),
            source,
        } => format!("文件操作失败（{}）：{source}", path.display()),
        CoreError::Io { path: None, source } => format!("文件操作失败：{source}"),
    }
}

/// 按核心错误变体映射通用 HTTP 状态码。
pub(crate) fn core_error_status(err: &CoreError) -> StatusCode {
    match err {
        CoreError::InvalidArgument(_) => StatusCode::BAD_REQUEST,
        CoreError::NotFound(_) => StatusCode::NOT_FOUND,
        CoreError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
        CoreError::Upstream(_) => StatusCode::BAD_GATEWAY,
        CoreError::Parse(_) => StatusCode::BAD_REQUEST,
        CoreError::MissingPlatformDir(_) | CoreError::Io { .. } | CoreError::Credential(_) => {
            StatusCode::INTERNAL_SERVER_ERROR
        }
    }
}

/// 将 `CoreError` 转为统一错误响应。
pub(crate) fn core_error_response(err: &CoreError) -> Response {
    error_response(core_error_status(err), core_error_message(err))
}

/// 当前 Unix 时间戳（秒）。
pub(crate) fn unix_now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs() as i64)
        .unwrap_or(0)
}

/// 生成指定前缀 + 10 位十六进制随机标识。
pub(crate) fn generate_prefixed_id(prefix: &str) -> String {
    let uuid = uuid::Uuid::new_v4().simple().to_string();
    format!("{prefix}{}", &uuid[..10])
}

/// 校验路径参数中的曲目 id 是否可安全用于缓存文件名拼接。
///
/// 仅允许 ASCII 字母数字、`_`、`-`、`.`，且拒绝 `..` 与超长输入，
/// 防止通过路径参数越界读取/删除歌词与封面缓存文件。
pub(crate) fn is_safe_track_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 128
        && !id.contains("..")
        && id
            .chars()
            .all(|ch| ch.is_ascii_alphanumeric() || matches!(ch, '_' | '-' | '.'))
}

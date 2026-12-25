//! 认证相关路由处理器：`/api/auth/status`、扫码登录、Cookie 校验与登出。

use std::collections::HashMap;
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::StatusCode;
use axum::response::Response;
use biliwave_core::{clear_login_settings, CoreError};
use serde_json::Value;

use crate::handlers::{
    core_error_message, error_response, json_response, parse_json_object, query_string,
    string_field,
};
use crate::state::{lock_unpoison, AppState};

/// `GET /api/auth/status`：返回登录状态，按需刷新用户资料。
///
/// 对齐 `server.py:637-640`（`C-P1-6`）：当无 Cookie 时同步清理残留的 `settings.user`，
/// 并在单次锁内完成状态更新与落盘（`C-P1-4`）。
pub(crate) async fn auth_status(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let refresh = params
        .get("refresh")
        .map(|value| value.trim() == "1")
        .unwrap_or(false);
    let mut effective = state.effective_settings();
    let has_cookie = !effective.sessdata.trim().is_empty();
    if !has_cookie {
        effective.user = None;
    }
    let value = state.bili.auth_status(refresh, &mut effective).await;
    let cookie_cleared = has_cookie && effective.sessdata.trim().is_empty();
    if cookie_cleared {
        let _ = state.clear_login_credentials();
    }
    let new_user = if has_cookie && !cookie_cleared {
        effective.user
    } else {
        None
    };
    let save_result = {
        let mut store = lock_unpoison(&state.store);
        if store.document().settings.user != new_user {
            store.mutate_and_save(|doc| {
                doc.settings.user = new_user;
                Ok(())
            })
        } else {
            Ok(())
        }
    };
    if let Err(err) = save_result {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    json_response(value)
}

/// `POST /api/auth/qr/create`：生成登录二维码与轮询密钥。
pub(crate) async fn qr_create(State(state): State<Arc<AppState>>) -> Response {
    match state.bili.create_qr_login().await {
        Ok(response) => match serde_json::to_value(response) {
            Ok(value) => json_response(value),
            Err(err) => error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                format!("序列化二维码响应失败：{err}"),
            ),
        },
        Err(err) => error_response(StatusCode::BAD_GATEWAY, core_error_message(&err)),
    }
}

/// `GET /api/auth/qr/poll`：轮询扫码状态，成功时保存凭据并刷新用户资料。
pub(crate) async fn qr_poll(
    State(state): State<Arc<AppState>>,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let Some(key) = query_string(&params, "key") else {
        return error_response(StatusCode::BAD_REQUEST, "缺少 qrcode_key");
    };
    let poll = match state.bili.poll_qr_login(key).await {
        Ok(poll) => poll,
        Err(err) => return error_response(StatusCode::BAD_GATEWAY, core_error_message(&err)),
    };
    if !poll.is_success() {
        return json_response(poll.to_api_value(None));
    }

    if let Err(err) = state.save_login_credentials(
        poll.sessdata.as_deref().unwrap_or(""),
        poll.bili_jct.as_deref(),
        poll.dede_user_id.as_deref(),
    ) {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    state.bili.clear_auth_caches();

    let dede = poll
        .dede_user_id
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_string);
    {
        let result = {
            let mut store = lock_unpoison(&state.store);
            let next_dede = dede.clone().unwrap_or_default();
            if store.document().settings.dede_user_id != next_dede {
                store.mutate_and_save(|doc| {
                    doc.settings.dede_user_id = next_dede;
                    Ok(())
                })
            } else {
                Ok(())
            }
        };
        if let Err(err) = result {
            return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
        }
    }

    let effective = state.effective_settings();
    let user_value = match state.bili.fetch_user_profile(&effective).await {
        Ok(Some(profile)) => {
            let value = profile.to_value();
            let fallback_dede = if dede.is_none() {
                match &profile.mid {
                    Value::String(text) if !text.trim().is_empty() => Some(text.trim().to_string()),
                    Value::Number(number) => Some(number.to_string()),
                    _ => None,
                }
            } else {
                None
            };
            if let Some(uid) = fallback_dede.as_deref() {
                let _ = state.save_dede_user_id(uid);
            }
            let result = {
                let mut store = lock_unpoison(&state.store);
                let user_clone = value.clone();
                store.mutate_and_save(|doc| {
                    doc.settings.user = Some(user_clone);
                    if let Some(uid) = fallback_dede {
                        doc.settings.dede_user_id = uid;
                    }
                    Ok(())
                })
            };
            if let Err(err) = result {
                return error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    core_error_message(&err),
                );
            }
            Some(value)
        }
        Ok(None) | Err(_) => None,
    };
    json_response(poll.to_api_value(user_value))
}

/// `POST /api/auth/cookie`：校验粘贴的 Cookie/SESSDATA 并保存凭据。
pub(crate) async fn auth_cookie(
    State(state): State<Arc<AppState>>,
    body: Bytes,
) -> Response {
    let map = match parse_json_object(&body) {
        Ok(map) => map,
        Err(response) => return response,
    };
    let raw = string_field(&map, "cookie")
        .filter(|value| !value.trim().is_empty())
        .or_else(|| string_field(&map, "sessdata"))
        .unwrap_or_default()
        .trim()
        .to_string();

    let login = match state.bili.verify_cookie_login(&raw).await {
        Ok(login) => login,
        Err(err) => {
            let status = match &err {
                CoreError::InvalidArgument(_) => StatusCode::BAD_REQUEST,
                CoreError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
                CoreError::Upstream(_) | CoreError::Parse(_) => StatusCode::BAD_GATEWAY,
                _ => StatusCode::INTERNAL_SERVER_ERROR,
            };
            return error_response(status, core_error_message(&err));
        }
    };

    let final_dede = match login
        .dede_user_id
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
    {
        Some(value) => Some(value.to_string()),
        None => match &login.profile.mid {
            Value::String(text) if !text.is_empty() => Some(text.clone()),
            Value::Number(number) => Some(number.to_string()),
            _ => None,
        },
    };

    if let Err(err) = state.save_login_credentials(
        &login.sessdata,
        login.bili_jct.as_deref(),
        final_dede.as_deref(),
    ) {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    state.bili.clear_auth_caches();

    let result = {
        let mut store = lock_unpoison(&state.store);
        let next_dede = final_dede.clone().unwrap_or_default();
        let user_val = login.profile.to_value();
        store.mutate_and_save(|doc| {
            doc.settings.sessdata.clear();
            doc.settings.bili_jct.clear();
            doc.settings.dede_user_id = next_dede;
            doc.settings.user = Some(user_val);
            Ok(())
        })
    };
    if let Err(err) = result {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    json_response(login.to_api_value())
}

/// `POST /api/auth/logout`：清零内存登录态并删除凭据接缝中的凭据。
pub(crate) async fn auth_logout(State(state): State<Arc<AppState>>) -> Response {
    if let Err(err) = state.clear_login_credentials() {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    let result = {
        let mut store = lock_unpoison(&state.store);
        store.mutate_and_save(|doc| {
            clear_login_settings(&mut doc.settings);
            Ok(())
        })
    };
    if let Err(err) = result {
        return error_response(StatusCode::INTERNAL_SERVER_ERROR, core_error_message(&err));
    }
    state.bili.clear_auth_caches();
    json_response(serde_json::json!({ "ok": true }))
}

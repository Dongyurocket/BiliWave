//! 38 条路由清单契约与本地安全边界（鉴权 / Cookie / CORS）离线集成测试。

mod common;

use std::path::PathBuf;

use axum::http::{header, Method, StatusCode};
use common::TestLayout;
use serde_json::Value;

fn snapshot_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../tests/contract/routes_snapshot.json")
}

#[test]
fn route_manifest_matches_frozen_snapshot_exactly() {
    let snapshot_text = std::fs::read_to_string(snapshot_path()).expect("读取 routes_snapshot.json");
    let snapshot: Value = serde_json::from_str(&snapshot_text).expect("解析 routes_snapshot.json");
    let routes = snapshot["routes"].as_array().expect("routes 数组");
    assert_eq!(routes.len(), 38);

    let mut expected: Vec<(String, String)> = routes
        .iter()
        .map(|route| {
            (
                route["method"].as_str().expect("method").to_string(),
                route["path"].as_str().expect("path").to_string(),
            )
        })
        .collect();
    expected.sort();

    let manifest = biliwave_server::route_manifest();
    assert_eq!(manifest.len(), 38);
    let mut actual: Vec<(String, String)> = manifest
        .iter()
        .map(|(method, path)| (method.to_string(), path.to_string()))
        .collect();
    actual.sort();

    assert_eq!(actual, expected);
    // 无重复路由条目。
    let unique_count = actual
        .iter()
        .collect::<std::collections::BTreeSet<_>>()
        .len();
    assert_eq!(unique_count, 38);
}

#[tokio::test]
async fn auth_required_enforces_header_cookie_query_and_401_json() {
    let env = TestLayout::new("security-auth").start(|config| config).await;

    // 无令牌 → 401 精确 JSON 错误。
    let response = env
        .client
        .get(env.url("/api/library"))
        .send()
        .await
        .expect("请求 /api/library");
    assert_eq!(response.status().as_u16(), 401);
    let body: Value = response.json().await.expect("解析 401 JSON");
    assert_eq!(body["error"], "未授权的本地会话请求");

    // 错误令牌 → 401（请求头、查询参数与 Cookie 均拒绝）。
    let wrong = "0".repeat(64);
    for request in [
        env.client
            .get(env.url("/api/library"))
            .header("X-BiliWave-Token", &wrong),
        env.client
            .get(env.url(&format!("/api/library?token={wrong}"))),
        env.client
            .get(env.url("/api/library"))
            .header("Cookie", format!("biliwave_token={wrong}")),
    ] {
        let response = request.send().await.expect("发送错误令牌请求");
        assert_eq!(response.status().as_u16(), 401);
        let body: Value = response.json().await.expect("解析 401 JSON");
        assert_eq!(body["error"], "未授权的本地会话请求");
    }

    // 正确请求头 → 200。
    let response = env
        .client
        .get(env.url("/api/health"))
        .header("X-BiliWave-Token", &env.token)
        .send()
        .await
        .expect("发送正确令牌请求");
    assert_eq!(response.status().as_u16(), 200);
    let health: Value = response.json().await.expect("解析 health");
    assert_eq!(health["ok"], true);
    assert_eq!(health["app"], "BiliWave");

    // 查询参数 ?token= 不再放行非媒体查询或写接口（C-P1-4）→ 401。
    for request in [
        env.client
            .get(env.url(&format!("/api/health?token={}", env.token))),
        env.client
            .get(env.url(&format!("/api/library?token={}", env.token))),
        env.client
            .post(env.url(&format!("/api/open_external?token={}", env.token)))
            .json(&serde_json::json!({"url": "https://example.com"})),
        env.client
            .patch(env.url(&format!("/api/settings?token={}", env.token)))
            .json(&serde_json::json!({"volume": 0.5})),
        env.client
            .delete(env.url(&format!("/api/tracks/tr_missing?token={}", env.token))),
    ] {
        let response = request.send().await.expect("非媒体路由查询参数鉴权请求");
        assert_eq!(response.status().as_u16(), 401);
        let body: Value = response.json().await.expect("解析 401 JSON");
        assert_eq!(body["error"], "未授权的本地会话请求");
    }

    // 同源 Cookie → 200。
    let response = env
        .client
        .get(env.url("/api/health"))
        .header("Cookie", format!("biliwave_token={}", env.token))
        .send()
        .await
        .expect("Cookie 鉴权请求");
    assert_eq!(response.status().as_u16(), 200);

    // 媒体流 / 视频流 / 封面 / 图片代理 GET 路由支持查询参数鉴权（非 401）。
    for (path, expected_status) in [
        (format!("/api/stream/tr_missing?token={}", env.token), 404u16),
        (format!("/api/video_stream/tr_missing?token={}", env.token), 404u16),
        (format!("/api/cover/tr_missing?token={}", env.token), 404u16),
        (format!("/api/img_proxy?token={}", env.token), 400u16),
    ] {
        let response = env
            .client
            .get(env.url(&path))
            .send()
            .await
            .expect("媒体路由查询参数鉴权");
        assert_eq!(response.status().as_u16(), expected_status, "path={path}");
    }
}

#[tokio::test]
async fn index_sets_http_only_session_cookie_for_valid_token_query() {
    let env = TestLayout::new("security-cookie").start(|config| config).await;

    // 无令牌访问首页仍返回静态壳，但不下发 Cookie。
    let response = env
        .client
        .get(env.url("/"))
        .send()
        .await
        .expect("访问首页");
    assert_eq!(response.status().as_u16(), 200);
    assert!(response.headers().get(header::SET_COOKIE).is_none());

    // 合法 ?token=<hex> 种下 HttpOnly + SameSite=Strict + Path=/ 会话 Cookie。
    let response = env
        .client
        .get(env.url(&format!("/?token={}", env.token)))
        .send()
        .await
        .expect("带令牌访问首页");
    assert_eq!(response.status().as_u16(), 200);
    let cookie = response
        .headers()
        .get(header::SET_COOKIE)
        .expect("Set-Cookie 头")
        .to_str()
        .expect("Set-Cookie ASCII")
        .to_string();
    assert!(cookie.contains(&format!("biliwave_token={}", env.token)));
    assert!(cookie.contains("HttpOnly"));
    assert!(cookie.contains("SameSite=Strict"));
    assert!(cookie.contains("Path=/"));
    let html = response.text().await.expect("读取首页 HTML");
    assert!(html.contains("BiliWave Test"));

    // 携带该 Cookie 访问 /api/library 免请求头通过。
    let response = env
        .client
        .get(env.url("/api/library"))
        .header("Cookie", format!("biliwave_token={}", env.token))
        .send()
        .await
        .expect("Cookie 访问曲库");
    assert_eq!(response.status().as_u16(), 200);

    // 无效 ?token= 不下发 Cookie。
    let response = env
        .client
        .get(env.url(&format!("/?token={}", "f".repeat(64))))
        .send()
        .await
        .expect("非法令牌访问首页");
    assert_eq!(response.status().as_u16(), 200);
    assert!(response.headers().get(header::SET_COOKIE).is_none());
}

#[tokio::test]
async fn auth_disabled_allows_requests_and_always_sets_cookie_on_index() {
    let env = TestLayout::new("security-no-auth")
        .start(|config| config.with_auth_required(false))
        .await;

    let response = env
        .client
        .get(env.url("/api/library"))
        .send()
        .await
        .expect("无鉴权访问曲库");
    assert_eq!(response.status().as_u16(), 200);

    let response = env
        .client
        .get(env.url("/"))
        .send()
        .await
        .expect("无鉴权访问首页");
    assert_eq!(response.status().as_u16(), 200);
    let cookie = response
        .headers()
        .get(header::SET_COOKIE)
        .expect("无鉴权首页 Cookie")
        .to_str()
        .expect("Cookie 文本")
        .to_string();
    assert!(cookie.contains(&format!("biliwave_token={}", env.token)));
    assert!(cookie.contains("HttpOnly"));
}

#[tokio::test]
async fn cors_only_echoes_loopback_whitelist_and_rejects_illegal_preflight() {
    let env = TestLayout::new("security-cors").start(|config| config).await;
    let port = env.handle.addr().port();
    let allowed_origins = [
        format!("http://127.0.0.1:{port}"),
        format!("http://localhost:{port}"),
        "http://tauri.localhost".to_string(),
        "https://tauri.localhost".to_string(),
        "tauri://localhost".to_string(),
    ];

    // 非法 Origin：不返回任何 Access-Control-Allow-Origin，预检 403。
    let evil = "https://evil.example";
    let response = env
        .client
        .get(env.url("/api/health"))
        .header("X-BiliWave-Token", &env.token)
        .header(header::ORIGIN, evil)
        .send()
        .await
        .expect("非法 Origin GET");
    assert_eq!(response.status().as_u16(), 200);
    assert!(
        response
            .headers()
            .get("access-control-allow-origin")
            .is_none(),
        "非法 Origin 不得获得 CORS 授权"
    );

    let preflight = env
        .client
        .request(Method::OPTIONS, env.url("/api/health"))
        .header(header::ORIGIN, evil)
        .header("Access-Control-Request-Method", "GET")
        .header("Access-Control-Request-Headers", "X-BiliWave-Token")
        .send()
        .await
        .expect("非法 Origin 预检");
    assert_eq!(preflight.status().as_u16(), 403);
    assert!(preflight
        .headers()
        .get("access-control-allow-origin")
        .is_none());

    for origin in &allowed_origins {
        let response = env
            .client
            .get(env.url("/api/health"))
            .header("X-BiliWave-Token", &env.token)
            .header(header::ORIGIN, origin)
            .send()
            .await
            .expect("白名单 Origin GET");
        assert_eq!(response.status().as_u16(), 200, "origin={origin}");
        let headers = response.headers();
        assert_eq!(
            headers
                .get("access-control-allow-origin")
                .and_then(|value| value.to_str().ok()),
            Some(origin.as_str())
        );
        assert_eq!(
            headers
                .get("access-control-allow-credentials")
                .and_then(|value| value.to_str().ok()),
            Some("true")
        );
        let allow_headers = headers
            .get("access-control-allow-headers")
            .and_then(|value| value.to_str().ok())
            .unwrap_or("");
        assert!(allow_headers.contains("Content-Type"));
        assert!(allow_headers.contains("X-BiliWave-Token"));
        assert!(allow_headers.contains("Range"));

        let preflight = env
            .client
            .request(Method::OPTIONS, env.url("/api/health"))
            .header(header::ORIGIN, origin)
            .header("Access-Control-Request-Method", "GET")
            .header("Access-Control-Request-Headers", "X-BiliWave-Token")
            .send()
            .await
            .expect("白名单预检");
        assert!(
            preflight.status() == StatusCode::NO_CONTENT
                || preflight.status() == StatusCode::OK,
            "预检状态码非法：{}",
            preflight.status()
        );
        assert_eq!(
            preflight
                .headers()
                .get("access-control-allow-origin")
                .and_then(|value| value.to_str().ok()),
            Some(origin.as_str())
        );
    }

    // 无 Origin 的预检请求不应泄露 CORS 头。
    let no_origin = env
        .client
        .request(Method::OPTIONS, env.url("/api/health"))
        .send()
        .await
        .expect("无 Origin OPTIONS");
    assert_eq!(no_origin.status().as_u16(), 404);
    assert!(no_origin
        .headers()
        .get("access-control-allow-origin")
        .is_none());
}

#[tokio::test]
async fn csrf_origin_check_rejects_external_write_requests_and_allows_whitelist() {
    let env = TestLayout::new("security-csrf").start(|config| config).await;
    let port = env.handle.addr().port();

    // 即使携带合法会话令牌或 Cookie，外部网页 Origin 或 null Origin 的写请求均直接 403。
    for evil_origin in ["https://evil.example", "http://127.0.0.1:9999", "null"] {
        let post_resp = env
            .client
            .post(env.url("/api/playlists"))
            .header("X-BiliWave-Token", &env.token)
            .header(header::ORIGIN, evil_origin)
            .json(&serde_json::json!({"name": "不应创建"}))
            .send()
            .await
            .expect("外部 Origin POST");
        assert_eq!(post_resp.status().as_u16(), 403, "origin={evil_origin}");
        assert!(post_resp.headers().get("access-control-allow-origin").is_none());

        let patch_resp = env
            .client
            .patch(env.url("/api/settings"))
            .header("Cookie", format!("biliwave_token={}", env.token))
            .header(header::ORIGIN, evil_origin)
            .json(&serde_json::json!({"volume": 0.1}))
            .send()
            .await
            .expect("外部 Origin PATCH");
        assert_eq!(patch_resp.status().as_u16(), 403, "origin={evil_origin}");

        let delete_resp = env
            .client
            .delete(env.url("/api/tracks/tr_missing"))
            .header("X-BiliWave-Token", &env.token)
            .header(header::ORIGIN, evil_origin)
            .send()
            .await
            .expect("外部 Origin DELETE");
        assert_eq!(delete_resp.status().as_u16(), 403, "origin={evil_origin}");
    }

    // 确认未产生任何写副作用。
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["playlists"].as_array().unwrap().len(), 0);
    assert_eq!(library["settings"]["volume"], 0.85);

    // 白名单 Origin（本机回环与 tauri.localhost）写请求放行。
    for good_origin in [
        format!("http://127.0.0.1:{port}"),
        "http://tauri.localhost".to_string(),
    ] {
        let resp = env
            .client
            .patch(env.url("/api/settings"))
            .header("X-BiliWave-Token", &env.token)
            .header(header::ORIGIN, &good_origin)
            .json(&serde_json::json!({"volume": 0.6}))
            .send()
            .await
            .expect("白名单 Origin PATCH");
        assert_eq!(resp.status().as_u16(), 200, "origin={good_origin}");
        assert_eq!(
            resp.headers()
                .get("access-control-allow-origin")
                .and_then(|v| v.to_str().ok()),
            Some(good_origin.as_str())
        );
    }
}

#[tokio::test]
async fn static_files_are_served_and_path_traversal_is_rejected() {
    let env = TestLayout::new("static-files").start(|config| config).await;

    let response = env
        .client
        .get(env.url("/app.js"))
        .send()
        .await
        .expect("获取静态 app.js");
    assert_eq!(response.status().as_u16(), 200);
    let content_type = response
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("")
        .to_string();
    assert!(content_type.contains("javascript"), "content-type={content_type}");
    assert!(response.text().await.unwrap().contains("biliwave"));

    let response = env
        .client
        .get(env.url("/style.css"))
        .send()
        .await
        .expect("获取静态 style.css");
    assert_eq!(response.status().as_u16(), 200);
    let content_type = response
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("")
        .to_string();
    assert!(content_type.contains("text/css"), "content-type={content_type}");

    let response = env
        .client
        .get(env.url("/missing.txt"))
        .send()
        .await
        .expect("缺失静态文件");
    assert_eq!(response.status().as_u16(), 404);

    // 路径穿越与越界访问一律 404（含编码反斜杠/点段形式）。
    for path in [
        "/%2e%2e/Cargo.toml",
        "/..%2fCargo.toml",
        "/..%5cCargo.toml",
        "/%2e%2e%2fCargo.toml",
        "/../Cargo.toml",
    ] {
        let response = env
            .client
            .get(format!("{}{}", env.handle.base_url(), path))
            .send()
            .await
            .expect("路径穿越请求");
        assert_eq!(response.status().as_u16(), 404, "path={path}");
        let body = response.text().await.unwrap();
        assert!(!body.contains("[workspace]"), "path={path} 泄露仓库内容");
    }
}

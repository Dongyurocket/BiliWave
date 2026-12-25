//! 38 条路由清单契约与本地安全边界（鉴权 / Cookie / CORS）离线集成测试。

mod common;

use std::path::PathBuf;

use axum::http::{header, Method, StatusCode};
use common::TestLayout;
use serde_json::{json, Value};

fn snapshot_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests/fixtures/routes_snapshot.json")
}

#[test]
fn route_manifest_matches_frozen_snapshot_exactly() {
    let snapshot_text = std::fs::read_to_string(snapshot_path()).expect("读取 routes_snapshot.json");
    let snapshot: Value = serde_json::from_str(&snapshot_text).expect("解析 routes_snapshot.json");
    assert_eq!(snapshot["schema_version"], 1);
    assert_eq!(snapshot["source"], "biliwave-server::router");
    let routes = snapshot["routes"].as_array().expect("routes 数组");
    assert_eq!(routes.len(), 38);

    // `library.json` v1 默认结构随快照一并冻结（38 路由 + v1 默认结构是同一契约）。
    let library_v1 = &snapshot["library_v1"];
    assert_eq!(library_v1["version"], 1);
    assert_eq!(
        library_v1["top_level_keys"],
        serde_json::json!(["version", "tracks", "playlists", "settings"])
    );
    assert_eq!(library_v1["settings_keys"].as_array().expect("settings_keys").len(), 14);
    assert_eq!(library_v1["default_settings"]["volume"], 0.85);
    assert_eq!(library_v1["default_settings"]["playMode"], "sequence");
    assert_eq!(library_v1["default_settings"]["autoCache"], true);
    assert_eq!(library_v1["default_settings"]["maxCacheMB"], 500);
    assert_eq!(library_v1["default_settings"]["enableHiRes"], true);
    assert_eq!(library_v1["default_priority_ups"].as_array().expect("default_priority_ups").len(), 2);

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

// ============================================================================
// v3.2.0 S6：自 `tests/contract/test_server_baseline.py` 14 条非 python_only
// 用例迁入的基线契约断言补全（原 Python 双跑测试已随 v1 残留一并退役）。
// ============================================================================

#[tokio::test]
async fn baseline_health_fields_and_library_v1_defaults_parity() {
    let snapshot_text = std::fs::read_to_string(snapshot_path()).expect("读取 routes_snapshot.json");
    let snapshot: Value = serde_json::from_str(&snapshot_text).expect("解析 routes_snapshot.json");
    let library_v1 = &snapshot["library_v1"];

    let env = TestLayout::new("baseline-health-library")
        .start(|config| config)
        .await;

    // /api/health 字段（test_health_endpoint_fields）。
    let (status, health) = env.get_json("/api/health").await;
    assert_eq!(status, 200);
    assert_eq!(health["ok"], true);
    assert_eq!(health["app"], "BiliWave");
    assert_eq!(health["version"], "1.0.0");
    assert_eq!(health["tracks"], 0);
    assert_eq!(health["appVersion"], env!("CARGO_PKG_VERSION"));
    assert!(health["capabilities"].is_object());
    assert_eq!(health["capabilities"]["whisperTranscribe"], false);
    assert!(health["capabilities"]["ytDlpConfigured"].is_boolean());

    let (status, library) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(library["tracks"], json!([]));
    assert_eq!(library["playlists"], json!([]));
    assert_eq!(library["cache"], json!({"cachedCount": 0, "cachedBytes": 0}));
    assert!(library["settings"].get("sessdata").is_none());
    assert!(library["settings"].get("biliJct").is_none());
    assert_eq!(library["settings"]["hasCookie"], false);
    assert_eq!(library["settings"]["volume"], 0.85);
    assert_eq!(library["settings"]["playMode"], "sequence");
    assert_eq!(library["settings"]["autoCache"], true);
    assert_eq!(library["settings"]["maxCacheMB"], 500);
    assert_eq!(library["settings"]["enableHiRes"], true);
    assert_eq!(library["settings"]["priorityUps"], library_v1["default_priority_ups"]);

    let (status, auth) = env.get_json("/api/auth/status").await;
    assert_eq!(status, 200);
    assert_eq!(auth["loggedIn"], false);

    // v1 曲库默认结构（test_library_defaults_match_v1_snapshot）。
    let disk_text = std::fs::read_to_string(env.library_file()).expect("读取 library.json");
    let disk: Value = serde_json::from_str(&disk_text).expect("解析 library.json");
    let has_indent = |line: &str, indent: usize| line.len() - line.trim_start().len() == indent;
    let top_level_keys: Vec<String> = disk_text
        .lines()
        .filter(|line| has_indent(line, 2))
        .filter_map(|line| line.trim_start().strip_prefix('"')?.split('"').next().map(str::to_string))
        .collect();
    let expected_top_level: Vec<String> = library_v1["top_level_keys"]
        .as_array()
        .expect("top_level_keys")
        .iter()
        .map(|value| value.as_str().unwrap().to_string())
        .collect();
    assert_eq!(top_level_keys, expected_top_level);
    assert_eq!(disk["version"], 1);
    assert_eq!(disk["tracks"], json!([]));
    assert_eq!(disk["playlists"], json!([]));
    let settings_keys: Vec<String> = disk_text
        .lines()
        .filter(|line| has_indent(line, 4))
        .filter_map(|line| line.trim_start().strip_prefix('"')?.split('"').next().map(str::to_string))
        .collect();
    let expected_settings_keys: Vec<String> = library_v1["settings_keys"]
        .as_array()
        .expect("settings_keys")
        .iter()
        .map(|value| value.as_str().unwrap().to_string())
        .collect();
    assert_eq!(settings_keys, expected_settings_keys);
    for (key, expected) in library_v1["default_settings"].as_object().expect("default_settings") {
        let actual = &disk["settings"][key];
        if key == "buvid3" {
            let value = actual.as_str().expect("buvid3 字符串");
            assert!(value.ends_with("infoc") && value.len() > "infoc".len());
        } else {
            assert_eq!(actual, expected, "default_settings.{key}");
        }
    }
    for entry in std::fs::read_dir(env.data_dir()).expect("读取数据目录") {
        let name = entry.expect("目录项").file_name().to_string_lossy().to_string();
        assert!(!name.ends_with(".tmp"), "残留临时文件：{name}");
    }
}

#[tokio::test]
async fn baseline_track_crud_and_atomic_persistence_parity() {
    let env = TestLayout::new("baseline-track-crud")
        .start(|config| config)
        .await;
    let bvid = "BV1xx411c7mD";
    let cover = "https://i0.hdslb.com/bfs/archive/baseline.jpg";

    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": bvid,
                    "cid": 12345,
                    "page": 1,
                    "title": "测试曲目",
                    "artist": "测试歌手",
                    "cover": cover,
                    "duration": 210,
                    "sourceUrl": format!("https://www.bilibili.com/video/{bvid}")
                }],
                "newPlaylistName": "导入歌单"
            }),
        )
        .await;
    assert_eq!(status, 200);
    let added = imported["added"].as_array().expect("added 数组");
    assert_eq!(added.len(), 1);
    let track = &added[0];
    let track_id = track["id"].as_str().expect("track id").to_string();
    assert!(track_id.starts_with("tr_"));
    assert_eq!(track["title"], "测试曲目");
    assert_eq!(track["artist"], "测试歌手");
    assert_eq!(track["cached"], false);
    assert_eq!(track["caching"], false);
    assert_eq!(track["coverProxy"], format!("/api/cover/{track_id}"));
    assert_eq!(track["favorite"], false);
    assert_eq!(track["trimStart"], 0.0);
    assert_eq!(track["trimEnd"], 0.0);
    assert_eq!(track["playCount"], 0);
    assert_eq!(imported["playlist"]["name"], "导入歌单");
    assert_eq!(imported["playlist"]["trackIds"], json!([track_id]));

    // 同 bvid + cid 重复导入复用既有曲目。
    let (status, duplicate) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": bvid,
                "cid": 12345,
                "title": "重复条目",
                "artist": "忽略"
            }]}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(duplicate["added"].as_array().unwrap().len(), 1);
    assert_eq!(duplicate["added"][0]["id"], track_id.as_str());
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 1);

    let (status, _) = env.post_json("/api/tracks/import", json!({"items": []})).await;
    assert_eq!(status, 400);

    let (status, patched) = env
        .patch_json(
            &format!("/api/tracks/{track_id}"),
            json!({
                "title": "改名曲目",
                "artist": "新歌手",
                "favorite": true,
                "trimStart": 1.5,
                "trimEnd": 205.0,
                "playCount": 3,
                "lyricOffset": -0.5,
                "cover": "https://example.invalid/ignored.jpg"
            }),
        )
        .await;
    assert_eq!(status, 200);
    let patched_track = &patched["track"];
    assert_eq!(patched_track["title"], "改名曲目");
    assert_eq!(patched_track["artist"], "新歌手");
    assert_eq!(patched_track["favorite"], true);
    assert_eq!(patched_track["trimStart"], 1.5);
    assert_eq!(patched_track["trimEnd"], 205.0);
    assert_eq!(patched_track["playCount"], 3);
    assert_eq!(patched_track["lyricOffset"], -0.5);
    assert_eq!(patched_track["cover"], cover);
    assert_eq!(
        env.patch_json("/api/tracks/tr_missing", json!({"title": "x"})).await.0,
        404
    );

    // 原子写盘：library.json 直接反映 PATCH，且不残留 library*.tmp。
    let library_file = env.library_file();
    assert!(library_file.is_file());
    let names: Vec<String> = std::fs::read_dir(env.data_dir())
        .expect("读取数据目录")
        .map(|entry| entry.expect("目录项").file_name().to_string_lossy().to_string())
        .collect();
    assert!(!names.iter().any(|name| name.starts_with("library") && name.ends_with(".tmp")));
    let raw: Value = serde_json::from_str(&std::fs::read_to_string(&library_file).unwrap()).unwrap();
    assert_eq!(raw["version"], 1);
    let stored = raw["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|item| item["id"] == track_id.as_str())
        .expect("磁盘槽位");
    assert_eq!(stored["title"], "改名曲目");
    assert_eq!(stored["favorite"], true);

    let (status, deleted) = env.delete_json(&format!("/api/tracks/{track_id}")).await;
    assert_eq!(status, 200);
    assert_eq!(deleted["ok"], true);
    assert!(deleted.get("cache").is_some());
    let (_, library_after) = env.get_json("/api/library").await;
    assert_eq!(library_after["tracks"], json!([]));
    assert_eq!(library_after["playlists"][0]["trackIds"], json!([]));
    assert_eq!(env.delete_json(&format!("/api/tracks/{track_id}")).await.0, 404);
    let disk_after: Value = serde_json::from_str(&std::fs::read_to_string(&library_file).unwrap()).unwrap();
    assert_eq!(disk_after["tracks"], json!([]));
    assert_eq!(disk_after["playlists"][0]["trackIds"], json!([]));
}

#[tokio::test]
async fn baseline_playlist_crud_parity() {
    let env = TestLayout::new("baseline-playlist-crud")
        .start(|config| config)
        .await;

    let (status, _) = env.post_json("/api/playlists", json!({"name": "   "})).await;
    assert_eq!(status, 400);

    let (status, created) = env.post_json("/api/playlists", json!({"name": "通勤歌单"})).await;
    assert_eq!(status, 200);
    let playlist = &created["playlist"];
    let playlist_id = playlist["id"].as_str().unwrap().to_string();
    assert!(playlist_id.starts_with("pl_"));
    assert_eq!(playlist["name"], "通勤歌单");
    assert_eq!(playlist["trackIds"], json!([]));
    assert!(playlist["createdAt"].is_i64(), "createdAt 必须是整数时间戳");

    let (status, patched) = env
        .patch_json(
            &format!("/api/playlists/{playlist_id}"),
            json!({"name": "夜跑歌单", "addTrackId": "tr_a", "removeTrackId": "tr_missing"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(patched["playlist"]["name"], "夜跑歌单");
    assert_eq!(patched["playlist"]["trackIds"], json!(["tr_a"]));

    let (_, repeated) = env
        .patch_json(&format!("/api/playlists/{playlist_id}"), json!({"addTrackId": "tr_a"}))
        .await;
    assert_eq!(repeated["playlist"]["trackIds"], json!(["tr_a"]));
    let (_, removed) = env
        .patch_json(&format!("/api/playlists/{playlist_id}"), json!({"removeTrackId": "tr_a"}))
        .await;
    assert_eq!(removed["playlist"]["trackIds"], json!([]));
    assert_eq!(
        env.patch_json("/api/playlists/pl_missing", json!({"name": "不存在"})).await.0,
        404
    );

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["playlists"].as_array().unwrap().len(), 1);
    assert_eq!(library["playlists"][0]["name"], "夜跑歌单");

    let (status, deleted) = env.delete_json(&format!("/api/playlists/{playlist_id}")).await;
    assert_eq!(status, 200);
    assert_eq!(deleted, json!({"ok": true}));
    assert_eq!((env.get_json("/api/library").await).1["playlists"], json!([]));
    assert_eq!(env.delete_json("/api/playlists/pl_missing").await.0, 200);
}

#[tokio::test]
async fn baseline_settings_and_cache_clear_parity() {
    let env = TestLayout::new("baseline-settings-cache")
        .start(|config| config)
        .await;
    let cache_dir = env.audio_cache_dir();
    std::fs::create_dir_all(&cache_dir).unwrap();
    let cache_file = cache_dir.join("tr_demo.m4a");
    let part_file = cache_dir.join("tr_demo.m4a.part");
    std::fs::write(&cache_file, vec![b'x'; 128]).unwrap();
    std::fs::write(&part_file, b"p").unwrap();

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["cache"], json!({"cachedCount": 1, "cachedBytes": 128}));

    let (status, data) = env
        .patch_json(
            "/api/settings",
            json!({
                "volume": 0.5,
                "playMode": "loop",
                "visualizer": true,
                "enableHiRes": false,
                "maxCacheMB": 1000
            }),
        )
        .await;
    assert_eq!(status, 200);
    let settings = &data["settings"];
    assert_eq!(settings["volume"], 0.5);
    assert_eq!(settings["playMode"], "loop");
    assert_eq!(settings["visualizer"], true);
    assert_eq!(settings["enableHiRes"], false);
    assert_eq!(settings["maxCacheMB"], 1000);
    assert_eq!(settings["autoCache"], true);
    assert_eq!(data["cache"], json!({"cachedCount": 1, "cachedBytes": 128}));
    let (_, library_after) = env.get_json("/api/library").await;
    assert_eq!(library_after["settings"]["volume"], 0.5);
    assert_eq!(library_after["settings"]["playMode"], "loop");

    let (status, zero) = env.patch_json("/api/settings", json!({"maxCacheMB": 0})).await;
    assert_eq!(status, 200);
    assert_eq!(zero["settings"]["maxCacheMB"], 0);
    assert_eq!(zero["settings"]["autoCache"], false);
    assert_eq!(zero["cache"], json!({"cachedCount": 0, "cachedBytes": 0}));
    assert!(!cache_file.exists());

    std::fs::write(&cache_file, vec![b'y'; 64]).unwrap();
    std::fs::write(&part_file, b"p").unwrap();
    let (status, cleared) = env.post_json("/api/cache/clear", json!({})).await;
    assert_eq!(status, 200);
    assert_eq!(cleared, json!({"ok": true, "cache": {"cachedCount": 0, "cachedBytes": 0}}));
    assert!(!cache_file.exists());
    // BW-023：近 5 分钟内的活跃 .part 必须保留；陈旧（>5 分钟）的 .part 才被清理。
    assert!(part_file.exists(), "fresh .part must be preserved by clear_audio_cache");
    let stale_time = std::time::SystemTime::now() - std::time::Duration::from_secs(600);
    std::fs::OpenOptions::new()
        .write(true)
        .open(&part_file)
        .unwrap()
        .set_modified(stale_time)
        .unwrap();
    let (status, _) = env.post_json("/api/cache/clear", json!({})).await;
    assert_eq!(status, 200);
    assert!(!part_file.exists(), "stale .part must be cleaned by clear_audio_cache");

    let disk: Value = serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["settings"]["volume"], 0.5);
    assert_eq!(disk["settings"]["maxCacheMB"], 0);
    assert_eq!(disk["settings"]["autoCache"], false);
}

#[tokio::test]
async fn baseline_open_external_and_img_proxy_blocking_parity() {
    let env = TestLayout::new("baseline-blocking")
        .start(|config| config)
        .await;

    // 外链危险协议 + 控制字符一律 400（test_open_external_rejects_unsafe_schemes /
    // test_rust_open_external_rejects_control_characters）。
    for url in [
        "javascript:alert(1)",
        "file:///C:/Windows/win.ini",
        "data:text/html,<script>alert(1)</script>",
        "ftp://example.com/file",
        "https://",
        "/relative/path",
        "",
        "https://www.bilibili.com/video/BV1xx411c7mD\r\n&calc.exe",
        "https://www.bilibili.com/video/BV1xx411c7mD\tfoo",
    ] {
        let (status, body) = env.post_json("/api/open_external", json!({"url": url})).await;
        assert_eq!(status, 400, "url={url:?}");
        assert!(body["error"].is_string(), "url={url:?}");
    }

    // 图片代理：缺参 400；非 hdslb 白名单主机与私网/回环地址 403
    // （test_img_proxy_rejects_non_hdslb_hosts / test_rust_img_proxy_rejects_insecure_http_and_private_ips）。
    let response = env.auth(env.client.get(env.url("/api/img_proxy"))).send().await.expect("请求图片代理");
    assert_eq!(response.status().as_u16(), 400);
    for url in [
        "https://example.com/cover.jpg",
        "http://127.0.0.1:8080/internal.png",
        "https://evil.hdslb.com.example.org/cover.jpg",
        "http://i0.hdslb.com/bfs/archive/insecure.jpg",
        "https://127.0.0.1/secret.jpg",
        "https://169.254.169.254/latest/meta-data/",
        "https://localhost/secret.jpg",
    ] {
        let mut proxy_url = url::Url::parse(&env.url("/api/img_proxy")).unwrap();
        proxy_url.query_pairs_mut().append_pair("url", url);
        let response = env.auth(env.client.get(proxy_url)).send().await.expect("请求图片代理");
        assert_eq!(response.status().as_u16(), 403, "url={url}");
    }
}

#[tokio::test]
async fn baseline_session_token_auth_matrix_parity() {
    let env = TestLayout::new("baseline-auth-matrix")
        .start(|config| config)
        .await;

    // 无令牌访问受保护端点一律 401 + JSON 错误体（test_rust_auth_rejects_missing_or_invalid_session_token）。
    for (method, path, body) in [
        (Method::GET, "/api/health", None),
        (Method::GET, "/api/library", None),
        (Method::POST, "/api/playlists", Some(json!({"name": "未授权歌单"}))),
        (Method::PATCH, "/api/settings", Some(json!({"volume": 0.4}))),
        (Method::GET, "/api/img_proxy", None),
    ] {
        let mut request = env.client.request(method, env.url(path));
        if let Some(body) = body {
            request = request.json(&body);
        }
        let response = request.send().await.expect("无令牌请求");
        assert_eq!(response.status().as_u16(), 401, "path={path}");
        let payload: Value = response.json().await.expect("解析 401 JSON");
        assert!(payload["error"].is_string(), "path={path}");
    }

    let invalid_token = "0".repeat(64);
    assert_eq!(
        env.client
            .get(env.url("/api/library"))
            .header("X-BiliWave-Token", &invalid_token)
            .send()
            .await
            .unwrap()
            .status()
            .as_u16(),
        401
    );
    assert_eq!(
        env.client
            .get(env.url(&format!("/api/library?token={invalid_token}")))
            .send()
            .await
            .unwrap()
            .status()
            .as_u16(),
        401
    );

    // 非法跨域 Origin 的预检与写请求 403 且不回显 Access-Control-Allow-Origin。
    let preflight = env
        .client
        .request(Method::OPTIONS, env.url("/api/library"))
        .header(header::ORIGIN, "https://evil.example")
        .send()
        .await
        .unwrap();
    assert_eq!(preflight.status().as_u16(), 403);
    assert!(preflight.headers().get("access-control-allow-origin").is_none());
    let evil_write = env
        .client
        .post(env.url("/api/playlists"))
        .header(header::ORIGIN, "https://evil.example")
        .json(&json!({"name": "跨站歌单"}))
        .send()
        .await
        .unwrap();
    assert_eq!(evil_write.status().as_u16(), 403);
    assert!(evil_write.headers().get("access-control-allow-origin").is_none());
}

#[tokio::test]
async fn baseline_clean_names_and_play_count_patch_parity() {
    let env = TestLayout::new("baseline-clean-names")
        .start(|config| config)
        .await;
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": "BV1xx411c7mD",
                    "cid": 24680,
                    "page": 1,
                    "title": "【Hi-Res无损】《晴天》- 周杰伦",
                    "artist": "未知歌手",
                    "duration": 269
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    let (status, cleaned) = env
        .post_json("/api/tracks/clean_names", json!({"ids": [track_id]}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(cleaned["changed"], 1);

    let (status, patched) = env
        .patch_json(&format!("/api/tracks/{track_id}"), json!({"playCount": 7}))
        .await;
    assert_eq!(status, 200);
    let track = &patched["track"];
    assert_eq!(track["title"], "晴天");
    assert_eq!(track["artist"], "周杰伦");
    assert_eq!(track["playCount"], 7);
}

#[tokio::test]
async fn baseline_settings_validation_hardening_parity() {
    let env = TestLayout::new("baseline-settings-validation")
        .start(|config| config)
        .await;

    for bad_path in [
        r"\\attacker\share\yt-dlp.exe".to_string(),
        env.data_dir().join("evil.cmd").to_string_lossy().to_string(),
        env.data_dir().join("not-ytdlp.exe").to_string_lossy().to_string(),
    ] {
        let (status, _) = env.patch_json("/api/settings", json!({"ytDlpPath": bad_path})).await;
        assert_eq!(status, 400, "ytDlpPath={bad_path}");
    }

    let (status, clamped) = env
        .patch_json("/api/settings", json!({"volume": 9.5, "playMode": "sequence"}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(clamped["settings"]["volume"], 1.0);
    assert_eq!(clamped["settings"]["playMode"], "list_loop");

    let (status, created) = env.post_json("/api/playlists", json!({"name": "校验歌单"})).await;
    assert_eq!(status, 200);
    let playlist_id = created["playlist"]["id"].as_str().unwrap().to_string();
    let (status, _) = env
        .patch_json(&format!("/api/playlists/{playlist_id}"), json!({"addTrackId": "   "}))
        .await;
    assert_eq!(status, 400);
}

#[tokio::test]
async fn baseline_degraded_corrupt_library_protection_parity() {
    let layout = TestLayout::new("baseline-corrupt-library");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    let corrupt_raw = "{corrupt-contract-library-json";
    std::fs::write(layout.data_dir.join("library.json"), corrupt_raw).unwrap();
    let env = layout.start(|config| config).await;

    let (_, health) = env.get_json("/api/health").await;
    assert_eq!(health["degradedFromCorrupt"], true);
    assert!(health["corruptBackupPath"].as_str().unwrap_or("").contains("library.json.corrupt."));

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["degradedFromCorrupt"], true);
    assert_eq!(library["tracks"], json!([]));

    let (status, _) = env.post_json("/api/playlists", json!({"name": "阻断写入"})).await;
    assert_eq!(status, 400);
    assert_eq!(std::fs::read_to_string(env.library_file()).unwrap(), corrupt_raw);

    let (status, unlocked) = env
        .patch_json("/api/settings", json!({"acknowledgeCorruptLibrary": true}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(unlocked["degradedFromCorrupt"], false);

    let (status, created) = env.post_json("/api/playlists", json!({"name": "解锁后歌单"})).await;
    assert_eq!(status, 200);
    assert_eq!(created["playlist"]["name"], "解锁后歌单");
}

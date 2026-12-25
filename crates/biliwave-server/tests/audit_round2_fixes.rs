//! BW-004/006/015/024/025/027/028/029/031/053/055/057/068 服务端修复回归测试。

mod common;

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::body::Body;
use axum::http::{header, StatusCode};
use axum::response::Response;
use biliwave_core::BiliEndpoints;
use common::{
    json_response, nav_payload, range_response, text_response, wait_until, MockServer, TestLayout,
};
use serde_json::{json, Value};

fn test_bvid() -> &'static str {
    "BV1xx411c7mD"
}

fn redirect_response(location: &str) -> Response {
    let mut response = Response::new(Body::empty());
    *response.status_mut() = StatusCode::FOUND;
    response
        .headers_mut()
        .insert(header::LOCATION, header::HeaderValue::from_str(location).unwrap());
    response
}

fn audio_playurl(base: &str, path: &str) -> Value {
    json!({
        "code": 0,
        "data": {
            "quality": 80,
            "accept_quality": [80],
            "accept_description": ["1080P 高清"],
            "dash": {"audio": [{
                "id": 30280,
                "bandwidth": 132000,
                "baseUrl": format!("{base}{path}")
            }]}
        }
    })
}

#[tokio::test]
async fn bw004_preview_stream_never_spawns_background_cache_and_sets_preview_header() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x33u8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            let mut payload = audio_playurl(&base, "/media/preview.m4a");
            payload["data"]["is_preview"] = json!(1);
            json_response(200, payload)
        }
        "/media/preview.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw004-preview-guard")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "试看流",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();

    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(response.headers().get("x-biliwave-preview").unwrap(), "1");
    let _ = response.bytes().await.unwrap();

    // 等后台窗口确认：is_preview 不得触发 spawn_background_cache，不得产生 .m4a/.part。
    tokio::time::sleep(Duration::from_millis(250)).await;
    let audio_files = std::fs::read_dir(env.audio_cache_dir())
        .map(|entries| entries.filter_map(Result::ok).count())
        .unwrap_or(0);
    assert_eq!(audio_files, 0, "BW-004: 试看流绝不能写 .m4a 缓存");

    // 保留 preview 通道同样带 X-BiliWave-Preview 头。
    let preview_resp = env
        .auth(env.client.get(env.url(
            "/api/stream/preview?bvid=BV1PREVIEW01&cid=12345&qn=0&hires=1",
        )))
        .send()
        .await
        .unwrap();
    assert_eq!(preview_resp.status().as_u16(), 200);
    assert_eq!(preview_resp.headers().get("x-biliwave-preview").unwrap(), "1");
    let _ = preview_resp.bytes().await.unwrap();
}

#[tokio::test]
async fn bw024_background_cache_enforces_hard_byte_cap_and_deletes_part() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let big: Arc<Vec<u8>> = Arc::new(vec![0x5Au8; 1_100_000]);
    let big_for_mock = big.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(200, audio_playurl(&base, "/media/big.m4a"))
        }
        "/media/big.m4a" => range_response(big_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw024-cap")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let _ = env
        .patch_json("/api/settings", json!({"maxCacheMB": 1}))
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "超限缓存",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();

    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 206);
    let _ = response.bytes().await.unwrap();

    assert!(
        wait_until(Duration::from_secs(3), || mock.count_path("/media/big.m4a") >= 2).await,
        "后台缓存应已启动"
    );
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(
        !env.audio_cache_dir().join(format!("{tid}.m4a")).exists(),
        "BW-024: 超过 min(max_cache_mb,512MB) 硬上限必须中止且不落盘"
    );
    assert!(
        !env.audio_cache_dir().join(format!("{tid}.m4a.part")).exists(),
        "BW-024: 超限中止后必须删除 .part"
    );
}

#[tokio::test]
async fn bw024_external_background_cache_validates_each_redirect_hop() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x44u8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/frontend/finger/spi" => json_response(
            200,
            json!({"code": 0, "data": {"b_3": "SPIBUV3", "b_4": "SPIBUV4"}}),
        ),
        "/media/replay.m4a" => {
            if request.header("range").is_some() {
                range_response(audio_for_mock.as_ref(), request, "audio/mp4")
            } else {
                let base = media_base_for_mock.lock().unwrap().clone();
                // 背景缓存（无 Range）时重定向到非白名单 localhost 明文地址。
                let host = base.replace("http://127.0.0.1", "http://localhost");
                redirect_response(&format!("{host}/media/private.m4a"))
            }
        }
        "/media/private.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();

    let tools = common::TempDir::new("bw024-ytdlp");
    let exe = build_fake_ytdlp(&tools);
    let fixture = tools.path().join("fixture.json");
    std::fs::write(
        &fixture,
        serde_json::to_string(&json!({
            "title": "外部重定向",
            "uploader": "UP",
            "duration": 10,
            "url": format!("{}/media/replay.m4a", mock.base_url)
        }))
        .unwrap(),
    )
    .unwrap();

    let env = TestLayout::new("bw024-external-safe")
        .start(move |config| {
            config
                .with_yt_dlp_path(Some(exe))
                .with_img_proxy_allowed_hosts(vec!["127.0.0.1".to_string()])
                .with_img_proxy_allow_insecure_for_tests(true)
        })
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "ytdlp",
                "title": "外部重定向",
                "artist": "UP",
                "sourceUrl": "https://example.com/watch?v=1",
                "duration": 10
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .header(header::RANGE, "bytes=0-511")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 206);
    let _ = response.bytes().await.unwrap();
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert_eq!(
        mock.count_path("/media/private.m4a"),
        0,
        "BW-024: 后台缓存不得跟随重定向到非白名单/明文 localhost 目标"
    );
}

#[tokio::test]
async fn bw027_disable_hires_and_low_qn_still_use_normal_m4a_cache() {
    let env = TestLayout::new("bw027-cache-decouple").start(|config| config).await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "缓存解耦",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    let cache_file = env.audio_cache_dir().join(format!("{tid}.m4a"));
    std::fs::create_dir_all(env.audio_cache_dir()).unwrap();
    std::fs::write(&cache_file, vec![0x11u8; 8192]).unwrap();
    let _ = env
        .patch_json(
            "/api/settings",
            json!({"enableHiRes": false, "preferredQn": 64, "maxCacheMB": 500}),
        )
        .await;

    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(response.headers().get("x-biliwave-cache").unwrap(), "HIT");
    assert_eq!(response.bytes().await.unwrap().len(), 8192);

    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}?qn=64&hires=0"))))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(response.headers().get("x-biliwave-cache").unwrap(), "HIT");
}

#[tokio::test]
async fn bw028_cached_m4a_returns_immediately_even_when_upstream_is_unreachable() {
    // 指向必然不可达的端口：旧同步 VIP 升级探测会在此阻塞/失败。
    let dead = "http://127.0.0.1:1".to_string();
    let endpoints = BiliEndpoints::new(dead.clone(), dead);
    let env = TestLayout::new("bw028-zero-block")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let _ = env
        .patch_json(
            "/api/settings",
            json!({"user": {"mid": 1, "uname": "VIP", "vipStatus": 1}, "enableHiRes": true}),
        )
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "断网秒播",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    std::fs::create_dir_all(env.audio_cache_dir()).unwrap();
    std::fs::write(env.audio_cache_dir().join(format!("{tid}.m4a")), vec![0x22u8; 6000]).unwrap();

    let started = Instant::now();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .send()
        .await
        .unwrap();
    let elapsed = started.elapsed();
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(response.headers().get("x-biliwave-cache").unwrap(), "HIT");
    assert_eq!(response.bytes().await.unwrap().len(), 6000);
    assert!(elapsed < Duration::from_secs(1), "BW-028: cached .m4a must return immediately: {elapsed:?}");
}

#[tokio::test]
async fn bw029_retry_query_forces_stream_url_refresh_on_stream_and_preview() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x66u8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(200, audio_playurl(&base, "/media/retry.m4a"))
        }
        "/media/retry.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw029-retry")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    // 关闭后台落盘缓存，避免快速环境下首次拉流落盘导致第三次 ?retry=1 命中本地文件跳过上游重解析。
    let (status, _) = env.patch_json("/api/settings", json!({"autoCache": false})).await;
    assert_eq!(status, 200);
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "重试",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    let url = format!("/api/stream/{tid}?qn=0&hires=1");
    let _ = env.auth(env.client.get(env.url(&url))).send().await.unwrap().bytes().await.unwrap();
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 1);
    let _ = env.auth(env.client.get(env.url(&url))).send().await.unwrap().bytes().await.unwrap();
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 1);
    let _ = env
        .auth(env.client.get(env.url(&format!("{url}&retry=1"))))
        .send()
        .await
        .unwrap()
        .bytes()
        .await
        .unwrap();
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 2, "?retry=1 必须 force_refresh");

    let preview = "/api/stream/preview?bvid=BV1RETRY0001&cid=55555&qn=0&hires=1";
    let _ = env.auth(env.client.get(env.url(preview))).send().await.unwrap().bytes().await.unwrap();
    let before = mock.count_path("/x/player/wbi/playurl");
    let _ = env.auth(env.client.get(env.url(preview))).send().await.unwrap().bytes().await.unwrap();
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), before);
    let _ = env
        .auth(env.client.get(env.url(&format!("{preview}&retry=1"))))
        .send()
        .await
        .unwrap()
        .bytes()
        .await
        .unwrap();
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), before + 1);
}

fn build_fake_ytdlp(tools: &common::TempDir) -> std::path::PathBuf {
    #[cfg(windows)]
    {
        let src = tools.path().join("fake_ytdlp.rs");
        let exe = tools.path().join("yt-dlp.exe");
        std::fs::write(
            &src,
            r#"fn main() {
    let dir = std::env::current_exe().unwrap().parent().unwrap().to_path_buf();
    let content = std::fs::read_to_string(dir.join("fixture.json")).unwrap();
    let mut f = std::fs::OpenOptions::new().create(true).append(true).open(dir.join("calls.txt")).unwrap();
    use std::io::Write;
    let _ = writeln!(f, "call");
    print!("{content}");
}
"#,
        )
        .unwrap();
        let rustc = std::env::var("RUSTC").unwrap_or_else(|_| "rustc".to_string());
        let compiled = std::process::Command::new(rustc)
            .arg(&src)
            .arg("-o")
            .arg(&exe)
            .status()
            .expect("compile fake yt-dlp.exe");
        assert!(compiled.success());
        exe
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let path = tools.path().join("yt-dlp");
        std::fs::write(
            &path,
            "#!/bin/sh\nprintf 'call\\n' >> \"$(dirname \"$0\")/calls.txt\"\ncat \"$(dirname \"$0\")/fixture.json\"\n",
        )
        .unwrap();
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o755)).unwrap();
        path
    }
}

fn ytdlp_call_count(tools: &common::TempDir) -> usize {
    std::fs::read_to_string(tools.path().join("calls.txt"))
        .map(|text| text.lines().count())
        .unwrap_or(0)
}

#[tokio::test]
async fn bw031_ytdlp_direct_url_cache_avoids_respawn_and_handles_requested_formats() {
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x77u8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/media/ext.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    let tools = common::TempDir::new("bw031-ytdlp");
    let exe = build_fake_ytdlp(&tools);
    std::fs::write(
        tools.path().join("fixture.json"),
        serde_json::to_string(&json!({
            "title": "外部缓存",
            "uploader": "UP",
            "duration": 10,
            "requested_formats": [{"url": format!("{}/media/ext.m4a", mock.base_url)}]
        }))
        .unwrap(),
    )
    .unwrap();
    let env = TestLayout::new("bw031-ytdlp-cache")
        .start(move |config| {
            config
                .with_yt_dlp_path(Some(exe))
                .with_img_proxy_allowed_hosts(vec!["127.0.0.1".to_string()])
                .with_img_proxy_allow_insecure_for_tests(true)
        })
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "ytdlp",
                "title": "外部缓存",
                "artist": "UP",
                "sourceUrl": "https://example.com/watch?v=1",
                "duration": 10
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .header(header::RANGE, "bytes=0-255")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 206);
    let _ = response.bytes().await.unwrap();
    assert_eq!(ytdlp_call_count(&tools), 1);
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .header(header::RANGE, "bytes=256-511")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 206);
    let _ = response.bytes().await.unwrap();
    assert_eq!(ytdlp_call_count(&tools), 1, "BW-031: 5 分钟 TTL 缓存内不得重复 spawn yt-dlp");
}

#[tokio::test]
async fn bw053_import_cid_backfill_aligns_with_item_page() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/web-interface/view" => json_response(
            200,
            json!({"code": 0, "data": {
                "bvid": test_bvid(),
                "title": "多P视频",
                "pic": "",
                "duration": 200,
                "owner": {"name": "UP"},
                "pages": [
                    {"page": 1, "cid": 111, "part": "P1", "duration": 100},
                    {"page": 2, "cid": 222, "part": "P2", "duration": 100}
                ]
            }}),
        ),
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw053-cid-page")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 0,
                "page": 2,
                "title": "自定义标题",
                "artist": "UP",
                "duration": 100
            }]}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(imported["added"][0]["cid"], 222, "BW-053: cid 必须按 item.page 对齐分 P");
    assert_eq!(imported["added"][0]["page"], 2);
}

#[tokio::test]
async fn bw055_fav_items_all_exposes_truncated_flag() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/v3/fav/resource/list" => {
            let page = request.query_param("pn").unwrap_or("1").parse::<i64>().unwrap_or(1);
            let medias: Vec<Value> = (0..20)
                .map(|i| json!({
                    "bvid": format!("BVTRUNC{page:03}{i:02}"),
                    "title": format!("条目 {page}-{i}"),
                    "cover": "",
                    "upper": {"name": "UP"},
                    "duration": 60,
                    "attr": 0
                }))
                .collect();
            json_response(200, json!({"code": 0, "data": {"medias": medias, "has_more": true}}))
        }
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw055-truncated")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let (status, body) = env.get_json("/api/fav/items?media_id=1&all=1").await;
    assert_eq!(status, 200);
    assert_eq!(body["truncated"], true, "BW-055: 50 页硬截断必须暴露 truncated 标记");
    assert_eq!(body["hasMore"], false);
    assert_eq!(mock.count_path("/x/v3/fav/resource/list"), 50);
}

#[tokio::test]
async fn bw068_upload_local_accepts_webm_and_reports_duplicate_audio() {
    let env = TestLayout::new("bw068-local-upload")
        .start(|config| config)
        .await;
    let payload = vec![0x99u8; 2048];
    let first = env
        .auth(env.client.post(env.url("/api/tracks/upload_local")))
        .multipart(
            reqwest::multipart::Form::new().part(
                "files",
                reqwest::multipart::Part::bytes(payload.clone()).file_name("song.webm"),
            ),
        )
        .send()
        .await
        .unwrap();
    assert_eq!(first.status().as_u16(), 200);
    let first_json: Value = first.json().await.unwrap();
    assert_eq!(first_json["added"].as_array().unwrap().len(), 1);
    assert_eq!(first_json["added"][0]["source"], "local");

    let second = env
        .auth(env.client.post(env.url("/api/tracks/upload_local")))
        .multipart(
            reqwest::multipart::Form::new().part(
                "files",
                reqwest::multipart::Part::bytes(payload).file_name("song-copy.webm"),
            ),
        )
        .send()
        .await
        .unwrap();
    assert_eq!(second.status().as_u16(), 200);
    let second_json: Value = second.json().await.unwrap();
    assert_eq!(second_json["added"].as_array().unwrap().len(), 0);
    assert_eq!(second_json["duplicateCount"], 1);
    assert_eq!(second_json["duplicates"][0], "song-copy.webm");
}

#[tokio::test]
async fn bw025_query_session_token_toggle_keeps_scoped_media_token_valid() {
    let env = TestLayout::new("bw025-token-toggle")
        .start(|config| config.with_allow_query_session_token(false))
        .await;
    let response = env
        .client
        .get(env.url("/api/stream/tr_missing"))
        .query(&[("token", env.token.as_str())])
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 401, "BW-025: 关闭主 token 查询回退");

    let session_token = biliwave_server::SessionToken::parse_hex(&env.token).unwrap();
    let scoped = biliwave_server::security::issue_media_token(
        &session_token,
        "/api/stream/tr_missing",
        600,
    );
    let response = env
        .client
        .get(env.url(&format!("/api/stream/tr_missing?token={scoped}")))
        .send()
        .await
        .unwrap();
    assert_ne!(response.status().as_u16(), 401, "BW-025: m1 短效令牌仍应可用");
}

#[tokio::test]
async fn bw006_flush_library_does_not_stop_server() {
    let env = TestLayout::new("bw006-flush").start(|config| config).await;
    env.handle.flush_library().expect("flush_library ok");
    let (status, _) = env.get_json("/api/health").await;
    assert_eq!(status, 200, "BW-006: flush_library 不得关闭服务");
}

#[tokio::test]
async fn bw015_cdn_proxy_reuses_shared_spi_buvid_headers() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x21u8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/frontend/finger/spi" => json_response(
            200,
            json!({"code": 0, "data": {"b_3": "SPIBUV3", "b_4": "SPIBUV4"}}),
        ),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(200, audio_playurl(&base, "/media/buvid.m4a"))
        }
        "/media/buvid.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw015-buvid-share")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "title": "指纹共享",
                "artist": "UP",
                "duration": 200
            }]}),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}?qn=0&hires=1"))))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status().as_u16(), 200);
    let cookie = mock
        .requests()
        .into_iter()
        .find(|request| request.path == "/media/buvid.m4a")
        .and_then(|request| request.header("cookie").map(str::to_string))
        .unwrap_or_default();
    assert!(
        cookie.contains("buvid3=SPIBUV3") && cookie.contains("buvid4=SPIBUV4"),
        "BW-015: CDN 代理应复用共享 SPI buvid3/buvid4 头，实际 cookie={cookie}"
    );
}

#[tokio::test]
async fn bw057_detach_cache_cancel_is_per_key_not_global() {
    // 删除一首只取消它自己 key 的 token：另一个不同 key 的在途下载不受影响。
    use futures_util::stream;

    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            let bvid = request.query_param("bvid").unwrap_or("").to_string();
            let path = if bvid == "BV1CANCEL0001" {
                "/media/one.m4a"
            } else {
                "/media/two.m4a"
            };
            json_response(200, audio_playurl(&base, path))
        }
        "/media/one.m4a" => {
            if request.header("range").is_some() {
                return range_response(&vec![0x11u8; 8192], request, "audio/mp4");
            }
            let body = stream::unfold(0u8, |step| async move {
                if step == 0 {
                    Some((Ok::<Vec<u8>, std::io::Error>(vec![0x11u8; 2048]), 1))
                } else {
                    tokio::time::sleep(Duration::from_secs(30)).await;
                    Some((Ok(vec![0x11u8; 1024]), 2))
                }
            });
            let mut response = Response::new(Body::from_stream(body));
            *response.status_mut() = StatusCode::OK;
            response.headers_mut().insert(
                header::CONTENT_TYPE,
                header::HeaderValue::from_static("audio/mp4"),
            );
            response
        }
        "/media/two.m4a" => {
            if request.header("range").is_some() {
                return range_response(&vec![0x22u8; 8192], request, "audio/mp4");
            }
            let body = stream::unfold(0u8, |step| async move {
                match step {
                    0 => Some((Ok::<Vec<u8>, std::io::Error>(vec![0x22u8; 2048]), 1)),
                    1 => {
                        tokio::time::sleep(Duration::from_millis(500)).await;
                        Some((Ok(vec![0x22u8; 6144]), 2))
                    }
                    _ => None,
                }
            });
            let mut response = Response::new(Body::from_stream(body));
            *response.status_mut() = StatusCode::OK;
            response.headers_mut().insert(
                header::CONTENT_TYPE,
                header::HeaderValue::from_static("audio/mp4"),
            );
            response
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bw057-per-key")
        .start(|config| config.with_endpoints(endpoints))
        .await;
    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [
                {"source": "bilibili", "bvid": "BV1CANCEL0001", "cid": 111, "title": "A", "artist": "UP", "duration": 200},
                {"source": "bilibili", "bvid": "BV1CANCEL0002", "cid": 222, "title": "B", "artist": "UP", "duration": 200}
            ]}),
        )
        .await;
    let first = imported["added"][0]["id"].as_str().unwrap().to_string();
    let second = imported["added"][1]["id"].as_str().unwrap().to_string();
    for id in [&first, &second] {
        let response = env
            .auth(env.client.get(env.url(&format!("/api/stream/{id}?qn=0&hires=1"))))
            .header(header::RANGE, "bytes=0-1023")
            .send()
            .await
            .unwrap();
        assert_eq!(response.status().as_u16(), 206);
        let _ = response.bytes().await.unwrap();
    }
    let part1 = env.audio_cache_dir().join(format!("{first}.m4a.part"));
    let part2 = env.audio_cache_dir().join(format!("{second}.m4a.part"));
    assert!(wait_until(Duration::from_secs(3), || part1.exists()).await);
    assert!(wait_until(Duration::from_secs(3), || part2.exists()).await);

    let (status, _) = env.delete_json(&format!("/api/tracks/{first}")).await;
    assert_eq!(status, 200);
    assert!(wait_until(Duration::from_secs(2), || !part1.exists()).await, "被删曲目自己的 .part 应被取消");
    assert!(part2.exists(), "BW-057: 其他曲目在途下载不得被误杀");
    assert!(
        wait_until(Duration::from_secs(3), || {
            env.audio_cache_dir().join(format!("{second}.m4a")).exists()
        })
        .await,
        "另一个曲目的后台缓存应不受影响正常落盘"
    );
}

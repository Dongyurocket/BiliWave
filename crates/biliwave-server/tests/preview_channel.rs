//! 保留 ID `preview` 的试听通道离线集成测试：
//! 复用既有 `/api/stream/{id}`、`/api/tracks/{id}/qualities`、`/api/tracks/{id}/lyrics`
//! 路由，验证 Range 200/206、HEAD 零上游、403/backup 重试、强制重解析，
//! 以及不写 `library.json`、不落盘音频缓存与自定义歌词。

mod common;

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::http::header;
use biliwave_core::{BiliEndpoints, LyricsEndpoints};
use common::{json_response, nav_payload, range_response, text_response, TestLayout, MockServer};
use serde_json::{json, Value};

#[tokio::test]
async fn preview_stream_qualities_and_lyrics_are_isolated_from_library_and_cache() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let refresh_calls = Arc::new(AtomicUsize::new(0));
    let refresh_calls_for_mock = refresh_calls.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new((0..8192).map(|index| (index % 251) as u8).collect());
    let audio_for_mock = audio_bytes.clone();

    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/web-interface/view" => {
            let bvid = request.query_param("bvid").unwrap_or("").to_string();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": bvid,
                        "title": "试听测试视频",
                        "pic": "http://i0.hdslb.com/bfs/archive/preview.jpg",
                        "duration": 240,
                        "owner": {"name": "试听UP"},
                        "cid": 22222,
                        "pages": [
                            {"page": 1, "cid": 22222, "part": "试听P1", "duration": 240}
                        ]
                    }
                }),
            )
        }
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            let cid = request.query_param("cid").unwrap_or("").to_string();
            let (audio_url, backup_urls) = match cid.as_str() {
                "33333" => (
                    format!("{base}/media/forbidden.m4a"),
                    vec![format!("{base}/media/backup_ok.m4a")],
                ),
                "44444" => {
                    let attempt = refresh_calls_for_mock.fetch_add(1, Ordering::SeqCst) + 1;
                    if attempt == 1 {
                        (
                            format!("{base}/media/forbidden.m4a"),
                            vec![format!("{base}/media/server_err.m4a")],
                        )
                    } else {
                        (format!("{base}/media/refreshed_ok.m4a"), Vec::new())
                    }
                }
                _ => (
                    format!("{base}/media/audio.m4a"),
                    vec![format!("{base}/media/backup.m4a")],
                ),
            };
            let mut audio = json!({
                "id": 30280,
                "bandwidth": 132000,
                "baseUrl": audio_url,
            });
            if !backup_urls.is_empty() {
                audio["backupUrl"] = json!(backup_urls);
            }
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P 高清"],
                        "dash": {"audio": [audio]}
                    }
                }),
            )
        }
        "/x/player/wbi/v2" => json_response(
            200,
            json!({"code": 0, "data": {"subtitle": {"subtitles": []}}}),
        ),
        "/api/search/get/web" => json_response(
            200,
            json!({
                "result": {
                    "songs": [{
                        "id": 111,
                        "name": "晴天",
                        "artists": [{"name": "周杰伦"}],
                        "duration": 240000
                    }]
                }
            }),
        ),
        "/api/song/lyric" => json_response(
            200,
            json!({
                "lrc": {
                    "lyric": "[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着\n[00:09.00]童年的荡秋千\n[00:13.00]随记忆一直晃到现在"
                },
                "tlyric": {"lyric": "[00:01.20]The little yellow flower"}
            }),
        ),
        "/api/search" => json_response(200, json!([])),
        "/media/audio.m4a" | "/media/backup_ok.m4a" | "/media/refreshed_ok.m4a" => {
            range_response(audio_for_mock.as_ref(), request, "audio/mp4")
        }
        "/media/forbidden.m4a" => text_response(403, "Forbidden"),
        "/media/server_err.m4a" => text_response(503, "Service Unavailable"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();

    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let lyrics_endpoints = LyricsEndpoints::new(
        mock.base_url.clone(),
        mock.base_url.clone(),
        mock.base_url.clone(),
    );
    let env = TestLayout::new("preview-channel")
        .start(|config| {
            config
                .with_endpoints(endpoints)
                .with_lyrics_endpoints(lyrics_endpoints)
        })
        .await;

    let library_path = env.library_file();
    let library_before = std::fs::read(&library_path).unwrap();

    // 缺少 bvid 的三种试听入口均返回 400。
    let (status, missing) = env.get_json("/api/stream/preview").await;
    assert_eq!(status, 400);
    assert_eq!(missing["error"], "缺少 bvid 参数");
    let (status, missing) = env.get_json("/api/tracks/preview/qualities").await;
    assert_eq!(status, 400);
    assert_eq!(missing["error"], "缺少 bvid 参数");
    let (status, missing) = env.get_json("/api/tracks/preview/lyrics").await;
    assert_eq!(status, 400);
    assert_eq!(missing["error"], "缺少 bvid 参数");

    // HEAD 仅返回元数据头，不触发 view/playurl 等任何上游请求。
    let head = env
        .auth(env.client.head(env.url("/api/stream/preview?bvid=BV1PREVIEW01&qn=0&hires=1")))
        .send()
        .await
        .expect("HEAD 试听流");
    assert_eq!(head.status().as_u16(), 200);
    assert_eq!(
        head.headers().get(header::CONTENT_TYPE).unwrap(),
        "audio/mp4"
    );
    assert_eq!(
        head.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert_eq!(head.headers().get("x-biliwave-cache").unwrap(), "MISS");
    assert!(head.bytes().await.unwrap().is_empty());
    assert_eq!(mock.count_path("/x/web-interface/view"), 0);
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 0);

    // GET 无 cid：先经 view 解析 cid，再透传 Range 返回 206，不触发后台缓存。
    let response = env
        .auth(env.client.get(env.url("/api/stream/preview?bvid=BV1PREVIEW01&qn=0&hires=1")))
        .header(header::RANGE, "bytes=0-1023")
        .send()
        .await
        .expect("试听 Range 请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(response.headers().get("x-biliwave-cache").unwrap(), "MISS");
    assert_eq!(
        response.headers().get("x-biliwave-quality").unwrap(),
        "AAC 132k"
    );
    assert_eq!(
        response.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 0-1023/8192"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "1024"
    );
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &audio_bytes[0..=1023]
    );
    assert_eq!(mock.count_path("/x/web-interface/view"), 1);
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 1);

    // 主链 403 时自动切换 backupUrls 返回 206。
    let response = env
        .auth(env.client.get(env.url(
            "/api/stream/preview?bvid=BV1PREVIEWFALLBACK&cid=33333&qn=0&hires=1",
        )))
        .header(header::RANGE, "bytes=0-255")
        .send()
        .await
        .expect("试听备用链请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &audio_bytes[0..=255]
    );
    assert!(mock.count_path("/media/forbidden.m4a") >= 1);
    assert!(mock.count_path("/media/backup_ok.m4a") >= 1);

    // 主链 403 + 备用链 503 时强制重解析 playurl 一次后成功。
    let response = env
        .auth(env.client.get(env.url(
            "/api/stream/preview?bvid=BV1PREVIEWREFRESH&cid=44444&qn=0&hires=1",
        )))
        .header(header::RANGE, "bytes=0-511")
        .send()
        .await
        .expect("试听强制重解析请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &audio_bytes[0..=511]
    );
    assert_eq!(
        refresh_calls.load(Ordering::SeqCst),
        2,
        "全部候选 403/5xx 后应强制重解析一次 playurl"
    );
    assert!(mock.count_path("/media/refreshed_ok.m4a") >= 1);

    // 试听音质：返回与正式曲目一致的档位 JSON，且不写库。
    let (status, qualities) = env
        .get_json("/api/tracks/preview/qualities?bvid=BV1PREVIEW01&cid=22222")
        .await;
    assert_eq!(status, 200);
    assert_eq!(qualities["activeQn"], 80);
    assert_eq!(qualities["preferredQn"], 0);
    assert_eq!(qualities["enableHiRes"], true);
    assert_eq!(qualities["audioQuality"], "AAC 132k");
    assert_eq!(qualities["hasFlac"], false);
    let quality_list = qualities["qualities"].as_array().unwrap();
    assert_eq!(quality_list.len(), 1);
    assert_eq!(quality_list[0]["qn"], 80);
    assert_eq!(quality_list[0]["label"], "1080P 高清");
    assert_eq!(quality_list[0]["vip"], false);

    // 试听歌词：临时内存曲目走多源匹配，返回双语歌词 JSON。
    let (status, preview_lyrics) = env
        .get_json(
            "/api/tracks/preview/lyrics?bvid=BV1PREVIEW01&cid=22222&title=晴天&artist=周杰伦",
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(preview_lyrics["source"], "晴天 · 周杰伦");
    assert_eq!(preview_lyrics["offset"], 0.0);
    let lines = preview_lyrics["lines"].as_array().unwrap();
    assert_eq!(lines.len(), 4);
    assert!(lines[0]["time"].is_number());
    assert_eq!(lines[0]["text"], "故事的小黄花");
    assert_eq!(lines[0]["trans"], "The little yellow flower");

    // 等待窗口确认无后台缓存任务；无音频缓存文件、无自定义歌词、library.json 字节零变化。
    tokio::time::sleep(Duration::from_millis(200)).await;
    let audio_cache_files = std::fs::read_dir(env.audio_cache_dir())
        .map(|entries| entries.filter_map(Result::ok).count())
        .unwrap_or(0);
    assert_eq!(audio_cache_files, 0, "试听不得落盘音频缓存");
    let custom_lyrics_files = std::fs::read_dir(env.cache_dir().join("lyrics"))
        .map(|entries| {
            entries
                .filter_map(Result::ok)
                .filter(|entry| {
                    entry
                        .file_name()
                        .to_string_lossy()
                        .ends_with(".custom.json")
                })
                .count()
        })
        .unwrap_or(0);
    assert_eq!(custom_lyrics_files, 0, "试听不得写入自定义歌词文件");
    let library_after = std::fs::read(&library_path).unwrap();
    assert_eq!(library_after, library_before, "library.json 不得有任何变化");
    let library_text = String::from_utf8(library_after).unwrap();
    assert!(!library_text.contains("preview_"));
    assert!(!library_text.contains("BV1PREVIEW01"));
    let (status, library) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(library["tracks"].as_array().unwrap().len(), 0);
    let _: Value = library;
}

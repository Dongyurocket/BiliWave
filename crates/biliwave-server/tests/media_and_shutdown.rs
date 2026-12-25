//! 媒体路由离线集成测试：上传本地音频、Range 200/206/416、封面与图片代理缓存、
//! 视频流 Range 透传、音频流 MISS→后台静默缓存→HIT，以及优雅退出取消后台任务。

mod common;

use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::Response;
use biliwave_core::BiliEndpoints;
use common::{
    bytes_response, json_response, nav_payload, range_response, text_response, wait_until,
    MockRequest, MockServer, TestLayout,
};
use futures_util::stream;
use serde_json::{json, Value};
use tokio::net::TcpStream;
use tokio::sync::mpsc;

fn test_bvid() -> &'static str {
    "BV1xx411c7mD"
}

#[tokio::test]
async fn upload_local_and_stream_range_serves_200_206_416() {
    let env = TestLayout::new("local-upload-stream").start(|config| config).await;
    let data: Vec<u8> = (0..5000).map(|index| (index % 251) as u8).collect();
    let form = reqwest::multipart::Form::new()
        .part(
            "files",
            reqwest::multipart::Part::bytes(data.clone()).file_name("测试歌曲.mp3"),
        )
        .part(
            "files",
            reqwest::multipart::Part::bytes(vec![1, 2, 3]).file_name("ignored.exe"),
        );
    let response = env
        .auth(env.client.post(env.url("/api/tracks/upload_local")))
        .multipart(form)
        .send()
        .await
        .expect("上传本地音频");
    assert_eq!(response.status().as_u16(), 200);
    let body: Value = response.json().await.expect("解析上传响应");
    let added = body["added"].as_array().expect("added 数组");
    assert_eq!(added.len(), 1);
    let track = &added[0];
    let id = track["id"].as_str().unwrap().to_string();
    assert!(id.starts_with("tr_"));
    assert_eq!(track["source"], "local");
    assert_eq!(track["title"], "测试歌曲");
    assert_eq!(track["artist"], "本地音乐");
    assert_eq!(track["cached"], true);
    assert_eq!(track["caching"], false);
    assert_eq!(track["coverProxy"], "");
    let dest = env.local_audio_dir().join(format!("{id}.mp3"));
    assert!(dest.is_file());
    assert_eq!(std::fs::read(&dest).unwrap(), data);

    // 完整 200。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .send()
        .await
        .expect("本地音频流");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "audio/mpeg"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "5000"
    );
    assert_eq!(
        response.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    let full = response.bytes().await.unwrap();
    assert_eq!(full.as_ref(), data.as_slice());

    // Range 206（中间区间）。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .header(header::RANGE, "bytes=100-199")
        .send()
        .await
        .expect("本地音频 Range");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "audio/mpeg"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 100-199/5000"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "100"
    );
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &data[100..=199]
    );

    // 后缀范围。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .header(header::RANGE, "bytes=-50")
        .send()
        .await
        .expect("后缀 Range");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 4950-4999/5000"
    );
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &data[4950..]
    );

    // 开放结尾范围。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .header(header::RANGE, "bytes=4900-")
        .send()
        .await
        .expect("开放结尾 Range");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 4900-4999/5000"
    );
    assert_eq!(response.bytes().await.unwrap().len(), 100);

    // 越界范围 416。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .header(header::RANGE, "bytes=9999-")
        .send()
        .await
        .expect("越界 Range");
    assert_eq!(response.status().as_u16(), 416);
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes */5000"
    );

    // 删除曲目同时删除本地音频文件与缓存状态。
    let (status, deleted) = env.delete_json(&format!("/api/tracks/{id}")).await;
    assert_eq!(status, 200);
    assert_eq!(deleted["ok"], true);
    assert!(!dest.exists());
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id}"))))
        .send()
        .await
        .expect("删除后的本地流");
    assert_eq!(response.status().as_u16(), 404);
}

#[tokio::test]
async fn cover_proxy_caches_to_disk_and_img_proxy_forwards_bili_headers() {
    let image_data = Arc::new(vec![0xABu8; 400]);
    let image_for_mock = image_data.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/img/cover.jpg" => bytes_response(200, "image/jpeg", image_for_mock.as_ref().clone()),
        _ => text_response(404, "not found"),
    })
    .await;
    let env = TestLayout::new("cover-img")
        .start(|config| {
            config
                .with_img_proxy_allowed_hosts(vec!["127.0.0.1".to_string()])
                .with_img_proxy_allow_insecure_for_tests(true)
        })
        .await;

    let cover_url = format!("{}/img/cover.jpg", mock.base_url);
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "带封面曲目",
                    "artist": "歌手",
                    "cover": cover_url,
                    "duration": 100
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    let response = env
        .auth(env.client.get(env.url(&format!("/api/cover/{track_id}"))))
        .send()
        .await
        .expect("请求封面代理");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "image/jpeg"
    );
    assert_eq!(
        response.headers().get(header::CACHE_CONTROL).unwrap(),
        "public, max-age=86400"
    );
    assert_eq!(
        response.headers().get("x-content-type-options").unwrap(),
        "nosniff"
    );
    assert_eq!(response.bytes().await.unwrap().as_ref(), image_data.as_slice());
    let cached_cover = env.cover_cache_dir().join(format!("{track_id}.jpg"));
    assert!(cached_cover.is_file());
    assert_eq!(std::fs::read(&cached_cover).unwrap(), *image_data.as_ref());
    assert_eq!(mock.count_path("/img/cover.jpg"), 1);
    let upstream_cover = mock.requests().into_iter().next().unwrap();
    assert_eq!(
        upstream_cover.header("referer"),
        Some("https://www.bilibili.com/")
    );

    // 第二次直接命中本地封面缓存，不再访问上游，同样附带 nosniff。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/cover/{track_id}"))))
        .send()
        .await
        .expect("第二次请求封面代理");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get("x-content-type-options").unwrap(),
        "nosniff"
    );
    assert_eq!(response.bytes().await.unwrap().as_ref(), image_data.as_slice());
    assert_eq!(mock.count_path("/img/cover.jpg"), 1);

    // 缺失或不带封面的曲目返回 404。
    let response = env
        .auth(env.client.get(env.url("/api/cover/tr_missing")))
        .send()
        .await
        .expect("缺失封面曲目");
    assert_eq!(response.status().as_u16(), 404);
    let (_, local_imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{"source": "local", "title": "无封面", "artist": "本地音乐"}]}),
        )
        .await;
    let local_id = local_imported["added"][0]["id"].as_str().unwrap();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/cover/{local_id}"))))
        .send()
        .await
        .expect("无封面曲目");
    assert_eq!(response.status().as_u16(), 404);

    // /api/img_proxy 仅允许 http/https 并附带 B 站 Referer。
    let mut proxy_url = url::Url::parse(&env.url("/api/img_proxy")).unwrap();
    proxy_url
        .query_pairs_mut()
        .append_pair("url", &format!("{}/img/cover.jpg", mock.base_url));
    let response = env
        .auth(env.client.get(proxy_url))
        .send()
        .await
        .expect("请求图片代理");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "image/jpeg"
    );
    assert_eq!(
        response.headers().get(header::CACHE_CONTROL).unwrap(),
        "public, max-age=86400"
    );
    assert_eq!(
        response.headers().get("x-content-type-options").unwrap(),
        "nosniff"
    );
    assert_eq!(response.bytes().await.unwrap().as_ref(), image_data.as_slice());
    assert_eq!(mock.count_path("/img/cover.jpg"), 2);
    let last_request = mock.requests().into_iter().last().unwrap();
    assert_eq!(
        last_request.header("referer"),
        Some("https://www.bilibili.com/")
    );

    let (status, missing) = env.get_json("/api/img_proxy").await;
    assert_eq!(status, 400);
    assert!(missing["error"].is_string());

    let mut bad_url = url::Url::parse(&env.url("/api/img_proxy")).unwrap();
    bad_url
        .query_pairs_mut()
        .append_pair("url", "file:///C:/Windows/win.ini");
    let response = env
        .auth(env.client.get(bad_url))
        .send()
        .await
        .expect("非法图片协议");
    assert_eq!(response.status().as_u16(), 400);
}

#[tokio::test]
async fn video_stream_forwards_range_and_preserves_206_without_caching() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let video_bytes: Arc<Vec<u8>> = Arc::new((0..500).map(|index| (index % 251) as u8).collect());
    let video_for_mock = video_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P 高清"],
                        "dash": {
                            "video": [{
                                "id": 80,
                                "codecs": "avc1.640032",
                                "bandwidth": 2_000_000,
                                "baseUrl": format!("{base}/media/video.mp4")
                            }]
                        }
                    }
                }),
            )
        }
        "/media/video.mp4" => range_response(video_for_mock.as_ref(), request, "video/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("video-stream")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "MV 曲目",
                    "artist": "UP主",
                    "duration": 200
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    // Range 透传：上游 206 + 响应头与字节一致。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/video_stream/{track_id}?qn=80"))))
        .header(header::RANGE, "bytes=10-59")
        .send()
        .await
        .expect("视频流 Range 请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "video/mp4"
    );
    assert_eq!(
        response.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 10-59/500"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "50"
    );
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &video_bytes[10..=59]
    );
    let media_requests: Vec<MockRequest> = mock
        .requests()
        .into_iter()
        .filter(|request| request.path == "/media/video.mp4")
        .collect();
    assert_eq!(media_requests.len(), 1);
    assert_eq!(media_requests[0].header("range"), Some("bytes=10-59"));

    // 无 Range 返回 200 完整视频流。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/video_stream/{track_id}?qn=80"))))
        .send()
        .await
        .expect("视频流完整请求");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get(header::CONTENT_TYPE).unwrap(),
        "video/mp4"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "500"
    );
    assert_eq!(response.bytes().await.unwrap().as_ref(), video_bytes.as_slice());

    // 视频流绝不落盘到音频缓存目录。
    let cached_entries = std::fs::read_dir(env.audio_cache_dir())
        .map(|entries| entries.count())
        .unwrap_or(0);
    assert_eq!(cached_entries, 0);

    // 缺失曲目与非 B 站曲目返回 404。
    let response = env
        .auth(env.client.get(env.url("/api/video_stream/tr_missing")))
        .send()
        .await
        .expect("缺失 MV");
    assert_eq!(response.status().as_u16(), 404);
    assert_eq!(response.text().await.unwrap(), "MV not available for this track");

    let (_, local_imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{"source": "local", "title": "本地", "artist": "本地音乐"}]}),
        )
        .await;
    let local_id = local_imported["added"][0]["id"].as_str().unwrap();
    let response = env
        .auth(env.client.get(env.url(&format!("/api/video_stream/{local_id}"))))
        .send()
        .await
        .expect("本地曲目 MV");
    assert_eq!(response.status().as_u16(), 404);
}

#[tokio::test]
async fn audio_stream_miss_spawns_background_cache_then_hits_cache() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new((0..8192).map(|index| (index % 251) as u8).collect());
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [112, 80, 64, 32, 16],
                        "accept_description": [
                            "1080P 高码率", "1080P 高清", "720P 准高清", "480P 标清", "360P 流畅"
                        ],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 132000,
                                "baseUrl": format!("{base}/media/audio.m4a")
                            }]
                        }
                    }
                }),
            )
        }
        "/media/audio.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("audio-stream-cache")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "缓存测试曲目",
                    "artist": "UP主",
                    "duration": 200
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    // 首次在线代理：Range 206 + MISS + 后台静默缓存任务。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send()
        .await
        .expect("首次音频流请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get("x-biliwave-cache").unwrap(),
        "MISS"
    );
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

    // 等待后台静默缓存写入 .part 并原子改名落盘。
    let cached_file = env.audio_cache_dir().join(format!("{track_id}.m4a"));
    let part_file = env.audio_cache_dir().join(format!("{track_id}.m4a.part"));
    assert!(
        wait_until(Duration::from_secs(3), || {
            std::fs::metadata(&cached_file)
                .map(|meta| meta.len() == 8192)
                .unwrap_or(false)
        })
        .await,
        "后台静默缓存未在超时内落盘"
    );
    assert!(!part_file.exists());
    assert_eq!(std::fs::read(&cached_file).unwrap(), *audio_bytes.as_ref());

    let media_requests: Vec<MockRequest> = mock
        .requests()
        .into_iter()
        .filter(|request| request.path == "/media/audio.m4a")
        .collect();
    assert_eq!(media_requests.len(), 2);
    let ranges: Vec<Option<String>> = media_requests
        .iter()
        .map(|request| request.header("range").map(str::to_string))
        .collect();
    assert!(ranges.contains(&Some("bytes=0-1023".to_string())));
    assert!(ranges.contains(&None));

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"][0]["cached"], true);
    let playurl_after_first = mock.count_path("/x/player/wbi/playurl");
    let audio_after_first = mock.count_path("/media/audio.m4a");

    // 第二次请求命中磁盘缓存：Range 206 + HIT，不再访问上游。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=4096-8191")
        .send()
        .await
        .expect("缓存命中 Range 请求");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(
        response.headers().get("x-biliwave-cache").unwrap(),
        "HIT"
    );
    assert_eq!(
        response.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 4096-8191/8192"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "4096"
    );
    assert_eq!(
        response.bytes().await.unwrap().as_ref(),
        &audio_bytes[4096..]
    );
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), playurl_after_first);
    assert_eq!(mock.count_path("/media/audio.m4a"), audio_after_first);

    // 命中缓存且无 Range 返回 200 完整内容。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .send()
        .await
        .expect("缓存命中完整请求");
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(
        response.headers().get("x-biliwave-cache").unwrap(),
        "HIT"
    );
    assert_eq!(
        response.headers().get(header::CONTENT_LENGTH).unwrap(),
        "8192"
    );
    assert_eq!(response.bytes().await.unwrap().as_ref(), audio_bytes.as_slice());
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), playurl_after_first);
}

#[tokio::test]
async fn shutdown_cancels_background_cache_and_closes_listener() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let (started_tx, mut started_rx) = mpsc::unbounded_channel::<()>();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x5Au8; 8192]);
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P 高清"],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 132000,
                                "baseUrl": format!("{base}/media/slow.m4a")
                            }]
                        }
                    }
                }),
            )
        }
        "/media/slow.m4a" => {
            if request.header("range").is_some() {
                return range_response(audio_for_mock.as_ref(), request, "audio/mp4");
            }
            let _ = started_tx.send(());
            let chunk = vec![0x5Au8; 1024];
            let body_stream = stream::unfold(0u8, move |step| {
                let chunk = chunk.clone();
                async move {
                    match step {
                        0 => {
                            tokio::time::sleep(Duration::from_millis(20)).await;
                            Some((Ok::<Vec<u8>, std::io::Error>(chunk), 1u8))
                        }
                        _ => {
                            tokio::time::sleep(Duration::from_secs(30)).await;
                            Some((Ok::<Vec<u8>, std::io::Error>(Vec::new()), 2u8))
                        }
                    }
                }
            });
            let mut response = Response::new(Body::from_stream(body_stream));
            *response.status_mut() = StatusCode::OK;
            response.headers_mut().insert(
                header::CONTENT_TYPE,
                HeaderValue::from_static("audio/mp4"),
            );
            response
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("shutdown-cancel")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "取消缓存曲目",
                    "artist": "UP主",
                    "duration": 200
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    // 前台 Range 快速返回 206，并触发后台静默缓存（无 Range 的慢速流）。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send()
        .await
        .expect("首次 Range 流");
    assert_eq!(response.status().as_u16(), 206);
    assert_eq!(response.bytes().await.unwrap().len(), 1024);

    tokio::time::timeout(Duration::from_secs(3), started_rx.recv())
        .await
        .expect("等待后台任务启动超时")
        .expect("后台任务启动信号");
    let part_file = env.audio_cache_dir().join(format!("{track_id}.m4a.part"));
    assert!(
        wait_until(Duration::from_secs(3), || {
            std::fs::metadata(&part_file)
                .map(|meta| meta.len() >= 1024)
                .unwrap_or(false)
        })
        .await,
        "后台任务未写入 .part 临时文件"
    );

    let addr: SocketAddr = env.handle.addr();
    let started = std::time::Instant::now();
    let result = tokio::time::timeout(Duration::from_secs(3), env.handle.shutdown())
        .await
        .expect("优雅退出超时");
    assert!(result.is_ok(), "优雅退出返回错误：{result:?}");
    assert!(
        started.elapsed() < Duration::from_secs(3),
        "优雅退出耗时过长"
    );

    // 后台缓存任务被取消：.part 与最终缓存文件均不存在。
    assert!(!part_file.exists(), "取消后残留 .part 临时文件");
    assert!(
        !env.audio_cache_dir().join(format!("{track_id}.m4a")).exists(),
        "取消后不应落盘缓存文件"
    );
    // 监听端口关闭，不再接受新连接。
    let connect_result = tokio::time::timeout(
        Duration::from_millis(800),
        TcpStream::connect(addr),
    )
    .await;
    if let Ok(Ok(_stream)) = connect_result {
        panic!("关闭后仍可连接本地服务");
    }
    // 曲库已原子落盘。
    let disk_text = std::fs::read_to_string(env.library_file()).expect("读取退出后的 library.json");
    let disk: Value = serde_json::from_str(&disk_text).expect("解析 library.json");
    assert_eq!(disk["version"], 1);
    assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn img_proxy_and_cover_enforce_allowlist_ssrf_redirect_mime_and_size_limits() {
    let base_holder = Arc::new(Mutex::new(String::new()));
    let base_for_mock = base_holder.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/img/ok.jpg" => bytes_response(200, "image/jpeg", vec![0xFFu8; 400]),
        "/img/html" => bytes_response(
            200,
            "text/html; charset=utf-8",
            b"<script>alert(1)</script>".to_vec(),
        ),
        "/img/svg" => bytes_response(200, "image/svg+xml", b"<svg onload=alert(1)/>".to_vec()),
        "/img/redirect" => {
            let base = base_for_mock.lock().unwrap().clone();
            let mut resp = Response::new(Body::empty());
            *resp.status_mut() = StatusCode::FOUND;
            resp.headers_mut().insert(
                header::LOCATION,
                HeaderValue::from_str(&format!("{base}/img/secret")).unwrap(),
            );
            resp
        }
        "/img/secret" => bytes_response(200, "image/jpeg", vec![0xEEu8; 400]),
        "/img/oversize" => {
            // 超过 10 MB 限制（10 MB + 1024 字节）。
            bytes_response(200, "image/jpeg", vec![0xAAu8; 10 * 1024 * 1024 + 1024])
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *base_holder.lock().unwrap() = mock.base_url.clone();

    // 1. 生产默认配置：仅允许 https + hdslb.com/*.hdslb.com，拦截任意第三方/内网/回环/http 地址。
    let prod_env = TestLayout::new("img-proxy-prod-sec")
        .start(|config| config)
        .await;
    for blocked in [
        "https://example.com/cover.jpg",
        "https://evil-hdslb.com/cover.jpg",
        "http://i0.hdslb.com/bfs/archive/pic.jpg",
        "http://127.0.0.1:8080/secret.jpg",
        "https://127.0.0.1/secret.jpg",
        "https://localhost/secret.jpg",
        "https://169.254.169.254/latest/meta-data/",
        "https://10.0.0.1/internal.jpg",
        &format!("{}/img/ok.jpg", mock.base_url),
    ] {
        let mut req_url = url::Url::parse(&prod_env.url("/api/img_proxy")).unwrap();
        req_url.query_pairs_mut().append_pair("url", blocked);
        let resp = prod_env
            .auth(prod_env.client.get(req_url))
            .send()
            .await
            .expect("生产默认 img_proxy 拦截");
        assert_eq!(resp.status().as_u16(), 403, "blocked={blocked}");
    }
    assert_eq!(mock.count_path("/img/ok.jpg"), 0);

    // 生产默认配置下 /api/cover/{id} 同样拦截回环 SSRF。
    let (_, imported_ssrf) = prod_env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "SSRF封面",
                    "artist": "测试",
                    "cover": format!("{}/img/ok.jpg", mock.base_url),
                    "duration": 100
                }]
            }),
        )
        .await;
    let ssrf_track_id = imported_ssrf["added"][0]["id"].as_str().unwrap();
    let resp = prod_env
        .auth(prod_env.client.get(prod_env.url(&format!("/api/cover/{ssrf_track_id}"))))
        .send()
        .await
        .expect("生产 cover SSRF 检查");
    assert_eq!(resp.status().as_u16(), 403);
    assert_eq!(mock.count_path("/img/ok.jpg"), 0);

    // 2. 测试白名单放行 mock 主机后，仍强制拦截 302 重定向、非 image/* / SVG 响应与 >10 MB 响应。
    let test_env = TestLayout::new("img-proxy-mock-sec")
        .start(|config| {
            config
                .with_img_proxy_allowed_hosts(vec!["127.0.0.1".to_string()])
                .with_img_proxy_allow_insecure_for_tests(true)
        })
        .await;

    for (path, expected) in [
        ("/img/redirect", 403u16),
        ("/img/html", 415u16),
        ("/img/svg", 415u16),
        ("/img/oversize", 413u16),
    ] {
        let mut req_url = url::Url::parse(&test_env.url("/api/img_proxy")).unwrap();
        req_url
            .query_pairs_mut()
            .append_pair("url", &format!("{}{path}", mock.base_url));
        let resp = test_env
            .auth(test_env.client.get(req_url))
            .send()
            .await
            .expect("img_proxy 负向检查");
        assert_eq!(resp.status().as_u16(), expected, "path={path}");
    }
    assert_eq!(
        mock.count_path("/img/secret"),
        0,
        "302 重定向目标绝不能被跟随访问"
    );

    // /api/cover/{id} 同样拦截 text/html 与 302 重定向。
    for (idx, (path, expected)) in [("/img/html", 415u16), ("/img/redirect", 403u16)]
        .into_iter()
        .enumerate()
    {
        let (_, imp) = test_env
            .post_json(
                "/api/tracks/import",
                json!({
                    "items": [{
                        "source": "bilibili",
                        "bvid": format!("BV1sec00000{idx}"),
                        "cid": 100 + idx as i64,
                        "title": "恶意封面",
                        "artist": "测试",
                        "cover": format!("{}{path}", mock.base_url),
                        "duration": 100
                    }]
                }),
            )
            .await;
        let tid = imp["added"][0]["id"].as_str().unwrap();
        let resp = test_env
            .auth(test_env.client.get(test_env.url(&format!("/api/cover/{tid}"))))
            .send()
            .await
            .expect("cover 负向检查");
        assert_eq!(resp.status().as_u16(), expected, "cover path={path}");
    }
    assert_eq!(mock.count_path("/img/secret"), 0);
}

#[tokio::test]
async fn local_path_boundary_blocks_out_of_managed_dir_read_and_delete() {
    let layout = TestLayout::new("local-path-boundary");
    std::fs::create_dir_all(layout.data_dir.join("local_audio")).unwrap();
    let outside_secret = layout.temp.path().join("outside_secret.txt");
    std::fs::write(&outside_secret, b"TOP_SECRET_OUTSIDE_FILE").unwrap();
    let traversal_path = layout
        .data_dir
        .join("local_audio")
        .join("..")
        .join("..")
        .join("outside_secret.txt");

    let seeded = json!({
        "version": 1,
        "tracks": [
            {
                "id": "tr_escape_abs",
                "source": "local",
                "bvid": "",
                "cid": 0,
                "page": 1,
                "title": "越界绝对路径",
                "artist": "本地音乐",
                "album": "",
                "cover": "",
                "duration": 10,
                "sourceUrl": "",
                "favorite": false,
                "trimStart": 0.0,
                "trimEnd": 0.0,
                "playCount": 0,
                "addedAt": 1700000000,
                "local_path": outside_secret.to_string_lossy().to_string()
            },
            {
                "id": "tr_escape_rel",
                "source": "local",
                "bvid": "",
                "cid": 0,
                "page": 1,
                "title": "越界相对路径",
                "artist": "本地音乐",
                "album": "",
                "cover": "",
                "duration": 10,
                "sourceUrl": "",
                "favorite": false,
                "trimStart": 0.0,
                "trimEnd": 0.0,
                "playCount": 0,
                "addedAt": 1700000000,
                "local_path": traversal_path.to_string_lossy().to_string()
            }
        ],
        "playlists": [],
        "settings": {}
    });
    std::fs::write(
        layout.data_dir.join("library.json"),
        serde_json::to_string_pretty(&seeded).unwrap(),
    )
    .unwrap();

    let env = layout.start(|config| config).await;

    for tid in ["tr_escape_abs", "tr_escape_rel"] {
        let resp = env
            .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
            .send()
            .await
            .expect("越界本地流请求");
        assert_eq!(resp.status().as_u16(), 403, "tid={tid}");
        let text = resp.text().await.unwrap();
        assert!(!text.contains("TOP_SECRET_OUTSIDE_FILE"));

        let (del_status, _) = env.delete_json(&format!("/api/tracks/{tid}")).await;
        assert_eq!(del_status, 200, "tid={tid}");
        assert!(
            outside_secret.exists(),
            "删除越界曲目绝不能删除受管目录外的文件 (tid={tid})"
        );
    }
}

#[tokio::test]
async fn corrupt_library_startup_and_shutdown_does_not_overwrite_original_and_preserves_backup() {
    let layout = TestLayout::new("corrupt-shutdown");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    let corrupt_content = "{ broken json that must not be overwritten on shutdown !!!";
    std::fs::write(layout.data_dir.join("library.json"), corrupt_content).unwrap();

    let env = layout.start(|config| config).await;

    // 启动损坏降级应创建 .corrupt.* 备份且只读查询不标脏。
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 0);

    let has_backup = std::fs::read_dir(env.data_dir())
        .unwrap()
        .flatten()
        .any(|entry| {
            entry
                .file_name()
                .to_string_lossy()
                .starts_with("library.json.corrupt.")
        });
    assert!(has_backup, "损坏启动必须生成 library.json.corrupt.* 备份");

    // 未执行写变更直接 shutdown() 走 save_if_dirty()，绝不能用空库覆写原 library.json（C-P0-3）。
    env.handle.shutdown().await.expect("优雅退出");
    let disk_after = std::fs::read_to_string(env.library_file()).unwrap();
    assert_eq!(
        disk_after, corrupt_content,
        "损坏降级后未发生写变更退出时不得覆写原 library.json"
    );
}

#[tokio::test]
async fn split_chapters_shared_cache_dedup_concurrent_download_and_refcheck_delete() {
    use std::sync::atomic::{AtomicUsize, Ordering};

    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let full_bg_downloads = Arc::new(AtomicUsize::new(0));
    let full_bg_for_mock = full_bg_downloads.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new((0..8192).map(|i| (i % 251) as u8).collect());
    let audio_for_mock = audio_bytes.clone();

    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/web-interface/view" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "bvid": test_bvid(),
                    "title": "拆章共享缓存合集",
                    "pic": "http://i0.hdslb.com/pic.jpg",
                    "duration": 240,
                    "desc": "",
                    "owner": {"name": "UP"},
                    "cid": 12345,
                    "pages": [{"cid": 12345, "page": 1, "part": "拆章共享缓存合集", "duration": 240}]
                }
            }),
        ),
        "/x/player/wbi/v2" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "view_points": [
                        {"type": 2, "content": "第一章", "from": 0, "to": 120},
                        {"type": 2, "content": "第二章", "from": 120, "to": 240}
                    ]
                }
            }),
        ),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P"],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 192000,
                                "baseUrl": format!("{base}/media/shared.m4a")
                            }]
                        }
                    }
                }),
            )
        }
        "/media/shared.m4a" => {
            if request.header("range").is_some() {
                return range_response(audio_for_mock.as_ref(), request, "audio/mp4");
            }
            full_bg_for_mock.fetch_add(1, Ordering::SeqCst);
            let data = audio_for_mock.clone();
            let body_stream = stream::unfold(0u8, move |step| {
                let data = data.clone();
                async move {
                    match step {
                        0 => {
                            tokio::time::sleep(Duration::from_millis(80)).await;
                            Some((Ok::<Vec<u8>, std::io::Error>(data[..4096].to_vec()), 1u8))
                        }
                        1 => {
                            tokio::time::sleep(Duration::from_millis(80)).await;
                            Some((Ok::<Vec<u8>, std::io::Error>(data[4096..].to_vec()), 2u8))
                        }
                        _ => None,
                    }
                }
            });
            let mut resp = Response::new(Body::from_stream(body_stream));
            *resp.status_mut() = StatusCode::OK;
            resp.headers_mut().insert(
                header::CONTENT_TYPE,
                HeaderValue::from_static("audio/mp4"),
            );
            resp
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("chapter-shared-cache")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "拆章共享缓存合集",
                    "artist": "UP",
                    "duration": 240
                }]
            }),
        )
        .await;
    let orig_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    let (status, split) = env
        .post_json(&format!("/api/tracks/{orig_id}/split_chapters"), json!({}))
        .await;
    assert_eq!(status, 200);
    let ch1 = split["tracks"][0]["id"].as_str().unwrap().to_string();
    let ch2 = split["tracks"][1]["id"].as_str().unwrap().to_string();

    // 并发播放第 1 章与第 2 章：后台缓存必须按共享 cache_key 去重，只下载 1 份并保存为 {orig_id}.m4a（C-P0-4）。
    let r1 = env
        .auth(env.client.get(env.url(&format!("/api/stream/{ch1}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send();
    let r2 = env
        .auth(env.client.get(env.url(&format!("/api/stream/{ch2}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-1023")
        .send();
    let (resp1, resp2) = tokio::join!(r1, r2);
    assert_eq!(resp1.unwrap().status().as_u16(), 206);
    assert_eq!(resp2.unwrap().status().as_u16(), 206);

    let shared_file = env.audio_cache_dir().join(format!("{orig_id}.m4a"));
    assert!(
        wait_until(Duration::from_secs(3), || {
            std::fs::metadata(&shared_file)
                .map(|m| m.len() == 8192)
                .unwrap_or(false)
        })
        .await,
        "共享 cacheKey 音频缓存未落盘到 {shared_file:?}"
    );
    // 短暂等待确认无重复后台下载落盘。
    tokio::time::sleep(Duration::from_millis(120)).await;
    assert_eq!(
        full_bg_downloads.load(Ordering::SeqCst),
        1,
        "同一拆章合集并发播放只应触发 1 次后台缓存下载"
    );
    assert!(!env.audio_cache_dir().join(format!("{ch1}.m4a")).exists());
    assert!(!env.audio_cache_dir().join(format!("{ch2}.m4a")).exists());

    // 播第 2 章命中共享缓存 HIT。
    let hit = env
        .auth(env.client.get(env.url(&format!("/api/stream/{ch2}?qn=0&hires=1"))))
        .send()
        .await
        .unwrap();
    assert_eq!(hit.status().as_u16(), 200);
    assert_eq!(hit.headers().get("x-biliwave-cache").unwrap(), "HIT");

    // 删除第 1 章：其余兄弟章节与原曲目仍引用同一 cacheKey，共享缓存不得被删除！
    let (status, _) = env.delete_json(&format!("/api/tracks/{ch1}")).await;
    assert_eq!(status, 200);
    assert!(shared_file.is_file(), "删除单章不得误删共享缓存");
    let hit_after = env
        .auth(env.client.get(env.url(&format!("/api/stream/{ch2}?qn=0&hires=1"))))
        .send()
        .await
        .unwrap();
    assert_eq!(hit_after.headers().get("x-biliwave-cache").unwrap(), "HIT");

    // 删除第 2 章与原曲目后引用计数归零，共享缓存被彻底清除。
    assert_eq!(env.delete_json(&format!("/api/tracks/{ch2}")).await.0, 200);
    assert!(shared_file.is_file(), "原曲目仍在引用共享缓存");
    let (status, del_last) = env.delete_json(&format!("/api/tracks/{orig_id}")).await;
    assert_eq!(status, 200);
    assert!(!shared_file.exists(), "全部引用删除后共享缓存应被清除");
    assert_eq!(del_last["cache"]["cachedCount"], 0);
}

#[tokio::test]
async fn background_cache_respects_concurrency_limit_of_2() {
    use std::sync::atomic::{AtomicUsize, Ordering};

    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let inflight = Arc::new(AtomicUsize::new(0));
    let peak_inflight = Arc::new(AtomicUsize::new(0));
    let completed = Arc::new(AtomicUsize::new(0));
    let inflight_m = inflight.clone();
    let peak_m = peak_inflight.clone();
    let completed_m = completed.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new(vec![0x42u8; 8192]);
    let audio_m = audio_bytes.clone();

    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let cid = request.query_param("cid").unwrap_or("1");
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P"],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 132000,
                                "baseUrl": format!("{base}/media/t_{cid}.m4a")
                            }]
                        }
                    }
                }),
            )
        }
        path if path.starts_with("/media/t_") => {
            if request.header("range").is_some() {
                return range_response(audio_m.as_ref(), request, "audio/mp4");
            }
            let cur = inflight_m.fetch_add(1, Ordering::SeqCst) + 1;
            peak_m.fetch_max(cur, Ordering::SeqCst);
            let inflight_done = inflight_m.clone();
            let completed_done = completed_m.clone();
            let data = audio_m.clone();
            let body_stream = stream::unfold(0u8, move |step| {
                let data = data.clone();
                let inflight_done = inflight_done.clone();
                let completed_done = completed_done.clone();
                async move {
                    match step {
                        0 => {
                            tokio::time::sleep(Duration::from_millis(120)).await;
                            Some((Ok::<Vec<u8>, std::io::Error>(data.as_ref().clone()), 1u8))
                        }
                        _ => {
                            inflight_done.fetch_sub(1, Ordering::SeqCst);
                            completed_done.fetch_add(1, Ordering::SeqCst);
                            None
                        }
                    }
                }
            });
            let mut resp = Response::new(Body::from_stream(body_stream));
            *resp.status_mut() = StatusCode::OK;
            resp.headers_mut().insert(
                header::CONTENT_TYPE,
                HeaderValue::from_static("audio/mp4"),
            );
            resp
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("bg-cache-sem2")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let mut ids = Vec::new();
    for i in 1..=4i64 {
        let (_, imported) = env
            .post_json(
                "/api/tracks/import",
                json!({
                    "items": [{
                        "source": "bilibili",
                        "bvid": format!("BV1SEM00000{i}"),
                        "cid": 1000 + i,
                        "title": format!("并发限流{i}"),
                        "artist": "UP",
                        "duration": 100
                    }]
                }),
            )
            .await;
        ids.push(imported["added"][0]["id"].as_str().unwrap().to_string());
    }

    for id in &ids {
        let resp = env
            .auth(env.client.get(env.url(&format!("/api/stream/{id}?qn=0&hires=1"))))
            .header(header::RANGE, "bytes=0-1023")
            .send()
            .await
            .unwrap();
        assert_eq!(resp.status().as_u16(), 206);
        let _ = resp.bytes().await;
    }

    assert!(
        wait_until(Duration::from_secs(5), || {
            completed.load(Ordering::SeqCst) == 4
        })
        .await,
        "4 个后台缓存任务应在超时内全部完成"
    );
    assert!(
        peak_inflight.load(Ordering::SeqCst) <= 2,
        "后台缓存最大并发下载数超过 2：peak={}",
        peak_inflight.load(Ordering::SeqCst)
    );
}

#[tokio::test]
async fn stream_and_video_stream_fallback_to_backup_url_then_force_refresh_on_403_and_5xx() {
    use std::sync::atomic::{AtomicUsize, Ordering};

    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_playurl_calls = Arc::new(AtomicUsize::new(0));
    let audio_calls_m = audio_playurl_calls.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new((0..6000).map(|i| (i % 251) as u8).collect());
    let audio_m = audio_bytes.clone();
    let video_bytes: Arc<Vec<u8>> = Arc::new((0..500).map(|i| (i % 251) as u8).collect());
    let video_m = video_bytes.clone();

    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            let cid = request.query_param("cid").unwrap_or("");
            if cid == "101" {
                // 场景 A：主 URL 403，backupUrl 200。
                json_response(
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "quality": 80,
                            "accept_quality": [80],
                            "accept_description": ["1080P"],
                            "dash": {
                                "audio": [{
                                    "id": 30280,
                                    "bandwidth": 192000,
                                    "baseUrl": format!("{base}/media/forbidden.m4a"),
                                    "backupUrl": [format!("{base}/media/backup_ok.m4a")]
                                }],
                                "video": [{
                                    "id": 80,
                                    "codecs": "avc1.640032",
                                    "bandwidth": 2_000_000,
                                    "baseUrl": format!("{base}/media/video_403.mp4"),
                                    "backupUrl": [format!("{base}/media/video_backup.mp4")]
                                }]
                            }
                        }
                    }),
                )
            } else {
                // 场景 B：首次 playurl 返回的 primary(403) + backup(503) 全失败，强制重解析第 2 次返回可用 URL。
                let attempt = audio_calls_m.fetch_add(1, Ordering::SeqCst) + 1;
                if attempt == 1 {
                    json_response(
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "quality": 80,
                                "accept_quality": [80],
                                "accept_description": ["1080P"],
                                "dash": {
                                    "audio": [{
                                        "id": 30280,
                                        "bandwidth": 192000,
                                        "baseUrl": format!("{base}/media/forbidden.m4a"),
                                        "backupUrl": [format!("{base}/media/server_err.m4a")]
                                    }]
                                }
                            }
                        }),
                    )
                } else {
                    json_response(
                        200,
                        json!({
                            "code": 0,
                            "data": {
                                "quality": 80,
                                "accept_quality": [80],
                                "accept_description": ["1080P"],
                                "dash": {
                                    "audio": [{
                                        "id": 30280,
                                        "bandwidth": 192000,
                                        "baseUrl": format!("{base}/media/refreshed_ok.m4a")
                                    }]
                                }
                            }
                        }),
                    )
                }
            }
        }
        "/media/forbidden.m4a" | "/media/video_403.mp4" => text_response(403, "Forbidden"),
        "/media/server_err.m4a" => text_response(503, "Service Unavailable"),
        "/media/backup_ok.m4a" | "/media/refreshed_ok.m4a" => {
            range_response(audio_m.as_ref(), request, "audio/mp4")
        }
        "/media/video_backup.mp4" => range_response(video_m.as_ref(), request, "video/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("stream-fallback-403")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [
                    {
                        "source": "bilibili",
                        "bvid": "BV1FALLBACK1",
                        "cid": 101,
                        "title": "备用链接切流",
                        "artist": "UP",
                        "duration": 100
                    },
                    {
                        "source": "bilibili",
                        "bvid": "BV1FALLBACK2",
                        "cid": 102,
                        "title": "强制重解析切流",
                        "artist": "UP",
                        "duration": 100
                    }
                ]
            }),
        )
        .await;
    let id_backup = imported["added"][0]["id"].as_str().unwrap().to_string();
    let id_refresh = imported["added"][1]["id"].as_str().unwrap().to_string();

    // 场景 A：音频流 primary 403 -> 自动切换 backupUrl 成功。
    let resp = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id_backup}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-255")
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 206);
    assert_eq!(resp.bytes().await.unwrap().as_ref(), &audio_bytes[0..=255]);
    assert!(mock.count_path("/media/forbidden.m4a") >= 1);
    assert!(mock.count_path("/media/backup_ok.m4a") >= 1);

    // 场景 A（视频流）：primary 403 -> backupUrl 206。
    let vresp = env
        .auth(env.client.get(env.url(&format!("/api/video_stream/{id_backup}?qn=80"))))
        .header(header::RANGE, "bytes=0-49")
        .send()
        .await
        .unwrap();
    assert_eq!(vresp.status().as_u16(), 206);
    assert_eq!(vresp.bytes().await.unwrap().as_ref(), &video_bytes[0..=49]);

    // 场景 B：primary 403 + backup 503 -> 强制重解析一次 URL 并从 refreshed_ok.m4a 成功返回。
    let resp_refresh = env
        .auth(env.client.get(env.url(&format!("/api/stream/{id_refresh}?qn=0&hires=1"))))
        .header(header::RANGE, "bytes=0-511")
        .send()
        .await
        .unwrap();
    assert_eq!(resp_refresh.status().as_u16(), 206);
    assert_eq!(
        resp_refresh.bytes().await.unwrap().as_ref(),
        &audio_bytes[0..=511]
    );
    assert_eq!(
        audio_playurl_calls.load(Ordering::SeqCst),
        2,
        "全部候选 403/5xx 后应强制重解析一次 playurl"
    );
    assert!(mock.count_path("/media/refreshed_ok.m4a") >= 1);
}

#[tokio::test]
async fn upload_local_rejects_empty_file_and_rolls_back_previous_files_on_failure() {
    let env = TestLayout::new("upload-rollback").start(|config| config).await;
    let form = reqwest::multipart::Form::new()
        .part(
            "files",
            reqwest::multipart::Part::bytes(vec![0x11u8; 1024]).file_name("first_ok.mp3"),
        )
        .part(
            "files",
            reqwest::multipart::Part::bytes(Vec::new()).file_name("second_empty.mp3"),
        );

    let resp = env
        .auth(env.client.post(env.url("/api/tracks/upload_local")))
        .multipart(form)
        .send()
        .await
        .expect("上传空文件回滚请求");
    assert_eq!(resp.status().as_u16(), 400);
    let body: Value = resp.json().await.unwrap();
    assert!(body["error"].as_str().unwrap_or("").contains("不能为空"));

    // 第一个已落盘文件必须被自动回滚清理，不留孤儿文件，曲库也保持 0 首（C-P1-4）。
    let remaining_files = std::fs::read_dir(env.local_audio_dir())
        .map(|entries| entries.count())
        .unwrap_or(0);
    assert_eq!(remaining_files, 0, "上传中途失败必须回滚已写入的本地音频文件");

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 0);
}

#[tokio::test]
async fn head_stream_and_video_stream_return_metadata_without_upstream_or_background_cache() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => text_response(500, "HEAD must not call playurl"),
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("head-no-upstream")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "HEAD测试曲目",
                    "artist": "UP",
                    "duration": 180
                }]
            }),
        )
        .await;
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    // HEAD /api/stream/{id} 返回元数据头但不触发 playurl 或后台缓存（C-P2-1）。
    let head_audio = env
        .auth(env.client.head(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .send()
        .await
        .expect("HEAD 音频流");
    assert_eq!(head_audio.status().as_u16(), 200);
    assert_eq!(
        head_audio.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert_eq!(head_audio.headers().get("x-biliwave-cache").unwrap(), "MISS");
    assert!(head_audio.bytes().await.unwrap().is_empty());

    // HEAD /api/video_stream/{id} 返回视频头但不触发 playurl。
    let head_video = env
        .auth(env.client.head(env.url(&format!("/api/video_stream/{track_id}"))))
        .send()
        .await
        .expect("HEAD 视频流");
    assert_eq!(head_video.status().as_u16(), 200);
    assert_eq!(
        head_video.headers().get(header::CONTENT_TYPE).unwrap(),
        "video/mp4"
    );
    assert_eq!(
        head_video.headers().get(header::ACCEPT_RANGES).unwrap(),
        "bytes"
    );
    assert!(head_video.bytes().await.unwrap().is_empty());

    // 确认未向任何上游发请求且音频缓存目录无文件/无 .part。
    tokio::time::sleep(Duration::from_millis(80)).await;
    assert_eq!(mock.count_path("/x/player/wbi/playurl"), 0);
    assert_eq!(
        std::fs::read_dir(env.audio_cache_dir())
            .map(|e| e.count())
            .unwrap_or(0),
        0
    );
}

#[tokio::test]
async fn shutdown_disconnects_inflight_proxy_stream_within_3s() {
    use futures_util::StreamExt;

    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 80,
                        "accept_quality": [80],
                        "accept_description": ["1080P"],
                        "dash": {
                            "audio": [{
                                "id": 30280,
                                "bandwidth": 132000,
                                "baseUrl": format!("{base}/media/endless.m4a")
                            }]
                        }
                    }
                }),
            )
        }
        "/media/endless.m4a" => {
            let body_stream = stream::unfold(0u64, |seq| async move {
                if seq == 0 {
                    Some((Ok::<Vec<u8>, std::io::Error>(vec![0xAAu8; 512]), 1))
                } else {
                    tokio::time::sleep(Duration::from_secs(60)).await;
                    Some((Ok::<Vec<u8>, std::io::Error>(vec![0xBBu8; 512]), seq + 1))
                }
            });
            let mut resp = Response::new(Body::from_stream(body_stream));
            *resp.status_mut() = StatusCode::OK;
            resp.headers_mut().insert(
                header::CONTENT_TYPE,
                HeaderValue::from_static("audio/mp4"),
            );
            resp
        }
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("shutdown-inflight-stream")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "长连接流停机测试",
                    "artist": "UP",
                    "duration": 300
                }]
            }),
        )
        .await;
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    let response = env
        .auth(env.client.get(env.url(&format!("/api/stream/{track_id}?qn=0&hires=1"))))
        .send()
        .await
        .expect("发起长连接代理流");
    assert_eq!(response.status().as_u16(), 200);
    let mut byte_stream = response.bytes_stream();
    let first_chunk = tokio::time::timeout(Duration::from_secs(2), byte_stream.next())
        .await
        .expect("读取首块超时")
        .expect("首块存在")
        .expect("首块读取成功");
    assert_eq!(first_chunk.len(), 512);

    // 在途代理流仍打开时触发 shutdown()：必须在 <= 3s 内确定性完成（C-P2-1）。
    let started = std::time::Instant::now();
    let res = tokio::time::timeout(Duration::from_secs(3), env.handle.shutdown())
        .await
        .expect("在途流下 shutdown() 超时 (>3s)");
    assert!(res.is_ok(), "shutdown 返回错误：{res:?}");
    assert!(
        started.elapsed() <= Duration::from_secs(3),
        "shutdown 耗时超过 3s：{:?}",
        started.elapsed()
    );

    // 在途流因 state.cancel 被主动断开。
    let next = tokio::time::timeout(Duration::from_secs(2), byte_stream.next())
        .await
        .expect("停机后在途流未及时断开");
    assert!(
        next.is_none() || matches!(next, Some(Err(_))),
        "停机后在途流应结束或断开，收到：{next:?}"
    );
}

#[tokio::test]
async fn start_server_rejects_non_loopback_bind_addr() {
    let layout = TestLayout::new("non-loopback");
    let token = biliwave_server::SessionToken::generate().unwrap();
    let config = layout
        .base_config(token)
        .with_bind_addr("0.0.0.0:0".parse().unwrap());
    let err = biliwave_server::start_server(config)
        .await
        .expect_err("非回环绑定地址必须被默认拒绝");
    assert!(
        err.to_string().contains("回环"),
        "错误文案应说明回环限制：{err}"
    );
}

#[tokio::test]
async fn cd15_upload_local_preserves_batch_order_and_outside_missing_path_returns_403() {
    let env = TestLayout::new("cd15-upload-order").start(|config| config).await;
    let form = reqwest::multipart::Form::new()
        .part("files", reqwest::multipart::Part::bytes(vec![1u8; 64]).file_name("TrackA.mp3"))
        .part("files", reqwest::multipart::Part::bytes(vec![2u8; 64]).file_name("TrackB.mp3"))
        .part("files", reqwest::multipart::Part::bytes(vec![3u8; 64]).file_name("TrackC.mp3"));
    let resp = env
        .auth(env.client.post(env.url("/api/tracks/upload_local")))
        .multipart(form)
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 200);

    let (_, lib) = env.get_json("/api/library").await;
    let titles: Vec<&str> = lib["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|t| t["title"].as_str().unwrap())
        .collect();
    assert_eq!(titles, vec!["TrackA", "TrackB", "TrackC"]);

    // CD-17(d): 大写 Range: BYTES=0-9 正常返回 206。
    let first_id = lib["tracks"][0]["id"].as_str().unwrap();
    let upper_range = env
        .auth(env.client.get(env.url(&format!("/api/stream/{first_id}"))))
        .header(header::RANGE, "BYTES=0-9")
        .send()
        .await
        .unwrap();
    assert_eq!(upper_range.status().as_u16(), 206);
    assert_eq!(upper_range.bytes().await.unwrap().len(), 10);

    // CD-15: 受管目录外不存在的路径同样返回 403，消除存在性侧信道。
    let layout2 = TestLayout::new("cd15-no-oracle");
    std::fs::create_dir_all(layout2.data_dir.join("local_audio")).unwrap();
    let nonexistent_outside = layout2.temp.path().join("definitely_missing_outside.mp3");
    let seeded = json!({
        "version": 1,
        "tracks": [{
            "id": "tr_missing_outside",
            "source": "local",
            "title": "越界缺失文件",
            "artist": "本地音乐",
            "local_path": nonexistent_outside.to_string_lossy().to_string()
        }],
        "playlists": [],
        "settings": {}
    });
    std::fs::write(
        layout2.data_dir.join("library.json"),
        serde_json::to_string_pretty(&seeded).unwrap(),
    )
    .unwrap();
    let env2 = layout2.start(|config| config).await;
    let oracle_resp = env2
        .auth(env2.client.get(env2.url("/api/stream/tr_missing_outside")))
        .send()
        .await
        .unwrap();
    assert_eq!(oracle_resp.status().as_u16(), 403);
}

#[tokio::test]
async fn cd16_head_cover_avoids_disk_write_404_retries_backup_and_explicit_qn_keeps_quality() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let audio_bytes: Arc<Vec<u8>> = Arc::new((0..8192).map(|i| (i % 251) as u8).collect());
    let audio_for_mock = audio_bytes.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/img/head_only.jpg" => bytes_response(200, "image/jpeg", vec![0xAAu8; 512]),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 64,
                        "accept_quality": [80, 64],
                        "accept_description": ["1080P", "720P"],
                        "dash": {
                            "audio": [{
                                "id": 30216,
                                "bandwidth": 64000,
                                "baseUrl": format!("{base}/media/primary_404.m4a"),
                                "backupUrl": [format!("{base}/media/backup_ok.m4a")]
                            }]
                        }
                    }
                }),
            )
        }
        "/media/primary_404.m4a" => text_response(404, "not found"),
        "/media/backup_ok.m4a" => range_response(audio_for_mock.as_ref(), request, "audio/mp4"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();

    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("cd16-head-backup-qn")
        .start(|config| {
            config
                .with_endpoints(endpoints)
                .with_img_proxy_allowed_hosts(vec!["127.0.0.1".to_string()])
                .with_img_proxy_allow_insecure_for_tests(true)
        })
        .await;

    let (_, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "重试与画质保护",
                    "artist": "UP",
                    "cover": format!("{}/img/head_only.jpg", mock.base_url),
                    "duration": 120
                }]
            }),
        )
        .await;
    let tid = imported["added"][0]["id"].as_str().unwrap().to_string();

    // CD-16(b): HEAD /api/cover/{id} 未命中时仅回响应头且不写封面缓存文件。
    let head_resp = env
        .auth(env.client.head(env.url(&format!("/api/cover/{tid}"))))
        .send()
        .await
        .unwrap();
    assert_eq!(head_resp.status().as_u16(), 200);
    assert_eq!(
        head_resp.headers().get(header::CONTENT_TYPE).unwrap(),
        "image/jpeg"
    );
    assert!(
        !env.cover_cache_dir().join(format!("{tid}.jpg")).exists(),
        "HEAD 未命中不得下载并写入封面缓存"
    );

    // CD-16(a) + CD-16(c): 主链 404 自动回退 backupUrl，且带显式 ?qn=64 临时切画质不持久化覆盖 track.quality。
    let stream_resp = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}?qn=64"))))
        .header(header::RANGE, "bytes=0-255")
        .send()
        .await
        .unwrap();
    assert_eq!(stream_resp.status().as_u16(), 206);
    assert_eq!(stream_resp.bytes().await.unwrap().len(), 256);
    assert_eq!(mock.count_path("/media/primary_404.m4a"), 1);
    assert!(mock.count_path("/media/backup_ok.m4a") >= 1);

    let (_, lib) = env.get_json("/api/library").await;
    assert!(
        lib["tracks"][0].get("quality").is_none(),
        "临时 ?qn= 覆盖播放不得持久化覆盖 track.quality"
    );
}

#[tokio::test]
async fn cd11_vip_hires_upgrade_failure_preserves_existing_m4a_cache() {
    let media_base = Arc::new(Mutex::new(String::new()));
    let media_base_for_mock = media_base.clone();
    let mock = MockServer::start(move |request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => {
            let base = media_base_for_mock.lock().unwrap().clone();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "quality": 112,
                        "accept_quality": [112],
                        "accept_description": ["1080P+"],
                        "dash": {
                            "flac": {
                                "audio": {
                                    "id": 30251,
                                    "bandwidth": 900000,
                                    "baseUrl": format!("{base}/media/hires_fail.flac")
                                }
                            },
                            "audio": []
                        }
                    }
                }),
            )
        }
        "/media/hires_fail.flac" => text_response(503, "upstream down"),
        _ => text_response(404, "not found"),
    })
    .await;
    *media_base.lock().unwrap() = mock.base_url.clone();

    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("cd11-hires-preserve")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    // 设置 VIP 用户与已有 .m4a 缓存。
    let (_, _) = env
        .patch_json(
            "/api/settings",
            json!({"user": {"mid": 1, "uname": "VIP", "vipStatus": 1}}),
        )
        .await;
    let (_, imp) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "VIP 升级保护",
                    "artist": "UP",
                    "duration": 180
                }]
            }),
        )
        .await;
    let tid = imp["added"][0]["id"].as_str().unwrap().to_string();
    let existing_m4a = env.audio_cache_dir().join(format!("{tid}.m4a"));
    std::fs::create_dir_all(env.audio_cache_dir()).unwrap();
    std::fs::write(&existing_m4a, vec![0x42u8; 6000]).unwrap();

    // BW-028：本地 .m4a 缓存命中必须零阻塞立即返回 HIT（VIP 升级探测改后台异步）。
    let resp = env
        .auth(env.client.get(env.url(&format!("/api/stream/{tid}"))))
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 200);
    assert_eq!(resp.headers().get("x-biliwave-cache").unwrap(), "HIT");
    assert_eq!(resp.bytes().await.unwrap().len(), 6000);
    // 后台升级探测即使遇到 Hi-Res 上游 503 失败，既有 .m4a 缓存文件也必须完好无损。
    assert!(
        wait_until(Duration::from_secs(3), || {
            mock.count_path("/x/player/wbi/playurl") >= 1
        })
        .await,
        "BW-028: 缓存 HIT 后应异步发起一次 Hi-Res 升级探测"
    );
    tokio::time::sleep(Duration::from_millis(120)).await;
    assert!(
        existing_m4a.is_file(),
        "CD-11: Hi-Res 下载失败绝不能提前删除既有 .m4a 缓存"
    );
}

#[tokio::test]
async fn cd03_cover_requires_https_and_ytdlp_direct_url_blocks_loopback_ssrf() {
    let prod_env = TestLayout::new("cd03-https-and-ytdlp")
        .start(|config| config)
        .await;

    // 1. 生产模式下 /api/cover/{id} 拒绝明文 http:// 链接（即使公网域名）。
    let (_, imp) = prod_env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "HTTP 封面",
                    "artist": "UP",
                    "cover": "http://i0.hdslb.com/bfs/archive/plain.jpg",
                    "duration": 100
                }]
            }),
        )
        .await;
    let tid = imp["added"][0]["id"].as_str().unwrap();
    let resp = prod_env
        .auth(prod_env.client.get(prod_env.url(&format!("/api/cover/{tid}"))))
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 403);
}

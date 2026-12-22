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
    let env = TestLayout::new("cover-img").start(|config| config).await;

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

    // 第二次直接命中本地封面缓存，不再访问上游。
    let response = env
        .auth(env.client.get(env.url(&format!("/api/cover/{track_id}"))))
        .send()
        .await
        .expect("第二次请求封面代理");
    assert_eq!(response.status().as_u16(), 200);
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
    match connect_result {
        Ok(Ok(_stream)) => panic!("关闭后仍可连接本地服务"),
        Ok(Err(_)) | Err(_) => {}
    }
    // 曲库已原子落盘。
    let disk_text = std::fs::read_to_string(env.library_file()).expect("读取退出后的 library.json");
    let disk: Value = serde_json::from_str(&disk_text).expect("解析 library.json");
    assert_eq!(disk["version"], 1);
    assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
}

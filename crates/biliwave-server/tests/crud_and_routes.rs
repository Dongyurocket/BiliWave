//! 曲库 CRUD、认证、设置、外链、解析、收藏夹、推荐/搜索/清晰度与歌词路由离线集成测试。

mod common;

use std::sync::{Arc, Mutex};

use biliwave_core::{BiliEndpoints, CoreError, CredentialStore, LyricsEndpoints};
use biliwave_server::ExternalOpener;
use common::{
    json_response, nav_payload, text_response, MockServer, TestLayout,
};
use serde_json::{json, Value};

fn test_bvid() -> &'static str {
    "BV1xx411c7mD"
}

#[tokio::test]
async fn health_library_defaults_and_v1_disk_schema() {
    let env = TestLayout::new("defaults").start(|config| config).await;

    let (status, health) = env.get_json("/api/health").await;
    assert_eq!(status, 200);
    assert_eq!(
        health,
        json!({
            "ok": true,
            "app": "BiliWave",
            "version": "1.0.0",
            "appVersion": env!("CARGO_PKG_VERSION"),
            "tracks": 0,
            "degradedFromCorrupt": false,
            "corruptBackupPath": null,
            "capabilities": {
                "whisperTranscribe": false,
                "ytDlpConfigured": false
            }
        })
    );

    let (status, library) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(library["tracks"], json!([]));
    assert_eq!(library["playlists"], json!([]));
    assert_eq!(library["cache"], json!({"cachedCount": 0, "cachedBytes": 0}));
    let settings = &library["settings"];
    assert!(settings.get("sessdata").is_none());
    assert!(settings.get("biliJct").is_none());
    assert_eq!(settings["hasCookie"], false);
    assert_eq!(settings["volume"], 0.85);
    assert_eq!(settings["playMode"], "sequence");
    assert_eq!(settings["visualizer"], false);
    assert_eq!(settings["vinylMode"], false);
    assert_eq!(settings["autoCache"], true);
    assert_eq!(settings["maxCacheMB"], 500);
    assert_eq!(settings["preferredQn"], 0);
    assert_eq!(settings["enableHiRes"], true);
    assert_eq!(
        settings["priorityUps"],
        json!([
            {"mid": 9666167, "name": "VV音乐局", "tag": "Hi-Res 无损"},
            {"mid": 3493082817366845i64, "name": "JLRS-jayfm", "tag": "百万录音棚"}
        ])
    );

    // 磁盘 library.json 保持 v1 Schema 与默认键顺序。
    let library_file = env.library_file();
    assert!(library_file.is_file());
    let disk_text = std::fs::read_to_string(&library_file).expect("读取 library.json");
    let disk: Value = serde_json::from_str(&disk_text).expect("解析 library.json");
    let top_keys: std::collections::BTreeSet<String> =
        disk.as_object().unwrap().keys().cloned().collect();
    let expected_top: std::collections::BTreeSet<String> = ["version", "tracks", "playlists", "settings"]
        .iter()
        .map(|key| key.to_string())
        .collect();
    assert_eq!(top_keys, expected_top);
    assert_eq!(disk["version"], 1);
    assert_eq!(disk["tracks"], json!([]));
    assert_eq!(disk["playlists"], json!([]));
    let settings_keys: std::collections::BTreeSet<String> = disk["settings"]
        .as_object()
        .unwrap()
        .keys()
        .cloned()
        .collect();
    let expected_settings: std::collections::BTreeSet<String> = [
        "volume",
        "playMode",
        "visualizer",
        "vinylMode",
        "autoCache",
        "maxCacheMB",
        "sessdata",
        "biliJct",
        "dedeUserId",
        "buvid3",
        "user",
        "preferredQn",
        "enableHiRes",
        "priorityUps",
    ]
    .iter()
    .map(|key| key.to_string())
    .collect();
    assert_eq!(settings_keys, expected_settings);
    assert_eq!(disk["settings"]["sessdata"], "");
    assert_eq!(disk["settings"]["biliJct"], "");
    assert_eq!(disk["settings"]["volume"], 0.85);
    assert!(disk["settings"]["buvid3"]
        .as_str()
        .unwrap()
        .ends_with("infoc"));
    assert_eq!(
        disk["settings"]["priorityUps"],
        json!([
            {"mid": 9666167, "name": "VV音乐局", "tag": "Hi-Res 无损"},
            {"mid": 3493082817366845i64, "name": "JLRS-jayfm", "tag": "百万录音棚"}
        ])
    );
    // 不残留 .tmp 临时文件。
    for entry in std::fs::read_dir(env.data_dir()).expect("读取数据目录") {
        let name = entry.expect("目录项").file_name().to_string_lossy().to_string();
        assert!(!name.ends_with(".tmp"), "残留临时文件：{name}");
    }
}

#[tokio::test]
async fn credential_migration_and_injected_store_sync_keep_disk_redacted() {
    // 旧版 library.json 明文凭据迁移到 CredentialStore，并从磁盘清除明文。
    let layout = TestLayout::new("credentials-legacy");
    std::fs::create_dir_all(&layout.data_dir).expect("创建数据目录");
    let legacy = json!({
        "version": 1,
        "tracks": [],
        "playlists": [],
        "settings": {
            "sessdata": "legacy-sess-placeholder",
            "biliJct": "legacy-jct-placeholder",
            "dedeUserId": "123456789"
        }
    });
    std::fs::write(
        layout.data_dir.join("library.json"),
        serde_json::to_string_pretty(&legacy).unwrap(),
    )
    .expect("写入旧版 library.json");
    let env = layout.start(|config| config).await;

    assert_eq!(
        env.layout
            .credentials
            .load("SESSDATA")
            .unwrap()
            .as_deref(),
        Some("legacy-sess-placeholder")
    );
    assert_eq!(
        env.layout
            .credentials
            .load("bili_jct")
            .unwrap()
            .as_deref(),
        Some("legacy-jct-placeholder")
    );
    assert_eq!(
        env.layout
            .credentials
            .load("DedeUserID")
            .unwrap()
            .as_deref(),
        Some("123456789")
    );

    let (status, library) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert!(library["settings"].get("sessdata").is_none());
    assert!(library["settings"].get("biliJct").is_none());
    assert_eq!(library["settings"]["hasCookie"], true);
    assert_eq!(library["settings"]["dedeUserId"], "123456789");

    let disk_text = std::fs::read_to_string(env.library_file()).unwrap();
    assert!(!disk_text.contains("legacy-sess-placeholder"));
    assert!(!disk_text.contains("legacy-jct-placeholder"));
    let disk: Value = serde_json::from_str(&disk_text).unwrap();
    assert_eq!(disk["settings"]["sessdata"], "");
    assert_eq!(disk["settings"]["biliJct"], "");
    assert_eq!(disk["settings"]["dedeUserId"], "123456789");
    assert_eq!(disk["version"], 1);

    // 预注入 CredentialStore 的值同步进内存设置，并通过 PATCH /api/settings 脱敏返回。
    let layout2 = TestLayout::new("credentials-store");
    layout2
        .credentials
        .save("SESSDATA", "store-sess-placeholder")
        .unwrap();
    layout2
        .credentials
        .save("bili_jct", "store-jct-placeholder")
        .unwrap();
    layout2
        .credentials
        .save("DedeUserID", "987654321")
        .unwrap();
    let env2 = layout2.start(|config| config).await;
    let (status, library) = env2.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(library["settings"]["hasCookie"], true);
    assert_eq!(library["settings"]["dedeUserId"], "987654321");
    assert!(library["settings"].get("sessdata").is_none());
    assert!(library["settings"].get("biliJct").is_none());
    let disk_text = std::fs::read_to_string(env2.library_file()).unwrap();
    assert!(!disk_text.contains("store-sess-placeholder"));
    assert!(!disk_text.contains("store-jct-placeholder"));

    // 设置补丁写入敏感字段也只进凭据接缝，不回显明文。
    let (status, patched) = env2
        .patch_json(
            "/api/settings",
            json!({"sessdata": "patched-sess-placeholder", "biliJct": "patched-jct-placeholder"}),
        )
        .await;
    assert_eq!(status, 200);
    assert!(patched["settings"].get("sessdata").is_none());
    assert!(patched["settings"].get("biliJct").is_none());
    assert_eq!(patched["settings"]["hasCookie"], true);
    assert_eq!(
        env2.layout
            .credentials
            .load("SESSDATA")
            .unwrap()
            .as_deref(),
        Some("patched-sess-placeholder")
    );
    let disk_text = std::fs::read_to_string(env2.library_file()).unwrap();
    assert!(!disk_text.contains("patched-sess-placeholder"));
    assert!(!disk_text.contains("patched-jct-placeholder"));

    // 登出删除凭据并清空设置。
    let (status, logout) = env2.post_json("/api/auth/logout", json!({})).await;
    assert_eq!(status, 200);
    assert_eq!(logout, json!({"ok": true}));
    assert_eq!(env2.layout.credentials.load("SESSDATA").unwrap(), None);
    assert_eq!(env2.layout.credentials.load("bili_jct").unwrap(), None);
    assert_eq!(env2.layout.credentials.load("DedeUserID").unwrap(), None);
    let (_, library) = env2.get_json("/api/library").await;
    assert_eq!(library["settings"]["hasCookie"], false);
    assert_eq!(library["settings"]["dedeUserId"], "");
    assert_eq!(library["settings"]["user"], Value::Null);
}

#[tokio::test]
async fn cookie_login_logout_and_qr_routes_use_mock_endpoints() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => {
            let cookie = request.header("cookie").unwrap_or("");
            if cookie.contains("placeholder-bad") {
                json_response(
                    200,
                    json!({"code": 0, "data": {"isLogin": false}}),
                )
            } else {
                json_response(200, nav_payload())
            }
        }
        "/x/passport-login/web/qrcode/generate" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "url": "https://passport.bilibili.com/app/qrcode?k=testkey",
                    "qrcode_key": "testkey"
                }
            }),
        ),
        "/x/passport-login/web/qrcode/poll" => {
            let query = request.query.clone();
            if query.contains("success_key") {
                json_response(
                    200,
                    json!({
                        "code": 0,
                        "data": {
                            "code": 0,
                            "message": "",
                            "url": "https://passport.biligame.com/crossDomain?SESSDATA=placeholder-qr-sess&bili_jct=placeholder-qr-jct&DedeUserID=654321"
                        }
                    }),
                )
            } else if query.contains("expired_key") {
                json_response(
                    200,
                    json!({"code": 0, "data": {"code": 86038, "message": ""}}),
                )
            } else {
                json_response(
                    200,
                    json!({"code": 0, "data": {"code": 86101, "message": "未扫码"}}),
                )
            }
        }
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("auth-mock")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (status, auth) = env.get_json("/api/auth/status").await;
    assert_eq!(status, 200);
    assert_eq!(auth["loggedIn"], false);
    assert_eq!(auth["hasCookie"], false);
    assert_eq!(auth["user"], Value::Null);

    // 粘贴 Cookie 登录：校验 nav 并保存凭据。
    let (status, login) = env
        .post_json(
            "/api/auth/cookie",
            json!({"cookie": "SESSDATA=placeholder-cookie-sess; bili_jct=placeholder-cookie-jct; DedeUserID=123456"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(login["status"], "success");
    assert_eq!(login["message"], "登录成功");
    assert_eq!(login["user"]["uname"], "测试用户");
    assert_eq!(login["user"]["face"], "https://i0.hdslb.com/face.jpg");
    assert_eq!(
        env.layout
            .credentials
            .load("SESSDATA")
            .unwrap()
            .as_deref(),
        Some("placeholder-cookie-sess")
    );
    assert_eq!(
        env.layout
            .credentials
            .load("bili_jct")
            .unwrap()
            .as_deref(),
        Some("placeholder-cookie-jct")
    );
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["settings"]["hasCookie"], true);
    assert_eq!(library["settings"]["dedeUserId"], "123456");
    assert!(library["settings"].get("sessdata").is_none());
    assert!(library["settings"].get("biliJct").is_none());
    let disk_text = std::fs::read_to_string(env.library_file()).unwrap();
    assert!(!disk_text.contains("placeholder-cookie-sess"));
    assert!(!disk_text.contains("placeholder-cookie-jct"));

    let (status, auth) = env.get_json("/api/auth/status?refresh=1").await;
    assert_eq!(status, 200);
    assert_eq!(auth["loggedIn"], true);
    assert_eq!(auth["hasCookie"], true);
    assert_eq!(auth["user"]["uname"], "测试用户");

    // 无效 Cookie → 401 中文提示。
    let (status, invalid) = env
        .post_json(
            "/api/auth/cookie",
            json!({"sessdata": "placeholder-bad"}),
        )
        .await;
    assert_eq!(status, 401);
    assert!(invalid["error"]
        .as_str()
        .unwrap()
        .contains("Cookie 无效或已过期"));

    // 空输入 → 400。
    let (status, empty) = env.post_json("/api/auth/cookie", json!({"cookie": ""})).await;
    assert_eq!(status, 400);
    assert!(empty["error"].is_string());

    // 登出清空凭据与内存设置。
    let (status, logout) = env.post_json("/api/auth/logout", json!({})).await;
    assert_eq!(status, 200);
    assert_eq!(logout, json!({"ok": true}));
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["settings"]["hasCookie"], false);
    assert_eq!(library["settings"]["user"], Value::Null);

    // 扫码登录：create → waiting/expired/success。
    let (status, qr) = env.post_json("/api/auth/qr/create", json!({})).await;
    assert_eq!(status, 200);
    assert_eq!(qr["qrcodeKey"], "testkey");
    assert_eq!(qr["url"], "https://passport.bilibili.com/app/qrcode?k=testkey");
    assert!(qr["svg"].as_str().unwrap().contains("<svg"));

    let (status, poll) = env.get_json("/api/auth/qr/poll?key=wait_key").await;
    assert_eq!(status, 200);
    assert_eq!(poll["status"], "waiting");
    assert_eq!(poll["message"], "请使用 Bilibili 手机 App 扫码");
    assert!(poll.get("user").is_none());

    let (status, poll) = env.get_json("/api/auth/qr/poll?key=expired_key").await;
    assert_eq!(status, 200);
    assert_eq!(poll["status"], "expired");

    let (status, poll) = env.get_json("/api/auth/qr/poll?key=success_key").await;
    assert_eq!(status, 200);
    assert_eq!(poll["status"], "success");
    assert_eq!(poll["message"], "登录成功");
    assert_eq!(poll["user"]["uname"], "测试用户");
    assert_eq!(
        env.layout
            .credentials
            .load("SESSDATA")
            .unwrap()
            .as_deref(),
        Some("placeholder-qr-sess")
    );
    assert_eq!(
        env.layout
            .credentials
            .load("bili_jct")
            .unwrap()
            .as_deref(),
        Some("placeholder-qr-jct")
    );
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["settings"]["hasCookie"], true);
    assert_eq!(library["settings"]["dedeUserId"], "654321");

    let (status, missing) = env.get_json("/api/auth/qr/poll").await;
    assert_eq!(status, 400);
    assert_eq!(missing["error"], "缺少 qrcode_key");
}

#[tokio::test]
async fn import_patch_clean_delete_and_playlist_crud() {
    let env = TestLayout::new("crud").start(|config| config).await;

    let import_payload = json!({
        "items": [
            {
                "source": "bilibili",
                "bvid": test_bvid(),
                "cid": 12345,
                "page": 1,
                "title": "《晴天》- 周杰伦",
                "artist": "未知歌手",
                "album": "专辑",
                "cover": "https://i0.hdslb.com/bfs/archive/baseline.jpg",
                "duration": 210,
                "sourceUrl": format!("https://www.bilibili.com/video/{}", test_bvid())
            },
            {
                "source": "local",
                "title": "[1080P] 夜曲",
                "artist": "周杰伦",
                "duration": 200
            }
        ],
        "newPlaylistName": "导入歌单"
    });
    let (status, imported) = env.post_json("/api/tracks/import", import_payload).await;
    assert_eq!(status, 200);
    let added = imported["added"].as_array().expect("added 数组");
    assert_eq!(added.len(), 2);
    let track1 = &added[0];
    let track2 = &added[1];
    let id1 = track1["id"].as_str().unwrap().to_string();
    let id2 = track2["id"].as_str().unwrap().to_string();
    assert!(id1.starts_with("tr_"));
    assert_eq!(id1.len(), 13);
    assert_eq!(track1["title"], "《晴天》- 周杰伦");
    assert_eq!(track1["artist"], "未知歌手");
    assert_eq!(track1["cached"], false);
    assert_eq!(track1["caching"], false);
    assert_eq!(track1["coverProxy"], format!("/api/cover/{id1}"));
    assert_eq!(track1["favorite"], false);
    assert_eq!(track1["trimStart"], 0.0);
    assert_eq!(track1["trimEnd"], 0.0);
    assert_eq!(track1["playCount"], 0);
    assert_eq!(track2["source"], "local");
    assert_eq!(track2["coverProxy"], "");

    let playlist = &imported["playlist"];
    let playlist_id = playlist["id"].as_str().unwrap().to_string();
    assert!(playlist_id.starts_with("pl_"));
    assert_eq!(playlist["name"], "导入歌单");
    assert_eq!(playlist["trackIds"], json!([id1, id2]));
    assert!(playlist["createdAt"].is_i64());

    // 同 bvid+cid 重复导入复用既有曲目。
    let (status, duplicate) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "重复条目",
                    "artist": "忽略"
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(duplicate["added"][0]["id"], id1.as_str());
    assert_eq!(duplicate["playlist"], Value::Null);
    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 2);

    // 空 items → 400。
    let (status, empty) = env
        .post_json("/api/tracks/import", json!({"items": []}))
        .await;
    assert_eq!(status, 400);
    assert_eq!(empty["error"], "没有可导入的曲目");

    // PATCH 曲目白名单字段；cover 被忽略。
    let (status, patched) = env
        .patch_json(
            &format!("/api/tracks/{id1}"),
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
    assert_eq!(
        patched_track["cover"],
        "https://i0.hdslb.com/bfs/archive/baseline.jpg"
    );
    let (status, missing) = env
        .patch_json("/api/tracks/tr_missing", json!({"title": "x"}))
        .await;
    assert_eq!(status, 404);
    assert_eq!(missing["error"], "曲目不存在");

    // 清洗歌名：ids 子集与全量。
    let (status, clean) = env
        .post_json("/api/tracks/clean_names", json!({"ids": [id1]}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(clean["changed"], 0);

    let (status, _) = env
        .patch_json(
            &format!("/api/tracks/{id1}"),
            json!({"title": "《晴天》- 周杰伦", "artist": "未知歌手"}),
        )
        .await;
    assert_eq!(status, 200);
    let (status, clean) = env
        .post_json("/api/tracks/clean_names", json!({}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(clean["changed"], 2);
    let (_, library) = env.get_json("/api/library").await;
    let cleaned = library["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|track| track["id"] == id1.as_str())
        .unwrap();
    assert_eq!(cleaned["title"], "晴天");
    assert_eq!(cleaned["artist"], "周杰伦");
    let id2_track = library["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|track| track["id"] == id2.as_str())
        .unwrap();
    assert_eq!(id2_track["title"], "夜曲");

    // 歌单 CRUD。
    let (status, invalid) = env
        .post_json("/api/playlists", json!({"name": "   "}))
        .await;
    assert_eq!(status, 400);
    assert_eq!(invalid["error"], "歌单名不能为空");

    let (status, created) = env
        .post_json("/api/playlists", json!({"name": "通勤歌单"}))
        .await;
    assert_eq!(status, 200);
    let commute_id = created["playlist"]["id"].as_str().unwrap().to_string();
    assert!(commute_id.starts_with("pl_"));
    assert_eq!(created["playlist"]["name"], "通勤歌单");
    assert_eq!(created["playlist"]["trackIds"], json!([]));

    let (status, patched) = env
        .patch_json(
            &format!("/api/playlists/{commute_id}"),
            json!({"name": "夜跑歌单", "addTrackId": id1, "removeTrackId": "tr_missing"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(patched["playlist"]["name"], "夜跑歌单");
    assert_eq!(patched["playlist"]["trackIds"], json!([id1]));

    let (_, repeated) = env
        .patch_json(
            &format!("/api/playlists/{commute_id}"),
            json!({"addTrackId": id1}),
        )
        .await;
    assert_eq!(repeated["playlist"]["trackIds"], json!([id1]));

    let (_, removed) = env
        .patch_json(
            &format!("/api/playlists/{commute_id}"),
            json!({"removeTrackId": id1}),
        )
        .await;
    assert_eq!(removed["playlist"]["trackIds"], json!([]));

    let (status, missing_pl) = env
        .patch_json("/api/playlists/pl_missing", json!({"name": "不存在"}))
        .await;
    assert_eq!(status, 404);
    assert_eq!(missing_pl["error"], "歌单不存在");

    let (status, deleted_pl) = env.delete_json(&format!("/api/playlists/{commute_id}")).await;
    assert_eq!(status, 200);
    assert_eq!(deleted_pl, json!({"ok": true}));
    let (status, deleted_missing) = env.delete_json("/api/playlists/pl_missing").await;
    assert_eq!(status, 200);
    assert_eq!(deleted_missing, json!({"ok": true}));

    // 删除曲目会从歌单引用中移除并清理缓存。
    let (status, deleted) = env.delete_json(&format!("/api/tracks/{id1}")).await;
    assert_eq!(status, 200);
    assert_eq!(deleted["ok"], true);
    assert_eq!(deleted["cache"], json!({"cachedCount": 0, "cachedBytes": 0}));
    let (_, library) = env.get_json("/api/library").await;
    assert!(library["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .all(|track| track["id"] != id1.as_str()));
    let import_playlist = library["playlists"]
        .as_array()
        .unwrap()
        .iter()
        .find(|playlist| playlist["id"] == playlist_id.as_str())
        .unwrap();
    assert_eq!(import_playlist["trackIds"], json!([id2]));
    let (status, second_delete) = env.delete_json(&format!("/api/tracks/{id1}")).await;
    assert_eq!(status, 404);
    assert_eq!(second_delete["error"], "曲目不存在");

    // 磁盘 v1 数据同步更新。
    let disk: Value = serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["tracks"].as_array().unwrap().len(), 1);
    assert_eq!(disk["playlists"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn missing_cid_import_resolves_view_and_split_chapters() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/web-interface/view" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "bvid": test_bvid(),
                    "title": "合集视频",
                    "pic": "http://i0.hdslb.com/pic.jpg",
                    "duration": 300,
                    "desc": "00:00 简介一\n01:40 简介二",
                    "owner": {"name": "UP主"},
                    "cid": 4242,
                    "pages": [
                        {"cid": 4242, "page": 1, "part": "第一首", "duration": 100},
                        {"cid": 4243, "page": 2, "part": "第二首", "duration": 200}
                    ]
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
                        {"type": 2, "content": "第二章", "from": 120, "to": 300}
                    ]
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("import-resolve-chapters")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    // 缺失 cid 的 B 站项先调用 resolve_view 补齐再落库。
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "title": "占位标题",
                    "artist": "占位歌手",
                    "duration": 10
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let added = &imported["added"][0];
    let track_id = added["id"].as_str().unwrap().to_string();
    assert_eq!(added["cid"], 4242);
    assert_eq!(added["title"], "第一首");
    assert_eq!(added["artist"], "UP主");
    assert_eq!(added["album"], "合集视频");
    assert_eq!(added["page"], 1);
    assert_eq!(added["duration"], 100);
    assert_eq!(added["cover"], "https://i0.hdslb.com/pic.jpg");
    assert_eq!(
        added["sourceUrl"],
        format!("https://www.bilibili.com/video/{}?p=1", test_bvid())
    );
    assert!(mock.count_path("/x/web-interface/view") >= 1);

    // 拆分章节：生成新歌单与两个章节曲目。
    let (status, split) = env
        .post_json(&format!("/api/tracks/{track_id}/split_chapters"), json!({}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(split["count"], 2);
    let split_playlist = &split["playlist"];
    assert_eq!(split_playlist["name"], "第一首");
    assert_eq!(split_playlist["trackIds"].as_array().unwrap().len(), 2);
    let chapter_tracks = split["tracks"].as_array().unwrap();
    assert_eq!(chapter_tracks.len(), 2);
    assert_eq!(chapter_tracks[0]["title"], "第一章");
    assert_eq!(chapter_tracks[0]["isChapter"], true);
    assert_eq!(chapter_tracks[0]["trimStart"], 0.0);
    assert_eq!(chapter_tracks[0]["trimEnd"], 120.0);
    assert_eq!(chapter_tracks[0]["duration"], 120);
    assert_eq!(chapter_tracks[0]["cacheKey"], track_id.as_str());
    assert_eq!(chapter_tracks[1]["title"], "第二章");
    assert_eq!(chapter_tracks[1]["trimStart"], 120.0);
    assert_eq!(chapter_tracks[1]["trimEnd"], 300.0);
    assert_eq!(chapter_tracks[1]["duration"], 180);
    assert_eq!(
        chapter_tracks[0]["sourceUrl"],
        format!("https://www.bilibili.com/video/{}?t=0", test_bvid())
    );

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 3);
    assert_eq!(library["playlists"].as_array().unwrap().len(), 1);

    // 不存在的曲目与本地曲目拆章返回 400。
    let (status, missing) = env
        .post_json("/api/tracks/tr_missing/split_chapters", json!({}))
        .await;
    assert_eq!(status, 400);
    assert_eq!(missing["error"], "仅支持 B 站视频拆分");
}

#[tokio::test]
async fn settings_patch_cache_clear_and_redaction() {
    let env = TestLayout::new("settings-cache").start(|config| config).await;
    let audio_dir = env.audio_cache_dir();
    std::fs::create_dir_all(&audio_dir).unwrap();
    let cache_file = audio_dir.join("tr_demo.m4a");
    std::fs::write(&cache_file, vec![b'x'; 128]).unwrap();
    let part_file = audio_dir.join("tr_demo.m4a.part");
    std::fs::write(&part_file, b"part").unwrap();

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["cache"], json!({"cachedCount": 1, "cachedBytes": 128}));

    let (status, patched) = env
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
    let settings = &patched["settings"];
    assert_eq!(settings["volume"], 0.5);
    assert_eq!(settings["playMode"], "loop");
    assert_eq!(settings["visualizer"], true);
    assert_eq!(settings["enableHiRes"], false);
    assert_eq!(settings["maxCacheMB"], 1000);
    assert_eq!(settings["autoCache"], true);
    assert_eq!(settings["hasCookie"], false);
    assert!(settings.get("sessdata").is_none());
    assert!(settings.get("biliJct").is_none());
    assert_eq!(patched["cache"], json!({"cachedCount": 1, "cachedBytes": 128}));

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["settings"]["volume"], 0.5);
    assert_eq!(library["settings"]["playMode"], "loop");

    // maxCacheMB=0 删除缓存并同步 autoCache=false。
    let (status, zero) = env
        .patch_json("/api/settings", json!({"maxCacheMB": 0}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(zero["settings"]["maxCacheMB"], 0);
    assert_eq!(zero["settings"]["autoCache"], false);
    assert_eq!(zero["cache"], json!({"cachedCount": 0, "cachedBytes": 0}));
    assert!(!cache_file.exists());
    // .part 不参与容量清理。
    assert!(part_file.exists());

    // 清空音频缓存（BW-023：近 5 分钟活跃 .part 受保护，陈旧 .part 才清理）。
    std::fs::write(&cache_file, vec![b'y'; 64]).unwrap();
    let (status, cleared) = env.post_json("/api/cache/clear", json!({})).await;
    assert_eq!(status, 200);
    assert_eq!(
        cleared,
        json!({"ok": true, "cache": {"cachedCount": 0, "cachedBytes": 0}})
    );
    assert!(!cache_file.exists());
    assert!(part_file.exists(), "fresh active .part must be preserved");
    let stale_time = std::time::SystemTime::now() - std::time::Duration::from_secs(600);
    std::fs::OpenOptions::new()
        .write(true)
        .open(&part_file)
        .unwrap()
        .set_modified(stale_time)
        .unwrap();
    let (status, _) = env.post_json("/api/cache/clear", json!({})).await;
    assert_eq!(status, 200);
    assert!(!part_file.exists(), "stale .part must be cleaned");

    let disk: Value =
        serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["settings"]["volume"], 0.5);
    assert_eq!(disk["settings"]["maxCacheMB"], 0);
    assert_eq!(disk["settings"]["autoCache"], false);
    // 敏感字段仍以空字符串保留 v1 Schema 键。
    assert_eq!(disk["settings"]["sessdata"], "");
    assert_eq!(disk["settings"]["biliJct"], "");
    for entry in std::fs::read_dir(env.data_dir()).unwrap() {
        let name = entry.unwrap().file_name().to_string_lossy().to_string();
        assert!(!name.ends_with(".tmp"));
    }
}

struct CaptureOpener {
    urls: Arc<Mutex<Vec<String>>>,
}

impl ExternalOpener for CaptureOpener {
    fn open(&self, url: &str) -> Result<(), CoreError> {
        self.urls
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .push(url.to_string());
        Ok(())
    }
}

#[tokio::test]
async fn open_external_validates_scheme_and_uses_injected_opener() {
    let urls = Arc::new(Mutex::new(Vec::<String>::new()));
    let opener: Arc<dyn ExternalOpener + Send + Sync> = Arc::new(CaptureOpener {
        urls: urls.clone(),
    });
    let env = TestLayout::new("open-external")
        .start(move |config| config.with_external_opener(opener))
        .await;

    let unsafe_urls = [
        "javascript:alert(1)",
        "file:///C:/Windows/win.ini",
        "data:text/html,<script>alert(1)</script>",
        "ftp://example.com/file",
        "https://",
        "http://",
        "/relative/path",
        "",
        "https://example.com/a\nb",
        "https://example.com/a\r\nb",
        "https://example.com/a\0b",
        "https://example.com/a\x7fb",
    ];
    for url in unsafe_urls {
        let (status, body) = env
            .post_json("/api/open_external", json!({"url": url}))
            .await;
        assert_eq!(status, 400, "url={url}");
        assert!(body["error"].is_string(), "url={url}");
    }
    assert!(urls.lock().unwrap().is_empty());

    let (status, body) = env
        .post_json(
            "/api/open_external",
            json!({"url": "https://example.com/watch?v=1"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(body, json!({"ok": true}));
    let (status, _) = env
        .post_json(
            "/api/open_external",
            json!({"url": "http://localhost:8080/path"}),
        )
        .await;
    assert_eq!(status, 200);
    // 含 shell 元字符（& / | / %COMSPEC%）的合法 URL 原样单字符串传递给 opener，不经 cmd 拆分。
    let metachar_url = "https://www.bilibili.com/video/BV1xx411c7mD?p=2&t=30&x=a|b&env=%COMSPEC%";
    let (status, _) = env
        .post_json("/api/open_external", json!({"url": metachar_url}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(
        *urls.lock().unwrap(),
        vec![
            "https://example.com/watch?v=1".to_string(),
            "http://localhost:8080/path".to_string(),
            metachar_url.to_string(),
        ]
    );
}

#[tokio::test]
async fn resolve_bilibili_links_and_external_ytdlp() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/view" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "bvid": test_bvid(),
                    "title": "测试视频",
                    "pic": "http://i0.hdslb.com/pic.jpg",
                    "duration": 200,
                    "owner": {"name": "UP主"},
                    "pages": [{"cid": 4242, "page": 1, "duration": 200}]
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("resolve-bili")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (status, resolved) = env
        .post_json(
            "/api/resolve",
            json!({"input": format!("https://www.bilibili.com/video/{}?p=2", test_bvid())}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(resolved["title"], "测试视频");
    assert_eq!(resolved["artist"], "UP主");
    assert_eq!(resolved["cover"], "https://i0.hdslb.com/pic.jpg");
    assert_eq!(resolved["isMultiPart"], false);
    assert_eq!(resolved["requestedPage"], 2);
    assert_eq!(resolved["items"][0]["cid"], 4242);
    assert_eq!(resolved["items"][0]["bvid"], test_bvid());
    assert_eq!(
        resolved["items"][0]["sourceUrl"],
        format!("https://www.bilibili.com/video/{}", test_bvid())
    );

    let (status, bare) = env
        .post_json("/api/resolve", json!({"input": test_bvid()}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(bare["requestedPage"], Value::Null);

    let (status, empty) = env.post_json("/api/resolve", json!({"input": ""})).await;
    assert_eq!(status, 400);
    assert_eq!(empty["error"], "请粘贴 B 站视频链接或 BV 号");

    let (status, unknown) = env
        .post_json("/api/resolve", json!({"input": "not a link"}))
        .await;
    assert_eq!(status, 400);
    assert_eq!(unknown["error"], "未识别到有效的 B 站 BV 号或视频链接");

    // 未配置外部 yt-dlp 时非 B 站链接返回 400 精确提示。
    let (status, no_ytdlp) = env
        .post_json(
            "/api/resolve",
            json!({"input": "https://example.com/watch?v=1"}),
        )
        .await;
    assert_eq!(status, 400);
    assert_eq!(
        no_ytdlp["error"],
        "非 B 站链接需要配置外部 yt-dlp 支持"
    );

    // 配置假 yt-dlp 可执行文件后走 --dump-single-json；Windows 禁止 .cmd/.bat 脚本。
    let tools = common::TempDir::new("fake-ytdlp");
    let fixture = tools.path().join("fixture.json");
    std::fs::write(
        &fixture,
        serde_json::to_string(&json!({
            "title": "外部测试曲目",
            "uploader": "外部UP",
            "thumbnail": "http://127.0.0.1/thumb.jpg",
            "duration": 123,
            "url": "http://127.0.0.1/media.m4a"
        }))
        .unwrap(),
    )
    .unwrap();
    #[cfg(windows)]
    {
        let marker = tools.path().join("should_not_run.txt");
        let cmd_script = tools.path().join("evil-ytdlp.cmd");
        std::fs::write(
            &cmd_script,
            format!("@echo off\r\necho pwned > \"{}\"\r\n", marker.display()),
        )
        .unwrap();
        let env_cmd = TestLayout::new("resolve-ytdlp-reject-cmd")
            .start(move |config| config.with_yt_dlp_path(Some(cmd_script)))
            .await;
        let (status, rejected) = env_cmd
            .post_json(
                "/api/resolve",
                json!({"input": "https://example.com/watch?v=1&x=%COMSPEC%"}),
            )
            .await;
        assert_eq!(status, 400);
        assert!(rejected["error"]
            .as_str()
            .unwrap_or("")
            .contains(".bat/.cmd"));
        assert!(!marker.exists(), ".cmd 脚本绝不能被执行");
    }
    let script = {
        #[cfg(windows)]
        {
            let src = tools.path().join("fake_ytdlp.rs");
            let exe = tools.path().join("yt-dlp.exe");
            std::fs::write(
                &src,
                r#"fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(|s| s.as_str()) != Some("--dump-single-json") {
        std::process::exit(9);
    }
    let has_format = args.iter().position(|a| a == "-f")
        .and_then(|i| args.get(i + 1))
        .map(|v| v.as_str()) == Some("bestaudio[ext=m4a]/bestaudio/best");
    if !has_format || !args.iter().any(|a| a == "--") {
        std::process::exit(10);
    }
    let dir = std::env::current_exe().unwrap().parent().unwrap().to_path_buf();
    let content = std::fs::read_to_string(dir.join("fixture.json")).unwrap();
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
                .expect("编译测试用 yt-dlp.exe");
            assert!(compiled.success(), "编译 yt-dlp.exe 失败");
            exe
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let path = tools.path().join("yt-dlp");
            std::fs::write(
                &path,
                "#!/bin/sh\nif [ \"$1\" = \"--dump-single-json\" ] && printf '%s\\n' \"$@\" | grep -qx -- '--' && printf '%s\\n' \"$@\" | grep -qx -- '-f'; then cat \"$(dirname \"$0\")/fixture.json\"; else exit 9; fi\n",
            )
            .unwrap();
            let mut perms = std::fs::metadata(&path).unwrap().permissions();
            perms.set_mode(0o755);
            std::fs::set_permissions(&path, perms).unwrap();
            path
        }
    };
    let env = TestLayout::new("resolve-ytdlp")
        .start(move |config| config.with_yt_dlp_path(Some(script)))
        .await;
    let (status, external) = env
        .post_json(
            "/api/resolve",
            json!({"input": "https://example.com/watch?v=1"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(external["title"], "外部测试曲目");
    assert_eq!(external["artist"], "外部UP");
    assert_eq!(external["isMultiPart"], false);
    assert_eq!(external["items"][0]["source"], "ytdlp");
    assert_eq!(external["items"][0]["duration"], 123);
    assert_eq!(external["items"][0]["directUrl"], "http://127.0.0.1/media.m4a");
    assert_eq!(
        external["items"][0]["sourceUrl"],
        "https://example.com/watch?v=1"
    );
}

#[tokio::test]
async fn recommend_search_fav_and_qualities_use_mock_endpoints() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/space/wbi/arc/search" => json_response(
            200,
            json!({"code": 0, "data": {"list": {"vlist": []}}}),
        ),
        "/x/web-interface/wbi/search/type" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "result": [{
                        "bvid": test_bvid(),
                        "title": "<em>测试歌曲</em>",
                        "author": "音乐UP",
                        "pic": "//i0.hdslb.com/test.jpg",
                        "duration": "03:30",
                        "play": 1234
                    }]
                }
            }),
        ),
        "/x/v3/fav/folder/created/list-all" => json_response(
            200,
            json!({
                "code": 0,
                "data": {"list": [{"id": 100, "title": "收藏夹一", "media_count": 3}]}
            }),
        ),
        "/x/v3/fav/resource/list" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "medias": [
                        {
                            "bvid": test_bvid(),
                            "title": "收藏视频",
                            "cover": "http://i0.hdslb.com/cover.jpg",
                            "upper": {"name": "UP主"},
                            "duration": 180,
                            "attr": 0
                        },
                        {"bvid": "BVdeleted001", "title": "已删除", "attr": 9, "duration": 100}
                    ],
                    "has_more": true
                }
            }),
        ),
        "/x/player/wbi/playurl" => json_response(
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
                            "baseUrl": "http://127.0.0.1/audio.m4a"
                        }]
                    }
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let layout = TestLayout::new("recommend-search-fav");
    layout
        .credentials
        .save("SESSDATA", "placeholder-sess")
        .unwrap();
    layout
        .credentials
        .save("DedeUserID", "123456")
        .unwrap();
    let env = layout
        .start(|config| config.with_endpoints(endpoints))
        .await;

    // 推荐流（hires 模式）。
    let (status, recommend) = env.get_json("/api/recommend?mode=hires&page=1").await;
    assert_eq!(status, 200);
    assert_eq!(recommend["mode"], "hires");
    assert_eq!(recommend["page"], 1);
    assert_eq!(recommend["loggedIn"], true);
    let items = recommend["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["bvid"], test_bvid());
    assert_eq!(items[0]["title"], "测试歌曲");
    assert_eq!(items[0]["artist"], "音乐UP");
    assert_eq!(items[0]["cover"], "https://i0.hdslb.com/test.jpg");
    assert_eq!(items[0]["duration"], 210);
    assert_eq!(items[0]["views"], 1234);

    // 搜索聚合（click 排序）。
    let (status, search) = env.get_json("/api/search?q=测试&page=1&order=click").await;
    assert_eq!(status, 200);
    assert_eq!(search["query"], "测试");
    assert_eq!(search["page"], 1);
    assert_eq!(search["order"], "click");
    let search_items = search["items"].as_array().unwrap();
    assert_eq!(search_items.len(), 1);
    assert_eq!(search_items[0]["bvid"], test_bvid());
    let (status, missing_q) = env.get_json("/api/search").await;
    assert_eq!(status, 400);
    assert_eq!(missing_q["error"], "请输入搜索关键词");

    // 收藏夹目录与内容。
    let (status, folders) = env.get_json("/api/fav/folders").await;
    assert_eq!(status, 200);
    assert_eq!(
        folders,
        json!({"folders": [{"id": 100, "title": "收藏夹一", "count": 3}]})
    );
    let (status, fav_items) = env.get_json("/api/fav/items?media_id=100&page=2").await;
    assert_eq!(status, 200);
    assert_eq!(fav_items["hasMore"], true);
    let fav_list = fav_items["items"].as_array().unwrap();
    assert_eq!(fav_list.len(), 1);
    assert_eq!(fav_list[0]["bvid"], test_bvid());
    assert_eq!(fav_list[0]["title"], "收藏视频");
    assert_eq!(fav_list[0]["cover"], "https://i0.hdslb.com/cover.jpg");
    assert_eq!(fav_list[0]["artist"], "UP主");
    assert_eq!(fav_list[0]["duration"], 180);
    let (status, missing_media) = env.get_json("/api/fav/items").await;
    assert_eq!(status, 400);
    assert_eq!(missing_media["error"], "缺少 media_id");
    // 收藏夹请求携带登录 Cookie 头。
    let folder_request = mock
        .requests()
        .into_iter()
        .find(|request| request.path == "/x/v3/fav/folder/created/list-all")
        .expect("收藏夹请求");
    assert!(folder_request
        .header("cookie")
        .unwrap_or("")
        .contains("SESSDATA=placeholder-sess"));

    // 导入曲目并查询清晰度。
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": test_bvid(),
                    "cid": 12345,
                    "title": "测试歌曲",
                    "artist": "音乐UP",
                    "duration": 210
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();
    let (status, qualities) = env
        .get_json(&format!("/api/tracks/{track_id}/qualities"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(qualities["activeQn"], 80);
    assert_eq!(qualities["preferredQn"], 0);
    assert_eq!(qualities["enableHiRes"], true);
    assert_eq!(qualities["audioQuality"], "AAC 132k");
    assert_eq!(qualities["hasFlac"], false);
    let quality_list = qualities["qualities"].as_array().unwrap();
    assert_eq!(quality_list.len(), 5);
    assert_eq!(quality_list[0]["qn"], 112);
    assert_eq!(quality_list[0]["label"], "1080P 高码率");
    assert_eq!(quality_list[0]["vip"], true);
    assert_eq!(quality_list[1]["qn"], 80);
    assert_eq!(quality_list[1]["label"], "1080P 高清");
    assert_eq!(quality_list[1]["vip"], false);

    let (_, local_imported) = env
        .post_json(
            "/api/tracks/import",
            json!({"items": [{"source": "local", "title": "本地曲目", "artist": "本地音乐"}]}),
        )
        .await;
    let local_id = local_imported["added"][0]["id"].as_str().unwrap();
    let (status, local_qualities) = env
        .get_json(&format!("/api/tracks/{local_id}/qualities"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(
        local_qualities,
        json!({
            "qualities": [],
            "preferredQn": 0,
            "audioQuality": "本地无损",
            "hasFlac": false
        })
    );
    let (status, missing_track) = env.get_json("/api/tracks/tr_missing/qualities").await;
    assert_eq!(status, 404);
    assert_eq!(missing_track["error"], "曲目不存在");
}

#[tokio::test]
async fn lyrics_routes_use_mock_lyrics_sources_and_transcribe_falls_back_501() {
    let mock = MockServer::start(|request| match request.path.as_str() {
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
                "lrc": {"lyric": "[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着\n[00:09.00]童年的荡秋千\n[00:13.00]随记忆一直晃到现在"},
                "tlyric": {"lyric": "[00:01.20]The little yellow flower"}
            }),
        ),
        "/api/search" => json_response(200, json!([])),
        _ => text_response(404, "not found"),
    })
    .await;
    let lyrics_endpoints = LyricsEndpoints::new(
        mock.base_url.clone(),
        mock.base_url.clone(),
        mock.base_url.clone(),
    );
    let env = TestLayout::new("lyrics")
        .start(|config| config.with_lyrics_endpoints(lyrics_endpoints))
        .await;

    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "local",
                    "title": "晴天",
                    "artist": "周杰伦",
                    "duration": 240
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();

    // 候选检索（网易云 mock + LRCLIB 空）。
    let (status, search) = env
        .get_json(&format!("/api/tracks/{track_id}/lyrics/search?q=晴天"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(search["queries"], json!(["晴天"]));
    let candidates = search["candidates"].as_array().unwrap();
    assert!(!candidates.is_empty());
    let first = &candidates[0];
    assert_eq!(first["id"], "netease:111");
    assert_eq!(first["provider"], "netease");
    assert_eq!(first["title"], "晴天");
    assert_eq!(first["artist"], "周杰伦");
    assert_eq!(first["lineCount"], 4);
    assert_eq!(first["hasTrans"], true);
    assert_eq!(first["lines"].as_array().unwrap().len(), 4);
    assert_eq!(first["lines"][0]["text"], "故事的小黄花");
    assert_eq!(first["preview"], "故事的小黄花 / 从出生那年就飘着");

    // 保存歌词（lines 数组）→ 读取命中磁盘缓存。
    let lines = json!([
        {"time": 1.0, "text": "第一句", "trans": ""},
        {"time": 2.0, "text": "第二句", "trans": "Second"},
        {"time": 3.0, "text": "第三句", "trans": ""},
        {"time": 4.0, "text": "第四句", "trans": ""}
    ]);
    let (status, saved) = env
        .post_json(
            &format!("/api/tracks/{track_id}/lyrics"),
            json!({"lines": lines, "source": "测试歌词"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(saved["source"], "测试歌词");
    assert_eq!(saved["offset"], 0.0);
    assert_eq!(saved["lines"].as_array().unwrap().len(), 4);
    assert!(env
        .cache_dir()
        .join("lyrics")
        .join(format!("{track_id}.json"))
        .is_file());

    let (status, cached) = env
        .get_json(&format!("/api/tracks/{track_id}/lyrics"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(cached["source"], "测试歌词");
    assert_eq!(cached["lines"], lines);

    // 删除歌词缓存后在线自动匹配走 mock 网易云。
    let (status, deleted) = env
        .delete_json(&format!("/api/tracks/{track_id}/lyrics"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(deleted, json!({"ok": true}));
    let (status, online) = env
        .get_json(&format!("/api/tracks/{track_id}/lyrics"))
        .await;
    assert_eq!(status, 200);
    assert_eq!(online["lines"].as_array().unwrap().len(), 4);
    assert_eq!(online["source"], "晴天 · 周杰伦");
    assert_eq!(online["lines"][0]["trans"], "The little yellow flower");

    // 原生文本歌词保存。
    let (status, custom) = env
        .post_json(
            &format!("/api/tracks/{track_id}/lyrics"),
            json!({"rawText": "第一句\n第二句\n第三句\n第四句"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(custom["lines"].as_array().unwrap().len(), 4);
    assert!(custom["source"]
        .as_str()
        .unwrap()
        .contains("自定义文本歌词"));

    // 空歌词输入 → 400。
    let (status, empty) = env
        .post_json(
            &format!("/api/tracks/{track_id}/lyrics"),
            json!({"rawText": "   "}),
        )
        .await;
    assert_eq!(status, 400);
    assert_eq!(empty["error"], "未识别到有效歌词内容");

    // 本地 AI 听写降级为 501 固定中文提示。
    let (status, transcribe) = env
        .post_json(&format!("/api/tracks/{track_id}/lyrics/transcribe"), json!({}))
        .await;
    assert_eq!(status, 501);
    assert_eq!(
        transcribe["error"],
        "桌面轻量化版未内置本地 AI 语音转写（faster-whisper）"
    );
    let (status, missing) = env
        .post_json("/api/tracks/tr_missing/lyrics/transcribe", json!({}))
        .await;
    assert_eq!(status, 501);
    assert_eq!(
        missing["error"],
        "桌面轻量化版未内置本地 AI 语音转写（faster-whisper）"
    );

    // 缺失曲目的歌词读取/保存/候选返回 404。
    let (status, _) = env.get_json("/api/tracks/tr_missing/lyrics").await;
    assert_eq!(status, 404);
    let (status, _) = env.get_json("/api/tracks/tr_missing/lyrics/search").await;
    assert_eq!(status, 404);
    let (status, _) = env
        .post_json("/api/tracks/tr_missing/lyrics", json!({"rawText": "x"}))
        .await;
    assert_eq!(status, 404);
    let (status, ok) = env.delete_json("/api/tracks/tr_missing/lyrics").await;
    assert_eq!(status, 200);
    assert_eq!(ok, json!({"ok": true}));
}

#[tokio::test]
async fn ups_add_deduplicates_lists_and_deletes_with_mock_card() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/card" => {
            let mid = request
                .query_param("mid")
                .unwrap_or("0")
                .to_string();
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {"card": {"name": format!("UP昵称{mid}")}}
                }),
            )
        }
        _ => text_response(404, "not found"),
    })
    .await;
    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let env = TestLayout::new("ups")
        .start(|config| config.with_endpoints(endpoints))
        .await;

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["settings"]["priorityUps"].as_array().unwrap().len(), 2);

    let (status, added) = env
        .post_json(
            "/api/ups",
            json!({"input": "https://space.bilibili.com/123456789"}),
        )
        .await;
    assert_eq!(status, 200);
    let ups = added["priorityUps"].as_array().unwrap();
    assert_eq!(ups.len(), 3);
    assert_eq!(ups[2]["mid"], 123456789);
    assert_eq!(ups[2]["name"], "UP昵称123456789");
    assert_eq!(ups[2]["tag"], "关注 UP");
    assert_eq!(mock.count_path("/x/web-interface/card"), 1);

    // 重复添加直接返回提示且不再请求 card 接口。
    let (status, duplicate) = env
        .post_json(
            "/api/ups",
            json!({"input": "uid:123456789"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(duplicate["message"], "该 UP 已在聚合列表中");
    assert_eq!(duplicate["priorityUps"].as_array().unwrap().len(), 3);
    assert_eq!(mock.count_path("/x/web-interface/card"), 1);

    // 非法输入 → 400。
    let (status, invalid) = env
        .post_json("/api/ups", json!({"input": "abc"}))
        .await;
    assert_eq!(status, 400);
    assert_eq!(invalid["error"], "请粘贴 B 站 UP 主空间链接或数字 UID");

    // 删除后落盘持久化。
    let (status, deleted) = env.delete_json("/api/ups/123456789").await;
    assert_eq!(status, 200);
    assert_eq!(deleted["priorityUps"].as_array().unwrap().len(), 2);
    let disk: Value =
        serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["settings"]["priorityUps"].as_array().unwrap().len(), 2);
}

#[tokio::test]
async fn patch_settings_empty_sessdata_and_auth_status_clear_stale_user_and_invalid_patch_preserves_credentials() {
    let layout = TestLayout::new("settings-auth-consistency");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    // 模拟历史 library.json 残留 settings.user，但凭据存储里已无 SESSDATA。
    let stale_doc = json!({
        "version": 1,
        "tracks": [],
        "playlists": [],
        "settings": {
            "user": {"mid": 123456, "uname": "陈旧残留用户"}
        }
    });
    std::fs::write(
        layout.data_dir.join("library.json"),
        serde_json::to_string_pretty(&stale_doc).unwrap(),
    )
    .unwrap();
    let env = layout.start(|config| config).await;

    // GET /api/auth/status 无 Cookie 时同步清理残留 settings.user（对齐 server.py C-P1-6）。
    let (status, auth) = env.get_json("/api/auth/status").await;
    assert_eq!(status, 200);
    assert_eq!(auth["loggedIn"], false);
    assert_eq!(auth["hasCookie"], false);
    assert_eq!(auth["user"], Value::Null);
    let disk: Value =
        serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["settings"]["user"], Value::Null);

    // 写入凭据与 user 资料。
    let (status, _) = env
        .patch_json(
            "/api/settings",
            json!({
                "sessdata": "placeholder-valid-sess",
                "user": {"mid": 999, "uname": "已登录用户"}
            }),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(
        env.layout.credentials.load("SESSDATA").unwrap().as_deref(),
        Some("placeholder-valid-sess")
    );

    // 非法设置补丁（volume 类型非法）不得脏写凭据存储（C-P1-4）。
    let (status, bad_patch) = env
        .patch_json(
            "/api/settings",
            json!({
                "sessdata": "placeholder-dirty-sess",
                "volume": "not-a-number"
            }),
        )
        .await;
    assert_eq!(status, 400);
    assert!(bad_patch["error"].is_string());
    assert_eq!(
        env.layout.credentials.load("SESSDATA").unwrap().as_deref(),
        Some("placeholder-valid-sess"),
        "非法设置补丁不得污染 CredentialStore"
    );

    // PATCH /api/settings 传空 sessdata 时同步删除凭据并清理 settings.user（C-P1-6）。
    let (status, cleared) = env
        .patch_json("/api/settings", json!({"sessdata": "   "}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(cleared["settings"]["hasCookie"], false);
    assert_eq!(cleared["settings"]["user"], Value::Null);
    assert_eq!(env.layout.credentials.load("SESSDATA").unwrap(), None);
    let disk: Value =
        serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["settings"]["user"], Value::Null);
}

#[tokio::test]
async fn dynamic_ytdlp_settings_priority_health_capability_and_timeout_kills_process() {
    use std::time::{Duration, Instant};

    let tools = common::TempDir::new("dynamic-ytdlp");
    let fixture = tools.path().join("fixture.json");
    std::fs::write(
        &fixture,
        serde_json::to_string(&json!({
            "title": "动态配置曲目",
            "uploader": "动态UP",
            "thumbnail": "http://127.0.0.1/thumb.jpg",
            "duration": 99,
            "url": "http://127.0.0.1/dynamic.m4a"
        }))
        .unwrap(),
    )
    .unwrap();

    let fast_dir = tools.path().join("fast");
    let slow_dir = tools.path().join("slow");
    std::fs::create_dir_all(&fast_dir).unwrap();
    std::fs::create_dir_all(&slow_dir).unwrap();
    std::fs::copy(&fixture, fast_dir.join("fixture.json")).unwrap();

    let (fast_exe, slow_exe) = {
        #[cfg(windows)]
        {
            let rustc = std::env::var("RUSTC").unwrap_or_else(|_| "rustc".to_string());
            let fast_src = fast_dir.join("fast_ytdlp.rs");
            let fast_exe = fast_dir.join("yt-dlp.exe");
            std::fs::write(
                &fast_src,
                r#"fn main() {
    let dir = std::env::current_exe().unwrap().parent().unwrap().to_path_buf();
    let content = std::fs::read_to_string(dir.join("fixture.json")).unwrap();
    print!("{content}");
}
"#,
            )
            .unwrap();
            assert!(std::process::Command::new(&rustc)
                .arg(&fast_src)
                .arg("-o")
                .arg(&fast_exe)
                .status()
                .unwrap()
                .success());

            let slow_src = slow_dir.join("slow_ytdlp.rs");
            let slow_exe = slow_dir.join("yt-dlp.exe");
            std::fs::write(
                &slow_src,
                r#"fn main() {
    std::thread::sleep(std::time::Duration::from_secs(10));
}
"#,
            )
            .unwrap();
            assert!(std::process::Command::new(&rustc)
                .arg(&slow_src)
                .arg("-o")
                .arg(&slow_exe)
                .status()
                .unwrap()
                .success());
            (fast_exe, slow_exe)
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let fast = fast_dir.join("yt-dlp");
            std::fs::write(&fast, "#!/bin/sh\ncat \"$(dirname \"$0\")/fixture.json\"\n").unwrap();
            let mut perms = std::fs::metadata(&fast).unwrap().permissions();
            perms.set_mode(0o755);
            std::fs::set_permissions(&fast, perms).unwrap();

            let slow = slow_dir.join("yt-dlp");
            std::fs::write(&slow, "#!/bin/sh\nsleep 10\n").unwrap();
            let mut perms = std::fs::metadata(&slow).unwrap().permissions();
            perms.set_mode(0o755);
            std::fs::set_permissions(&slow, perms).unwrap();
            (fast, slow)
        }
    };

    let env = TestLayout::new("dynamic-ytdlp-env")
        .start(|config| config.with_yt_dlp_timeout(Duration::from_millis(300)))
        .await;

    // 初始未配置 yt-dlp：/api/health 能力位为 false。
    let (status, health) = env.get_json("/api/health").await;
    assert_eq!(status, 200);
    assert_eq!(health["capabilities"]["ytDlpConfigured"], false);
    assert_eq!(health["capabilities"]["whisperTranscribe"], false);

    // 动态写入合法 yt-dlp 路径后无需重启即可生效并反映在 /api/health。
    let (status, _) = env
        .patch_json(
            "/api/settings",
            json!({"ytDlpPath": fast_exe.to_string_lossy().to_string()}),
        )
        .await;
    assert_eq!(status, 200);
    let (status, health) = env.get_json("/api/health").await;
    assert_eq!(status, 200);
    assert_eq!(health["capabilities"]["ytDlpConfigured"], true);

    let (status, resolved) = env
        .post_json(
            "/api/resolve",
            json!({"input": "https://example.com/dynamic"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(resolved["title"], "动态配置曲目");
    assert_eq!(resolved["items"][0]["directUrl"], "http://127.0.0.1/dynamic.m4a");

    // CD-06：PATCH /api/settings 直接拒绝 .cmd 脚本、非 yt-dlp 文件名与 UNC 路径，不覆写已生效配置。
    let bad_cmd = tools.path().join("yt-dlp.cmd");
    std::fs::write(&bad_cmd, "@echo off\r\necho bad\r\n").unwrap();
    let (status, rejected_cmd) = env
        .patch_json(
            "/api/settings",
            json!({"ytDlpPath": bad_cmd.to_string_lossy().to_string()}),
        )
        .await;
    assert_eq!(status, 400);
    assert!(rejected_cmd["error"].as_str().unwrap_or("").contains(".bat/.cmd"));

    let (status, rejected_unc) = env
        .patch_json(
            "/api/settings",
            json!({"ytDlpPath": r"\\attacker\share\yt-dlp.exe"}),
        )
        .await;
    assert_eq!(status, 400);
    assert!(rejected_unc["error"].as_str().unwrap_or("").contains("UNC"));

    let bad_name = tools.path().join("not-ytdlp.exe");
    std::fs::write(&bad_name, b"not-ytdlp").unwrap();
    let (status, rejected_name) = env
        .patch_json(
            "/api/settings",
            json!({"ytDlpPath": bad_name.to_string_lossy().to_string()}),
        )
        .await;
    assert_eq!(status, 400);
    assert!(rejected_name["error"].as_str().unwrap_or("").contains("yt-dlp"));

    // 传入空串允许清空 ytDlpPath，能力位回落 false。
    let (status, _) = env.patch_json("/api/settings", json!({"ytDlpPath": ""})).await;
    assert_eq!(status, 200);
    let (_, health) = env.get_json("/api/health").await;
    assert_eq!(health["capabilities"]["ytDlpConfigured"], false);

    // 超时进程在配置的超时门限内返回错误并经 kill_on_drop 终止。
    let (status, _) = env
        .patch_json(
            "/api/settings",
            json!({"ytDlpPath": slow_exe.to_string_lossy().to_string()}),
        )
        .await;
    assert_eq!(status, 200);
    let started = Instant::now();
    let (status, timed_out) = env
        .post_json("/api/resolve", json!({"input": "https://example.com/slow"}))
        .await;
    assert_eq!(status, 400);
    assert!(
        timed_out["error"].as_str().unwrap_or("").contains("超时"),
        "expected timeout message, got: {timed_out}"
    );
    assert!(
        started.elapsed() < Duration::from_secs(3),
        "yt-dlp 超时后未及时返回：{:?}",
        started.elapsed()
    );
}

#[tokio::test]
async fn playlist_default_play_mode_and_settings_four_modes_http_contract() {
    let env = TestLayout::new("playlist-default-play-mode")
        .start(|config| config)
        .await;

    // 默认 settings.playMode 保持 "sequence" 兼容 v1 冻结契约，同时接受 4 态与 sequence。
    let (status, initial) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(initial["settings"]["playMode"], "sequence");

    for (input, expected) in [
        ("list_loop", "list_loop"),
        ("shuffle", "shuffle"),
        ("single", "single"),
        ("order_once", "order_once"),
        ("sequence", "list_loop"),
    ] {
        let (status, patched) = env
            .patch_json("/api/settings", json!({ "playMode": input }))
            .await;
        assert_eq!(status, 200);
        assert_eq!(patched["settings"]["playMode"], expected);
    }

    // 新建歌单默认不含 defaultPlayMode。
    let (status, created) = env
        .post_json("/api/playlists", json!({ "name": "睡前歌单" }))
        .await;
    assert_eq!(status, 200);
    let pid = created["playlist"]["id"].as_str().unwrap().to_string();
    assert!(created["playlist"].get("defaultPlayMode").is_none());

    // 设置 4 态有效值。
    for mode in ["list_loop", "shuffle", "single", "order_once"] {
        let (status, patched) = env
            .patch_json(
                &format!("/api/playlists/{pid}"),
                json!({ "defaultPlayMode": mode }),
            )
            .await;
        assert_eq!(status, 200);
        assert_eq!(patched["playlist"]["defaultPlayMode"], mode);
        let disk: Value =
            serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
        assert_eq!(disk["playlists"][0]["defaultPlayMode"], mode);
    }

    // 旧值 "sequence" 归一化为 "list_loop"。
    let (status, normalized) = env
        .patch_json(
            &format!("/api/playlists/{pid}"),
            json!({ "defaultPlayMode": "sequence" }),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(normalized["playlist"]["defaultPlayMode"], "list_loop");

    // 无关更新保留 defaultPlayMode。
    let (status, renamed) = env
        .patch_json(
            &format!("/api/playlists/{pid}"),
            json!({ "name": "助眠精选", "addTrackId": "tr_sleep_1" }),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(renamed["playlist"]["name"], "助眠精选");
    assert_eq!(renamed["playlist"]["trackIds"], json!(["tr_sleep_1"]));
    assert_eq!(renamed["playlist"]["defaultPlayMode"], "list_loop");

    // 非法模式返回 400 且不改动已存歌单。
    let (status, invalid_str) = env
        .patch_json(
            &format!("/api/playlists/{pid}"),
            json!({ "name": "不应生效", "defaultPlayMode": "invalid_mode" }),
        )
        .await;
    assert_eq!(status, 400);
    assert!(invalid_str["error"].is_string());

    let (status, invalid_type) = env
        .patch_json(
            &format!("/api/playlists/{pid}"),
            json!({ "defaultPlayMode": 123 }),
        )
        .await;
    assert_eq!(status, 400);
    assert!(invalid_type["error"].is_string());

    let (_, lib_check) = env.get_json("/api/library").await;
    assert_eq!(lib_check["playlists"][0]["name"], "助眠精选");
    assert_eq!(lib_check["playlists"][0]["defaultPlayMode"], "list_loop");

    // 传入 ""、"follow_global"、null 均可清除并从响应与磁盘 JSON 移除键。
    for clear_value in [json!(""), json!("follow_global"), Value::Null] {
        let (status, _) = env
            .patch_json(
                &format!("/api/playlists/{pid}"),
                json!({ "defaultPlayMode": "shuffle" }),
            )
            .await;
        assert_eq!(status, 200);

        let (status, cleared) = env
            .patch_json(
                &format!("/api/playlists/{pid}"),
                json!({ "defaultPlayMode": clear_value }),
            )
            .await;
        assert_eq!(status, 200);
        assert!(cleared["playlist"].get("defaultPlayMode").is_none());

        let disk: Value =
            serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
        assert!(disk["playlists"][0].get("defaultPlayMode").is_none());
    }
}

#[tokio::test]
async fn cd01_credential_load_failure_recovers_logged_out_without_startup_crash() {
    struct CorruptCredStore {
        deleted: Mutex<Vec<String>>,
    }
    impl CredentialStore for CorruptCredStore {
        fn load(&self, _key: &str) -> Result<Option<String>, CoreError> {
            Err(CoreError::credential("模拟跨机 DPAPI NTE_BAD_KEY_STATE 解密失败"))
        }
        fn save(&self, _key: &str, _secret: &str) -> Result<(), CoreError> {
            Ok(())
        }
        fn delete(&self, key: &str) -> Result<(), CoreError> {
            self.deleted.lock().unwrap().push(key.to_string());
            Ok(())
        }
    }

    let layout = TestLayout::new("cd01-corrupt-cred");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    let seeded = json!({
        "version": 1,
        "tracks": [],
        "playlists": [],
        "settings": {
            "dedeUserId": "999888",
            "user": {"mid": 999888, "uname": "旧机器用户"}
        }
    });
    std::fs::write(
        layout.data_dir.join("library.json"),
        serde_json::to_string_pretty(&seeded).unwrap(),
    )
    .unwrap();

    let store = Arc::new(CorruptCredStore {
        deleted: Mutex::new(Vec::new()),
    });
    let store_ref = Arc::clone(&store);
    let env = layout
        .start(move |config| config.with_credential_store(store_ref))
        .await;

    let (status, lib) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(lib["settings"]["hasCookie"], false);
    assert!(lib["settings"]["user"].is_null());
    assert_eq!(lib["settings"]["dedeUserId"], "");
    let deleted = store.deleted.lock().unwrap();
    assert!(deleted.iter().any(|k| k == "SESSDATA"));
    assert!(deleted.iter().any(|k| k == "bili_jct"));
    assert!(deleted.iter().any(|k| k == "DedeUserID"));
}

#[tokio::test]
async fn cd05_corrupt_library_exposes_banner_state_blocks_writes_and_unlocks_via_settings() {
    let layout = TestLayout::new("cd05-degraded-lock");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    let corrupt_text = "{corrupt json library that must stay protected";
    std::fs::write(layout.data_dir.join("library.json"), corrupt_text).unwrap();

    let env = layout.start(|config| config).await;

    // 1. /api/health 与 /api/library 暴露 degradedFromCorrupt 与 corruptBackupPath。
    let (status, health) = env.get_json("/api/health").await;
    assert_eq!(status, 200);
    assert_eq!(health["degradedFromCorrupt"], true);
    assert!(health["corruptBackupPath"]
        .as_str()
        .unwrap_or("")
        .contains("library.json.corrupt."));

    let (status, lib) = env.get_json("/api/library").await;
    assert_eq!(status, 200);
    assert_eq!(lib["degradedFromCorrupt"], true);
    assert!(lib["corruptBackupPath"].is_string());

    // 2. 保护模式下常规写请求拒绝覆写原文件，无变更删曲/洗名也不破坏原文件。
    let (status, denied_pl) = env.post_json("/api/playlists", json!({"name": "拒绝写入"})).await;
    assert_eq!(status, 400);
    assert!(denied_pl["error"].as_str().unwrap_or("").contains("只读保护"));
    assert_eq!(std::fs::read_to_string(env.library_file()).unwrap(), corrupt_text);

    // 3. 通过既有 PATCH /api/settings 的 acknowledgeCorruptLibrary 解锁（不新增 HTTP 路由）。
    let (status, unlocked) = env
        .patch_json("/api/settings", json!({"acknowledgeCorruptLibrary": true}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(unlocked["degradedFromCorrupt"], false);
    assert!(unlocked["settings"].get("acknowledgeCorruptLibrary").is_none());

    let (_, health_after) = env.get_json("/api/health").await;
    assert_eq!(health_after["degradedFromCorrupt"], false);

    // 4. 解锁后可正常写入，且原 .corrupt.* 备份文件保持完好。
    let (status, created) = env.post_json("/api/playlists", json!({"name": "新歌单"})).await;
    assert_eq!(status, 200);
    assert_eq!(created["playlist"]["name"], "新歌单");
}

#[tokio::test]
async fn cd07_account_switch_clears_stale_bili_jct_and_dede_user_id_in_credential_store() {
    let mock = MockServer::start(|request| match request.path.as_str() {
        "/x/web-interface/nav" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "isLogin": true,
                    "mid": 20002,
                    "uname": "新账号",
                    "face": "https://i0.hdslb.com/bfs/face/new.jpg",
                    "vipStatus": 0,
                    "vip": {"label": {"text": ""}}
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;

    let cred_store = Arc::new(biliwave_core::MemoryCredentialStore::new());
    cred_store.save("SESSDATA", "old-sess-placeholder").unwrap();
    cred_store.save("bili_jct", "old-jct-placeholder").unwrap();
    cred_store.save("DedeUserID", "10001").unwrap();

    let endpoints = BiliEndpoints::new(mock.base_url.clone(), mock.base_url.clone());
    let cred_ref = Arc::clone(&cred_store);
    let env = TestLayout::new("cd07-switch-acct")
        .start(move |config| config.with_endpoints(endpoints).with_credential_store(cred_ref))
        .await;

    // 仅粘贴新账号 SESSDATA（不含 bili_jct）：旧账号的 bili_jct 必须被显式删除。
    let (status, _) = env
        .post_json(
            "/api/auth/cookie",
            json!({"cookie": "SESSDATA=new-sess-placeholder"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(
        cred_store.load("SESSDATA").unwrap().as_deref(),
        Some("new-sess-placeholder")
    );
    assert_eq!(cred_store.load("bili_jct").unwrap(), None);
    assert_eq!(
        cred_store.load("DedeUserID").unwrap().as_deref(),
        Some("20002")
    );
}

#[tokio::test]
async fn cd15_scoped_hmac_media_token_authorizes_target_route_only() {
    let env = TestLayout::new("cd15-scoped-token").start(|config| config).await;
    let target_path = "/api/stream/tr_missing";
    let scoped = biliwave_server::security::issue_media_token(
        env.handle.session_token(),
        target_path,
        600,
    );

    // 命中绑定媒体路由 -> 通过鉴权（404 曲目不存在，非 401）。
    let ok_resp = env
        .client
        .get(env.url(&format!("{target_path}?token={scoped}")))
        .send()
        .await
        .unwrap();
    assert_eq!(ok_resp.status().as_u16(), 404);

    // 重放到其他曲目路径 -> 401。
    let wrong_path_resp = env
        .client
        .get(env.url(&format!("/api/stream/tr_other?token={scoped}")))
        .send()
        .await
        .unwrap();
    assert_eq!(wrong_path_resp.status().as_u16(), 401);

    // 重放到非媒体路由 -> 401。
    let non_media_resp = env
        .client
        .get(env.url(&format!("/api/library?token={scoped}")))
        .send()
        .await
        .unwrap();
    assert_eq!(non_media_resp.status().as_u16(), 401);
}

#[tokio::test]
async fn subscribed_seasons_and_batch_resolve_work_end_to_end() {
    let mock = MockServer::start(|req| match req.path.as_str() {
        "/x/v3/fav/folder/created/list-all" => json_response(
            200,
            json!({
                "code": 0,
                "data": {"list": [{"id": 100, "title": "自建收藏夹", "media_count": 1}]}
            }),
        ),
        "/x/v3/fav/folder/collected/list" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "count": 2,
                    "has_more": false,
                    "list": [
                        {
                            "id": 889900,
                            "type": 21,
                            "attr": 0,
                            "title": "周杰伦写过的歌钢琴版",
                            "media_count": 2,
                            "upper": {"mid": 556677, "name": "钢琴UP"}
                        },
                        {
                            "id": 776655,
                            "type": 11,
                            "attr": 22,
                            "title": "City pop 萨克斯",
                            "media_count": 3,
                            "upper": {"mid": 998877, "name": "萨克斯UP"}
                        }
                    ]
                }
            }),
        ),
        "/x/space/fav/season/list" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "info": {
                        "id": 889900,
                        "title": "周杰伦写过的歌钢琴版",
                        "media_count": 2,
                        "upper": {"name": "钢琴UP"}
                    },
                    "medias": [
                        {
                            "bvid": "BV1aa411c7mA",
                            "title": "安静 钢琴版",
                            "cover": "https://i0.hdslb.com/a.jpg",
                            "upper": {"name": "钢琴UP"},
                            "duration": 245,
                            "ugc": {"first_cid": 90001}
                        },
                        {
                            "bvid": "BV1bb411c7mB",
                            "title": "晴天 钢琴版",
                            "cover": "https://i0.hdslb.com/b.jpg",
                            "upper": {"name": "钢琴UP"},
                            "duration": 268,
                            "ugc": {"first_cid": 90002}
                        },
                        {
                            "bvid": "BV1cc411c7mC",
                            "title": "已失效视频",
                            "cover": "https://i0.hdslb.com/c.jpg",
                            "duration": 10
                        },
                        {
                            "bvid": "BV1dd411c7mD",
                            "title": "已删除视频",
                            "attr": 9,
                            "duration": 10
                        }
                    ]
                }
            }),
        ),
        "/x/web-interface/view" => {
            let is_second = req.query.contains("BV1bb411c7mB");
            let (bvid, cid, title) = if is_second {
                ("BV1bb411c7mB", 90002, "晴天 钢琴版")
            } else {
                ("BV1aa411c7mA", 90001, "安静 钢琴版")
            };
            json_response(
                200,
                json!({
                    "code": 0,
                    "data": {
                        "bvid": bvid,
                        "cid": cid,
                        "title": title,
                        "pic": "https://i0.hdslb.com/a.jpg",
                        "duration": 240,
                        "owner": {"name": "钢琴UP"},
                        "pages": [{"cid": cid, "page": 1, "part": title, "duration": 240}]
                    }
                }),
            )
        }
        _ => json_response(404, json!({"code": -404})),
    })
    .await;

    let cred_store = std::sync::Arc::new(biliwave_core::MemoryCredentialStore::new());
    biliwave_core::CredentialStore::save(&*cred_store, "SESSDATA", "placeholder-sess").unwrap();
    biliwave_core::CredentialStore::save(&*cred_store, "DedeUserID", "123456").unwrap();

    let env = TestLayout::new("subscribed-seasons")
        .start(|config| {
            config
                .with_endpoints(biliwave_core::BiliEndpoints::new(
                    mock.base_url.clone(),
                    mock.base_url.clone(),
                ))
                .with_credential_store(cred_store.clone())
        })
        .await;

    // 1. include_collected=1 同时返回自建收藏夹与我追的合集/收藏夹
    let (status, dirs) = env
        .get_json("/api/fav/folders?include_collected=1")
        .await;
    assert_eq!(status, 200);
    assert_eq!(dirs["folders"].as_array().unwrap().len(), 1);
    let collected = dirs["collectedFolders"].as_array().unwrap();
    assert_eq!(collected.len(), 2);
    assert_eq!(collected[0]["kind"], "season");
    assert_eq!(collected[0]["title"], "周杰伦写过的歌钢琴版");
    assert_eq!(collected[1]["kind"], "collected_folder");

    // 2. 拉取整套订阅合集（含 ugc.first_cid）
    let (status, season_all) = env
        .get_json("/api/fav/items?media_id=889900&kind=season&all=1")
        .await;
    assert_eq!(status, 200);
    assert_eq!(season_all["hasMore"], false);
    let season_items = season_all["items"].as_array().unwrap();
    assert_eq!(season_items.len(), 2);
    assert_eq!(season_items[0]["cid"], 90001);
    assert_eq!(season_items[1]["cid"], 90002);
    assert!(season_items.iter().all(|item| item["title"] != "已失效视频"));

    // 3. 直接粘贴订阅合集页面链接解析整套合集（自动附带 collectionId 与 collectionTitle）
    let (status, resolved_col) = env
        .post_json(
            "/api/resolve",
            json!({"input": "https://space.bilibili.com/123456/favlist?fid=889900&ftype=collect&ctype=21"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(resolved_col["collectionId"], "bili_season_889900");
    assert_eq!(resolved_col["collectionKind"], "season");
    assert_eq!(resolved_col["items"].as_array().unwrap().len(), 2);
    assert_eq!(
        resolved_col["items"][0]["collectionTitle"],
        "周杰伦写过的歌钢琴版"
    );

    // 4. 多行批量粘贴多个 BV 号一次性并发解析
    let (status, resolved_batch) = env
        .post_json(
            "/api/resolve",
            json!({"input": "BV1aa411c7mA\nhttps://www.bilibili.com/video/BV1bb411c7mB"}),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(resolved_batch["collectionKind"], "batch");
    let batch_items = resolved_batch["items"].as_array().unwrap();
    assert_eq!(batch_items.len(), 2);
    assert_eq!(batch_items[0]["bvid"], "BV1aa411c7mA");
    assert_eq!(batch_items[1]["bvid"], "BV1bb411c7mB");
}

#[tokio::test]
async fn share_text_with_unrelated_url_does_not_take_batch_branch_and_keeps_season() {
    let mock = MockServer::start(|req| match req.path.as_str() {
        "/x/web-interface/view" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "bvid": "BV1seas00001",
                    "title": "季节单曲",
                    "pic": "https://i0.hdslb.com/season-cover.jpg",
                    "duration": 200,
                    "owner": {"name": "季节UP"},
                    "pages": [{"cid": 11001, "page": 1, "part": "季节单曲", "duration": 200}],
                    "ugc_season": {
                        "id": 770,
                        "title": "四季合集",
                        "cover": "https://i0.hdslb.com/season-collection.jpg",
                        "sections": [{
                            "episodes": [
                                {
                                    "bvid": "BV1seas00001",
                                    "cid": 11001,
                                    "title": "季节单曲",
                                    "arc": {"title": "季节单曲", "pic": "https://i0.hdslb.com/season-cover.jpg", "duration": 200}
                                },
                                {
                                    "bvid": "BV1seas00002",
                                    "cid": 11002,
                                    "title": "春季篇",
                                    "arc": {"title": "春季篇", "pic": "https://i0.hdslb.com/season-cover2.jpg", "duration": 180}
                                }
                            ]
                        }]
                    }
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;
    let env = TestLayout::new("share-text-season")
        .start(|config| {
            config.with_endpoints(BiliEndpoints::new(
                mock.base_url.clone(),
                mock.base_url.clone(),
            ))
        })
        .await;

    // 分享文案里的无关外链不得被当作视频 token：仍走单视频分支并保留 ugc_season 元信息。
    let share_text = "【B站分享】快听 https://www.bilibili.com/video/BV1seas00001?p=1 超好听！\
                      活动页 https://example.com/activity/2026?from=share 另见 https://is.gd/abc";
    assert_eq!(
        biliwave_core::extract_batch_video_inputs(share_text).len(),
        1
    );
    let (status, resolved) = env
        .post_json("/api/resolve", json!({"input": share_text}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(resolved["title"], "季节单曲");
    assert_eq!(resolved["requestedPage"], 1);
    assert!(resolved.get("collectionKind").is_none());
    assert_eq!(resolved["season"]["collectionId"], "bili_season_770");
    assert_eq!(resolved["season"]["title"], "四季合集");
    assert_eq!(resolved["season"]["items"].as_array().unwrap().len(), 2);

    // 多条 token 最终仅成功 1 条单视频时，回退单视频完整元信息（含 requestedPage 与 season）。
    let mixed = "https://www.bilibili.com/blackboard/activity-2026.html\nhttps://www.bilibili.com/video/BV1seas00001?p=1";
    assert_eq!(biliwave_core::extract_batch_video_inputs(mixed).len(), 2);
    let (status, fallback) = env
        .post_json("/api/resolve", json!({"input": mixed}))
        .await;
    assert_eq!(status, 200);
    assert_eq!(fallback["title"], "季节单曲");
    assert_eq!(fallback["requestedPage"], 1);
    assert!(fallback.get("collectionKind").is_none());
    assert_eq!(fallback["season"]["collectionId"], "bili_season_770");
    assert!(!fallback["title"].as_str().unwrap().contains("批量导入"));
}

#[tokio::test]
async fn cross_bv_collection_cid_zero_page_five_ensure_cid_uses_page_one() {
    let mock = MockServer::start(|req| match req.path.as_str() {
        "/x/web-interface/view" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "bvid": "BV1cross0001",
                    "title": "跨BV合集曲目",
                    "pic": "https://i0.hdslb.com/cross.jpg",
                    "duration": 200,
                    "owner": {"name": "合集UP"},
                    "pages": [
                        {"cid": 1101, "page": 1, "part": "真正的第一分P", "duration": 100},
                        {"cid": 5505, "page": 5, "part": "第五分P", "duration": 100}
                    ]
                }
            }),
        ),
        "/x/web-interface/nav" => json_response(200, nav_payload()),
        "/x/player/wbi/playurl" => json_response(
            200,
            json!({
                "code": 0,
                "data": {
                    "quality": 80,
                    "accept_quality": [80],
                    "accept_description": ["720P 准高清"],
                    "dash": {
                        "audio": [{"id": 30280, "bandwidth": 132000, "baseUrl": "http://127.0.0.1/audio.m4a"}]
                    }
                }
            }),
        ),
        _ => text_response(404, "not found"),
    })
    .await;

    let layout = TestLayout::new("cross-bv-ensure-cid");
    std::fs::create_dir_all(&layout.data_dir).unwrap();
    let document = json!({
        "version": 1,
        "tracks": [{
            "id": "tr_crossbv0001",
            "source": "bilibili",
            "bvid": "BV1cross0001",
            "cid": 0,
            "page": 5,
            "title": "跨BV合集曲目",
            "artist": "合集UP",
            "album": "跨BV合集",
            "cover": "",
            "duration": 200,
            "sourceUrl": "https://www.bilibili.com/video/BV1cross0001",
            "favorite": false,
            "trimStart": 0.0,
            "trimEnd": 0.0,
            "playCount": 0,
            "addedAt": 1,
            "collectionId": "bili_season_9001",
            "collectionTitle": "跨BV合集"
        }],
        "playlists": [],
        "settings": {}
    });
    std::fs::write(layout.data_dir.join("library.json"), document.to_string()).unwrap();
    let env = layout
        .start(|config| {
            config.with_endpoints(BiliEndpoints::new(
                mock.base_url.clone(),
                mock.base_url.clone(),
            ))
        })
        .await;

    let (status, _) = env
        .get_json("/api/tracks/tr_crossbv0001/qualities")
        .await;
    assert_eq!(status, 200);
    let (_, library) = env.get_json("/api/library").await;
    let track = library["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|track| track["id"] == "tr_crossbv0001")
        .unwrap();
    assert_eq!(track["cid"], 1101, "collectionId 曲目 cid=0 时应按 P1 解析，不得串到 P5");
    assert_ne!(track["cid"], 5505);
    let playurl_queries: Vec<String> = mock
        .requests()
        .into_iter()
        .filter(|request| request.path == "/x/player/wbi/playurl")
        .map(|request| request.query)
        .collect();
    assert!(!playurl_queries.is_empty());
    assert!(playurl_queries.iter().any(|query| query.contains("cid=1101")));
    assert!(!playurl_queries.iter().any(|query| query.contains("cid=5505")));
}

#[tokio::test]
async fn d05_existing_single_track_gets_collection_meta_when_whole_collection_is_imported() {
    let env = TestLayout::new("d05-collection-backfill").start(|config| config).await;
    let (status, imported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": "BV1d05e2e001",
                    "cid": 73001,
                    "page": 1,
                    "title": "我的收藏单曲",
                    "artist": "原唱歌手",
                    "duration": 200
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let track_id = imported["added"][0]["id"].as_str().unwrap().to_string();
    let added_at = imported["added"][0]["addedAt"].clone();

    let (status, patched) = env
        .patch_json(
            &format!("/api/tracks/{track_id}"),
            json!({
                "favorite": true,
                "playCount": 12,
                "trimStart": 1.5,
                "trimEnd": 180.0,
                "title": "我改过的标题",
                "artist": "我改过的歌手"
            }),
        )
        .await;
    assert_eq!(status, 200);
    assert_eq!(patched["track"]["favorite"], true);

    // 整套合集再次导入命中已入库单曲：补挂 collectionId/collectionTitle，且不覆盖用户数据。
    let (status, reimported) = env
        .post_json(
            "/api/tracks/import",
            json!({
                "items": [{
                    "source": "bilibili",
                    "bvid": "BV1d05e2e001",
                    "cid": 73001,
                    "page": 1,
                    "title": "合集里的标题",
                    "artist": "合集UP主",
                    "album": "合集专辑",
                    "collectionId": "bili_season_7001",
                    "collectionTitle": "整套合集"
                }]
            }),
        )
        .await;
    assert_eq!(status, 200);
    let updated = &reimported["added"][0];
    assert_eq!(updated["id"], track_id.as_str());
    assert_eq!(updated["collectionId"], "bili_season_7001");
    assert_eq!(updated["collectionTitle"], "整套合集");
    assert_eq!(updated["album"], "合集专辑");
    assert_eq!(updated["playCount"], 12);
    assert_eq!(updated["favorite"], true);
    assert_eq!(updated["trimStart"], 1.5);
    assert_eq!(updated["trimEnd"], 180.0);
    assert_eq!(updated["title"], "我改过的标题");
    assert_eq!(updated["artist"], "我改过的歌手");
    assert_eq!(updated["addedAt"], added_at);

    let (_, library) = env.get_json("/api/library").await;
    assert_eq!(library["tracks"].as_array().unwrap().len(), 1);
    let disk: Value =
        serde_json::from_str(&std::fs::read_to_string(env.library_file()).unwrap()).unwrap();
    assert_eq!(disk["tracks"][0]["collectionId"], "bili_season_7001");
    assert_eq!(disk["tracks"][0]["playCount"], 12);
    assert_eq!(disk["tracks"][0]["favorite"], true);
}

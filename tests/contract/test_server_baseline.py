"""BiliWave Python (`server.py`) vs Rust (`biliwave-server`) 双跑离线契约回归测试。

- 默认 `--target=python`：在独立沙箱中执行真实 `server.py` 源码（仅在缺失 `qrcode` 时注入最小导入桩），
  100% 保持原 15 条基线测试及新增共享 HTTP 契约用例兼容；
- `--target=rust`：自动复用/编译 `biliwave-server` 可执行文件，以临时 `tmp_path` 数据目录与随机回环端口启动
  真实 HTTP 实例，执行对齐的契约用例与会话鉴权 / SSRF 安全回归。

所有用例均将持久化目录重定向至 pytest `tmp_path`，不读写仓库 `data/`，不访问公网。
"""

from __future__ import annotations

import json
import re
import types
from pathlib import Path
from typing import Any

import pytest

from conftest import (
    REPO_ROOT,
    ContractHarness,
    _redirect_python_server_state,
    read_workspace_version,
)

SNAPSHOT_PATH = Path(__file__).resolve().parent / "routes_snapshot.json"
STATIC_ROUTE_PATTERN = "/{filename:.*}"
_RUST_MANIFEST_ENTRY_RE = re.compile(r'\("([A-Z]+)",\s*"([^"]+)"\)')


def _route_path(route: Any) -> str:
    resource = route.resource
    if type(resource).__name__ == "StaticResource":
        return STATIC_ROUTE_PATTERN
    return resource.canonical


def _collect_routes(app: Any) -> list[dict[str, str]]:
    """提取显式路由的 method + path，忽略 GET 自动附带的 HEAD 伴生路由。"""
    routes = list(app.router.routes())
    get_paths = {_route_path(route) for route in routes if route.method == "GET"}
    collected: list[dict[str, str]] = []
    for route in routes:
        path = _route_path(route)
        if route.method == "HEAD" and path in get_paths:
            continue
        collected.append({"method": route.method, "path": path})
    return sorted(collected, key=lambda item: (item["method"], item["path"]))


@pytest.mark.python_only
def test_import_uses_sandbox_instead_of_repo_data(
    server_module: types.ModuleType,
) -> None:
    module_base = Path(server_module.BASE_DIR).resolve()
    repo_data = (REPO_ROOT / "data").resolve()
    assert module_base != REPO_ROOT
    assert module_base != repo_data
    assert repo_data not in Path(server_module.LIBRARY_FILE).resolve().parents


@pytest.mark.python_only
def test_routes_match_frozen_snapshot(
    server_module: types.ModuleType, tmp_path: Path
) -> None:
    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))
    expected = sorted(
        snapshot["routes"], key=lambda item: (item["method"], item["path"])
    )
    assert len(expected) == 38

    _redirect_python_server_state(server_module, tmp_path)
    actual = _collect_routes(server_module.create_app())
    assert len(actual) == 38
    assert actual == expected


@pytest.mark.rust_only
def test_rust_routes_manifest_matches_frozen_snapshot() -> None:
    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))
    expected = sorted(
        snapshot["routes"], key=lambda item: (item["method"], item["path"])
    )
    assert len(expected) == 38

    server_rs = (
        REPO_ROOT / "crates" / "biliwave-server" / "src" / "server.rs"
    ).read_text(encoding="utf-8")
    manifest_start = server_rs.index("pub fn route_manifest()")
    manifest_end = server_rs.index("pub(crate) fn build_router", manifest_start)
    manifest_block = server_rs[manifest_start:manifest_end]

    actual = sorted(
        [
            {"method": method, "path": path}
            for method, path in _RUST_MANIFEST_ENTRY_RE.findall(manifest_block)
        ],
        key=lambda item: (item["method"], item["path"]),
    )
    assert len(actual) == 38
    assert actual == expected


def test_health_endpoint_fields(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    expected_app_version = read_workspace_version()

    async def scenario(client: Any) -> None:
        response = await client.get("/api/health")
        assert response.status == 200
        health = await response.json()

        if contract_harness.target == "python":
            assert health == {
                "ok": True,
                "app": "BiliWave",
                "version": "1.0.0",
                "tracks": 0,
            }
        else:
            # DEC-02: 保留 version="1.0.0" 兼容冻结契约，同时提供 appVersion 与 capabilities。
            assert health["ok"] is True
            assert health["app"] == "BiliWave"
            assert health["version"] == "1.0.0"
            assert health["tracks"] == 0
            assert health["appVersion"] == expected_app_version
            capabilities = health["capabilities"]
            assert isinstance(capabilities, dict)
            assert capabilities["whisperTranscribe"] is False
            assert isinstance(capabilities["ytDlpConfigured"], bool)

        # /api/library 与 /api/auth/status 契约对齐
        library = await (await client.get("/api/library")).json()
        auth = await (await client.get("/api/auth/status")).json()
        assert library["playlists"] == []
        assert library["cache"] == {"cachedCount": 0, "cachedBytes": 0}
        assert auth["loggedIn"] is False

    contract_harness.run(tmp_path, scenario)


def test_library_defaults_match_v1_snapshot(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))["library_v1"]

    async def scenario(client: Any) -> None:
        response = await client.get("/api/library")
        assert response.status == 200
        data = await response.json()
        assert data["tracks"] == []
        assert data["playlists"] == []
        assert data["cache"] == {"cachedCount": 0, "cachedBytes": 0}

        settings_view = data["settings"]
        assert "sessdata" not in settings_view
        assert "biliJct" not in settings_view
        assert settings_view["hasCookie"] is False
        assert settings_view["volume"] == 0.85
        assert settings_view["playMode"] == "sequence"
        assert settings_view["autoCache"] is True
        assert settings_view["maxCacheMB"] == 500
        assert settings_view["enableHiRes"] is True
        assert settings_view["priorityUps"] == snapshot["default_priority_ups"]

    contract_harness.run(tmp_path, scenario)

    library_file = tmp_path / "data" / "library.json"
    assert library_file.is_file()
    assert not list(library_file.parent.glob("library*.tmp"))
    disk = json.loads(library_file.read_text(encoding="utf-8"))
    assert list(disk.keys()) == snapshot["top_level_keys"]
    assert disk["version"] == snapshot["version"]
    assert disk["tracks"] == []
    assert disk["playlists"] == []
    assert list(disk["settings"].keys()) == snapshot["settings_keys"]

    for key, expected in snapshot["default_settings"].items():
        actual = disk["settings"][key]
        if key == "buvid3":
            assert isinstance(actual, str)
            assert actual.endswith("infoc")
            assert len(actual) > len("infoc")
        else:
            assert actual == expected, key


def test_track_import_patch_delete_and_atomic_persistence(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    bvid = "BV1xx411c7mD"
    cover = "https://i0.hdslb.com/bfs/archive/baseline.jpg"

    async def scenario(client: Any) -> None:
        import_payload = {
            "items": [
                {
                    "source": "bilibili",
                    "bvid": bvid,
                    "cid": 12345,
                    "page": 1,
                    "title": "测试曲目",
                    "artist": "测试歌手",
                    "cover": cover,
                    "duration": 210,
                    "sourceUrl": f"https://www.bilibili.com/video/{bvid}",
                }
            ],
            "newPlaylistName": "导入歌单",
        }
        response = await client.post("/api/tracks/import", json=import_payload)
        assert response.status == 200
        imported = await response.json()
        assert len(imported["added"]) == 1
        track = imported["added"][0]
        track_id = track["id"]
        assert track_id.startswith("tr_")
        assert track["title"] == "测试曲目"
        assert track["artist"] == "测试歌手"
        assert track["cached"] is False
        assert track["caching"] is False
        assert track["coverProxy"] == f"/api/cover/{track_id}"
        assert track["favorite"] is False
        assert track["trimStart"] == 0.0
        assert track["trimEnd"] == 0.0
        assert track["playCount"] == 0

        playlist = imported["playlist"]
        assert playlist["name"] == "导入歌单"
        assert playlist["trackIds"] == [track_id]

        # 同 bvid + cid 重复导入复用既有曲目
        duplicate = await client.post(
            "/api/tracks/import",
            json={
                "items": [
                    {
                        "source": "bilibili",
                        "bvid": bvid,
                        "cid": 12345,
                        "title": "重复条目",
                        "artist": "忽略",
                    }
                ]
            },
        )
        assert duplicate.status == 200
        duplicate_data = await duplicate.json()
        assert [item["id"] for item in duplicate_data["added"]] == [track_id]
        library = await (await client.get("/api/library")).json()
        assert len(library["tracks"]) == 1

        empty_import = await client.post("/api/tracks/import", json={"items": []})
        assert empty_import.status == 400

        patch_response = await client.patch(
            f"/api/tracks/{track_id}",
            json={
                "title": "改名曲目",
                "artist": "新歌手",
                "favorite": True,
                "trimStart": 1.5,
                "trimEnd": 205.0,
                "playCount": 3,
                "lyricOffset": -0.5,
                "cover": "https://example.invalid/ignored.jpg",
            },
        )
        assert patch_response.status == 200
        patched = (await patch_response.json())["track"]
        assert patched["title"] == "改名曲目"
        assert patched["artist"] == "新歌手"
        assert patched["favorite"] is True
        assert patched["trimStart"] == 1.5
        assert patched["trimEnd"] == 205.0
        assert patched["playCount"] == 3
        assert patched["lyricOffset"] == -0.5
        assert patched["cover"] == cover
        assert (
            await client.patch("/api/tracks/tr_missing", json={"title": "x"})
        ).status == 404

        library_file = tmp_path / "data" / "library.json"
        assert library_file.is_file()
        assert not list(library_file.parent.glob("library*.tmp"))
        raw = json.loads(library_file.read_text(encoding="utf-8"))
        assert raw["version"] == 1
        stored = next(item for item in raw["tracks"] if item["id"] == track_id)
        assert stored["title"] == "改名曲目"
        assert stored["favorite"] is True
        if contract_harness.server_module is not None:
            reloaded = contract_harness.server_module.LibraryStore(library_file)
            assert reloaded.get_track(track_id)["title"] == "改名曲目"

        delete_response = await client.delete(f"/api/tracks/{track_id}")
        assert delete_response.status == 200
        delete_data = await delete_response.json()
        assert delete_data["ok"] is True
        assert "cache" in delete_data

        library_after = await (await client.get("/api/library")).json()
        assert library_after["tracks"] == []
        assert library_after["playlists"][0]["trackIds"] == []
        assert (await client.delete(f"/api/tracks/{track_id}")).status == 404
        disk_after = json.loads(library_file.read_text(encoding="utf-8"))
        assert disk_after["tracks"] == []
        assert disk_after["playlists"][0]["trackIds"] == []

    contract_harness.run(tmp_path, scenario)


def test_playlist_create_patch_delete(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    async def scenario(client: Any) -> None:
        invalid = await client.post("/api/playlists", json={"name": "   "})
        assert invalid.status == 400

        create_response = await client.post("/api/playlists", json={"name": "通勤歌单"})
        assert create_response.status == 200
        playlist = (await create_response.json())["playlist"]
        playlist_id = playlist["id"]
        assert playlist_id.startswith("pl_")
        assert playlist["name"] == "通勤歌单"
        assert playlist["trackIds"] == []
        assert isinstance(playlist["createdAt"], int)

        patch_response = await client.patch(
            f"/api/playlists/{playlist_id}",
            json={
                "name": "夜跑歌单",
                "addTrackId": "tr_a",
                "removeTrackId": "tr_missing",
            },
        )
        assert patch_response.status == 200
        patched = (await patch_response.json())["playlist"]
        assert patched["name"] == "夜跑歌单"
        assert patched["trackIds"] == ["tr_a"]

        repeated = await client.patch(
            f"/api/playlists/{playlist_id}", json={"addTrackId": "tr_a"}
        )
        assert (await repeated.json())["playlist"]["trackIds"] == ["tr_a"]
        removed = await client.patch(
            f"/api/playlists/{playlist_id}", json={"removeTrackId": "tr_a"}
        )
        assert (await removed.json())["playlist"]["trackIds"] == []
        missing = await client.patch(
            "/api/playlists/pl_missing", json={"name": "不存在"}
        )
        assert missing.status == 404

        library = await (await client.get("/api/library")).json()
        assert [item["id"] for item in library["playlists"]] == [playlist_id]
        assert library["playlists"][0]["name"] == "夜跑歌单"

        delete_response = await client.delete(f"/api/playlists/{playlist_id}")
        assert delete_response.status == 200
        assert await delete_response.json() == {"ok": True}
        assert (await (await client.get("/api/library")).json())["playlists"] == []
        assert (await client.delete("/api/playlists/pl_missing")).status == 200

    contract_harness.run(tmp_path, scenario)


def test_settings_patch_and_cache_clear(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    cache_dir = tmp_path / "data" / "cache" / "audio"
    cache_file = cache_dir / "tr_demo.m4a"
    part_file = cache_dir / "tr_demo.m4a.part"

    async def scenario(client: Any) -> None:
        library = await (await client.get("/api/library")).json()
        assert library["cache"] == {"cachedCount": 1, "cachedBytes": 128}

        response = await client.patch(
            "/api/settings",
            json={
                "volume": 0.5,
                "playMode": "loop",
                "visualizer": True,
                "enableHiRes": False,
                "maxCacheMB": 1000,
            },
        )
        assert response.status == 200
        data = await response.json()
        settings = data["settings"]
        assert settings["volume"] == 0.5
        assert settings["playMode"] == "loop"
        assert settings["visualizer"] is True
        assert settings["enableHiRes"] is False
        assert settings["maxCacheMB"] == 1000
        assert settings["autoCache"] is True
        assert data["cache"] == {"cachedCount": 1, "cachedBytes": 128}

        library_after = await (await client.get("/api/library")).json()
        assert library_after["settings"]["volume"] == 0.5
        assert library_after["settings"]["playMode"] == "loop"

        zero_cache = await client.patch("/api/settings", json={"maxCacheMB": 0})
        assert zero_cache.status == 200
        zero_data = await zero_cache.json()
        assert zero_data["settings"]["maxCacheMB"] == 0
        assert zero_data["settings"]["autoCache"] is False
        assert zero_data["cache"] == {"cachedCount": 0, "cachedBytes": 0}
        assert not cache_file.exists()

        cache_file.write_bytes(b"y" * 64)
        part_file.write_bytes(b"p" * 8)
        clear_response = await client.post("/api/cache/clear")
        assert clear_response.status == 200
        assert await clear_response.json() == {
            "ok": True,
            "cache": {"cachedCount": 0, "cachedBytes": 0},
        }
        assert not cache_file.exists()
        assert not part_file.exists()

        disk = json.loads(
            (tmp_path / "data" / "library.json").read_text(encoding="utf-8")
        )
        assert disk["settings"]["volume"] == 0.5
        assert disk["settings"]["maxCacheMB"] == 0
        assert disk["settings"]["autoCache"] is False

    cache_dir.mkdir(parents=True, exist_ok=True)
    cache_file.write_bytes(b"x" * 128)
    part_file.write_bytes(b"p" * 16)
    contract_harness.run(tmp_path, scenario)


def test_open_external_rejects_unsafe_schemes(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    unsafe_urls = [
        "javascript:alert(1)",
        "file:///C:/Windows/win.ini",
        "data:text/html,<script>alert(1)</script>",
        "ftp://example.com/file",
        "https://",
        "/relative/path",
        "",
    ]

    async def scenario(client: Any) -> None:
        for url in unsafe_urls:
            response = await client.post("/api/open_external", json={"url": url})
            assert response.status == 400, url
            body = await response.json()
            assert "error" in body, url

    contract_harness.run(tmp_path, scenario)


def test_img_proxy_rejects_non_hdslb_hosts(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    forbidden_urls = [
        "https://example.com/cover.jpg",
        "http://127.0.0.1:8080/internal.png",
        "https://evil.hdslb.com.example.org/cover.jpg",
    ]

    async def scenario(client: Any) -> None:
        missing = await client.get("/api/img_proxy")
        assert missing.status == 400

        for url in forbidden_urls:
            response = await client.get("/api/img_proxy", params={"url": url})
            assert response.status == 403, url

    contract_harness.run(tmp_path, scenario)


@pytest.mark.rust_only
def test_rust_auth_rejects_missing_or_invalid_session_token(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    invalid_token = "0" * 64

    async def scenario(client: Any) -> None:
        # 无令牌访问受保护 /api/* 端点一律返回 401
        for method, path, kwargs in (
            ("GET", "/api/health", {}),
            ("GET", "/api/library", {}),
            ("POST", "/api/playlists", {"json": {"name": "未授权歌单"}}),
            ("PATCH", "/api/settings", {"json": {"volume": 0.4}}),
            (
                "GET",
                "/api/img_proxy",
                {"params": {"url": "https://example.com/a.jpg"}},
            ),
        ):
            response = await client.request(method, path, **kwargs)
            assert response.status == 401, f"{method} {path}"
            body = await response.json()
            assert "error" in body

        # 伪造会话令牌同样返回 401
        bad_header = await client.get(
            "/api/library", headers={"X-BiliWave-Token": invalid_token}
        )
        assert bad_header.status == 401
        bad_query = await client.get(
            "/api/library", params={"token": invalid_token}
        )
        assert bad_query.status == 401

        # 非法跨域 Origin 的预检与写请求返回 403 且不回显 ACAO
        evil_origin = {"Origin": "https://evil.example"}
        preflight = await client.options("/api/library", headers=evil_origin)
        assert preflight.status == 403
        assert "Access-Control-Allow-Origin" not in preflight.headers

        evil_write = await client.post(
            "/api/playlists",
            json={"name": "跨站歌单"},
            headers=evil_origin,
        )
        assert evil_write.status == 403
        assert "Access-Control-Allow-Origin" not in evil_write.headers

    contract_harness.run(tmp_path, scenario, auth_required=True)


@pytest.mark.rust_only
def test_rust_img_proxy_rejects_insecure_http_and_private_ips(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    forbidden_urls = [
        "http://i0.hdslb.com/bfs/archive/insecure.jpg",
        "https://127.0.0.1/secret.jpg",
        "https://169.254.169.254/latest/meta-data/",
        "https://localhost/secret.jpg",
    ]

    async def scenario(client: Any) -> None:
        for url in forbidden_urls:
            response = await client.get("/api/img_proxy", params={"url": url})
            assert response.status == 403, url

    contract_harness.run(tmp_path, scenario)


@pytest.mark.rust_only
def test_rust_open_external_rejects_control_characters(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    malformed_urls = [
        "https://www.bilibili.com/video/BV1xx411c7mD\r\n&calc.exe",
        "https://www.bilibili.com/video/BV1xx411c7mD\tfoo",
    ]

    async def scenario(client: Any) -> None:
        for url in malformed_urls:
            response = await client.post("/api/open_external", json={"url": url})
            assert response.status == 400, repr(url)
            body = await response.json()
            assert "error" in body

    contract_harness.run(tmp_path, scenario)


@pytest.mark.python_only
def test_pure_smart_clean_meta(server_module: types.ModuleType) -> None:
    clean = server_module.smart_clean_meta
    assert clean("《晴天》- 周杰伦", "未知歌手") == ("晴天", "周杰伦")
    assert clean("【Hi-Res无损】七里香", "周杰伦") == ("七里香", "周杰伦")
    assert clean("[1080P] 夜曲", "周杰伦") == ("夜曲", "周杰伦")


@pytest.mark.python_only
def test_pure_parse_lrc_lines(server_module: types.ModuleType) -> None:
    lrc = "\n".join(
        [
            "[00:01.20]第一句",
            "[00:02.345]第二句",
            "[01:00.00][00:10.00]副歌",
            "[00:05.00]",
            "无时间戳行",
        ]
    )
    trans = "\n".join(
        [
            "[00:01.30]译文一",
            "[00:03.00]超出容差",
            "[00:10.10]译文副歌",
        ]
    )
    assert server_module.parse_lrc_lines(lrc, trans) == [
        {"time": 1.2, "text": "第一句", "trans": "译文一"},
        {"time": 2.345, "text": "第二句", "trans": ""},
        {"time": 10.0, "text": "副歌", "trans": "译文副歌"},
        {"time": 60.0, "text": "副歌", "trans": ""},
    ]


@pytest.mark.python_only
def test_pure_parse_srt_lines(server_module: types.ModuleType) -> None:
    srt = (
        "1\n00:00:01,500 --> 00:00:03,000\n你好\n\n"
        "2\n00:01:02.25 --> 00:01:04.00\n第二句\n译文行\n\n"
        "3\n无效块"
    )
    assert server_module.parse_srt_lines(srt) == [
        {"time": 1.5, "text": "你好", "trans": ""},
        {"time": 62.25, "text": "第二句", "trans": "译文行"},
    ]


@pytest.mark.python_only
def test_pure_sign_wbi_params(
    server_module: types.ModuleType, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(server_module.time, "time", lambda: 1700000000)
    params = {
        "bvid": "BV1xx411c7mD",
        "cid": 12345,
        "qn": 80,
        "fnval": 4048,
        "keyword": "hello! (world)*'",
    }
    mixin_key = "0123456789abcdef0123456789abcdef"
    expected = (
        "bvid=BV1xx411c7mD&cid=12345&fnval=4048&keyword=hello+world"
        "&qn=80&wts=1700000000&w_rid=b715f82a0aa4a20ccae389c4b4b3c99e"
    )
    assert server_module.sign_wbi_params(params, mixin_key) == expected
    assert server_module.sign_wbi_params(params, mixin_key) == expected
    assert server_module.sign_wbi_params({"a": "1"}, "f" * 32) != expected


@pytest.mark.python_only
def test_pure_extract_bili_cookie_fields(server_module: types.ModuleType) -> None:
    extract = server_module._extract_bili_cookie_fields
    assert extract("raw-sessdata-placeholder") == {
        "SESSDATA": "raw-sessdata-placeholder"
    }
    full_cookie = (
        "Cookie: SESSDATA=placeholder-sess; bili_jct=placeholder-jct; "
        "DedeUserID=123456; buvid3=ignored"
    )
    assert extract(full_cookie) == {
        "SESSDATA": "placeholder-sess",
        "bili_jct": "placeholder-jct",
        "DedeUserID": "123456",
    }
    assert extract("SESSDATA=a; other=x") == {"SESSDATA": "a"}
    assert extract("buvid3=ignored; foo=bar") == {}
    assert extract("") == {}


@pytest.mark.python_only
def test_pure_parse_duration_str(server_module: types.ModuleType) -> None:
    parse = server_module.parse_duration_str
    assert parse(95) == 95
    assert parse(95.9) == 95
    assert parse("45") == 45
    assert parse("1:23") == 83
    assert parse("1:02:03") == 3723
    assert parse(" 2:05 ") == 125
    assert parse("") == 0
    assert parse(None) == 0
    assert parse("abc") == 0
    assert parse("1:xx") == 0


@pytest.mark.python_only
def test_pure_is_pure_music_item(server_module: types.ModuleType) -> None:
    is_pure = server_module.is_pure_music_item
    assert is_pure("夜曲", 240) is True
    assert is_pure("夜曲", 0) is True
    assert is_pure("", 240) is False
    assert is_pure("【盘点】100首经典歌曲", 240) is False
    assert is_pure("夜曲", 79) is False
    assert is_pure("夜曲", 80) is True
    assert is_pure("夜曲", 540) is True
    assert is_pure("夜曲", 541) is False
    assert is_pure("夜曲", 541, allow_long=True) is True
    assert is_pure("盘点经典", 541, allow_long=True) is False


def test_clean_names_and_play_count_patch_parity(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    """Python 与 Rust 双跑：导入曲目、更新 playCount 与清洗标题契约一致。"""

    async def scenario(client: Any) -> None:
        imp = await client.post(
            "/api/tracks/import",
            json={
                "items": [
                    {
                        "source": "bilibili",
                        "bvid": "BV1xx411c7mD",
                        "cid": 24680,
                        "page": 1,
                        "title": "【Hi-Res无损】《晴天》- 周杰伦",
                        "artist": "未知歌手",
                        "duration": 269,
                    }
                ]
            },
        )
        assert imp.status == 200
        track_id = (await imp.json())["added"][0]["id"]

        cleaned = await client.post("/api/tracks/clean_names", json={"ids": [track_id]})
        assert cleaned.status == 200
        assert (await cleaned.json())["changed"] == 1

        patched = await client.patch(
            f"/api/tracks/{track_id}", json={"playCount": 7}
        )
        assert patched.status == 200
        track = (await patched.json())["track"]
        assert track["title"] == "晴天"
        assert track["artist"] == "周杰伦"
        assert track["playCount"] == 7

    contract_harness.run(tmp_path, scenario)


@pytest.mark.rust_only
def test_rust_degraded_corrupt_library_protection_and_unlock(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    """CD-05 / DEC-4：损坏 library.json 暴露降级保护态、禁止覆写，并通过既有 PATCH /api/settings 解锁。"""
    data_dir = tmp_path / "data"
    data_dir.mkdir(parents=True, exist_ok=True)
    corrupt_raw = "{corrupt-contract-library-json"
    (data_dir / "library.json").write_text(corrupt_raw, encoding="utf-8")

    async def scenario(client: Any) -> None:
        health = await (await client.get("/api/health")).json()
        assert health["degradedFromCorrupt"] is True
        assert "library.json.corrupt." in (health["corruptBackupPath"] or "")

        library = await (await client.get("/api/library")).json()
        assert library["degradedFromCorrupt"] is True
        assert library["tracks"] == []

        blocked = await client.post("/api/playlists", json={"name": "阻断写入"})
        assert blocked.status == 400
        assert (data_dir / "library.json").read_text(encoding="utf-8") == corrupt_raw

        unlocked = await client.patch(
            "/api/settings", json={"acknowledgeCorruptLibrary": True}
        )
        assert unlocked.status == 200
        assert (await unlocked.json())["degradedFromCorrupt"] is False

        created = await client.post("/api/playlists", json={"name": "解锁后歌单"})
        assert created.status == 200
        assert (await created.json())["playlist"]["name"] == "解锁后歌单"

    contract_harness.run(tmp_path, scenario)


@pytest.mark.rust_only
def test_rust_ytdlp_path_and_settings_validation_hardening(
    contract_harness: ContractHarness, tmp_path: Path
) -> None:
    """CD-06 / CD-12 / CD-17(d)：拦截 UNC/任意 exe 作为 ytDlpPath、钳位 volume 与拒绝空 addTrackId。"""

    async def scenario(client: Any) -> None:
        for bad_path in (
            r"\\attacker\share\yt-dlp.exe",
            str(tmp_path / "evil.cmd"),
            str(tmp_path / "not-ytdlp.exe"),
        ):
            resp = await client.patch("/api/settings", json={"ytDlpPath": bad_path})
            assert resp.status == 400, bad_path

        clamped = await client.patch(
            "/api/settings", json={"volume": 9.5, "playMode": "sequence"}
        )
        assert clamped.status == 200
        settings = (await clamped.json())["settings"]
        assert settings["volume"] == 1.0
        assert settings["playMode"] == "list_loop"

        pl = (await (await client.post("/api/playlists", json={"name": "校验歌单"})).json())[
            "playlist"
        ]
        empty_add = await client.patch(
            f"/api/playlists/{pl['id']}", json={"addTrackId": "   "}
        )
        assert empty_add.status == 400

    contract_harness.run(tmp_path, scenario)

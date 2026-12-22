"""server.py 离线契约基线测试。

测试在临时目录中执行真实 `server.py` 源码，仅注入缺失的 `qrcode` 导入桩；
所有数据目录重定向到 pytest `tmp_path`，不读写仓库 `data/`，不访问公网。
"""

from __future__ import annotations

import asyncio
import json
import sys
import types
from collections.abc import Awaitable, Callable
from pathlib import Path
from typing import Any

import pytest
from aiohttp.test_utils import TestClient, TestServer

REPO_ROOT = Path(__file__).resolve().parents[2]
SNAPSHOT_PATH = Path(__file__).resolve().parent / "routes_snapshot.json"
STATIC_ROUTE_PATTERN = "/{filename:.*}"


def _install_qrcode_stub_if_missing() -> None:
    """仅在缺少 qrcode 时注入最小导入桩，保证 server.py 原样加载。"""
    try:
        import qrcode  # noqa: F401
        import qrcode.image.svg  # noqa: F401
        return
    except ImportError:
        pass

    qrcode_mod = types.ModuleType("qrcode")
    constants_mod = types.ModuleType("qrcode.constants")
    image_mod = types.ModuleType("qrcode.image")
    svg_mod = types.ModuleType("qrcode.image.svg")

    constants_mod.ERROR_CORRECT_M = 0

    class SvgPathImage:
        pass

    class _UnavailableQRCode:
        def __init__(self, *args: Any, **kwargs: Any) -> None:
            raise RuntimeError("qrcode stub 仅用于离线导入，不生成二维码")

    svg_mod.SvgPathImage = SvgPathImage
    image_mod.svg = svg_mod
    qrcode_mod.constants = constants_mod
    qrcode_mod.image = image_mod
    qrcode_mod.QRCode = _UnavailableQRCode

    sys.modules["qrcode"] = qrcode_mod
    sys.modules["qrcode.constants"] = constants_mod
    sys.modules["qrcode.image"] = image_mod
    sys.modules["qrcode.image.svg"] = svg_mod


def _load_server_module(sandbox_dir: Path) -> types.ModuleType:
    """在沙箱目录加载真实 server.py 源码，避免导入期写入仓库 data/。"""
    _install_qrcode_stub_if_missing()
    source_path = REPO_ROOT / "server.py"
    source = source_path.read_text(encoding="utf-8")
    sandbox_dir.mkdir(parents=True, exist_ok=True)

    module = types.ModuleType("biliwave_server_baseline")
    module.__file__ = str(sandbox_dir / "server.py")
    module.__package__ = ""
    sys.modules[module.__name__] = module
    exec(compile(source, str(source_path), "exec"), module.__dict__)
    return module


@pytest.fixture(scope="session")
def server_module(tmp_path_factory: pytest.TempPathFactory) -> types.ModuleType:
    sandbox = tmp_path_factory.mktemp("biliwave_server_import")
    module = _load_server_module(sandbox)
    assert Path(module.BASE_DIR).resolve() == sandbox.resolve()
    return module


def _redirect_server_state(module: types.ModuleType, tmp_path: Path) -> Path:
    """将模块级数据目录与 store 重定向到独立 tmp_path。"""
    data_dir = tmp_path / "data"
    cache_audio_dir = data_dir / "cache" / "audio"
    cache_cover_dir = data_dir / "cache" / "covers"
    cache_lyric_dir = data_dir / "cache" / "lyrics"
    local_audio_dir = data_dir / "local_audio"
    for directory in (
        data_dir,
        cache_audio_dir,
        cache_cover_dir,
        cache_lyric_dir,
        local_audio_dir,
    ):
        directory.mkdir(parents=True, exist_ok=True)
    library_file = data_dir / "library.json"

    module.DATA_DIR = data_dir
    module.CACHE_AUDIO_DIR = cache_audio_dir
    module.CACHE_COVER_DIR = cache_cover_dir
    module.CACHE_LYRIC_DIR = cache_lyric_dir
    module.LOCAL_AUDIO_DIR = local_audio_dir
    module.LIBRARY_FILE = library_file
    module.store = module.LibraryStore(library_file)
    module.wbi_cache["key"] = None
    module.wbi_cache["ts"] = 0.0
    module.stream_url_cache.clear()
    module.caching_tasks.clear()
    return library_file


def _run_with_server(
    module: types.ModuleType,
    tmp_path: Path,
    scenario: Callable[[TestClient], Awaitable[Any]],
) -> Any:
    """启动 aiohttp 测试服务并执行异步场景后清理。"""
    _redirect_server_state(module, tmp_path)

    async def _runner() -> Any:
        client = TestClient(TestServer(module.create_app()))
        await client.start_server()
        try:
            return await scenario(client)
        finally:
            await client.close()

    return asyncio.run(_runner())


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


def test_import_uses_sandbox_instead_of_repo_data(server_module: types.ModuleType) -> None:
    module_base = Path(server_module.BASE_DIR).resolve()
    repo_data = (REPO_ROOT / "data").resolve()
    assert module_base != REPO_ROOT
    assert module_base != repo_data
    assert repo_data not in Path(server_module.LIBRARY_FILE).resolve().parents


def test_routes_match_frozen_snapshot(server_module: types.ModuleType, tmp_path: Path) -> None:
    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))
    expected = sorted(
        snapshot["routes"], key=lambda item: (item["method"], item["path"])
    )
    assert len(expected) == 38

    _redirect_server_state(server_module, tmp_path)
    actual = _collect_routes(server_module.create_app())
    assert len(actual) == 38
    assert actual == expected


def test_health_endpoint_fields(server_module: types.ModuleType, tmp_path: Path) -> None:
    async def scenario(client: TestClient) -> None:
        response = await client.get("/api/health")
        assert response.status == 200
        health = await response.json()
        assert health == {
            "ok": True,
            "app": "BiliWave",
            "version": "1.0.0",
            "tracks": 0,
        }

        # server.py 基线的 /api/health 仅返回 ok/app/version/tracks；
        # playlists、loggedIn、cache 分别由曲库与认证状态端点提供。
        library = await (await client.get("/api/library")).json()
        auth = await (await client.get("/api/auth/status")).json()
        assert library["playlists"] == []
        assert library["cache"] == {"cachedCount": 0, "cachedBytes": 0}
        assert auth["loggedIn"] is False

    _run_with_server(server_module, tmp_path, scenario)


def test_library_defaults_match_v1_snapshot(
    server_module: types.ModuleType, tmp_path: Path
) -> None:
    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))["library_v1"]

    async def scenario(client: TestClient) -> None:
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

    _run_with_server(server_module, tmp_path, scenario)

    library_file = tmp_path / "data" / "library.json"
    assert library_file.is_file()
    assert not library_file.with_suffix(".tmp").exists()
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
    server_module: types.ModuleType, tmp_path: Path
) -> None:
    bvid = "BV1xx411c7mD"
    cover = "https://i0.hdslb.com/bfs/archive/baseline.jpg"

    async def scenario(client: TestClient) -> None:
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
        assert (await client.patch("/api/tracks/tr_missing", json={"title": "x"})).status == 404

        library_file = tmp_path / "data" / "library.json"
        temp_file = library_file.with_suffix(".tmp")
        assert library_file.is_file()
        assert not temp_file.exists()
        raw = json.loads(library_file.read_text(encoding="utf-8"))
        assert raw["version"] == 1
        stored = next(item for item in raw["tracks"] if item["id"] == track_id)
        assert stored["title"] == "改名曲目"
        assert stored["favorite"] is True
        reloaded = server_module.LibraryStore(library_file)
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

    _run_with_server(server_module, tmp_path, scenario)


def test_playlist_create_patch_delete(
    server_module: types.ModuleType, tmp_path: Path
) -> None:
    async def scenario(client: TestClient) -> None:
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

    _run_with_server(server_module, tmp_path, scenario)


def test_settings_patch_and_cache_clear(
    server_module: types.ModuleType, tmp_path: Path
) -> None:
    cache_dir = tmp_path / "data" / "cache" / "audio"
    cache_file = cache_dir / "tr_demo.m4a"
    part_file = cache_dir / "tr_demo.m4a.part"

    async def scenario(client: TestClient) -> None:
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

        disk = json.loads((tmp_path / "data" / "library.json").read_text(encoding="utf-8"))
        assert disk["settings"]["volume"] == 0.5
        assert disk["settings"]["maxCacheMB"] == 0
        assert disk["settings"]["autoCache"] is False

    cache_dir.mkdir(parents=True, exist_ok=True)
    cache_file.write_bytes(b"x" * 128)
    part_file.write_bytes(b"p" * 16)
    _run_with_server(server_module, tmp_path, scenario)


def test_open_external_rejects_unsafe_schemes(
    server_module: types.ModuleType, tmp_path: Path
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

    async def scenario(client: TestClient) -> None:
        for url in unsafe_urls:
            response = await client.post("/api/open_external", json={"url": url})
            assert response.status == 400, url
            body = await response.json()
            assert "error" in body, url

    _run_with_server(server_module, tmp_path, scenario)


def test_pure_smart_clean_meta(server_module: types.ModuleType) -> None:
    clean = server_module.smart_clean_meta
    assert clean("《晴天》- 周杰伦", "未知歌手") == ("晴天", "周杰伦")
    assert clean("【Hi-Res无损】七里香", "周杰伦") == ("七里香", "周杰伦")
    assert clean("[1080P] 夜曲", "周杰伦") == ("夜曲", "周杰伦")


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


def test_pure_sign_wbi_params(server_module: types.ModuleType, monkeypatch: pytest.MonkeyPatch) -> None:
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

"""Pytest configuration and dual-target fixtures for BiliWave contract tests.

Supports `--target=python` (default, runs the read-only `server.py` baseline)
and `--target=rust` (runs against a real `biliwave-server` HTTP subprocess
bound to a random loopback port with an isolated `tmp_path` data directory).
"""

from __future__ import annotations

import asyncio
import queue
import re
import subprocess
import sys
import threading
import time
import types
from collections.abc import Awaitable, Callable
from pathlib import Path
from typing import Any

import aiohttp
import pytest
from aiohttp.test_utils import TestClient, TestServer

REPO_ROOT = Path(__file__).resolve().parents[2]
_BASE_URL_RE = re.compile(r"http://127\.0\.0\.1:\d+")
_WORKSPACE_VERSION_RE = re.compile(
    r"(?ms)^\[workspace\.package\]\s.*?^version\s*=\s*\"([^\"]+)\""
)


def pytest_addoption(parser: pytest.Parser) -> None:
    parser.addoption(
        "--target",
        action="store",
        default="python",
        choices=("python", "rust"),
        help="Contract test target backend: python (server.py) or rust (biliwave-server).",
    )


def pytest_configure(config: pytest.Config) -> None:
    config.addinivalue_line(
        "markers",
        "python_only: tests that inspect server.py internals directly (run only with --target=python).",
    )
    config.addinivalue_line(
        "markers",
        "rust_only: tests specific to biliwave-server security/v2 contract extensions (run only with --target=rust).",
    )


def pytest_collection_modifyitems(
    config: pytest.Config, items: list[pytest.Item]
) -> None:
    target = config.getoption("--target")
    kept: list[pytest.Item] = []
    deselected: list[pytest.Item] = []
    for item in items:
        if target == "rust" and item.get_closest_marker("python_only") is not None:
            deselected.append(item)
        elif target == "python" and item.get_closest_marker("rust_only") is not None:
            deselected.append(item)
        else:
            kept.append(item)
    if deselected:
        config.hook.pytest_deselected(items=deselected)
        items[:] = kept


def read_workspace_version() -> str:
    cargo_toml = (REPO_ROOT / "Cargo.toml").read_text(encoding="utf-8")
    match = _WORKSPACE_VERSION_RE.search(cargo_toml)
    assert match is not None, "Failed to parse [workspace.package].version from Cargo.toml"
    return match.group(1)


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


def _redirect_python_server_state(module: types.ModuleType, tmp_path: Path) -> Path:
    """将 server.py 模块级数据目录与 store 重定向到独立 tmp_path。"""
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


def _rust_binary_needs_build(binary: Path) -> bool:
    if not binary.is_file():
        return True
    binary_mtime = binary.stat().st_mtime
    watched_files: list[Path] = [REPO_ROOT / "Cargo.toml"]
    for crate in ("biliwave-core", "biliwave-server"):
        crate_root = REPO_ROOT / "crates" / crate
        watched_files.append(crate_root / "Cargo.toml")
        src_dir = crate_root / "src"
        if src_dir.is_dir():
            watched_files.extend(src_dir.rglob("*.rs"))
    for path in watched_files:
        if path.is_file() and path.stat().st_mtime > binary_mtime:
            return True
    return False


def _ensure_rust_server_binary() -> Path:
    exe_name = "biliwave-server.exe" if sys.platform == "win32" else "biliwave-server"
    binary = REPO_ROOT / "target" / "debug" / exe_name
    if _rust_binary_needs_build(binary):
        subprocess.run(
            ["cargo", "build", "-p", "biliwave-server", "--bin", "biliwave-server"],
            cwd=REPO_ROOT,
            check=True,
        )
    assert binary.is_file(), f"biliwave-server binary not found at {binary}"
    return binary


class _RustHttpClient:
    """Thin aiohttp.ClientSession adapter matching aiohttp TestClient request methods."""

    def __init__(self, session: aiohttp.ClientSession, base_url: str) -> None:
        self._session = session
        self.base_url = base_url.rstrip("/")

    def _url(self, path: str) -> str:
        if path.startswith("http://") or path.startswith("https://"):
            return path
        if not path.startswith("/"):
            path = f"/{path}"
        return f"{self.base_url}{path}"

    def request(self, method: str, path: str, **kwargs: Any) -> Any:
        return self._session.request(method, self._url(path), **kwargs)

    def get(self, path: str, **kwargs: Any) -> Any:
        return self._session.get(self._url(path), **kwargs)

    def post(self, path: str, **kwargs: Any) -> Any:
        return self._session.post(self._url(path), **kwargs)

    def patch(self, path: str, **kwargs: Any) -> Any:
        return self._session.patch(self._url(path), **kwargs)

    def delete(self, path: str, **kwargs: Any) -> Any:
        return self._session.delete(self._url(path), **kwargs)

    def options(self, path: str, **kwargs: Any) -> Any:
        return self._session.options(self._url(path), **kwargs)


class _RustServerProcess:
    """Manages an isolated biliwave-server subprocess bound to 127.0.0.1:0."""

    def __init__(
        self,
        binary: Path,
        tmp_path: Path,
        *,
        auth_required: bool = False,
        startup_timeout: float = 15.0,
    ) -> None:
        self._binary = binary
        self._tmp_path = tmp_path
        self._data_dir = tmp_path / "data"
        self._auth_required = auth_required
        self._startup_timeout = startup_timeout
        self._proc: subprocess.Popen[str] | None = None
        self.base_url: str = ""

    def start(self) -> str:
        self._data_dir.mkdir(parents=True, exist_ok=True)
        cmd = [
            str(self._binary),
            "--port",
            "0",
            "--data-dir",
            str(self._data_dir),
            "--web-dir",
            str(REPO_ROOT / "web"),
        ]
        if not self._auth_required:
            cmd.append("--no-auth")

        proc = subprocess.Popen(
            cmd,
            cwd=str(self._tmp_path),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        self._proc = proc

        lines_queue: queue.Queue[str | None] = queue.Queue()
        collected_stdout: list[str] = []

        def _reader() -> None:
            assert proc.stdout is not None
            try:
                for line in proc.stdout:
                    lines_queue.put(line)
            finally:
                lines_queue.put(None)

        thread = threading.Thread(target=_reader, daemon=True)
        thread.start()

        deadline = time.monotonic() + self._startup_timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                self.stop()
                stderr_text = proc.stderr.read() if proc.stderr else ""
                raise TimeoutError(
                    f"Timed out waiting for biliwave-server startup.\n"
                    f"stdout={collected_stdout!r}\nstderr={stderr_text!r}"
                )
            try:
                line = lines_queue.get(timeout=min(0.25, remaining))
            except queue.Empty:
                if proc.poll() is not None:
                    stderr_text = proc.stderr.read() if proc.stderr else ""
                    raise RuntimeError(
                        f"biliwave-server exited early (code={proc.returncode}).\n"
                        f"stdout={collected_stdout!r}\nstderr={stderr_text!r}"
                    )
                continue

            if line is None:
                stderr_text = proc.stderr.read() if proc.stderr else ""
                raise RuntimeError(
                    f"biliwave-server closed stdout before reporting bind URL "
                    f"(code={proc.poll()}).\nstdout={collected_stdout!r}\nstderr={stderr_text!r}"
                )
            collected_stdout.append(line)
            match = _BASE_URL_RE.search(line)
            if match is not None:
                self.base_url = match.group(0)
                return self.base_url

    def stop(self) -> None:
        proc = self._proc
        if proc is None:
            return
        self._proc = None
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
        if proc.stdout is not None:
            proc.stdout.close()
        if proc.stderr is not None:
            proc.stderr.close()


class ContractHarness:
    """Unified runner executing async HTTP contract scenarios against Python or Rust."""

    def __init__(
        self,
        target: str,
        server_module: types.ModuleType | None,
        rust_binary: Path | None,
    ) -> None:
        self.target = target
        self.server_module = server_module
        self.rust_binary = rust_binary

    def run(
        self,
        tmp_path: Path,
        scenario: Callable[[Any], Awaitable[Any]],
        *,
        auth_required: bool = False,
    ) -> Any:
        if self.target == "python":
            assert self.server_module is not None
            assert not auth_required, "server.py baseline does not enforce SessionToken auth"
            _redirect_python_server_state(self.server_module, tmp_path)

            async def _py_runner() -> Any:
                client = TestClient(TestServer(self.server_module.create_app()))
                await client.start_server()
                try:
                    return await scenario(client)
                finally:
                    await client.close()

            return asyncio.run(_py_runner())

        assert self.rust_binary is not None
        binary = self.rust_binary

        async def _rust_runner() -> Any:
            server = _RustServerProcess(
                binary, tmp_path, auth_required=auth_required
            )
            base_url = server.start()
            try:
                timeout = aiohttp.ClientTimeout(total=15)
                async with aiohttp.ClientSession(timeout=timeout) as session:
                    client = _RustHttpClient(session, base_url)
                    return await scenario(client)
            finally:
                server.stop()

        return asyncio.run(_rust_runner())


@pytest.fixture(scope="session")
def contract_target(request: pytest.FixtureRequest) -> str:
    return str(request.config.getoption("--target"))


@pytest.fixture(scope="session")
def server_module(
    contract_target: str, tmp_path_factory: pytest.TempPathFactory
) -> types.ModuleType | None:
    if contract_target != "python":
        return None
    sandbox = tmp_path_factory.mktemp("biliwave_server_import")
    module = _load_server_module(sandbox)
    assert Path(module.BASE_DIR).resolve() == sandbox.resolve()
    return module


@pytest.fixture(scope="session")
def rust_server_binary(contract_target: str) -> Path | None:
    if contract_target != "rust":
        return None
    return _ensure_rust_server_binary()


@pytest.fixture(scope="session")
def contract_harness(
    contract_target: str,
    server_module: types.ModuleType | None,
    rust_server_binary: Path | None,
) -> ContractHarness:
    return ContractHarness(contract_target, server_module, rust_server_binary)

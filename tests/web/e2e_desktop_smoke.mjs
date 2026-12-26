#!/usr/bin/env node
/* SPDX-License-Identifier: MIT */
/**
 * BiliWave 桌面端 Web 离线浏览器级 E2E 冒烟（BW-093）。
 *
 * 零外部 npm 依赖：只用 Node 20+ 内置模块（node:http / fetch / WebSocket 或
 * node:net 的 RFC6455 回退）驱动本地 headless Chromium/Edge 的 CDP，并拉起本仓
 * 的 biliwave-server（--no-auth + 临时 data-dir + 临时浏览器 profile），全链路
 * 不访问公网。
 *
 * 覆盖（与 2026-12-25 跨平台深度审计 §7.2 对齐）：
 *   1. 空曲库在 1360x860 与 860x680 两种窗口尺寸真实渲染且零 console/page error；
 *   2. 浅色 / 深色主题切换（html[data-theme]）来回切换干净；
 *   3. 损坏曲库的解锁按钮先弹确认对话框，未确认前绝不发 PATCH；
 *   4. 沉浸舞台 lyrics -> trim / queue 标签切换隐藏 #lyricSearchBar / #lyricPasteBar；
 *   5. 中文 IME 组词回车（isComposing: true / keyCode: 229）不触发提交；
 *   6. localStorage 的队列冷启快照在 reload 后完整恢复；
 *   7. Tauri 严格作用域媒体鉴权（跨源 + allow_query_session_token=false + 过期 m1. 一次性自动续签）。
 *
 * 用法：
 *   node tests/web/e2e_desktop_smoke.mjs                      # 自动找 server 与浏览器
 *   node tests/web/e2e_desktop_smoke.mjs --dry-run            # 只报告可发现性，不启动任何进程
 *   node tests/web/e2e_desktop_smoke.mjs --base-url http://127.0.0.1:18790
 *   node tests/web/e2e_desktop_smoke.mjs --server-bin target/debug/biliwave-server.exe --browser "C:\...\msedge.exe"
 *
 * 退出码：0 = 全绿 / 无运行条件而 clean skip；1 = 有断言失败或环境启动错误。
 */

import { spawn, spawnSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import zlib from "node:zlib";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "..", "..");
const WEB_DIR = path.join(REPO_ROOT, "web");
const QUEUE_SNAPSHOT_KEY = "biliwave_queue_snapshot_v1";

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ---------------------------------------------------------------------------
// CLI
// ---------------------------------------------------------------------------

function printHelp() {
  console.log(`BiliWave desktop web E2E smoke (offline, zero npm deps)

Usage: node tests/web/e2e_desktop_smoke.mjs [options]

Options:
  --dry-run             Report discovered binaries/scenarios only; start nothing.
  --base-url <url>      Use an already-started biliwave-server (no-auth, isolated data).
  --server-bin <path>   Path to biliwave-server (default: auto-discover).
  --browser <path>      Path to msedge/chrome/chromium (default: auto-discover).
  --timeout-ms <n>      Per-wait timeout in milliseconds (default: 15000).
  --keep-temp           Keep the temporary data/profile directories for debugging.
  --verbose             Print extra discovery diagnostics.
  --help                 Show this help.
`);
}

function parseArgs(argv) {
  const opts = {
    dryRun: false,
    baseUrl: "",
    serverBin: "",
    browser: "",
    timeoutMs: 15000,
    keepTemp: false,
    verbose: false,
    help: false,
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--dry-run") opts.dryRun = true;
    else if (arg === "--keep-temp") opts.keepTemp = true;
    else if (arg === "--verbose") opts.verbose = true;
    else if (arg === "--help" || arg === "-h") opts.help = true;
    else if (arg === "--base-url" || arg.startsWith("--base-url=")) {
      opts.baseUrl = arg.includes("=") ? arg.slice(arg.indexOf("=") + 1) : argv[++i];
    } else if (arg === "--server-bin" || arg.startsWith("--server-bin=")) {
      opts.serverBin = arg.includes("=") ? arg.slice(arg.indexOf("=") + 1) : argv[++i];
    } else if (arg === "--browser" || arg.startsWith("--browser=")) {
      opts.browser = arg.includes("=") ? arg.slice(arg.indexOf("=") + 1) : argv[++i];
    } else if (arg === "--timeout-ms" || arg.startsWith("--timeout-ms=")) {
      opts.timeoutMs = Number(arg.includes("=") ? arg.slice(arg.indexOf("=") + 1) : argv[++i]);
    } else {
      throw new Error(`unknown argument: ${arg}`);
    }
  }
  if (!Number.isFinite(opts.timeoutMs) || opts.timeoutMs < 1000) {
    throw new Error("--timeout-ms must be a number >= 1000");
  }
  return opts;
}

// ---------------------------------------------------------------------------
// Binary discovery
// ---------------------------------------------------------------------------

function isFile(filePath) {
  try {
    return fs.statSync(filePath).isFile();
  } catch {
    return false;
  }
}

function pathEnvDirectories() {
  return (process.env.PATH || "")
    .split(path.delimiter)
    .map((entry) => entry.trim().replace(/^"|"$/g, ""))
    .filter(Boolean);
}

function findOnPath(names) {
  for (const dir of pathEnvDirectories()) {
    for (const name of names) {
      const candidate = path.join(dir, name);
      if (isFile(candidate)) return candidate;
    }
  }
  return null;
}

function discoverServerBinary(explicit) {
  const names = process.platform === "win32"
    ? ["biliwave-server.exe", "biliwave-server"]
    : ["biliwave-server"];
  const candidates = [];
  if (explicit) candidates.push(explicit);
  if (process.env.BILIWAVE_SERVER_BIN) candidates.push(process.env.BILIWAVE_SERVER_BIN);
  for (const rel of [
    ["target", "debug"],
    ["target", "release"],
    ["crates", "biliwave-server", "target", "debug"],
    ["crates", "biliwave-server", "target", "release"],
  ]) {
    for (const name of names) candidates.push(path.join(REPO_ROOT, ...rel, name));
  }
  for (const candidate of candidates) {
    if (isFile(candidate)) return path.resolve(candidate);
  }
  return findOnPath(names);
}

function discoverBrowser(explicit) {
  if (explicit) return isFile(explicit) ? path.resolve(explicit) : null;
  if (process.env.BILIWAVE_E2E_BROWSER) {
    if (isFile(process.env.BILIWAVE_E2E_BROWSER)) return path.resolve(process.env.BILIWAVE_E2E_BROWSER);
  }

  const candidates = [];
  const envBases = [process.env["PROGRAMFILES(X86)"], process.env.PROGRAMFILES, process.env.LOCALAPPDATA].filter(Boolean);
  if (process.platform === "win32") {
    for (const base of envBases) {
      candidates.push(path.join(base, "Microsoft", "Edge", "Application", "msedge.exe"));
      candidates.push(path.join(base, "Google", "Chrome", "Application", "chrome.exe"));
    }
    candidates.push("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe");
    candidates.push("C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe");
    candidates.push("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe");
  } else if (process.platform === "darwin") {
    candidates.push("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
    candidates.push("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge");
    candidates.push("/Applications/Chromium.app/Contents/MacOS/Chromium");
  } else {
    candidates.push("/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser", "/snap/bin/chromium");
  }
  for (const candidate of candidates) {
    if (isFile(candidate)) return candidate;
  }
  return findOnPath(["msedge", "msedge.exe", "google-chrome", "google-chrome-stable", "chrome", "chromium", "chromium-browser"]);
}

// ---------------------------------------------------------------------------
// Process / HTTP helpers
// ---------------------------------------------------------------------------

function getFreePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      const { port } = server.address();
      server.close(() => resolve(port));
    });
  });
}

function httpGetJson(url, timeoutMs = 1500) {
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const req = http.request(
      { hostname: u.hostname, port: u.port || 80, path: u.pathname + u.search, method: "GET", timeout: timeoutMs },
      (res) => {
        let body = "";
        res.setEncoding("utf8");
        res.on("data", (chunk) => { body += chunk; });
        res.on("end", () => {
          try {
            resolve({ status: res.statusCode, json: JSON.parse(body) });
          } catch (err) {
            reject(new Error(`invalid JSON from ${url}: ${err.message}`));
          }
        });
      },
    );
    req.on("timeout", () => req.destroy(new Error(`timeout ${url}`)));
    req.on("error", reject);
    req.end();
  });
}

async function fetchJson(url, timeoutMs = 2000) {
  const response = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
  const text = await response.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    throw new Error(`invalid JSON from ${url} (status ${response.status})`);
  }
  if (!response.ok) throw new Error(`HTTP ${response.status} from ${url}`);
  return json;
}

async function waitForHealth(baseUrl, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  let lastError = null;
  while (Date.now() < deadline) {
    try {
      const health = await fetchJson(`${baseUrl}/api/health`, 1500);
      if (health && health.ok) return health;
    } catch (err) {
      lastError = err;
    }
    await sleep(100);
  }
  throw new Error(`biliwave-server did not become healthy at ${baseUrl}: ${lastError?.message || "timeout"}`);
}

function killProcessTree(child) {
  if (!child || child.exitCode !== null) return;
  if (process.platform === "win32" && child.pid) {
    spawnSync("taskkill", ["/PID", String(child.pid), "/T", "/F"], { stdio: "ignore", windowsHide: true });
  } else {
    try { child.kill("SIGTERM"); } catch { /* ignore */ }
  }
}

// ---------------------------------------------------------------------------
// Minimal RFC6455 WebSocket client (Node 20 fallback when global WebSocket is absent)
// ---------------------------------------------------------------------------

class MiniWebSocket {
  constructor(wsUrl) {
    this.url = new URL(wsUrl);
    this.socket = null;
    this.buffer = Buffer.alloc(0);
    this.handshakeDone = false;
    this.fragments = [];
    this.listeners = { message: [], close: [], error: [] };
    this._key = crypto.randomBytes(16).toString("base64");
  }

  on(event, callback) {
    this.listeners[event].push(callback);
  }

  _emit(event, ...args) {
    for (const callback of this.listeners[event]) callback(...args);
  }

  connect() {
    return new Promise((resolve, reject) => {
      const port = Number(this.url.port || (this.url.protocol === "wss:" ? 443 : 80));
      const socket = net.createConnection({ host: this.url.hostname, port });
      this.socket = socket;
      let settled = false;

      socket.on("connect", () => {
        const request =
          `GET ${this.url.pathname}${this.url.search} HTTP/1.1\r\n` +
          `Host: ${this.url.hostname}:${port}\r\n` +
          "Upgrade: websocket\r\n" +
          "Connection: Upgrade\r\n" +
          `Sec-WebSocket-Key: ${this._key}\r\n` +
          "Sec-WebSocket-Version: 13\r\n\r\n";
        socket.write(request);
      });

      socket.on("data", (chunk) => {
        this.buffer = Buffer.concat([this.buffer, chunk]);
        if (!this.handshakeDone) {
          const sep = this.buffer.indexOf("\r\n\r\n");
          if (sep < 0) return;
          const headerText = this.buffer.subarray(0, sep).toString("latin1");
          this.buffer = this.buffer.subarray(sep + 4);
          const statusLine = headerText.split("\r\n")[0] || "";
          if (!/^HTTP\/1\.1 101\b/i.test(statusLine)) {
            if (!settled) { settled = true; reject(new Error(`WebSocket upgrade rejected: ${statusLine}`)); }
            return;
          }
          const expectedAccept = crypto
            .createHash("sha1")
            .update(this._key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
            .digest("base64");
          if (!headerText.includes(expectedAccept)) {
            if (!settled) { settled = true; reject(new Error("WebSocket upgrade: bad Sec-WebSocket-Accept")); }
            return;
          }
          this.handshakeDone = true;
          if (!settled) { settled = true; resolve(); }
        }
        this._drainFrames();
      });

      socket.on("error", (err) => {
        if (!settled) { settled = true; reject(err); }
        this._emit("error", err);
      });
      socket.on("close", () => {
        if (!settled) { settled = true; reject(new Error("WebSocket closed before open")); }
        this._emit("close");
      });
    });
  }

  _sendFrame(opcode, payload) {
    const len = payload.length;
    let header;
    if (len < 126) {
      header = Buffer.alloc(2);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | len;
    } else if (len < 65536) {
      header = Buffer.alloc(4);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 126;
      header.writeUInt16BE(len, 2);
    } else {
      header = Buffer.alloc(10);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 127;
      header.writeBigUInt64BE(BigInt(len), 2);
    }
    const mask = crypto.randomBytes(4);
    const masked = Buffer.alloc(len);
    for (let i = 0; i < len; i += 1) masked[i] = payload[i] ^ mask[i % 4];
    this.socket.write(Buffer.concat([header, mask, masked]));
  }

  send(text) {
    this._sendFrame(1, Buffer.from(String(text), "utf8"));
  }

  close() {
    try { this._sendFrame(8, Buffer.alloc(0)); } catch { /* ignore */ }
    try { this.socket.end(); this.socket.destroy(); } catch { /* ignore */ }
  }

  _drainFrames() {
    while (this.buffer.length >= 2) {
      const first = this.buffer[0];
      const second = this.buffer[1];
      const fin = (first & 0x80) !== 0;
      const opcode = first & 0x0f;
      let len = second & 0x7f;
      let offset = 2;
      if (len === 126) {
        if (this.buffer.length < 4) return;
        len = this.buffer.readUInt16BE(2);
        offset = 4;
      } else if (len === 127) {
        if (this.buffer.length < 10) return;
        len = Number(this.buffer.readBigUInt64BE(2));
        offset = 10;
      }
      const masked = (second & 0x80) !== 0;
      if (masked) offset += 4;
      if (this.buffer.length < offset + len) return;

      let payload = Buffer.from(this.buffer.subarray(offset, offset + len));
      if (masked) {
        const mask = this.buffer.subarray(offset - 4, offset);
        for (let i = 0; i < payload.length; i += 1) payload[i] ^= mask[i % 4];
      }
      this.buffer = this.buffer.subarray(offset + len);

      if (opcode === 0x9) {
        this._sendFrame(0xA, payload);
      } else if (opcode === 0x8) {
        this._emit("close");
        try { this.socket.end(); } catch { /* ignore */ }
        return;
      } else if (opcode === 0x1 || opcode === 0x2 || opcode === 0x0) {
        if (opcode === 0x1 || opcode === 0x2) this.fragments = [];
        this.fragments.push(payload);
        if (fin) {
          const text = Buffer.concat(this.fragments).toString("utf8");
          this.fragments = [];
          this._emit("message", text);
        }
      }
    }
  }
}

// ---------------------------------------------------------------------------
// CDP client
// ---------------------------------------------------------------------------

class CdpClient {
  constructor(rawSend, rawClose) {
    this.rawSend = rawSend;
    this.rawClose = rawClose;
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = new Map();
    this.closed = false;
  }

  on(method, callback) {
    const list = this.listeners.get(method) || [];
    list.push(callback);
    this.listeners.set(method, list);
  }

  onMessage(text) {
    let message;
    try {
      message = JSON.parse(text);
    } catch {
      return;
    }
    if (message.id !== undefined) {
      const pending = this.pending.get(message.id);
      if (!pending) return;
      this.pending.delete(message.id);
      clearTimeout(pending.timer);
      if (message.error) {
        pending.reject(new Error(`${pending.method}: ${message.error.message || JSON.stringify(message.error)}`));
      } else {
        pending.resolve(message.result);
      }
      return;
    }
    const handlers = this.listeners.get(message.method) || [];
    for (const handler of handlers) {
      try { handler(message.params || {}); } catch { /* listener errors are not fatal */ }
    }
  }

  send(method, params = {}, timeoutMs = 30000) {
    if (this.closed) return Promise.reject(new Error(`CDP closed (${method})`));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`CDP timeout ${method}`));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer, method });
      try {
        this.rawSend(JSON.stringify({ id, method, params }));
      } catch (err) {
        this.pending.delete(id);
        clearTimeout(timer);
        reject(err);
      }
    });
  }

  close() {
    this.closed = true;
    try { this.rawClose(); } catch { /* ignore */ }
  }
}

async function connectCdp(wsUrl) {
  if (typeof globalThis.WebSocket === "function") {
    const ws = new globalThis.WebSocket(wsUrl);
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("global WebSocket open timeout")), 10000);
      ws.onopen = () => { clearTimeout(timer); resolve(); };
      ws.onerror = () => { clearTimeout(timer); reject(new Error("global WebSocket error")); };
    });
    const client = new CdpClient(
      (text) => ws.send(text),
      () => { try { ws.close(); } catch { /* ignore */ } },
    );
    ws.onmessage = (event) => client.onMessage(typeof event.data === "string" ? event.data : String(event.data));
    return client;
  }

  const mini = new MiniWebSocket(wsUrl);
  await mini.connect();
  const client = new CdpClient(
    (text) => mini.send(text),
    () => mini.close(),
  );
  mini.on("message", (text) => client.onMessage(text));
  return client;
}

// ---------------------------------------------------------------------------
// Page driver
// ---------------------------------------------------------------------------

const WINDOW_ERROR_INIT_SCRIPT = `(() => {
  window.__biliwaveE2EErrors = [];
  window.addEventListener("error", (event) => {
    window.__biliwaveE2EErrors.push(String((event && (event.message || event.error)) || "error"));
  });
  window.addEventListener("unhandledrejection", (event) => {
    window.__biliwaveE2EErrors.push(String((event && event.reason) || "unhandledrejection"));
  });
})();`;

class PageDriver {
  constructor(cdp) {
    this.cdp = cdp;
    this.errors = [];
    cdp.on("Runtime.exceptionThrown", (params) => {
      const details = params.exceptionDetails || {};
      this.errors.push(`[exception] ${details.exception?.description || details.text || "unknown exception"}`);
    });
    cdp.on("Runtime.consoleAPICalled", (params) => {
      if (params.type !== "error") return;
      const args = (params.args || []).map((arg) => arg.value ?? arg.description ?? "").join(" ");
      this.errors.push(`[console.error] ${args}`);
    });
    cdp.on("Log.entryAdded", (params) => {
      if (params.entry && params.entry.level === "error") this.errors.push(`[log] ${params.entry.text}`);
    });
  }

  async init() {
    await this.cdp.send("Page.enable");
    await this.cdp.send("Runtime.enable");
    await this.cdp.send("Log.enable");
    await this.cdp.send("Network.enable");
    await this.cdp.send("Page.addScriptToEvaluateOnNewDocument", { source: WINDOW_ERROR_INIT_SCRIPT });
  }

  async evaluate(expression) {
    const response = await this.cdp.send("Runtime.evaluate", {
      expression,
      awaitPromise: true,
      returnByValue: true,
    });
    if (response.exceptionDetails) {
      throw new Error(`Runtime.evaluate exception: ${response.exceptionDetails.exception?.description || response.exceptionDetails.text}`);
    }
    return response.result?.value;
  }

  async waitFor(expression, timeoutMs, label = expression) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    while (Date.now() < deadline) {
      try {
        const value = await this.evaluate(expression);
        if (value) return value;
      } catch (err) {
        lastError = err;
      }
      await sleep(100);
    }
    throw new Error(`waitFor timeout (${label}): ${lastError ? lastError.message : expression}`);
  }

  async setViewport(width, height) {
    await this.cdp.send("Emulation.setDeviceMetricsOverride", {
      width,
      height,
      deviceScaleFactor: 1,
      mobile: false,
    });
  }

  async goto(url, timeoutMs) {
    await this.cdp.send("Page.navigate", { url });
    await this.waitFor('document.readyState === "complete" && document.title === "BiliWave"', timeoutMs, `goto ${url}`);
  }

  async reload(timeoutMs) {
    await this.cdp.send("Page.reload", { ignoreCache: true });
    await this.waitFor('document.readyState === "complete" && document.title === "BiliWave"', timeoutMs, "reload");
  }

  async windowErrors() {
    try {
      const value = await this.evaluate("Array.isArray(window.__biliwaveE2EErrors) ? window.__biliwaveE2EErrors.slice() : []");
      return Array.isArray(value) ? value : [];
    } catch {
      return [];
    }
  }

  async clearWindowErrors() {
    try { await this.evaluate("window.__biliwaveE2EErrors = []"); } catch { /* ignore */ }
  }

  async assertNoNewErrors(mark, context) {
    const collected = this.errors.slice(mark).concat(await this.windowErrors());
    if (collected.length > 0) {
      throw new Error(`${context}: console/page errors: ${collected.slice(0, 5).join(" | ")}`);
    }
  }
}

// ---------------------------------------------------------------------------
// Server & browser lifecycle
// ---------------------------------------------------------------------------

function writeSeedLibrary(dataDir, tracks) {
  const document = {
    version: 1,
    tracks,
    playlists: [],
    settings: { volume: 0.5, playMode: "list_loop", enableHiRes: true },
  };
  fs.writeFileSync(path.join(dataDir, "library.json"), JSON.stringify(document), "utf8");
}

const SEED_TRACKS = [
  {
    id: "tr_e2e_smoke_01",
    source: "bilibili",
    bvid: "BV1e2eSmoke01",
    cid: 91001,
    page: 1,
    title: "E2E 测试曲目一",
    artist: "E2E 测试歌手",
    album: "E2E 测试专辑",
    cover: "",
    duration: 180,
    sourceUrl: "https://www.bilibili.com/video/BV1e2eSmoke01",
    favorite: true,
    trimStart: 0,
    trimEnd: 0,
    playCount: 0,
    addedAt: 1700000001,
  },
  {
    id: "tr_e2e_smoke_02",
    source: "bilibili",
    bvid: "BV1e2eSmoke02",
    cid: 91002,
    page: 1,
    title: "E2E 测试曲目二",
    artist: "E2E 测试歌手",
    album: "E2E 测试专辑",
    cover: "",
    duration: 200,
    sourceUrl: "https://www.bilibili.com/video/BV1e2eSmoke02",
    favorite: false,
    trimStart: 0,
    trimEnd: 0,
    playCount: 0,
    addedAt: 1700000002,
  },
  {
    id: "tr_e2e_smoke_03",
    source: "bilibili",
    bvid: "BV1e2eSmoke03",
    cid: 91003,
    page: 1,
    title: "E2E 测试曲目三",
    artist: "E2E 测试歌手",
    album: "E2E 测试专辑",
    cover: "",
    duration: 220,
    sourceUrl: "https://www.bilibili.com/video/BV1e2eSmoke03",
    favorite: false,
    trimStart: 0,
    trimEnd: 0,
    playCount: 0,
    addedAt: 1700000003,
  },
];

class ServerPool {
  constructor(serverBin, rootDir, timeoutMs, verbose) {
    this.serverBin = serverBin;
    this.rootDir = rootDir;
    this.timeoutMs = timeoutMs;
    this.verbose = verbose;
    this.children = [];
  }

  async start(name, setup = null) {
    const dataDir = path.join(this.rootDir, `data-${name}`);
    fs.mkdirSync(dataDir, { recursive: true });
    if (setup) setup(dataDir);
    const port = await getFreePort();
    const child = spawn(
      this.serverBin,
      ["--port", String(port), "--web-dir", WEB_DIR, "--data-dir", dataDir, "--no-auth"],
      { cwd: REPO_ROOT, stdio: ["ignore", "pipe", "pipe"], windowsHide: true },
    );
    let logs = "";
    child.stdout?.on("data", (chunk) => { logs += chunk; });
    child.stderr?.on("data", (chunk) => { logs += chunk; });
    this.children.push(child);
    const baseUrl = `http://127.0.0.1:${port}`;
    try {
      await waitForHealth(baseUrl, this.timeoutMs);
    } catch (err) {
      throw new Error(`biliwave-server "${name}" failed to start: ${err.message}\n${logs.slice(-1000)}`);
    }
    if (this.verbose) console.log(`[verbose] server ${name} -> ${baseUrl} (data ${dataDir})`);
    return { baseUrl, dataDir, child };
  }

  stopAll() {
    for (const child of this.children) killProcessTree(child);
    this.children = [];
  }
}

class BrowserSession {
  constructor(browserPath, profileDir, timeoutMs, verbose) {
    this.browserPath = browserPath;
    this.profileDir = profileDir;
    this.timeoutMs = timeoutMs;
    this.verbose = verbose;
    this.child = null;
    this.port = null;
    this.cdp = null;
    this.page = null;
  }

  async start() {
    fs.mkdirSync(this.profileDir, { recursive: true });
    const args = [
      "--headless=new",
      "--remote-debugging-port=0",
      `--user-data-dir=${this.profileDir}`,
      "--no-first-run",
      "--no-default-browser-check",
      "--disable-gpu",
      "--disable-extensions",
      "--disable-background-networking",
      "--disable-component-update",
      "--disable-sync",
      "--metrics-recording-only",
      "--mute-audio",
      "--hide-scrollbars",
      "--window-size=1360,860",
      "about:blank",
    ];
    this.child = spawn(this.browserPath, args, { stdio: ["ignore", "ignore", "pipe"], windowsHide: true });
    this.child.stderr?.on("data", (chunk) => {
      if (this.verbose) process.stderr.write(`[browser] ${chunk}`);
    });

    const activePortFile = path.join(this.profileDir, "DevToolsActivePort");
    const deadline = Date.now() + this.timeoutMs;
    while (Date.now() < deadline) {
      if (fs.existsSync(activePortFile)) {
        const lines = fs.readFileSync(activePortFile, "utf8").split(/\r?\n/).filter(Boolean);
        if (lines.length >= 1 && Number(lines[0]) > 0) {
          this.port = Number(lines[0]);
          break;
        }
      }
      if (this.child.exitCode !== null) {
        throw new Error(`browser exited before DevTools port was ready (exit ${this.child.exitCode})`);
      }
      await sleep(100);
    }
    if (!this.port) throw new Error("browser did not publish DevToolsActivePort in time");

    let target = null;
    while (Date.now() < deadline) {
      try {
        const list = await httpGetJson(`http://127.0.0.1:${this.port}/json/list`);
        target = (list.json || []).find((entry) => entry.type === "page" && entry.webSocketDebuggerUrl);
        if (target) break;
      } catch { /* retry */ }
      await sleep(100);
    }
    if (!target) throw new Error("no CDP page target found in browser");

    this.cdp = await connectCdp(target.webSocketDebuggerUrl);
    this.page = new PageDriver(this.cdp);
    await this.page.init();
    if (this.verbose) console.log(`[verbose] browser CDP port ${this.port}, target ${target.id || ""}`);
  }

  stop() {
    try { this.cdp?.close(); } catch { /* ignore */ }
    killProcessTree(this.child);
  }
}

// ---------------------------------------------------------------------------
// Scenario 7 helper: cross-origin strict-auth mock API + static web server
// ---------------------------------------------------------------------------

const STRICT_MAIN_SESSION_TOKEN = "0123456789abcdef".repeat(4);
const STRICT_MEDIA_SIGN_KEY = "biliwave-e2e-strict-scoped-media-key";

function crc32(buf) {
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i += 1) {
    crc ^= buf[i];
    for (let b = 0; b < 8; b += 1) {
      crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function makePngChunk(type, data) {
  const typeBuf = Buffer.from(type, "ascii");
  const lenBuf = Buffer.alloc(4);
  lenBuf.writeUInt32BE(data.length, 0);
  const body = Buffer.concat([typeBuf, data]);
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(body), 0);
  return Buffer.concat([lenBuf, body, crcBuf]);
}

function makeSolidPng(width = 16, height = 16) {
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 2; // RGB
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;
  const rowSize = 1 + width * 3;
  const raw = Buffer.alloc(rowSize * height);
  for (let y = 0; y < height; y += 1) {
    const off = y * rowSize;
    raw[off] = 0; // filter None
    for (let x = 0; x < width; x += 1) {
      raw[off + 1 + x * 3] = 240;
      raw[off + 2 + x * 3] = 78;
      raw[off + 3 + x * 3] = 114;
    }
  }
  return Buffer.concat([
    sig,
    makePngChunk("IHDR", ihdr),
    makePngChunk("IDAT", zlib.deflateSync(raw)),
    makePngChunk("IEND", Buffer.alloc(0)),
  ]);
}

function computeStrictMediaSig(cleanPath, expSec, key = STRICT_MEDIA_SIGN_KEY) {
  const input = `${key}|${cleanPath}|${expSec}`;
  let h1 = 0x811c9dc5;
  let h2 = 0x9e3779b9;
  for (let i = 0; i < input.length; i += 1) {
    const c = input.charCodeAt(i);
    h1 = Math.imul(h1 ^ c, 0x01000193) >>> 0;
    h2 = Math.imul(h2 ^ (c + i), 0x85ebca6b) >>> 0;
  }
  return h1.toString(16).padStart(8, "0") + h2.toString(16).padStart(8, "0");
}

function contentTypeForPath(filePath) {
  const ext = path.extname(filePath).toLowerCase();
  if (ext === ".html") return "text/html; charset=utf-8";
  if (ext === ".js" || ext === ".mjs") return "application/javascript; charset=utf-8";
  if (ext === ".css") return "text/css; charset=utf-8";
  if (ext === ".png") return "image/png";
  if (ext === ".svg") return "image/svg+xml";
  if (ext === ".ico") return "image/x-icon";
  if (ext === ".json") return "application/json; charset=utf-8";
  return "application/octet-stream";
}

function listenServer(server) {
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => resolve(server.address().port));
  });
}

function closeServer(server) {
  return new Promise((resolve) => {
    try {
      server.close(() => resolve());
      if (typeof server.closeAllConnections === "function") server.closeAllConnections();
    } catch {
      resolve();
    }
  });
}

async function startStrictTauriMockEnv() {
  const testPng = makeSolidPng(16, 16);
  const requestLog = [];
  const revokedTokens = new Set();

  // 1) 静态前端服务（模拟独立 origin，如 tauri.localhost，与 API 服务跨源）
  const webServer = http.createServer((req, res) => {
    const reqUrl = new URL(req.url || "/", "http://127.0.0.1");
    const rel = reqUrl.pathname === "/" ? "index.html" : reqUrl.pathname.replace(/^\/+/, "");
    const abs = path.resolve(WEB_DIR, rel);
    if (!abs.startsWith(WEB_DIR) || !isFile(abs)) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("not found");
      return;
    }
    res.writeHead(200, { "Content-Type": contentTypeForPath(abs), "Cache-Control": "no-store" });
    fs.createReadStream(abs).pipe(res);
  });
  const webPort = await listenServer(webServer);
  const webOrigin = `http://127.0.0.1:${webPort}`;

  const mockUser = {
    uname: "严格鉴权测试用户",
    level: 6,
    vipStatus: 1,
    vipLabel: "大会员 · Hi-Res 无损已就绪",
    face: "https://i0.hdslb.com/bfs/face/strict_avatar.jpg",
  };
  const mockTracks = [
    {
      id: "tr_strict_single_01",
      source: "bilibili",
      bvid: "BV1strictS01",
      cid: 10001,
      page: 1,
      title: "严格鉴权单曲",
      artist: "单曲歌手",
      album: "单曲专辑",
      cover: "https://i0.hdslb.com/bfs/archive/single_01.jpg",
      coverProxy: "/api/cover/tr_strict_single_01",
      duration: 210,
      sourceUrl: "https://www.bilibili.com/video/BV1strictS01",
      favorite: true,
      cached: false,
      trimStart: 0,
      trimEnd: 0,
      playCount: 3,
      addedAt: 1700000100,
    },
    {
      id: "tr_strict_col_p1",
      source: "bilibili",
      bvid: "BV1strictCol1",
      cid: 20001,
      page: 1,
      title: "严格合集 P1",
      artist: "合集 UP 主",
      album: "严格鉴权多P合集",
      collectionTitle: "严格鉴权多P合集",
      cover: "https://i0.hdslb.com/bfs/archive/col_01.jpg",
      coverProxy: "/api/cover/tr_strict_col_p1",
      duration: 185,
      sourceUrl: "https://www.bilibili.com/video/BV1strictCol1?p=1",
      favorite: false,
      cached: false,
      trimStart: 0,
      trimEnd: 0,
      playCount: 1,
      addedAt: 1700000102,
    },
    {
      id: "tr_strict_col_p2",
      source: "bilibili",
      bvid: "BV1strictCol1",
      cid: 20002,
      page: 2,
      title: "严格合集 P2",
      artist: "合集 UP 主",
      album: "严格鉴权多P合集",
      collectionTitle: "严格鉴权多P合集",
      cover: "https://i0.hdslb.com/bfs/archive/col_01.jpg",
      coverProxy: "/api/cover/tr_strict_col_p2",
      duration: 195,
      sourceUrl: "https://www.bilibili.com/video/BV1strictCol1?p=2",
      favorite: false,
      cached: false,
      trimStart: 0,
      trimEnd: 0,
      playCount: 0,
      addedAt: 1700000103,
    },
  ];
  const discoverPage1Items = Array.from({ length: 18 }, (_, idx) => {
    const n = String(idx + 1).padStart(2, "0");
    return {
      bvid: `BV1strictUp${n}`,
      cid: 30001 + idx,
      title: `精选 UP 测试曲 ${n}`,
      artist: "VV音乐局",
      cover: `https://i0.hdslb.com/bfs/archive/rec_${n}.jpg`,
      duration: 180 + idx * 5,
      views: 50000 + idx * 1000,
      isPriority: true,
      sourceUrl: `https://www.bilibili.com/video/BV1strictUp${n}`,
    };
  });
  const discoverPage2Items = [
    {
      bvid: "BV1strictRef1",
      cid: 40001,
      title: "过期令牌自动续签恢复卡",
      artist: "VV音乐局",
      cover: "https://i0.hdslb.com/bfs/archive/rec_expired_recover.jpg",
      duration: 205,
      views: 88000,
      isPriority: true,
      sourceUrl: "https://www.bilibili.com/video/BV1strictRef1",
    },
  ];

  // 2) 严格鉴权 API 服务（模拟 allow_query_session_token = false）
  const apiServer = http.createServer((req, res) => {
    const reqUrl = new URL(req.url || "/", "http://127.0.0.1");
    const origin = String(req.headers.origin || "");
    const corsHeaders = { Vary: "Origin" };
    if (origin === webOrigin) {
      corsHeaders["Access-Control-Allow-Origin"] = webOrigin;
      corsHeaders["Access-Control-Allow-Headers"] = "X-BiliWave-Token, Content-Type";
      corsHeaders["Access-Control-Allow-Methods"] = "GET, POST, PATCH, DELETE, OPTIONS";
    }

    if (req.method === "OPTIONS") {
      res.writeHead(204, corsHeaders);
      res.end();
      return;
    }

    const pathname = reqUrl.pathname;
    const queryToken = reqUrl.searchParams.get("token") || "";
    const headerToken = String(req.headers["x-biliwave-token"] || "");
    const isMedia = pathname === "/api/img_proxy" || pathname.startsWith("/api/cover/");

    const record = (status) => {
      requestLog.push({
        method: req.method || "GET",
        pathname,
        search: reqUrl.search,
        rawUrl: req.url || "",
        queryToken,
        headerToken,
        isMedia,
        status,
      });
    };

    const sendJson = (status, body) => {
      record(status);
      res.writeHead(status, { ...corsHeaders, "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
      res.end(JSON.stringify(body));
    };

    if (isMedia) {
      // 严格校验：拒绝主 SessionToken、拒绝无令牌、拒绝非 m1.、拒绝已吊销/过期或路径不匹配的签名。
      let ok = false;
      if (queryToken && queryToken !== STRICT_MAIN_SESSION_TOKEN && queryToken.startsWith("m1.") && !revokedTokens.has(queryToken)) {
        const parts = queryToken.split(".");
        if (parts.length === 3) {
          const exp = Number(parts[1]);
          const sig = parts[2];
          if (Number.isFinite(exp) && exp > Math.floor(Date.now() / 1000) && sig === computeStrictMediaSig(pathname, exp)) {
            ok = true;
          }
        }
      }
      if (!ok) {
        sendJson(401, { error: "unauthorized scoped media token" });
        return;
      }
      record(200);
      res.writeHead(200, {
        ...corsHeaders,
        "Content-Type": "image/png",
        "Cache-Control": "no-store",
      });
      res.end(testPng);
      return;
    }

    // JSON API 路由强制校验 X-BiliWave-Token 请求头。
    if (headerToken !== STRICT_MAIN_SESSION_TOKEN) {
      sendJson(401, { error: "missing or invalid X-BiliWave-Token" });
      return;
    }

    if (req.method === "GET" && pathname === "/api/health") {
      sendJson(200, {
        ok: true,
        app: "BiliWave",
        version: "1.0.0",
        appVersion: "3.3.1",
        tracks: mockTracks.length,
        degradedFromCorrupt: false,
        capabilities: { whisperTranscribe: false, ytDlpConfigured: false },
      });
      return;
    }

    if (req.method === "GET" && pathname === "/api/library") {
      sendJson(200, {
        version: 1,
        tracks: mockTracks,
        playlists: [],
        degradedFromCorrupt: false,
        corruptBackupPath: "",
        cache: { cachedCount: 0, cachedBytes: 0 },
        settings: {
          volume: 0.5,
          playMode: "list_loop",
          theme: "dark",
          enableHiRes: true,
          preferredQn: 0,
          hasCookie: true,
          user: mockUser,
          priorityUps: [{ mid: 9666167, name: "VV音乐局", tag: "Hi-Res 无损" }],
        },
      });
      return;
    }

    if (req.method === "GET" && pathname === "/api/auth/status") {
      sendJson(200, { loggedIn: true, user: mockUser });
      return;
    }

    if (req.method === "GET" && pathname === "/api/recommend") {
      const pageNum = Number(reqUrl.searchParams.get("page") || "1");
      sendJson(200, { items: pageNum >= 2 ? discoverPage2Items : discoverPage1Items });
      return;
    }

    if (req.method === "POST" && pathname === "/api/resolve") {
      req.resume();
      req.on("end", () => {
        sendJson(200, {
          title: "严格鉴权链接解析预览",
          artist: "解析测试歌手",
          cover: "https://i0.hdslb.com/bfs/archive/import_preview.jpg",
          isMultiPart: false,
          items: [
            {
              bvid: "BV1strictImp1",
              cid: 50001,
              page: 1,
              title: "严格鉴权链接解析预览",
              artist: "解析测试歌手",
              cover: "https://i0.hdslb.com/bfs/archive/import_preview.jpg",
              duration: 198,
            },
          ],
        });
      });
      return;
    }

    if (req.method === "GET" && /^\/api\/tracks\/[^/]+\/lyrics$/.test(pathname)) {
      sendJson(200, { ok: true, lines: [], source: "" });
      return;
    }

    if (req.method === "GET" && /^\/api\/tracks\/[^/]+\/qualities$/.test(pathname)) {
      sendJson(200, { qualities: [], activeQn: 80, hasFlac: false });
      return;
    }

    if (req.method === "PATCH" && pathname === "/api/settings") {
      req.resume();
      req.on("end", () => sendJson(200, { ok: true }));
      return;
    }

    sendJson(404, { error: `unhandled mock route: ${req.method} ${pathname}` });
  });
  const apiPort = await listenServer(apiServer);
  const apiOrigin = `http://127.0.0.1:${apiPort}`;

  return {
    webOrigin,
    apiOrigin,
    requestLog,
    revokeToken(tok) {
      if (tok) revokedTokens.add(tok);
    },
    async stop() {
      await Promise.all([closeServer(apiServer), closeServer(webServer)]);
    },
  };
}

// ---------------------------------------------------------------------------
// Scenario assertions
// ---------------------------------------------------------------------------

function numeric(value) {
  return Math.round(Number(value) * 100) / 100;
}

async function runScenarios(ctx) {
  const { page, empty, seeded, corrupt, timeoutMs, check } = ctx;
  const baseUrlOnly = Boolean(ctx.baseUrlOnly);

  function assert(condition, message) {
    if (!condition) throw new Error(message);
    check.pass += 1;
  }

  async function scenario(name, fn) {
    const before = page.errors.length;
    await page.clearWindowErrors();
    try {
      await fn();
      await page.assertNoNewErrors(before, name);
      console.log(`[PASS] ${name}`);
      return true;
    } catch (err) {
      console.error(`[FAIL] ${name}: ${err.message}`);
      return false;
    }
  }

  async function maybe(condition, name, fn) {
    if (!condition) {
      console.log(`[SKIP] ${name} (--base-url 模式只跑无状态子集)`);
      return true;
    }
    return scenario(name, fn);
  }

  let allOk = true;

  // ---- 1 & 2: empty library at two viewport sizes -------------------------
  allOk &= await scenario("empty-library 1360x860 零 console/page error", async () => {
    await page.setViewport(1360, 860);
    await page.goto(empty.baseUrl, timeoutMs);
    await page.waitFor('document.getElementById("emptyState").style.display === "flex"', timeoutMs, "emptyState visible @1360");
    const m = await page.evaluate(`(() => {
      const r = document.getElementById("emptyState").getBoundingClientRect();
      const shell = document.querySelector(".app-shell").getBoundingClientRect();
      return {
        width: window.innerWidth, height: window.innerHeight,
        scrollWidth: document.documentElement.scrollWidth, scrollHeight: document.documentElement.scrollHeight,
        emptyDisplay: document.getElementById("emptyState").style.display,
        emptyWidth: r.width, emptyHeight: r.height,
        shellWidth: shell.width, shellHeight: shell.height,
        rows: document.querySelectorAll("#trackList .track-row").length,
        title: document.title,
      };
    })()`);
    assert(m.width === 1360 && m.height === 860, `1360x860 viewport expected, got ${m.width}x${m.height}`);
    assert(m.scrollWidth <= 1360 && m.scrollHeight <= 860, `1360x860 页面不应出现横向/纵向溢出: ${JSON.stringify(m)}`);
    assert(m.emptyDisplay === "flex" && m.emptyWidth > 200 && m.emptyHeight > 100, `emptyState 未可见: ${JSON.stringify(m)}`);
    assert(m.shellWidth === 1360 && m.shellHeight === 860, `app-shell 未铺满 1360x860: ${m.shellWidth}x${m.shellHeight}`);
    assert(m.rows === 0, "空曲库不应有 track-row");
    assert(m.title === "BiliWave", "document.title 应为 BiliWave");
  });

  allOk &= await scenario("empty-library 860x680 零 console/page error", async () => {
    await page.setViewport(860, 680);
    await sleep(300);
    const m = await page.evaluate(`(() => {
      const r = document.getElementById("emptyState").getBoundingClientRect();
      const shell = document.querySelector(".app-shell").getBoundingClientRect();
      return {
        width: window.innerWidth, height: window.innerHeight,
        scrollWidth: document.documentElement.scrollWidth, scrollHeight: document.documentElement.scrollHeight,
        emptyDisplay: document.getElementById("emptyState").style.display,
        emptyWidth: r.width, emptyHeight: r.height,
        shellWidth: shell.width, shellHeight: shell.height,
        rows: document.querySelectorAll("#trackList .track-row").length,
      };
    })()`);
    assert(m.width === 860 && m.height === 680, `860x680 viewport expected, got ${m.width}x${m.height}`);
    assert(m.scrollWidth <= 860 && m.scrollHeight <= 680, `860x680 页面不应溢出: ${JSON.stringify(m)}`);
    assert(m.emptyDisplay === "flex" && m.emptyWidth > 200 && m.emptyHeight > 100, `860x680 emptyState 未可见: ${JSON.stringify(m)}`);
    assert(m.shellWidth === 860 && m.shellHeight === 680, `app-shell 未铺满 860x680: ${m.shellWidth}x${m.shellHeight}`);
    assert(m.rows === 0, "空曲库不应有 track-row");
  });

  // ---- 3: light/dark theme switch -----------------------------------------
  allOk &= await scenario("theme-switch light <-> dark 干净切换", async () => {
    await page.setViewport(1360, 860);
    assert((await page.evaluate("document.documentElement.dataset.theme")) === "dark", "默认应为 dark");
    const darkBg = String(await page.evaluate('getComputedStyle(document.documentElement).getPropertyValue("--bg").trim()'));
    await page.evaluate('document.getElementById("openSettingsBtn").click()');
    await page.waitFor('document.getElementById("settingsModal").style.display !== "none"', timeoutMs, "settingsModal open");
    await page.evaluate('(() => { const s = document.getElementById("themeSelect"); s.value = "light"; s.dispatchEvent(new Event("change", { bubbles: true })); document.getElementById("saveSettingsBtn").click(); })()');
    await page.waitFor('document.documentElement.dataset.theme === "light"', timeoutMs, "theme light applied");
    const lightBg = String(await page.evaluate('getComputedStyle(document.documentElement).getPropertyValue("--bg").trim()'));
    assert(lightBg !== darkBg, `theme 切换后 --bg 应变化: ${darkBg} -> ${lightBg}`);
    await page.waitFor('document.getElementById("settingsModal").style.display === "none"', timeoutMs, "settingsModal closed after light");

    // 校验浅色主题下音量均衡与码率浮层真实渲染背景与文字颜色（非黑底黑字）
    const popContrast = await page.evaluate(`(() => {
      document.getElementById("lufsTriggerBtn").click();
      const lufsPop = document.getElementById("lufsPopover");
      const lufsBg = getComputedStyle(lufsPop).backgroundColor;
      const lufsTitleColor = getComputedStyle(lufsPop.querySelector(".lufs-title")).color;
      const lufsActiveColor = getComputedStyle(lufsPop.querySelector(".seg-btn.active")).color;
      const qnBg = getComputedStyle(document.getElementById("qnPopover")).backgroundColor;
      document.getElementById("lufsTriggerBtn").click();
      return { lufsOpen: lufsPop.style.display, lufsBg, lufsTitleColor, lufsActiveColor, qnBg };
    })()`);
    assert(/250,\s*250,\s*253/.test(popContrast.lufsBg), `浅色主题 #lufsPopover 应为浅色底，实得 ${popContrast.lufsBg}`);
    assert(/250,\s*250,\s*253/.test(popContrast.qnBg), `浅色主题 #qnPopover 应为浅色底，实得 ${popContrast.qnBg}`);
    assert(/18,\s*18,\s*28/.test(popContrast.lufsTitleColor), `浅色主题 .lufs-title 应为深色字，实得 ${popContrast.lufsTitleColor}`);

    await page.evaluate('document.getElementById("openSettingsBtn").click()');
    await page.waitFor('document.getElementById("settingsModal").style.display !== "none"', timeoutMs, "settingsModal reopen");
    await page.evaluate('(() => { const s = document.getElementById("themeSelect"); s.value = "dark"; document.getElementById("saveSettingsBtn").click(); })()');
    await page.waitFor('document.documentElement.dataset.theme === "dark"', timeoutMs, "theme dark re-applied");
    assert((await page.evaluate("document.documentElement.dataset.theme")) === "dark", "切回 dark 后 [data-theme] 应为 dark");
    await page.waitFor('document.getElementById("settingsModal").style.display === "none"', timeoutMs, "settingsModal closed after dark");
  });

  // ---- 4: corrupt library unlock confirmation -----------------------------
  allOk &= await maybe(!baseUrlOnly, "corrupt-library 解锁按钮先弹确认框，未确认不发 PATCH", async () => {
    const patchRequests = [];
    page.cdp.on("Network.requestWillBeSent", (params) => {
      const r = params.request || {};
      if (r.method === "PATCH" && String(r.url || "").includes("/api/settings")) patchRequests.push(r.url);
    });
    await page.setViewport(1360, 860);
    await page.goto(corrupt.baseUrl, timeoutMs);
    await page.waitFor('document.getElementById("corruptLibraryBanner").style.display === "flex"', timeoutMs, "corruptLibraryBanner visible");
    const bannerText = await page.evaluate('document.getElementById("corruptLibraryText").textContent');
    assert(/损坏/.test(String(bannerText)), "损坏曲库横幅文案应提示损坏");

    const before = await (await fetch(`${corrupt.baseUrl}/api/library`)).json();
    assert(before.degradedFromCorrupt === true, "corrupt server /api/library 应返回 degradedFromCorrupt=true");

    await page.evaluate('document.getElementById("confirmResetCorruptLibraryBtn").click()');
    await page.waitFor('document.getElementById("confirmModal").style.display !== "none"', timeoutMs, "confirmModal visible");
    const modalTitle = await page.evaluate('document.getElementById("confirmModalTitle").textContent');
    assert(/确认解锁并重建曲库/.test(String(modalTitle)), `确认框标题不对: ${modalTitle}`);
    assert(await page.evaluate('document.getElementById("okConfirmBtn").classList.contains("danger")'), "确认框应为 danger 样式");
    await sleep(500);
    assert(patchRequests.length === 0, `未确认前不应发送 PATCH /api/settings，记录到 ${patchRequests.length} 次`);
    const during = await (await fetch(`${corrupt.baseUrl}/api/library`)).json();
    assert(during.degradedFromCorrupt === true, "未确认前 degradedFromCorrupt 应保持 true（不得静默解锁）");

    await page.evaluate('document.getElementById("cancelConfirmBtn").click()');
    await page.waitFor('document.getElementById("confirmModal").style.display === "none"', timeoutMs, "confirmModal cancelled");
    assert(patchRequests.length === 0, "取消确认后仍不应发送 PATCH");
    assert(await page.evaluate('document.getElementById("corruptLibraryBanner").style.display === "flex"'), "取消后横幅应保持");

    await page.evaluate('document.getElementById("confirmResetCorruptLibraryBtn").click()');
    await page.waitFor('document.getElementById("confirmModal").style.display !== "none"', timeoutMs, "confirmModal visible again");
    await page.evaluate('document.getElementById("okConfirmBtn").click()');
    await page.waitFor('document.getElementById("corruptLibraryBanner").style.display === "none"', timeoutMs, "banner hidden after confirm");
    const after = await (await fetch(`${corrupt.baseUrl}/api/library`)).json();
    assert(after.degradedFromCorrupt === false, "确认后 degradedFromCorrupt 应变为 false");
    assert(patchRequests.length >= 1, "确认后才应发出 PATCH /api/settings");
  });

  // ---- 5: immersive stage tab hides lyric bars ---------------------------
  allOk &= await maybe(!baseUrlOnly, "immersive-tab lyrics -> trim / queue 隐藏歌词抽屉", async () => {
    await page.setViewport(1360, 860);
    await page.goto(seeded.baseUrl, timeoutMs);
    await page.waitFor('document.querySelectorAll("#trackList .track-row").length >= 3', timeoutMs, "seeded track rows");

    // 用队列快照就位当前曲目（不触发真实音频请求）。pagehide/beforeunload 会用
    // 尚未 restore 的空 state 覆写 localStorage，所以在 new document 启动脚本里种快照。
    const seededOrigin = new URL(seeded.baseUrl).origin;
    const snapshotSource = `try { if (location.origin === ${JSON.stringify(seededOrigin)}) localStorage.setItem(${JSON.stringify(QUEUE_SNAPSHOT_KEY)}, ${JSON.stringify(JSON.stringify({
      queueIds: ["tr_e2e_smoke_01", "tr_e2e_smoke_02"],
      originalIds: ["tr_e2e_smoke_01", "tr_e2e_smoke_02"],
      currentTrackId: "tr_e2e_smoke_01",
      positionSec: 0, queueSource: { type: "all", id: "all", label: "全部音乐" }, savedAt: Date.now()
    }))}); } catch (e) {}`;
    const snapshotScript = await page.cdp.send("Page.addScriptToEvaluateOnNewDocument", { source: snapshotSource });
    await page.reload(timeoutMs);
    await page.waitFor('document.getElementById("dockTitle").textContent === "E2E 测试曲目一"', timeoutMs, "snapshot restores current track");
    await page.cdp.send("Page.removeScriptToEvaluateOnNewDocument", { identifier: snapshotScript.identifier });

    await page.evaluate('document.getElementById("toggleNowPlayingBtn").click()');
    await page.waitFor('document.getElementById("immersiveSheet").classList.contains("open")', timeoutMs, "immersive sheet open");
    assert(await page.evaluate('document.querySelector(\'.seg-btn[data-sheettab="lyrics"]\').classList.contains("active")'), "初始应为 lyrics tab");

    // 以用户可达到的状态：两个歌词抽屉可见（直接置 display，等价于刚打开），再点 trim tab。
    await page.evaluate('document.getElementById("lyricSearchBar").style.display = "flex"; document.getElementById("lyricPasteBar").style.display = "flex";');
    await page.evaluate('document.querySelector(\'.seg-btn[data-sheettab="trim"]\').click()');
    await page.waitFor('document.getElementById("sheetTrimPane").style.display !== "none"', timeoutMs, "trim pane shown");
    assert((await page.evaluate('document.getElementById("lyricSearchBar").style.display')) === "none", "trim tab 应隐藏 #lyricSearchBar");
    assert((await page.evaluate('document.getElementById("lyricPasteBar").style.display')) === "none", "trim tab 应隐藏 #lyricPasteBar");

    await page.evaluate('document.querySelector(\'.seg-btn[data-sheettab="lyrics"]\').click()');
    await page.evaluate('document.getElementById("lyricSearchBar").style.display = "flex"; document.getElementById("lyricPasteBar").style.display = "flex";');
    await page.evaluate('document.querySelector(\'.seg-btn[data-sheettab="queue"]\').click()');
    await page.waitFor('document.getElementById("sheetQueuePane").style.display !== "none"', timeoutMs, "queue pane shown");
    assert((await page.evaluate('document.getElementById("lyricSearchBar").style.display')) === "none", "queue tab 应隐藏 #lyricSearchBar");
    assert((await page.evaluate('document.getElementById("lyricPasteBar").style.display')) === "none", "queue tab 应隐藏 #lyricPasteBar");
  });

  // ---- 6: Chinese IME composition Enter does not submit -------------------
  allOk &= await scenario("ime-composition Enter (isComposing/keyCode 229) 不触发提交", async () => {
    await page.setViewport(1360, 860);
    await page.goto(empty.baseUrl, timeoutMs);
    await page.waitFor('document.getElementById("emptyState").style.display === "flex"', timeoutMs, "empty state ready for IME");

    const countPlaylists = async () => (await (await fetch(`${empty.baseUrl}/api/library`)).json()).playlists.length;
    const beforeCount = await countPlaylists();
    await page.evaluate('document.getElementById("newPlaylistBtn").click()');
    await page.waitFor('document.getElementById("playlistModal").style.display !== "none"', timeoutMs, "playlist modal open");
    await page.evaluate('document.getElementById("newPlaylistNameInput").value = "IME 组词回车上屏测试"');
    await page.evaluate(`(() => {
      window.__e2eConfirmClicks = 0;
      document.getElementById("confirmPlaylistBtn").addEventListener("click", () => { window.__e2eConfirmClicks += 1; });
      const input = document.getElementById("newPlaylistNameInput");
      const ev = new KeyboardEvent("keydown", { key: "Enter", code: "Enter", bubbles: true, cancelable: true, isComposing: true });
      Object.defineProperty(ev, "keyCode", { get: () => 229 });
      Object.defineProperty(ev, "which", { get: () => 229 });
      input.dispatchEvent(ev);
    })()`);
    await sleep(400);
    assert((await page.evaluate("window.__e2eConfirmClicks")) === 0, "IME 组词回车不应触发 confirmPlaylistBtn click");
    assert((await page.evaluate('document.getElementById("playlistModal").style.display')) !== "none", "IME 组词回车后 modal 应仍打开");
    assert((await countPlaylists()) === beforeCount, "IME 组词回车不应创建歌单");

    // 正向对照：非组词的普通 Enter 必须真的提交（证明监听链路本身有效）。
    await page.evaluate(`(() => {
      const input = document.getElementById("newPlaylistNameInput");
      input.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", bubbles: true, cancelable: true }));
    })()`);
    await page.waitFor('document.getElementById("playlistModal").style.display === "none"', timeoutMs, "normal Enter submits playlist modal");
    await page.waitFor(`true`, 1000).catch(() => {});
    for (let i = 0; i < 100; i += 1) {
      if ((await countPlaylists()) === beforeCount + 1) break;
      await sleep(100);
    }
    assert((await countPlaylists()) === beforeCount + 1, "普通 Enter 应成功创建歌单（正向对照）");
  });

  // ---- 7: queue cold-start snapshot restores after reload ----------------
  allOk &= await maybe(!baseUrlOnly, "queue cold-start snapshot localStorage 重启后恢复", async () => {
    await page.setViewport(1360, 860);
    await page.goto(seeded.baseUrl, timeoutMs);
    await page.waitFor('document.querySelectorAll("#trackList .track-row").length >= 3', timeoutMs, "seeded rows for snapshot");

    const payload = {
      queueIds: ["tr_e2e_smoke_02", "tr_e2e_smoke_01"],
      originalIds: ["tr_e2e_smoke_01", "tr_e2e_smoke_02", "tr_e2e_smoke_03"],
      currentTrackId: "tr_e2e_smoke_01",
      positionSec: 42.5,
      queueSource: { type: "all", id: "all", label: "全部音乐" },
      savedAt: Date.now(),
    };
    const seededOrigin = new URL(seeded.baseUrl).origin;
    const source = `try { if (location.origin === ${JSON.stringify(seededOrigin)}) localStorage.setItem(${JSON.stringify(QUEUE_SNAPSHOT_KEY)}, ${JSON.stringify(JSON.stringify(payload))}); } catch (e) {}`;
    const script = await page.cdp.send("Page.addScriptToEvaluateOnNewDocument", { source });
    await page.reload(timeoutMs);
    await page.waitFor('document.getElementById("dockTitle").textContent === "E2E 测试曲目一"', timeoutMs, "snapshot current track restored");
    await page.cdp.send("Page.removeScriptToEvaluateOnNewDocument", { identifier: script.identifier });

    const restored = await page.evaluate(`(() => ({
      queueCount: document.querySelectorAll("#npQueueList .sq-item").length,
      playing: document.querySelectorAll("#npQueueList .sq-item.playing").length,
      npQueueCount: document.getElementById("npQueueCount").textContent,
      npQueueSource: document.getElementById("npQueueSource").textContent,
      firstTitle: (document.querySelector("#npQueueList .sq-item .sq-t") || {}).textContent || "",
      raw: localStorage.getItem(${JSON.stringify(QUEUE_SNAPSHOT_KEY)}),
    }))()`);
    assert(restored.queueCount === 2, `恢复后队列应有 2 首，实际 ${restored.queueCount}`);
    assert(restored.playing === 1, "恢复后应有 1 个播放中队列项");
    assert(/2 首/.test(restored.npQueueCount), `npQueueCount 应显示 2 首：${restored.npQueueCount}`);
    assert(/来源：全部音乐/.test(restored.npQueueSource), `npQueueSource 应显示来源：${restored.npQueueSource}`);
    assert(JSON.parse(restored.raw).currentTrackId === "tr_e2e_smoke_01", "localStorage 快照应保留 currentTrackId");

    // 再 reload 一次：冷启快照必须仍然可以恢复（持久化幂等）。
    await page.reload(timeoutMs);
    await page.waitFor('document.getElementById("dockTitle").textContent === "E2E 测试曲目一"', timeoutMs, "second reload snapshot restores");
    const again = await page.evaluate('document.querySelectorAll("#npQueueList .sq-item").length');
    assert(again === 2, `第二次 reload 后队列仍应为 2 首，实际 ${again}`);
  });

  // ---- 8: Tauri strict scoped-media auth E2E (cross-origin + m1. only + expiry recovery) ----
  allOk &= await (async () => {
    const name = "tauri-strict-scoped-media 跨源严格鉴权与全站封面/过期续签";
    const beforeErrors = page.errors.length;
    await page.clearWindowErrors();
    let strictEnv = null;
    let initScriptId = null;
    try {
      strictEnv = await startStrictTauriMockEnv();
      const snapshotPayload = {
        queueIds: ["tr_strict_single_01", "tr_strict_col_p1"],
        originalIds: ["tr_strict_single_01", "tr_strict_col_p1"],
        currentTrackId: "tr_strict_single_01",
        positionSec: 0,
        queueSource: { type: "all", id: "all", label: "全部音乐" },
        savedAt: Date.now(),
      };
      const initSource = `(() => {
        if (location.origin !== ${JSON.stringify(strictEnv.webOrigin)}) return;
        try {
          localStorage.setItem(${JSON.stringify(QUEUE_SNAPSHOT_KEY)}, ${JSON.stringify(JSON.stringify(snapshotPayload))});
        } catch (_) {}
        const signKey = ${JSON.stringify(STRICT_MEDIA_SIGN_KEY)};
        function signPath(cleanPath, expSec) {
          const input = signKey + "|" + cleanPath + "|" + expSec;
          let h1 = 0x811c9dc5;
          let h2 = 0x9e3779b9;
          for (let i = 0; i < input.length; i += 1) {
            const c = input.charCodeAt(i);
            h1 = Math.imul(h1 ^ c, 0x01000193) >>> 0;
            h2 = Math.imul(h2 ^ (c + i), 0x85ebca6b) >>> 0;
          }
          return h1.toString(16).padStart(8, "0") + h2.toString(16).padStart(8, "0");
        }
        window.__e2eTauriIpcCalls = [];
        let issueSeq = 0;
        window.__BILIWAVE_DESKTOP__ = {
          isDesktop: true,
          platform: "windows",
          serverUrl: ${JSON.stringify(strictEnv.apiOrigin)},
          token: ${JSON.stringify(STRICT_MAIN_SESSION_TOKEN)},
          tokenHeader: "X-BiliWave-Token",
        };
        window.__TAURI__ = {
          core: {
            invoke: async (cmd, payload) => {
              if (cmd === "issue_media_token") {
                const rawPath = String((payload && payload.path) || "").split("?")[0];
                issueSeq += 1;
                const exp = Math.floor(Date.now() / 1000) + 600 + issueSeq;
                const token = "m1." + exp + "." + signPath(rawPath, exp);
                window.__e2eTauriIpcCalls.push({ cmd, path: rawPath, token });
                return { token };
              }
              if (cmd === "get_runtime_mode") return "installed";
              if (cmd === "get_close_to_tray") return true;
              if (cmd === "get_global_shortcuts_status") return { enabled: false, registered: false };
              return null;
            },
          },
          event: { listen: async () => () => {} },
        };
      })();`;

      const added = await page.cdp.send("Page.addScriptToEvaluateOnNewDocument", { source: initSource });
      initScriptId = added.identifier;

      await page.setViewport(1360, 860);
      await page.goto(strictEnv.webOrigin, timeoutMs);

      // 1) 曲库单曲 + 多 P 合集堆叠封面 + 精选架 + 侧栏头像 + 底栏封面
      await page.waitFor(
        'document.querySelectorAll("#trackList .track-row").length >= 1 && document.querySelectorAll("#trackList .collection-head").length >= 1',
        timeoutMs,
        "strict library single track & collection rendered",
      );
      await page.waitFor(
        `(() => {
          const singleImg = document.querySelector("#trackList .track-row .tr-thumb-wrap img");
          const colImg = document.querySelector("#trackList .collection-head .col-cover-stack img");
          const featImgs = [...document.querySelectorAll("#featuredGrid .art-card-img-wrap img")];
          const avatarImg = document.querySelector("#accountAvatar img");
          const dockImg = document.getElementById("dockCoverImg");
          const ready = (img) => Boolean(img && img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken"));
          return ready(singleImg) && ready(colImg) && featImgs.length >= 2 && featImgs.every(ready) && ready(avatarImg) && ready(dockImg);
        })()`,
        timeoutMs,
        "strict library/collection/featured/avatar/dock covers loaded",
      );
      const libCheck = await page.evaluate(`(() => ({
        singleFallback: document.querySelector("#trackList .track-row .tr-thumb-wrap").classList.contains("is-fallback"),
        colStackFallback: document.querySelector("#trackList .collection-head .col-cover-stack").classList.contains("is-fallback"),
        colFaceFallback: document.querySelector("#trackList .collection-head .col-cover-face").classList.contains("is-fallback"),
        avatarFallback: document.getElementById("accountAvatar").classList.contains("is-fallback"),
        dockHasImg: document.getElementById("dockCoverBtn").classList.contains("has-img"),
      }))()`);
      assert(!libCheck.singleFallback, "曲库单曲缩略图不应处于 is-fallback");
      assert(!libCheck.colStackFallback && !libCheck.colFaceFallback, "多 P 合集堆叠封面不应处于 is-fallback");
      assert(!libCheck.avatarFallback, "侧栏账号头像不应处于 is-fallback");
      assert(libCheck.dockHasImg, "底栏封面容器应具备 has-img");

      // 2) 沉浸舞台封面 (#npCover) + 播放队列缩略图（舞台队列页签 & 队列抽屉）
      await page.evaluate('document.getElementById("toggleNowPlayingBtn").click()');
      await page.waitFor('document.getElementById("immersiveSheet").classList.contains("open")', timeoutMs, "immersive sheet open in strict mode");
      await page.waitFor(
        '(() => { const img = document.getElementById("npCover"); return Boolean(img && img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken")); })()',
        timeoutMs,
        "#npCover loaded",
      );
      assert(await page.evaluate('!document.getElementById("artworkCard").classList.contains("no-cover")'), "沉浸舞台 #artworkCard 不应处于 no-cover");

      await page.evaluate('document.querySelector(\'.seg-btn[data-sheettab="queue"]\').click()');
      await page.waitFor(
        `(() => {
          const imgs = [...document.querySelectorAll("#npQueueList .sq-thumb-wrap img")];
          return imgs.length >= 2 && imgs.every((img) => img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && !img.closest(".sq-thumb-wrap").classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "sheet queue thumbnails loaded",
      );
      await page.evaluate('document.getElementById("closeSheetBtn").click()');
      await page.waitFor('!document.getElementById("immersiveSheet").classList.contains("open")', timeoutMs, "immersive sheet closed");

      await page.evaluate('document.getElementById("toggleQueueDrawerBtn").click()');
      await page.waitFor(
        `(() => {
          const imgs = [...document.querySelectorAll("#qdQueueList .sq-thumb-wrap img")];
          return imgs.length >= 2 && imgs.every((img) => img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && !img.closest(".sq-thumb-wrap").classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "drawer queue thumbnails loaded",
      );
      await page.evaluate('document.getElementById("closeQueueDrawerBtn").click()');

      // 3) 导入解析预览封面 (#rpCover)
      await page.evaluate('document.getElementById("openImportBtn").click()');
      await page.waitFor('document.getElementById("importModal").style.display !== "none"', timeoutMs, "import modal open");
      await page.evaluate('(() => { document.getElementById("modalUrlInput").value = "BV1strictImp1"; document.getElementById("modalResolveBtn").click(); })()');
      await page.waitFor(
        `(() => {
          const preview = document.getElementById("resolvePreview");
          const img = document.getElementById("rpCover");
          const wrap = img && img.closest(".rp-cover-wrap");
          return Boolean(preview && preview.style.display !== "none" && img && img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && wrap && !wrap.classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "#rpCover loaded in import preview",
      );
      await page.evaluate('document.getElementById("closeImportModalBtn").click()');
      await page.waitFor('document.getElementById("importModal").style.display === "none"', timeoutMs, "import modal closed");

      // 4) 登录弹窗用户头像 (#loginProfileAvatar)
      await page.evaluate('document.getElementById("accountCardBtn").click()');
      await page.waitFor('document.getElementById("loginModal").style.display !== "none"', timeoutMs, "login modal open");
      await page.waitFor(
        `(() => {
          const panel = document.getElementById("loginLoggedPanel");
          const img = document.getElementById("loginProfileAvatar");
          const wrap = img && img.closest(".login-avatar-wrap");
          return Boolean(panel && panel.style.display !== "none" && img && img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && wrap && !wrap.classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "#loginProfileAvatar loaded in login modal",
      );
      await page.evaluate('document.getElementById("closeLoginModalBtn").click()');
      await page.waitFor('document.getElementById("loginModal").style.display === "none"', timeoutMs, "login modal closed");

      // 5) 发现页「精选 UP」18 张卡片（含滚动触发 loading="lazy"）
      await page.evaluate('document.querySelector(\'.nav-btn[data-view="recommend"]\').click()');
      await page.waitFor('document.querySelectorAll("#recommendGrid .rec-card").length === 18', timeoutMs, "18 discover cards rendered");
      await page.evaluate(`(async () => {
        const sc = document.getElementById("stageScroll");
        if (!sc) return;
        for (const frac of [0, 0.35, 0.7, 1, 0]) {
          sc.scrollTop = Math.floor(sc.scrollHeight * frac);
          await new Promise((r) => setTimeout(r, 80));
        }
      })()`);
      await page.waitFor(
        `(() => {
          const imgs = [...document.querySelectorAll("#recommendGrid .rec-card .rec-thumb-wrap img")];
          return imgs.length === 18 && imgs.every((img) => img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && !img.closest(".rec-thumb-wrap").classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "all 18 discover cards loaded with naturalWidth > 0",
      );

      // 6) 正常流程零 401、零主令牌泄露、全部媒体查询令牌为 m1.、/api/img_proxy 仅 1 次 IPC、零控制台错误
      await page.assertNoNewErrors(beforeErrors, `${name} (normal flow)`);

      const normalLogs = strictEnv.requestLog.slice();
      const normal401 = normalLogs.filter((entry) => entry.status === 401);
      assert(normal401.length === 0, `正常流程不应出现任何 401 响应，实际 ${normal401.length}: ${JSON.stringify(normal401.slice(0, 3))}`);

      const mainTokenLeaks = normalLogs.filter(
        (entry) => entry.queryToken === STRICT_MAIN_SESSION_TOKEN || entry.rawUrl.includes(STRICT_MAIN_SESSION_TOKEN),
      );
      assert(mainTokenLeaks.length === 0, `任何 URL 查询参数都不得泄露主 SessionToken，命中 ${mainTokenLeaks.length} 次`);

      const normalMediaLogs = normalLogs.filter((entry) => entry.isMedia);
      const normalProxyLogs = normalMediaLogs.filter((entry) => entry.pathname === "/api/img_proxy");
      const normalCoverLogs = normalMediaLogs.filter((entry) => entry.pathname.startsWith("/api/cover/"));
      assert(normalProxyLogs.length >= 18, `应产生 >=18 次 /api/img_proxy 请求，实际 ${normalProxyLogs.length}`);
      assert(normalCoverLogs.length >= 2, `应产生 >=2 次 /api/cover/* 请求，实际 ${normalCoverLogs.length}`);
      assert(
        normalMediaLogs.every((entry) => entry.queryToken.startsWith("m1.") && entry.status === 200),
        "正常流程中全部 /api/img_proxy 与 /api/cover/* 请求必须使用 m1. 令牌并返回 200",
      );

      const ipcBeforeExpiry = await page.evaluate("window.__e2eTauriIpcCalls.slice()");
      const imgProxyIpcBefore = ipcBeforeExpiry.filter((c) => c.path === "/api/img_proxy");
      assert(
        imgProxyIpcBefore.length === 1,
        `/api/img_proxy 经启动预热与并发去重后应仅触发 1 次 issue_media_token IPC，实际 ${imgProxyIpcBefore.length}`,
      );

      // 7) 过期 m1. 令牌一次性自动续签恢复测试：吊销旧 /api/img_proxy 令牌后点「换一批」
      const expiredToken = imgProxyIpcBefore[0].token;
      strictEnv.revokeToken(expiredToken);
      const logMark = strictEnv.requestLog.length;
      const errMark = page.errors.length;
      await page.clearWindowErrors();

      await page.evaluate('document.getElementById("refreshRecommendBtn").click()');
      await page.waitFor(
        `(() => {
          const cards = [...document.querySelectorAll("#recommendGrid .rec-card")];
          if (cards.length !== 1) return false;
          const img = cards[0].querySelector(".rec-thumb-wrap img");
          const wrap = cards[0].querySelector(".rec-thumb-wrap");
          return Boolean(img && img.complete && img.naturalWidth > 0 && !img.classList.contains("img-broken") && wrap && !wrap.classList.contains("is-fallback"));
        })()`,
        timeoutMs,
        "expired m1. token auto-refresh recovered cover",
      );

      const recoveryMediaLogs = strictEnv.requestLog.slice(logMark).filter((entry) => entry.pathname === "/api/img_proxy");
      const recovery401 = recoveryMediaLogs.filter((entry) => entry.status === 401);
      const recovery200 = recoveryMediaLogs.filter((entry) => entry.status === 200);
      assert(recovery401.length === 1 && recovery401[0].queryToken === expiredToken, `过期恢复应触发恰好 1 次旧令牌 401，实际 ${JSON.stringify(recoveryMediaLogs)}`);
      assert(
        recovery200.length >= 1 && recovery200.every((e) => e.queryToken.startsWith("m1.") && e.queryToken !== expiredToken),
        `续签后应携带新 m1. 令牌返回 200，实际 ${JSON.stringify(recoveryMediaLogs)}`,
      );
      assert(
        recoveryMediaLogs.every((e) => !e.rawUrl.includes(STRICT_MAIN_SESSION_TOKEN)),
        "过期续签期间绝不得回落主 SessionToken",
      );

      const ipcAfterExpiry = await page.evaluate("window.__e2eTauriIpcCalls.slice()");
      const imgProxyIpcAfter = ipcAfterExpiry.filter((c) => c.path === "/api/img_proxy");
      assert(imgProxyIpcAfter.length === 2, `过期续签应只追加 1 次 issue_media_token IPC（总计 2 次），实际 ${imgProxyIpcAfter.length}`);
      assert(
        (await page.evaluate('document.querySelector("#recommendGrid .rec-card img").dataset.mediaTokenRetried')) === "1",
        "恢复后的图片应带有一次性重试标记 dataset.mediaTokenRetried === '1'",
      );

      // 过期恢复期间允许最多 1 条浏览器自动记录的 401 资源加载日志，但绝不允许任何 JS 异常或 console.error。
      const recoveryWinErrors = await page.windowErrors();
      assert(recoveryWinErrors.length === 0, `过期续签期间出现未捕获页面错误: ${recoveryWinErrors.join(" | ")}`);
      const unexpectedRecoveryErrors = page.errors.slice(errMark).filter((msg) => !/^\[log\].*\b401\b/.test(msg));
      assert(unexpectedRecoveryErrors.length === 0, `过期续签期间出现非预期错误: ${unexpectedRecoveryErrors.join(" | ")}`);
      // 清理本场景预期的单条 401 网络日志，不影响后续状态。
      page.errors.length = errMark;

      console.log(`[PASS] ${name}`);
      return true;
    } catch (err) {
      console.error(`[FAIL] ${name}: ${err.message}`);
      return false;
    } finally {
      if (initScriptId) {
        try { await page.cdp.send("Page.removeScriptToEvaluateOnNewDocument", { identifier: initScriptId }); } catch { /* ignore */ }
      }
      if (strictEnv) {
        try { await strictEnv.stop(); } catch { /* ignore */ }
      }
    }
  })();

  return allOk;
}

// ---------------------------------------------------------------------------
// main
// ---------------------------------------------------------------------------

async function main(argv) {
  let opts;
  try {
    opts = parseArgs(argv);
  } catch (err) {
    console.error(`[usage] ${err.message}`);
    return 1;
  }
  if (opts.help) {
    printHelp();
    return 0;
  }

  const serverBin = opts.baseUrl ? null : discoverServerBinary(opts.serverBin);
  const browser = discoverBrowser(opts.browser);

  if (opts.dryRun) {
    console.log("[dry-run] BiliWave desktop web E2E smoke — no process started");
    console.log(`[dry-run] biliwave-server: ${serverBin || (opts.baseUrl ? "(not needed: --base-url given)" : "NOT FOUND")}`);
    console.log(`[dry-run] headless browser: ${browser || "NOT FOUND"}`);
    console.log("[dry-run] scenarios: empty-library 1360x860 | empty-library 860x680 | theme-switch | corrupt-library-confirm | immersive-tab-hide | ime-composition | queue-snapshot-restore | tauri-strict-scoped-media");
    if (!opts.baseUrl && !serverBin) console.log("[dry-run] note: biliwave-server not found — live run would cleanly skip.");
    if (!browser) console.log("[dry-run] note: no Chromium/Edge found — live run would cleanly skip.");
    return 0;
  }

  if (!browser) {
    console.log("[SKIP] e2e_desktop_smoke: 未找到 Chromium/Edge（msedge/chrome/chromium），无法执行浏览器级 E2E。可传 --browser <path> 或设置 BILIWAVE_E2E_BROWSER。");
    return 0;
  }
  if (!opts.baseUrl && !serverBin) {
    console.log("[SKIP] e2e_desktop_smoke: 未找到 biliwave-server 可执行文件（先 cargo build -p biliwave-server，或传 --server-bin <path> / --base-url <url>）。");
    return 0;
  }

  const rootDir = fs.mkdtempSync(path.join(os.tmpdir(), "biliwave-e2e-"));
  const pool = new ServerPool(serverBin, rootDir, opts.timeoutMs, opts.verbose);
  let browserSession = null;

  try {
    let empty;
    let seeded;
    let corrupt;
    if (opts.baseUrl) {
      const baseUrl = opts.baseUrl.replace(/\/+$/, "");
      await waitForHealth(baseUrl, opts.timeoutMs);
      const currentLibrary = await fetchJson(`${baseUrl}/api/library`, opts.timeoutMs);
      if (currentLibrary.degradedFromCorrupt || (currentLibrary.tracks || []).length > 0) {
        throw new Error("--base-url 需要指向一个空曲库的 --no-auth biliwave-server（有状态 fixture 场景由脚本自建临时 data-dir）");
      }
      empty = { baseUrl };
      seeded = { baseUrl };
      corrupt = { baseUrl };
    } else {
      empty = await pool.start("empty");
      seeded = await pool.start("seeded", (dataDir) => writeSeedLibrary(dataDir, SEED_TRACKS));
      corrupt = await pool.start("corrupt", (dataDir) => {
        fs.writeFileSync(path.join(dataDir, "library.json"), "{ this is definitely not valid json !!!", "utf8");
      });
    }

    browserSession = new BrowserSession(browser, path.join(rootDir, "profile"), opts.timeoutMs, opts.verbose);
    await browserSession.start();

    console.log("[e2e] BiliWave desktop web smoke starts (headless CDP, offline)");
    const check = { pass: 0 };
    const ok = await runScenarios({
      page: browserSession.page,
      empty,
      seeded,
      corrupt,
      timeoutMs: opts.timeoutMs,
      check,
      baseUrlOnly: Boolean(opts.baseUrl),
    });
    console.log(`[e2e] result: ${ok ? "PASS" : "FAIL"} (${check.pass} assertions passed)`);
    return ok ? 0 : 1;
  } catch (err) {
    console.error(`[e2e] failed to run: ${err && err.stack ? err.stack : err}`);
    return 1;
  } finally {
    try { browserSession?.stop(); } catch { /* ignore */ }
    try { pool.stopAll(); } catch { /* ignore */ }
    if (!opts.keepTemp) {
      await sleep(200);
      try { fs.rmSync(rootDir, { recursive: true, force: true, maxRetries: 3 }); } catch { /* ignore */ }
    } else {
      console.log(`[e2e] temp kept at ${rootDir}`);
    }
  }
}

// 被 `node --test tests/web/*.mjs` 自动纳入时不做任何事（文件级通过），不启动进程；
// 真实浏览器 E2E 必须直接运行本脚本。
const underNodeTest = Boolean(process.env.NODE_TEST_CONTEXT);
const invokedDirectly = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);

if (!underNodeTest && invokedDirectly) {
  const code = await main(process.argv.slice(2));
  process.exitCode = code;
}

export { parseArgs, discoverServerBinary, discoverBrowser };

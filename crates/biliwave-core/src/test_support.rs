//! 仅测试使用的隔离临时目录与路径构造工具。

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use crate::paths::{AppPaths, PlatformDirs, RuntimeMode};

use serde_json::Value;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::task::JoinHandle;

/// 测试用临时目录，离开作用域时自动清理。
pub(crate) struct TempDir {
    path: PathBuf,
}

impl TempDir {
    /// 在系统临时目录下创建进程内唯一的测试目录。
    pub(crate) fn new(tag: &str) -> Self {
        static NEXT_ID: AtomicU64 = AtomicU64::new(0);
        let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
        let path = std::env::temp_dir().join(format!(
            "biliwave-core-test-{tag}-{}-{id}",
            std::process::id()
        ));
        fs::create_dir_all(&path).expect("创建测试临时目录");
        Self { path }
    }

    /// 测试根目录。
    pub(crate) fn path(&self) -> &Path {
        &self.path
    }

    /// 构造便携模式下的应用路径（数据目录位于临时目录内）。
    pub(crate) fn app_paths(&self) -> AppPaths {
        let exe_dir = self.path.join("app");
        fs::create_dir_all(&exe_dir).expect("创建测试应用目录");
        AppPaths::for_mode(&exe_dir, RuntimeMode::Portable, &PlatformDirs::default())
            .expect("解析测试应用路径")
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

/// 本地回环测试 HTTP 请求记录。
#[derive(Debug, Clone)]
pub(crate) struct MockRequest {
    pub method: String,
    pub path: String,
    pub path_only: String,
    pub query: String,
    pub headers: HashMap<String, String>,
}

impl MockRequest {
    /// 取查询参数（自动做 `%XX` 与 `+` 解码）。
    pub(crate) fn query_param(&self, name: &str) -> Option<String> {
        for pair in self.query.split('&') {
            if pair.is_empty() {
                continue;
            }
            let (key, value) = pair.split_once('=').unwrap_or((pair, ""));
            if percent_decode(key) == name {
                return Some(percent_decode(value));
            }
        }
        None
    }

    /// 按小写请求头名取值。
    pub(crate) fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(&name.to_ascii_lowercase())
            .map(String::as_str)
    }
}

/// 测试 HTTP 响应。
#[derive(Debug, Clone)]
pub(crate) struct MockResponse {
    pub status: u16,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl MockResponse {
    /// JSON 200 响应。
    pub(crate) fn json(value: Value) -> Self {
        Self {
            status: 200,
            headers: vec![("Content-Type".to_string(), "application/json".to_string())],
            body: serde_json::to_vec(&value).expect("序列化 mock JSON"),
        }
    }

    /// 自定义状态与纯文本响应。
    pub(crate) fn text(status: u16, body: &str) -> Self {
        Self {
            status,
            headers: vec![(
                "Content-Type".to_string(),
                "text/plain; charset=utf-8".to_string(),
            )],
            body: body.as_bytes().to_vec(),
        }
    }

    /// 追加响应头。
    pub(crate) fn with_header(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.to_string(), value.to_string()));
        self
    }
}

/// 仅监听 `127.0.0.1:0` 的极简离线 HTTP 桩。
pub(crate) struct MockServer {
    addr: std::net::SocketAddr,
    requests: Arc<Mutex<Vec<MockRequest>>>,
    handle: JoinHandle<()>,
}

impl MockServer {
    /// 启动回环桩；每个连接独立处理，支持并发请求。
    pub(crate) async fn start<F>(responder: F) -> Self
    where
        F: Fn(&MockRequest) -> MockResponse + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .expect("绑定测试回环端口");
        let addr = listener.local_addr().expect("读取测试监听地址");
        let requests = Arc::new(Mutex::new(Vec::new()));
        let responder = Arc::new(responder);
        let requests_for_task = requests.clone();
        let handle = tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else {
                    break;
                };
                let responder = responder.clone();
                let requests = requests_for_task.clone();
                tokio::spawn(async move {
                    handle_connection(stream, responder, requests).await;
                });
            }
        });
        Self {
            addr,
            requests,
            handle,
        }
    }

    /// 本机回环 origin，如 `http://127.0.0.1:12345`。
    pub(crate) fn origin(&self) -> String {
        format!("http://{}", self.addr)
    }

    /// 带路径前缀的基础地址。
    pub(crate) fn base_url(&self, prefix: &str) -> String {
        format!("http://{}{}", self.addr, prefix)
    }

    /// 截止当前收到的全部请求。
    pub(crate) fn requests(&self) -> Vec<MockRequest> {
        self.requests
            .lock()
            .map(|guard| guard.clone())
            .unwrap_or_default()
    }

    /// 统计路径匹配的请求数量（去查询串）。
    pub(crate) fn count_path(&self, path_only: &str) -> usize {
        self.requests()
            .iter()
            .filter(|req| req.path_only == path_only)
            .count()
    }
}

impl Drop for MockServer {
    fn drop(&mut self) {
        self.handle.abort();
    }
}

async fn handle_connection<F>(
    mut stream: tokio::net::TcpStream,
    responder: Arc<F>,
    requests: Arc<Mutex<Vec<MockRequest>>>,
) where
    F: Fn(&MockRequest) -> MockResponse + Send + Sync + 'static,
{
    let mut buf = Vec::new();
    let mut chunk = [0u8; 2048];
    let header_end = loop {
        match stream.read(&mut chunk).await {
            Ok(0) => return,
            Ok(n) => {
                buf.extend_from_slice(&chunk[..n]);
                if let Some(offset) = find_subslice(&buf, b"\r\n\r\n") {
                    break offset;
                }
            }
            Err(_) => return,
        }
    };
    let head = String::from_utf8_lossy(&buf[..header_end]).to_string();
    let mut lines = head.split("\r\n");
    let request_line = lines.next().unwrap_or("");
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_string();
    let target = parts.next().unwrap_or("/").to_string();
    let mut headers = HashMap::new();
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            headers.insert(name.trim().to_ascii_lowercase(), value.trim().to_string());
        }
    }
    let (path_only, query) = match target.split_once('?') {
        Some((path, query)) => (path.to_string(), query.to_string()),
        None => (target.clone(), String::new()),
    };
    let record = MockRequest {
        method,
        path: target,
        path_only,
        query,
        headers,
    };
    if let Ok(mut guard) = requests.lock() {
        guard.push(record.clone());
    }
    let response = responder(&record);
    let reason = match response.status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
        _ => "OK",
    };
    let mut raw = format!("HTTP/1.1 {} {}\r\n", response.status, reason).into_bytes();
    let has_content_length = response
        .headers
        .iter()
        .any(|(name, _)| name.eq_ignore_ascii_case("content-length"));
    let has_connection = response
        .headers
        .iter()
        .any(|(name, _)| name.eq_ignore_ascii_case("connection"));
    for (name, value) in &response.headers {
        raw.extend_from_slice(format!("{name}: {value}\r\n").as_bytes());
    }
    if !has_content_length {
        raw.extend_from_slice(format!("Content-Length: {}\r\n", response.body.len()).as_bytes());
    }
    if !has_connection {
        raw.extend_from_slice(b"Connection: close\r\n");
    }
    raw.extend_from_slice(b"\r\n");
    raw.extend_from_slice(&response.body);
    let _ = stream.write_all(&raw).await;
    let _ = stream.shutdown().await;
}

fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.is_empty() || haystack.len() < needle.len() {
        return None;
    }
    haystack
        .windows(needle.len())
        .position(|window| window == needle)
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < bytes.len() => {
                let high = (bytes[i + 1] as char).to_digit(16);
                let low = (bytes[i + 2] as char).to_digit(16);
                if let (Some(high), Some(low)) = (high, low) {
                    out.push(((high << 4) | low) as u8);
                    i += 3;
                } else {
                    out.push(b'%');
                    i += 1;
                }
            }
            other => {
                out.push(other);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

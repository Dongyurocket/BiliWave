#![allow(dead_code)]

use std::collections::HashMap;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::extract::{Request, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::response::Response;
use axum::Router;
use biliwave_core::MemoryCredentialStore;
use biliwave_server::{start_server, ServerConfig, ServerHandle, SessionToken};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio::task::JoinHandle;

/// 独立临时目录，离开作用域自动清理。
pub struct TempDir {
    path: PathBuf,
}

impl TempDir {
    pub fn new(tag: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "biliwave-server-test-{tag}-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4().simple()
        ));
        std::fs::create_dir_all(&path).expect("创建测试临时目录");
        Self { path }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.path);
    }
}

/// 测试布局：临时数据目录、前端目录与可注入的凭据存储。
pub struct TestLayout {
    pub temp: TempDir,
    pub data_dir: PathBuf,
    pub web_dir: PathBuf,
    pub credentials: Arc<MemoryCredentialStore>,
}

impl TestLayout {
    pub fn new(tag: &str) -> Self {
        let temp = TempDir::new(tag);
        let data_dir = temp.path().join("data");
        let web_dir = temp.path().join("web");
        std::fs::create_dir_all(&web_dir).expect("创建模拟前端目录");
        std::fs::write(
            web_dir.join("index.html"),
            "<!doctype html><html><body><h1>BiliWave Test</h1></body></html>",
        )
        .expect("写入 index.html");
        std::fs::write(web_dir.join("app.js"), "console.log('biliwave');")
            .expect("写入 app.js");
        std::fs::write(web_dir.join("style.css"), "body { color: #111; }")
            .expect("写入 style.css");
        Self {
            temp,
            data_dir,
            web_dir,
            credentials: Arc::new(MemoryCredentialStore::new()),
        }
    }

    pub fn base_config(&self, token: SessionToken) -> ServerConfig {
        ServerConfig::new(token)
            .with_app_paths(ServerConfig::portable_app_paths(&self.data_dir))
            .with_web_dir(&self.web_dir)
            .with_noop_external_opener()
            .with_credential_store(self.credentials.clone())
    }

    pub async fn start(
        self,
        configure: impl FnOnce(ServerConfig) -> ServerConfig,
    ) -> TestEnv {
        let token = SessionToken::generate().expect("生成测试令牌");
        let token_hex = token.to_hex();
        let config = configure(self.base_config(token));
        let handle = start_server(config).await.expect("启动本地测试服务");
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .expect("创建测试 HTTP 客户端");
        TestEnv {
            layout: self,
            handle,
            client,
            token: token_hex,
        }
    }
}

/// 已启动的测试服务与 HTTP 客户端。
pub struct TestEnv {
    pub layout: TestLayout,
    pub handle: ServerHandle,
    pub client: reqwest::Client,
    pub token: String,
}

impl TestEnv {
    pub fn url(&self, path: &str) -> String {
        format!("{}{}", self.handle.base_url(), path)
    }

    pub fn data_dir(&self) -> &Path {
        &self.layout.data_dir
    }

    pub fn cache_dir(&self) -> PathBuf {
        self.layout.data_dir.join("cache")
    }

    pub fn audio_cache_dir(&self) -> PathBuf {
        self.cache_dir().join("audio")
    }

    pub fn cover_cache_dir(&self) -> PathBuf {
        self.cache_dir().join("covers")
    }

    pub fn local_audio_dir(&self) -> PathBuf {
        self.layout.data_dir.join("local_audio")
    }

    pub fn library_file(&self) -> PathBuf {
        self.layout.data_dir.join("library.json")
    }

    pub fn auth(&self, request: reqwest::RequestBuilder) -> reqwest::RequestBuilder {
        request.header("X-BiliWave-Token", &self.token)
    }

    pub async fn request_json(
        &self,
        method: Method,
        path: &str,
        body: Option<Value>,
    ) -> (u16, Value) {
        let mut request = self.auth(self.client.request(method, self.url(path)));
        if let Some(body) = body {
            request = request.json(&body);
        }
        let response = request.send().await.expect("发送测试请求");
        let status = response.status().as_u16();
        let value = response.json::<Value>().await.unwrap_or(Value::Null);
        (status, value)
    }

    pub async fn get_json(&self, path: &str) -> (u16, Value) {
        self.request_json(Method::GET, path, None).await
    }

    pub async fn post_json(&self, path: &str, body: Value) -> (u16, Value) {
        self.request_json(Method::POST, path, Some(body)).await
    }

    pub async fn patch_json(&self, path: &str, body: Value) -> (u16, Value) {
        self.request_json(Method::PATCH, path, Some(body)).await
    }

    pub async fn delete_json(&self, path: &str) -> (u16, Value) {
        self.request_json(Method::DELETE, path, None).await
    }
}

/// mock 上游收到的请求摘要。
#[derive(Debug, Clone)]
pub struct MockRequest {
    pub method: Method,
    pub path: String,
    pub query: String,
    pub headers: HeaderMap,
}

impl MockRequest {
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(name)
            .and_then(|value| value.to_str().ok())
    }

    pub fn query_map(&self) -> HashMap<String, String> {
        let mut map = HashMap::new();
        for pair in self.query.split('&') {
            if let Some((key, value)) = pair.split_once('=') {
                map.insert(key.to_string(), value.to_string());
            }
        }
        map
    }

    pub fn query_param(&self, key: &str) -> Option<&str> {
        self.query.split('&').find_map(|pair| {
            let (name, value) = pair.split_once('=').unwrap_or((pair, ""));
            if name == key {
                Some(value)
            } else {
                None
            }
        })
    }
}

#[derive(Clone)]
struct MockState {
    handler: Arc<dyn Fn(&MockRequest) -> Response + Send + Sync>,
    requests: Arc<Mutex<Vec<MockRequest>>>,
}

async fn mock_dispatch(State(state): State<MockState>, request: Request) -> Response {
    let mock_request = MockRequest {
        method: request.method().clone(),
        path: request.uri().path().to_string(),
        query: request.uri().query().unwrap_or("").to_string(),
        headers: request.headers().clone(),
    };
    state
        .requests
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
        .push(mock_request.clone());
    (state.handler)(&mock_request)
}

/// 离线 mock 上游 HTTP 服务（仅监听本机回环随机端口）。
pub struct MockServer {
    pub addr: SocketAddr,
    pub base_url: String,
    requests: Arc<Mutex<Vec<MockRequest>>>,
    task: JoinHandle<()>,
}

impl MockServer {
    pub async fn start<F>(handler: F) -> Self
    where
        F: Fn(&MockRequest) -> Response + Send + Sync + 'static,
    {
        let requests = Arc::new(Mutex::new(Vec::new()));
        let state = MockState {
            handler: Arc::new(handler),
            requests: requests.clone(),
        };
        let app = Router::new().fallback(mock_dispatch).with_state(state);
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .expect("绑定 mock 上游端口");
        let addr = listener.local_addr().expect("获取 mock 上游端口");
        let task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        Self {
            addr,
            base_url: format!("http://{addr}"),
            requests,
            task,
        }
    }

    pub fn requests(&self) -> Vec<MockRequest> {
        self.requests
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .clone()
    }

    pub fn count_path(&self, path: &str) -> usize {
        self.requests()
            .iter()
            .filter(|request| request.path == path)
            .count()
    }
}

impl Drop for MockServer {
    fn drop(&mut self) {
        self.task.abort();
    }
}

pub fn json_response(status: u16, value: Value) -> Response {
    let mut response = Response::new(Body::from(value.to_string()));
    *response.status_mut() = StatusCode::from_u16(status).expect("合法状态码");
    response.headers_mut().insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("application/json"),
    );
    response
}

pub fn text_response(status: u16, text: &str) -> Response {
    let mut response = Response::new(Body::from(text.to_string()));
    *response.status_mut() = StatusCode::from_u16(status).expect("合法状态码");
    response.headers_mut().insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("text/plain; charset=utf-8"),
    );
    response
}

pub fn bytes_response(status: u16, content_type: &str, bytes: Vec<u8>) -> Response {
    let mut response = Response::new(Body::from(bytes));
    *response.status_mut() = StatusCode::from_u16(status).expect("合法状态码");
    if let Ok(value) = HeaderValue::from_str(content_type) {
        response.headers_mut().insert(header::CONTENT_TYPE, value);
    }
    response
}

/// 简单单段 Range 响应（供 mock 媒体上游复用）。
pub fn range_response(data: &[u8], request: &MockRequest, content_type: &str) -> Response {
    let size = data.len() as u64;
    let Some(range) = request.header("range") else {
        let mut response = bytes_response(200, content_type, data.to_vec());
        response.headers_mut().insert(
            header::CONTENT_LENGTH,
            HeaderValue::from_str(&size.to_string()).unwrap(),
        );
        response.headers_mut().insert(
            header::ACCEPT_RANGES,
            HeaderValue::from_static("bytes"),
        );
        return response;
    };
    let spec = range.trim().strip_prefix("bytes=").unwrap_or("");
    let first = spec.split(',').next().unwrap_or("").trim();
    let (start, end) = if let Some(suffix) = first.strip_prefix('-') {
        let length = suffix.parse::<u64>().unwrap_or(0).min(size);
        (size - length, size - 1)
    } else {
        let (start_raw, end_raw) = first.split_once('-').unwrap_or((first, ""));
        let start = start_raw.trim().parse::<u64>().unwrap_or(0).min(size.saturating_sub(1));
        let end = end_raw
            .trim()
            .parse::<u64>()
            .map(|value| value.min(size.saturating_sub(1)))
            .unwrap_or(size.saturating_sub(1));
        (start, end)
    };
    let body = if start <= end && end < size {
        data[start as usize..=end as usize].to_vec()
    } else {
        Vec::new()
    };
    let length = body.len();
    let mut response = bytes_response(206, content_type, body);
    let headers = response.headers_mut();
    headers.insert(
        header::CONTENT_RANGE,
        HeaderValue::from_str(&format!("bytes {start}-{end}/{size}")).unwrap(),
    );
    headers.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&length.to_string()).unwrap(),
    );
    headers.insert(
        header::ACCEPT_RANGES,
        HeaderValue::from_static("bytes"),
    );
    response
}

/// 默认 nav 响应（含 wbi_img，供核心派生 WBI mixin key）。
pub fn nav_payload() -> Value {
    json!({
        "code": 0,
        "data": {
            "isLogin": true,
            "mid": 123456,
            "uname": "测试用户",
            "face": "http://i0.hdslb.com/face.jpg",
            "vipStatus": 0,
            "vip_label": {"text": ""},
            "level_info": {"current_level": 5},
            "wbi_img": {
                "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
            }
        }
    })
}

pub async fn wait_until<F>(timeout: Duration, mut condition: F) -> bool
where
    F: FnMut() -> bool,
{
    let deadline = tokio::time::Instant::now() + timeout;
    loop {
        if condition() {
            return true;
        }
        if tokio::time::Instant::now() >= deadline {
            return false;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

//! B 站 HTTP 客户端：请求头构造、WBI、媒体流解析、扫码/ Cookie 认证、
//! 搜索/推荐/收藏夹与章节时间轴拉取。

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

use crate::error::CoreError;
use crate::library::{default_priority_ups, Settings, Track};
use crate::util::{
    json_get, json_to_i64, json_truthy, md5_hex, python_quote, python_round_int,
};
use crate::wbi::{derive_mixin_key, sign_wbi_params, WbiKeyCache};

use super::{
    api_url, extract_batch_video_inputs, extract_collection_ref_local, is_pure_music_item,
    matches_search_query, normalize_bili_http_url, normalize_bili_media_url, parse_chapters,
    parse_duration_str, pick_audio_stream, qn_label, re_short_link, string_params, truthy_string,
    AudioStreamInfo, BiliVideoItem, ChapterTimeline, CollectionItemsPage, CollectionLinkKind,
    FavFolder, FavItemsPage, ParsedCollectionRef, ParsedVideoRef, QualityOption, RecommendResult,
    ResolveResult, ResolvedItem, ResolvedSeason, SearchResult, VideoStreamInfo,
};

/// B 站请求默认 User-Agent（与基线桌面 Chrome UA 一致）。
pub const BILI_USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
/// B 站请求默认 Referer。
pub const BILI_REFERER: &str = "https://www.bilibili.com/";
/// B 站请求默认 Origin。
pub const BILI_ORIGIN: &str = "https://www.bilibili.com";
/// B 站请求默认 Accept 头（模拟桌面浏览器 API 请求）。
pub const BILI_ACCEPT: &str = "application/json, text/plain, */*";
/// B 站请求默认 Accept-Language 头。
pub const BILI_ACCEPT_LANGUAGE: &str = "zh-CN,zh;q=0.9,en;q=0.8";

/// 流地址缓存有效期（秒）：40 分钟，进程内有效。
const STREAM_CACHE_TTL: Duration = Duration::from_secs(2400);
/// 流地址进程内缓存最大条目数（防长时间运行内存无界增长）。
const STREAM_CACHE_MAX_ENTRIES: usize = 256;
/// 多 UP 投稿聚合请求最大并发度。
const MAX_CONCURRENT_UP_REQUESTS: usize = 4;
/// SPI 真实 `buvid3`/`buvid4` 进程内缓存有效期（6 小时）。
const BUVID_CACHE_TTL: Duration = Duration::from_secs(6 * 3600);
/// SPI 获取失败后的回退冷却时间（避免每次请求重复打失败的 SPI 接口）。
const BUVID_FAIL_COOLDOWN: Duration = Duration::from_secs(60);
/// SPI 指纹拉取单次超时。
const SPI_REQUEST_TIMEOUT: Duration = Duration::from_secs(5);
/// 「为你推荐」单轮请求超时（缩短弱网阻塞窗口）。
const FOR_YOU_ROUND_TIMEOUT: Duration = Duration::from_secs(10);
/// 合集/收藏夹大规模翻页的防 `-412` 轻量退避间隔（仅非回环端点生效，不拖慢本地 Mock 测试）。
const COLLECTION_PAGE_DELAY: Duration = Duration::from_millis(120);

/// Web 空间投稿接口所需风控指纹默认值（对齐桌面浏览器 WebGL 基础参数）。
const DM_IMG_LIST_DEFAULT: &str = "[]";
const DM_IMG_STR_DEFAULT: &str = "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ";
const DM_COVER_IMG_STR_DEFAULT: &str = "QU5HTEUgKEdvb2dsZSwgVnVsa2FuIDEuMy4wIChTd2lmdFNoYWRlciBEZXZpY2UgKFN1Ynplcm8pICgweDAwMDBDMERFKSksIFN3aWZ0U2hhZGVyIGRyaXZlcg";
const DM_IMG_INTER_DEFAULT: &str = r#"{"ds":[],"wh":[0,0,0],"of":[0,0,0]}"#;
const SPACE_WEB_LOCATION: &str = "1550101";

/// 构造共享核心默认 `reqwest::Client`（纯 `rustls-tls`，含 10s 连接超时与 30s 读超时）。
pub fn build_default_http_client() -> Result<reqwest::Client, CoreError> {
    reqwest::Client::builder()
        .timeout(Duration::from_secs(30))
        .read_timeout(Duration::from_secs(30))
        .connect_timeout(Duration::from_secs(10))
        .redirect(reqwest::redirect::Policy::limited(10))
        .build()
        .map_err(|err| CoreError::upstream(format!("创建 HTTP 客户端失败：{err}")))
}

/// B 站接口基础地址（支持替换为本地回环桩做离线测试）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BiliEndpoints {
    /// API 主域（默认 `https://api.bilibili.com`）。
    pub api_base: String,
    /// Passport 登录域（默认 `https://passport.bilibili.com`）。
    pub passport_base: String,
}

impl Default for BiliEndpoints {
    fn default() -> Self {
        Self {
            api_base: "https://api.bilibili.com".to_string(),
            passport_base: "https://passport.bilibili.com".to_string(),
        }
    }
}

impl BiliEndpoints {
    /// 指定 API 与 Passport 基础地址。
    pub fn new(api_base: impl Into<String>, passport_base: impl Into<String>) -> Self {
        Self {
            api_base: api_base.into(),
            passport_base: passport_base.into(),
        }
    }
}

/// B 站请求头集合。
///
/// 调试输出仅展示 Cookie 是否存在，不打印 `SESSDATA` 或 `bili_jct`。
#[derive(Clone, PartialEq, Eq)]
pub struct BiliHeaders {
    /// User-Agent。
    pub user_agent: String,
    /// Referer。
    pub referer: String,
    /// Origin。
    pub origin: String,
    /// Cookie 头（可能包含凭据，禁止直接写入日志）。
    pub cookie: String,
}

impl BiliHeaders {
    /// 仅包含 UA/Referer/Origin 的基础请求头（不含 Cookie）。
    pub fn default_headers() -> Self {
        Self {
            user_agent: BILI_USER_AGENT.to_string(),
            referer: BILI_REFERER.to_string(),
            origin: BILI_ORIGIN.to_string(),
            cookie: String::new(),
        }
    }

    /// 覆盖 Referer，保留其他请求头与 Cookie。
    pub fn with_referer(mut self, referer: impl Into<String>) -> Self {
        self.referer = referer.into();
        self
    }

    /// 供调试或宿主代理使用的头键值对（包含 Cookie 时调用方须注意脱敏）。
    pub fn header_pairs(&self) -> Vec<(&'static str, &str)> {
        let mut pairs = vec![
            ("User-Agent", self.user_agent.as_str()),
            ("Referer", self.referer.as_str()),
            ("Origin", self.origin.as_str()),
            ("Accept", BILI_ACCEPT),
            ("Accept-Language", BILI_ACCEPT_LANGUAGE),
        ];
        if !self.cookie.is_empty() {
            pairs.push(("Cookie", self.cookie.as_str()));
        }
        pairs
    }
}

impl fmt::Debug for BiliHeaders {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("BiliHeaders")
            .field("user_agent", &self.user_agent)
            .field("referer", &self.referer)
            .field("origin", &self.origin)
            .field("cookie_present", &(!self.cookie.is_empty()))
            .finish()
    }
}

/// 剥离 Cookie 字段中的 `\r`、`\n` 及所有控制字符，防止请求头注入或 `HeaderValue` 构造失败。
fn sanitize_cookie_component(raw: &str) -> String {
    raw.chars()
        .filter(|ch| !ch.is_control())
        .collect::<String>()
        .trim()
        .to_string()
}

/// 按设置构造 B 站请求头（含 `buvid3`、`SESSDATA`、`bili_jct`、`DedeUserID` Cookie 拼接）。
///
/// 若 `buvid3` 为空则临时生成 `uuid4 + "infoc"`（不修改入参设置）；
/// 所有 Cookie 字段值均会剔除 CR/LF 与控制字符。
pub fn build_request_headers(settings: &Settings) -> BiliHeaders {
    build_request_headers_with_buvids(settings, None, None, None)
}

fn build_request_headers_with_buvids(
    settings: &Settings,
    spi_buvid3: Option<&str>,
    spi_buvid4: Option<&str>,
    fallback_buvid3: Option<&str>,
) -> BiliHeaders {
    let mut headers = BiliHeaders::default_headers();
    let mut cookies: Vec<String> = Vec::new();
    let buvid3 = spi_buvid3
        .map(sanitize_cookie_component)
        .filter(|v| !v.is_empty())
        .or_else(|| {
            let s = sanitize_cookie_component(&settings.buvid3);
            if s.is_empty() { None } else { Some(s) }
        })
        .or_else(|| {
            fallback_buvid3
                .map(sanitize_cookie_component)
                .filter(|v| !v.is_empty())
        })
        .unwrap_or_else(|| format!("{}infoc", uuid::Uuid::new_v4()));
    cookies.push(format!("buvid3={buvid3}"));

    if let Some(buvid4) = spi_buvid4
        .map(sanitize_cookie_component)
        .filter(|v| !v.is_empty())
    {
        cookies.push(format!("buvid4={buvid4}"));
    }

    let sessdata = sanitize_cookie_component(&settings.sessdata);
    if !sessdata.is_empty() {
        if sessdata.contains('=') {
            cookies.push(sessdata);
        } else {
            cookies.push(format!("SESSDATA={sessdata}"));
        }
    }
    let bili_jct = sanitize_cookie_component(&settings.bili_jct);
    if !bili_jct.is_empty() {
        cookies.push(format!("bili_jct={bili_jct}"));
    }
    let dede_user_id = sanitize_cookie_component(&settings.dede_user_id);
    if !dede_user_id.is_empty() {
        cookies.push(format!("DedeUserID={dede_user_id}"));
    }
    headers.cookie = cookies.join("; ");
    headers
}

/// 扫码登录创建响应（与基线 `/api/auth/qr/create` JSON 字段一致）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QrLoginResponse {
    /// 登录轮询密钥。
    #[serde(rename = "qrcodeKey")]
    pub qrcode_key: String,
    /// 二维码内容 URL。
    pub url: String,
    /// 二维码 SVG 标记文本（直接可插入 `innerHTML`）。
    pub svg: String,
}

impl QrLoginResponse {
    /// 生成 SVG data URL（供需要 `<img src>` 的宿主使用）。
    pub fn svg_data_url(&self) -> String {
        format!(
            "data:image/svg+xml;charset=utf-8,{}",
            python_quote(&self.svg)
        )
    }
}

/// 扫码登录轮询结果。
///
/// 调试输出脱敏 `sessdata` 与 `bili_jct`。
#[derive(Clone, PartialEq, Eq)]
pub struct QrLoginPoll {
    /// 状态：`waiting` / `scanned` / `expired` / `error` / `success`。
    pub status: String,
    /// 面向用户的中文提示。
    pub message: String,
    /// 登录成功时提取的 SESSDATA（仅内部使用，不序列化输出）。
    pub sessdata: Option<String>,
    /// 登录成功时提取的 bili_jct。
    pub bili_jct: Option<String>,
    /// 登录成功时提取的 DedeUserID。
    pub dede_user_id: Option<String>,
}

impl fmt::Debug for QrLoginPoll {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("QrLoginPoll")
            .field("status", &self.status)
            .field("message", &self.message)
            .field("sessdata_present", &self.sessdata.is_some())
            .field("bili_jct_present", &self.bili_jct.is_some())
            .field("dede_user_id_present", &self.dede_user_id.is_some())
            .finish()
    }
}

impl QrLoginPoll {
    fn simple(status: &str, message: &str) -> Self {
        Self {
            status: status.to_string(),
            message: message.to_string(),
            sessdata: None,
            bili_jct: None,
            dede_user_id: None,
        }
    }

    /// 是否登录成功。
    pub fn is_success(&self) -> bool {
        self.status == "success"
    }

    /// 将成功结果原子写入设置（不落盘；调用方负责保存并清理流地址缓存）。
    ///
    /// 始终替换全部 3 个凭据字段，新会话缺席 `bili_jct`/`dede_user_id` 时显式清空旧值。
    pub fn apply_to_settings(&self, settings: &mut Settings) -> bool {
        if !self.is_success() {
            return false;
        }
        settings.sessdata = self
            .sessdata
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        settings.bili_jct = self
            .bili_jct
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        settings.dede_user_id = self
            .dede_user_id
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        true
    }

    /// 构造 `/api/auth/qr/poll` 响应体；成功时附带 `user` 字段。
    pub fn to_api_value(&self, user: Option<Value>) -> Value {
        let mut map = serde_json::Map::new();
        map.insert("status".to_string(), Value::String(self.status.clone()));
        map.insert("message".to_string(), Value::String(self.message.clone()));
        if self.is_success() {
            map.insert("user".to_string(), user.unwrap_or(Value::Null));
        }
        Value::Object(map)
    }
}

/// 登录用户画像（字段与基线 `user` 对象一致）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BiliUserProfile {
    /// 用户 mid。
    pub mid: Value,
    /// 用户名。
    pub uname: String,
    /// 头像地址。
    pub face: String,
    /// 大会员状态。
    #[serde(rename = "vipStatus")]
    pub vip_status: i64,
    /// 大会员标签文本。
    #[serde(rename = "vipLabel")]
    pub vip_label: String,
    /// 当前等级。
    pub level: i64,
}

impl BiliUserProfile {
    /// 转换为 JSON 对象。
    pub fn to_value(&self) -> Value {
        serde_json::to_value(self).unwrap_or(Value::Null)
    }
}

/// Cookie 校验成功结果（包含提取出的登录字段与用户画像）。
#[derive(Clone, PartialEq)]
pub struct BiliCookieLogin {
    /// 校验使用的 SESSDATA。
    pub sessdata: String,
    /// 提取到的 bili_jct。
    pub bili_jct: Option<String>,
    /// 提取到的 DedeUserID。
    pub dede_user_id: Option<String>,
    /// 用户画像。
    pub profile: BiliUserProfile,
}

impl fmt::Debug for BiliCookieLogin {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("BiliCookieLogin")
            .field("sessdata", &"<redacted>")
            .field("bili_jct", &self.bili_jct.as_ref().map(|_| "<redacted>"))
            .field("dede_user_id_present", &self.dede_user_id.is_some())
            .field("profile", &self.profile)
            .finish()
    }
}

impl BiliCookieLogin {
    /// 将登录结果原子写入设置（不落盘；调用方负责保存并清理流地址缓存）。
    ///
    /// 始终替换全部 3 个凭据字段，新会话缺席 `bili_jct` 时显式清空旧值。
    pub fn apply_to_settings(&self, settings: &mut Settings) {
        settings.sessdata = self.sessdata.trim().to_string();
        settings.bili_jct = self
            .bili_jct
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        settings.dede_user_id = self
            .dede_user_id
            .as_deref()
            .map(str::trim)
            .filter(|v| !v.is_empty())
            .map(str::to_string)
            .or_else(|| value_to_uid(&self.profile.mid))
            .unwrap_or_default();
        settings.user = Some(self.profile.to_value());
    }

    /// 构造 `/api/auth/cookie` 成功响应。
    pub fn to_api_value(&self) -> Value {
        json!({
            "status": "success",
            "message": "登录成功",
            "user": self.profile.to_value(),
        })
    }
}

/// 清空登录态相关设置字段（不落盘）。
pub fn clear_login_settings(settings: &mut Settings) {
    settings.sessdata.clear();
    settings.bili_jct.clear();
    settings.dede_user_id.clear();
    settings.user = None;
}

/// 使用 `qrcode` crate 将文本渲染为 SVG 标记文本。
pub fn render_qr_svg(data: &str) -> Result<String, CoreError> {
    use qrcode::render::svg;
    use qrcode::{EcLevel, QrCode};
    let code = QrCode::with_error_correction_level(data.as_bytes(), EcLevel::M)
        .map_err(|err| CoreError::parse(format!("生成登录二维码失败：{err}")))?;
    Ok(code.render::<svg::Color>().quiet_zone(true).build())
}

enum CachedStreamValue {
    Audio(AudioStreamInfo),
    Video(VideoStreamInfo),
}

struct CachedStreamEntry {
    value: CachedStreamValue,
    fetched_at: Instant,
}

struct CachedBuvid {
    buvid3: String,
    buvid4: Option<String>,
    fetched_at: Instant,
    is_real: bool,
}

/// B 站 SPI 真实设备指纹（`buvid3` / `buvid4`）进程内共享缓存（`BW-015`）。
///
/// 由 `BiliClient`、`LyricsService` 与音视频拉流头共同复用，仅进程内有效、不落盘；
/// 调试输出脱敏，不打印指纹明文。
pub struct BuvidCache {
    inner: std::sync::Mutex<Option<CachedBuvid>>,
    refresh_lock: tokio::sync::Mutex<()>,
}

impl Default for BuvidCache {
    fn default() -> Self {
        Self::new()
    }
}

impl fmt::Debug for BuvidCache {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let valid = self.get_valid().is_some();
        f.debug_struct("BuvidCache")
            .field("valid", &valid)
            .finish()
    }
}

impl BuvidCache {
    /// 创建空的 SPI 设备指纹缓存。
    pub fn new() -> Self {
        Self {
            inner: std::sync::Mutex::new(None),
            refresh_lock: tokio::sync::Mutex::new(()),
        }
    }

    /// 读取仍在有效期内的指纹三元组 `(spi_buvid3, spi_buvid4, fallback_buvid3)`。
    pub fn get_valid(&self) -> Option<(Option<String>, Option<String>, Option<String>)> {
        let guard = match self.inner.lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        let entry = guard.as_ref()?;
        let ttl = if entry.is_real {
            BUVID_CACHE_TTL
        } else {
            BUVID_FAIL_COOLDOWN
        };
        if entry.fetched_at.elapsed() >= ttl {
            return None;
        }
        if entry.is_real {
            Some((Some(entry.buvid3.clone()), entry.buvid4.clone(), None))
        } else {
            Some((None, None, Some(entry.buvid3.clone())))
        }
    }

    fn store(&self, entry: CachedBuvid) {
        let mut guard = match self.inner.lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        *guard = Some(entry);
    }

    /// 懒加载并单飞缓存 B 站 `/x/frontend/finger/spi` 颁发的真实 `buvid3`/`buvid4`。
    pub async fn resolve_or_fetch(
        &self,
        http: &reqwest::Client,
        api_base: &str,
    ) -> (Option<String>, Option<String>, Option<String>) {
        if let Some(cached) = self.get_valid() {
            return cached;
        }
        let _guard = self.refresh_lock.lock().await;
        if let Some(cached) = self.get_valid() {
            return cached;
        }
        let url = api_url(api_base, "/x/frontend/finger/spi");
        let base_headers = BiliHeaders::default_headers();
        let fetched = async {
            let mut request = http
                .get(&url)
                .header(reqwest::header::USER_AGENT, &base_headers.user_agent)
                .header(reqwest::header::REFERER, &base_headers.referer)
                .header(reqwest::header::ORIGIN, &base_headers.origin)
                .header(reqwest::header::ACCEPT, BILI_ACCEPT)
                .header(reqwest::header::ACCEPT_LANGUAGE, BILI_ACCEPT_LANGUAGE)
                .timeout(SPI_REQUEST_TIMEOUT);
            if !base_headers.cookie.is_empty() {
                request = request.header(reqwest::header::COOKIE, &base_headers.cookie);
            }
            let response = request.send().await.ok()?;
            if !response.status().is_success() {
                return None;
            }
            let payload: Value = response.json().await.ok()?;
            if payload.get("code").map(|v| json_to_i64(Some(v))) != Some(0) {
                return None;
            }
            let data = payload.get("data")?;
            let b3 = data
                .get("b_3")
                .and_then(Value::as_str)
                .map(sanitize_cookie_component)
                .filter(|v| !v.is_empty())?;
            let b4 = data
                .get("b_4")
                .and_then(Value::as_str)
                .map(sanitize_cookie_component)
                .filter(|v| !v.is_empty());
            Some((b3, b4))
        }
        .await;

        if let Some((b3, b4)) = fetched {
            self.store(CachedBuvid {
                buvid3: b3.clone(),
                buvid4: b4.clone(),
                fetched_at: Instant::now(),
                is_real: true,
            });
            (Some(b3), b4, None)
        } else {
            let synthetic = format!("{}infoc", uuid::Uuid::new_v4());
            self.store(CachedBuvid {
                buvid3: synthetic.clone(),
                buvid4: None,
                fetched_at: Instant::now(),
                is_real: false,
            });
            (None, None, Some(synthetic))
        }
    }

    /// 构造带共享 SPI `buvid3`/`buvid4` 的 B 站请求头（缺失时自动单飞拉取 SPI）。
    pub async fn request_headers(
        &self,
        http: &reqwest::Client,
        api_base: &str,
        settings: &Settings,
    ) -> BiliHeaders {
        let (spi_b3, spi_b4, fallback_b3) = self.resolve_or_fetch(http, api_base).await;
        build_request_headers_with_buvids(
            settings,
            spi_b3.as_deref(),
            spi_b4.as_deref(),
            fallback_b3.as_deref(),
        )
    }

    /// 同步构造请求头：仅使用当前已缓存的 SPI 指纹（未命中时回退 `settings.buvid3`）。
    pub fn request_headers_cached(&self, settings: &Settings) -> BiliHeaders {
        if let Some((spi_b3, spi_b4, fallback_b3)) = self.get_valid() {
            build_request_headers_with_buvids(
                settings,
                spi_b3.as_deref(),
                spi_b4.as_deref(),
                fallback_b3.as_deref(),
            )
        } else {
            build_request_headers(settings)
        }
    }
}

/// UP 主空间投稿检索参数（`BW-092`）。
#[derive(Debug, Clone)]
pub struct SpaceVideosQuery<'a> {
    /// UP 主 mid。
    pub mid: i64,
    /// 可选搜索关键词。
    pub keyword: &'a str,
    /// 页码。
    pub page: i64,
    /// 排序方式（`click` / `pubdate`）。
    pub order: &'a str,
    /// 每页条数。
    pub page_size: i64,
    /// 是否来自优先聚合 UP。
    pub is_priority: bool,
}

struct UpBatchOutcome {
    batches: Vec<Vec<BiliVideoItem>>,
    succeeded: usize,
    first_error: Option<CoreError>,
}

/// B 站协议客户端。
///
/// 内部 `stream_url_cache`、`wbi_cache` 与 `buvid_cache` **仅进程内有效**，不落盘、不跨进程共享；
/// `Clone` 为轻量共享句柄（共用连接池、WBI 密钥缓存、SPI 设备指纹缓存与流缓存）；
/// 调试输出不包含任何 Cookie 或凭据明文。
#[derive(Clone)]
pub struct BiliClient {
    http: reqwest::Client,
    endpoints: BiliEndpoints,
    wbi_cache: Arc<WbiKeyCache>,
    stream_url_cache: Arc<std::sync::Mutex<HashMap<String, CachedStreamEntry>>>,
    buvid_cache: Arc<BuvidCache>,
}

impl fmt::Debug for BiliClient {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let cache_entries = self
            .stream_url_cache
            .lock()
            .map(|guard| guard.len())
            .unwrap_or(0);
        f.debug_struct("BiliClient")
            .field("endpoints", &self.endpoints)
            .field("wbi_cache", &self.wbi_cache)
            .field("stream_cache_entries", &cache_entries)
            .finish()
    }
}

impl BiliClient {
    /// 使用默认官方地址创建客户端。
    pub fn new() -> Result<Self, CoreError> {
        Self::with_endpoints(BiliEndpoints::default())
    }

    /// 使用自定义端点创建客户端（离线测试指向本地回环桩）。
    pub fn with_endpoints(endpoints: BiliEndpoints) -> Result<Self, CoreError> {
        let http = build_default_http_client()?;
        Ok(Self::from_client(http, endpoints))
    }

    /// 使用既有 `reqwest::Client` 与端点创建客户端。
    pub fn from_client(http: reqwest::Client, endpoints: BiliEndpoints) -> Self {
        Self::from_shared(http, endpoints, Arc::new(WbiKeyCache::new()))
    }

    /// 使用共享的 `reqwest::Client` 与 `Arc<WbiKeyCache>` 创建客户端（便于与 `LyricsService` 共享连接池与 WBI 缓存）。
    pub fn from_shared(
        http: reqwest::Client,
        endpoints: BiliEndpoints,
        wbi_cache: Arc<WbiKeyCache>,
    ) -> Self {
        Self::from_shared_with_buvid(http, endpoints, wbi_cache, Arc::new(BuvidCache::new()))
    }

    /// 使用共享的 `reqwest::Client`、`Arc<WbiKeyCache>` 与 `Arc<BuvidCache>` 创建客户端（`BW-015`）。
    pub fn from_shared_with_buvid(
        http: reqwest::Client,
        endpoints: BiliEndpoints,
        wbi_cache: Arc<WbiKeyCache>,
        buvid_cache: Arc<BuvidCache>,
    ) -> Self {
        Self {
            http,
            endpoints,
            wbi_cache,
            stream_url_cache: Arc::new(std::sync::Mutex::new(HashMap::new())),
            buvid_cache,
        }
    }

    /// 底层 HTTP 客户端，供服务层执行流式 Range 代理、封面代理或共享给 `LyricsService`。
    pub fn http_client(&self) -> &reqwest::Client {
        &self.http
    }

    /// 当前端点配置。
    pub fn endpoints(&self) -> &BiliEndpoints {
        &self.endpoints
    }

    /// 当前 WBI 密钥缓存引用。
    pub fn wbi_cache(&self) -> &WbiKeyCache {
        &self.wbi_cache
    }

    /// 获取可共享的 `Arc<WbiKeyCache>` 句柄（便于注入 `LyricsService::from_shared`）。
    pub fn shared_wbi_cache(&self) -> Arc<WbiKeyCache> {
        Arc::clone(&self.wbi_cache)
    }

    /// 获取可共享的 `Arc<BuvidCache>` 句柄（便于注入 `LyricsService` 与桌面/移动端拉流头，`BW-015`）。
    pub fn shared_buvid_cache(&self) -> Arc<BuvidCache> {
        Arc::clone(&self.buvid_cache)
    }

    /// 异步构造携带共享 SPI `buvid3`/`buvid4` 的 B 站请求头（供 `biliwave-server` 与 `biliwave-ffi` 拉流复用，`BW-015`）。
    pub async fn request_headers_for(&self, settings: &Settings) -> BiliHeaders {
        self.request_headers(settings).await
    }

    /// 同步构造携带当前已缓存 SPI 指纹的 B 站请求头（不触发网络请求）。
    pub fn request_headers_cached(&self, settings: &Settings) -> BiliHeaders {
        self.buvid_cache.request_headers_cached(settings)
    }

    /// 清空流地址进程内缓存（登录、登出或 Cookie 变化后调用）。
    pub fn clear_stream_url_cache(&self) {
        if let Ok(mut guard) = self.stream_url_cache.lock() {
            guard.clear();
        }
    }

    /// 清空与登录态相关的全部进程内缓存（流地址缓存 + WBI 密钥缓存）。
    pub fn clear_auth_caches(&self) {
        self.clear_stream_url_cache();
        self.wbi_cache.clear();
    }

    /// 按精确缓存键失效流地址缓存条目。
    pub fn invalidate_stream_cache_key(&self, key: &str) {
        if let Ok(mut guard) = self.stream_url_cache.lock() {
            guard.remove(key);
        }
    }

    /// 失效指定 `(bvid, cid)` 对应的全部音视频流地址缓存（代理遇 CDN 403/410 时调用）。
    pub fn invalidate_stream_cache(&self, bvid: &str, cid: i64) {
        let audio_prefix = format!("{bvid}_{cid}_");
        let video_prefix = format!("vid_{bvid}_{cid}_");
        if let Ok(mut guard) = self.stream_url_cache.lock() {
            guard.retain(|key, _| !key.starts_with(&audio_prefix) && !key.starts_with(&video_prefix));
        }
    }

    fn apply_headers(
        &self,
        request: reqwest::RequestBuilder,
        headers: &BiliHeaders,
    ) -> reqwest::RequestBuilder {
        let mut request = request
            .header(reqwest::header::USER_AGENT, &headers.user_agent)
            .header(reqwest::header::REFERER, &headers.referer)
            .header(reqwest::header::ORIGIN, &headers.origin)
            .header(reqwest::header::ACCEPT, BILI_ACCEPT)
            .header(reqwest::header::ACCEPT_LANGUAGE, BILI_ACCEPT_LANGUAGE);
        if !headers.cookie.is_empty() {
            request = request.header(reqwest::header::COOKIE, &headers.cookie);
        }
        request
    }

    /// 构造带真实 SPI `buvid3`/`buvid4`（失败时回退）与控制字符清理的 B 站请求头。
    async fn request_headers(&self, settings: &Settings) -> BiliHeaders {
        self.buvid_cache
            .request_headers(&self.http, &self.endpoints.api_base, settings)
            .await
    }

    async fn get_json(
        &self,
        url: &str,
        headers: &BiliHeaders,
        timeout: Option<Duration>,
    ) -> Result<Value, CoreError> {
        let mut attempt = 0u8;
        loop {
            let mut request = self.apply_headers(self.http.get(url), headers);
            if let Some(timeout) = timeout {
                request = request.timeout(timeout);
            }
            let response = request
                .send()
                .await
                .map_err(|err| format_reqwest_error("HTTP 请求失败", &err))?;
            let status = response.status();
            if status.as_u16() == 412 || status.as_u16() == 429 {
                return Err(CoreError::upstream(format!(
                    "上游触发限流或风控拦截 (HTTP {})",
                    status.as_u16()
                )));
            }
            if status.is_server_error() && attempt == 0 {
                attempt += 1;
                tokio::time::sleep(Duration::from_millis(150)).await;
                continue;
            }
            if !status.is_success() {
                return Err(CoreError::upstream(format!(
                    "上游返回异常状态 (HTTP {})",
                    status.as_u16()
                )));
            }
            return response
                .json::<Value>()
                .await
                .map_err(|err| CoreError::upstream(format!("响应 JSON 解析失败：{err}")));
        }
    }

    fn get_cached_audio(&self, key: &str) -> Option<AudioStreamInfo> {
        let guard = match self.stream_url_cache.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        let entry = guard.get(key)?;
        if entry.fetched_at.elapsed() >= STREAM_CACHE_TTL {
            return None;
        }
        match &entry.value {
            CachedStreamValue::Audio(info) => {
                if info.expires_at_epoch_sec > 0 {
                    let now_sec = now_epoch_sec();
                    if now_sec >= info.expires_at_epoch_sec.saturating_sub(60) {
                        return None;
                    }
                }
                Some(info.clone())
            }
            CachedStreamValue::Video(_) => None,
        }
    }

    fn get_cached_video(&self, key: &str) -> Option<VideoStreamInfo> {
        let guard = self.stream_url_cache.lock().ok()?;
        let entry = guard.get(key)?;
        if entry.fetched_at.elapsed() >= STREAM_CACHE_TTL {
            return None;
        }
        match &entry.value {
            CachedStreamValue::Video(info) => Some(info.clone()),
            CachedStreamValue::Audio(_) => None,
        }
    }

    fn put_cached_stream(&self, key: String, value: CachedStreamValue) {
        let mut guard = match self.stream_url_cache.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        if guard.len() >= STREAM_CACHE_MAX_ENTRIES && !guard.contains_key(&key) {
            guard.retain(|_, entry| entry.fetched_at.elapsed() < STREAM_CACHE_TTL);
            while guard.len() >= STREAM_CACHE_MAX_ENTRIES {
                let oldest_key = guard
                    .iter()
                    .min_by_key(|(_, entry)| entry.fetched_at)
                    .map(|(k, _)| k.clone());
                match oldest_key {
                    Some(k) => {
                        guard.remove(&k);
                    }
                    None => break,
                }
            }
        }
        guard.insert(
            key,
            CachedStreamEntry {
                value,
                fetched_at: Instant::now(),
            },
        );
    }

    /// 拉取并缓存 WBI mixin key（TTL 1800 秒，仅进程内有效；并发 miss 单飞去重）。
    pub async fn get_wbi_mixin_key(&self, settings: &Settings) -> Result<String, CoreError> {
        let url = api_url(&self.endpoints.api_base, "/x/web-interface/nav");
        let headers = self.request_headers(settings).await;
        self.wbi_cache
            .get_or_refresh(|| async {
                let payload = self.get_json(&url, &headers, None).await?;
                let img_url = json_get(&payload, &["data", "wbi_img", "img_url"])
                    .and_then(Value::as_str)
                    .ok_or_else(|| CoreError::parse("nav 响应缺少 wbi_img.img_url".to_string()))?;
                let sub_url = json_get(&payload, &["data", "wbi_img", "sub_url"])
                    .and_then(Value::as_str)
                    .ok_or_else(|| CoreError::parse("nav 响应缺少 wbi_img.sub_url".to_string()))?;
                derive_mixin_key(img_url, sub_url)
            })
            .await
    }

    /// 执行 WBI 签名 GET 请求：遇 `-352` 或缓存命中下的 `-403`/`-400` 时单飞刷新密钥并重签 1 次。
    async fn get_wbi_json(
        &self,
        api_path: &str,
        params: &[(String, String)],
        headers: &BiliHeaders,
        settings: &Settings,
    ) -> Result<Value, CoreError> {
        let had_cached_wbi = self.wbi_cache.has_valid_key();
        let mut retried = false;
        loop {
            let mixin_key = self.get_wbi_mixin_key(settings).await?;
            let query = sign_wbi_params(params, &mixin_key);
            let url = format!("{}?{query}", api_url(&self.endpoints.api_base, api_path));
            let payload = self.get_json(&url, headers, None).await?;
            let code = payload.get("code").map(|value| json_to_i64(Some(value)));
            let should_resign = !retried
                && (code == Some(-352)
                    || (had_cached_wbi && matches!(code, Some(-403) | Some(-400))));
            if should_resign {
                self.wbi_cache.clear_if_matches(&mixin_key);
                retried = true;
                continue;
            }
            return Ok(payload);
        }
    }

    /// 安全展开 `b23.tv`/`b22.top` 短链：最多跟随 3 跳白名单重定向（防 SSRF），保留原始 `?p=`，
    /// 并在已命中 BV/av/合集目标时立即停止不拉取目标 HTML 页面（`BW-052`）。
    async fn expand_short_link(&self, short_url: &str) -> Option<String> {
        let no_redirect = no_redirect_http_client()?;
        let allow_loopback = api_base_is_loopback(&self.endpoints.api_base);
        let original_page = super::extract_bvid_and_page_local(short_url).page;
        let mut current = short_url.trim().to_string();

        for _ in 0..3 {
            let parsed_cur = url::Url::parse(&current).ok()?;
            if !is_allowed_short_link_url(&parsed_cur, allow_loopback) {
                return None;
            }
            let request =
                self.apply_headers(no_redirect.get(&current), &BiliHeaders::default_headers());
            let response = request.send().await.ok()?;
            if !response.status().is_redirection() {
                current = response.url().to_string();
                break;
            }
            let Some(loc) = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .map(str::trim)
                .filter(|v| !v.is_empty())
            else {
                break;
            };
            let next_url = parsed_cur.join(loc).ok()?;
            if !is_allowed_short_link_url(&next_url, allow_loopback) {
                return None;
            }
            current = next_url.to_string();
            let local = super::extract_bvid_and_page_local(&current);
            if local.bvid.is_some()
                || local.aid.is_some()
                || extract_collection_ref_local(&current).is_some()
            {
                break;
            }
        }

        Some(preserve_page_param(current, original_page))
    }

    /// 解析 B 站链接/av 号/泛 URL（优先提取原文已有 BV/av，必要时自动展开 `b23.tv` / `b22.top` 短链并保留 `?p=`）。
    pub async fn extract_bvid_and_page(&self, raw: &str) -> ParsedVideoRef {
        let text = raw.trim();
        let initial = super::extract_bvid_and_page_local(text);
        if initial.bvid.is_some() || initial.aid.is_some() {
            return initial;
        }
        if let Some(short_match) = re_short_link().find(text) {
            let short = short_match.as_str().to_string();
            let raw_page = initial.page;
            if let Some(expanded) = self.expand_short_link(&short).await {
                let mut parsed = super::extract_bvid_and_page_local(&expanded);
                if parsed.page.is_none() {
                    parsed.page = raw_page;
                }
                return parsed;
            }
        }
        initial
    }

    /// 识别 B 站合集 / 收藏夹 / 系列链接（支持先展开单条 `b23.tv` / `b22.top` 短链）。
    pub async fn extract_collection_ref(&self, raw: &str) -> Option<ParsedCollectionRef> {
        // 若包含多条视频输入，不按单个合集短链处理。
        if extract_batch_video_inputs(raw).len() >= 2 {
            return None;
        }
        let mut text = raw.trim().to_string();
        if let Some(short_match) = re_short_link().find(&text) {
            let short = short_match.as_str().to_string();
            if let Some(expanded) = self.expand_short_link(&short).await {
                text = expanded;
            }
        }
        extract_collection_ref_local(&text)
    }

    /// 解析视频基础信息与分 P 列表（对齐 `/api/resolve`）。
    pub async fn resolve_view(
        &self,
        bvid: Option<&str>,
        aid: Option<i64>,
        settings: &Settings,
    ) -> Result<ResolveResult, CoreError> {
        let url = match bvid.filter(|value| !value.is_empty()) {
            Some(bvid) => format!(
                "{}?bvid={}",
                api_url(&self.endpoints.api_base, "/x/web-interface/view"),
                python_quote(bvid)
            ),
            None => format!(
                "{}?aid={}",
                api_url(&self.endpoints.api_base, "/x/web-interface/view"),
                aid.unwrap_or(0)
            ),
        };
        let headers = self.request_headers(settings).await;
        let payload = self.get_json(&url, &headers, None).await?;
        check_bili_api_code(&payload, "无法获取 B 站视频信息")?;
        let data = payload
            .get("data")
            .filter(|value| value.is_object())
            .ok_or_else(|| CoreError::parse("B 站视频信息缺少 data".to_string()))?;

        let pic = normalize_bili_media_url(
            data.get("pic")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim(),
        );
        let pages = data
            .get("pages")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let owner_name = truthy_string(
            data.get("owner").and_then(|owner| owner.get("name")),
            "Bilibili UP",
        );
        let main_title = match data.get("title") {
            Some(title) if json_truthy(title) => crate::util::json_to_string(Some(title)),
            _ => crate::util::json_to_string(data.get("bvid")),
        };
        let resolved_bvid = data
            .get("bvid")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();

        let mut items = Vec::new();
        if pages.len() <= 1 {
            let first_page = pages.first();
            let cid = match first_page {
                Some(page) => json_to_i64(page.get("cid")),
                None => json_to_i64(data.get("cid")),
            };
            let duration = match first_page {
                Some(page) => json_to_i64(page.get("duration")),
                None => json_to_i64(data.get("duration")),
            };
            items.push(ResolvedItem {
                source: "bilibili".to_string(),
                bvid: resolved_bvid.clone(),
                cid,
                page: 1,
                title: main_title.clone(),
                artist: owner_name.clone(),
                album: None,
                cover: pic.clone(),
                duration,
                source_url: format!("https://www.bilibili.com/video/{resolved_bvid}"),
                collection_id: None,
                collection_title: None,
            });
        } else {
            for page in &pages {
                let page_number = page
                    .get("page")
                    .map(|value| json_to_i64(Some(value)))
                    .unwrap_or(1);
                let part_name = page
                    .get("part")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim();
                let title = if !part_name.is_empty() {
                    part_name.to_string()
                } else {
                    format!("{main_title} (P{page_number})")
                };
                items.push(ResolvedItem {
                    source: "bilibili".to_string(),
                    bvid: resolved_bvid.clone(),
                    cid: json_to_i64(page.get("cid")),
                    page: page_number,
                    title,
                    artist: owner_name.clone(),
                    album: Some(main_title.clone()),
                    cover: pic.clone(),
                    duration: json_to_i64(page.get("duration")),
                    source_url: format!(
                        "https://www.bilibili.com/video/{resolved_bvid}?p={page_number}"
                    ),
                    collection_id: None,
                    collection_title: None,
                });
            }
        }
        let season = data
            .get("ugc_season")
            .and_then(|val| parse_ugc_season(val, &owner_name, &pic));
        Ok(ResolveResult {
            title: main_title,
            artist: owner_name,
            cover: pic,
            is_multi_part: items.len() > 1,
            items,
            collection_id: None,
            collection_kind: None,
            season,
            truncated: false,
        })
    }

    /// 确保获得有效的视频分 P `cid`（`cid > 0`）。
    ///
    /// 当调用方传入 `cid <= 0`（如搜索/推荐/收藏夹条目或历史存量脏数据）时，
    /// 自动调用 [`Self::resolve_view`] 解析分 P 列表，优先按 `page` 匹配，找不到时回退首个有效项；
    /// 若仍无法获取有效 `cid` 则返回 [`CoreError::InvalidArgument`]。
    pub async fn ensure_cid(
        &self,
        bvid: &str,
        cid: i64,
        page: i64,
        settings: &Settings,
    ) -> Result<i64, CoreError> {
        if cid > 0 {
            return Ok(cid);
        }
        let trimmed = bvid.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidArgument(
                "无法解析视频分 P 信息 (cid)".to_string(),
            ));
        }
        let view = self.resolve_view(Some(trimmed), None, settings).await?;
        let matched = if page > 0 {
            view.items
                .iter()
                .find(|item| item.page == page && item.cid > 0)
                .or_else(|| view.items.iter().find(|item| item.cid > 0))
        } else {
            view.items.iter().find(|item| item.cid > 0)
        };
        match matched {
            Some(item) if item.cid > 0 => Ok(item.cid),
            _ => Err(CoreError::InvalidArgument(
                "无法解析视频分 P 信息 (cid)".to_string(),
            )),
        }
    }

    /// 请求 `/x/player/wbi/playurl`，遇 `-352` 或缓存 WBI 过期触发 `-400`/`-403` 时清缓存重签 1 次。
    async fn fetch_playurl_payload(
        &self,
        bvid: &str,
        cid: i64,
        req_qn: i64,
        settings: &Settings,
        fallback_error: &str,
    ) -> Result<Value, CoreError> {
        let params = string_params(&[
            ("bvid", bvid.to_string()),
            ("cid", cid.to_string()),
            ("qn", req_qn.to_string()),
            ("fnval", "4048".to_string()),
            ("fnver", "0".to_string()),
            ("fourk", "1".to_string()),
        ]);
        let headers = self.request_headers(settings).await;
        let payload = self
            .get_wbi_json("/x/player/wbi/playurl", &params, &headers, settings)
            .await?;
        check_bili_api_code(&payload, fallback_error)?;
        Ok(payload)
    }

    /// 解析音频流，支持 Hi-Res FLAC / AAC / Dolby 与 `durl` 回退。
    pub async fn resolve_audio_url(
        &self,
        bvid: &str,
        cid: i64,
        target_qn: i64,
        enable_hires: bool,
        settings: &Settings,
    ) -> Result<AudioStreamInfo, CoreError> {
        self.resolve_audio_url_fresh(bvid, cid, target_qn, enable_hires, settings, false)
            .await
    }

    /// 解析音频流并支持 `force_refresh` 绕过进程内流地址缓存（CDN 403/过期强刷场景）。
    pub async fn resolve_audio_url_fresh(
        &self,
        bvid: &str,
        cid: i64,
        target_qn: i64,
        enable_hires: bool,
        settings: &Settings,
        force_refresh: bool,
    ) -> Result<AudioStreamInfo, CoreError> {
        let cid = self.ensure_cid(bvid, cid, 1, settings).await?;
        let sessdata = settings.sessdata.trim();
        let req_qn = if target_qn > 0 { target_qn } else { 127 };
        let sess_hash = &md5_hex(sessdata.as_bytes())[..6];
        let cache_key = format!(
            "{bvid}_{cid}_{req_qn}_{}_{sess_hash}",
            i64::from(enable_hires)
        );
        if !force_refresh {
            if let Some(info) = self.get_cached_audio(&cache_key) {
                return Ok(info);
            }
        }

        let payload = self
            .fetch_playurl_payload(bvid, cid, req_qn, settings, "无法解析音频流")
            .await?;

        let data_obj = payload.get("data").cloned().unwrap_or(Value::Null);
        let is_preview = detect_playurl_is_preview(&data_obj);
        let timelength_ms = data_obj
            .get("timelength")
            .map(|value| json_to_i64(Some(value)))
            .filter(|ms| *ms > 0);
        let dash = data_obj.get("dash").cloned().unwrap_or(Value::Null);
        let mut audios: Vec<Value> = dash
            .get("audio")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let flac_audio = json_get(&dash, &["flac", "audio"])
            .filter(|value| json_truthy(value))
            .cloned();
        let has_flac = flac_audio.is_some();
        let dolby_audios: Vec<Value> = json_get(&dash, &["dolby", "audio"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();

        if enable_hires && (target_qn == 0 || target_qn >= 112) {
            if let Some(flac) = &flac_audio {
                audios.insert(0, flac.clone());
            }
            if !dolby_audios.is_empty() {
                audios.extend(dolby_audios);
            }
        }

        let accept_q = accept_quality_values(&data_obj);
        let qualities = build_qualities(&data_obj, &accept_q);
        let active_qn = active_qn(&data_obj, &accept_q);
        let now_sec = now_epoch_sec();

        // 非 DASH 响应回退到 `data.durl` 直链：校验多段切片与容器格式（`BW-013`）。
        if audios.is_empty() {
            if let Some(durl_items) = data_obj.get("durl").and_then(Value::as_array) {
                if durl_items.len() > 1 {
                    return Err(CoreError::upstream(
                        "该视频仅提供多分段非 DASH 流，暂不支持直接播放".to_string(),
                    ));
                }
                if let Some((durl_url, backup_urls)) =
                    durl_items.first().and_then(pick_durl_urls)
                {
                    let format_raw = data_obj
                        .get("format")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .trim();
                    let format_lower = format_raw.to_ascii_lowercase();
                    if format_lower.contains("flv") {
                        return Err(CoreError::upstream(format!(
                            "该视频仅提供 FLV 非 DASH 流 ({format_raw})，暂不支持音频直连播放"
                        )));
                    }
                    let (ext, mime) = if format_lower.contains("mp4") {
                        (".mp4", "video/mp4")
                    } else if format_lower.contains("webm") {
                        (".webm", "audio/webm")
                    } else if format_lower.is_empty() {
                        (".m4a", "audio/mp4")
                    } else {
                        return Err(CoreError::upstream(format!(
                            "该视频仅提供不受支持的非 DASH 容器格式 ({format_raw})"
                        )));
                    };
                    let quality_label = qn_label(active_qn)
                        .map(|(label, _)| label.to_string())
                        .unwrap_or_else(|| "AAC".to_string());
                    let expires_at_epoch_sec = parse_stream_expires_at(&durl_url, now_sec);
                    let info = AudioStreamInfo {
                        url: durl_url,
                        backup_urls,
                        quality: quality_label,
                        bitrate: 0,
                        ext: ext.to_string(),
                        mime: mime.to_string(),
                        codecs: format_raw.to_string(),
                        qualities,
                        active_qn,
                        has_flac: false,
                        is_preview,
                        timelength_ms,
                        expires_at_epoch_sec,
                    };
                    if !is_preview {
                        self.put_cached_stream(cache_key, CachedStreamValue::Audio(info.clone()));
                    }
                    return Ok(info);
                }
            }
            return Err(CoreError::upstream("该视频未返回 DASH 音频流".to_string()));
        }

        let best = pick_audio_stream(&audios, target_qn)
            .ok_or_else(|| CoreError::upstream("该视频未返回 DASH 音频流".to_string()))?;
        let (stream_url, backup_urls) = pick_stream_urls(best)
            .ok_or_else(|| CoreError::upstream("音频流地址为空".to_string()))?;
        let audio_id = json_to_i64(best.get("id"));
        let bandwidth = json_to_i64(best.get("bandwidth"));
        let kbps = python_round_int(bandwidth as f64 / 1000.0);
        let codecs = best
            .get("codecs")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        let raw_mime = best
            .get("mimeType")
            .or_else(|| best.get("mime_type"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let (quality_label, ext, mime) = if audio_id == 30251 {
            (
                if kbps != 0 {
                    format!("Hi-Res FLAC · {kbps}k")
                } else {
                    "Hi-Res FLAC".to_string()
                },
                ".hires.m4a",
                raw_mime.unwrap_or("audio/mp4"),
            )
        } else if audio_id == 30250 {
            let dolby_mime = if codecs.to_ascii_lowercase().starts_with("ec-3") {
                raw_mime.unwrap_or("audio/eac3")
            } else {
                raw_mime.unwrap_or("audio/mp4")
            };
            (
                if kbps != 0 {
                    format!("Dolby · {kbps}k")
                } else {
                    "Dolby Audio".to_string()
                },
                ".m4a",
                dolby_mime,
            )
        } else {
            (
                if kbps != 0 {
                    format!("AAC {kbps}k")
                } else {
                    "AAC".to_string()
                },
                ".m4a",
                raw_mime.unwrap_or("audio/mp4"),
            )
        };
        let expires_at_epoch_sec = parse_stream_expires_at(&stream_url, now_sec);
        let info = AudioStreamInfo {
            url: stream_url,
            backup_urls,
            quality: quality_label,
            bitrate: kbps,
            ext: ext.to_string(),
            mime: mime.to_string(),
            codecs,
            qualities,
            active_qn,
            has_flac,
            is_preview,
            timelength_ms,
            expires_at_epoch_sec,
        };
        if !is_preview {
            self.put_cached_stream(cache_key, CachedStreamValue::Audio(info.clone()));
        }
        Ok(info)
    }

    /// 解析视频流，同清晰度优先 AVC (`codecid=7`)。
    pub async fn resolve_video_url(
        &self,
        bvid: &str,
        cid: i64,
        target_qn: i64,
        settings: &Settings,
    ) -> Result<VideoStreamInfo, CoreError> {
        self.resolve_video_url_fresh(bvid, cid, target_qn, settings, false)
            .await
    }

    /// 解析视频流并支持 `force_refresh` 绕过进程内缓存。
    pub async fn resolve_video_url_fresh(
        &self,
        bvid: &str,
        cid: i64,
        target_qn: i64,
        settings: &Settings,
        force_refresh: bool,
    ) -> Result<VideoStreamInfo, CoreError> {
        let cid = self.ensure_cid(bvid, cid, 1, settings).await?;
        let sessdata = settings.sessdata.trim();
        let req_qn = if target_qn > 0 { target_qn } else { 127 };
        let sess_hash = &md5_hex(sessdata.as_bytes())[..6];
        let cache_key = format!("vid_{bvid}_{cid}_{req_qn}_{sess_hash}");
        if !force_refresh {
            if let Some(info) = self.get_cached_video(&cache_key) {
                return Ok(info);
            }
        }

        let payload = self
            .fetch_playurl_payload(bvid, cid, req_qn, settings, "无法解析视频流")
            .await?;
        let data_obj = payload.get("data").cloned().unwrap_or(Value::Null);
        let is_preview = detect_playurl_is_preview(&data_obj);
        let timelength_ms = data_obj
            .get("timelength")
            .map(|value| json_to_i64(Some(value)))
            .filter(|ms| *ms > 0);
        let videos: Vec<Value> = json_get(&data_obj, &["dash", "video"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        if videos.is_empty() {
            return Err(CoreError::upstream("该视频未返回 DASH 视频流".to_string()));
        }

        let best_qn = if target_qn > 0 {
            let mut valid_qns: Vec<i64> = videos
                .iter()
                .map(|video| json_to_i64(video.get("id")))
                .filter(|qn| *qn <= target_qn)
                .collect();
            if valid_qns.is_empty() {
                videos
                    .iter()
                    .map(|video| json_to_i64(video.get("id")))
                    .min()
                    .unwrap_or(0)
            } else {
                valid_qns.sort_unstable();
                *valid_qns.last().unwrap_or(&0)
            }
        } else {
            videos
                .iter()
                .map(|video| json_to_i64(video.get("id")))
                .max()
                .unwrap_or(0)
        };
        let mut candidates: Vec<&Value> = videos
            .iter()
            .filter(|video| json_to_i64(video.get("id")) == best_qn)
            .collect();
        if candidates.is_empty() {
            candidates = videos.iter().collect();
        }
        let mut best = candidates[0];
        for candidate in &candidates[1..] {
            let rank_candidate = video_codec_rank(candidate);
            let rank_best = video_codec_rank(best);
            let better = if rank_candidate != rank_best {
                rank_candidate < rank_best
            } else {
                json_to_i64(candidate.get("bandwidth")) > json_to_i64(best.get("bandwidth"))
            };
            if better {
                best = candidate;
            }
        }
        let (stream_url, backup_urls) = pick_stream_urls(best)
            .ok_or_else(|| CoreError::upstream("视频流地址为空".to_string()))?;
        let info = VideoStreamInfo {
            url: stream_url,
            backup_urls,
            qn: best_qn,
            codecs: best
                .get("codecs")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
            is_preview,
            timelength_ms,
        };
        if !is_preview {
            self.put_cached_stream(cache_key, CachedStreamValue::Video(info.clone()));
        }
        Ok(info)
    }

    /// 获取扫码登录二维码（调用 passport generate 并渲染 SVG）。
    pub async fn create_qr_login(&self) -> Result<QrLoginResponse, CoreError> {
        let url = api_url(
            &self.endpoints.passport_base,
            "/x/passport-login/web/qrcode/generate",
        );
        let headers = self.request_headers(&Settings::default()).await;
        let payload = self.get_json(&url, &headers, None).await?;
        let code = payload.get("code").map(|value| json_to_i64(Some(value)));
        if code != Some(0) {
            return Err(CoreError::upstream("获取登录二维码失败".to_string()));
        }
        let data = payload
            .get("data")
            .ok_or_else(|| CoreError::upstream("获取登录二维码失败".to_string()))?;
        let qr_url = data
            .get("url")
            .and_then(Value::as_str)
            .ok_or_else(|| CoreError::upstream("获取登录二维码失败".to_string()))?
            .to_string();
        let qr_key = data
            .get("qrcode_key")
            .and_then(Value::as_str)
            .ok_or_else(|| CoreError::upstream("获取登录二维码失败".to_string()))?
            .to_string();
        let svg = render_qr_svg(&qr_url)?;
        Ok(QrLoginResponse {
            qrcode_key: qr_key,
            url: qr_url,
            svg,
        })
    }

    /// 轮询扫码登录状态并从 Set-Cookie（优先）与跳转 URL 补缺提取登录字段。
    pub async fn poll_qr_login(&self, qr_key: &str) -> Result<QrLoginPoll, CoreError> {
        let qr_key = qr_key.trim();
        if qr_key.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 qrcode_key".to_string()));
        }
        let url = format!(
            "{}?qrcode_key={}",
            api_url(
                &self.endpoints.passport_base,
                "/x/passport-login/web/qrcode/poll"
            ),
            python_quote(qr_key)
        );
        let headers = self.request_headers(&Settings::default()).await;
        let request = self.apply_headers(self.http.get(&url), &headers);
        let response = request
            .send()
            .await
            .map_err(|err| format_reqwest_error("轮询登录状态失败", &err))?;
        let status = response.status();
        if status.as_u16() == 412 || status.as_u16() == 429 {
            return Err(CoreError::upstream(format!(
                "上游触发限流或风控拦截 (HTTP {})",
                status.as_u16()
            )));
        }
        if !status.is_success() {
            return Err(CoreError::upstream(format!(
                "轮询登录状态失败：上游返回异常状态 (HTTP {})",
                status.as_u16()
            )));
        }
        let set_cookie_headers: Vec<String> = response
            .headers()
            .get_all(reqwest::header::SET_COOKIE)
            .iter()
            .filter_map(|value| value.to_str().ok())
            .map(str::to_string)
            .collect();
        let payload: Value = response
            .json()
            .await
            .map_err(|err| CoreError::upstream(format!("解析登录轮询响应失败：{err}")))?;

        let payload_code = payload.get("code").map(|value| json_to_i64(Some(value)));
        if payload_code != Some(0) {
            let message = payload
                .get("message")
                .and_then(Value::as_str)
                .filter(|text| !text.is_empty())
                .unwrap_or("轮询失败");
            return Ok(QrLoginPoll::simple("error", message));
        }
        let data = payload.get("data").cloned().unwrap_or(Value::Null);
        let data_code = match data.get("code") {
            Some(value) => json_to_i64(Some(value)),
            None => -1,
        };
        match data_code {
            86101 => {
                return Ok(QrLoginPoll::simple(
                    "waiting",
                    "请使用 Bilibili 手机 App 扫码",
                ));
            }
            86090 => {
                return Ok(QrLoginPoll::simple(
                    "scanned",
                    "已扫码，请在手机上点击确认登录",
                ));
            }
            86038 => {
                return Ok(QrLoginPoll::simple(
                    "expired",
                    "二维码已失效，请点击刷新",
                ));
            }
            0 => {}
            _ => {
                let message = data
                    .get("message")
                    .and_then(Value::as_str)
                    .filter(|text| !text.is_empty())
                    .unwrap_or("登录未成功");
                return Ok(QrLoginPoll::simple("error", message));
            }
        }

        // 优先从权威 Set-Cookie 响应头提取（原样保留 %2C / + 编码）。
        let mut extracted: BTreeMap<String, String> = BTreeMap::new();
        for header in &set_cookie_headers {
            if let Some((name, value)) = parse_set_cookie_pair(header) {
                let clean = sanitize_cookie_component(&value);
                if matches!(name.as_str(), "SESSDATA" | "bili_jct" | "DedeUserID")
                    && !clean.is_empty()
                {
                    extracted.insert(name, clean);
                }
            }
        }
        // 仅用 data.url 原始查询串补齐 Set-Cookie 中缺失的字段，避免 query_pairs 解码破坏 %2C 与 +。
        if let Some(login_url) = data
            .get("url")
            .and_then(Value::as_str)
            .filter(|text| !text.is_empty())
        {
            if let Ok(parsed) = url::Url::parse(login_url) {
                if let Some(raw_query) = parsed.query() {
                    for pair in raw_query.split('&') {
                        let Some((raw_key, raw_value)) = pair.split_once('=') else {
                            continue;
                        };
                        let key = raw_key.trim();
                        if !matches!(key, "SESSDATA" | "bili_jct" | "DedeUserID") {
                            continue;
                        }
                        let mut value = sanitize_cookie_component(raw_value);
                        if key == "SESSDATA" && value.contains(',') {
                            value = value.replace(',', "%2C");
                        }
                        if !value.is_empty() {
                            extracted.entry(key.to_string()).or_insert(value);
                        }
                    }
                }
            }
        }
        let sessdata = extracted
            .get("SESSDATA")
            .map(|value| value.trim().to_string())
            .unwrap_or_default();
        if sessdata.is_empty() {
            return Ok(QrLoginPoll::simple(
                "error",
                "未能提取登录 Cookie，请重试",
            ));
        }
        let bili_jct = extracted
            .get("bili_jct")
            .filter(|value| !value.is_empty())
            .cloned();
        let dede_user_id = extracted
            .get("DedeUserID")
            .filter(|value| !value.is_empty())
            .cloned();
        self.clear_auth_caches();
        Ok(QrLoginPoll {
            status: "success".to_string(),
            message: "登录成功".to_string(),
            sessdata: Some(sessdata),
            bili_jct,
            dede_user_id,
        })
    }

    /// 拉取当前登录用户画像（未配置 Cookie 返回 `Ok(None)`）。
    pub async fn fetch_user_profile(
        &self,
        settings: &Settings,
    ) -> Result<Option<BiliUserProfile>, CoreError> {
        if settings.sessdata.trim().is_empty() {
            return Ok(None);
        }
        let url = api_url(&self.endpoints.api_base, "/x/web-interface/nav");
        let headers = self.request_headers(settings).await;
        let payload = self.get_json(&url, &headers, None).await?;
        Ok(parse_nav_profile(&payload))
    }

    /// 校验粘贴的 Cookie 或裸 SESSDATA 并拉取用户画像。
    pub async fn verify_cookie_login(
        &self,
        raw_input: &str,
    ) -> Result<BiliCookieLogin, CoreError> {
        let fields = super::extract_bili_cookie_fields(raw_input);
        let sessdata = fields
            .get("SESSDATA")
            .map(|value| sanitize_cookie_component(value))
            .unwrap_or_default();
        if sessdata.is_empty() {
            return Err(CoreError::InvalidArgument(
                "未识别到有效的 SESSDATA，请检查粘贴内容".to_string(),
            ));
        }
        let bili_jct = fields
            .get("bili_jct")
            .map(|value| sanitize_cookie_component(value))
            .filter(|value| !value.is_empty());
        let dede_user_id = fields
            .get("DedeUserID")
            .map(|value| sanitize_cookie_component(value))
            .filter(|value| !value.is_empty());

        let temp_settings = Settings {
            sessdata: sessdata.clone(),
            bili_jct: bili_jct.clone().unwrap_or_default(),
            dede_user_id: dede_user_id.clone().unwrap_or_default(),
            ..Settings::default()
        };
        let headers = self.request_headers(&temp_settings).await;
        let url = api_url(&self.endpoints.api_base, "/x/web-interface/nav");
        let response = self
            .apply_headers(self.http.get(&url), &headers)
            .send()
            .await
            .map_err(|err| format_reqwest_error("校验 B 站账号失败", &err))?;
        let status = response.status();
        if status.as_u16() == 412 || status.as_u16() == 429 {
            return Err(CoreError::upstream(format!(
                "上游触发限流或风控拦截 (HTTP {})",
                status.as_u16()
            )));
        }
        if !status.is_success() {
            return Err(CoreError::upstream(format!(
                "校验 B 站账号失败：上游返回异常状态 (HTTP {})",
                status.as_u16()
            )));
        }
        let payload: Value = response
            .json()
            .await
            .map_err(|err| CoreError::upstream(format!("校验 B 站账号失败：响应 JSON 解析错误 ({err})")))?;
        let code = payload.get("code").map(|value| json_to_i64(Some(value)));
        let is_login = payload
            .get("data")
            .and_then(|data| data.get("isLogin"))
            .map(json_truthy)
            .unwrap_or(false);
        if code != Some(0) || !is_login {
            return Err(CoreError::unauthorized(
                "Cookie 无效或已过期，请从已登录的 B 站网页重新复制 SESSDATA",
            ));
        }
        let profile = parse_nav_profile(&payload)
            .ok_or_else(|| CoreError::unauthorized("Cookie 无效或已过期，请从已登录的 B 站网页重新复制 SESSDATA"))?;
        self.clear_auth_caches();
        Ok(BiliCookieLogin {
            sessdata,
            bili_jct,
            dede_user_id,
            profile,
        })
    }

    /// 登录状态视图（对齐 `/api/auth/status`，必要时单次刷新用户资料并在 Cookie 失效时清理过期 `sessdata`/`user` 与鉴权缓存，`BW-014`）。
    pub async fn auth_status(&self, refresh: bool, settings: &mut Settings) -> Value {
        let mut has_cookie = !settings.sessdata.trim().is_empty();
        if !has_cookie {
            settings.user = None;
            return json!({
                "loggedIn": false,
                "hasCookie": false,
                "user": Value::Null,
            });
        }
        let mut user = settings.user.clone();
        if refresh || user.is_none() {
            match self.fetch_user_profile(settings).await {
                Ok(Some(profile)) => {
                    let value = profile.to_value();
                    settings.user = Some(value.clone());
                    user = Some(value);
                }
                Ok(None) => {
                    // Cookie 已失效（例如 /nav 返回 -101 或 isLogin=false）：同步清理过期凭据避免继续外发。
                    settings.sessdata.clear();
                    settings.bili_jct.clear();
                    settings.user = None;
                    has_cookie = false;
                    user = None;
                    self.clear_auth_caches();
                }
                Err(_) => {
                    // 瞬态网络或上游异常：保留既有缓存用户，避免离线时误判退出登录。
                }
            }
        }
        json!({
            "loggedIn": has_cookie && user.is_some(),
            "hasCookie": has_cookie,
            "user": user,
        })
    }

    /// WBI 全站视频搜索（支持风控 `v_voucher` 显式报错）。
    pub async fn wbi_search_music(
        &self,
        keyword: &str,
        page: i64,
        order: &str,
        page_size: i64,
        settings: &Settings,
    ) -> Result<Vec<BiliVideoItem>, CoreError> {
        let params = string_params(&[
            ("search_type", "video".to_string()),
            ("keyword", keyword.to_string()),
            ("tids", "3".to_string()),
            ("order", order.to_string()),
            ("page", page.to_string()),
            ("page_size", page_size.to_string()),
        ]);
        let headers = self.request_headers(settings).await;
        let payload = self
            .get_wbi_json("/x/web-interface/wbi/search/type", &params, &headers, settings)
            .await?;
        check_bili_api_code(&payload, "搜索 B 站音乐失败")?;
        let raw_list: Vec<Value> = json_get(&payload, &["data", "result"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        if raw_list.is_empty() && has_v_voucher(&payload) {
            return Err(CoreError::upstream(
                "搜索接口触发风控校验 (v_voucher)，请先登录 B 站账号或稍后重试".to_string(),
            ));
        }
        let mut items = Vec::new();
        for raw in &raw_list {
            let bvid = match raw.get("bvid").and_then(Value::as_str) {
                Some(value) if !value.is_empty() => value.to_string(),
                _ => continue,
            };
            let raw_title = raw.get("title").and_then(Value::as_str).unwrap_or("");
            let title = crate::util::html_unescape(&strip_html_tags(raw_title))
                .trim()
                .to_string();
            let pic = normalize_bili_media_url(
                raw.get("pic").and_then(Value::as_str).unwrap_or(""),
            );
            let duration = parse_duration_str(raw.get("duration").unwrap_or(&Value::Null));
            let artist = truthy_string(raw.get("author"), "B站音乐人");
            let views = json_to_i64(raw.get("play"));
            items.push(BiliVideoItem {
                source: "bilibili".to_string(),
                bvid: bvid.clone(),
                cid: 0,
                page: 1,
                title,
                artist,
                cover: pic,
                duration,
                views: Some(views),
                mid: None,
                is_priority: None,
                source_url: format!("https://www.bilibili.com/video/{bvid}"),
            });
        }
        Ok(items)
    }

    /// WBI UP 主投稿搜索（附 Web 防风控指纹与 `v_voucher` 识别）。
    pub async fn wbi_space_videos(
        &self,
        query: &SpaceVideosQuery<'_>,
        settings: &Settings,
    ) -> Result<Vec<BiliVideoItem>, CoreError> {
        let mid = query.mid;
        let mut param_items = vec![
            ("mid", mid.to_string()),
            ("ps", query.page_size.to_string()),
            ("pn", query.page.to_string()),
            ("order", query.order.to_string()),
            ("platform", "web".to_string()),
            ("web_location", SPACE_WEB_LOCATION.to_string()),
            ("dm_img_list", DM_IMG_LIST_DEFAULT.to_string()),
            ("dm_img_str", DM_IMG_STR_DEFAULT.to_string()),
            ("dm_cover_img_str", DM_COVER_IMG_STR_DEFAULT.to_string()),
            ("dm_img_inter", DM_IMG_INTER_DEFAULT.to_string()),
        ];
        if !query.keyword.is_empty() {
            param_items.push(("keyword", query.keyword.to_string()));
        }
        let params = string_params(&param_items);
        let headers = self
            .request_headers(settings)
            .await
            .with_referer(format!("https://space.bilibili.com/{mid}/video"));
        let payload = self
            .get_wbi_json("/x/space/wbi/arc/search", &params, &headers, settings)
            .await?;
        check_bili_api_code(&payload, "获取 UP 主投稿失败")?;
        let vlist: Vec<Value> = json_get(&payload, &["data", "list", "vlist"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        if vlist.is_empty() && has_v_voucher(&payload) {
            return Err(CoreError::upstream(
                "UP 主投稿接口触发风控校验 (v_voucher)，请先登录 B 站账号或稍后重试".to_string(),
            ));
        }
        let mut items = Vec::new();
        for raw in &vlist {
            let bvid = match raw.get("bvid").and_then(Value::as_str) {
                Some(value) if !value.is_empty() => value.to_string(),
                _ => continue,
            };
            let pic = normalize_bili_media_url(
                raw.get("pic").and_then(Value::as_str).unwrap_or(""),
            );
            let title = raw
                .get("title")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_string();
            let artist = truthy_string(raw.get("author"), "精选 UP");
            let duration = parse_duration_str(raw.get("length").unwrap_or(&Value::Null));
            let views = json_to_i64(raw.get("play"));
            items.push(BiliVideoItem {
                source: "bilibili".to_string(),
                bvid: bvid.clone(),
                cid: 0,
                page: 1,
                title,
                artist,
                cover: pic,
                duration,
                views: Some(views),
                mid: Some(mid),
                is_priority: Some(query.is_priority),
                source_url: format!("https://www.bilibili.com/video/{bvid}"),
            });
        }
        Ok(items)
    }

    /// 有限并发抓取多 UP 投稿列表，按输入顺序返回结果并保留首个错误（并发度上限 4）。
    async fn fetch_up_batches_concurrent(
        &self,
        targets: &[crate::library::PriorityUp],
        keyword: &str,
        page: i64,
        order: &str,
        page_size: i64,
        settings: &Settings,
    ) -> UpBatchOutcome {
        if targets.is_empty() {
            return UpBatchOutcome {
                batches: Vec::new(),
                succeeded: 0,
                first_error: None,
            };
        }
        let semaphore = Arc::new(Semaphore::new(MAX_CONCURRENT_UP_REQUESTS));
        let mut join_set = JoinSet::new();
        for (idx, up) in targets.iter().enumerate() {
            let client = self.clone();
            let settings = settings.clone();
            let sem = Arc::clone(&semaphore);
            let mid = up.mid;
            let keyword = keyword.to_string();
            let order = order.to_string();
            join_set.spawn(async move {
                let Ok(_permit) = sem.acquire_owned().await else {
                    return (
                        idx,
                        Err(CoreError::upstream("并发请求信号量已关闭".to_string())),
                    );
                };
                let query = SpaceVideosQuery {
                    mid,
                    keyword: &keyword,
                    page,
                    order: &order,
                    page_size,
                    is_priority: true,
                };
                let res = client.wbi_space_videos(&query, &settings).await;
                (idx, res)
            });
        }
        let mut ordered: Vec<Option<Vec<BiliVideoItem>>> = vec![None; targets.len()];
        let mut errors: Vec<Option<CoreError>> = (0..targets.len()).map(|_| None).collect();
        let mut succeeded = 0usize;
        while let Some(joined) = join_set.join_next().await {
            if let Ok((idx, res)) = joined {
                match res {
                    Ok(batch) => {
                        succeeded += 1;
                        if let Some(slot) = ordered.get_mut(idx) {
                            *slot = Some(batch);
                        }
                    }
                    Err(err) => {
                        if let Some(slot) = errors.get_mut(idx) {
                            *slot = Some(err);
                        }
                    }
                }
            }
        }
        let first_error = errors.into_iter().flatten().next();
        UpBatchOutcome {
            batches: ordered.into_iter().flatten().collect(),
            succeeded,
            first_error,
        }
    }

    /// 推荐流（覆盖 `ups/priority_ups`、`for_you`、`hires`、`vocal/cover`、`mix/playlist` 模式）。
    pub async fn fetch_recommend(
        &self,
        mode: &str,
        page: i64,
        up_mid: &str,
        order: &str,
        settings: &Settings,
    ) -> Result<RecommendResult, CoreError> {
        let page = page.max(1);
        let normalized = match mode {
            "ups" | "priority_ups" => "ups",
            "hires" => "hires",
            "vocal" | "cover" => "vocal",
            "mix" | "playlist" => "mix",
            _ => "for_you",
        };
        let mut items: Vec<BiliVideoItem> = Vec::new();
        let mut seen_bv: HashSet<String> = HashSet::new();
        let api = &self.endpoints.api_base;

        match normalized {
            "ups" => {
                let ups = if settings.priority_ups.is_empty() {
                    default_priority_ups()
                } else {
                    settings.priority_ups.clone()
                };
                let targets: Vec<crate::library::PriorityUp> = if up_mid == "all" {
                    ups.clone()
                } else {
                    let filtered: Vec<crate::library::PriorityUp> = ups
                        .iter()
                        .filter(|up| up.mid.to_string() == up_mid)
                        .cloned()
                        .collect();
                    if filtered.is_empty() {
                        ups
                    } else {
                        filtered
                    }
                };
                let per_up = if targets.len() == 1 { 18 } else { 10 };
                let up_outcome = self
                    .fetch_up_batches_concurrent(&targets, "", page, order, per_up, settings)
                    .await;
                if !targets.is_empty() && up_outcome.succeeded == 0 {
                    if let Some(err) = up_outcome.first_error {
                        return Err(err);
                    }
                }
                let clean_batches: Vec<Vec<BiliVideoItem>> = up_outcome
                    .batches
                    .into_iter()
                    .map(|batch| {
                        batch
                            .into_iter()
                            .filter(|item| item.duration == 0 || item.duration >= 50)
                            .collect()
                    })
                    .collect();
                let max_len = clean_batches
                    .iter()
                    .map(Vec::len)
                    .max()
                    .unwrap_or(0);
                for index in 0..max_len {
                    for batch in &clean_batches {
                        if let Some(item) = batch.get(index) {
                            if seen_bv.insert(item.bvid.clone()) {
                                items.push(item.clone());
                            }
                        }
                    }
                }
            }
            "hires" => {
                let keywords = [
                    "Hi-Res 无损 音乐",
                    "Hi-Res 音质 单曲",
                    "无损音乐 动态歌词",
                    "杜比 无损 流行歌",
                ];
                let keyword = keywords[((page - 1) % 4) as usize];
                let search_page = (page - 1) / 4 + 1;
                let raw = self
                    .wbi_search_music(keyword, search_page, "click", 24, settings)
                    .await?;
                for item in raw {
                    if !seen_bv.contains(&item.bvid)
                        && is_pure_music_item(&item.title, item.duration, false)
                    {
                        seen_bv.insert(item.bvid.clone());
                        items.push(item);
                    }
                }
            }
            "vocal" => {
                let keywords = [
                    "神仙翻唱 完整版",
                    "VOCALOID 原创曲",
                    "日语翻唱 治愈",
                    "古风翻唱 温柔",
                ];
                let keyword = keywords[((page - 1) % 4) as usize];
                let search_page = (page - 1) / 4 + 1;
                let raw = self
                    .wbi_search_music(keyword, search_page, "totalrank", 24, settings)
                    .await?;
                for item in raw {
                    if !seen_bv.contains(&item.bvid)
                        && is_pure_music_item(&item.title, item.duration, false)
                    {
                        seen_bv.insert(item.bvid.clone());
                        items.push(item);
                    }
                }
            }
            "mix" => {
                let keywords = [
                    "循环歌单 网易云热歌",
                    "深夜歌单 循环",
                    "华语流行 无损 合集",
                ];
                let keyword = keywords[((page - 1) % 3) as usize];
                let search_page = (page - 1) / 3 + 1;
                let raw = self
                    .wbi_search_music(keyword, search_page, "click", 20, settings)
                    .await?;
                for item in raw {
                    if !seen_bv.contains(&item.bvid) && item.duration >= 300 {
                        seen_bv.insert(item.bvid.clone());
                        items.push(item);
                    }
                }
            }
            _ => {
                let headers = self
                    .request_headers(settings)
                    .await
                    .with_referer("https://www.bilibili.com/c/music/");
                let mut had_round_error = false;
                for sub_offset in 0..4 {
                    let display_id = (page - 1) * 4 + 1 + sub_offset;
                    let url = format!(
                        "{}?display_id={display_id}&request_cnt=20&from_region=1003",
                        api_url(api, "/x/web-interface/region/feed/rcmd")
                    );
                    let payload_res = self
                        .get_json(&url, &headers, Some(FOR_YOU_ROUND_TIMEOUT))
                        .await
                        .and_then(|payload| {
                            check_bili_api_code(&payload, "获取推荐音乐失败")?;
                            Ok(payload)
                        });
                    let payload = match payload_res {
                        Ok(payload) => payload,
                        Err(err) => {
                            if sub_offset == 0 || items.is_empty() {
                                return Err(err);
                            }
                            had_round_error = true;
                            break;
                        }
                    };
                    let archives: Vec<Value> = json_get(&payload, &["data", "archives"])
                        .and_then(Value::as_array)
                        .cloned()
                        .unwrap_or_default();
                    for archive in archives {
                        let bvid = archive
                            .get("bvid")
                            .and_then(Value::as_str)
                            .unwrap_or("")
                            .to_string();
                        let title = archive
                            .get("title")
                            .and_then(Value::as_str)
                            .unwrap_or("")
                            .to_string();
                        let duration = json_to_i64(archive.get("duration"));
                        if bvid.is_empty()
                            || seen_bv.contains(&bvid)
                            || !is_pure_music_item(&title, duration, false)
                        {
                            continue;
                        }
                        seen_bv.insert(bvid.clone());
                        let pic_value = [archive.get("cover"), archive.get("pic")]
                            .into_iter()
                            .flatten()
                            .find(|value| json_truthy(value));
                        let pic = normalize_bili_media_url(
                            pic_value.and_then(Value::as_str).unwrap_or(""),
                        );
                        let artist = truthy_string(
                            archive
                                .get("author")
                                .and_then(|author| author.get("name")),
                            "B站音乐人",
                        );
                        let views = json_to_i64(
                            archive
                                .get("stat")
                                .and_then(|stat| stat.get("view")),
                        );
                        let cid = archive
                            .get("cid")
                            .map(|value| json_to_i64(Some(value)))
                            .unwrap_or(0);
                        items.push(BiliVideoItem {
                            source: "bilibili".to_string(),
                            bvid: bvid.clone(),
                            cid,
                            page: 1,
                            title,
                            artist,
                            cover: pic,
                            duration,
                            views: Some(views),
                            mid: None,
                            is_priority: None,
                            source_url: format!("https://www.bilibili.com/video/{bvid}"),
                        });
                        if items.len() >= 16 {
                            break;
                        }
                    }
                    if items.len() >= 16 {
                        break;
                    }
                }
                if !had_round_error && items.len() < 8 {
                    match self
                        .wbi_search_music("好听的单曲 翻唱 完整版", page, "totalrank", 24, settings)
                        .await
                    {
                        Ok(raw) => {
                            for item in raw {
                                if !seen_bv.contains(&item.bvid)
                                    && is_pure_music_item(&item.title, item.duration, false)
                                {
                                    seen_bv.insert(item.bvid.clone());
                                    items.push(item);
                                    if items.len() >= 16 {
                                        break;
                                    }
                                }
                            }
                        }
                        Err(err) => {
                            if items.is_empty() {
                                return Err(err);
                            }
                        }
                    }
                }
            }
        }
        items.truncate(18);
        Ok(RecommendResult {
            mode: mode.to_string(),
            page,
            logged_in: !settings.sessdata.is_empty(),
            items,
        })
    }

    /// 拉取 B 站 UP 主昵称（`/x/web-interface/card?mid=...`），失败时回退为 `UP {mid}`。
    ///
    /// 与桌面端 `/api/ups` 的昵称获取逻辑保持一致：10 秒超时，仅读取
    /// `data.card.name` 非空文本，任何网络或响应异常都静默降级，不阻断添加 UP。
    pub async fn fetch_up_card_name(&self, mid: i64, settings: &Settings) -> String {
        let base = self.endpoints.api_base.trim_end_matches('/').to_string();
        let url = format!("{base}/x/web-interface/card?mid={mid}");
        let headers = self.request_headers(settings).await;
        let request = self
            .apply_headers(self.http.get(&url), &headers)
            .timeout(Duration::from_secs(10));
        if let Ok(response) = request.send().await {
            if let Ok(payload) = response.json::<Value>().await {
                if let Some(candidate) = payload
                    .get("data")
                    .and_then(|data| data.get("card"))
                    .and_then(|card| card.get("name"))
                    .and_then(Value::as_str)
                    .filter(|text| !text.trim().is_empty())
                {
                    return candidate.trim().to_string();
                }
            }
        }
        format!("UP {mid}")
    }

    /// 聚合搜索（优先 UP 投稿 + 全站搜索，对齐 `/api/search`）。
    pub async fn search_music(
        &self,
        q: &str,
        page: i64,
        order: &str,
        settings: &Settings,
    ) -> Result<SearchResult, CoreError> {
        let q = q.trim();
        if q.is_empty() {
            return Err(CoreError::InvalidArgument("请输入搜索关键词".to_string()));
        }
        let page = page.max(1);
        let order = order.trim();
        let order = if matches!(order, "totalrank" | "click" | "dm" | "stow" | "pubdate") {
            order
        } else {
            "totalrank"
        };
        let ups = if settings.priority_ups.is_empty() {
            default_priority_ups()
        } else {
            settings.priority_ups.clone()
        };
        let up_mids: HashSet<i64> = ups
            .iter()
            .filter(|up| up.mid != 0)
            .map(|up| up.mid)
            .collect();
        let up_order = if order == "pubdate" { "pubdate" } else { "click" };

        let (up_outcome, global_result) = tokio::join!(
            self.fetch_up_batches_concurrent(&ups, q, page, up_order, 12, settings),
            self.wbi_search_music(q, page, order, 24, settings)
        );
        let up_succeeded = up_outcome.succeeded;
        let up_first_error = up_outcome.first_error;
        let up_batches: Vec<Vec<BiliVideoItem>> = up_outcome
            .batches
            .into_iter()
            .map(|batch| {
                batch
                    .into_iter()
                    .filter(|item| matches_search_query(q, item))
                    .collect()
            })
            .collect();
        let (global_res, global_error) = match global_result {
            Ok(items) => (items, None),
            Err(err) => (Vec::new(), Some(err)),
        };

        let mut merged: Vec<BiliVideoItem> = Vec::new();
        let mut seen_bv: HashSet<String> = HashSet::new();
        if order == "totalrank" {
            let max_up = up_batches.iter().map(Vec::len).max().unwrap_or(0);
            for index in 0..max_up {
                for batch in &up_batches {
                    if let Some(item) = batch.get(index) {
                        if seen_bv.insert(item.bvid.clone()) {
                            merged.push(item.clone());
                        }
                    }
                }
            }
            for item in global_res {
                if seen_bv.insert(item.bvid.clone()) {
                    merged.push(item);
                }
            }
        } else {
            let up_bvs: HashSet<String> = up_batches
                .iter()
                .flat_map(|batch| batch.iter().map(|item| item.bvid.clone()))
                .collect();
            for mut item in global_res {
                if seen_bv.insert(item.bvid.clone()) {
                    if up_bvs.contains(&item.bvid)
                        || up_mids.contains(&item.mid.unwrap_or(0))
                    {
                        item.is_priority = Some(true);
                    }
                    merged.push(item);
                }
            }
            for batch in up_batches {
                for item in batch {
                    if seen_bv.insert(item.bvid.clone()) {
                        merged.push(item);
                    }
                }
            }
            if order == "click" {
                merged.sort_by(|a, b| {
                    b.views
                        .unwrap_or(0)
                        .cmp(&a.views.unwrap_or(0))
                });
            }
        }
        if merged.is_empty() && global_error.is_some() && (ups.is_empty() || up_succeeded == 0) {
            return Err(global_error
                .or(up_first_error)
                .unwrap_or_else(|| CoreError::upstream("搜索 B 站音乐失败".to_string())));
        }
        Ok(SearchResult {
            query: q.to_string(),
            page,
            order: order.to_string(),
            items: merged,
        })
    }

    /// 读取登录用户的收藏夹列表。
    pub async fn fetch_fav_folders(
        &self,
        settings: &Settings,
    ) -> Result<Vec<FavFolder>, CoreError> {
        if settings.sessdata.is_empty() {
            return Err(CoreError::unauthorized(
                "请先扫码登录 B 站账号后再读取收藏夹",
            ));
        }
        let uid = match favorite_uid(settings) {
            Some(uid) => uid,
            None => {
                return Err(CoreError::unauthorized(
                    "请先扫码登录 B 站账号后再读取收藏夹",
                ))
            }
        };
        let url = format!(
            "{}?up_mid={}",
            api_url(
                &self.endpoints.api_base,
                "/x/v3/fav/folder/created/list-all"
            ),
            python_quote(&uid)
        );
        let headers = self.request_headers(settings).await;
        let payload = self.get_json(&url, &headers, None).await?;
        check_bili_api_code(&payload, "获取收藏夹失败")?;
        let folders_json: Vec<Value> = json_get(&payload, &["data", "list"])
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        Ok(folders_json
            .iter()
            .map(|folder| FavFolder {
                id: json_to_i64(folder.get("id")),
                title: folder
                    .get("title")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string(),
                count: folder
                    .get("media_count")
                    .map(|value| json_to_i64(Some(value)))
                    .unwrap_or(0),
                kind: None,
                upper_name: None,
                upper_mid: None,
                cover: None,
                invalid: false,
            })
            .collect())
    }

    /// 读取登录用户订阅的「我追的合集 / 收藏夹」全量目录（自动翻页拉齐）。
    pub async fn fetch_collected_fav_folders(
        &self,
        settings: &Settings,
    ) -> Result<Vec<FavFolder>, CoreError> {
        if settings.sessdata.is_empty() {
            return Err(CoreError::unauthorized(
                "请先扫码登录 B 站账号后再读取订阅合集",
            ));
        }
        let uid = match favorite_uid(settings) {
            Some(uid) => uid,
            None => {
                return Err(CoreError::unauthorized(
                    "请先扫码登录 B 站账号后再读取订阅合集",
                ))
            }
        };
        let headers = self.request_headers(settings).await;
        let mut all_folders: Vec<FavFolder> = Vec::new();
        let mut seen: HashSet<(String, i64)> = HashSet::new();

        for page in 1..=10 {
            if page >= 2 && !api_base_is_loopback(&self.endpoints.api_base) {
                tokio::time::sleep(COLLECTION_PAGE_DELAY).await;
            }
            let url = format!(
                "{}?pn={}&ps=40&up_mid={}&platform=web",
                api_url(&self.endpoints.api_base, "/x/v3/fav/folder/collected/list"),
                page,
                python_quote(&uid)
            );
            let payload = match self.get_json(&url, &headers, None).await {
                Ok(p) => p,
                Err(err) if page == 1 => return Err(err),
                Err(_) => break,
            };
            if let Err(err) = check_bili_api_code(&payload, "获取我追的合集/收藏夹失败") {
                if page == 1 {
                    return Err(err);
                }
                break;
            }
            let data = payload.get("data").cloned().unwrap_or(Value::Null);
            let list = data
                .get("list")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
            if list.is_empty() {
                break;
            }
            let mut added_this_page = 0usize;
            for entry in &list {
                let id = json_to_i64(entry.get("id"));
                if id <= 0 {
                    continue;
                }
                let raw_type = json_to_i64(entry.get("type"));
                let raw_attr = json_to_i64(entry.get("attr"));
                let kind = if raw_type == 21 || (raw_type == 0 && raw_attr == 0) {
                    "season".to_string()
                } else {
                    "collected_folder".to_string()
                };
                if !seen.insert((kind.clone(), id)) {
                    continue;
                }
                added_this_page += 1;
                let title = entry
                    .get("title")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim()
                    .to_string();
                let count = entry
                    .get("media_count")
                    .map(|value| json_to_i64(Some(value)))
                    .unwrap_or(0);
                let state_code = json_to_i64(entry.get("state"));
                let invalid = state_code == 1 || title == "该合集已失效";
                let upper_name = entry
                    .get("upper")
                    .and_then(|u| u.get("name"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                let upper_mid = entry
                    .get("upper")
                    .and_then(|u| u.get("mid"))
                    .map(|v| json_to_i64(Some(v)))
                    .filter(|v| *v > 0)
                    .or_else(|| {
                        let m = json_to_i64(entry.get("mid"));
                        (m > 0).then_some(m)
                    });
                let cover = entry
                    .get("cover")
                    .and_then(Value::as_str)
                    .map(normalize_bili_media_url)
                    .filter(|s| !s.is_empty());
                all_folders.push(FavFolder {
                    id,
                    title: if title.is_empty() {
                        format!("合集 {id}")
                    } else {
                        title
                    },
                    count,
                    kind: Some(kind),
                    upper_name,
                    upper_mid,
                    cover,
                    invalid,
                });
            }
            let has_more = data
                .get("has_more")
                .map(json_truthy)
                .unwrap_or_else(|| {
                    let total = json_to_i64(data.get("count"));
                    total > 0 && (all_folders.len() as i64) < total && list.len() >= 40
                });
            if !has_more || added_this_page == 0 {
                break;
            }
        }
        Ok(all_folders)
    }

    /// 读取收藏夹内容分页。
    pub async fn fetch_fav_items(
        &self,
        media_id: &str,
        page: i64,
        settings: &Settings,
    ) -> Result<FavItemsPage, CoreError> {
        let (_, _, _, page_res) = self
            .fetch_fav_items_with_meta(media_id, page, settings)
            .await?;
        Ok(page_res)
    }

    async fn fetch_fav_items_with_meta(
        &self,
        media_id: &str,
        page: i64,
        settings: &Settings,
    ) -> Result<(Option<String>, Option<String>, Option<String>, FavItemsPage), CoreError> {
        if media_id.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 media_id".to_string()));
        }
        let page = page.max(1);
        let url = format!(
            "{}?media_id={}&pn={}&ps=20",
            api_url(&self.endpoints.api_base, "/x/v3/fav/resource/list"),
            python_quote(media_id),
            page
        );
        let headers = self.request_headers(settings).await;
        let payload = self.get_json(&url, &headers, None).await?;
        check_bili_api_code(&payload, "读取收藏夹内容失败")?;
        let data = payload.get("data").cloned().unwrap_or(Value::Null);
        let info = data.get("info").cloned().unwrap_or(Value::Null);
        let folder_title = info
            .get("title")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let folder_artist = info
            .get("upper")
            .and_then(|u| u.get("name"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let folder_cover = info
            .get("cover")
            .and_then(Value::as_str)
            .map(normalize_bili_http_url)
            .filter(|s| !s.is_empty());
        let medias = data
            .get("medias")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let items = parse_fav_or_season_medias(&medias, folder_artist.as_deref());
        Ok((
            folder_title,
            folder_artist,
            folder_cover,
            FavItemsPage {
                items,
                has_more: data.get("has_more").map(json_truthy).unwrap_or(false),
            },
        ))
    }

    /// 读取订阅的「视频合集（Season）」内容分页，支持 `/x/space/fav/season/list` 与空间合集回退。
    pub async fn fetch_season_items(
        &self,
        season_id: &str,
        upper_mid: Option<i64>,
        page: i64,
        settings: &Settings,
    ) -> Result<FavItemsPage, CoreError> {
        let (_, _, _, page_res) = self
            .fetch_season_items_with_meta(season_id, upper_mid, page, false, settings)
            .await?;
        Ok(page_res)
    }

    async fn fetch_season_items_with_meta(
        &self,
        season_id: &str,
        upper_mid: Option<i64>,
        page: i64,
        accept_all: bool,
        settings: &Settings,
    ) -> Result<(Option<String>, Option<String>, Option<String>, FavItemsPage), CoreError> {
        let clean_id = season_id.trim();
        if clean_id.is_empty() {
            return Err(CoreError::InvalidArgument("缺少 season_id".to_string()));
        }
        let page = page.max(1);
        let headers = self
            .request_headers(settings)
            .await
            .with_referer("https://space.bilibili.com/");

        // 1. 优先请求 /x/space/fav/season/list（无需 mid，且携带 ugc.first_cid 与 upper 名称）。
        let fav_season_url = format!(
            "{}?season_id={}&pn={}&ps=20",
            api_url(&self.endpoints.api_base, "/x/space/fav/season/list"),
            python_quote(clean_id),
            page
        );
        if let Ok(payload) = self.get_json(&fav_season_url, &headers, None).await {
            if payload.get("code").map(|v| json_to_i64(Some(v))) == Some(0) {
                let data = payload.get("data").cloned().unwrap_or(Value::Null);
                let info = data.get("info").cloned().unwrap_or(Value::Null);
                let title = info
                    .get("title")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                let artist = info
                    .get("upper")
                    .and_then(|u| u.get("name"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                let cover = info
                    .get("cover")
                    .and_then(Value::as_str)
                    .map(normalize_bili_media_url)
                    .filter(|s| !s.is_empty());
                let total_count = json_to_i64(info.get("media_count"));
                let medias = data
                    .get("medias")
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default();
                // 部分合集在 pn=1 会一次性返回全部 medias（远超 ps=20）：
                // - accept_all=true（整套拉取）时单次全部接走并置 has_more=false，消除 N 倍重复请求（BW-055）；
                // - accept_all=false（分页浏览）时按每页 20 条切片返回。
                let (sliced_medias, has_more) = if medias.len() > 20 {
                    if accept_all {
                        (medias, false)
                    } else {
                        let start = ((page - 1) as usize).saturating_mul(20);
                        if start >= medias.len() {
                            (Vec::new(), false)
                        } else {
                            let end = (start + 20).min(medias.len());
                            (medias[start..end].to_vec(), end < medias.len())
                        }
                    }
                } else {
                    let explicit_more = data.get("has_more").map(json_truthy);
                    let inferred_more = explicit_more.unwrap_or_else(|| {
                        total_count > 0 && medias.len() == 20 && (page * 20) < total_count
                    });
                    (medias, inferred_more)
                };
                let items = parse_fav_or_season_medias(&sliced_medias, artist.as_deref());
                if !items.is_empty() || total_count == 0 || upper_mid.is_none() {
                    return Ok((
                        title,
                        artist,
                        cover,
                        FavItemsPage {
                            items,
                            has_more,
                        },
                    ));
                }
            }
        }

        // 2. 回退到 /x/polymer/web-space/seasons_archives_list（当存在空间 mid 时）。
        let mid_val = upper_mid.unwrap_or(0);
        let params = string_params(&[
            ("mid", mid_val.to_string()),
            ("season_id", clean_id.to_string()),
            ("sort_reverse", "false".to_string()),
            ("page_num", page.to_string()),
            ("page_size", "30".to_string()),
        ]);
        let direct_query = params
            .iter()
            .map(|(k, v)| format!("{k}={}", python_quote(v)))
            .collect::<Vec<_>>()
            .join("&");
        let polymer_url = format!(
            "{}?{direct_query}",
            api_url(
                &self.endpoints.api_base,
                "/x/polymer/web-space/seasons_archives_list"
            )
        );
        let mut polymer_payload = self.get_json(&polymer_url, &headers, None).await.ok();
        if polymer_payload
            .as_ref()
            .and_then(|p| p.get("code"))
            .map(|v| json_to_i64(Some(v)))
            != Some(0)
        {
            if let Ok(wbi_payload) = self
                .get_wbi_json(
                    "/x/polymer/web-space/seasons_archives_list",
                    &params,
                    &headers,
                    settings,
                )
                .await
            {
                polymer_payload = Some(wbi_payload);
            }
        }
        if let Some(payload) = polymer_payload {
            if payload.get("code").map(|v| json_to_i64(Some(v))) == Some(0) {
                let data = payload.get("data").cloned().unwrap_or(Value::Null);
                let meta = data.get("meta").cloned().unwrap_or(Value::Null);
                let title = meta
                    .get("name")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                let cover = meta
                    .get("cover")
                    .and_then(Value::as_str)
                    .map(normalize_bili_media_url)
                    .filter(|s| !s.is_empty());
                let total = json_to_i64(
                    data.get("page")
                        .and_then(|p| p.get("total"))
                        .or_else(|| meta.get("total")),
                );
                let artist = if mid_val > 0 {
                    Some(self.fetch_up_card_name(mid_val, settings).await)
                } else {
                    None
                };
                let archives = data
                    .get("archives")
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default();
                let mut items = Vec::with_capacity(archives.len());
                for arc in &archives {
                    let bvid = match arc.get("bvid").and_then(Value::as_str) {
                        Some(v) if !v.is_empty() => v.to_string(),
                        _ => continue,
                    };
                    let pic = normalize_bili_media_url(
                        arc.get("pic").and_then(Value::as_str).unwrap_or(""),
                    );
                    let item_title = arc
                        .get("title")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    let duration = json_to_i64(arc.get("duration"));
                    items.push(BiliVideoItem {
                        source: "bilibili".to_string(),
                        bvid: bvid.clone(),
                        cid: json_to_i64(arc.get("cid")).max(0),
                        page: 1,
                        title: item_title,
                        artist: artist
                            .clone()
                            .unwrap_or_else(|| "B站UP主".to_string()),
                        cover: pic,
                        duration,
                        views: arc
                            .get("stat")
                            .and_then(|st| st.get("view"))
                            .map(|v| json_to_i64(Some(v))),
                        mid: (mid_val > 0).then_some(mid_val),
                        is_priority: None,
                        source_url: format!("https://www.bilibili.com/video/{bvid}"),
                    });
                }
                let has_more = total > 0 && (page * 30) < total && !archives.is_empty();
                return Ok((
                    title,
                    artist,
                    cover,
                    FavItemsPage {
                        items,
                        has_more,
                    },
                ));
            }
        }

        // 3. 兜底：若用户订阅的是旧版收藏夹但未带 type=11，回退尝试 resource/list。
        self.fetch_fav_items_with_meta(clean_id, page, settings).await
    }

    /// 自动翻页拉取单个收藏夹或订阅合集的全部有效条目（供整套合集导入与多合集批量添加使用）。
    pub async fn fetch_all_collection_items(
        &self,
        id: &str,
        kind: &str,
        upper_mid: Option<i64>,
        settings: &Settings,
    ) -> Result<Vec<BiliVideoItem>, CoreError> {
        let (_, _, _, items, _) = self
            .fetch_all_collection_items_with_meta(id, kind, upper_mid, settings)
            .await?;
        Ok(items)
    }

    /// 自动翻页拉取全部有效条目并透出分页截断状态（`BW-055`）。
    pub async fn fetch_all_collection_items_page(
        &self,
        id: &str,
        kind: &str,
        upper_mid: Option<i64>,
        settings: &Settings,
    ) -> Result<CollectionItemsPage, CoreError> {
        let (_, _, _, items, truncated) = self
            .fetch_all_collection_items_with_meta(id, kind, upper_mid, settings)
            .await?;
        Ok(CollectionItemsPage {
            items,
            has_more: false,
            truncated,
        })
    }

    async fn fetch_all_collection_items_with_meta(
        &self,
        id: &str,
        kind: &str,
        upper_mid: Option<i64>,
        settings: &Settings,
    ) -> Result<
        (
            Option<String>,
            Option<String>,
            Option<String>,
            Vec<BiliVideoItem>,
            bool,
        ),
        CoreError,
    > {
        const MAX_PAGES: i64 = 50;
        let is_season = kind.eq_ignore_ascii_case("season");
        let mut all_items: Vec<BiliVideoItem> = Vec::new();
        let mut seen_bv: HashSet<String> = HashSet::new();
        let mut meta_title: Option<String> = None;
        let mut meta_artist: Option<String> = None;
        let mut meta_cover: Option<String> = None;
        let mut truncated = false;

        for page in 1..=MAX_PAGES {
            if page >= 2 && !api_base_is_loopback(&self.endpoints.api_base) {
                tokio::time::sleep(COLLECTION_PAGE_DELAY).await;
            }
            let (title, artist, cover, page_res) = if is_season {
                self.fetch_season_items_with_meta(id, upper_mid, page, true, settings)
                    .await?
            } else {
                self.fetch_fav_items_with_meta(id, page, settings).await?
            };
            if meta_title.is_none() {
                meta_title = title;
            }
            if meta_artist.is_none() {
                meta_artist = artist;
            }
            if meta_cover.is_none() {
                meta_cover = cover;
            }
            let mut added_count = 0usize;
            for item in page_res.items {
                if seen_bv.insert(item.bvid.clone()) {
                    all_items.push(item);
                    added_count += 1;
                }
            }
            if !page_res.has_more || added_count == 0 {
                break;
            }
            if page == MAX_PAGES && page_res.has_more {
                truncated = true;
            }
        }
        Ok((meta_title, meta_artist, meta_cover, all_items, truncated))
    }

    /// 解析粘贴的 B 站「合集 / 收藏夹 / 系列」链接为整套 [`ResolveResult`]（自动填充 `collectionId` 与 `collectionTitle`）。
    pub async fn resolve_collection_ref(
        &self,
        col: &ParsedCollectionRef,
        settings: &Settings,
    ) -> Result<ResolveResult, CoreError> {
        let id_str = col.id.to_string();
        match col.kind {
            CollectionLinkKind::Season => {
                let (title, artist, cover, items, truncated) = self
                    .fetch_all_collection_items_with_meta(&id_str, "season", col.mid, settings)
                    .await?;
                build_collection_resolve_result(
                    &format!("bili_season_{}", col.id),
                    "season",
                    title.unwrap_or_else(|| format!("B站合集 {}", col.id)),
                    artist,
                    cover,
                    items,
                    truncated,
                )
            }
            CollectionLinkKind::FavFolder => {
                let (title, artist, cover, items, truncated) = self
                    .fetch_all_collection_items_with_meta(&id_str, "fav", col.mid, settings)
                    .await?;
                build_collection_resolve_result(
                    &format!("bili_fav_{}", col.id),
                    "fav",
                    title.unwrap_or_else(|| format!("B站收藏夹 {}", col.id)),
                    artist,
                    cover,
                    items,
                    truncated,
                )
            }
            CollectionLinkKind::CollectedAuto => {
                // 未带 ctype 的订阅链接：优先尝试 season/list，失败再回退 fav/resource/list。
                match self
                    .fetch_all_collection_items_with_meta(&id_str, "season", col.mid, settings)
                    .await
                {
                    Ok((title, artist, cover, items, truncated)) if !items.is_empty() => {
                        build_collection_resolve_result(
                            &format!("bili_season_{}", col.id),
                            "season",
                            title.unwrap_or_else(|| format!("B站合集 {}", col.id)),
                            artist,
                            cover,
                            items,
                            truncated,
                        )
                    }
                    _ => {
                        let (title, artist, cover, items, truncated) = self
                            .fetch_all_collection_items_with_meta(
                                &id_str, "fav", col.mid, settings,
                            )
                            .await?;
                        build_collection_resolve_result(
                            &format!("bili_fav_{}", col.id),
                            "fav",
                            title.unwrap_or_else(|| format!("B站收藏夹 {}", col.id)),
                            artist,
                            cover,
                            items,
                            truncated,
                        )
                    }
                }
            }
            CollectionLinkKind::Series => self.resolve_series_items(col.id, col.mid, settings).await,
        }
    }

    async fn resolve_series_items(
        &self,
        series_id: i64,
        mid: Option<i64>,
        settings: &Settings,
    ) -> Result<ResolveResult, CoreError> {
        const MAX_SERIES_PAGES: i64 = 30;
        let headers = self
            .request_headers(settings)
            .await
            .with_referer("https://space.bilibili.com/");
        let meta_url = format!(
            "{}?series_id={series_id}",
            api_url(&self.endpoints.api_base, "/x/series/series")
        );
        let mut series_title: Option<String> = None;
        let mut series_mid = mid.unwrap_or(0);
        if let Ok(meta_payload) = self.get_json(&meta_url, &headers, None).await {
            if meta_payload.get("code").map(|v| json_to_i64(Some(v))) == Some(0) {
                let meta = json_get(&meta_payload, &["data", "meta"])
                    .cloned()
                    .unwrap_or(Value::Null);
                series_title = meta
                    .get("name")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                if series_mid <= 0 {
                    series_mid = json_to_i64(meta.get("mid"));
                }
            }
        }
        let artist = if series_mid > 0 {
            Some(self.fetch_up_card_name(series_mid, settings).await)
        } else {
            None
        };
        let mut all_items: Vec<BiliVideoItem> = Vec::new();
        let mut seen_bv: HashSet<String> = HashSet::new();
        let mut truncated = false;
        for page in 1..=MAX_SERIES_PAGES {
            if page >= 2 && !api_base_is_loopback(&self.endpoints.api_base) {
                tokio::time::sleep(COLLECTION_PAGE_DELAY).await;
            }
            let url = format!(
                "{}?mid={}&series_id={series_id}&only_normal=true&sort=desc&pn={page}&ps=30",
                api_url(&self.endpoints.api_base, "/x/series/archives"),
                series_mid
            );
            let payload = self.get_json(&url, &headers, None).await?;
            check_bili_api_code(&payload, "获取视频系列列表失败")?;
            let data = payload.get("data").cloned().unwrap_or(Value::Null);
            let archives = data
                .get("archives")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
            if archives.is_empty() {
                break;
            }
            let mut added = 0usize;
            for arc in &archives {
                let bvid = match arc.get("bvid").and_then(Value::as_str) {
                    Some(v) if !v.is_empty() => v.to_string(),
                    _ => continue,
                };
                if !seen_bv.insert(bvid.clone()) {
                    continue;
                }
                added += 1;
                all_items.push(BiliVideoItem {
                    source: "bilibili".to_string(),
                    bvid: bvid.clone(),
                    cid: json_to_i64(arc.get("cid")).max(0),
                    page: 1,
                    title: arc
                        .get("title")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    artist: artist.clone().unwrap_or_else(|| "B站UP主".to_string()),
                    cover: normalize_bili_media_url(
                        arc.get("pic").and_then(Value::as_str).unwrap_or(""),
                    ),
                    duration: json_to_i64(arc.get("duration")),
                    views: None,
                    mid: (series_mid > 0).then_some(series_mid),
                    is_priority: None,
                    source_url: format!("https://www.bilibili.com/video/{bvid}"),
                });
            }
            let total = json_to_i64(data.get("page").and_then(|p| p.get("total")));
            if added == 0 || archives.len() < 30 || (total > 0 && (all_items.len() as i64) >= total)
            {
                break;
            }
            if page == MAX_SERIES_PAGES && (total == 0 || (all_items.len() as i64) < total) {
                truncated = true;
            }
        }
        build_collection_resolve_result(
            &format!("bili_series_{series_id}"),
            "series",
            series_title.unwrap_or_else(|| format!("B站系列 {series_id}")),
            artist,
            None,
            all_items,
            truncated,
        )
    }

    /// 并发批量解析多条粘贴的视频链接 / BV 号 / 短链 / 合集链接（保序、受限并发 = 4）。
    pub async fn resolve_batch_inputs(
        &self,
        inputs: &[String],
        settings: &Settings,
    ) -> Result<ResolveResult, CoreError> {
        if inputs.is_empty() {
            return Err(CoreError::InvalidArgument(
                "未识别到有效的 B 站链接或 BV 号".to_string(),
            ));
        }
        let semaphore = Arc::new(Semaphore::new(4));
        let mut join_set: JoinSet<(usize, Result<Vec<ResolvedItem>, CoreError>)> = JoinSet::new();

        for (index, token) in inputs.iter().cloned().enumerate() {
            let sem = Arc::clone(&semaphore);
            let client = self.clone();
            let eff = settings.clone();
            join_set.spawn(async move {
                let _permit = sem.acquire_owned().await;
                let outcome = async {
                    if let Some(col_ref) = client.extract_collection_ref(&token).await {
                        let col = client.resolve_collection_ref(&col_ref, &eff).await?;
                        return Ok(col.items);
                    }
                    let parsed = client.extract_bvid_and_page(&token).await;
                    if parsed.bvid.is_some() || parsed.aid.is_some() {
                        let res = client
                            .resolve_view(parsed.bvid.as_deref(), parsed.aid, &eff)
                            .await?;
                        if let Some(req_page) = parsed.page {
                            let filtered: Vec<ResolvedItem> = res
                                .items
                                .iter()
                                .filter(|item| item.page == req_page)
                                .cloned()
                                .collect();
                            if !filtered.is_empty() {
                                return Ok(filtered);
                            }
                        }
                        return Ok(res.items);
                    }
                    Err(CoreError::InvalidArgument(format!("无法识别链接：{token}")))
                }
                .await;
                (index, outcome)
            });
        }

        let mut ordered: Vec<(usize, Vec<ResolvedItem>)> = Vec::new();
        let mut first_error: Option<CoreError> = None;
        while let Some(joined) = join_set.join_next().await {
            if let Ok((idx, res)) = joined {
                match res {
                    Ok(batch_items) => ordered.push((idx, batch_items)),
                    Err(err) => {
                        if first_error.is_none() {
                            first_error = Some(err);
                        }
                    }
                }
            }
        }
        ordered.sort_by_key(|(idx, _)| *idx);

        let mut merged_items: Vec<ResolvedItem> = Vec::new();
        let mut seen_key: HashSet<(String, i64, i64)> = HashSet::new();
        for (_, list) in ordered {
            for item in list {
                if seen_key.insert((item.bvid.clone(), item.cid, item.page)) {
                    merged_items.push(item);
                }
            }
        }

        if merged_items.is_empty() {
            return Err(first_error.unwrap_or_else(|| {
                CoreError::InvalidArgument("批量链接中未解析到任何有效 B 站视频".to_string())
            }));
        }

        let first_cover = merged_items
            .iter()
            .find(|i| !i.cover.is_empty())
            .map(|i| i.cover.clone())
            .unwrap_or_default();
        let title = format!("批量导入（共 {} 首曲目）", merged_items.len());
        let artist = format!("识别 {} 条链接", inputs.len());
        Ok(ResolveResult {
            title,
            artist,
            cover: first_cover,
            is_multi_part: merged_items.len() > 1,
            items: merged_items,
            collection_id: None,
            collection_kind: Some("batch".to_string()),
            season: None,
            truncated: first_error.is_some(),
        })
    }

    /// 拉取曲目对应的章节时间轴（官方 `view_points` 优先，简介时间戳兜底；多 P 精确匹配当前分 P 的 `cid` 与时长，`BW-021`）。
    pub async fn fetch_chapters_for_track(
        &self,
        track: &Track,
        settings: &Settings,
    ) -> Result<ChapterTimeline, CoreError> {
        if track.source != "bilibili" || track.bvid.is_empty() {
            return Err(CoreError::InvalidArgument(
                "仅支持 B 站视频拆分".to_string(),
            ));
        }
        let bvid = track.bvid.clone();
        let headers = self.request_headers(settings).await;
        let view_url = format!(
            "{}?bvid={}",
            api_url(&self.endpoints.api_base, "/x/web-interface/view"),
            python_quote(&bvid)
        );
        let view_payload = self.get_json(&view_url, &headers, None).await?;
        check_bili_api_code(&view_payload, "获取 B 站视频章节信息失败")?;
        let view_data = view_payload.get("data").cloned().unwrap_or(Value::Null);
        let pages = view_data
            .get("pages")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let matched_page = if !pages.is_empty() {
            if track.cid > 0 {
                pages
                    .iter()
                    .find(|p| json_to_i64(p.get("cid")) == track.cid)
                    .or_else(|| {
                        if track.page > 0 {
                            pages
                                .iter()
                                .find(|p| json_to_i64(p.get("page")) == track.page)
                        } else {
                            None
                        }
                    })
                    .or_else(|| pages.first())
            } else if track.page > 0 {
                pages
                    .iter()
                    .find(|p| json_to_i64(p.get("page")) == track.page)
                    .or_else(|| pages.first())
            } else {
                pages.first()
            }
        } else {
            None
        };

        let mut cid = track.cid;
        if cid <= 0 {
            cid = matched_page
                .map(|p| json_to_i64(p.get("cid")))
                .filter(|v| *v > 0)
                .unwrap_or_else(|| json_to_i64(view_data.get("cid")));
        }
        let part_duration = matched_page
            .map(|p| json_to_i64(p.get("duration")))
            .filter(|d| *d > 0);
        let total_duration = part_duration
            .or_else(|| {
                view_data
                    .get("duration")
                    .filter(|value| json_truthy(value))
                    .map(|value| json_to_i64(Some(value)))
                    .filter(|d| *d > 0)
            })
            .unwrap_or_else(|| track.duration.max(0));
        let description = view_data
            .get("desc")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let mut view_points: Vec<Value> = Vec::new();
        let params = string_params(&[
            ("bvid", bvid.clone()),
            ("cid", cid.to_string()),
        ]);
        if let Ok(payload) = self
            .get_wbi_json("/x/player/wbi/v2", &params, &headers, settings)
            .await
        {
            view_points = json_get(&payload, &["data", "view_points"])
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
        }
        let chapters = parse_chapters(&view_points, &description, total_duration);
        if chapters.len() < 2 {
            return Err(CoreError::InvalidArgument(
                "该视频没有官方章节或简介时间戳，无法自动拆分".to_string(),
            ));
        }
        Ok(ChapterTimeline {
            cid,
            total_duration,
            chapters,
        })
    }
}

fn parse_fav_or_season_medias(
    medias: &[Value],
    fallback_artist: Option<&str>,
) -> Vec<BiliVideoItem> {
    let mut items = Vec::new();
    for media in medias {
        let deleted = matches!(
            media.get("attr"),
            Some(Value::Number(number)) if number.as_f64() == Some(9.0)
        );
        if deleted {
            continue;
        }
        let bvid = match media.get("bvid").and_then(Value::as_str) {
            Some(value) if !value.is_empty() => value.to_string(),
            _ => continue,
        };
        let pic = normalize_bili_http_url(
            media
                .get("cover")
                .or_else(|| media.get("pic"))
                .and_then(Value::as_str)
                .unwrap_or(""),
        );
        let title = media
            .get("title")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        if title == "已失效视频" {
            continue;
        }
        let artist = truthy_string(
            media.get("upper").and_then(|upper| upper.get("name")),
            fallback_artist.unwrap_or("B站UP主"),
        );
        let duration = json_to_i64(media.get("duration"));
        let first_cid = media
            .get("ugc")
            .and_then(|ugc| ugc.get("first_cid"))
            .or_else(|| media.get("cid"))
            .map(|v| json_to_i64(Some(v)))
            .unwrap_or(0)
            .max(0);
        items.push(BiliVideoItem {
            source: "bilibili".to_string(),
            bvid: bvid.clone(),
            cid: first_cid,
            page: 1,
            title,
            artist,
            cover: pic,
            duration,
            views: None,
            mid: None,
            is_priority: None,
            source_url: format!("https://www.bilibili.com/video/{bvid}"),
        });
    }
    items
}

fn build_collection_resolve_result(
    collection_id: &str,
    collection_kind: &str,
    title: String,
    artist: Option<String>,
    cover: Option<String>,
    video_items: Vec<BiliVideoItem>,
    truncated: bool,
) -> Result<ResolveResult, CoreError> {
    if video_items.is_empty() {
        return Err(CoreError::InvalidArgument(
            "该合集或收藏夹为空，或其中的视频均已失效".to_string(),
        ));
    }
    let final_artist = artist
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            video_items
                .first()
                .map(|i| i.artist.clone())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_else(|| "B站UP主".to_string());
    let final_cover = cover
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            video_items
                .iter()
                .find(|i| !i.cover.is_empty())
                .map(|i| i.cover.clone())
        })
        .unwrap_or_default();

    let items: Vec<ResolvedItem> = video_items
        .into_iter()
        .enumerate()
        .map(|(idx, item)| ResolvedItem {
            source: "bilibili".to_string(),
            bvid: item.bvid,
            cid: item.cid,
            page: (idx as i64) + 1,
            title: item.title,
            artist: item.artist,
            album: Some(title.clone()),
            cover: if item.cover.is_empty() {
                final_cover.clone()
            } else {
                item.cover
            },
            duration: item.duration,
            source_url: item.source_url,
            collection_id: Some(collection_id.to_string()),
            collection_title: Some(title.clone()),
        })
        .collect();

    Ok(ResolveResult {
        title,
        artist: final_artist,
        cover: final_cover,
        is_multi_part: items.len() > 1,
        items,
        collection_id: Some(collection_id.to_string()),
        collection_kind: Some(collection_kind.to_string()),
        season: None,
        truncated,
    })
}

fn parse_ugc_season(
    season_val: &Value,
    fallback_artist: &str,
    fallback_cover: &str,
) -> Option<ResolvedSeason> {
    if !season_val.is_object() {
        return None;
    }
    let season_id = json_to_i64(season_val.get("id"));
    if season_id <= 0 {
        return None;
    }
    let season_title = season_val
        .get("title")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();
    let season_cover = season_val
        .get("cover")
        .and_then(Value::as_str)
        .map(normalize_bili_http_url)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| fallback_cover.to_string());
    let collection_id = format!("bili_season_{season_id}");
    let sections = season_val.get("sections").and_then(Value::as_array)?;

    let mut items: Vec<ResolvedItem> = Vec::new();
    let mut seen_bv: HashSet<String> = HashSet::new();
    for section in sections {
        let Some(episodes) = section.get("episodes").and_then(Value::as_array) else {
            continue;
        };
        for ep in episodes {
            let bvid = match ep.get("bvid").and_then(Value::as_str) {
                Some(v) if !v.is_empty() => v.to_string(),
                _ => continue,
            };
            if !seen_bv.insert(bvid.clone()) {
                continue;
            }
            let cid = json_to_i64(ep.get("cid")).max(0);
            let arc = ep.get("arc").cloned().unwrap_or(Value::Null);
            let ep_title = ep
                .get("title")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    arc.get("title")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                })
                .unwrap_or(&bvid)
                .to_string();
            let ep_cover = arc
                .get("pic")
                .and_then(Value::as_str)
                .map(normalize_bili_http_url)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| season_cover.clone());
            let duration = json_to_i64(
                arc.get("duration")
                    .or_else(|| ep.get("page").and_then(|p| p.get("duration"))),
            );
            let idx = (items.len() as i64) + 1;
            items.push(ResolvedItem {
                source: "bilibili".to_string(),
                bvid: bvid.clone(),
                cid,
                page: idx,
                title: ep_title,
                artist: fallback_artist.to_string(),
                album: Some(season_title.clone()),
                cover: ep_cover,
                duration,
                source_url: format!("https://www.bilibili.com/video/{bvid}"),
                collection_id: Some(collection_id.clone()),
                collection_title: Some(season_title.clone()),
            });
        }
    }
    if items.len() <= 1 {
        return None;
    }
    Some(ResolvedSeason {
        season_id,
        collection_id,
        title: season_title,
        artist: fallback_artist.to_string(),
        cover: season_cover,
        items,
    })
}

fn no_redirect_http_client() -> Option<&'static reqwest::Client> {
    static CLIENT: std::sync::OnceLock<Option<reqwest::Client>> = std::sync::OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .timeout(Duration::from_secs(10))
                .connect_timeout(Duration::from_secs(10))
                .redirect(reqwest::redirect::Policy::none())
                .build()
                .ok()
        })
        .as_ref()
}

fn format_reqwest_error(prefix: &str, err: &reqwest::Error) -> CoreError {
    let tag = if err.is_timeout() {
        "network timeout (请求超时)"
    } else if err.is_connect() {
        "network connect failed (网络连接失败)"
    } else {
        "network error (网络请求异常)"
    };
    CoreError::upstream(format!("{prefix} [{tag}]：{err}"))
}

fn now_epoch_sec() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

fn parse_stream_expires_at(url: &str, now_sec: i64) -> i64 {
    let fallback = now_sec.saturating_add(STREAM_CACHE_TTL.as_secs() as i64);
    if let Ok(parsed) = url::Url::parse(url) {
        for (k, v) in parsed.query_pairs() {
            if k.eq_ignore_ascii_case("deadline") {
                if let Ok(ts) = v.trim().parse::<i64>() {
                    if ts > now_sec {
                        return ts;
                    }
                }
            }
        }
    }
    fallback
}

fn is_substantially_truncated_ms(actual_ms: i64, full_ms: i64) -> bool {
    actual_ms > 0
        && full_ms > actual_ms
        && (full_ms - actual_ms) > 15_000
        && (actual_ms as i128) * 100 < (full_ms as i128) * 85
}

fn detect_playurl_is_preview(data_obj: &Value) -> bool {
    if data_obj.get("is_preview").map(json_truthy).unwrap_or(false)
        || data_obj
            .get("is_upower_preview")
            .map(json_truthy)
            .unwrap_or(false)
    {
        return true;
    }
    let vhead_preview = match data_obj.get("vhead") {
        Some(Value::Object(map)) => map
            .get("is_preview")
            .map(json_truthy)
            .unwrap_or_else(|| !map.is_empty()),
        Some(other) => json_truthy(other),
        None => false,
    };
    if vhead_preview {
        return true;
    }

    let timelength_ms = data_obj
        .get("timelength")
        .map(|value| json_to_i64(Some(value)))
        .unwrap_or(0);
    if timelength_ms <= 0 {
        return false;
    }

    let dash_obj = data_obj.get("dash").and_then(Value::as_object);
    let dash_has_streams = dash_obj.is_some_and(|map| {
        map.get("audio")
            .and_then(Value::as_array)
            .is_some_and(|arr| !arr.is_empty())
            || map
                .get("video")
                .and_then(Value::as_array)
                .is_some_and(|arr| !arr.is_empty())
    });

    if !dash_has_streams {
        if let Some(durl_items) = data_obj.get("durl").and_then(Value::as_array) {
            if !durl_items.is_empty() {
                let mut durl_total_ms: i64 = 0;
                let mut all_positive = true;
                for item in durl_items {
                    let seg_ms = item
                        .get("length")
                        .map(|value| json_to_i64(Some(value)))
                        .unwrap_or(0);
                    if seg_ms <= 0 {
                        all_positive = false;
                        break;
                    }
                    durl_total_ms = durl_total_ms.saturating_add(seg_ms);
                }
                if all_positive && is_substantially_truncated_ms(durl_total_ms, timelength_ms) {
                    return true;
                }
            }
        }
    }

    if let Some(dash_map) = dash_obj {
        if let Some(dash_dur_sec) = dash_map
            .get("duration")
            .map(|value| json_to_i64(Some(value)))
            .filter(|sec| *sec > 0)
        {
            let dash_dur_ms = dash_dur_sec.saturating_mul(1000);
            if is_substantially_truncated_ms(dash_dur_ms, timelength_ms) {
                return true;
            }
        }
    }

    false
}

fn is_allowed_short_link_url(parsed: &url::Url, allow_loopback: bool) -> bool {
    let scheme = parsed.scheme();
    let Some(host_raw) = parsed.host_str() else {
        return false;
    };
    let host = host_raw.trim_end_matches('.').to_ascii_lowercase();
    let is_loopback = matches!(host.as_str(), "127.0.0.1" | "localhost" | "::1" | "[::1]");
    if scheme == "http" && allow_loopback && is_loopback {
        return true;
    }
    if scheme != "https" && scheme != "http" {
        return false;
    }
    let matches_domain = |domain: &str| {
        host == domain
            || host
                .strip_suffix(domain)
                .is_some_and(|prefix| prefix.ends_with('.'))
    };
    matches_domain("b23.tv") || matches_domain("b22.top") || matches_domain("bilibili.com")
}

fn preserve_page_param(expanded: String, original_page: Option<i64>) -> String {
    let Some(page) = original_page.filter(|p| *p > 0) else {
        return expanded;
    };
    if super::extract_bvid_and_page_local(&expanded).page.is_some() {
        return expanded;
    }
    if let Ok(mut parsed) = url::Url::parse(&expanded) {
        parsed.query_pairs_mut().append_pair("p", &page.to_string());
        return parsed.to_string();
    }
    expanded
}

fn has_v_voucher(payload: &Value) -> bool {
    json_get(payload, &["data", "v_voucher"])
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty())
}

fn check_bili_api_code(payload: &Value, default_msg: &str) -> Result<(), CoreError> {
    let code = payload.get("code").map(|value| json_to_i64(Some(value)));
    if code == Some(0) {
        return Ok(());
    }
    let message = payload
        .get("message")
        .and_then(Value::as_str)
        .filter(|text| !text.trim().is_empty())
        .unwrap_or(default_msg);
    match code {
        Some(-101) => Err(CoreError::unauthorized(format!(
            "{message} (code=-101)，请重新登录 B 站账号"
        ))),
        Some(-404) | Some(62002) | Some(62004) => Err(CoreError::not_found(format!(
            "{message} (code={})",
            code.unwrap()
        ))),
        Some(-10403) => Err(CoreError::upstream(format!(
            "{message} (code=-10403)，该内容受地区、版权或大会员权限限制"
        ))),
        Some(-352) | Some(-412) => Err(CoreError::upstream(format!(
            "{message} (code={})，请先登录 B 站账号或稍后重试",
            code.unwrap()
        ))),
        Some(-799) => Err(CoreError::upstream(format!(
            "{message} (code=-799)，请求过于频繁，请稍后重试"
        ))),
        Some(c) => Err(CoreError::upstream(format!("{message} (code={c})"))),
        None => Err(CoreError::upstream(default_msg.to_string())),
    }
}

fn accept_quality_values(data_obj: &Value) -> Vec<Value> {
    match data_obj.get("accept_quality").and_then(Value::as_array) {
        Some(values) if !values.is_empty() => values.clone(),
        _ => vec![json!(112), json!(80), json!(64), json!(32), json!(16)],
    }
}

fn build_qualities(data_obj: &Value, accept_q: &[Value]) -> Vec<QualityOption> {
    let accept_desc: Vec<Value> = match data_obj.get("accept_description").and_then(Value::as_array) {
        Some(values) if !values.is_empty() => values.clone(),
        _ => Vec::new(),
    };
    accept_q
        .iter()
        .enumerate()
        .map(|(index, value)| {
            let qn = json_to_i64(Some(value));
            if let Some((label, vip)) = qn_label(qn) {
                QualityOption {
                    qn,
                    label: label.to_string(),
                    vip,
                }
            } else {
                let label = accept_desc
                    .get(index)
                    .and_then(Value::as_str)
                    .map(str::to_string)
                    .unwrap_or_else(|| format!("{qn}P"));
                QualityOption {
                    qn,
                    label,
                    vip: qn >= 112,
                }
            }
        })
        .collect()
}

fn active_qn(data_obj: &Value, accept_q: &[Value]) -> i64 {
    if let Some(value) = data_obj.get("quality").filter(|value| json_truthy(value)) {
        json_to_i64(Some(value))
    } else if let Some(first) = accept_q.first() {
        json_to_i64(Some(first))
    } else {
        80
    }
}

fn push_unique_url(out: &mut Vec<String>, candidate: &str) {
    let trimmed = candidate.trim();
    if !trimmed.is_empty() && !out.iter().any(|existing| existing == trimmed) {
        out.push(trimmed.to_string());
    }
}

fn pick_stream_urls(stream: &Value) -> Option<(String, Vec<String>)> {
    let mut urls = Vec::new();
    for key in ["baseUrl", "base_url"] {
        if let Some(url) = stream.get(key).and_then(Value::as_str) {
            push_unique_url(&mut urls, url);
        }
    }
    for key in ["backupUrl", "backup_url"] {
        if let Some(backup) = stream.get(key).and_then(Value::as_array) {
            for item in backup {
                if let Some(url) = item.as_str() {
                    push_unique_url(&mut urls, url);
                }
            }
        }
    }
    if urls.is_empty() {
        return None;
    }
    let primary = urls.remove(0);
    Some((primary, urls))
}

fn pick_durl_urls(item: &Value) -> Option<(String, Vec<String>)> {
    let mut urls = Vec::new();
    if let Some(url) = item.get("url").and_then(Value::as_str) {
        push_unique_url(&mut urls, url);
    }
    for key in ["backup_url", "backupUrl"] {
        if let Some(backup) = item.get(key).and_then(Value::as_array) {
            for entry in backup {
                if let Some(url) = entry.as_str() {
                    push_unique_url(&mut urls, url);
                }
            }
        }
    }
    if urls.is_empty() {
        return None;
    }
    let primary = urls.remove(0);
    Some((primary, urls))
}

fn video_codec_rank(video: &Value) -> i32 {
    let codecs = video
        .get("codecs")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_lowercase();
    let codec_id = video
        .get("codecid")
        .or_else(|| video.get("codec_id"))
        .map(|value| json_to_i64(Some(value)))
        .unwrap_or(0);
    if codecs.starts_with("avc") {
        0
    } else if codecs.starts_with("hvc") || codecs.starts_with("hev") {
        1
    } else if codec_id == 7 {
        0
    } else if codec_id == 12 {
        1
    } else {
        2
    }
}

fn parse_nav_profile(payload: &Value) -> Option<BiliUserProfile> {
    let data = payload.get("data")?;
    if !data
        .get("isLogin")
        .map(json_truthy)
        .unwrap_or(false)
    {
        return None;
    }
    let face_raw = data.get("face").and_then(Value::as_str).unwrap_or("").trim();
    let face = normalize_bili_media_url(face_raw);
    let mid = data.get("mid").cloned().unwrap_or(Value::Null);
    let uname = truthy_string(data.get("uname"), "B站用户");
    let vip_status = json_to_i64(data.get("vipStatus"));
    let vip_label = data
        .get("vip_label")
        .and_then(|label| label.get("text"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let level = data
        .get("level_info")
        .and_then(|info| info.get("current_level"))
        .map(|value| json_to_i64(Some(value)))
        .unwrap_or(0);
    Some(BiliUserProfile {
        mid,
        uname,
        face,
        vip_status,
        vip_label,
        level,
    })
}

fn parse_set_cookie_pair(header: &str) -> Option<(String, String)> {
    let first = header.split(';').next()?.trim();
    let (name, value) = first.split_once('=')?;
    let name = name.trim();
    if name.is_empty() {
        return None;
    }
    Some((name.to_string(), value.trim().to_string()))
}

fn value_to_uid(value: &Value) -> Option<String> {
    match value {
        Value::String(text) if !text.is_empty() => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        _ => None,
    }
}

fn favorite_uid(settings: &Settings) -> Option<String> {
    if !settings.dede_user_id.is_empty() {
        return Some(settings.dede_user_id.clone());
    }
    let user_mid = settings.user.as_ref()?.get("mid")?;
    if json_truthy(user_mid) {
        value_to_uid(user_mid)
    } else {
        None
    }
}

/// `api_base` 是否为本机回环端点（本地 Mock 测试不做翻页退避）。
fn api_base_is_loopback(api_base: &str) -> bool {
    let Ok(parsed) = url::Url::parse(api_base) else {
        return false;
    };
    let Some(host) = parsed.host_str() else {
        return false;
    };
    let host = host.trim_matches(['[', ']']);
    host.eq_ignore_ascii_case("localhost")
        || host
            .parse::<std::net::IpAddr>()
            .map(|ip| ip.is_loopback())
            .unwrap_or(false)
}

fn strip_html_tags(input: &str) -> String {
    static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let regex = RE.get_or_init(|| regex::Regex::new(r"<[^>]+>").expect("HTML 标签正则合法"));
    regex.replace_all(input, "").into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::bilibili::extract_bvid_and_page_local;
    use crate::test_support::{MockResponse, MockServer};
    use serde_json::json;

    fn test_settings() -> Settings {
        Settings {
            sessdata: "placeholder-sess".to_string(),
            bili_jct: "placeholder-jct".to_string(),
            dede_user_id: "123456".to_string(),
            buvid3: "placeholder-buvid3infoc".to_string(),
            ..Settings::default()
        }
    }

    fn nav_payload() -> Value {
        json!({
            "code": 0,
            "data": {
                "isLogin": true,
                "mid": 123456,
                "uname": "测试用户",
                "face": "http://i0.hdslb.com/face.jpg",
                "vipStatus": 1,
                "vip_label": {"text": "年度大会员"},
                "level_info": {"current_level": 5},
                "wbi_img": {
                    "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                    "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
                }
            }
        })
    }

    #[test]
    fn request_headers_build_cookie_and_redact_debug() {
        let settings = test_settings();
        let headers = build_request_headers(&settings);
        assert_eq!(headers.user_agent, BILI_USER_AGENT);
        assert_eq!(headers.referer, BILI_REFERER);
        assert_eq!(headers.origin, BILI_ORIGIN);
        assert!(headers
            .cookie
            .contains("buvid3=placeholder-buvid3infoc"));
        assert!(headers.cookie.contains("SESSDATA=placeholder-sess"));
        assert!(headers.cookie.contains("bili_jct=placeholder-jct"));
        assert!(headers.cookie.contains("DedeUserID=123456"));
        let rendered = format!("{headers:?}");
        assert!(!rendered.contains("placeholder-sess"));
        assert!(!rendered.contains("placeholder-jct"));
        assert!(rendered.contains("cookie_present: true"));

        let full_cookie = Settings {
            sessdata: "SESSDATA=placeholder-full; bili_jct=placeholder-jct2".to_string(),
            ..Settings::default()
        };
        let headers = build_request_headers(&full_cookie);
        assert!(headers
            .cookie
            .contains("SESSDATA=placeholder-full; bili_jct=placeholder-jct2"));
    }

    #[test]
    fn qr_poll_debug_and_api_value_redact_cookies() {
        let poll = QrLoginPoll {
            status: "success".to_string(),
            message: "登录成功".to_string(),
            sessdata: Some("placeholder-sess".to_string()),
            bili_jct: Some("placeholder-jct".to_string()),
            dede_user_id: Some("123456".to_string()),
        };
        let rendered = format!("{poll:?}");
        assert!(!rendered.contains("placeholder-sess"));
        assert!(!rendered.contains("placeholder-jct"));
        let api = poll.to_api_value(Some(json!({"mid": 1})));
        assert_eq!(api["status"], "success");
        assert_eq!(api["user"]["mid"], 1);
        let failed = QrLoginPoll::simple("waiting", "等待");
        assert!(failed.to_api_value(None).get("user").is_none());
    }

    #[tokio::test]
    async fn wbi_mixin_key_is_fetched_once_and_cached() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let endpoints = BiliEndpoints::new(server.base_url("/bili"), server.base_url("/passport"));
        let client = BiliClient::with_endpoints(endpoints).unwrap();
        let settings = test_settings();

        let key1 = client.get_wbi_mixin_key(&settings).await.unwrap();
        let key2 = client.get_wbi_mixin_key(&settings).await.unwrap();
        assert_eq!(key1, "ea1db124af3c7062474693fa704f4ff8");
        assert_eq!(key1, key2);
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 1);
    }

    #[tokio::test]
    async fn fetch_up_card_name_reads_nickname_and_falls_back_on_failure() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/card" => {
                let mid = req.query_param("mid").unwrap_or_default();
                if mid == "123456789" {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"card": {"name": " 测试UP昵称 "}}
                    }))
                } else if mid == "222222222" {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"card": {"name": "   "}}
                    }))
                } else {
                    MockResponse::text(500, "upstream error")
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        assert_eq!(
            client.fetch_up_card_name(123456789, &settings).await,
            "测试UP昵称"
        );
        // 空昵称与上游 500 均回退为 `UP {mid}`。
        assert_eq!(
            client.fetch_up_card_name(222222222, &settings).await,
            "UP 222222222"
        );
        assert_eq!(
            client.fetch_up_card_name(333333333, &settings).await,
            "UP 333333333"
        );
        assert_eq!(server.count_path("/bili/x/web-interface/card"), 3);
    }

    #[tokio::test]
    async fn short_link_expansion_follows_redirect_and_extracts_bv() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/short" => MockResponse {
                status: 302,
                headers: vec![(
                    "Location".to_string(),
                    "/video/BV1xx411c7mD/?p=2".to_string(),
                )],
                body: Vec::new(),
            },
            "/video/BV1xx411c7mD/" => MockResponse::text(200, "ok"),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let expanded = client
            .expand_short_link(&format!("{}/short", server.origin()))
            .await
            .unwrap();
        assert_eq!(
            expanded,
            format!("{}/video/BV1xx411c7mD/?p=2", server.origin())
        );
        let parsed = extract_bvid_and_page_local(&expanded);
        assert_eq!(parsed.bvid.as_deref(), Some("BV1xx411c7mD"));
        assert_eq!(parsed.page, Some(2));
        assert_eq!(server.count_path("/short"), 1);
        assert_eq!(
            server.count_path("/video/BV1xx411c7mD/"),
            0,
            "Policy::none() 仅读取 Location 头，不得下载目标 HTML 页面"
        );

        // 非短链输入按本地规则解析。
        let local = client.extract_bvid_and_page("BV1xx411c7mD").await;
        assert_eq!(local.bvid.as_deref(), Some("BV1xx411c7mD"));
    }

    #[tokio::test]
    async fn resolve_view_handles_single_and_multi_part() {
        let server = MockServer::start(|req| {
            let bvid = req.query_param("bvid").unwrap_or_default();
            if bvid == "BV1multi000001" {
                MockResponse::json(json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1multi000001",
                        "title": "合集",
                        "pic": "http://i0.hdslb.com/cover.jpg",
                        "owner": {"name": "UP主"},
                        "pages": [
                            {"page": 1, "cid": 101, "part": "第一首", "duration": 200},
                            {"page": 2, "cid": 102, "part": "", "duration": 180}
                        ]
                    }
                }))
            } else {
                MockResponse::json(json!({
                    "code": 0,
                    "data": {
                        "bvid": "BV1xx411c7mD",
                        "title": "单曲",
                        "pic": "https://i0.hdslb.com/cover.jpg",
                        "owner": {"name": "UP主"},
                        "cid": 999,
                        "duration": 210,
                        "pages": []
                    }
                }))
            }
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let single = client
            .resolve_view(Some("BV1xx411c7mD"), None, &settings)
            .await
            .unwrap();
        assert_eq!(single.title, "单曲");
        assert_eq!(single.cover, "https://i0.hdslb.com/cover.jpg");
        assert!(!single.is_multi_part);
        assert_eq!(single.items.len(), 1);
        assert_eq!(single.items[0].cid, 999);
        assert_eq!(single.items[0].page, 1);
        assert_eq!(single.items[0].album, None);

        let multi = client
            .resolve_view(Some("BV1multi000001"), None, &settings)
            .await
            .unwrap();
        assert!(multi.is_multi_part);
        assert_eq!(multi.items.len(), 2);
        assert_eq!(multi.items[0].title, "第一首");
        assert_eq!(multi.items[0].album.as_deref(), Some("合集"));
        assert_eq!(multi.items[1].title, "合集 (P2)");
        assert_eq!(
            multi.items[1].source_url,
            "https://www.bilibili.com/video/BV1multi000001?p=2"
        );
    }

    fn audio_fixture() -> Value {
        json!({
            "code": 0,
            "data": {
                "quality": 80,
                "accept_quality": [112, 80, 64, 32, 16],
                "accept_description": ["1080P 高码率", "1080P 高清", "720P 准高清", "480P 标清", "360P 流畅"],
                "dash": {
                    "audio": [
                        {"id": 30280, "bandwidth": 192000, "baseUrl": "https://cdn.invalid/192.m4a"},
                        {"id": 30232, "bandwidth": 132000, "baseUrl": "https://cdn.invalid/132.m4a"},
                        {"id": 30216, "bandwidth": 64000, "baseUrl": "https://cdn.invalid/64.m4a"}
                    ],
                    "flac": {"audio": {"id": 30251, "bandwidth": 300000, "baseUrl": "https://cdn.invalid/flac.m4a"}},
                    "dolby": {"audio": [{"id": 30250, "bandwidth": 256000, "baseUrl": "https://cdn.invalid/dolby.m4a"}]}
                }
            }
        })
    }

    #[tokio::test]
    async fn audio_resolution_prefers_hires_dolby_and_respects_quality_tiers() {
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => MockResponse::json(audio_fixture()),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let hires = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(hires.url, "https://cdn.invalid/flac.m4a");
        assert_eq!(hires.quality, "Hi-Res FLAC · 300k");
        assert_eq!(hires.ext, ".hires.m4a");
        assert_eq!(hires.mime, "audio/mp4");
        assert!(hires.has_flac);
        assert_eq!(hires.active_qn, 80);
        assert_eq!(hires.qualities.len(), 5);
        assert_eq!(hires.qualities[0].qn, 112);
        assert!(hires.qualities[0].vip);
        assert_eq!(hires.qualities[1].label, "1080P 高清");
        assert!(!hires.qualities[1].vip);
        assert_eq!(hires.bitrate, 300);

        // 缓存命中：第二次同参数不再请求 playurl。
        let playurl_count = server.count_path("/bili/x/player/wbi/playurl");
        let _again = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(server.count_path("/bili/x/player/wbi/playurl"), playurl_count);

        // qn=80 排除 Hi-Res/Dolby，选择普通 AAC 最高码率。
        let standard = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 80, true, &settings)
            .await
            .unwrap();
        assert_eq!(standard.url, "https://cdn.invalid/192.m4a");
        assert_eq!(standard.quality, "AAC 192k");
        assert_eq!(standard.ext, ".m4a");

        // qn=64 取次低码率（132k）。
        let mid = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 64, true, &settings)
            .await
            .unwrap();
        assert_eq!(mid.url, "https://cdn.invalid/132.m4a");

        // qn=16 取最低码率（64k）。
        let low = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 16, true, &settings)
            .await
            .unwrap();
        assert_eq!(low.url, "https://cdn.invalid/64.m4a");

        // 关闭 Hi-Res 时 qn=0 走普通优先级（30280 192k）。
        let no_hires = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 0, false, &settings)
            .await
            .unwrap();
        assert_eq!(no_hires.url, "https://cdn.invalid/192.m4a");
        assert!(no_hires.has_flac);
    }

    #[tokio::test]
    async fn audio_resolution_falls_back_to_durl_payload() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => MockResponse::json(json!({
                "code": 0,
                "data": {
                    "quality": 80,
                    "accept_quality": [80, 64],
                    "durl": [{"url": "https://cdn.invalid/durl.mp4", "backup_url": ["https://cdn.invalid/backup.mp4"]}]
                }
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();
        let info = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(info.url, "https://cdn.invalid/durl.mp4");
        assert!(!info.has_flac);
        assert_eq!(info.qualities.len(), 2);
    }

    #[tokio::test]
    async fn video_resolution_prefers_avc_over_higher_bandwidth_hevc() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => MockResponse::json(json!({
                "code": 0,
                "data": {
                    "dash": {
                        "video": [
                            {"id": 80, "codecs": "hev1.1.6.L120.90", "codecid": 12, "bandwidth": 3000000, "baseUrl": "https://cdn.invalid/hevc.m4s"},
                            {"id": 80, "codecs": "avc1.640032", "codecid": 7, "bandwidth": 2000000, "baseUrl": "https://cdn.invalid/avc.m4s"},
                            {"id": 64, "codecs": "avc1.64001f", "codecid": 7, "bandwidth": 1000000, "baseUrl": "https://cdn.invalid/720.m4s"}
                        ]
                    }
                }
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let best = client
            .resolve_video_url("BV1xx411c7mD", 12345, 0, &settings)
            .await
            .unwrap();
        assert_eq!(best.qn, 80);
        assert_eq!(best.url, "https://cdn.invalid/avc.m4s");
        assert_eq!(best.codecs, "avc1.640032");

        let capped = client
            .resolve_video_url("BV1xx411c7mD", 12345, 64, &settings)
            .await
            .unwrap();
        assert_eq!(capped.qn, 64);
        assert_eq!(capped.url, "https://cdn.invalid/720.m4s");
    }

    #[tokio::test]
    async fn ensure_cid_resolves_zero_cid_matching_page_and_defends_playurl_entry() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/view" => MockResponse::json(json!({
                "code": 0,
                "data": {
                    "bvid": "BV1multi000001",
                    "title": "多P合集",
                    "pic": "https://i0.hdslb.com/cover.jpg",
                    "owner": {"name": "JLRS-LeoFM"},
                    "pages": [
                        {"page": 1, "cid": 11111, "part": "P1", "duration": 200},
                        {"page": 2, "cid": 22222, "part": "P2", "duration": 300}
                    ]
                }
            })),
            "/bili/x/player/wbi/playurl" => {
                let cid = req.query_param("cid").unwrap_or_default();
                if cid == "0" || cid.is_empty() {
                    MockResponse::json(json!({"code": -400, "message": "请求错误"}))
                } else {
                    MockResponse::json(audio_fixture())
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        // ensure_cid 优先按 page 匹配，不存在的 page 回退首个有效项。
        assert_eq!(
            client
                .ensure_cid("BV1multi000001", 0, 2, &settings)
                .await
                .unwrap(),
            22222
        );
        assert_eq!(
            client
                .ensure_cid("BV1multi000001", 0, 99, &settings)
                .await
                .unwrap(),
            11111
        );
        assert_eq!(
            client
                .ensure_cid("BV1multi000001", 55555, 1, &settings)
                .await
                .unwrap(),
            55555
        );
        assert!(matches!(
            client.ensure_cid("", 0, 1, &settings).await,
            Err(CoreError::InvalidArgument(_))
        ));

        // resolve_audio_url 入口防御 cid=0，自动补齐后不再把 cid=0 发给 playurl。
        let info = client
            .resolve_audio_url("BV1multi000001", 0, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(info.url, "https://cdn.invalid/flac.m4a");
        let playurl_reqs = server
            .requests()
            .into_iter()
            .filter(|req| req.path_only == "/bili/x/player/wbi/playurl")
            .collect::<Vec<_>>();
        assert_eq!(playurl_reqs.len(), 1);
        assert_eq!(playurl_reqs[0].query_param("cid").as_deref(), Some("11111"));
    }

    #[tokio::test]
    async fn resolve_audio_url_retries_once_on_stale_wbi_key() {
        use std::sync::atomic::{AtomicUsize, Ordering};
        let playurl_calls = std::sync::Arc::new(AtomicUsize::new(0));
        let playurl_calls_for_mock = playurl_calls.clone();
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => {
                let attempt = playurl_calls_for_mock.fetch_add(1, Ordering::SeqCst);
                if attempt == 0 {
                    MockResponse::json(json!({"code": -403, "message": "访问权限不足"}))
                } else {
                    MockResponse::json(audio_fixture())
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        // 预置过期 WBI key。
        client.wbi_cache().set("stale_wbi_mixin_key_0123456789ab".to_string());
        assert!(client.wbi_cache().has_valid_key());

        let info = client
            .resolve_audio_url("BV1xx411c7mD", 12345, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(info.url, "https://cdn.invalid/flac.m4a");
        assert_eq!(playurl_calls.load(Ordering::SeqCst), 2);
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 1);
        assert_eq!(
            client.wbi_cache().get().as_deref(),
            Some("ea1db124af3c7062474693fa704f4ff8")
        );
    }

    #[tokio::test]
    async fn qr_login_create_and_poll_extract_cookies() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/passport/x/passport-login/web/qrcode/generate" => MockResponse::json(json!({
                "code": 0,
                "data": {"url": "https://passport.bilibili.com/h5-app/passport/login/scan?navhide=1", "qrcode_key": "qr-key-placeholder"}
            })),
            "/passport/x/passport-login/web/qrcode/poll" => {
                let key = req.query_param("qrcode_key").unwrap_or_default();
                match key.as_str() {
                    "waiting" => MockResponse::json(json!({"code": 0, "data": {"code": 86101}})),
                    "scanned" => MockResponse::json(json!({"code": 0, "data": {"code": 86090}})),
                    "expired" => MockResponse::json(json!({"code": 0, "data": {"code": 86038}})),
                    "bad" => MockResponse::json(json!({"code": -400, "message": "请求错误"})),
                    "nocookie" => MockResponse::json(json!({"code": 0, "data": {"code": 0, "url": ""}})),
                    _ => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "code": 0,
                            "url": "https://passport.biligame.com/x/passport-login/web/crossDomain?DedeUserID=777&bili_jct=placeholder-jct&gourl=https%3A%2F%2Fwww.bilibili.com"
                        }
                    }))
                    .with_header("Set-Cookie", "SESSDATA=placeholder-sess; Path=/; HttpOnly")
                    .with_header("Set-Cookie", "bili_jct=placeholder-jct-cookie; Path=/")
                    .with_header("Set-Cookie", "DedeUserID=777; Path=/"),
                }
            }
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();

        let qr = client.create_qr_login().await.unwrap();
        assert_eq!(qr.qrcode_key, "qr-key-placeholder");
        assert!(qr.svg.contains("<svg"));
        assert!(qr.svg.contains("</svg>"));
        assert!(qr.svg_data_url().starts_with("data:image/svg+xml;charset=utf-8,"));

        let waiting = client.poll_qr_login("waiting").await.unwrap();
        assert_eq!(waiting.status, "waiting");
        assert_eq!(waiting.message, "请使用 Bilibili 手机 App 扫码");
        let scanned = client.poll_qr_login("scanned").await.unwrap();
        assert_eq!(scanned.status, "scanned");
        let expired = client.poll_qr_login("expired").await.unwrap();
        assert_eq!(expired.status, "expired");
        let bad = client.poll_qr_login("bad").await.unwrap();
        assert_eq!(bad.status, "error");
        assert_eq!(bad.message, "请求错误");
        let no_cookie = client.poll_qr_login("nocookie").await.unwrap();
        assert_eq!(no_cookie.status, "error");

        let success = client.poll_qr_login("ok").await.unwrap();
        assert!(success.is_success());
        assert_eq!(success.message, "登录成功");
        assert_eq!(success.sessdata.as_deref(), Some("placeholder-sess"));
        // 权威 Set-Cookie 优先，不被跳转 URL 同名参数覆写。
        assert_eq!(success.bili_jct.as_deref(), Some("placeholder-jct-cookie"));
        assert_eq!(success.dede_user_id.as_deref(), Some("777"));
        let mut settings = Settings::default();
        assert!(success.apply_to_settings(&mut settings));
        assert_eq!(settings.sessdata, "placeholder-sess");
        assert_eq!(settings.bili_jct, "placeholder-jct-cookie");
        assert_eq!(settings.dede_user_id, "777");
        let poll_requests = server
            .requests()
            .into_iter()
            .filter(|req| req.path_only.ends_with("/poll"))
            .count();
        assert_eq!(poll_requests, 6);
    }

    #[tokio::test]
    async fn fetch_user_profile_and_cookie_verification_work() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => {
                let cookie = req.header("Cookie").unwrap_or("");
                if cookie.contains("SESSDATA=valid-placeholder") {
                    MockResponse::json(nav_payload())
                } else {
                    MockResponse::json(json!({"code": -101, "message": "账号未登录", "data": {"isLogin": false}}))
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let mut settings = test_settings();
        settings.sessdata = "valid-placeholder".to_string();
        let profile = client
            .fetch_user_profile(&settings)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(profile.mid, json!(123456));
        assert_eq!(profile.uname, "测试用户");
        assert_eq!(profile.face, "https://i0.hdslb.com/face.jpg");
        assert_eq!(profile.vip_status, 1);
        assert_eq!(profile.vip_label, "年度大会员");
        assert_eq!(profile.level, 5);
        assert_eq!(
            profile.to_value(),
            json!({
                "mid": 123456,
                "uname": "测试用户",
                "face": "https://i0.hdslb.com/face.jpg",
                "vipStatus": 1,
                "vipLabel": "年度大会员",
                "level": 5
            })
        );

        let empty_settings = Settings::default();
        assert!(client
            .fetch_user_profile(&empty_settings)
            .await
            .unwrap()
            .is_none());

        let cookie_login = client
            .verify_cookie_login(
                "Cookie: SESSDATA=valid-placeholder; bili_jct=placeholder-jct; DedeUserID=123456",
            )
            .await
            .unwrap();
        assert_eq!(cookie_login.sessdata, "valid-placeholder");
        assert_eq!(cookie_login.bili_jct.as_deref(), Some("placeholder-jct"));
        cookie_login.apply_to_settings(&mut settings);
        assert_eq!(settings.sessdata, "valid-placeholder");
        assert_eq!(
            settings.user.as_ref().unwrap()["uname"],
            json!("测试用户")
        );
        let debugged = format!("{cookie_login:?}");
        assert!(!debugged.contains("valid-placeholder"));
        assert!(!debugged.contains("placeholder-jct"));

        let invalid = client
            .verify_cookie_login("SESSDATA=invalid-placeholder")
            .await
            .unwrap_err();
        assert!(matches!(invalid, CoreError::Unauthorized(_)));

        let empty = client
            .verify_cookie_login("buvid3=x; foo=y")
            .await
            .unwrap_err();
        assert!(matches!(empty, CoreError::InvalidArgument(_)));
    }

    #[tokio::test]
    async fn search_merges_priority_ups_and_global_results() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/wbi/search/type" => {
                // 每条搜索若需要回退逻辑，使用独立 mock 路由区分不了，统一返回全站数据。
                MockResponse::json(json!({
                    "code": 0,
                    "data": {
                        "result": [
                            {"bvid": "BV1xx411c7mD", "title": "<em class=\"keyword\">晴天</em> &amp; 周杰伦", "author": "全站UP", "pic": "//i0.hdslb.com/a.jpg", "duration": "3:45", "play": "12345"},
                            {"bvid": "BV1global00002", "title": "雨天", "author": "全站UP2", "pic": "http://i0.hdslb.com/b.jpg", "duration": 200, "play": 20},
                            {"bvid": "BV1up00000001", "title": "晴天 周杰伦 全站版", "author": "UP1", "duration": 240, "play": 7777}
                        ]
                    }
                }))
            }
            "/bili/x/space/wbi/arc/search" => {
                let mid = req.query_param("mid").unwrap_or_default();
                if mid == "1" {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"list": {"vlist": [
                            {"bvid": "BV1up00000001", "title": "晴天 周杰伦", "author": "UP1", "pic": "//i0.hdslb.com/up1.jpg", "length": "4:00", "play": 1000},
                            {"bvid": "BV1up00000002", "title": "无关视频", "author": "UP1", "length": 240, "play": 10}
                        ]}}
                    }))
                } else {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"list": {"vlist": [
                            {"bvid": "BV1up00000003", "title": "晴天 周杰伦 翻唱", "author": "UP2", "length": "5:00", "play": 3000}
                        ]}}
                    }))
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let mut settings = test_settings();
        settings.priority_ups = vec![
            crate::library::PriorityUp { mid: 1, name: "UP1".to_string(), tag: "t".to_string() },
            crate::library::PriorityUp { mid: 2, name: "UP2".to_string(), tag: "t".to_string() },
        ];

        let result = client
            .search_music("晴天 周杰伦", 1, "totalrank", &settings)
            .await
            .unwrap();
        assert_eq!(result.query, "晴天 周杰伦");
        assert_eq!(result.order, "totalrank");
        // UP 批次被 concatenate + 去重 + 全局补全，且无关条目被 matches_search_query 过滤。
        let bvids: Vec<&str> = result.items.iter().map(|item| item.bvid.as_str()).collect();
        assert!(bvids.contains(&"BV1up00000001"));
        assert!(bvids.contains(&"BV1up00000003"));
        assert!(!bvids.contains(&"BV1up00000002"));
        assert!(bvids.contains(&"BV1xx411c7mD"));
        // 搜索标题 HTML 标签与实体已清理、协议相对封面补 https。
        let global_item = result
            .items
            .iter()
            .find(|item| item.bvid == "BV1xx411c7mD")
            .unwrap();
        assert_eq!(global_item.title, "晴天 & 周杰伦");
        assert_eq!(global_item.cover, "https://i0.hdslb.com/a.jpg");
        assert_eq!(global_item.duration, 225);
        let up_item = result
            .items
            .iter()
            .find(|item| item.bvid == "BV1up00000001")
            .unwrap();
        assert_eq!(up_item.mid, Some(1));
        assert_eq!(up_item.is_priority, Some(true));
        assert_eq!(up_item.views, Some(1000));

        // click 排序：标记优先 UP 并按照播放量降序。
        let click = client
            .search_music("晴天 周杰伦", 1, "click", &settings)
            .await
            .unwrap();
        assert_eq!(click.order, "click");
        let views: Vec<i64> = click
            .items
            .iter()
            .map(|item| item.views.unwrap_or(0))
            .collect();
        let mut sorted = views.clone();
        sorted.sort_by(|a, b| b.cmp(a));
        assert_eq!(views, sorted);
        // 全站结果中的优先 UP 视频被标记 isPriority。
        let priority_global = click
            .items
            .iter()
            .find(|item| item.bvid == "BV1up00000001")
            .unwrap();
        assert_eq!(priority_global.is_priority, Some(true));
        assert_eq!(priority_global.views, Some(7777));

        // 空关键词返回参数错误。
        assert!(matches!(
            client.search_music("  ", 1, "totalrank", &settings).await,
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[tokio::test]
    async fn recommend_modes_cover_priority_ups_hires_and_for_you() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/space/wbi/arc/search" => {
                let mid = req.query_param("mid").unwrap_or_default();
                let bvid = if mid == "1" { "BV1up00000001" } else { "BV1up00000002" };
                let title = if mid == "1" { "晴天" } else { "夜曲" };
                MockResponse::json(json!({
                    "code": 0,
                    "data": {"list": {"vlist": [
                        {"bvid": bvid, "title": title, "author": "UP", "length": "4:00", "play": 100},
                        {"bvid": format!("{bvid}short"), "title": "短片段", "author": "UP", "length": "0:30", "play": 100}
                    ]}}
                }))
            }
            "/bili/x/web-interface/wbi/search/type" => MockResponse::json(json!({
                "code": 0,
                "data": {"result": [
                    {"bvid": "BV1pure0000001", "title": "好听的歌", "author": "歌手", "duration": "4:00", "play": 10},
                    {"bvid": "BV1noise000001", "title": "【盘点】100首经典", "author": "合集号", "duration": "4:00", "play": 10},
                    {"bvid": "BV1long0000001", "title": "超长歌单", "author": "歌手", "duration": "12:00", "play": 10}
                ]}
            })),
            "/bili/x/web-interface/region/feed/rcmd" => MockResponse::json(json!({
                "code": 0,
                "data": {"archives": [
                    {"bvid": "BV1feed0000001", "title": "推荐单曲", "duration": 210, "cover": "http://i0.hdslb.com/f.jpg", "author": {"name": "音乐UP"}, "stat": {"view": 999}, "cid": 88},
                    {"bvid": "BV1feed0000002", "title": "盘点合集", "duration": 210, "cover": "https://i0.hdslb.com/f2.jpg", "author": {"name": "音乐UP"}, "stat": {"view": 1}, "cid": 89}
                ]}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let mut settings = test_settings();
        settings.priority_ups = vec![
            crate::library::PriorityUp { mid: 1, name: "UP1".to_string(), tag: "t".to_string() },
            crate::library::PriorityUp { mid: 2, name: "UP2".to_string(), tag: "t".to_string() },
        ];

        let ups = client
            .fetch_recommend("priority_ups", 1, "all", "click", &settings)
            .await
            .unwrap();
        assert_eq!(ups.mode, "priority_ups");
        assert!(ups.logged_in);
        let bvids: Vec<&str> = ups.items.iter().map(|item| item.bvid.as_str()).collect();
        // 两个 UP 轮询交错，且过滤掉短于 50s 的片段。
        assert_eq!(bvids, vec!["BV1up00000001", "BV1up00000002"]);

        let hires = client
            .fetch_recommend("hires", 1, "all", "click", &settings)
            .await
            .unwrap();
        let bvids: Vec<&str> = hires.items.iter().map(|item| item.bvid.as_str()).collect();
        assert_eq!(bvids, vec!["BV1pure0000001"]);

        let for_you = client
            .fetch_recommend("for_you", 1, "all", "click", &settings)
            .await
            .unwrap();
        assert_eq!(for_you.mode, "for_you");
        assert!(!for_you.items.is_empty());
        let first = &for_you.items[0];
        assert_eq!(first.bvid, "BV1feed0000001");
        assert_eq!(first.cover, "https://i0.hdslb.com/f.jpg");
        assert_eq!(first.artist, "音乐UP");
        assert_eq!(first.views, Some(999));
        assert_eq!(first.cid, 88);
        // 噪声标题被过滤。
        assert!(!for_you
            .items
            .iter()
            .any(|item| item.bvid == "BV1feed0000002"));
    }

    #[tokio::test]
    async fn favorites_folders_and_items_parse_and_require_login() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/v3/fav/folder/created/list-all" => MockResponse::json(json!({
                "code": 0,
                "data": {"list": [
                    {"id": 100, "title": "默认收藏夹", "media_count": 2},
                    {"id": 101, "title": "歌单", "media_count": 0}
                ]}
            })),
            "/bili/x/v3/fav/resource/list" => MockResponse::json(json!({
                "code": 0,
                "data": {
                    "has_more": true,
                    "medias": [
                        {"attr": 0, "bvid": "BV1fav0000001", "title": "收藏曲目", "cover": "http://i0.hdslb.com/fav.jpg", "upper": {"name": "收藏UP"}, "duration": 200},
                        {"attr": 9, "bvid": "BV1fav0000002", "title": "失效视频"},
                        {"attr": 0, "title": "无 BV"}
                    ]
                }
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();
        let folders = client.fetch_fav_folders(&settings).await.unwrap();
        assert_eq!(folders.len(), 2);
        assert_eq!(folders[0].id, 100);
        assert_eq!(folders[0].title, "默认收藏夹");
        assert_eq!(folders[0].count, 2);

        let page = client
            .fetch_fav_items("100", 1, &settings)
            .await
            .unwrap();
        assert!(page.has_more);
        assert_eq!(page.items.len(), 1);
        assert_eq!(page.items[0].bvid, "BV1fav0000001");
        assert_eq!(page.items[0].cover, "https://i0.hdslb.com/fav.jpg");
        assert_eq!(page.items[0].artist, "收藏UP");
        assert_eq!(page.items[0].views, None);
        assert_eq!(
            page.items[0].source_url,
            "https://www.bilibili.com/video/BV1fav0000001"
        );

        let anonymous = Settings::default();
        assert!(matches!(
            client.fetch_fav_folders(&anonymous).await,
            Err(CoreError::Unauthorized(_))
        ));
    }

    #[tokio::test]
    async fn fetch_chapters_supports_official_and_description_fallback() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/view" => {
                let bvid = req.query_param("bvid").unwrap_or_default();
                if bvid == "BV1official0001" {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"cid": 222, "duration": 300, "desc": ""}
                    }))
                } else {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"cid": 333, "duration": 400, "desc": "00:10 第一首\n03:20 第二首"}
                    }))
                }
            }
            "/bili/x/player/wbi/v2" => {
                let cid = req.query_param("cid").unwrap_or_default();
                if cid == "222" {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"view_points": [
                            {"type": 2, "from": 0, "to": 150, "content": "第一段"},
                            {"type": 2, "from": 150, "to": 300, "content": "第二段"}
                        ]}
                    }))
                } else {
                    MockResponse::json(json!({"code": 0, "data": {"view_points": []}}))
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let mut track = Track {
            id: "tr_demo".to_string(),
            source: "bilibili".to_string(),
            bvid: "BV1official0001".to_string(),
            cid: 0,
            duration: 0,
            ..Track::default()
        };
        let timeline = client
            .fetch_chapters_for_track(&track, &settings)
            .await
            .unwrap();
        assert_eq!(timeline.cid, 222);
        assert_eq!(timeline.total_duration, 300);
        assert_eq!(timeline.chapters.len(), 2);
        assert_eq!(timeline.chapters[0].title, "第一段");

        track.bvid = "BV1desc000001".to_string();
        let fallback = client
            .fetch_chapters_for_track(&track, &settings)
            .await
            .unwrap();
        assert_eq!(fallback.cid, 333);
        assert_eq!(fallback.chapters.len(), 2);
        assert_eq!(fallback.chapters[0].start, 10.0);
        assert_eq!(fallback.chapters[0].end, 200.0);
        assert_eq!(fallback.chapters[1].end, 400.0);

        let local_track = Track {
            source: "local".to_string(),
            ..Track::default()
        };
        assert!(matches!(
            client.fetch_chapters_for_track(&local_track, &settings).await,
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[tokio::test]
    async fn wbi_error_352_triggers_single_resign_and_concurrent_nav_is_single_flight() {
        use std::sync::atomic::{AtomicUsize, Ordering};
        let search_calls = Arc::new(AtomicUsize::new(0));
        let search_calls_for_mock = Arc::clone(&search_calls);
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/wbi/search/type" => {
                let attempt = search_calls_for_mock.fetch_add(1, Ordering::SeqCst);
                if attempt == 0 {
                    MockResponse::json(json!({"code": -352, "message": "风控校验失败"}))
                } else {
                    MockResponse::json(json!({
                        "code": 0,
                        "data": {"result": [{
                            "bvid": "BV1resign00001",
                            "title": "重签成功曲目",
                            "author": "UP",
                            "pic": "//i0.hdslb.com/r.jpg",
                            "duration": "3:20",
                            "play": 1200
                        }]}
                    }))
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;

        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();
        client
            .wbi_cache()
            .set("stale_wbi_key_for_352_test_01234".to_string());

        let items = client
            .wbi_search_music("晴天", 1, "totalrank", 10, &settings)
            .await
            .unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].bvid, "BV1resign00001");
        assert_eq!(search_calls.load(Ordering::SeqCst), 2);
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 1);

        // 冷启动并发拉取 WBI 密钥应单飞去重，只请求一次 /nav。
        client.wbi_cache().clear();
        let mut set = JoinSet::new();
        for _ in 0..6 {
            let c = client.clone();
            let s = settings.clone();
            set.spawn(async move { c.get_wbi_mixin_key(&s).await.unwrap() });
        }
        while let Some(res) = set.join_next().await {
            assert_eq!(res.unwrap(), "ea1db124af3c7062474693fa704f4ff8");
        }
        assert_eq!(
            server.count_path("/bili/x/web-interface/nav"),
            2,
            "并发冷启动应仅触发 1 次新增 /nav 请求"
        );
    }

    #[tokio::test]
    async fn audio_and_video_streams_extract_backup_urls_and_support_invalidation() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => MockResponse::json(json!({
                "code": 0,
                "data": {
                    "quality": 80,
                    "accept_quality": [80, 64],
                    "dash": {
                        "audio": [{
                            "id": 30280,
                            "bandwidth": 192000,
                            "baseUrl": "https://cdn-main.invalid/a.m4a",
                            "backupUrl": [
                                "https://cdn-b1.invalid/a.m4a",
                                "https://cdn-main.invalid/a.m4a",
                                "https://cdn-b2.invalid/a.m4a"
                            ]
                        }],
                        "video": [{
                            "id": 80,
                            "codecs": "avc1.640032",
                            "codecid": 7,
                            "bandwidth": 2000000,
                            "baseUrl": "https://cdn-main.invalid/v.m4s",
                            "backup_url": ["https://cdn-b1.invalid/v.m4s"]
                        }]
                    }
                }
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let audio = client
            .resolve_audio_url("BV1backup00001", 9001, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(audio.url, "https://cdn-main.invalid/a.m4a");
        assert_eq!(
            audio.backup_urls,
            vec![
                "https://cdn-b1.invalid/a.m4a".to_string(),
                "https://cdn-b2.invalid/a.m4a".to_string()
            ]
        );
        assert_eq!(
            audio.candidate_urls(),
            vec![
                "https://cdn-main.invalid/a.m4a",
                "https://cdn-b1.invalid/a.m4a",
                "https://cdn-b2.invalid/a.m4a"
            ]
        );

        let video = client
            .resolve_video_url("BV1backup00001", 9001, 80, &settings)
            .await
            .unwrap();
        assert_eq!(video.url, "https://cdn-main.invalid/v.m4s");
        assert_eq!(
            video.backup_urls,
            vec!["https://cdn-b1.invalid/v.m4s".to_string()]
        );

        // force_refresh 应绕过缓存重新请求 playurl。
        let before = server.count_path("/bili/x/player/wbi/playurl");
        let _ = client
            .resolve_audio_url_fresh("BV1backup00001", 9001, 0, true, &settings, true)
            .await
            .unwrap();
        assert_eq!(server.count_path("/bili/x/player/wbi/playurl"), before + 1);

        // invalidate_stream_cache 应使下一次普通 resolve 重新请求 playurl。
        client.invalidate_stream_cache("BV1backup00001", 9001);
        let _ = client
            .resolve_audio_url("BV1backup00001", 9001, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(server.count_path("/bili/x/player/wbi/playurl"), before + 2);
    }

    #[tokio::test]
    async fn multi_up_recommend_and_search_aggregate_concurrently_with_deterministic_order() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/space/wbi/arc/search" => {
                let mid = req.query_param("mid").unwrap_or_default();
                MockResponse::json(json!({
                    "code": 0,
                    "data": {"list": {"vlist": [{
                        "bvid": format!("BV1up0000000{mid}"),
                        "title": format!("晴天 UP{mid} 演唱"),
                        "author": format!("UP{mid}"),
                        "pic": "//i0.hdslb.com/up.jpg",
                        "length": "3:30",
                        "play": 1000
                    }]}}
                }))
            }
            "/bili/x/web-interface/wbi/search/type" => MockResponse::json(json!({
                "code": 0,
                "data": {"result": [{
                    "bvid": "BV1global00001",
                    "title": "晴天 全站",
                    "author": "全站UP",
                    "pic": "//i0.hdslb.com/g.jpg",
                    "duration": "4:00",
                    "play": 5000
                }]}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;

        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let mut settings = test_settings();
        settings.priority_ups = (1..=6)
            .map(|mid| crate::library::PriorityUp {
                mid,
                name: format!("UP{mid}"),
                tag: "tag".to_string(),
            })
            .collect();

        let rec = client
            .fetch_recommend("ups", 1, "all", "click", &settings)
            .await
            .unwrap();
        let rec_bvids: Vec<&str> = rec.items.iter().map(|item| item.bvid.as_str()).collect();
        assert_eq!(
            rec_bvids,
            vec![
                "BV1up00000001",
                "BV1up00000002",
                "BV1up00000003",
                "BV1up00000004",
                "BV1up00000005",
                "BV1up00000006",
            ]
        );

        let search = client
            .search_music("晴天", 1, "totalrank", &settings)
            .await
            .unwrap();
        let search_bvids: Vec<&str> = search.items.iter().map(|item| item.bvid.as_str()).collect();
        assert_eq!(
            search_bvids,
            vec![
                "BV1up00000001",
                "BV1up00000002",
                "BV1up00000003",
                "BV1up00000004",
                "BV1up00000005",
                "BV1up00000006",
                "BV1global00001",
            ]
        );
        // 6 个 UP 并发抓取共享单飞 WBI 密钥缓存，/nav 仅请求 1 次。
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 1);
    }

    #[test]
    fn build_request_headers_sanitizes_crlf_and_includes_standard_browser_headers() {
        let dirty = Settings {
            buvid3: "bad\r\nbuvid\ninfoc".to_string(),
            sessdata: "sess\r\nX-Injected: 1\0val".to_string(),
            bili_jct: "jct\r\nval".to_string(),
            dede_user_id: "123\n456".to_string(),
            ..Settings::default()
        };
        let headers = build_request_headers(&dirty);
        assert!(!headers.cookie.contains('\r'));
        assert!(!headers.cookie.contains('\n'));
        assert!(!headers.cookie.contains('\0'));
        assert!(headers.cookie.contains("buvid3=badbuvidinfoc"));
        assert!(headers.cookie.contains("SESSDATA=sessX-Injected: 1val"));
        assert!(headers.cookie.contains("bili_jct=jctval"));
        assert!(headers.cookie.contains("DedeUserID=123456"));

        let pairs = headers.header_pairs();
        assert!(pairs
            .iter()
            .any(|(k, v)| *k == "Accept" && *v == BILI_ACCEPT));
        assert!(pairs
            .iter()
            .any(|(k, v)| *k == "Accept-Language" && *v == BILI_ACCEPT_LANGUAGE));
    }

    #[test]
    fn account_switch_apply_to_settings_clears_missing_bili_jct_and_dede_user_id() {
        let mut settings = test_settings();
        let qr_new = QrLoginPoll {
            status: "success".to_string(),
            message: "登录成功".to_string(),
            sessdata: Some("new-placeholder-sess".to_string()),
            bili_jct: None,
            dede_user_id: None,
        };
        assert!(qr_new.apply_to_settings(&mut settings));
        assert_eq!(settings.sessdata, "new-placeholder-sess");
        assert!(settings.bili_jct.is_empty());
        assert!(settings.dede_user_id.is_empty());

        settings.bili_jct = "stale-jct".to_string();
        settings.dede_user_id = "999999".to_string();
        let cookie_new = BiliCookieLogin {
            sessdata: "cookie-placeholder-sess".to_string(),
            bili_jct: None,
            dede_user_id: None,
            profile: BiliUserProfile {
                mid: json!(223344),
                uname: "新号".to_string(),
                face: "https://i0.hdslb.com/new.jpg".to_string(),
                vip_status: 0,
                vip_label: String::new(),
                level: 3,
            },
        };
        cookie_new.apply_to_settings(&mut settings);
        assert_eq!(settings.sessdata, "cookie-placeholder-sess");
        assert!(settings.bili_jct.is_empty());
        assert_eq!(settings.dede_user_id, "223344");
    }

    #[tokio::test]
    async fn poll_qr_login_preserves_set_cookie_encoding_and_checks_http_status_and_buvid3() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/frontend/finger/spi" => MockResponse::json(json!({
                "code": 0,
                "data": {"b_3": "REAL-SPI-B3-INFOC", "b_4": "REAL-SPI-B4-TOKEN"}
            })),
            "/passport/x/passport-login/web/qrcode/poll" => {
                let key = req.query_param("qrcode_key").unwrap_or_default();
                match key.as_str() {
                    "preserve" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "code": 0,
                            "url": "https://passport.biligame.com/crossDomain?SESSDATA=corrupted_from_url&bili_jct=url-jct&DedeUserID=888"
                        }
                    }))
                    .with_header(
                        "Set-Cookie",
                        "SESSDATA=part1%2Cpart2+part3%2B4; Path=/; HttpOnly",
                    ),
                    "url_only" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "code": 0,
                            "url": "https://passport.biligame.com/crossDomain?SESSDATA=raw1%2Craw2+plus,comma&bili_jct=jct-url&DedeUserID=999"
                        }
                    })),
                    "risk412" => MockResponse::text(412, "<html>412 Precondition Failed</html>"),
                    _ => MockResponse::text(500, "err"),
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();

        // 1. Set-Cookie 中的 SESSDATA 完整保留 %2C 与 +，仅由 data.url 补齐缺失的 bili_jct / DedeUserID。
        let res = client.poll_qr_login("preserve").await.unwrap();
        assert!(res.is_success());
        assert_eq!(res.sessdata.as_deref(), Some("part1%2Cpart2+part3%2B4"));
        assert_eq!(res.bili_jct.as_deref(), Some("url-jct"));
        assert_eq!(res.dede_user_id.as_deref(), Some("888"));

        // 2. 仅 data.url 存在时保留 %2C 与 +，并将未编码 `,` 转为 `%2C`。
        let url_only = client.poll_qr_login("url_only").await.unwrap();
        assert!(url_only.is_success());
        assert_eq!(
            url_only.sessdata.as_deref(),
            Some("raw1%2Craw2+plus%2Ccomma")
        );

        // 3. 非 2xx HTTP 状态码（如 412 HTML）在 .json() 前拦截并返回清晰风控错误。
        let err = client.poll_qr_login("risk412").await.unwrap_err();
        let msg = err.to_string();
        assert!(msg.contains("412"), "unexpected error: {msg}");

        // 4. 请求携带 SPI buvid3/buvid4 与标准浏览器头。
        let poll_req = server
            .requests()
            .into_iter()
            .find(|r| r.path_only == "/passport/x/passport-login/web/qrcode/poll")
            .unwrap();
        let cookie = poll_req.header("Cookie").unwrap_or("");
        assert!(cookie.contains("buvid3=REAL-SPI-B3-INFOC"));
        assert!(cookie.contains("buvid4=REAL-SPI-B4-TOKEN"));
        assert_eq!(poll_req.header("Accept"), Some(BILI_ACCEPT));
        assert_eq!(poll_req.header("Accept-Language"), Some(BILI_ACCEPT_LANGUAGE));
    }

    #[tokio::test]
    async fn verify_cookie_login_sends_buvid3_checks_http_status_and_tags_network_errors() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/frontend/finger/spi" => MockResponse::json(json!({
                "code": 0,
                "data": {"b_3": "SPI-VERIFY-B3", "b_4": "SPI-VERIFY-B4"}
            })),
            "/bili/x/web-interface/nav" => {
                let cookie = req.header("Cookie").unwrap_or("");
                if cookie.contains("SESSDATA=trigger-412") {
                    MockResponse::text(412, "<html>blocked</html>")
                } else {
                    MockResponse::json(nav_payload())
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();

        let err412 = client
            .verify_cookie_login("SESSDATA=trigger-412")
            .await
            .unwrap_err();
        assert!(err412.to_string().contains("412"));

        let ok = client
            .verify_cookie_login("SESSDATA=placeholder-ok")
            .await
            .unwrap();
        assert_eq!(ok.profile.uname, "测试用户");
        let nav_req = server
            .requests()
            .into_iter()
            .find(|r| r.path_only == "/bili/x/web-interface/nav")
            .unwrap();
        assert!(nav_req
            .header("Cookie")
            .unwrap_or("")
            .contains("buvid3=SPI-VERIFY-B3"));

        // 连接拒绝应携带可区分的 network/connect 标记（不含 cookie 字样）。
        let dead_client = BiliClient::with_endpoints(BiliEndpoints::new(
            "http://127.0.0.1:1",
            "http://127.0.0.1:1",
        ))
        .unwrap();
        let net_err = dead_client
            .verify_cookie_login("SESSDATA=placeholder-offline")
            .await
            .unwrap_err();
        let lower = net_err.to_string().to_lowercase();
        assert!(
            lower.contains("network") && lower.contains("connect"),
            "network error should include distinguishable markers: {lower}"
        );
        assert!(
            !lower.contains("cookie"),
            "network error must not trigger auth rejection heuristic: {lower}"
        );
    }

    #[tokio::test]
    async fn spi_buvid_and_space_dm_params_are_injected_and_cached() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/frontend/finger/spi" => MockResponse::json(json!({
                "code": 0,
                "data": {"b_3": "SPI-B3-XYZinfoc", "b_4": "SPI-B4-ABC"}
            })),
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/space/wbi/arc/search" => MockResponse::json(json!({
                "code": 0,
                "data": {"list": {"vlist": [{
                    "bvid": "BV1spi00000001",
                    "title": "测试曲目",
                    "author": "UP",
                    "length": "3:30",
                    "play": 100
                }]}}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = Settings::default();

        let items = client
            .wbi_space_videos(
                &SpaceVideosQuery {
                    mid: 9666167,
                    keyword: "",
                    page: 1,
                    order: "click",
                    page_size: 10,
                    is_priority: true,
                },
                &settings,
            )
            .await
            .unwrap();
        assert_eq!(items.len(), 1);
        let _ = client
            .wbi_space_videos(
                &SpaceVideosQuery {
                    mid: 9666167,
                    keyword: "",
                    page: 2,
                    order: "click",
                    page_size: 10,
                    is_priority: true,
                },
                &settings,
            )
            .await
            .unwrap();

        // SPI 仅调用 1 次并缓存。
        assert_eq!(server.count_path("/bili/x/frontend/finger/spi"), 1);
        let space_req = server
            .requests()
            .into_iter()
            .find(|r| r.path_only == "/bili/x/space/wbi/arc/search")
            .unwrap();
        let cookie = space_req.header("Cookie").unwrap_or("");
        assert!(cookie.contains("buvid3=SPI-B3-XYZinfoc"));
        assert!(cookie.contains("buvid4=SPI-B4-ABC"));
        assert_eq!(space_req.query_param("platform").as_deref(), Some("web"));
        assert_eq!(
            space_req.query_param("web_location").as_deref(),
            Some(SPACE_WEB_LOCATION)
        );
        assert!(space_req.query_param("dm_img_list").is_some());
        assert!(space_req.query_param("dm_img_str").is_some());
        assert!(space_req.query_param("dm_cover_img_str").is_some());
        assert!(space_req.query_param("dm_img_inter").is_some());
        assert!(space_req.query_param("w_rid").is_some());
    }

    #[tokio::test]
    async fn risk_control_errors_propagate_in_discover_search_and_for_you_bails_early() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/space/wbi/arc/search" => {
                MockResponse::json(json!({"code": -352, "message": "风控校验失败"}))
            }
            "/bili/x/web-interface/wbi/search/type" => {
                MockResponse::json(json!({"code": -412, "message": "请求被拦截"}))
            }
            "/bili/x/web-interface/region/feed/rcmd" => {
                MockResponse::json(json!({"code": -352, "message": "风控校验失败"}))
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let mut settings = test_settings();
        settings.priority_ups = vec![
            crate::library::PriorityUp { mid: 1, name: "UP1".to_string(), tag: "t".to_string() },
            crate::library::PriorityUp { mid: 2, name: "UP2".to_string(), tag: "t".to_string() },
        ];

        // 1. 精选 UP 全失败时传播 -352 错误（不再返回 Ok([])）。
        let ups_err = client
            .fetch_recommend("ups", 1, "all", "click", &settings)
            .await
            .unwrap_err()
            .to_string();
        assert!(ups_err.contains("-352"), "ups err: {ups_err}");
        assert!(ups_err.contains("登录"), "ups err should suggest login: {ups_err}");

        // 2. 搜索全部子请求失败时传播错误（不再返回 Ok([])）。
        let search_err = client
            .search_music("晴天", 1, "totalrank", &settings)
            .await
            .unwrap_err()
            .to_string();
        assert!(
            search_err.contains("-412") || search_err.contains("-352"),
            "search err: {search_err}"
        );

        // 3. for_you 首轮返回 -352 时立即早停（仅请求 1 轮 rcmd，不跑满 4 轮）。
        let before_rcmd = server.count_path("/bili/x/web-interface/region/feed/rcmd");
        let for_you_err = client
            .fetch_recommend("for_you", 1, "all", "click", &settings)
            .await
            .unwrap_err()
            .to_string();
        assert!(for_you_err.contains("-352"), "for_you err: {for_you_err}");
        assert_eq!(
            server.count_path("/bili/x/web-interface/region/feed/rcmd"),
            before_rcmd + 1,
            "for_you 首轮风控失败应立即早停"
        );
    }

    #[tokio::test]
    async fn auth_status_refresh_calls_nav_once_clears_expired_and_keeps_cache_on_network_err() {
        use std::sync::atomic::{AtomicU8, Ordering};
        // mode: 0 = expired (-101), 1 = network/500 error, 2 = valid
        let mode = Arc::new(AtomicU8::new(0));
        let mode_for_mock = Arc::clone(&mode);
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => match mode_for_mock.load(Ordering::SeqCst) {
                0 => MockResponse::json(json!({"code": -101, "message": "账号未登录", "data": {"isLogin": false}})),
                1 => MockResponse::text(502, "bad gateway"),
                _ => MockResponse::json(nav_payload()),
            },
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();

        let mut settings = test_settings();
        settings.user = Some(json!({"mid": 123456, "uname": "旧缓存用户"}));

        // 1. Cookie 过期（-101）：refresh=true 仅请求 1 次 /nav，清空 settings.user 与过期 sessdata（BW-014）。
        let expired = client.auth_status(true, &mut settings).await;
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 1);
        assert_eq!(expired["loggedIn"], Value::Bool(false));
        assert_eq!(expired["hasCookie"], Value::Bool(false));
        assert_eq!(expired["user"], Value::Null);
        assert!(settings.user.is_none());
        assert!(settings.sessdata.is_empty());

        // 2. 重新注入有效凭据后刷新恢复 settings.user。
        settings.sessdata = "placeholder-sessdata-fresh".to_string();
        mode.store(2, Ordering::SeqCst);
        let valid = client.auth_status(true, &mut settings).await;
        assert_eq!(server.count_path("/bili/x/web-interface/nav"), 2);
        assert_eq!(valid["loggedIn"], Value::Bool(true));
        assert_eq!(valid["user"]["uname"], json!("测试用户"));
        assert!(settings.user.is_some());

        // 3. 瞬态上游异常：refresh=true 保留既有缓存用户。
        mode.store(1, Ordering::SeqCst);
        let transient = client.auth_status(true, &mut settings).await;
        assert_eq!(transient["loggedIn"], Value::Bool(true));
        assert_eq!(transient["user"]["uname"], json!("测试用户"));
        assert!(settings.user.is_some());
    }

    #[test]
    fn collection_page_delay_only_applies_to_non_loopback_api_base() {
        assert!(api_base_is_loopback("http://127.0.0.1:8080"));
        assert!(api_base_is_loopback("http://localhost:3000"));
        assert!(api_base_is_loopback("http://[::1]:8080"));
        assert!(!api_base_is_loopback("https://api.bilibili.com"));
        assert!(!api_base_is_loopback("http://10.0.0.1:8080"));
    }

    #[test]
    fn short_link_regex_accepts_b23_and_b22_collection_redirect_targets() {
        assert!(super::re_short_link().is_match("https://b23.tv/abcDEF123"));
        assert!(super::re_short_link().is_match("https://b22.top/xyz987"));
        let expanded = "https://space.bilibili.com/123456/favlist?fid=889900&ftype=collect&ctype=21";
        let parsed = crate::bilibili::extract_collection_ref_local(expanded).expect("短链展开后的合集链接");
        assert_eq!(parsed.id, 889900);
    }

    #[tokio::test]
    async fn bw001_v_voucher_empty_search_returns_explicit_error() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/wbi/search/type" => MockResponse::json(json!({
                "code": 0,
                "data": {"v_voucher": "voucher_test_123", "result": []}
            })),
            _ => MockResponse::text(404, "not found"),
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let err = client
            .wbi_search_music("Hi-Res 无损 音乐", 1, "click", 24, &test_settings())
            .await
            .unwrap_err();
        assert!(err.to_string().contains("v_voucher"), "err={err}");
        let req = server
            .requests()
            .into_iter()
            .find(|r| r.path_only == "/bili/x/web-interface/wbi/search/type")
            .unwrap();
        assert!(
            req.query.contains("keyword=Hi-Res%20"),
            "sent query must use %20: {}",
            req.query
        );
    }

    #[tokio::test]
    async fn bw004_bw013_bw018_preview_skips_cache_parses_deadline_codecs_and_durl_formats() {
        let future_deadline = now_epoch_sec() + 7200;
        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => {
                let bvid = req.query_param("bvid").unwrap_or_default();
                match bvid.as_str() {
                    "BV1PREVIEW001" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "is_preview": 1,
                            "timelength": 45000,
                            "quality": 80,
                            "accept_quality": [80],
                            "dash": {
                                "audio": [{
                                    "id": 30280,
                                    "bandwidth": 192000,
                                    "codecs": "mp4a.40.2",
                                    "baseUrl": format!("https://cdn.invalid/prev.m4s?deadline={future_deadline}")
                                }]
                            }
                        }
                    })),
                    "BV1DURLFLV001" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "format": "flv720",
                            "durl": [{"url": "https://cdn.invalid/a.flv"}]
                        }
                    })),
                    "BV1DURLMULTI1" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "format": "mp4720",
                            "durl": [
                                {"url": "https://cdn.invalid/part1.mp4"},
                                {"url": "https://cdn.invalid/part2.mp4"}
                            ]
                        }
                    })),
                    "BV1DEADLINE01" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "timelength": 215000,
                            "quality": 80,
                            "accept_quality": [80],
                            "dash": {
                                "audio": [{
                                    "id": 30280,
                                    "bandwidth": 192000,
                                    "codecs": "mp4a.40.2",
                                    "baseUrl": format!("https://cdn.invalid/full.m4s?deadline={future_deadline}&e=1")
                                }],
                                "dolby": {
                                    "audio": [{
                                        "id": 30250,
                                        "bandwidth": 256000,
                                        "codecs": "ec-3",
                                        "baseUrl": "https://cdn.invalid/dolby.m4s"
                                    }]
                                }
                            }
                        }
                    })),
                    _ => MockResponse::text(404, "not found"),
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;

        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        // 1. 试看流（is_preview == 1）绝不写入 40 分钟流缓存：二次请求仍打上游。
        let prev1 = client
            .resolve_audio_url("BV1PREVIEW001", 101, 0, true, &settings)
            .await
            .unwrap();
        assert!(prev1.is_preview);
        assert_eq!(prev1.timelength_ms, Some(45000));
        assert_eq!(prev1.codecs, "mp4a.40.2");
        let calls_after_first = server.count_path("/bili/x/player/wbi/playurl");
        let _prev2 = client
            .resolve_audio_url("BV1PREVIEW001", 101, 0, true, &settings)
            .await
            .unwrap();
        assert_eq!(
            server.count_path("/bili/x/player/wbi/playurl"),
            calls_after_first + 1,
            "试看流不得写入 stream_url_cache"
        );

        // 2. 默认优先级（D-05）选 30280 AAC 而非 30250 Dolby，且解析真实 CDN deadline=。
        let full = client
            .resolve_audio_url("BV1DEADLINE01", 202, 0, true, &settings)
            .await
            .unwrap();
        assert!(!full.is_preview);
        assert_eq!(full.codecs, "mp4a.40.2");
        assert_eq!(full.timelength_ms, Some(215000));
        assert_eq!(full.expires_at_epoch_sec, future_deadline);

        // 3. FLV 与多分段 durl 返回明确不支持错误而非假冒 audio/mp4。
        let flv_err = client
            .resolve_audio_url("BV1DURLFLV001", 303, 0, true, &settings)
            .await
            .unwrap_err();
        assert!(flv_err.to_string().contains("FLV"), "flv_err={flv_err}");

        let multi_err = client
            .resolve_audio_url("BV1DURLMULTI1", 404, 0, true, &settings)
            .await
            .unwrap_err();
        assert!(multi_err.to_string().contains("多分段"), "multi_err={multi_err}");
    }

    #[tokio::test]
    async fn d01_charging_exclusive_durl_trial_detected_as_preview_and_skips_stream_cache() {
        let upower_payload = json!({
            "format": "mp4",
            "quality": 80,
            "accept_quality": [80, 64, 32, 16],
            "timelength": 7252543,
            "dash": null,
            "durl": [{
                "order": 1,
                "length": 299979,
                "size": 157691134,
                "url": "https://cdn.invalid/BV1pmYS6FENt_trial.mp4"
            }]
        });
        assert!(
            detect_playurl_is_preview(&upower_payload),
            "充电专属 durl 5 分钟试看流 (299979ms vs 7252543ms) 必须识别为 preview"
        );
        assert!(detect_playurl_is_preview(&json!({
            "is_upower_preview": true,
            "timelength": 300000
        })));
        assert!(detect_playurl_is_preview(&json!({
            "is_upower_preview": 1,
            "timelength": 300000
        })));
        // 正常完整 durl mp4 流不得误判为 preview。
        assert!(!detect_playurl_is_preview(&json!({
            "format": "mp4",
            "timelength": 215000,
            "dash": null,
            "durl": [{ "length": 214500, "url": "https://cdn.invalid/normal.mp4" }]
        })));
        // 正常 DASH 与截断 DASH 判别边界。
        assert!(!detect_playurl_is_preview(&json!({
            "timelength": 215000,
            "dash": { "duration": 215, "audio": [{ "id": 30280 }] }
        })));
        assert!(detect_playurl_is_preview(&json!({
            "timelength": 300000,
            "dash": { "duration": 60, "audio": [{ "id": 30280 }] }
        })));

        let server = MockServer::start(move |req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/player/wbi/playurl" => {
                let bvid = req.query_param("bvid").unwrap_or_default();
                match bvid.as_str() {
                    "BV1pmYS6FENt" => MockResponse::json(json!({
                        "code": 0,
                        "data": upower_payload
                    })),
                    "BV1NORMALMP41" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "format": "mp4",
                            "quality": 80,
                            "accept_quality": [80],
                            "timelength": 215000,
                            "dash": null,
                            "durl": [{
                                "order": 1,
                                "length": 214800,
                                "url": "https://cdn.invalid/normal_full.mp4"
                            }]
                        }
                    })),
                    _ => MockResponse::text(404, "not found"),
                }
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;

        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let trial1 = client
            .resolve_audio_url_fresh("BV1pmYS6FENt", 9001, 80, true, &settings, false)
            .await
            .unwrap();
        assert!(trial1.is_preview, "BV1pmYS6FENt 试看流必须标记 is_preview = true");
        assert_eq!(trial1.ext, ".mp4");
        assert_eq!(trial1.timelength_ms, Some(7252543));

        let calls_after_first = server.count_path("/bili/x/player/wbi/playurl");
        let trial2 = client
            .resolve_audio_url_fresh("BV1pmYS6FENt", 9001, 80, true, &settings, false)
            .await
            .unwrap();
        assert!(trial2.is_preview);
        assert_eq!(
            server.count_path("/bili/x/player/wbi/playurl"),
            calls_after_first + 1,
            "充电专属试看流不得写入 40 分钟 stream_url_cache"
        );

        // 正常完整 durl mp4 流允许缓存，二次请求命中缓存。
        let normal1 = client
            .resolve_audio_url_fresh("BV1NORMALMP41", 9002, 80, true, &settings, false)
            .await
            .unwrap();
        assert!(!normal1.is_preview);
        assert_eq!(normal1.ext, ".mp4");
        let calls_after_normal = server.count_path("/bili/x/player/wbi/playurl");
        let _normal2 = client
            .resolve_audio_url_fresh("BV1NORMALMP41", 9002, 80, true, &settings, false)
            .await
            .unwrap();
        assert_eq!(
            server.count_path("/bili/x/player/wbi/playurl"),
            calls_after_normal,
            "正常完整 durl mp4 流应正常命中进程内流缓存"
        );
    }

    #[tokio::test]
    async fn bw014_bw021_bw052_bw055_api_code_mapping_multipart_chapters_shortlink_and_season_single_shot() {
        let server = MockServer::start(|req| match req.path_only.as_str() {
            "/bili/x/web-interface/nav" => MockResponse::json(nav_payload()),
            "/bili/x/web-interface/view" => {
                let bvid = req.query_param("bvid").unwrap_or_default();
                match bvid.as_str() {
                    "BV1UNAUTH0001" => {
                        MockResponse::json(json!({"code": -101, "message": "账号未登录"}))
                    }
                    "BV1NOTFND0001" => {
                        MockResponse::json(json!({"code": 62002, "message": "稿件不可见"}))
                    }
                    "BV1REGION0001" => {
                        MockResponse::json(json!({"code": -10403, "message": "版权受限"}))
                    }
                    "BV1MULTIPCH01" => MockResponse::json(json!({
                        "code": 0,
                        "data": {
                            "bvid": "BV1MULTIPCH01",
                            "cid": 1001,
                            "duration": 900,
                            "desc": "00:00 第一章\n02:00 第二章",
                            "pages": [
                                {"cid": 1001, "page": 1, "part": "P1", "duration": 600},
                                {"cid": 1002, "page": 2, "part": "P2", "duration": 300}
                            ]
                        }
                    })),
                    _ => MockResponse::text(404, "not found"),
                }
            }
            "/bili/x/player/wbi/v2" => MockResponse::json(json!({"code": 0, "data": {"view_points": []}})),
            "/hop1" => MockResponse {
                status: 302,
                headers: vec![("Location".to_string(), "/hop2".to_string())],
                body: Vec::new(),
            },
            "/hop2" => MockResponse {
                status: 302,
                headers: vec![(
                    "Location".to_string(),
                    "/video/BV1MULTIPCH01".to_string(),
                )],
                body: Vec::new(),
            },
            "/evil-hop" => MockResponse {
                status: 302,
                headers: vec![(
                    "Location".to_string(),
                    "https://evil.example.com/steal".to_string(),
                )],
                body: Vec::new(),
            },
            "/bili/x/space/fav/season/list" => {
                // 模拟一次返回 35 条 medias 的合集接口（BW-055）。
                let medias: Vec<Value> = (1..=35)
                    .map(|i| {
                        json!({
                            "attr": 0,
                            "bvid": format!("BV1SEA{i:06}"),
                            "title": format!("第{i}集"),
                            "cover": "https://i0.hdslb.com/c.jpg",
                            "upper": {"name": "合集UP"},
                            "duration": 200,
                            "ugc": {"first_cid": 5000 + i}
                        })
                    })
                    .collect();
                MockResponse::json(json!({
                    "code": 0,
                    "data": {
                        "info": {"title": "大合集", "media_count": 35, "upper": {"name": "合集UP"}},
                        "medias": medias
                    }
                }))
            }
            _ => MockResponse::text(404, "not found"),
        })
        .await;

        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        // BW-014 错误码精确映射
        assert!(matches!(
            client.resolve_view(Some("BV1UNAUTH0001"), None, &settings).await,
            Err(CoreError::Unauthorized(_))
        ));
        assert!(matches!(
            client.resolve_view(Some("BV1NOTFND0001"), None, &settings).await,
            Err(CoreError::NotFound(_))
        ));
        let region_err = client
            .resolve_view(Some("BV1REGION0001"), None, &settings)
            .await
            .unwrap_err();
        assert!(region_err.to_string().contains("地区、版权或大会员"));

        // BW-021 多 P 拆章取当前分 P 的精确 cid 与时长（300s 而非总时长 900s）
        let p2_track = Track {
            id: "tr_p2".to_string(),
            source: "bilibili".to_string(),
            bvid: "BV1MULTIPCH01".to_string(),
            cid: 0,
            page: 2,
            ..Track::default()
        };
        let timeline = client
            .fetch_chapters_for_track(&p2_track, &settings)
            .await
            .unwrap();
        assert_eq!(timeline.cid, 1002);
        assert_eq!(timeline.total_duration, 300);

        // BW-052 多跳短链展开保留 ?p= 且拦截白名单外跳转
        let expanded = client
            .expand_short_link(&format!("{}/hop1?p=2", server.origin()))
            .await
            .unwrap();
        assert!(expanded.contains("BV1MULTIPCH01"));
        assert!(expanded.contains("p=2"));
        assert!(client
            .expand_short_link(&format!("{}/evil-hop", server.origin()))
            .await
            .is_none());

        // BW-055 整套拉取一次返回 >20 条 medias 时仅发 1 次请求不重复拉取
        let all_season = client
            .fetch_all_collection_items("777", "season", None, &settings)
            .await
            .unwrap();
        assert_eq!(all_season.len(), 35);
        assert_eq!(server.count_path("/bili/x/space/fav/season/list"), 1);
    }

    #[tokio::test]
    async fn resolve_view_normalizes_protocol_relative_and_http_cover_urls() {
        let server = MockServer::start(|req| {
            let bvid = req.query_param("bvid").unwrap_or_default();
            let pic = match bvid.as_str() {
                "BV1proto000001" => "//i0.hdslb.com/bfs/archive/proto.jpg",
                "BV1trim0000001" => "  //i0.hdslb.com/bfs/archive/trimmed.jpg  ",
                "BV1http0000001" => "http://i0.hdslb.com/bfs/archive/http.jpg",
                "BV1https000001" => "https://i0.hdslb.com/bfs/archive/https.jpg",
                "BV1empty000001" => "",
                "BV1blank000001" => "   ",
                _ => return MockResponse::text(404, "not found"),
            };
            MockResponse::json(json!({
                "code": 0,
                "data": {
                    "bvid": bvid,
                    "title": "封面规范化测试",
                    "pic": pic,
                    "owner": {"name": "UP主"},
                    "cid": 1001,
                    "duration": 180,
                    "pages": []
                }
            }))
        })
        .await;
        let client = BiliClient::with_endpoints(BiliEndpoints::new(
            server.base_url("/bili"),
            server.base_url("/passport"),
        ))
        .unwrap();
        let settings = test_settings();

        let cases = [
            ("BV1proto000001", "https://i0.hdslb.com/bfs/archive/proto.jpg"),
            ("BV1trim0000001", "https://i0.hdslb.com/bfs/archive/trimmed.jpg"),
            ("BV1http0000001", "https://i0.hdslb.com/bfs/archive/http.jpg"),
            ("BV1https000001", "https://i0.hdslb.com/bfs/archive/https.jpg"),
            ("BV1empty000001", ""),
            ("BV1blank000001", ""),
        ];
        for (bvid, expected_cover) in cases {
            let resolved = client
                .resolve_view(Some(bvid), None, &settings)
                .await
                .unwrap();
            assert_eq!(resolved.cover, expected_cover, "cover mismatch for {bvid}");
            assert_eq!(
                resolved.items[0].cover, expected_cover,
                "item cover mismatch for {bvid}"
            );
        }
    }

    #[test]
    fn parse_nav_profile_normalizes_face_media_urls() {
        let make_payload = |face: Option<&str>| {
            let mut data = serde_json::Map::new();
            data.insert("isLogin".to_string(), json!(true));
            data.insert("mid".to_string(), json!(123456));
            data.insert("uname".to_string(), json!("测试用户"));
            if let Some(value) = face {
                data.insert("face".to_string(), json!(value));
            }
            json!({ "code": 0, "data": Value::Object(data) })
        };

        let cases = [
            (
                Some("//i0.hdslb.com/bfs/face/proto.jpg"),
                "https://i0.hdslb.com/bfs/face/proto.jpg",
            ),
            (
                Some("  //i0.hdslb.com/bfs/face/trimmed.jpg  "),
                "https://i0.hdslb.com/bfs/face/trimmed.jpg",
            ),
            (
                Some("http://i0.hdslb.com/bfs/face/http.jpg"),
                "https://i0.hdslb.com/bfs/face/http.jpg",
            ),
            (
                Some("https://i0.hdslb.com/bfs/face/https.jpg"),
                "https://i0.hdslb.com/bfs/face/https.jpg",
            ),
            (Some(""), ""),
            (Some("   "), ""),
            (None, ""),
        ];

        for (raw_face, expected_face) in cases {
            let profile = parse_nav_profile(&make_payload(raw_face))
                .expect("logged-in nav payload should parse");
            assert_eq!(
                profile.face, expected_face,
                "face mismatch for input {raw_face:?}"
            );
        }

        let logged_out = json!({
            "code": 0,
            "data": { "isLogin": false, "face": "//i0.hdslb.com/bfs/face/ignored.jpg" }
        });
        assert!(parse_nav_profile(&logged_out).is_none());
    }
}

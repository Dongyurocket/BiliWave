//! 双端共享应用更新检查、资产匹配与流式 SHA-256 下载校验模块。
//!
//! - 通过 GitHub Releases API（默认 `Dongyurocket/BiliWave/releases/latest`）检测新版本；
//! - 严格解析稳定版 SemVer（支持可选 `v`/`V` 前缀，默认忽略预发布版本，绝不提供降级）；
//! - 按目标平台匹配标准发布资产（`android-arm64.apk` / `x64-setup.exe` / `x64-portable.zip` / `macos-aarch64.dmg` / `macos-x64.dmg`）
//!   并从同 Release 的 `SHA256SUMS.txt` 提取预期 SHA-256 摘要；
//! - 仅允许 HTTPS 访问官方 GitHub 下载域名白名单，并在重定向每一跳强制复验；
//! - 流式下载至 `.part` 临时文件并同步计算 SHA-256，校验失败立即删除临时文件并拒绝安装。

use std::collections::BTreeMap;
use std::fmt::{self, Write as _};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

use reqwest::header::{ACCEPT, USER_AGENT};
use reqwest::redirect::Policy;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::io::AsyncWriteExt;
use url::Url;
use uuid::Uuid;

use crate::bilibili::build_default_http_client;
use crate::error::CoreError;

/// 默认 GitHub 仓库所有者。
pub const DEFAULT_GITHUB_OWNER: &str = "Dongyurocket";

/// 默认 GitHub 仓库名称。
pub const DEFAULT_GITHUB_REPO: &str = "BiliWave";

/// 默认 GitHub Releases 最新版本 API 地址。
pub const DEFAULT_RELEASES_LATEST_URL: &str =
    "https://api.github.com/repos/Dongyurocket/BiliWave/releases/latest";

/// 默认 GitHub Releases 网页兜底地址。
pub const DEFAULT_RELEASES_PAGE_URL: &str =
    "https://github.com/Dongyurocket/BiliWave/releases";

/// 允许的官方更新下载域名白名单（仅限 HTTPS）。
pub const ALLOWED_UPDATE_HOSTS: &[&str] = &[
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
];

const CHECK_TIMEOUT: Duration = Duration::from_secs(12);
const CHECKSUM_TIMEOUT: Duration = Duration::from_secs(10);
const CHECKSUM_MAX_RETRIES: usize = 1;
const DOWNLOAD_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const DOWNLOAD_READ_TIMEOUT: Duration = Duration::from_secs(30);
const MAX_REDIRECTS: usize = 5;
/// 更新包下载单文件体积上限：256 MB（防异常上游或 DoS 写满磁盘）。
pub const MAX_UPDATE_DOWNLOAD_BYTES: u64 = 256 * 1024 * 1024;
const UPDATE_USER_AGENT: &str = concat!("BiliWave/", env!("CARGO_PKG_VERSION"));

/// 稳定版语义化版本号（`MAJOR.MINOR.PATCH`）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
}

impl fmt::Display for SemVer {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}.{}.{}", self.major, self.minor, self.patch)
    }
}

fn parse_semver_allow_prerelease(raw: &str) -> Option<(SemVer, bool)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let without_v = trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed);
    // 忽略 `+build` 元数据。
    let without_build = without_v.split('+').next().unwrap_or("");
    if without_build.is_empty() {
        return None;
    }
    let (core, is_prerelease) = match without_build.split_once('-') {
        Some((prefix, pre)) => {
            if pre.trim().is_empty() {
                return None;
            }
            (prefix, true)
        }
        None => (without_build, false),
    };
    let mut parts = core.split('.');
    let major_s = parts.next()?;
    let minor_s = parts.next()?;
    let patch_s = parts.next()?;
    if parts.next().is_some() {
        return None;
    }
    let parse_part = |part: &str| -> Option<u64> {
        if part.is_empty() || !part.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        part.parse::<u64>().ok()
    };
    Some((
        SemVer {
            major: parse_part(major_s)?,
            minor: parse_part(minor_s)?,
            patch: parse_part(patch_s)?,
        },
        is_prerelease,
    ))
}

/// 严格解析稳定版 SemVer：支持可选前导 `v`/`V` 与可选 `+build` 元数据；
/// 默认拒绝含 `-prerelease`（如 `2.2.0-beta.1`）的预发布版本。
pub fn parse_semver(raw: &str) -> Option<SemVer> {
    parse_semver_allow_prerelease(raw).and_then(|(ver, is_pre)| (!is_pre).then_some(ver))
}

/// 判断 `latest` 是否严格新于 `current`：
/// - `latest` 必须为稳定版（忽略预发布目标，绝不降级）；
/// - 允许预发布版 `current`（如 `3.2.0-beta.1`）升级到同号或更高稳定版（如 `3.2.0`）。
pub fn is_newer_version(current: &str, latest: &str) -> bool {
    match (parse_semver_allow_prerelease(current), parse_semver(latest)) {
        (Some((cur, false)), Some(lat)) => lat > cur,
        (Some((cur, true)), Some(lat)) => lat >= cur,
        _ => false,
    }
}

/// 更新目标平台与运行模式。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum UpdateTarget {
    /// Android `arm64-v8a` APK。
    #[serde(rename = "android_arm64")]
    AndroidArm64,
    /// Windows x64 安装版（NSIS `setup.exe`）。
    #[serde(rename = "windows_installed")]
    WindowsInstalled,
    /// Windows x64 便携版（`portable.zip`）。
    #[serde(rename = "windows_portable")]
    WindowsPortable,
    /// macOS Apple Silicon（`aarch64`）DMG 镜像。
    #[serde(rename = "macos_arm64")]
    MacosArm64,
    /// macOS Intel（`x86_64`）DMG 镜像。
    #[serde(rename = "macos_x64")]
    MacosX64,
}

impl UpdateTarget {
    /// 从字符串解析更新目标（支持下划线/连字符及简写别名）。
    pub fn parse(raw: &str) -> Result<Self, CoreError> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "android_arm64" | "android-arm64" | "android" => Ok(Self::AndroidArm64),
            "windows_installed" | "windows-installed" | "windows_setup" | "installed" => {
                Ok(Self::WindowsInstalled)
            }
            "windows_portable" | "windows-portable" | "portable" => Ok(Self::WindowsPortable),
            "macos_arm64" | "macos-arm64" | "macos_aarch64" | "macos-aarch64" => {
                Ok(Self::MacosArm64)
            }
            "macos_x64" | "macos-x64" | "macos_x86_64" | "macos-x86_64" => Ok(Self::MacosX64),
            other => Err(CoreError::InvalidArgument(format!(
                "不支持的更新目标平台：{other}（支持 android_arm64、windows_installed、windows_portable、macos_arm64、macos_x64）"
            ))),
        }
    }

    /// 对应版本的标准发布资产文件名。
    pub fn expected_asset_name(self, version: &str) -> String {
        let clean = version
            .trim()
            .trim_start_matches('v')
            .trim_start_matches('V');
        match self {
            Self::AndroidArm64 => format!("BiliWave_{clean}_android-arm64.apk"),
            Self::WindowsInstalled => format!("BiliWave_{clean}_x64-setup.exe"),
            Self::WindowsPortable => format!("BiliWave_{clean}_x64-portable.zip"),
            Self::MacosArm64 => format!("BiliWave_{clean}_macos-aarch64.dmg"),
            Self::MacosX64 => format!("BiliWave_{clean}_macos-x64.dmg"),
        }
    }

    /// 兜底后缀匹配规则。
    pub fn asset_suffix(self) -> &'static str {
        match self {
            Self::AndroidArm64 => "_android-arm64.apk",
            Self::WindowsInstalled => "_x64-setup.exe",
            Self::WindowsPortable => "_x64-portable.zip",
            Self::MacosArm64 => "_macos-aarch64.dmg",
            Self::MacosX64 => "_macos-x64.dmg",
        }
    }
}

/// 可注入的更新检查端点与域名白名单配置（生产默认 GitHub 官方域，测试可指向本地 Mock）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdateEndpoints {
    /// Releases latest API URL。
    pub latest_release_url: String,
    /// 允许的下载域名白名单（小写精确主机名）。
    pub allowed_download_hosts: Vec<String>,
    /// 是否允许回环 `http://`（仅限离线单元测试 Mock 服务）。
    pub allow_http_loopback: bool,
}

impl Default for UpdateEndpoints {
    fn default() -> Self {
        Self {
            latest_release_url: DEFAULT_RELEASES_LATEST_URL.to_string(),
            allowed_download_hosts: ALLOWED_UPDATE_HOSTS
                .iter()
                .map(|host| (*host).to_string())
                .collect(),
            allow_http_loopback: false,
        }
    }
}

impl UpdateEndpoints {
    /// 构造指向本地回环 Mock HTTP 服务的测试配置。
    pub fn for_local_mock(latest_release_url: impl Into<String>) -> Self {
        let mut hosts: Vec<String> = ALLOWED_UPDATE_HOSTS
            .iter()
            .map(|host| (*host).to_string())
            .collect();
        hosts.push("127.0.0.1".to_string());
        hosts.push("localhost".to_string());
        Self {
            latest_release_url: latest_release_url.into(),
            allowed_download_hosts: hosts,
            allow_http_loopback: true,
        }
    }

    /// 按当前配置校验下载/校验和 URL 是否属于允许的协议与域名白名单。
    pub fn validate_url(&self, raw_url: &str) -> Result<Url, CoreError> {
        let host_refs: Vec<&str> = self
            .allowed_download_hosts
            .iter()
            .map(String::as_str)
            .collect();
        validate_release_download_url_with_hosts(raw_url, &host_refs, self.allow_http_loopback)
    }
}

/// 校验生产环境发布包下载 URL：仅允许 HTTPS 访问官方 GitHub 下载域名白名单。
pub fn validate_release_download_url(raw_url: &str) -> Result<Url, CoreError> {
    validate_release_download_url_with_hosts(raw_url, ALLOWED_UPDATE_HOSTS, false)
}

/// 校验发布包下载 URL（支持测试注入自定义白名单与回环 HTTP 开关）。
pub fn validate_release_download_url_with_hosts(
    raw_url: &str,
    allowed_hosts: &[&str],
    allow_http_loopback: bool,
) -> Result<Url, CoreError> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() || trimmed.chars().any(|ch| ch.is_control()) {
        return Err(CoreError::InvalidArgument("更新下载地址为空或包含非法控制字符".to_string()));
    }
    let parsed = Url::parse(trimmed)
        .map_err(|err| CoreError::InvalidArgument(format!("更新下载地址格式无效：{err}")))?;
    let host = parsed
        .host_str()
        .map(str::to_ascii_lowercase)
        .ok_or_else(|| CoreError::InvalidArgument("更新下载地址缺少主机名".to_string()))?;

    let is_loopback = matches!(host.as_str(), "127.0.0.1" | "localhost" | "::1" | "[::1]");
    match parsed.scheme() {
        "https" => {}
        "http" if allow_http_loopback && is_loopback => {}
        other => {
            return Err(CoreError::InvalidArgument(format!(
                "已拒绝非 HTTPS 更新下载协议：{other}"
            )));
        }
    }

    let allowed = allowed_hosts
        .iter()
        .any(|candidate| host == candidate.to_ascii_lowercase());
    if !allowed {
        return Err(CoreError::InvalidArgument(format!(
            "已拒绝不受信任的更新下载域名：{host}"
        )));
    }
    Ok(parsed)
}

/// 解析 `SHA256SUMS.txt` 内容为 `文件名 -> 64 位小写十六进制 SHA-256` 映射。
pub fn parse_sha256sums(content: &str) -> BTreeMap<String, String> {
    let mut map = BTreeMap::new();
    for raw_line in content.lines() {
        let line = raw_line.trim().trim_start_matches('\u{feff}');
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some(split_pos) = line.find(char::is_whitespace) else {
            continue;
        };
        let hash = &line[..split_pos];
        let rest = line[split_pos..].trim();
        let normalized_path = rest.trim_start_matches('*').replace('\\', "/");
        let filename = normalized_path
            .trim_start_matches("./")
            .trim_start_matches("dist/")
            .trim();
        if hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit()) && !filename.is_empty() {
            let normalized_hash = hash.to_ascii_lowercase();
            map.insert(filename.to_string(), normalized_hash.clone());
            if let Some(base) = filename.rsplit('/').next().filter(|n| !n.is_empty()) {
                if base != filename {
                    map.entry(base.to_string()).or_insert(normalized_hash);
                }
            }
        }
    }
    map
}

/// 在 `SHA256SUMS.txt` 文本中查找指定资产文件名的预期 SHA-256 摘要。
pub fn lookup_sha256_for_asset(content: &str, asset_name: &str) -> Option<String> {
    let sums = parse_sha256sums(content);
    let target = asset_name.trim();
    if let Some(found) = sums.get(target) {
        return Some(found.clone());
    }
    sums.iter()
        .find(|(name, _)| name.eq_ignore_ascii_case(target))
        .map(|(_, hash)| hash.clone())
}

/// 计算字节切片的小写十六进制 SHA-256 摘要。
pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    format_digest_hex(&hasher.finalize())
}

/// 以流式 64KB 缓冲计算本地文件的 64 位小写十六进制 SHA-256 摘要（供启动安装器前复检使用，`CD-02`）。
pub fn sha256_file_hex(path: &Path) -> Result<String, CoreError> {
    use std::io::Read;
    let mut file = fs::File::open(path).map_err(|err| CoreError::io(path, err))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf).map_err(|err| CoreError::io(path, err))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(format_digest_hex(&hasher.finalize()))
}

fn format_digest_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(&mut out, "{byte:02x}");
    }
    out
}

/// 更新检查结果（跨端 JSON 契约，字段均为 camelCase）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateCheckResult {
    /// 当前客户端版本（不含 `v` 前缀）。
    pub current_version: String,
    /// 最新 Release 版本（不含 `v` 前缀）。
    pub latest_version: String,
    /// 最新 Release 的 Git tag 名（如 `v2.2.0`）。
    pub tag_name: String,
    /// 是否存在可安装的更新版本（预发布与降级均为 `false`）。
    pub has_update: bool,
    /// Release 发布时间（ISO 8601 字符串）。
    pub published_at: String,
    /// Release 更新说明（Markdown 原文）。
    pub release_notes: String,
    /// Release 页面地址（浏览器兜底入口）。
    pub release_url: String,
    /// 匹配当前平台的安装包资产文件名。
    pub asset_name: Option<String>,
    /// 通过域名白名单校验的官方下载地址。
    pub download_url: Option<String>,
    /// 安装包字节大小。
    pub asset_size_bytes: Option<u64>,
    /// 从 `SHA256SUMS.txt` 解析出的 64 位小写 SHA-256（若提供）。
    pub expected_sha256: Option<String>,
    /// 是否成功从官方 `SHA256SUMS.txt` 获取到匹配的 SHA-256 校验和（`DEC-2` Fail-Closed）。
    #[serde(default)]
    pub sha256_verified: bool,
}

#[derive(Debug, Deserialize)]
struct GithubReleaseDto {
    #[serde(default)]
    tag_name: String,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    assets: Vec<GithubAssetDto>,
}

#[derive(Debug, Deserialize)]
struct GithubAssetDto {
    #[serde(default)]
    name: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    browser_download_url: String,
}

fn find_target_asset<'a>(
    assets: &'a [GithubAssetDto],
    target: UpdateTarget,
    latest_version: &str,
) -> Option<&'a GithubAssetDto> {
    let expected = target.expected_asset_name(latest_version);
    if let Some(exact) = assets
        .iter()
        .find(|asset| asset.name.eq_ignore_ascii_case(&expected))
    {
        return Some(exact);
    }
    let suffix = target.asset_suffix();
    assets
        .iter()
        .find(|asset| asset.name.to_ascii_lowercase().ends_with(suffix))
}

fn find_checksums_asset(assets: &[GithubAssetDto]) -> Option<&GithubAssetDto> {
    assets
        .iter()
        .find(|asset| asset.name.eq_ignore_ascii_case("SHA256SUMS.txt"))
}

/// 使用默认官方 GitHub Releases 端点检查更新。
pub async fn check_latest_release(
    http: &reqwest::Client,
    current_version: &str,
    target: UpdateTarget,
) -> Result<UpdateCheckResult, CoreError> {
    check_latest_release_with_endpoints(http, current_version, target, &UpdateEndpoints::default())
        .await
}

/// 使用可配置端点检查更新（支持离线 Mock 测试，所有重定向跳均强制走白名单复验）。
pub async fn check_latest_release_with_endpoints(
    _http: &reqwest::Client,
    current_version: &str,
    target: UpdateTarget,
    endpoints: &UpdateEndpoints,
) -> Result<UpdateCheckResult, CoreError> {
    endpoints.validate_url(&endpoints.latest_release_url)?;
    let check_http = build_check_client(endpoints)?;

    let response = check_http
        .get(&endpoints.latest_release_url)
        .header(ACCEPT, "application/vnd.github+json")
        .header(USER_AGENT, UPDATE_USER_AGENT)
        .timeout(CHECK_TIMEOUT)
        .send()
        .await
        .map_err(|err| CoreError::upstream(format!("检查更新网络请求失败：{err}")))?;

    let status = response.status();
    if !status.is_success() {
        return Err(CoreError::upstream(format!(
            "检查更新失败：GitHub Releases 返回 HTTP {}",
            status.as_u16()
        )));
    }

    let release: GithubReleaseDto = response
        .json()
        .await
        .map_err(|err| CoreError::parse(format!("解析 GitHub Release 响应失败：{err}")))?;

    let clean_current = current_version
        .trim()
        .trim_start_matches('v')
        .trim_start_matches('V')
        .to_string();
    let tag_name = release.tag_name.trim().to_string();
    let latest_version = tag_name
        .trim_start_matches('v')
        .trim_start_matches('V')
        .to_string();

    let has_update =
        !release.draft && !release.prerelease && is_newer_version(&clean_current, &tag_name);

    let release_url = if release.html_url.trim().is_empty() {
        DEFAULT_RELEASES_PAGE_URL.to_string()
    } else {
        endpoints.validate_url(&release.html_url)?.to_string()
    };

    let matched_asset = find_target_asset(&release.assets, target, &latest_version);
    let (asset_name, download_url, asset_size_bytes) = match matched_asset {
        Some(asset) => {
            let validated_url = if asset.browser_download_url.trim().is_empty() {
                None
            } else {
                Some(endpoints.validate_url(&asset.browser_download_url)?.to_string())
            };
            (
                Some(asset.name.clone()),
                validated_url,
                Some(asset.size),
            )
        }
        None => (None, None, None),
    };

    let mut expected_sha256: Option<String> = None;
    if has_update {
        if let (Some(asset_file), Some(checksums_asset)) =
            (asset_name.as_deref(), find_checksums_asset(&release.assets))
        {
            let checksums_url = endpoints.validate_url(&checksums_asset.browser_download_url)?;
            let mut last_err: Option<CoreError> = None;
            for attempt in 0..=CHECKSUM_MAX_RETRIES {
                if attempt > 0 {
                    tokio::time::sleep(Duration::from_millis(200)).await;
                }
                match check_http
                    .get(checksums_url.clone())
                    .header(USER_AGENT, UPDATE_USER_AGENT)
                    .timeout(CHECKSUM_TIMEOUT)
                    .send()
                    .await
                {
                    Ok(resp) => {
                        let status = resp.status();
                        if status.is_success() {
                            let text = resp.text().await.map_err(|err| {
                                CoreError::upstream(format!(
                                    "读取官方校验文件 SHA256SUMS.txt 失败：{err}"
                                ))
                            })?;
                            expected_sha256 = lookup_sha256_for_asset(&text, asset_file);
                            last_err = None;
                            break;
                        }
                        if status.as_u16() == 404 {
                            last_err = None;
                            break;
                        }
                        let err = CoreError::upstream(format!(
                            "获取官方校验文件 SHA256SUMS.txt 失败：HTTP {}",
                            status.as_u16()
                        ));
                        last_err = Some(err);
                        if !status.is_server_error() {
                            break;
                        }
                    }
                    Err(err) => {
                        last_err = Some(CoreError::upstream(format!(
                            "获取官方校验文件 SHA256SUMS.txt 网络失败：{err}"
                        )));
                    }
                }
            }
            if let Some(err) = last_err {
                return Err(err);
            }
        }
    }

    let sha256_verified = expected_sha256.is_some();

    Ok(UpdateCheckResult {
        current_version: clean_current,
        latest_version,
        tag_name,
        has_update,
        published_at: release.published_at.unwrap_or_default(),
        release_notes: release.body.unwrap_or_default(),
        release_url,
        asset_name,
        download_url,
        asset_size_bytes,
        expected_sha256,
        sha256_verified,
    })
}

fn build_validated_redirect_policy(endpoints: &UpdateEndpoints) -> Policy {
    let endpoints_for_redirect = endpoints.clone();
    Policy::custom(move |attempt| {
        if attempt.previous().len() >= MAX_REDIRECTS {
            return attempt.error("更新请求重定向次数过多");
        }
        if let Err(err) = endpoints_for_redirect.validate_url(attempt.url().as_str()) {
            return attempt.error(err.to_string());
        }
        attempt.follow()
    })
}

fn build_check_client(endpoints: &UpdateEndpoints) -> Result<reqwest::Client, CoreError> {
    reqwest::Client::builder()
        .connect_timeout(CHECK_TIMEOUT)
        .timeout(CHECK_TIMEOUT)
        .redirect(build_validated_redirect_policy(endpoints))
        .build()
        .map_err(|err| CoreError::upstream(format!("初始化更新检查 HTTP 客户端失败：{err}")))
}

fn build_download_client(endpoints: &UpdateEndpoints) -> Result<reqwest::Client, CoreError> {
    reqwest::Client::builder()
        .connect_timeout(DOWNLOAD_CONNECT_TIMEOUT)
        .read_timeout(DOWNLOAD_READ_TIMEOUT)
        .redirect(build_validated_redirect_policy(endpoints))
        .build()
        .map_err(|err| CoreError::upstream(format!("初始化更新下载 HTTP 客户端失败：{err}")))
}

fn unique_part_path(dest_path: &Path) -> PathBuf {
    let file_name = dest_path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("update.bin");
    let part_name = format!(
        ".{file_name}.{}.{}.part",
        std::process::id(),
        Uuid::new_v4().simple()
    );
    match dest_path.parent() {
        Some(parent) if !parent.as_os_str().is_empty() => parent.join(part_name),
        _ => PathBuf::from(part_name),
    }
}

/// 严格要求必填 64 位 SHA-256 摘要的流式更新包下载与校验（推荐新调用方使用，`BW-095`）。
pub async fn download_and_verify_update_strict<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: &str,
    on_progress: F,
) -> Result<String, CoreError>
where
    F: FnMut(u64, Option<u64>),
{
    download_and_verify_update_strict_with_endpoints(
        url,
        dest_path,
        expected_sha256,
        &UpdateEndpoints::default(),
        on_progress,
    )
    .await
}

/// 带自定义端点/域名白名单的严格非空 SHA-256 流式下载校验（支持离线 Mock 测试）。
pub async fn download_and_verify_update_strict_with_endpoints<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: &str,
    endpoints: &UpdateEndpoints,
    on_progress: F,
) -> Result<String, CoreError>
where
    F: FnMut(u64, Option<u64>),
{
    download_and_verify_update_with_limit(
        url,
        dest_path,
        expected_sha256,
        endpoints,
        MAX_UPDATE_DOWNLOAD_BYTES,
        on_progress,
    )
    .await
}

/// 流式下载更新包至 `dest_path`（向后兼容 `Option<&str>` 包装；新调用方请优先使用 [`download_and_verify_update_strict`]）。
///
/// 先异步流式写 `.part` 临时文件并同步计算 SHA-256（受 256 MB 单文件上限约束），
/// 校验通过后原子重命名至 `dest_path`，校验失败或任意错误均清理 `.part` 文件。
pub async fn download_and_verify_update<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: Option<&str>,
    on_progress: F,
) -> Result<String, CoreError>
where
    F: FnMut(u64, Option<u64>),
{
    download_and_verify_update_with_endpoints(
        url,
        dest_path,
        expected_sha256,
        &UpdateEndpoints::default(),
        on_progress,
    )
    .await
}

/// 带自定义端点/域名白名单的流式下载与 SHA-256 校验（向后兼容 `Option<&str>` 包装）。
pub async fn download_and_verify_update_with_endpoints<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: Option<&str>,
    endpoints: &UpdateEndpoints,
    on_progress: F,
) -> Result<String, CoreError>
where
    F: FnMut(u64, Option<u64>),
{
    let raw_sha = expected_sha256
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            CoreError::InvalidArgument(
                "缺少官方 SHA-256 校验摘要，已拒绝应用内自动下载，请前往 GitHub Releases 页面手动下载"
                    .to_string(),
            )
        })?;
    download_and_verify_update_strict_with_endpoints(
        url,
        dest_path,
        raw_sha,
        endpoints,
        on_progress,
    )
    .await
}

async fn download_and_verify_update_with_limit<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: &str,
    endpoints: &UpdateEndpoints,
    max_bytes: u64,
    mut on_progress: F,
) -> Result<String, CoreError>
where
    F: FnMut(u64, Option<u64>),
{
    let validated_url = endpoints.validate_url(url)?;

    let trimmed_sha = expected_sha256.trim();
    if trimmed_sha.is_empty() {
        return Err(CoreError::InvalidArgument(
            "缺少官方 SHA-256 校验摘要，已拒绝应用内自动下载，请前往 GitHub Releases 页面手动下载"
                .to_string(),
        ));
    }
    if trimmed_sha.len() != 64 || !trimmed_sha.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(CoreError::InvalidArgument(
            "预期 SHA-256 摘要格式无效（必须为 64 位十六进制字符串）".to_string(),
        ));
    }
    let normalized_expected = trimmed_sha.to_ascii_lowercase();

    if let Some(parent) = dest_path.parent() {
        if !parent.as_os_str().is_empty() {
            tokio::fs::create_dir_all(parent)
                .await
                .map_err(|err| CoreError::io(parent, err))?;
        }
    }

    let client = build_download_client(endpoints)?;
    let mut response = client
        .get(validated_url)
        .header(USER_AGENT, UPDATE_USER_AGENT)
        .send()
        .await
        .map_err(|err| CoreError::upstream(format!("下载更新包失败：{err}")))?;

    let status = response.status();
    if !status.is_success() {
        return Err(CoreError::upstream(format!(
            "下载更新包失败：服务器返回 HTTP {}",
            status.as_u16()
        )));
    }

    let total_bytes = response.content_length();
    if total_bytes.is_some_and(|n| n > max_bytes) {
        return Err(CoreError::upstream(format!(
            "更新包体积超出安全上限（{} 字节，上限 {} 字节），已拒绝下载",
            total_bytes.unwrap_or(0),
            max_bytes
        )));
    }

    let part_path = unique_part_path(dest_path);
    let mut file = tokio::fs::File::create(&part_path)
        .await
        .map_err(|err| CoreError::io(&part_path, err))?;
    let mut hasher = Sha256::new();
    let mut downloaded: u64 = 0;

    on_progress(0, total_bytes);

    loop {
        let chunk = match response.chunk().await {
            Ok(Some(chunk)) => chunk,
            Ok(None) => break,
            Err(err) => {
                drop(file);
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(CoreError::upstream(format!("读取更新包数据流失败：{err}")));
            }
        };
        let next_downloaded = downloaded.saturating_add(chunk.len() as u64);
        if next_downloaded > max_bytes {
            drop(file);
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(CoreError::upstream(format!(
                "更新包下载大小超出安全上限（{} 字节），已中止并清理临时文件",
                max_bytes
            )));
        }
        if let Err(err) = file.write_all(&chunk).await {
            drop(file);
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(CoreError::io(&part_path, err));
        }
        hasher.update(&chunk);
        downloaded = next_downloaded;
        on_progress(downloaded, total_bytes);
    }

    if let Err(err) = file.flush().await {
        drop(file);
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(CoreError::io(&part_path, err));
    }
    if let Err(err) = file.sync_all().await {
        drop(file);
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(CoreError::io(&part_path, err));
    }
    drop(file);

    let actual_sha256 = format_digest_hex(&hasher.finalize());
    if actual_sha256 != normalized_expected {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(CoreError::upstream(format!(
            "更新包 SHA-256 校验失败，已删除损坏文件并拒绝安装（期望 {normalized_expected}，实际 {actual_sha256}）"
        )));
    }

    if let Err(err) = crate::util::replace_file_atomic(&part_path, dest_path) {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(CoreError::io(dest_path, err));
    }

    Ok(actual_sha256)
}

/// 封装共享 HTTP 连接池与端点配置的更新客户端（供 FFI 与桌面宿主复用）。
#[derive(Debug, Clone)]
pub struct UpdateClient {
    http: reqwest::Client,
    endpoints: UpdateEndpoints,
}

impl UpdateClient {
    /// 以默认 `rustls-tls` 客户端与官方 GitHub 端点构造更新客户端。
    pub fn new() -> Result<Self, CoreError> {
        Ok(Self {
            http: build_default_http_client()?,
            endpoints: UpdateEndpoints::default(),
        })
    }

    /// 复用已有 `reqwest::Client` 与自定义端点构造更新客户端。
    pub fn from_shared(http: reqwest::Client, endpoints: UpdateEndpoints) -> Self {
        Self { http, endpoints }
    }

    /// 检查最新稳定版 Release。
    pub async fn check_latest_release(
        &self,
        current_version: &str,
        target: UpdateTarget,
    ) -> Result<UpdateCheckResult, CoreError> {
        check_latest_release_with_endpoints(&self.http, current_version, target, &self.endpoints)
            .await
    }

    /// 下载更新包并校验 SHA-256（严格必填非空 SHA-256，`BW-095`）。
    pub async fn download_and_verify_update_strict<F>(
        &self,
        url: &str,
        dest_path: &Path,
        expected_sha256: &str,
        on_progress: F,
    ) -> Result<String, CoreError>
    where
        F: FnMut(u64, Option<u64>),
    {
        download_and_verify_update_strict_with_endpoints(
            url,
            dest_path,
            expected_sha256,
            &self.endpoints,
            on_progress,
        )
        .await
    }

    /// 下载更新包并校验 SHA-256（向后兼容 `Option<&str>` 包装）。
    pub async fn download_and_verify_update<F>(
        &self,
        url: &str,
        dest_path: &Path,
        expected_sha256: Option<&str>,
        on_progress: F,
    ) -> Result<String, CoreError>
    where
        F: FnMut(u64, Option<u64>),
    {
        download_and_verify_update_with_endpoints(
            url,
            dest_path,
            expected_sha256,
            &self.endpoints,
            on_progress,
        )
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::TempDir;
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    struct MockHttpServer {
        base_url: String,
    }

    impl MockHttpServer {
        async fn start<F>(handler: F) -> Self
        where
            F: Fn(&str) -> (u16, &'static str, Vec<u8>) + Send + Sync + 'static,
        {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let handler = Arc::new(handler);
            tokio::spawn(async move {
                loop {
                    let Ok((mut stream, _)) = listener.accept().await else {
                        break;
                    };
                    let handler = Arc::clone(&handler);
                    tokio::spawn(async move {
                        let mut buf = [0u8; 4096];
                        let Ok(n) = stream.read(&mut buf).await else {
                            return;
                        };
                        if n == 0 {
                            return;
                        }
                        let req_str = String::from_utf8_lossy(&buf[..n]);
                        let target = req_str
                            .lines()
                            .next()
                            .unwrap_or("")
                            .split_whitespace()
                            .nth(1)
                            .unwrap_or("/");
                        let (status, content_type, body) = handler(target);
                        let header = format!(
                            "HTTP/1.1 {status} OK\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = stream.write_all(header.as_bytes()).await;
                        let _ = stream.write_all(&body).await;
                    });
                }
            });
            Self {
                base_url: format!("http://{addr}"),
            }
        }
    }

    #[test]
    fn semver_parser_and_comparator_handle_v_prefix_prerelease_and_downgrade() {
        assert_eq!(
            parse_semver("2.1.0"),
            Some(SemVer { major: 2, minor: 1, patch: 0 })
        );
        assert_eq!(
            parse_semver("v2.2.3"),
            Some(SemVer { major: 2, minor: 2, patch: 3 })
        );
        assert_eq!(
            parse_semver("V10.0.1+build.42"),
            Some(SemVer { major: 10, minor: 0, patch: 1 })
        );
        assert_eq!(parse_semver("2.2.0-beta.1"), None);
        assert_eq!(parse_semver("v2.2.0-rc.1"), None);
        assert_eq!(parse_semver("2.2"), None);
        assert_eq!(parse_semver(""), None);
        assert_eq!(parse_semver("not-a-version"), None);

        assert!(is_newer_version("2.1.0", "v2.2.0"));
        assert!(is_newer_version("v2.1.0", "2.1.1"));
        assert!(is_newer_version("2.1.9", "2.1.10"));
        assert!(!is_newer_version("2.1.0", "2.1.0"));
        assert!(!is_newer_version("2.1.0", "v2.1.0"));
        assert!(!is_newer_version("2.2.0", "2.1.0"));
        assert!(!is_newer_version("2.1.0", "2.2.0-beta.1"));
        // BW-020: 允许预发布版 current 升级至同号或更高稳定版 latest，但不升向另一个预发布或降级。
        assert!(is_newer_version("2.2.0-beta.1", "2.2.0"));
        assert!(is_newer_version("v2.2.0-rc.1", "v2.3.0"));
        assert!(!is_newer_version("2.2.0-beta.1", "2.1.9"));
        assert!(!is_newer_version("2.2.0-beta.1", "2.2.0-beta.2"));
    }

    #[test]
    fn sha256sums_parser_extracts_matching_asset_hashes() {
        let content = "\u{feff}# comment\n\
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  BiliWave_2.2.0_android-arm64.apk\n\
            BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB *BiliWave_2.2.0_x64-setup.exe\r\n\
            cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc  dist/BiliWave_2.2.0_x64-portable.zip\n\
            dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd  dist\\win\\BiliWave_2.2.0_macos-aarch64.dmg\n\
            not_a_hash  ignored.bin\n";

        assert_eq!(
            lookup_sha256_for_asset(content, "BiliWave_2.2.0_android-arm64.apk").as_deref(),
            Some("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
        );
        assert_eq!(
            lookup_sha256_for_asset(content, "BiliWave_2.2.0_x64-setup.exe").as_deref(),
            Some("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
        );
        assert_eq!(
            lookup_sha256_for_asset(content, "BiliWave_2.2.0_x64-portable.zip").as_deref(),
            Some("cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc")
        );
        // BW-095: 规整 Windows 反斜杠路径后可按文件名精准查找。
        assert_eq!(
            lookup_sha256_for_asset(content, "BiliWave_2.2.0_macos-aarch64.dmg").as_deref(),
            Some("dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd")
        );
        assert_eq!(lookup_sha256_for_asset(content, "missing.apk"), None);
    }

    #[test]
    fn download_url_allowlist_accepts_github_https_and_rejects_untrusted_hosts() {
        for ok_url in [
            "https://github.com/Dongyurocket/BiliWave/releases/download/v2.2.0/BiliWave_2.2.0_android-arm64.apk",
            "https://api.github.com/repos/Dongyurocket/BiliWave/releases/latest",
            "https://objects.githubusercontent.com/github-production-release-asset/foo",
            "https://release-assets.githubusercontent.com/github-production-release-asset/bar",
        ] {
            assert!(
                validate_release_download_url(ok_url).is_ok(),
                "expected allowed URL: {ok_url}"
            );
        }

        for bad_url in [
            "http://github.com/Dongyurocket/BiliWave/releases/download/v2.2.0/app.apk",
            "https://evil.example.com/BiliWave_2.2.0_android-arm64.apk",
            "https://github.com.evil.example/app.apk",
            "https://notgithub.com/app.apk",
            "file:///C:/Windows/win.ini",
            "javascript:alert(1)",
            "",
        ] {
            assert!(
                validate_release_download_url(bad_url).is_err(),
                "expected rejected URL: {bad_url}"
            );
        }
    }

    #[tokio::test]
    async fn check_latest_release_matches_all_three_targets_and_parses_sha256() {
        let apk_sha = "1111111111111111111111111111111111111111111111111111111111111111";
        let exe_sha = "2222222222222222222222222222222222222222222222222222222222222222";
        let zip_sha = "3333333333333333333333333333333333333333333333333333333333333333";
        let sums_body = format!(
            "{apk_sha}  BiliWave_2.2.0_android-arm64.apk\n\
             {exe_sha}  BiliWave_2.2.0_x64-setup.exe\n\
             {zip_sha}  BiliWave_2.2.0_x64-portable.zip\n"
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let base_for_task = base_url.clone();
        let sums_for_task = sums_body.clone();
        tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let base = base_for_task.clone();
                let sums = sums_for_task.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = stream.read(&mut buf).await else {
                        return;
                    };
                    if n == 0 {
                        return;
                    }
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .unwrap_or("")
                        .split_whitespace()
                        .nth(1)
                        .unwrap_or("/");
                    let (status, ct, body) = match path {
                        "/releases/latest" => (
                            200,
                            "application/json",
                            serde_json::json!({
                                "tag_name": "v2.2.0",
                                "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.2.0",
                                "body": "## 更新内容\n- 新增应用内更新检查",
                                "published_at": "2026-12-22T12:00:00Z",
                                "draft": false,
                                "prerelease": false,
                                "assets": [
                                    {
                                        "name": "BiliWave_2.2.0_android-arm64.apk",
                                        "size": 9_000_000,
                                        "browser_download_url": format!("{base}/dl/BiliWave_2.2.0_android-arm64.apk")
                                    },
                                    {
                                        "name": "BiliWave_2.2.0_x64-setup.exe",
                                        "size": 3_000_000,
                                        "browser_download_url": format!("{base}/dl/BiliWave_2.2.0_x64-setup.exe")
                                    },
                                    {
                                        "name": "BiliWave_2.2.0_x64-portable.zip",
                                        "size": 3_500_000,
                                        "browser_download_url": format!("{base}/dl/BiliWave_2.2.0_x64-portable.zip")
                                    },
                                    {
                                        "name": "SHA256SUMS.txt",
                                        "size": sums.len(),
                                        "browser_download_url": format!("{base}/dl/SHA256SUMS.txt")
                                    }
                                ]
                            })
                            .to_string()
                            .into_bytes(),
                        ),
                        "/releases/prerelease" => (
                            200,
                            "application/json",
                            serde_json::json!({
                                "tag_name": "v2.3.0-beta.1",
                                "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.3.0-beta.1",
                                "body": "beta",
                                "published_at": "2026-12-23T00:00:00Z",
                                "draft": false,
                                "prerelease": true,
                                "assets": []
                            })
                            .to_string()
                            .into_bytes(),
                        ),
                        "/dl/SHA256SUMS.txt" => (200, "text/plain", sums.into_bytes()),
                        _ => (404, "text/plain", b"not found".to_vec()),
                    };
                    let header = format!(
                        "HTTP/1.1 {status} OK\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = stream.write_all(header.as_bytes()).await;
                    let _ = stream.write_all(&body).await;
                });
            }
        });

        let http = build_default_http_client().unwrap();
        let endpoints = UpdateEndpoints::for_local_mock(format!("{base_url}/releases/latest"));

        // 1. Android newer version detected + SHA-256 parsed.
        let android = check_latest_release_with_endpoints(
            &http,
            "2.1.0",
            UpdateTarget::AndroidArm64,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(android.has_update);
        assert_eq!(android.current_version, "2.1.0");
        assert_eq!(android.latest_version, "2.2.0");
        assert_eq!(android.tag_name, "v2.2.0");
        assert_eq!(
            android.asset_name.as_deref(),
            Some("BiliWave_2.2.0_android-arm64.apk")
        );
        assert_eq!(android.asset_size_bytes, Some(9_000_000));
        assert_eq!(android.expected_sha256.as_deref(), Some(apk_sha));

        // 2. Windows Installed target matched.
        let win_setup = check_latest_release_with_endpoints(
            &http,
            "2.1.0",
            UpdateTarget::WindowsInstalled,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(win_setup.has_update);
        assert_eq!(
            win_setup.asset_name.as_deref(),
            Some("BiliWave_2.2.0_x64-setup.exe")
        );
        assert_eq!(win_setup.expected_sha256.as_deref(), Some(exe_sha));

        // 3. Windows Portable target matched.
        let win_port = check_latest_release_with_endpoints(
            &http,
            "2.1.0",
            UpdateTarget::WindowsPortable,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(win_port.has_update);
        assert_eq!(
            win_port.asset_name.as_deref(),
            Some("BiliWave_2.2.0_x64-portable.zip")
        );
        assert_eq!(win_port.expected_sha256.as_deref(), Some(zip_sha));

        // 4. Already latest -> has_update = false.
        let same = check_latest_release_with_endpoints(
            &http,
            "2.2.0",
            UpdateTarget::AndroidArm64,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(!same.has_update);

        // 5. Prerelease ignored -> has_update = false.
        let pre_endpoints =
            UpdateEndpoints::for_local_mock(format!("{base_url}/releases/prerelease"));
        let pre = check_latest_release_with_endpoints(
            &http,
            "2.1.0",
            UpdateTarget::AndroidArm64,
            &pre_endpoints,
        )
        .await
        .unwrap();
        assert!(!pre.has_update);
    }

    #[tokio::test]
    async fn download_and_verify_update_passes_valid_sha_rejects_tampered_and_blocks_evil_host() {
        let payload = b"BiliWave update package binary payload v2.2.0".to_vec();
        let expected_hash = sha256_hex(&payload);
        let payload_clone = payload.clone();

        let mock = MockHttpServer::start(move |path| match path {
            "/dl/good.apk" => (200, "application/octet-stream", payload_clone.clone()),
            _ => (404, "text/plain", b"not found".to_vec()),
        })
        .await;

        let endpoints = UpdateEndpoints::for_local_mock(format!("{}/releases/latest", mock.base_url));
        let tmp = TempDir::new("update-download");
        let good_dest = tmp.path().join("updates").join("BiliWave_2.2.0_android-arm64.apk");

        // 1. Valid download + SHA-256 verification succeeds and emits progress.
        let mut progress_events = Vec::new();
        let actual_hash = download_and_verify_update_with_endpoints(
            &format!("{}/dl/good.apk", mock.base_url),
            &good_dest,
            Some(&expected_hash),
            &endpoints,
            |downloaded, total| progress_events.push((downloaded, total)),
        )
        .await
        .unwrap();

        assert_eq!(actual_hash, expected_hash);
        assert_eq!(fs::read(&good_dest).unwrap(), payload);
        assert!(progress_events.len() >= 2);
        assert_eq!(
            progress_events.last().copied(),
            Some((payload.len() as u64, Some(payload.len() as u64)))
        );
        // No leftover .part temp files.
        for entry in fs::read_dir(good_dest.parent().unwrap()).unwrap() {
            let name = entry.unwrap().file_name().to_string_lossy().to_string();
            assert!(!name.ends_with(".part"), "unexpected leftover part file: {name}");
        }

        // 2. SHA-256 mismatch rejects and deletes temp .part file (never creates dest_path).
        let bad_dest = tmp.path().join("updates").join("tampered.apk");
        let wrong_hash = "0".repeat(64);
        let err = download_and_verify_update_with_endpoints(
            &format!("{}/dl/good.apk", mock.base_url),
            &bad_dest,
            Some(&wrong_hash),
            &endpoints,
            |_, _| {},
        )
        .await
        .unwrap_err();
        assert!(err.to_string().contains("SHA-256 校验失败"));
        assert!(!bad_dest.exists());
        for entry in fs::read_dir(bad_dest.parent().unwrap()).unwrap() {
            let name = entry.unwrap().file_name().to_string_lossy().to_string();
            assert!(!name.ends_with(".part"), "mismatch must clean part file: {name}");
        }

        // 3. Disallowed host rejected immediately before network download.
        let evil_dest = tmp.path().join("updates").join("evil.apk");
        let evil_err = download_and_verify_update(
            "https://evil.example.com/BiliWave_2.2.0_android-arm64.apk",
            &evil_dest,
            Some(&expected_hash),
            |_, _| {},
        )
        .await
        .unwrap_err();
        assert!(matches!(evil_err, CoreError::InvalidArgument(_)));
        assert!(!evil_dest.exists());

        // 4. DEC-2 Fail-Closed: missing or empty expected_sha256 MUST refuse download.
        for missing_sha in [None, Some(""), Some("   ")] {
            let no_sha_dest = tmp.path().join("updates").join("no_sha.exe");
            let err = download_and_verify_update_with_endpoints(
                &format!("{}/dl/good.apk", mock.base_url),
                &no_sha_dest,
                missing_sha,
                &endpoints,
                |_, _| {},
            )
            .await
            .unwrap_err();
            assert!(matches!(err, CoreError::InvalidArgument(_)));
            assert!(err.to_string().contains("SHA-256"));
            assert!(!no_sha_dest.exists());
        }

        // 5. sha256_file_hex streaming file digest matches sha256_hex.
        assert_eq!(sha256_file_hex(&good_dest).unwrap(), expected_hash);
    }

    #[tokio::test]
    async fn check_latest_release_validates_html_url_and_reports_sha256_verified() {
        let mock = MockHttpServer::start(move |path| match path {
            "/releases/evil-html" => (
                200,
                "application/json",
                serde_json::json!({
                    "tag_name": "v2.6.0",
                    "html_url": "https://evil.example/phish",
                    "body": "evil",
                    "published_at": "2026-12-23T00:00:00Z",
                    "draft": false,
                    "prerelease": false,
                    "assets": []
                })
                .to_string()
                .into_bytes(),
            ),
            "/releases/no-sums" => (
                200,
                "application/json",
                serde_json::json!({
                    "tag_name": "v2.6.0",
                    "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v2.6.0",
                    "body": "no checksums",
                    "published_at": "2026-12-23T00:00:00Z",
                    "draft": false,
                    "prerelease": false,
                    "assets": [
                        {
                            "name": "BiliWave_2.6.0_x64-setup.exe",
                            "size": 12345,
                            "browser_download_url": "https://github.com/Dongyurocket/BiliWave/releases/download/v2.6.0/BiliWave_2.6.0_x64-setup.exe"
                        }
                    ]
                })
                .to_string()
                .into_bytes(),
            ),
            _ => (404, "text/plain", b"not found".to_vec()),
        })
        .await;

        let http = build_default_http_client().unwrap();

        // Untrusted release.html_url is rejected (CD-02).
        let evil_ep = UpdateEndpoints::for_local_mock(format!("{}/releases/evil-html", mock.base_url));
        let evil_err = check_latest_release_with_endpoints(
            &http,
            "2.5.0",
            UpdateTarget::WindowsInstalled,
            &evil_ep,
        )
        .await
        .unwrap_err();
        assert!(matches!(evil_err, CoreError::InvalidArgument(_)));

        // Missing SHA256SUMS sets sha256_verified = false and expected_sha256 = None.
        let no_sums_ep = UpdateEndpoints::for_local_mock(format!("{}/releases/no-sums", mock.base_url));
        let res = check_latest_release_with_endpoints(
            &http,
            "2.5.0",
            UpdateTarget::WindowsInstalled,
            &no_sums_ep,
        )
        .await
        .unwrap();
        assert!(res.has_update);
        assert!(!res.sha256_verified);
        assert_eq!(res.expected_sha256, None);
    }

    #[test]
    fn update_target_parse_and_naming_support_macos_arm64_and_x64() {
        for raw in ["macos_arm64", "macos-arm64", "macos_aarch64", "MACOS-AARCH64"] {
            assert_eq!(UpdateTarget::parse(raw).unwrap(), UpdateTarget::MacosArm64);
        }
        for raw in ["macos_x64", "macos-x64", "macos_x86_64", "MACOS-X86_64"] {
            assert_eq!(UpdateTarget::parse(raw).unwrap(), UpdateTarget::MacosX64);
        }
        assert!(UpdateTarget::parse("macos_universal").is_err());

        assert_eq!(
            UpdateTarget::MacosArm64.expected_asset_name("v3.1.0"),
            "BiliWave_3.1.0_macos-aarch64.dmg"
        );
        assert_eq!(
            UpdateTarget::MacosX64.expected_asset_name("3.1.0"),
            "BiliWave_3.1.0_macos-x64.dmg"
        );
        assert_eq!(UpdateTarget::MacosArm64.asset_suffix(), "_macos-aarch64.dmg");
        assert_eq!(UpdateTarget::MacosX64.asset_suffix(), "_macos-x64.dmg");
    }

    #[tokio::test]
    async fn check_latest_release_matches_macos_targets_and_parses_dmg_sha256() {
        let arm64_sha = "4444444444444444444444444444444444444444444444444444444444444444";
        let x64_sha = "5555555555555555555555555555555555555555555555555555555555555555";
        let sums_body = format!(
            "{arm64_sha}  BiliWave_3.1.0_macos-aarch64.dmg\n\
             {x64_sha}  BiliWave_3.1.0_macos-x64.dmg\n"
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let base_for_task = base_url.clone();
        let sums_for_task = sums_body.clone();
        tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let base = base_for_task.clone();
                let sums = sums_for_task.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = stream.read(&mut buf).await else {
                        return;
                    };
                    if n == 0 {
                        return;
                    }
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .unwrap_or("")
                        .split_whitespace()
                        .nth(1)
                        .unwrap_or("/");
                    let (status, ct, body) = match path {
                        "/releases/latest" => (
                            200,
                            "application/json",
                            serde_json::json!({
                                "tag_name": "v3.1.0",
                                "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v3.1.0",
                                "body": "## v3.1.0\n- macOS DMG 支持",
                                "published_at": "2026-12-24T12:00:00Z",
                                "draft": false,
                                "prerelease": false,
                                "assets": [
                                    {
                                        "name": "BiliWave_3.1.0_macos-aarch64.dmg",
                                        "size": 5_200_000,
                                        "browser_download_url": format!("{base}/dl/BiliWave_3.1.0_macos-aarch64.dmg")
                                    },
                                    {
                                        "name": "BiliWave_3.1.0_macos-x64.dmg",
                                        "size": 5_400_000,
                                        "browser_download_url": format!("{base}/dl/BiliWave_3.1.0_macos-x64.dmg")
                                    },
                                    {
                                        "name": "SHA256SUMS.txt",
                                        "size": sums.len(),
                                        "browser_download_url": format!("{base}/dl/SHA256SUMS.txt")
                                    }
                                ]
                            })
                            .to_string()
                            .into_bytes(),
                        ),
                        "/dl/SHA256SUMS.txt" => (200, "text/plain", sums.into_bytes()),
                        _ => (404, "text/plain", b"not found".to_vec()),
                    };
                    let header = format!(
                        "HTTP/1.1 {status} OK\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = stream.write_all(header.as_bytes()).await;
                    let _ = stream.write_all(&body).await;
                });
            }
        });

        let http = build_default_http_client().unwrap();
        let endpoints = UpdateEndpoints::for_local_mock(format!("{base_url}/releases/latest"));

        let arm64 = check_latest_release_with_endpoints(
            &http,
            "3.0.0",
            UpdateTarget::MacosArm64,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(arm64.has_update);
        assert!(arm64.sha256_verified);
        assert_eq!(
            arm64.asset_name.as_deref(),
            Some("BiliWave_3.1.0_macos-aarch64.dmg")
        );
        assert_eq!(arm64.asset_size_bytes, Some(5_200_000));
        assert_eq!(arm64.expected_sha256.as_deref(), Some(arm64_sha));

        let x64 = check_latest_release_with_endpoints(
            &http,
            "3.0.0",
            UpdateTarget::MacosX64,
            &endpoints,
        )
        .await
        .unwrap();
        assert!(x64.has_update);
        assert!(x64.sha256_verified);
        assert_eq!(
            x64.asset_name.as_deref(),
            Some("BiliWave_3.1.0_macos-x64.dmg")
        );
        assert_eq!(x64.asset_size_bytes, Some(5_400_000));
        assert_eq!(x64.expected_sha256.as_deref(), Some(x64_sha));
    }

    #[tokio::test]
    async fn bw020_check_blocks_untrusted_redirect_retries_checksums_and_caps_download_size() {
        use std::sync::atomic::{AtomicUsize, Ordering};

        let sums_attempts = Arc::new(AtomicUsize::new(0));
        let sums_attempts_clone = Arc::clone(&sums_attempts);
        let good_sha = "6666666666666666666666666666666666666666666666666666666666666666";

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let base_for_task = base_url.clone();
        tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let base = base_for_task.clone();
                let attempts = Arc::clone(&sums_attempts_clone);
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = stream.read(&mut buf).await else {
                        return;
                    };
                    if n == 0 {
                        return;
                    }
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .unwrap_or("")
                        .split_whitespace()
                        .nth(1)
                        .unwrap_or("/");
                    match path {
                        "/releases/evil-redirect" => {
                            let resp = "HTTP/1.1 302 Found\r\nLocation: https://evil.example.com/fake\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            let _ = stream.write_all(resp.as_bytes()).await;
                        }
                        "/releases/flaky-sums" => {
                            let body = serde_json::json!({
                                "tag_name": "v3.3.0",
                                "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v3.3.0",
                                "body": "flaky checksums",
                                "published_at": "2026-12-25T00:00:00Z",
                                "draft": false,
                                "prerelease": false,
                                "assets": [
                                    {
                                        "name": "BiliWave_3.3.0_x64-setup.exe",
                                        "size": 1000,
                                        "browser_download_url": format!("{base}/dl/setup.exe")
                                    },
                                    {
                                        "name": "SHA256SUMS.txt",
                                        "size": 100,
                                        "browser_download_url": format!("{base}/dl/flaky-sums.txt")
                                    }
                                ]
                            })
                            .to_string();
                            let resp = format!(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                                body.len()
                            );
                            let _ = stream.write_all(resp.as_bytes()).await;
                        }
                        "/releases/broken-sums" => {
                            let body = serde_json::json!({
                                "tag_name": "v3.3.0",
                                "html_url": "https://github.com/Dongyurocket/BiliWave/releases/tag/v3.3.0",
                                "body": "broken checksums",
                                "published_at": "2026-12-25T00:00:00Z",
                                "draft": false,
                                "prerelease": false,
                                "assets": [
                                    {
                                        "name": "BiliWave_3.3.0_x64-setup.exe",
                                        "size": 1000,
                                        "browser_download_url": format!("{base}/dl/setup.exe")
                                    },
                                    {
                                        "name": "SHA256SUMS.txt",
                                        "size": 100,
                                        "browser_download_url": format!("{base}/dl/always-502.txt")
                                    }
                                ]
                            })
                            .to_string();
                            let resp = format!(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                                body.len()
                            );
                            let _ = stream.write_all(resp.as_bytes()).await;
                        }
                        "/dl/flaky-sums.txt" => {
                            let prev = attempts.fetch_add(1, Ordering::SeqCst);
                            if prev == 0 {
                                let resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy";
                                let _ = stream.write_all(resp.as_bytes()).await;
                            } else {
                                let body = format!("{good_sha}  BiliWave_3.3.0_x64-setup.exe\n");
                                let resp = format!(
                                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                                    body.len()
                                );
                                let _ = stream.write_all(resp.as_bytes()).await;
                            }
                        }
                        "/dl/always-502.txt" => {
                            let resp = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 3\r\nConnection: close\r\n\r\nbad";
                            let _ = stream.write_all(resp.as_bytes()).await;
                        }
                        "/dl/oversize.bin" => {
                            let body = vec![b'A'; 64];
                            let resp = format!(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                                body.len()
                            );
                            let _ = stream.write_all(resp.as_bytes()).await;
                            let _ = stream.write_all(&body).await;
                        }
                        _ => {
                            let resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nnot found";
                            let _ = stream.write_all(resp.as_bytes()).await;
                        }
                    }
                });
            }
        });

        let http = build_default_http_client().unwrap();

        // 1. check_latest_release 阻止跳转到白名单外域名。
        let evil_redirect_ep =
            UpdateEndpoints::for_local_mock(format!("{base_url}/releases/evil-redirect"));
        let redirect_err = check_latest_release_with_endpoints(
            &http,
            "3.2.0",
            UpdateTarget::WindowsInstalled,
            &evil_redirect_ep,
        )
        .await
        .unwrap_err();
        assert!(matches!(redirect_err, CoreError::Upstream(_)));

        // 2. SHA256SUMS.txt 首次 503 重试成功后拿到预期摘要。
        let flaky_ep = UpdateEndpoints::for_local_mock(format!("{base_url}/releases/flaky-sums"));
        let flaky_res = check_latest_release_with_endpoints(
            &http,
            "3.3.0-beta.1",
            UpdateTarget::WindowsInstalled,
            &flaky_ep,
        )
        .await
        .unwrap();
        assert!(flaky_res.has_update, "预发布版应允许升级到同号稳定版");
        assert!(flaky_res.sha256_verified);
        assert_eq!(flaky_res.expected_sha256.as_deref(), Some(good_sha));
        assert_eq!(sums_attempts.load(Ordering::SeqCst), 2);

        // 3. SHA256SUMS.txt 持续 502 必须显式报错，不再静默吞错。
        let broken_ep = UpdateEndpoints::for_local_mock(format!("{base_url}/releases/broken-sums"));
        let broken_err = check_latest_release_with_endpoints(
            &http,
            "3.2.0",
            UpdateTarget::WindowsInstalled,
            &broken_ep,
        )
        .await
        .unwrap_err();
        assert!(broken_err.to_string().contains("SHA256SUMS.txt"));

        // 4. 超出下载体积上限时拒绝落盘且不残留 .part。
        let tmp = TempDir::new("update-cap");
        let dest = tmp.path().join("oversize.bin");
        let oversize_err = download_and_verify_update_with_limit(
            &format!("{base_url}/dl/oversize.bin"),
            &dest,
            good_sha,
            &flaky_ep,
            32,
            |_, _| {},
        )
        .await
        .unwrap_err();
        assert!(oversize_err.to_string().contains("安全上限"));
        assert!(!dest.exists());

        // 5. 严格非 Option 接口可正常通过。
        let strict_dest = tmp.path().join("strict_ok.bin");
        let payload_sha = sha256_hex(&[b'A'; 64]);
        let strict_actual = download_and_verify_update_strict_with_endpoints(
            &format!("{base_url}/dl/oversize.bin"),
            &strict_dest,
            &payload_sha,
            &flaky_ep,
            |_, _| {},
        )
        .await
        .unwrap();
        assert_eq!(strict_actual, payload_sha);
        assert!(strict_dest.is_file());
    }
}

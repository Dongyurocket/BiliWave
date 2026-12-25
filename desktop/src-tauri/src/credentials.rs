//! Cross-platform desktop `CredentialStore` facade (ADR-003 / D-01).
//!
//! - On Windows: delegates directly to Win32 DPAPI (`crate::dpapi::DpapiCredentialStore`)
//!   with 100% backward compatibility (`credentials.dpapi.json`, `dpapi:v1:` envelopes).
//! - On macOS / Unix: encrypts credential envelopes using standard ChaCha20-Poly1305 AEAD
//!   (`chacha20poly1305`) with 12-byte OS CSPRNG nonces (`getrandom`) and `DEFAULT_ENTROPY`
//!   bound as AAD. On properly Developer-ID-signed macOS builds, the 32-byte master key is
//!   stored in macOS Keychain (`security-framework`); on unsigned/ad-hoc builds, test runs,
//!   override directories, or when Keychain is unavailable, it gracefully falls back to a
//!   `0600` master key file inside the isolated data/override directory.

use std::fmt;

use crate::dpapi::DpapiError;

/// Prefix applied to ChaCha20-Poly1305 AEAD credential envelopes persisted on non-Windows.
pub const AEAD_PREFIX: &str = "aead:v1:";

/// Default filename inside `app_paths.data_dir` storing AEAD credential envelopes on non-Windows.
pub const AEAD_CREDENTIALS_FILE_NAME: &str = "credentials.aead.json";

/// Filename of the `0600` fallback master key file on non-Windows platforms.
pub const MASTER_KEY_FILE_NAME: &str = ".credential.key";

/// Optional environment variable overriding the fallback master key directory (tests / sandboxes).
pub const KEY_DIR_ENV_VAR: &str = "BILIWAVE_CREDENTIAL_KEY_DIR";

/// Optional environment variable disabling macOS Keychain access and forcing `0600` file fallback.
pub const DISABLE_KEYCHAIN_ENV_VAR: &str = "BILIWAVE_DISABLE_KEYCHAIN";

/// Platform-neutral credential protection error (never masquerades Unix errors as Win32 errors).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PlatformCredentialError {
    /// Underlying Win32 DPAPI call failed with `GetLastError()` code.
    Win32 { operation: &'static str, code: u32 },
    /// AEAD encryption or authentication/decryption failed.
    Crypto(String),
    /// Platform keychain operation failed.
    Keychain(String),
    /// Master key file persistence or permission operation failed.
    KeyStorage(String),
    /// OS cryptographically secure random number generator failed.
    Random(String),
    /// Plaintext or associated data size exceeded bounds.
    BufferTooLarge,
    /// Encoded envelope did not start with the expected version prefix.
    InvalidPrefix,
    /// Encoded payload was not valid standard base64.
    InvalidBase64(String),
    /// Ciphertext header, version byte, or minimum length was invalid.
    InvalidCiphertext,
    /// Decrypted bytes were not valid UTF-8.
    InvalidUtf8,
    /// Operation is unsupported on the current target platform.
    UnsupportedPlatform,
}

impl fmt::Display for PlatformCredentialError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Win32 { operation, code } => {
                write!(f, "Windows DPAPI {operation} failed (error code 0x{code:08x})")
            }
            Self::Crypto(msg) => write!(f, "credential AEAD crypto error: {msg}"),
            Self::Keychain(msg) => write!(f, "platform keychain error: {msg}"),
            Self::KeyStorage(msg) => write!(f, "credential master key storage error: {msg}"),
            Self::Random(msg) => write!(f, "OS CSPRNG error: {msg}"),
            Self::BufferTooLarge => write!(f, "credential payload exceeds length limit"),
            Self::InvalidPrefix => write!(f, "credential payload is missing version prefix"),
            Self::InvalidBase64(msg) => write!(f, "credential payload base64 decode failed: {msg}"),
            Self::InvalidCiphertext => write!(f, "credential ciphertext header or length is invalid"),
            Self::InvalidUtf8 => write!(f, "decrypted credential payload is not valid UTF-8"),
            Self::UnsupportedPlatform => {
                write!(f, "credential backend is unsupported on this platform")
            }
        }
    }
}

impl std::error::Error for PlatformCredentialError {}

impl From<DpapiError> for PlatformCredentialError {
    fn from(err: DpapiError) -> Self {
        match err {
            DpapiError::Win32 { operation, code } => Self::Win32 { operation, code },
            DpapiError::BufferTooLarge => Self::BufferTooLarge,
            DpapiError::InvalidPrefix => Self::InvalidPrefix,
            DpapiError::InvalidBase64(msg) => Self::InvalidBase64(msg),
            DpapiError::InvalidUtf8 => Self::InvalidUtf8,
            DpapiError::UnsupportedPlatform => Self::UnsupportedPlatform,
        }
    }
}

/// Parses `codesign -dv <exe>` output to decide whether the macOS binary carries a real
/// Apple Developer Team signature (as opposed to unsigned or ad-hoc signed builds).
pub fn codesign_output_is_developer_signed(output: &str) -> bool {
    let mut has_valid_team = false;
    for raw_line in output.lines() {
        let line = raw_line.trim();
        if line.eq_ignore_ascii_case("Signature=adhoc")
            || line.to_ascii_lowercase().starts_with("signature=adhoc")
        {
            return false;
        }
        if let Some(rest) = line.strip_prefix("TeamIdentifier=") {
            let team = rest.trim();
            if team.is_empty() || team.eq_ignore_ascii_case("not set") {
                return false;
            }
            has_valid_team = true;
        }
    }
    has_valid_team
}

#[cfg(windows)]
mod platform {
    use std::fmt;
    use std::path::{Path, PathBuf};

    use biliwave_core::{CoreError, CredentialStore};

    use crate::dpapi::DpapiCredentialStore;

    /// Cross-platform desktop credential store (Windows DPAPI backend).
    pub struct DesktopCredentialStore {
        inner: DpapiCredentialStore,
    }

    impl fmt::Debug for DesktopCredentialStore {
        fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.debug_struct("DesktopCredentialStore")
                .field("backend", &"windows-dpapi")
                .field("inner", &self.inner)
                .finish()
        }
    }

    impl DesktopCredentialStore {
        pub fn open(path: impl Into<PathBuf>) -> Result<Self, CoreError> {
            Ok(Self {
                inner: DpapiCredentialStore::open(path)?,
            })
        }

        pub fn in_data_dir(data_dir: &Path) -> Result<Self, CoreError> {
            Ok(Self {
                inner: DpapiCredentialStore::in_data_dir(data_dir)?,
            })
        }

        pub fn path(&self) -> &Path {
            self.inner.path()
        }
    }

    impl CredentialStore for DesktopCredentialStore {
        fn load(&self, key: &str) -> Result<Option<String>, CoreError> {
            self.inner.load(key)
        }

        fn save(&self, key: &str, secret: &str) -> Result<(), CoreError> {
            self.inner.save(key, secret)
        }

        fn delete(&self, key: &str) -> Result<(), CoreError> {
            self.inner.delete(key)
        }
    }
}

#[cfg(not(windows))]
mod platform {
    use std::collections::BTreeMap;
    use std::fmt;
    use std::fs::{self, OpenOptions};
    use std::io::Write;
    use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
    use std::path::{Path, PathBuf};
    use std::ptr;
    use std::sync::atomic::{compiler_fence, AtomicBool, Ordering};
    use std::sync::Mutex;

    use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
    use base64::Engine;
    use biliwave_core::{CoreError, CredentialStore};
    use chacha20poly1305::aead::{Aead, KeyInit, Payload};
    use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
    use serde::{Deserialize, Serialize};

    use crate::dpapi::{backup_corrupt_credentials_file, DEFAULT_ENTROPY};

    use super::{
        PlatformCredentialError, AEAD_CREDENTIALS_FILE_NAME, AEAD_PREFIX, KEY_DIR_ENV_VAR,
        MASTER_KEY_FILE_NAME,
    };

    const BLOB_VERSION_V1: u8 = 0x01;
    const NONCE_LEN: usize = 12;
    const POLY1305_TAG_LEN: usize = 16;
    const MASTER_KEY_LEN: usize = 32;

    /// 主密钥来源标记（`BW-026`）：信封显式区分 Keychain 主密钥与 `0600` 文件主密钥，
    /// 防止签名升级后 Keychain 临时不可用被误判为损坏而清空有效凭据。
    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub enum MasterKeySource {
        Keychain,
        File,
    }

    impl MasterKeySource {
        pub fn as_str(self) -> &'static str {
            match self {
                Self::Keychain => "keychain",
                Self::File => "file",
            }
        }

        pub fn parse(raw: &str) -> Option<Self> {
            match raw {
                "keychain" => Some(Self::Keychain),
                "file" => Some(Self::File),
                _ => None,
            }
        }
    }

    /// 32-byte symmetric master key zeroized via volatile writes on drop.
    pub(crate) struct MasterKey([u8; MASTER_KEY_LEN]);

    impl MasterKey {
        pub(crate) fn new(bytes: [u8; MASTER_KEY_LEN]) -> Self {
            Self(bytes)
        }

        pub(crate) fn as_bytes(&self) -> &[u8; MASTER_KEY_LEN] {
            &self.0
        }
    }

    impl Clone for MasterKey {
        fn clone(&self) -> Self {
            Self(self.0)
        }
    }

    impl fmt::Debug for MasterKey {
        fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("MasterKey([REDACTED])")
        }
    }

    impl Drop for MasterKey {
        fn drop(&mut self) {
            // SAFETY: `self.0` owns `MASTER_KEY_LEN` writable bytes on the stack/heap.
            unsafe {
                let ptr = self.0.as_mut_ptr();
                for i in 0..MASTER_KEY_LEN {
                    ptr::write_volatile(ptr.add(i), 0u8);
                }
            }
            compiler_fence(Ordering::SeqCst);
        }
    }

    pub(crate) fn fill_os_random(buf: &mut [u8]) -> Result<(), PlatformCredentialError> {
        getrandom::getrandom(buf).map_err(|err| PlatformCredentialError::Random(err.to_string()))
    }

    /// Encrypts `plaintext` using ChaCha20-Poly1305 with a fresh 12-byte OS random nonce
    /// and binds `entropy` as Associated Authenticated Data (AAD).
    pub fn seal_with_key(
        master_key: &[u8; MASTER_KEY_LEN],
        plaintext: &[u8],
        entropy: &[u8],
    ) -> Result<Vec<u8>, PlatformCredentialError> {
        let _ = u32::try_from(plaintext.len()).map_err(|_| PlatformCredentialError::BufferTooLarge)?;
        let _ = u32::try_from(entropy.len()).map_err(|_| PlatformCredentialError::BufferTooLarge)?;

        let mut nonce_bytes = [0u8; NONCE_LEN];
        fill_os_random(&mut nonce_bytes)?;

        let cipher = ChaCha20Poly1305::new(Key::from_slice(master_key));
        let ciphertext = cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: plaintext,
                    aad: entropy,
                },
            )
            .map_err(|_| {
                PlatformCredentialError::Crypto("ChaCha20-Poly1305 encryption failed".to_string())
            })?;

        let mut out = Vec::with_capacity(1 + NONCE_LEN + ciphertext.len());
        out.push(BLOB_VERSION_V1);
        out.extend_from_slice(&nonce_bytes);
        out.extend_from_slice(&ciphertext);
        Ok(out)
    }

    /// Authenticates and decrypts a blob produced by [`seal_with_key`].
    pub fn open_with_key(
        master_key: &[u8; MASTER_KEY_LEN],
        blob: &[u8],
        entropy: &[u8],
    ) -> Result<Vec<u8>, PlatformCredentialError> {
        if blob.len() < 1 + NONCE_LEN + POLY1305_TAG_LEN || blob[0] != BLOB_VERSION_V1 {
            return Err(PlatformCredentialError::InvalidCiphertext);
        }
        let nonce = Nonce::from_slice(&blob[1..1 + NONCE_LEN]);
        let ciphertext = &blob[1 + NONCE_LEN..];
        let cipher = ChaCha20Poly1305::new(Key::from_slice(master_key));
        cipher
            .decrypt(
                nonce,
                Payload {
                    msg: ciphertext,
                    aad: entropy,
                },
            )
            .map_err(|_| {
                PlatformCredentialError::Crypto(
                    "ChaCha20-Poly1305 authentication or decryption failed".to_string(),
                )
            })
    }

    /// Returns `true` if `value` carries the versioned AEAD string envelope prefix.
    pub fn is_aead_envelope(value: &str) -> bool {
        value.starts_with(AEAD_PREFIX)
    }

    /// Encrypts a UTF-8 secret string as `aead:v1:<base64>`.
    pub fn protect_string_with_key(
        master_key: &[u8; MASTER_KEY_LEN],
        secret: &str,
    ) -> Result<String, PlatformCredentialError> {
        protect_string_with_key_for_source(master_key, secret, MasterKeySource::File)
    }

    /// Encrypts a UTF-8 secret string and tags the envelope with its master key source (`BW-026`).
    pub fn protect_string_with_key_for_source(
        master_key: &[u8; MASTER_KEY_LEN],
        secret: &str,
        source: MasterKeySource,
    ) -> Result<String, PlatformCredentialError> {
        let blob = seal_with_key(master_key, secret.as_bytes(), DEFAULT_ENTROPY)?;
        let mut out =
            String::with_capacity(AEAD_PREFIX.len() + source.as_str().len() + 1 + blob.len() * 4 / 3 + 4);
        out.push_str(AEAD_PREFIX);
        out.push_str(source.as_str());
        out.push(':');
        BASE64_STANDARD.encode_string(&blob, &mut out);
        Ok(out)
    }

    /// 返回信封记录的主密钥来源；旧式未标记信封返回 `None`（按兼容路径处理）。
    pub fn envelope_master_key_source(encoded: &str) -> Option<MasterKeySource> {
        let rest = encoded.strip_prefix(AEAD_PREFIX)?;
        let (tag, _) = rest.split_once(':')?;
        MasterKeySource::parse(tag)
    }

    /// Decrypts an `aead:v1:<base64>` string back into the original UTF-8 secret.
    pub fn unprotect_string_with_key(
        master_key: &[u8; MASTER_KEY_LEN],
        encoded: &str,
    ) -> Result<String, PlatformCredentialError> {
        let rest = encoded
            .strip_prefix(AEAD_PREFIX)
            .ok_or(PlatformCredentialError::InvalidPrefix)?;
        let payload = match rest.split_once(':') {
            Some((tag, remainder)) if MasterKeySource::parse(tag).is_some() => remainder,
            _ => rest,
        };
        let blob = BASE64_STANDARD
            .decode(payload)
            .map_err(|err| PlatformCredentialError::InvalidBase64(err.to_string()))?;
        let plaintext = open_with_key(master_key, &blob, DEFAULT_ENTROPY)?;
        String::from_utf8(plaintext).map_err(|_| PlatformCredentialError::InvalidUtf8)
    }

    #[cfg(target_os = "macos")]
    mod macos_keychain {
        use std::path::Path;
        use std::process::Command;

        use security_framework::passwords::{get_generic_password, set_generic_password};

        use super::{fill_os_random, MasterKey, PlatformCredentialError, MASTER_KEY_LEN};
        use crate::credentials::{
            codesign_output_is_developer_signed, DISABLE_KEYCHAIN_ENV_VAR, KEY_DIR_ENV_VAR,
        };

        const KEYCHAIN_SERVICE: &str = "com.biliwave.desktop.credentials";
        const KEYCHAIN_ACCOUNT: &str = "master-key-v1";
        const ERR_SEC_ITEM_NOT_FOUND: i32 = -25300;

        fn is_properly_signed_bundle() -> bool {
            let Ok(exe_path) = std::env::current_exe() else {
                return false;
            };
            let Ok(output) = Command::new("codesign")
                .arg("-dv")
                .arg(&exe_path)
                .output()
            else {
                return false;
            };
            if !output.status.success() {
                return false;
            }
            let combined = format!(
                "{}\n{}",
                String::from_utf8_lossy(&output.stdout),
                String::from_utf8_lossy(&output.stderr)
            );
            codesign_output_is_developer_signed(&combined)
        }

        pub(super) fn keychain_allowed(key_dir_override: Option<&Path>) -> bool {
            if cfg!(test) || key_dir_override.is_some() {
                return false;
            }
            if std::env::var_os(KEY_DIR_ENV_VAR).is_some_and(|v| !v.is_empty()) {
                return false;
            }
            if std::env::var(DISABLE_KEYCHAIN_ENV_VAR).is_ok_and(|v| {
                let trimmed = v.trim();
                trimmed == "1" || trimmed.eq_ignore_ascii_case("true")
            }) {
                return false;
            }
            is_properly_signed_bundle()
        }

        /// 读取 macOS Keychain 中现有的 32 字节主密钥。
        ///
        /// `Ok(None)` 表示条目不存在（可继续创建/迁移）；`Err` 表示 Keychain 临时不可用
        /// 或用户拒绝授权，调用方必须返回可恢复错误而绝不能清空 `credentials.aead.json`（`BW-026`）。
        pub(super) fn load_key() -> Result<Option<MasterKey>, PlatformCredentialError> {
            match get_generic_password(KEYCHAIN_SERVICE, KEYCHAIN_ACCOUNT) {
                Ok(bytes) if bytes.len() == MASTER_KEY_LEN => {
                    let mut key = [0u8; MASTER_KEY_LEN];
                    key.copy_from_slice(&bytes);
                    Ok(Some(MasterKey::new(key)))
                }
                Ok(_) => Ok(None),
                Err(err) if err.code() == ERR_SEC_ITEM_NOT_FOUND => Ok(None),
                Err(err) => Err(PlatformCredentialError::Keychain(format!(
                    "读取 macOS Keychain 主密钥失败（OSStatus {}）：{err}",
                    err.code()
                ))),
            }
        }

        /// 将 32 字节主密钥写入 macOS Keychain（签名升级迁移或首次创建，`BW-026`）。
        pub(super) fn store_key(master: &MasterKey) -> Result<(), PlatformCredentialError> {
            set_generic_password(KEYCHAIN_SERVICE, KEYCHAIN_ACCOUNT, master.as_bytes()).map_err(
                |err| {
                    PlatformCredentialError::Keychain(format!(
                        "写入 macOS Keychain 主密钥失败（OSStatus {}）：{err}",
                        err.code()
                    ))
                },
            )
        }

        /// 生成新的 32 字节随机主密钥并写入 Keychain。
        pub(super) fn create_and_store_key() -> Result<MasterKey, PlatformCredentialError> {
            let mut fresh = [0u8; MASTER_KEY_LEN];
            fill_os_random(&mut fresh)?;
            let master = MasterKey::new(fresh);
            store_key(&master)?;
            Ok(master)
        }
    }

    fn resolve_fallback_key_path(cred_path: &Path, key_dir_override: Option<&Path>) -> PathBuf {
        if let Some(dir) = key_dir_override {
            return dir.join(MASTER_KEY_FILE_NAME);
        }
        if let Some(env_dir) = std::env::var_os(KEY_DIR_ENV_VAR)
            .filter(|v| !v.is_empty())
            .map(PathBuf::from)
        {
            return env_dir.join(MASTER_KEY_FILE_NAME);
        }
        match cred_path.parent() {
            Some(parent) if !parent.as_os_str().is_empty() => parent.join(MASTER_KEY_FILE_NAME),
            _ => PathBuf::from(MASTER_KEY_FILE_NAME),
        }
    }

    fn load_or_create_file_master_key(key_path: &Path) -> Result<MasterKey, PlatformCredentialError> {
        if let Some(parent) = key_path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)
                    .map_err(|err| PlatformCredentialError::KeyStorage(err.to_string()))?;
            }
        }

        if let Ok(existing) = fs::read(key_path) {
            if existing.len() == MASTER_KEY_LEN {
                let mut key = [0u8; MASTER_KEY_LEN];
                key.copy_from_slice(&existing);
                let _ = fs::set_permissions(key_path, fs::Permissions::from_mode(0o600));
                return Ok(MasterKey::new(key));
            }
        }

        let mut fresh = [0u8; MASTER_KEY_LEN];
        fill_os_random(&mut fresh)?;
        let fresh_key = MasterKey::new(fresh);

        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .open(key_path)
        {
            Ok(mut file) => {
                file.write_all(fresh_key.as_bytes())
                    .and_then(|()| file.sync_all())
                    .map_err(|err| PlatformCredentialError::KeyStorage(err.to_string()))?;
                let _ = fs::set_permissions(key_path, fs::Permissions::from_mode(0o600));
                Ok(fresh_key)
            }
            Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => {
                if let Ok(existing) = fs::read(key_path) {
                    if existing.len() == MASTER_KEY_LEN {
                        let mut key = [0u8; MASTER_KEY_LEN];
                        key.copy_from_slice(&existing);
                        let _ = fs::set_permissions(key_path, fs::Permissions::from_mode(0o600));
                        return Ok(MasterKey::new(key));
                    }
                }
                write_private_bytes_atomic(key_path, fresh_key.as_bytes())
                    .map_err(|e| PlatformCredentialError::KeyStorage(e.to_string()))?;
                Ok(fresh_key)
            }
            Err(err) => Err(PlatformCredentialError::KeyStorage(err.to_string())),
        }
    }

    /// 读取旧 `.credential.key` 主密钥并交给 `store` 迁入 Keychain；成功后删除旧文件（`BW-026`）。
    ///
    /// 迁移失败（Keychain 临时不可用/用户拒绝）时旧文件保持原样且返回可恢复错误。
    #[allow(dead_code)]
    pub(crate) fn migrate_file_key_to_keychain(
        key_path: &Path,
        store: impl FnOnce(&MasterKey) -> Result<(), PlatformCredentialError>,
    ) -> Result<Option<MasterKey>, PlatformCredentialError> {
        let Ok(existing) = fs::read(key_path) else {
            return Ok(None);
        };
        if existing.len() != MASTER_KEY_LEN {
            return Ok(None);
        }
        let mut bytes = [0u8; MASTER_KEY_LEN];
        bytes.copy_from_slice(&existing);
        let key = MasterKey::new(bytes);
        store(&key)?;
        let _ = fs::remove_file(key_path);
        Ok(Some(key))
    }

    /// Unix 以 `OpenOptionsExt::mode(0o600)` 原子创建临时文件再重命名，消除 `0644 -> 0600` TOCTOU 窗口（`BW-026`）。
    fn write_private_bytes_atomic(path: &Path, bytes: &[u8]) -> Result<(), CoreError> {
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent).map_err(|err| CoreError::io(parent, err))?;
            }
        }
        let file_name = path
            .file_name()
            .and_then(|name| name.to_str())
            .unwrap_or("credentials");
        let nonce = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|duration| duration.as_nanos())
            .unwrap_or(0);
        let tmp_path = path.with_file_name(format!(
            ".{file_name}.{}.{nonce}.tmp",
            std::process::id()
        ));
        let write_result = (|| -> std::io::Result<()> {
            let mut file = OpenOptions::new()
                .write(true)
                .create_new(true)
                .mode(0o600)
                .open(&tmp_path)?;
            file.write_all(bytes)?;
            file.flush()?;
            file.sync_all()?;
            Ok(())
        })();
        if let Err(err) = write_result {
            let _ = fs::remove_file(&tmp_path);
            return Err(CoreError::io(&tmp_path, err));
        }
        if let Err(err) = fs::rename(&tmp_path, path) {
            let _ = fs::remove_file(&tmp_path);
            return Err(CoreError::io(path, err));
        }
        Ok(())
    }

    #[derive(Default, Serialize, Deserialize)]
    struct AeadStoreDocument {
        version: u32,
        #[serde(default)]
        entries: BTreeMap<String, String>,
    }

    /// Cross-platform desktop credential store (non-Windows ChaCha20-Poly1305 AEAD backend).
    pub struct DesktopCredentialStore {
        path: PathBuf,
        key_dir_override: Option<PathBuf>,
        cached_key: Mutex<Option<(MasterKey, MasterKeySource)>>,
        entries: Mutex<BTreeMap<String, String>>,
        corrupt_backed_up: AtomicBool,
    }

    impl fmt::Debug for DesktopCredentialStore {
        fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            let count = self.entries.lock().map(|guard| guard.len()).unwrap_or(0);
            f.debug_struct("DesktopCredentialStore")
                .field("backend", &"unix-chacha20poly1305")
                .field("path", &self.path)
                .field("entries", &count)
                .finish()
        }
    }

    impl DesktopCredentialStore {
        pub fn open(path: impl Into<PathBuf>) -> Result<Self, CoreError> {
            Self::open_internal(path.into(), None)
        }

        pub fn open_with_key_dir(
            path: impl Into<PathBuf>,
            key_dir: impl Into<PathBuf>,
        ) -> Result<Self, CoreError> {
            Self::open_internal(path.into(), Some(key_dir.into()))
        }

        pub fn in_data_dir(data_dir: &Path) -> Result<Self, CoreError> {
            Self::open(data_dir.join(AEAD_CREDENTIALS_FILE_NAME))
        }

        pub fn path(&self) -> &Path {
            &self.path
        }

        fn open_internal(
            path: PathBuf,
            key_dir_override: Option<PathBuf>,
        ) -> Result<Self, CoreError> {
            let mut backed_up = false;
            let entries = match fs::read_to_string(&path) {
                Ok(text) => match serde_json::from_str::<AeadStoreDocument>(&text) {
                    Ok(doc) => doc
                        .entries
                        .into_iter()
                        .filter(|(_, value)| is_aead_envelope(value))
                        .collect(),
                    Err(_) => {
                        let _ = backup_corrupt_credentials_file(&path);
                        backed_up = true;
                        BTreeMap::new()
                    }
                },
                Err(err) if err.kind() == std::io::ErrorKind::NotFound => BTreeMap::new(),
                Err(err) => return Err(CoreError::io(&path, err)),
            };

            Ok(Self {
                path,
                key_dir_override,
                cached_key: Mutex::new(None),
                entries: Mutex::new(entries),
                corrupt_backed_up: AtomicBool::new(backed_up),
            })
        }

        fn resolve_default_master_key(
            &self,
        ) -> Result<(MasterKey, MasterKeySource), PlatformCredentialError> {
            #[cfg(target_os = "macos")]
            {
                if macos_keychain::keychain_allowed(self.key_dir_override.as_deref()) {
                    match macos_keychain::load_key()? {
                        Some(key) => return Ok((key, MasterKeySource::Keychain)),
                        None => {
                            // BW-026：签名升级后检测旧 `.credential.key`，先迁入 Keychain 再删旧文件。
                            let key_path = resolve_fallback_key_path(
                                &self.path,
                                self.key_dir_override.as_deref(),
                            );
                            if let Some(migrated) = migrate_file_key_to_keychain(
                                &key_path,
                                macos_keychain::store_key,
                            )? {
                                return Ok((migrated, MasterKeySource::Keychain));
                            }
                            let fresh = macos_keychain::create_and_store_key()?;
                            return Ok((fresh, MasterKeySource::Keychain));
                        }
                    }
                }
            }
            let key_path = resolve_fallback_key_path(&self.path, self.key_dir_override.as_deref());
            let file_key = load_or_create_file_master_key(&key_path)?;
            Ok((file_key, MasterKeySource::File))
        }

        /// Resolve the master key for an envelope source tag.
        ///
        /// A tagged envelope never silently falls back to another source: `Keychain` tags
        /// surface recoverable Keychain errors instead of wiping valid credential files.
        fn resolve_master_key(
            &self,
            expected: Option<MasterKeySource>,
        ) -> Result<(MasterKey, MasterKeySource), PlatformCredentialError> {
            let mut guard = self.cached_key.lock().unwrap_or_else(|p| p.into_inner());
            if let Some((key, source)) = guard.as_ref() {
                return Ok((key.clone(), *source));
            }

            let resolved = match expected {
                Some(MasterKeySource::File) => {
                    let key_path =
                        resolve_fallback_key_path(&self.path, self.key_dir_override.as_deref());
                    let key = load_or_create_file_master_key(&key_path)?;
                    (key, MasterKeySource::File)
                }
                Some(MasterKeySource::Keychain) => {
                    #[cfg(target_os = "macos")]
                    {
                        if !macos_keychain::keychain_allowed(self.key_dir_override.as_deref()) {
                            return Err(PlatformCredentialError::Keychain(
                                "当前环境不可访问 macOS Keychain，请确认授权后重试".to_string(),
                            ));
                        }
                        match macos_keychain::load_key()? {
                            Some(key) => (key, MasterKeySource::Keychain),
                            None => {
                                return Err(PlatformCredentialError::Keychain(
                                    "Keychain 中缺少凭据主密钥，请确认钥匙串访问权限后重试"
                                        .to_string(),
                                ))
                            }
                        }
                    }
                    #[cfg(not(target_os = "macos"))]
                    {
                        return Err(PlatformCredentialError::Keychain(
                            "当前平台不支持 Keychain 主密钥".to_string(),
                        ));
                    }
                }
                None => self.resolve_default_master_key()?,
            };
            *guard = Some(resolved.clone());
            Ok(resolved)
        }

        fn persist_atomic(&self, entries: &BTreeMap<String, String>) -> Result<(), CoreError> {
            let doc = AeadStoreDocument {
                version: 1,
                entries: entries.clone(),
            };
            let payload = serde_json::to_vec_pretty(&doc)
                .map_err(|err| CoreError::credential(format!("序列化凭据文件失败：{err}")))?;
            write_private_bytes_atomic(&self.path, &payload)?;
            Ok(())
        }
    }

    fn validate_key(key: &str) -> Result<(), CoreError> {
        if key.trim().is_empty() {
            return Err(CoreError::InvalidArgument("凭据键不能为空".to_string()));
        }
        Ok(())
    }

    impl CredentialStore for DesktopCredentialStore {
        fn load(&self, key: &str) -> Result<Option<String>, CoreError> {
            validate_key(key)?;
            let encoded = {
                let guard = self
                    .entries
                    .lock()
                    .map_err(|_| CoreError::credential("凭据存储锁不可用"))?;
                guard.get(key).cloned()
            };

            match encoded {
                Some(envelope) => {
                    let (master_key, _source) = self
                        .resolve_master_key(envelope_master_key_source(&envelope))
                        .map_err(|err| CoreError::credential(format!("读取凭据主密钥失败：{err}")))?;
                    match unprotect_string_with_key(master_key.as_bytes(), &envelope) {
                        Ok(plaintext) => Ok(Some(plaintext)),
                        Err(err) => {
                            if !self.corrupt_backed_up.swap(true, Ordering::AcqRel) {
                                let _ = backup_corrupt_credentials_file(&self.path);
                            }
                            if let Ok(mut guard) = self.entries.lock() {
                                if guard.contains_key(key) {
                                    let mut staged = guard.clone();
                                    staged.remove(key);
                                    if self.persist_atomic(&staged).is_ok() {
                                        *guard = staged;
                                    }
                                }
                            }
                            Err(CoreError::credential(format!("凭据 AEAD 解密失败：{err}")))
                        }
                    }
                }
                None => Ok(None),
            }
        }

        fn save(&self, key: &str, secret: &str) -> Result<(), CoreError> {
            validate_key(key)?;
            let (master_key, source) = self
                .resolve_master_key(None)
                .map_err(|err| CoreError::credential(format!("初始化凭据主密钥失败：{err}")))?;
            let encoded = protect_string_with_key_for_source(master_key.as_bytes(), secret, source)
                .map_err(|err| CoreError::credential(format!("凭据 AEAD 加密失败：{err}")))?;

            let mut guard = self
                .entries
                .lock()
                .map_err(|_| CoreError::credential("凭据存储锁不可用"))?;
            let mut staged = guard.clone();
            staged.insert(key.to_string(), encoded);
            self.persist_atomic(&staged)?;
            *guard = staged;
            Ok(())
        }

        fn delete(&self, key: &str) -> Result<(), CoreError> {
            validate_key(key)?;
            let mut guard = self
                .entries
                .lock()
                .map_err(|_| CoreError::credential("凭据存储锁不可用"))?;
            if !guard.contains_key(key) {
                return Ok(());
            }
            let mut staged = guard.clone();
            staged.remove(key);
            self.persist_atomic(&staged)?;
            *guard = staged;
            Ok(())
        }
    }
}

pub use platform::DesktopCredentialStore;

#[cfg(not(windows))]
pub use platform::{
    envelope_master_key_source, is_aead_envelope, open_with_key, protect_string_with_key,
    protect_string_with_key_for_source, seal_with_key, unprotect_string_with_key,
    MasterKeySource,
};

#[cfg(test)]
mod tests {
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    use biliwave_core::CredentialStore;

    use super::*;

    struct TestTempDir(PathBuf);

    impl TestTempDir {
        fn new(tag: &str) -> Self {
            static COUNTER: AtomicU64 = AtomicU64::new(0);
            let n = COUNTER.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir().join(format!(
                "biliwave-desktop-cred-{tag}-{}-{n}",
                std::process::id()
            ));
            fs::create_dir_all(&dir).expect("create isolated temp dir");
            Self(dir)
        }
    }

    impl Drop for TestTempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn codesign_detector_distinguishes_developer_id_from_adhoc_and_unsigned() {
        let adhoc = "Executable=/Applications/BiliWave.app/Contents/MacOS/biliwave-desktop\n\
                     Identifier=com.biliwave.desktop\n\
                     Signature=adhoc\n\
                     TeamIdentifier=not set\n";
        assert!(!codesign_output_is_developer_signed(adhoc));

        let unsigned = "code object is not signed at all\n";
        assert!(!codesign_output_is_developer_signed(unsigned));

        let signed = "Executable=/Applications/BiliWave.app/Contents/MacOS/biliwave-desktop\n\
                      Identifier=com.biliwave.desktop\n\
                      Authority=Developer ID Application: Example Dev (ABC123XYZ0)\n\
                      TeamIdentifier=ABC123XYZ0\n";
        assert!(codesign_output_is_developer_signed(signed));
    }

    #[test]
    fn platform_error_maps_from_dpapi_and_formats_cleanly() {
        let crypto_err = PlatformCredentialError::Crypto("tag mismatch".to_string());
        assert!(crypto_err.to_string().contains("AEAD"));

        let mapped: PlatformCredentialError = DpapiError::InvalidPrefix.into();
        assert_eq!(mapped, PlatformCredentialError::InvalidPrefix);
    }

    #[test]
    fn desktop_credential_store_round_trips_in_isolated_temp_dir() {
        let tmp = TestTempDir::new("facade");
        let store = DesktopCredentialStore::in_data_dir(&tmp.0).expect("open store");
        assert_eq!(store.load("SESSDATA").unwrap(), None);

        let fake_sessdata = "placeholder-sessdata-facade-001";
        let fake_jct = "placeholder-bili-jct-facade-002";
        store.save("SESSDATA", fake_sessdata).expect("save sessdata");
        store.save("bili_jct", fake_jct).expect("save bili_jct");

        // Debug output must never leak plaintext secrets.
        let debug_text = format!("{store:?}");
        assert!(!debug_text.contains(fake_sessdata));
        assert!(!debug_text.contains(fake_jct));

        // On-disk JSON must not contain plaintext secrets.
        let disk_raw = fs::read_to_string(store.path()).expect("read credential file");
        assert!(!disk_raw.contains(fake_sessdata));
        assert!(!disk_raw.contains(fake_jct));

        // Reopen from isolated directory and verify round-trip + delete.
        let reloaded = DesktopCredentialStore::in_data_dir(&tmp.0).expect("reopen store");
        assert_eq!(
            reloaded.load("SESSDATA").unwrap().as_deref(),
            Some(fake_sessdata)
        );
        assert_eq!(
            reloaded.load("bili_jct").unwrap().as_deref(),
            Some(fake_jct)
        );

        reloaded.delete("SESSDATA").expect("delete sessdata");
        assert_eq!(reloaded.load("SESSDATA").unwrap(), None);
    }

    #[cfg(not(windows))]
    #[test]
    fn unix_aead_round_trip_aad_binding_tamper_and_permissions() {
        use std::os::unix::fs::PermissionsExt;

        let key = [0x42u8; 32];
        let sample = b"placeholder-sessdata-aead-test";
        let blob1 = seal_with_key(&key, sample, b"entropy-a").expect("seal 1");
        let blob2 = seal_with_key(&key, sample, b"entropy-a").expect("seal 2");

        // Fresh 12-byte random nonce per seal.
        assert_ne!(blob1, blob2);
        assert!(!blob1.windows(sample.len()).any(|w| w == sample));
        assert_eq!(open_with_key(&key, &blob1, b"entropy-a").unwrap(), sample);
        assert_eq!(open_with_key(&key, &blob2, b"entropy-a").unwrap(), sample);

        // Empty payload round-trip.
        let empty_blob = seal_with_key(&key, b"", b"entropy-a").expect("seal empty");
        assert!(open_with_key(&key, &empty_blob, b"entropy-a").unwrap().is_empty());

        // Wrong AAD (entropy) must fail with platform-neutral Crypto error.
        let wrong_aad = open_with_key(&key, &blob1, b"entropy-b").unwrap_err();
        assert!(matches!(wrong_aad, PlatformCredentialError::Crypto(_)));

        // Tampered ciphertext/tag must fail with platform-neutral Crypto error.
        let mut tampered = blob1.clone();
        let last = tampered.len() - 1;
        tampered[last] ^= 0xFF;
        let tamper_err = open_with_key(&key, &tampered, b"entropy-a").unwrap_err();
        assert!(matches!(tamper_err, PlatformCredentialError::Crypto(_)));

        // Invalid prefix / base64 / header return platform-neutral errors.
        assert_eq!(
            unprotect_string_with_key(&key, "plain-secret"),
            Err(PlatformCredentialError::InvalidPrefix)
        );
        assert!(matches!(
            unprotect_string_with_key(&key, "aead:v1:%%%not-base64%%%"),
            Err(PlatformCredentialError::InvalidBase64(_))
        ));
        assert_eq!(
            open_with_key(&key, &[0x99, 0x00, 0x01], b"entropy-a"),
            Err(PlatformCredentialError::InvalidCiphertext)
        );

        // Store creates 0600 master key & 0600 credential file strictly inside tmp dir.
        let tmp = TestTempDir::new("unix-perms");
        let key_dir = tmp.0.join("keys");
        let cred_path = tmp.0.join(AEAD_CREDENTIALS_FILE_NAME);
        let store =
            DesktopCredentialStore::open_with_key_dir(&cred_path, &key_dir).expect("open store");
        store
            .save("SESSDATA", "placeholder-unix-aead-secret")
            .expect("save");

        let key_file = key_dir.join(MASTER_KEY_FILE_NAME);
        assert!(key_file.is_file());
        let key_mode = fs::metadata(&key_file).unwrap().permissions().mode() & 0o777;
        assert_eq!(key_mode, 0o600);
        let cred_mode = fs::metadata(&cred_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(cred_mode, 0o600);

        let disk_raw = fs::read_to_string(&cred_path).unwrap();
        assert!(disk_raw.contains(AEAD_PREFIX));
        assert!(!disk_raw.contains("placeholder-unix-aead-secret"));
    }

    #[cfg(not(windows))]
    #[test]
    fn unix_cd01_corrupt_aead_envelope_backs_up_and_clears_key() {
        use biliwave_core::CoreError;

        let tmp = TestTempDir::new("unix-corrupt");
        let cred_path = tmp.0.join(AEAD_CREDENTIALS_FILE_NAME);
        let corrupt_payload = r#"{
  "version": 1,
  "entries": {
    "SESSDATA": "aead:v1:dGFtcGVyZWQtYWVhZC1jaXBoZXJ0ZXh0"
  }
}"#;
        fs::write(&cred_path, corrupt_payload).expect("write corrupt envelope");

        let store = DesktopCredentialStore::open(&cred_path).expect("open store");
        let err = store.load("SESSDATA").expect_err("tampered AEAD must fail");
        assert!(matches!(err, CoreError::Credential(_)));

        let backup_found = fs::read_dir(&tmp.0).unwrap().flatten().any(|entry| {
            entry
                .file_name()
                .to_string_lossy()
                .starts_with("credentials.aead.json.corrupt.")
        });
        assert!(backup_found, "CD-01: 不可解密 AEAD 凭据必须备份为 .corrupt.<ts>");
        assert_eq!(store.load("SESSDATA").unwrap(), None);
    }

    #[cfg(not(windows))]
    #[test]
    fn unix_envelope_source_tag_round_trip_and_legacy_untagged_compat() {
        let key = [0x55u8; 32];
        let tagged = protect_string_with_key_for_source(
            &key,
            "placeholder-source-tag",
            MasterKeySource::Keychain,
        )
        .unwrap();
        assert_eq!(
            envelope_master_key_source(&tagged),
            Some(MasterKeySource::Keychain)
        );
        assert_eq!(
            unprotect_string_with_key(&key, &tagged).unwrap(),
            "placeholder-source-tag"
        );

        let file_tagged =
            protect_string_with_key_for_source(&key, "placeholder-file", MasterKeySource::File)
                .unwrap();
        assert_eq!(
            envelope_master_key_source(&file_tagged),
            Some(MasterKeySource::File)
        );

        // 旧式未标记信封仍可按兼容路径解密。
        let legacy = tagged.replacen("keychain:", "", 1);
        assert!(envelope_master_key_source(&legacy).is_none());
        assert_eq!(
            unprotect_string_with_key(&key, &legacy).unwrap(),
            "placeholder-source-tag"
        );
    }

    #[cfg(not(windows))]
    #[test]
    fn unix_file_key_migration_to_keychain_deletes_old_file_only_on_success() {
        let tmp = TestTempDir::new("unix-key-migrate");
        let key_path = tmp.0.join(MASTER_KEY_FILE_NAME);
        let key_bytes = [0x77u8; 32];
        fs::write(&key_path, key_bytes).unwrap();

        let migrated = super::platform::migrate_file_key_to_keychain(&key_path, |key| {
            assert_eq!(key.as_bytes(), &key_bytes);
            Ok(())
        })
        .unwrap();
        assert!(migrated.is_some());
        assert!(!key_path.exists(), "迁移成功后应删除旧 .credential.key");

        // Keychain 临时失败时不得删除旧主密钥文件（保留可恢复）。
        fs::write(&key_path, key_bytes).unwrap();
        let err = super::platform::migrate_file_key_to_keychain(&key_path, |_| {
            Err(PlatformCredentialError::Keychain(
                "transient keychain error".to_string(),
            ))
        })
        .unwrap_err();
        assert!(matches!(err, PlatformCredentialError::Keychain(_)));
        assert!(key_path.exists(), "迁移失败绝不能删除旧 .credential.key");
    }

    #[cfg(not(windows))]
    #[test]
    fn unix_keychain_source_error_is_recoverable_and_never_wipes_valid_credentials() {
        use biliwave_core::CoreError;

        let tmp = TestTempDir::new("unix-keychain-transient");
        let cred_path = tmp.0.join(AEAD_CREDENTIALS_FILE_NAME);
        let envelope = protect_string_with_key_for_source(
            &[0x11u8; 32],
            "placeholder-keychain-transient",
            MasterKeySource::Keychain,
        )
        .unwrap();
        let payload = serde_json::json!({
            "version": 1,
            "entries": { "SESSDATA": envelope },
        });
        fs::write(&cred_path, serde_json::to_string_pretty(&payload).unwrap()).unwrap();

        let store = DesktopCredentialStore::open(&cred_path).expect("open store");
        let err = store.load("SESSDATA").expect_err("Keychain 不可用必须返回可恢复错误");
        assert!(matches!(err, CoreError::Credential(_)));
        // 绝不能清空有效 credentials.aead.json，也不能生成 .corrupt 备份。
        let after = fs::read_to_string(&cred_path).unwrap();
        assert!(after.contains("aead:v1:keychain:"));
        let backup_found = fs::read_dir(&tmp.0).unwrap().flatten().any(|entry| {
            entry
                .file_name()
                .to_string_lossy()
                .starts_with("credentials.aead.json.corrupt.")
        });
        assert!(!backup_found);
    }
}

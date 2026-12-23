//! Windows DPAPI credential encryption helper & `CredentialStore` adapter.
//!
//! Wraps `CryptProtectData` / `CryptUnprotectData` (`CRYPTPROTECT_UI_FORBIDDEN`)
//! for local per-user secret storage (ADR-003). `DpapiCredentialStore` implements
//! `biliwave_core::CredentialStore`, persisting DPAPI-encrypted `dpapi:v1:...`
//! envelopes atomically in `credentials.dpapi.json` with zero plaintext secrets
//! on disk or in `Debug` output.

use std::collections::BTreeMap;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use biliwave_core::{write_file_atomic, CoreError, CredentialStore};
use serde::{Deserialize, Serialize};

/// Prefix applied to DPAPI-encrypted UTF-8 strings persisted on disk.
pub const DPAPI_PREFIX: &str = "dpapi:v1:";

/// Default application-scoped additional entropy bound to DPAPI blobs.
pub const DEFAULT_ENTROPY: &[u8] = b"BiliWave.CredentialStore.v1";

/// Default filename inside `app_paths.data_dir` storing encrypted credential envelopes.
pub const CREDENTIALS_FILE_NAME: &str = "credentials.dpapi.json";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DpapiError {
    /// Underlying Win32 DPAPI call failed with `GetLastError()` code.
    Win32 { operation: &'static str, code: u32 },
    /// Plaintext/ciphertext size exceeds Win32 `u32` buffer limits.
    BufferTooLarge,
    /// Encoded string did not start with `dpapi:v1:`.
    InvalidPrefix,
    /// Encoded payload was not valid standard base64.
    InvalidBase64(String),
    /// Decrypted bytes were not valid UTF-8.
    InvalidUtf8,
    /// Called on a non-Windows target.
    UnsupportedPlatform,
}

impl fmt::Display for DpapiError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Win32 { operation, code } => {
                write!(f, "Windows DPAPI {operation} failed (error code 0x{code:08x})")
            }
            Self::BufferTooLarge => write!(f, "DPAPI payload exceeds u32 length limit"),
            Self::InvalidPrefix => write!(f, "DPAPI payload is missing '{DPAPI_PREFIX}' prefix"),
            Self::InvalidBase64(msg) => write!(f, "DPAPI payload base64 decode failed: {msg}"),
            Self::InvalidUtf8 => write!(f, "DPAPI decrypted payload is not valid UTF-8"),
            Self::UnsupportedPlatform => {
                write!(f, "Windows DPAPI is only available on Windows targets")
            }
        }
    }
}

impl std::error::Error for DpapiError {}

/// Returns `true` if `value` carries the versioned DPAPI string envelope prefix.
pub fn is_protected_string(value: &str) -> bool {
    value.starts_with(DPAPI_PREFIX)
}

/// Encrypts `plaintext` for the current Windows user with default BiliWave entropy.
pub fn protect(plaintext: &[u8]) -> Result<Vec<u8>, DpapiError> {
    protect_with_entropy(plaintext, Some(DEFAULT_ENTROPY))
}

/// Decrypts a blob produced by [`protect`] with default BiliWave entropy.
pub fn unprotect(ciphertext: &[u8]) -> Result<Vec<u8>, DpapiError> {
    unprotect_with_entropy(ciphertext, Some(DEFAULT_ENTROPY))
}

/// Encrypts a UTF-8 secret string and encodes it as `dpapi:v1:<base64>`.
pub fn protect_string(secret: &str) -> Result<String, DpapiError> {
    let encrypted = protect(secret.as_bytes())?;
    let mut out = String::with_capacity(DPAPI_PREFIX.len() + encrypted.len() * 4 / 3 + 4);
    out.push_str(DPAPI_PREFIX);
    BASE64_STANDARD.encode_string(&encrypted, &mut out);
    Ok(out)
}

/// Decrypts a `dpapi:v1:<base64>` string back into the original UTF-8 secret.
pub fn unprotect_string(encoded: &str) -> Result<String, DpapiError> {
    let payload = encoded
        .strip_prefix(DPAPI_PREFIX)
        .ok_or(DpapiError::InvalidPrefix)?;
    let encrypted = BASE64_STANDARD
        .decode(payload)
        .map_err(|err| DpapiError::InvalidBase64(err.to_string()))?;
    let plaintext = unprotect(&encrypted)?;
    String::from_utf8(plaintext).map_err(|_| DpapiError::InvalidUtf8)
}

#[derive(Default, Serialize, Deserialize)]
struct DpapiStoreDocument {
    version: u32,
    #[serde(default)]
    entries: BTreeMap<String, String>,
}

/// File-backed Windows DPAPI [`CredentialStore`] storing `dpapi:v1:...` envelopes
/// atomically in `credentials.dpapi.json`.
pub struct DpapiCredentialStore {
    path: PathBuf,
    entries: Mutex<BTreeMap<String, String>>,
    corrupt_backed_up: AtomicBool,
}

impl fmt::Debug for DpapiCredentialStore {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let count = self.entries.lock().map(|guard| guard.len()).unwrap_or(0);
        f.debug_struct("DpapiCredentialStore")
            .field("path", &self.path)
            .field("entries", &count)
            .finish()
    }
}

/// Non-destructively backs up a corrupt or undecryptable `credentials.dpapi.json`
/// to `credentials.dpapi.json.corrupt.<timestamp_ms>` in the same directory (`CD-01`).
fn backup_corrupt_credentials_file(path: &Path) -> Option<PathBuf> {
    if !path.is_file() {
        return None;
    }
    let file_name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or(CREDENTIALS_FILE_NAME);
    let ts_ms = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    let parent = path.parent();
    for attempt in 0u32..16 {
        let backup_name = if attempt == 0 {
            format!("{file_name}.corrupt.{ts_ms}")
        } else {
            format!("{file_name}.corrupt.{ts_ms}.{attempt}")
        };
        let candidate = match parent {
            Some(dir) if !dir.as_os_str().is_empty() => dir.join(backup_name),
            _ => PathBuf::from(backup_name),
        };
        if !candidate.exists() {
            if fs::copy(path, &candidate).is_ok() {
                return Some(candidate);
            }
            return None;
        }
    }
    None
}

impl DpapiCredentialStore {
    /// Opens or initializes a DPAPI credential store at `path`.
    ///
    /// If the backing JSON is corrupted, preserves a `.corrupt.<ts>` backup and
    /// initializes cleanly with empty entries so desktop startup never crashes (`CD-01`).
    pub fn open(path: impl Into<PathBuf>) -> Result<Self, CoreError> {
        let path = path.into();
        let mut backed_up = false;
        let entries = match fs::read_to_string(&path) {
            Ok(text) => match serde_json::from_str::<DpapiStoreDocument>(&text) {
                Ok(doc) => doc
                    .entries
                    .into_iter()
                    .filter(|(_, value)| is_protected_string(value))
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
            entries: Mutex::new(entries),
            corrupt_backed_up: AtomicBool::new(backed_up),
        })
    }

    /// Opens the standard `credentials.dpapi.json` inside `data_dir`.
    pub fn in_data_dir(data_dir: &Path) -> Result<Self, CoreError> {
        Self::open(data_dir.join(CREDENTIALS_FILE_NAME))
    }

    /// Returns the backing file path.
    pub fn path(&self) -> &Path {
        &self.path
    }

    fn persist_atomic(&self, entries: &BTreeMap<String, String>) -> Result<(), CoreError> {
        let doc = DpapiStoreDocument {
            version: 1,
            entries: entries.clone(),
        };
        let payload = serde_json::to_vec_pretty(&doc)
            .map_err(|err| CoreError::credential(format!("序列化凭据文件失败：{err}")))?;
        write_file_atomic(&self.path, &payload)
    }
}

fn validate_key(key: &str) -> Result<(), CoreError> {
    if key.trim().is_empty() {
        return Err(CoreError::InvalidArgument("凭据键不能为空".to_string()));
    }
    Ok(())
}

impl CredentialStore for DpapiCredentialStore {
    fn load(&self, key: &str) -> Result<Option<String>, CoreError> {
        validate_key(key)?;
        let encoded = {
            let guard = self
                .entries
                .lock()
                .map_err(|_| CoreError::credential("DPAPI 凭据存储锁不可用"))?;
            guard.get(key).cloned()
        };

        match encoded {
            Some(envelope) => match unprotect_string(&envelope) {
                Ok(plaintext) => Ok(Some(plaintext)),
                Err(err) => {
                    // CD-01：跨机/换用户或凭据损坏解密失败时，先备份原文件为 `.corrupt.<ts>`
                    // 再从凭据表中清除不可读条目，并返回 Credential 错误交由上层优雅回退未登录态。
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
                    Err(CoreError::credential(format!("DPAPI 解密失败：{err}")))
                }
            },
            None => Ok(None),
        }
    }

    fn save(&self, key: &str, secret: &str) -> Result<(), CoreError> {
        validate_key(key)?;
        let encoded = protect_string(secret)
            .map_err(|err| CoreError::credential(format!("DPAPI 加密失败：{err}")))?;

        let mut guard = self
            .entries
            .lock()
            .map_err(|_| CoreError::credential("DPAPI 凭据存储锁不可用"))?;
        // CD-09：先在克隆副本暂存并经 write_file_atomic 落盘，仅在成功后提交内存态。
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
            .map_err(|_| CoreError::credential("DPAPI 凭据存储锁不可用"))?;
        if !guard.contains_key(key) {
            return Ok(());
        }
        // CD-09：先在克隆副本暂存并经 write_file_atomic 落盘，仅在成功后提交内存态。
        let mut staged = guard.clone();
        staged.remove(key);
        self.persist_atomic(&staged)?;
        *guard = staged;
        Ok(())
    }
}

#[cfg(windows)]
mod imp {
    use std::ptr;
    use std::sync::atomic::{compiler_fence, Ordering};

    use windows_sys::Win32::Foundation::{GetLastError, LocalFree, HLOCAL};
    use windows_sys::Win32::Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };

    use super::DpapiError;

    struct LocalAllocGuard {
        ptr: *mut u8,
        len: usize,
        zeroize_on_drop: bool,
    }

    impl LocalAllocGuard {
        fn new(ptr: *mut u8, len: usize, zeroize_on_drop: bool) -> Self {
            Self {
                ptr,
                len,
                zeroize_on_drop,
            }
        }
    }

    impl Drop for LocalAllocGuard {
        fn drop(&mut self) {
            if !self.ptr.is_null() {
                if self.zeroize_on_drop && self.len > 0 {
                    // SAFETY: `self.ptr` points to `self.len` writable bytes allocated by
                    // Win32 DPAPI (`LocalAlloc`). Volatile byte writes + compiler fence
                    // ensure decrypted plaintext is cleared before returning memory to the OS.
                    unsafe {
                        for i in 0..self.len {
                            ptr::write_volatile(self.ptr.add(i), 0u8);
                        }
                    }
                    compiler_fence(Ordering::SeqCst);
                }
                // SAFETY: `self.ptr` was allocated by Win32 DPAPI (`LocalAlloc`) and is freed once.
                unsafe {
                    LocalFree(self.ptr as HLOCAL);
                }
            }
        }
    }

    static EMPTY_SENTINEL: u8 = 0;

    fn make_blob(bytes: &[u8]) -> Result<CRYPT_INTEGER_BLOB, DpapiError> {
        let len = u32::try_from(bytes.len()).map_err(|_| DpapiError::BufferTooLarge)?;
        Ok(CRYPT_INTEGER_BLOB {
            cbData: len,
            pbData: if bytes.is_empty() {
                // Win32 CryptProtectData rejects NULL pbData with ERROR_INVALID_PARAMETER (87)
                // even when cbData == 0; pass a valid readable address with length 0 instead.
                &EMPTY_SENTINEL as *const u8 as *mut u8
            } else {
                bytes.as_ptr() as *mut u8
            },
        })
    }

    pub fn protect_with_entropy(
        plaintext: &[u8],
        entropy: Option<&[u8]>,
    ) -> Result<Vec<u8>, DpapiError> {
        let in_blob = make_blob(plaintext)?;
        let entropy_blob = match entropy {
            Some(bytes) => Some(make_blob(bytes)?),
            None => None,
        };
        let entropy_ptr = entropy_blob
            .as_ref()
            .map_or(ptr::null(), |b| b as *const CRYPT_INTEGER_BLOB);

        let mut out_blob = CRYPT_INTEGER_BLOB {
            cbData: 0,
            pbData: ptr::null_mut(),
        };

        // SAFETY: All pointers reference valid stack blobs for the duration of the FFI call.
        // `out_blob.pbData` is freed unconditionally by `LocalAllocGuard`.
        let ok = unsafe {
            CryptProtectData(
                &in_blob,
                ptr::null(),
                entropy_ptr,
                ptr::null_mut(),
                ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out_blob,
            )
        };

        if ok == 0 {
            let code = unsafe { GetLastError() };
            return Err(DpapiError::Win32 {
                operation: "CryptProtectData",
                code,
            });
        }

        let _guard = LocalAllocGuard::new(out_blob.pbData, out_blob.cbData as usize, false);
        if out_blob.cbData == 0 || out_blob.pbData.is_null() {
            return Ok(Vec::new());
        }

        // SAFETY: `CryptProtectData` succeeded and returned `cbData` readable bytes at `pbData`.
        let slice = unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize) };
        Ok(slice.to_vec())
    }

    pub fn unprotect_with_entropy(
        ciphertext: &[u8],
        entropy: Option<&[u8]>,
    ) -> Result<Vec<u8>, DpapiError> {
        let in_blob = make_blob(ciphertext)?;
        let entropy_blob = match entropy {
            Some(bytes) => Some(make_blob(bytes)?),
            None => None,
        };
        let entropy_ptr = entropy_blob
            .as_ref()
            .map_or(ptr::null(), |b| b as *const CRYPT_INTEGER_BLOB);

        let mut out_blob = CRYPT_INTEGER_BLOB {
            cbData: 0,
            pbData: ptr::null_mut(),
        };

        // SAFETY: All pointers reference valid stack blobs for the duration of the FFI call.
        // `out_blob.pbData` is freed unconditionally by `LocalAllocGuard`.
        let ok = unsafe {
            CryptUnprotectData(
                &in_blob,
                ptr::null_mut(),
                entropy_ptr,
                ptr::null_mut(),
                ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out_blob,
            )
        };

        if ok == 0 {
            let code = unsafe { GetLastError() };
            return Err(DpapiError::Win32 {
                operation: "CryptUnprotectData",
                code,
            });
        }

        let _guard = LocalAllocGuard::new(out_blob.pbData, out_blob.cbData as usize, true);
        if out_blob.cbData == 0 || out_blob.pbData.is_null() {
            return Ok(Vec::new());
        }

        // SAFETY: `CryptUnprotectData` succeeded and returned `cbData` readable bytes at `pbData`.
        let slice = unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize) };
        Ok(slice.to_vec())
    }
}

#[cfg(not(windows))]
mod imp {
    use super::DpapiError;

    pub fn protect_with_entropy(
        _plaintext: &[u8],
        _entropy: Option<&[u8]>,
    ) -> Result<Vec<u8>, DpapiError> {
        Err(DpapiError::UnsupportedPlatform)
    }

    pub fn unprotect_with_entropy(
        _ciphertext: &[u8],
        _entropy: Option<&[u8]>,
    ) -> Result<Vec<u8>, DpapiError> {
        Err(DpapiError::UnsupportedPlatform)
    }
}

/// Encrypts `plaintext` with caller-supplied optional entropy.
pub fn protect_with_entropy(
    plaintext: &[u8],
    entropy: Option<&[u8]>,
) -> Result<Vec<u8>, DpapiError> {
    imp::protect_with_entropy(plaintext, entropy)
}

/// Decrypts `ciphertext` with caller-supplied optional entropy.
pub fn unprotect_with_entropy(
    ciphertext: &[u8],
    entropy: Option<&[u8]>,
) -> Result<Vec<u8>, DpapiError> {
    imp::unprotect_with_entropy(ciphertext, entropy)
}

#[cfg(all(test, windows))]
mod tests {
    use std::sync::atomic::{AtomicU64, Ordering};

    use super::*;

    struct TestTempDir(PathBuf);

    impl TestTempDir {
        fn new(tag: &str) -> Self {
            static COUNTER: AtomicU64 = AtomicU64::new(0);
            let n = COUNTER.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir()
                .join(format!("biliwave-desktop-dpapi-{tag}-{}-{n}", std::process::id()));
            fs::create_dir_all(&dir).expect("create temp dir");
            Self(dir)
        }
    }

    impl Drop for TestTempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn round_trip_bytes_and_not_plaintext() {
        let sample = b"placeholder-sessdata-value-for-dpapi-test";
        let encrypted = protect(sample).expect("DPAPI protect should succeed on Windows");

        assert!(!encrypted.is_empty());
        assert_ne!(encrypted.as_slice(), sample);
        assert!(
            !encrypted.windows(sample.len()).any(|w| w == sample),
            "DPAPI ciphertext must not contain raw plaintext bytes"
        );

        let decrypted = unprotect(&encrypted).expect("DPAPI unprotect should succeed");
        assert_eq!(decrypted, sample);
    }

    #[test]
    fn round_trip_string_envelope_and_redaction_check() {
        let placeholder_cookie = "placeholder_bili_jct_0123456789abcdef";
        let encoded = protect_string(placeholder_cookie).expect("protect_string should succeed");

        assert!(is_protected_string(&encoded));
        assert!(!encoded.contains(placeholder_cookie));

        let decoded = unprotect_string(&encoded).expect("unprotect_string should succeed");
        assert_eq!(decoded, placeholder_cookie);
    }

    #[test]
    fn round_trip_empty_payload() {
        let encrypted = protect(b"").expect("protecting empty slice should succeed");
        assert!(!encrypted.is_empty());
        let decrypted = unprotect(&encrypted).expect("unprotecting empty slice should succeed");
        assert!(decrypted.is_empty());

        let encoded = protect_string("").expect("protect_string empty should succeed");
        assert_eq!(unprotect_string(&encoded).expect("unprotect empty"), "");
    }

    #[test]
    fn protecting_same_plaintext_twice_uses_fresh_salt() {
        let sample = b"placeholder-dedeuserid-999999";
        let first = protect(sample).expect("first protect");
        let second = protect(sample).expect("second protect");
        assert_ne!(first, second, "DPAPI blobs should include random salt");
        assert_eq!(unprotect(&first).expect("first unprotect"), sample);
        assert_eq!(unprotect(&second).expect("second unprotect"), sample);
    }

    #[test]
    fn wrong_entropy_and_tampered_ciphertext_fail() {
        let sample = b"placeholder-session-secret";
        let mut encrypted =
            protect_with_entropy(sample, Some(b"entropy-a")).expect("protect with entropy-a");

        assert!(
            unprotect_with_entropy(&encrypted, Some(b"entropy-b")).is_err(),
            "wrong entropy must fail decryption"
        );

        let last = encrypted.len() - 1;
        encrypted[last] ^= 0xFF;
        assert!(
            unprotect_with_entropy(&encrypted, Some(b"entropy-a")).is_err(),
            "tampered ciphertext must fail integrity check"
        );
    }

    #[test]
    fn rejects_invalid_string_envelope() {
        assert!(!is_protected_string("plain-cookie-value"));
        assert_eq!(
            unprotect_string("plain-cookie-value"),
            Err(DpapiError::InvalidPrefix)
        );
        assert!(matches!(
            unprotect_string("dpapi:v1:%%%not-base64%%%"),
            Err(DpapiError::InvalidBase64(_))
        ));
    }

    #[test]
    fn dpapi_credential_store_persists_encrypted_without_plaintext_on_disk() {
        let tmp = TestTempDir::new("store");
        let store = DpapiCredentialStore::in_data_dir(&tmp.0).expect("open dpapi store");
        assert_eq!(store.load("SESSDATA").unwrap(), None);

        let fake_sessdata = "placeholder-sessdata-disk-check-001";
        let fake_jct = "placeholder-bili-jct-disk-check-002";

        store.save("SESSDATA", fake_sessdata).expect("save sessdata");
        store.save("bili_jct", fake_jct).expect("save bili_jct");

        // Debug output must never leak secrets
        let debug_text = format!("{store:?}");
        assert!(debug_text.contains("entries: 2"));
        assert!(!debug_text.contains(fake_sessdata));
        assert!(!debug_text.contains(fake_jct));

        // On-disk JSON must contain dpapi:v1 envelopes and ZERO plaintext secrets
        let disk_raw = fs::read_to_string(store.path()).expect("read credentials.dpapi.json");
        assert!(disk_raw.contains(DPAPI_PREFIX));
        assert!(!disk_raw.contains(fake_sessdata));
        assert!(!disk_raw.contains(fake_jct));

        // Reload fresh store from disk and verify round-trip + delete
        let reloaded = DpapiCredentialStore::in_data_dir(&tmp.0).expect("reopen dpapi store");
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

        let reloaded_after_delete =
            DpapiCredentialStore::in_data_dir(&tmp.0).expect("reopen after delete");
        assert_eq!(reloaded_after_delete.load("SESSDATA").unwrap(), None);
        assert_eq!(
            reloaded_after_delete.load("bili_jct").unwrap().as_deref(),
            Some(fake_jct)
        );
    }

    #[test]
    fn cd01_undecryptable_envelope_backs_up_corrupt_file_and_clears_key() {
        let tmp = TestTempDir::new("corrupt-dpapi");
        let cred_path = tmp.0.join(CREDENTIALS_FILE_NAME);
        let corrupt_payload = r#"{
  "version": 1,
  "entries": {
    "SESSDATA": "dpapi:v1:dGFtcGVyZWQtY2lwaGVydGV4dC1ieXRlcw=="
  }
}"#;
        fs::write(&cred_path, corrupt_payload).expect("write corrupt envelope");

        let store = DpapiCredentialStore::open(&cred_path).expect("open store");
        let err = store.load("SESSDATA").expect_err("tampered DPAPI must fail");
        assert!(matches!(err, CoreError::Credential(_)));

        // Backup credentials.dpapi.json.corrupt.* must exist with original payload.
        let backup_found = fs::read_dir(&tmp.0)
            .unwrap()
            .flatten()
            .any(|entry| {
                entry
                    .file_name()
                    .to_string_lossy()
                    .starts_with("credentials.dpapi.json.corrupt.")
            });
        assert!(backup_found, "CD-01: 不可解密凭据必须备份为 .corrupt.<ts>");

        // Unreadable key was cleared so subsequent load returns Ok(None).
        assert_eq!(store.load("SESSDATA").unwrap(), None);
    }

    #[test]
    fn cd09_failed_persist_does_not_mutate_in_memory_entries() {
        let tmp = TestTempDir::new("transactional-dpapi");
        // Point store backing path at an existing directory so write_file_atomic fails on rename.
        let dir_as_file = tmp.0.join("dir_blocking_save");
        fs::create_dir_all(&dir_as_file).unwrap();

        let store = DpapiCredentialStore {
            path: dir_as_file,
            entries: Mutex::new(BTreeMap::new()),
            corrupt_backed_up: AtomicBool::new(false),
        };
        assert!(store.save("SESSDATA", "placeholder-fail-save").is_err());
        assert_eq!(
            store.load("SESSDATA").unwrap(),
            None,
            "CD-09: 落盘失败时内存凭据表不得被脏改"
        );
    }
}

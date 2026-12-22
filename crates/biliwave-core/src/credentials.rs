use std::collections::HashMap;
use std::fmt;
use std::sync::{Mutex, MutexGuard};

use crate::error::CoreError;

/// 平台凭据存储接缝。
///
/// 生产环境由 Windows DPAPI 与 Android Keystore 适配器实现；
/// 键名使用领域字段名（如 `SESSDATA`、`bili_jct`、`DedeUserID`）。
pub trait CredentialStore {
    /// 读取明文凭据；不存在时返回 `Ok(None)`。
    fn load(&self, key: &str) -> Result<Option<String>, CoreError>;

    /// 写入或覆盖凭据。
    fn save(&self, key: &str, secret: &str) -> Result<(), CoreError>;

    /// 删除凭据；不存在时视为成功。
    fn delete(&self, key: &str) -> Result<(), CoreError>;
}

/// 仅进程内有效的内存凭据存储。
///
/// 进程退出即清空，用于单元测试与临时会话，不承担跨进程持久化职责。
/// 调试输出只暴露条目数量，不打印凭据明文。
pub struct MemoryCredentialStore {
    entries: Mutex<HashMap<String, String>>,
}

impl MemoryCredentialStore {
    /// 创建空的进程内凭据存储。
    pub fn new() -> Self {
        Self {
            entries: Mutex::new(HashMap::new()),
        }
    }

    /// 返回当前保存的凭据条目数。
    pub fn len(&self) -> Result<usize, CoreError> {
        Ok(self.lock()?.len())
    }

    /// 判断当前是否没有任何凭据。
    pub fn is_empty(&self) -> Result<bool, CoreError> {
        Ok(self.len()? == 0)
    }

    fn lock(&self) -> Result<MutexGuard<'_, HashMap<String, String>>, CoreError> {
        self.entries
            .lock()
            .map_err(|_| CoreError::credential("内存凭据存储锁不可用"))
    }
}

impl Default for MemoryCredentialStore {
    fn default() -> Self {
        Self::new()
    }
}

impl fmt::Debug for MemoryCredentialStore {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let len = self.entries.lock().map(|guard| guard.len()).unwrap_or(0);
        f.debug_struct("MemoryCredentialStore")
            .field("entries", &len)
            .finish()
    }
}

fn validate_key(key: &str) -> Result<(), CoreError> {
    if key.trim().is_empty() {
        return Err(CoreError::InvalidArgument("凭据键不能为空".to_string()));
    }
    Ok(())
}

impl CredentialStore for MemoryCredentialStore {
    fn load(&self, key: &str) -> Result<Option<String>, CoreError> {
        validate_key(key)?;
        Ok(self.lock()?.get(key).cloned())
    }

    fn save(&self, key: &str, secret: &str) -> Result<(), CoreError> {
        validate_key(key)?;
        self.lock()?.insert(key.to_string(), secret.to_string());
        Ok(())
    }

    fn delete(&self, key: &str) -> Result<(), CoreError> {
        validate_key(key)?;
        self.lock()?.remove(key);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn memory_store_round_trip_overwrite_and_delete() {
        let store = MemoryCredentialStore::new();
        assert!(store.is_empty().unwrap());
        assert_eq!(store.load("SESSDATA").unwrap(), None);

        store.save("SESSDATA", "placeholder-secret").unwrap();
        assert_eq!(
            store.load("SESSDATA").unwrap().as_deref(),
            Some("placeholder-secret")
        );
        assert_eq!(store.load("bili_jct").unwrap(), None);

        store.save("SESSDATA", "rotated-placeholder").unwrap();
        assert_eq!(
            store.load("SESSDATA").unwrap().as_deref(),
            Some("rotated-placeholder")
        );
        assert_eq!(store.len().unwrap(), 1);

        store.delete("SESSDATA").unwrap();
        store.delete("SESSDATA").unwrap();
        assert_eq!(store.load("SESSDATA").unwrap(), None);
        assert!(store.is_empty().unwrap());
    }

    #[test]
    fn memory_store_rejects_empty_key() {
        let store = MemoryCredentialStore::new();
        assert!(matches!(
            store.save("  ", "value"),
            Err(CoreError::InvalidArgument(_))
        ));
        assert!(matches!(store.load(""), Err(CoreError::InvalidArgument(_))));
        assert!(matches!(
            store.delete(""),
            Err(CoreError::InvalidArgument(_))
        ));
    }

    #[test]
    fn debug_output_does_not_leak_secret_values() {
        let store = MemoryCredentialStore::new();
        store.save("SESSDATA", "very-private-placeholder").unwrap();
        let rendered = format!("{store:?}");
        assert!(rendered.contains("entries: 1"));
        assert!(!rendered.contains("very-private-placeholder"));
    }
}

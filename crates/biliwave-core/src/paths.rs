use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};

use crate::error::CoreError;

/// 应用目录名。
pub const APP_DIR_NAME: &str = "BiliWave";

/// 便携模式标记文件名，位于可执行文件同目录。
pub const PORTABLE_FLAG_FILE: &str = "portable.flag";

/// 应用运行期的数据布局模式。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RuntimeMode {
    /// 便携模式：存在 `portable.flag` 时启用，数据就地写入 `./data`。
    Portable,
    /// 安装模式：使用平台提供的应用数据与缓存目录。
    Installed,
}

impl RuntimeMode {
    /// 返回稳定的文本标识。
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Portable => "portable",
            Self::Installed => "installed",
        }
    }
}

impl fmt::Display for RuntimeMode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// 安装模式下由宿主注入的平台目录。
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct PlatformDirs {
    /// 漫游应用数据根目录（如 Windows 的 `%APPDATA%`）。
    pub roaming_data_dir: Option<PathBuf>,
    /// 本地缓存根目录（如 Windows 的 `%LOCALAPPDATA%`）。
    pub local_cache_dir: Option<PathBuf>,
}

impl PlatformDirs {
    /// 由宿主的漫游数据目录与本地缓存目录构造。
    pub fn new(roaming_data_dir: impl Into<PathBuf>, local_cache_dir: impl Into<PathBuf>) -> Self {
        Self {
            roaming_data_dir: Some(roaming_data_dir.into()),
            local_cache_dir: Some(local_cache_dir.into()),
        }
    }
}

/// 解析后的应用目录集合。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppPaths {
    /// 当前运行模式。
    pub mode: RuntimeMode,
    /// 曲库与设置所在的数据目录。
    pub data_dir: PathBuf,
    /// 媒体缓存目录。
    pub cache_dir: PathBuf,
    /// 本地导入音频目录。
    pub local_audio_dir: PathBuf,
    /// `library.json` 文件路径。
    pub library_file: PathBuf,
}

/// 检测可执行文件同目录是否存在 `portable.flag`。
pub fn detect_runtime_mode(executable_dir: &Path) -> RuntimeMode {
    if executable_dir.join(PORTABLE_FLAG_FILE).is_file() {
        RuntimeMode::Portable
    } else {
        RuntimeMode::Installed
    }
}

impl AppPaths {
    /// 按显式模式解析路径，不访问文件系统。
    pub fn for_mode(
        executable_dir: &Path,
        mode: RuntimeMode,
        platform: &PlatformDirs,
    ) -> Result<Self, CoreError> {
        let (data_dir, cache_dir) = match mode {
            RuntimeMode::Portable => {
                let data = executable_dir.join("data");
                let cache = data.join("cache");
                (data, cache)
            }
            RuntimeMode::Installed => {
                let roaming = platform
                    .roaming_data_dir
                    .as_ref()
                    .ok_or(CoreError::MissingPlatformDir("roaming_data_dir"))?;
                let local = platform
                    .local_cache_dir
                    .as_ref()
                    .ok_or(CoreError::MissingPlatformDir("local_cache_dir"))?;
                (
                    roaming.join(APP_DIR_NAME),
                    local.join(APP_DIR_NAME).join("cache"),
                )
            }
        };
        Ok(Self {
            mode,
            library_file: data_dir.join("library.json"),
            local_audio_dir: data_dir.join("local_audio"),
            data_dir,
            cache_dir,
        })
    }

    /// 自动检测 `portable.flag` 并解析运行路径。
    pub fn resolve(executable_dir: &Path, platform: &PlatformDirs) -> Result<Self, CoreError> {
        Self::for_mode(
            executable_dir,
            detect_runtime_mode(executable_dir),
            platform,
        )
    }

    /// 音频缓存子目录（`cache_dir/audio`）。
    pub fn cache_audio_dir(&self) -> PathBuf {
        self.cache_dir.join("audio")
    }

    /// 封面缓存子目录（`cache_dir/covers`）。
    pub fn cache_cover_dir(&self) -> PathBuf {
        self.cache_dir.join("covers")
    }

    /// 歌词缓存子目录（`cache_dir/lyrics`）。
    pub fn cache_lyric_dir(&self) -> PathBuf {
        self.cache_dir.join("lyrics")
    }

    /// 幂等创建数据、缓存、本地音频与三个缓存子目录。
    pub fn ensure_directories(&self) -> Result<(), CoreError> {
        let dirs = [
            self.data_dir.clone(),
            self.cache_dir.clone(),
            self.local_audio_dir.clone(),
            self.cache_audio_dir(),
            self.cache_cover_dir(),
            self.cache_lyric_dir(),
        ];
        for dir in &dirs {
            fs::create_dir_all(dir).map_err(|err| CoreError::io(dir, err))?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct TempDir {
        path: PathBuf,
    }

    impl TempDir {
        fn new(tag: &str) -> Self {
            static NEXT_ID: AtomicU64 = AtomicU64::new(0);
            let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir()
                .join(format!("biliwave-core-{tag}-{}-{id}", std::process::id()));
            fs::create_dir_all(&path).expect("创建测试临时目录");
            Self { path }
        }

        fn path(&self) -> &Path {
            &self.path
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    #[test]
    fn portable_flag_next_to_executable_selects_portable_mode() {
        let root = TempDir::new("portable");
        let exe_dir = root.path().join("app");
        fs::create_dir_all(&exe_dir).unwrap();
        let platform = PlatformDirs::new(root.path().join("roaming"), root.path().join("local"));

        assert_eq!(detect_runtime_mode(&exe_dir), RuntimeMode::Installed);

        fs::write(exe_dir.join(PORTABLE_FLAG_FILE), b"1").unwrap();
        assert_eq!(detect_runtime_mode(&exe_dir), RuntimeMode::Portable);

        let paths = AppPaths::resolve(&exe_dir, &platform).unwrap();
        assert_eq!(paths.mode, RuntimeMode::Portable);
        assert_eq!(paths.data_dir, exe_dir.join("data"));
        assert_eq!(paths.cache_dir, exe_dir.join("data").join("cache"));
        assert_eq!(
            paths.local_audio_dir,
            exe_dir.join("data").join("local_audio")
        );
        assert_eq!(
            paths.library_file,
            exe_dir.join("data").join("library.json")
        );
    }

    #[test]
    fn installed_mode_uses_platform_app_dirs() {
        let root = TempDir::new("installed");
        let exe_dir = root.path().join("Program Files").join("BiliWave");
        let roaming = root.path().join("AppData").join("Roaming");
        let local = root.path().join("AppData").join("Local");
        let platform = PlatformDirs::new(&roaming, &local);

        let paths = AppPaths::for_mode(&exe_dir, RuntimeMode::Installed, &platform).unwrap();
        assert_eq!(paths.mode, RuntimeMode::Installed);
        assert_eq!(paths.data_dir, roaming.join("BiliWave"));
        assert_eq!(paths.cache_dir, local.join("BiliWave").join("cache"));
        assert_eq!(
            paths.library_file,
            roaming.join("BiliWave").join("library.json")
        );
        assert_eq!(
            paths.local_audio_dir,
            roaming.join("BiliWave").join("local_audio")
        );
    }

    #[test]
    fn installed_mode_requires_both_platform_dirs() {
        let exe_dir = Path::new("C:/BiliWave");
        let err = AppPaths::for_mode(exe_dir, RuntimeMode::Installed, &PlatformDirs::default())
            .unwrap_err();
        assert!(matches!(
            err,
            CoreError::MissingPlatformDir("roaming_data_dir")
        ));

        let partial = PlatformDirs {
            roaming_data_dir: Some(PathBuf::from("roaming")),
            local_cache_dir: None,
        };
        let err = AppPaths::for_mode(exe_dir, RuntimeMode::Installed, &partial).unwrap_err();
        assert!(matches!(
            err,
            CoreError::MissingPlatformDir("local_cache_dir")
        ));
    }

    #[test]
    fn portable_mode_ignores_platform_dirs_and_creates_directories() {
        let root = TempDir::new("ensure");
        let exe_dir = root.path().join("portable");
        fs::create_dir_all(&exe_dir).unwrap();

        let paths =
            AppPaths::for_mode(&exe_dir, RuntimeMode::Portable, &PlatformDirs::default()).unwrap();
        paths.ensure_directories().unwrap();
        paths.ensure_directories().unwrap();

        assert!(paths.data_dir.is_dir());
        assert!(paths.cache_dir.is_dir());
        assert!(paths.local_audio_dir.is_dir());
        assert_eq!(paths.cache_audio_dir(), paths.cache_dir.join("audio"));
        assert_eq!(paths.cache_cover_dir(), paths.cache_dir.join("covers"));
        assert_eq!(paths.cache_lyric_dir(), paths.cache_dir.join("lyrics"));
        assert!(paths.cache_audio_dir().is_dir());
        assert!(paths.cache_cover_dir().is_dir());
        assert!(paths.cache_lyric_dir().is_dir());
        assert!(!paths.library_file.exists());
    }

    #[test]
    fn runtime_mode_text_identifiers_are_stable() {
        assert_eq!(RuntimeMode::Portable.as_str(), "portable");
        assert_eq!(RuntimeMode::Installed.to_string(), "installed");
    }
}

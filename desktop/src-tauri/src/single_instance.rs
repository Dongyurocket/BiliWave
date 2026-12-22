//! Single-instance plugin wiring.
//!
//! Ensures relaunching `BiliWave.exe` brings the running main window to the
//! foreground instead of opening duplicate desktop instances.

use tauri::plugin::TauriPlugin;
use tauri::Runtime;

use crate::tray::show_and_focus_main_window;

/// Builds the single-instance plugin. Register this first in `tauri::Builder`.
pub fn plugin<R: Runtime>() -> TauriPlugin<R> {
    tauri_plugin_single_instance::init(|app, _argv, _cwd| {
        show_and_focus_main_window(app);
    })
}

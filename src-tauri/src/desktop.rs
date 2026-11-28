use std::path::{Path, PathBuf};

fn shell_path(path: &Path) -> Result<PathBuf, String> {
    let absolute =
        std::fs::canonicalize(path).map_err(|e| format!("Cannot open the file or folder: {e}"))?;
    #[cfg(windows)]
    {
        // Shell associations expect ordinary Windows paths, including UNC shares.
        let text = absolute.to_string_lossy().replace('/', "\\");
        let text = if let Some(unc) = text.strip_prefix("\\\\?\\UNC\\") {
            format!("\\\\{unc}")
        } else {
            text.strip_prefix("\\\\?\\").unwrap_or(&text).to_string()
        };
        Ok(PathBuf::from(text))
    }
    #[cfg(not(windows))]
    Ok(absolute)
}

pub fn open_path(path: &Path) -> Result<(), String> {
    let path = shell_path(path)?;
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        use windows_sys::Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL};
        let target: Vec<u16> = path.as_os_str().encode_wide().chain(Some(0)).collect();
        let operation: Vec<u16> = "open".encode_utf16().chain(Some(0)).collect();
        // The path is a separate UTF-16 parameter, never command or shell text.
        let result = unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                operation.as_ptr(),
                target.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                SW_SHOWNORMAL,
            )
        } as isize;
        if result > 32 {
            return Ok(());
        }
        let reason = match result {
            2 | 3 => "The file or folder no longer exists.",
            5 => "Windows denied access to this file or folder.",
            31 => {
                "Choose a default player for this media format in Windows Settings, then try again."
            }
            27 => "The Windows file association is incomplete. Choose a default media player.",
            _ => "Windows could not open this file or folder. Check its default application.",
        };
        Err(format!("{reason} (Windows shell error {result})"))
    }
    #[cfg(not(windows))]
    {
        let _ = path;
        Err("Opening local output is supported on Windows.".into())
    }
}

/// Open an https URL in the user's default browser.
pub fn open_url(url: &str) -> Result<(), String> {
    if !url.starts_with("https://") {
        return Err("Only secure web addresses can be opened".into());
    }
    #[cfg(windows)]
    {
        use windows_sys::Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL};
        let target: Vec<u16> = url.encode_utf16().chain(Some(0)).collect();
        let operation: Vec<u16> = "open".encode_utf16().chain(Some(0)).collect();
        let result = unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                operation.as_ptr(),
                target.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                SW_SHOWNORMAL,
            )
        } as isize;
        if result > 32 {
            Ok(())
        } else {
            Err("Windows could not open your web browser.".into())
        }
    }
    #[cfg(not(windows))]
    {
        let program = if cfg!(target_os = "macos") {
            "open"
        } else {
            "xdg-open"
        };
        std::process::Command::new(program)
            .arg(url)
            .spawn()
            .map(|_| ())
            .map_err(|_| "Could not open your web browser.".into())
    }
}

/// Give the window its large (taskbar / Alt+Tab) icon from the exe's embedded
/// app icon. Tauri sets only the small icon, so Windows otherwise falls back to
/// a cached, possibly outdated, copy of the exe icon.
#[cfg(windows)]
pub fn set_large_icon(hwnd: *mut std::ffi::c_void) {
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        GetSystemMetrics, LoadImageW, SendMessageW, ICON_BIG, IMAGE_ICON, SM_CXICON, SM_CYICON,
        WM_SETICON,
    };
    const APP_ICON_ID: usize = 32512; // tauri_utils WINDOWS_APP_ICON_RESOURCE_ID
    unsafe {
        let module = GetModuleHandleW(std::ptr::null());
        let icon = LoadImageW(
            module,
            APP_ICON_ID as *const u16,
            IMAGE_ICON,
            GetSystemMetrics(SM_CXICON),
            GetSystemMetrics(SM_CYICON),
            0,
        );
        if !icon.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_BIG as usize, icon as isize);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn shell_paths_preserve_spaces_unicode_and_brackets() {
        let folder = tempfile::tempdir().unwrap();
        let path = folder.path().join("தமிழ் track [video-id] & mix.mp3");
        std::fs::write(&path, b"media").unwrap();
        // Matches paths emitted by yt-dlp, rather than just Rust PathBuf input.
        let engine_path = PathBuf::from(path.to_string_lossy().replace('\\', "/"));
        let prepared = shell_path(&engine_path).unwrap();
        assert_eq!(prepared.file_name(), path.file_name());
        assert!(prepared.is_absolute());
        assert!(prepared.is_file());
        #[cfg(windows)]
        {
            assert!(!prepared.to_string_lossy().contains('/'));
            assert!(!prepared.to_string_lossy().starts_with("\\\\?\\"));
        }
    }
    #[test]
    fn missing_outputs_report_error() {
        let folder = tempfile::tempdir().unwrap();
        assert!(shell_path(&folder.path().join("removed.mp4")).is_err());
    }
}

//! Authentication secrets are stored by the operating system, never in settings.
fn entry(key: &str) -> Result<keyring::Entry, String> {
    if !key.starts_with("sb-")
        || key.len() > 200
        || !key.chars().all(|c| c.is_ascii_alphanumeric() || c == '-')
    {
        return Err("Invalid authentication storage key".into());
    }
    keyring::Entry::new("dev.ravindran.ythub.auth", key)
        .map_err(|_| "Secure credential storage unavailable".into())
}
/// Windows Credential Manager holds at most 2560 bytes (1280 UTF-16 units) per
/// credential, but a Supabase session is usually larger. Long secrets are split
/// across numbered entries; the main entry then holds only a small marker.
const CHUNK_UNITS: usize = 1000;
const CHUNK_MARKER: &str = "hertix-chunks:";

fn part_key(key: &str, index: usize) -> String {
    format!("{key}-part{index}")
}

fn split_secret(value: &str) -> Vec<String> {
    let mut parts = Vec::new();
    let mut current = String::new();
    let mut units = 0;
    for c in value.chars() {
        let width = c.len_utf16();
        if units + width > CHUNK_UNITS {
            parts.push(std::mem::take(&mut current));
            units = 0;
        }
        current.push(c);
        units += width;
    }
    if !current.is_empty() || parts.is_empty() {
        parts.push(current);
    }
    parts
}

fn stored_parts(main: &str) -> Option<usize> {
    main.strip_prefix(CHUNK_MARKER)?
        .parse()
        .ok()
        .filter(|n| (1..=80).contains(n))
}

fn read_secret(key: &str) -> Result<Option<String>, String> {
    let main = match entry(key)?.get_password() {
        Ok(value) => value,
        Err(keyring::Error::NoEntry) => return Ok(None),
        Err(_) => return Err("Unable to read secure session".into()),
    };
    let Some(count) = stored_parts(&main) else {
        return Ok(Some(main));
    };
    let mut value = String::new();
    for index in 0..count {
        match entry(&part_key(key, index))?.get_password() {
            Ok(part) => value.push_str(&part),
            // A missing part means an interrupted write: treat as signed out.
            Err(keyring::Error::NoEntry) => return Ok(None),
            Err(_) => return Err("Unable to read secure session".into()),
        }
    }
    Ok(Some(value))
}

fn delete_secret(key: &str) -> Result<(), String> {
    let main = entry(key)?;
    if let Ok(existing) = main.get_password() {
        for index in 0..stored_parts(&existing).unwrap_or(0) {
            let _ = entry(&part_key(key, index))?.delete_credential();
        }
    }
    match main.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(_) => Err("Unable to remove secure session".into()),
    }
}

fn write_secret(key: &str, value: &str) -> Result<(), String> {
    if value.len() > 65536 {
        return Err("Session exceeds storage limit".into());
    }
    delete_secret(key)?;
    let parts = split_secret(value);
    let save = |name: &str, text: &str| {
        entry(name)?
            .set_password(text)
            .map_err(|_| "Unable to save secure session".to_string())
    };
    if parts.len() == 1 && !parts[0].starts_with(CHUNK_MARKER) {
        return save(key, &parts[0]);
    }
    for (index, part) in parts.iter().enumerate() {
        save(&part_key(key, index), part)?;
    }
    // Written last, so a reader never sees a marker for parts that don't exist yet.
    save(key, &format!("{CHUNK_MARKER}{}", parts.len()))
}

#[tauri::command]
pub async fn account_secret_read(key: String) -> Result<Option<String>, String> {
    tauri::async_runtime::spawn_blocking(move || read_secret(&key))
        .await
        .map_err(|_| "Credential task failed".to_string())?
}
#[tauri::command]
pub async fn account_secret_write(key: String, value: Option<String>) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || match value {
        Some(value) => write_secret(&key, &value),
        None => delete_secret(&key),
    })
    .await
    .map_err(|_| "Credential task failed".to_string())?
}

#[cfg(test)]
mod secret_tests {
    use super::*;

    #[test]
    fn splits_on_utf16_budget_and_rejoins() {
        let value = "é".repeat(2500) + &"😀".repeat(700);
        let parts = split_secret(&value);
        assert!(parts
            .iter()
            .all(|p| p.encode_utf16().count() <= CHUNK_UNITS));
        assert_eq!(parts.concat(), value);
        assert_eq!(split_secret("short"), vec!["short".to_string()]);
        assert_eq!(stored_parts("hertix-chunks:4"), Some(4));
        assert_eq!(stored_parts("{\"access_token\":1}"), None);
    }

    /// Round-trips a session-sized secret through the real OS credential store.
    /// Run with `cargo test -- --ignored` on a desktop session.
    #[test]
    #[ignore]
    fn stores_large_session_in_os_keyring() {
        let key = "sb-hertix-selftest-auth-token";
        let session = format!("{{\"access_token\":\"{}\"}}", "x".repeat(5000));
        write_secret(key, &session).unwrap();
        assert_eq!(read_secret(key).unwrap().as_deref(), Some(session.as_str()));
        write_secret(key, "small").unwrap();
        assert_eq!(read_secret(key).unwrap().as_deref(), Some("small"));
        delete_secret(key).unwrap();
        assert_eq!(read_secret(key).unwrap(), None);
    }
}

fn media_path(owner: &str, object: &str) -> Result<std::path::PathBuf, String> {
    uuid::Uuid::parse_str(owner).map_err(|_| "Invalid account".to_string())?;
    uuid::Uuid::parse_str(object).map_err(|_| "Invalid object".to_string())?;
    Ok(dirs::data_local_dir()
        .ok_or("Application storage unavailable")?
        .join("YTHub/cloud-media")
        .join(owner)
        .join(object))
}
#[tauri::command]
pub async fn cloud_media_available(
    owner: String,
    object: String,
    checksum: String,
    bytes: u64,
) -> Result<bool, String> {
    tauri::async_runtime::spawn_blocking(move || {
        use sha2::{Digest, Sha256};
        let path = media_path(&owner, &object)?;
        let data = match std::fs::read(path) {
            Ok(data) => data,
            Err(_) => return Ok(false),
        };
        Ok(data.len() as u64 == bytes && format!("{:x}", Sha256::digest(&data)) == checksum)
    })
    .await
    .map_err(|_| "Verification task failed".to_string())?
}
#[tauri::command]
pub async fn cloud_media_save(
    owner: String,
    object: String,
    checksum: String,
    data: Vec<u8>,
) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        use sha2::{Digest, Sha256};
        if data.is_empty()
            || data.len() > 26214400
            || format!("{:x}", Sha256::digest(&data)) != checksum
        {
            return Err("File integrity verification failed".into());
        }
        let path = media_path(&owner, &object)?;
        std::fs::create_dir_all(path.parent().unwrap()).map_err(|_| "Storage unavailable")?;
        let temporary = path.with_extension(uuid::Uuid::new_v4().to_string());
        let result = (|| {
            use std::io::Write;
            let mut file = std::fs::File::create(&temporary)?;
            file.write_all(&data)?;
            file.sync_all()?;
            std::fs::rename(&temporary, &path)
        })();
        if result.is_err() {
            let _ = std::fs::remove_file(&temporary);
        }
        result.map_err(|_| "Could not save verified media".into())
    })
    .await
    .map_err(|_| "Storage task failed".to_string())?
}

/// Fixed loopback port registered as the OAuth redirect URL in Supabase:
/// http://127.0.0.1:47821/auth/callback
const OAUTH_PORT: u16 = 47821;

/// Open a Supabase OAuth authorize URL in the system browser and wait for the
/// provider to redirect back to the loopback listener. Returns the callback
/// query string (`code=…` or `error=…`); the PKCE exchange happens in the app.
#[tauri::command]
pub async fn account_oauth_start(url: String) -> Result<String, String> {
    let parsed = url::Url::parse(&url).map_err(|_| "Invalid sign-in address".to_string())?;
    if parsed.scheme() != "https" || !parsed.path().ends_with("/auth/v1/authorize") {
        return Err("Refusing to open an unexpected sign-in address".into());
    }
    tauri::async_runtime::spawn_blocking(move || {
        use std::io::{BufRead, BufReader, Write};
        use std::time::{Duration, Instant};
        let listener = std::net::TcpListener::bind(("127.0.0.1", OAUTH_PORT)).map_err(|_| {
            "Another sign-in is already waiting. Finish or close it, then try again.".to_string()
        })?;
        listener
            .set_nonblocking(true)
            .map_err(|e| e.to_string())?;
        crate::desktop::open_url(parsed.as_str())?;
        let deadline = Instant::now() + Duration::from_secs(300);
        loop {
            if Instant::now() > deadline {
                return Err("Sign-in timed out. Try again.".into());
            }
            let (mut stream, _) = match listener.accept() {
                Ok(pair) => pair,
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(150));
                    continue;
                }
                Err(e) => return Err(e.to_string()),
            };
            let _ = stream.set_nonblocking(false);
            let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
            let mut line = String::new();
            if BufReader::new(&stream).read_line(&mut line).is_err() {
                continue;
            }
            let target = line.split_whitespace().nth(1).unwrap_or("");
            let Some(query) = target.strip_prefix("/auth/callback") else {
                let _ = stream.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                continue;
            };
            let query = query.trim_start_matches('?').to_owned();
            let ok = query.split('&').any(|p| p.starts_with("code="));
            let body = format!(
                "<!doctype html><meta charset=utf-8><title>Hertix</title><body style=\"font:16px system-ui;background:#1e1e1e;color:#eee;display:grid;place-items:center;height:100vh;margin:0\"><div style=text-align:center><h2>{}</h2><p>You can close this tab and return to Hertix.</p></div>",
                if ok { "Signed in to Hertix" } else { "Sign-in was not completed" }
            );
            let _ = write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{}",
                body.len(),
                body
            );
            return Ok(query);
        }
    })
    .await
    .map_err(|_| "Sign-in task failed".to_string())?
}

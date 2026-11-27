//! Online synchronized lyrics lookup, matching the Android lyrics pipeline.
//!
//! LRCLIB is queried first with an exact signature (title, artist, album,
//! duration) and then with a scored search. Matching mirrors the Android
//! `LyricsRepository`: titles/artists are tokenized, decorations such as
//! "(Official Video)" are removed, and ambiguous results are rejected rather
//! than showing the wrong song. Found lyrics are cached beside the app data so
//! they are available offline on the next playback.
use crate::AppState;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tauri::State;

const LRCLIB: &str = "https://lrclib.net/api";
const USER_AGENT: &str = concat!(
    "Hertix-Windows/",
    env!("CARGO_PKG_VERSION"),
    " (https://github.com/ravindran-dev/Hertix)"
);
const REMOVABLE: &[&str] = &[
    "official",
    "video",
    "audio",
    "lyrics",
    "lyric",
    "visualizer",
    "music",
    "hd",
    "4k",
    "remaster",
    "remastered",
    "version",
    "topic",
    "youtube",
    "vevo",
    "full",
    "feat",
    "featuring",
    "ft",
];

#[derive(Debug, Clone, Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct Record {
    pub id: i64,
    pub track_name: Option<String>,
    pub name: Option<String>,
    pub artist_name: Option<String>,
    pub duration: Option<f64>,
    pub instrumental: bool,
    pub synced_lyrics: Option<String>,
    pub plain_lyrics: Option<String>,
}

impl Record {
    fn title(&self) -> &str {
        self.track_name
            .as_deref()
            .or(self.name.as_deref())
            .unwrap_or("")
    }
    /// Prefer timed lyrics; fall back to plain text.
    pub fn lyrics(&self) -> Option<String> {
        clean(self.synced_lyrics.as_deref()).or_else(|| clean(self.plain_lyrics.as_deref()))
    }
}

fn clean(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|v| !v.is_empty() && *v != "null")
        .map(str::to_owned)
}

/// Lowercase, drop bracketed text and punctuation, keep letters/digits of any script.
pub fn normalize(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    let mut depth = 0usize;
    for c in value.to_lowercase().chars() {
        match c {
            '(' | '[' => depth += 1,
            ')' | ']' => depth = depth.saturating_sub(1),
            _ if depth > 0 => {}
            c if c.is_alphanumeric() || is_combining_mark(c) => out.push(c),
            _ => out.push(' '),
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Indic vowel signs/viramas are letters' parts, not punctuation.
fn is_combining_mark(c: char) -> bool {
    matches!(c as u32, 0x0300..=0x036F | 0x0900..=0x0DFF | 0x1AB0..=0x1AFF | 0x20D0..=0x20FF)
}

pub fn tokens(value: &str) -> HashSet<String> {
    normalize(value)
        .split(' ')
        .filter(|t| !t.is_empty() && !REMOVABLE.contains(t))
        .map(str::to_owned)
        .collect()
}

pub fn token_score(requested: &HashSet<String>, candidate: &HashSet<String>) -> f64 {
    if requested.is_empty() || candidate.is_empty() {
        return 0.0;
    }
    let both = requested.intersection(candidate).count() as f64;
    let recall = both / requested.len() as f64;
    let precision = both / candidate.len() as f64;
    if precision + recall == 0.0 {
        0.0
    } else {
        2.0 * precision * recall / (precision + recall)
    }
}

/// Remove YouTube-style decorations, e.g. "Song (Official Lyric Video) [4K]".
pub fn strip_decorations(value: &str) -> String {
    const NOISE: &[&str] = &[
        "official",
        "video",
        "audio",
        "lyrics",
        "lyric",
        "lyrical",
        "visualizer",
        "4k",
        "hd",
        "remaster",
        "tamil",
        "telugu",
        "hindi",
        "malayalam",
        "kannada",
        "english",
    ];
    let mut out = String::new();
    let mut group = String::new();
    let mut depth = 0usize;
    for c in value.chars() {
        match c {
            '(' | '[' => {
                depth += 1;
                if depth == 1 {
                    group.clear();
                }
                group.push(c);
            }
            ')' | ']' if depth > 0 => {
                group.push(c);
                depth -= 1;
                if depth == 0 {
                    let lower = group.to_lowercase();
                    if !NOISE.iter().any(|n| lower.contains(n)) {
                        out.push_str(&group);
                    }
                    group.clear();
                }
            }
            _ if depth > 0 => group.push(c),
            _ => out.push(c),
        }
    }
    out.push_str(&group);
    out.split_whitespace()
        .filter(|w| {
            let w = w.to_lowercase();
            !["official", "video", "audio", "lyrics", "lyric", "lyrical"].contains(&w.as_str())
        })
        .collect::<Vec<_>>()
        .join(" ")
        .trim_matches(|c: char| c == '-' || c == '|' || c.is_whitespace())
        .to_owned()
}

/// Split a YouTube-style title such as "Song Lyric Video | Film | Actor | Composer"
/// into the song part and the remaining credit segments, which often name the
/// real artist when the uploader is a label channel.
pub fn split_segments(value: &str) -> (String, Vec<String>) {
    let mut parts = value
        .split(['|', '｜', '│', '¦'])
        .map(|p| p.trim())
        .filter(|p| !p.is_empty());
    let head = parts.next().unwrap_or("").to_owned();
    let hints = parts
        .map(strip_decorations)
        .filter(|p| !p.is_empty() && !looks_like_publisher(p))
        .take(6)
        .collect();
    (head, hints)
}

pub fn clean_artist(value: &str) -> String {
    let value = value.split('|').next().unwrap_or("").trim();
    // YouTube auto-generated channels: "Artist - Topic".
    if value.len() > 5 && value.is_char_boundary(value.len() - 5) {
        let (head, tail) = value.split_at(value.len() - 5);
        if tail.eq_ignore_ascii_case("topic") {
            if let Some(name) = head.trim_end().strip_suffix('-') {
                return name.trim().to_owned();
            }
        }
    }
    value.to_owned()
}

pub fn known_artist(value: &str) -> bool {
    let lower = value.trim().to_lowercase();
    !lower.is_empty() && lower != "unknown artist" && lower != "various artists" && lower != "null"
}

/// Channel/label names are poor catalog artists ("XYZ Music", "ABC Records").
pub fn looks_like_publisher(value: &str) -> bool {
    const WORDS: &[&str] = &[
        "music",
        "records",
        "studio",
        "studios",
        "entertainment",
        "film",
        "films",
        "label",
        "official",
        "channel",
        "network",
        "production",
        "productions",
    ];
    let lower = value.to_lowercase();
    lower
        .split(|c: char| !c.is_alphanumeric())
        .any(|w| WORDS.contains(&w))
        || value
            .split([',', '|', '·'])
            .filter(|p| !p.trim().is_empty())
            .count()
            > 2
}

/// Pick the best candidate, or none when the match is weak or ambiguous.
pub fn select_best<'a>(
    records: &'a [Record],
    title: &str,
    artist: &str,
    duration: Option<f64>,
) -> Option<&'a Record> {
    let title_tokens = tokens(title);
    let artist_tokens = tokens(artist);
    if title_tokens.is_empty() {
        return None;
    }
    let mut scored: Vec<(&Record, f64, f64, f64)> = records
        .iter()
        .filter_map(|record| {
            if record.instrumental || record.lyrics().is_none() {
                return None;
            }
            let candidate = tokens(record.title());
            if candidate.is_empty() {
                return None;
            }
            let title_score = token_score(&title_tokens, &candidate);
            let artist_score = if artist_tokens.is_empty() {
                0.0
            } else {
                token_score(
                    &artist_tokens,
                    &tokens(record.artist_name.as_deref().unwrap_or("")),
                )
            };
            let delta = match (duration, record.duration) {
                (Some(want), Some(have)) if have > 0.0 => (have - want).abs(),
                _ => f64::INFINITY,
            };
            let title_ok = title_score >= if artist_tokens.is_empty() { 0.92 } else { 0.70 };
            let artist_ok = artist_tokens.is_empty() || artist_score >= 0.45;
            let duration_ok = duration.is_none() || delta <= 45.0 || delta.is_infinite();
            if !(title_ok && artist_ok && duration_ok) {
                return None;
            }
            let bonus = if delta.is_finite() {
                (1.0 - delta.min(30.0) / 30.0) * 0.12
            } else {
                0.0
            };
            Some((
                record,
                title_score * 0.65 + artist_score * 0.35 + bonus,
                title_score,
                delta,
            ))
        })
        .collect();
    scored.sort_by(|a, b| b.1.total_cmp(&a.1));
    let top = scored.first()?;
    if artist_tokens.is_empty() && (top.2 < 0.98 || (duration.is_some() && top.3 > 45.0)) {
        return None;
    }
    if let Some(runner) = scored.get(1) {
        // Prefer timed lyrics over a near-tie plain result; otherwise reject ties.
        if top.0.id != runner.0.id && top.1 - runner.1 < 0.06 {
            let top_synced = clean(top.0.synced_lyrics.as_deref()).is_some();
            let runner_synced = clean(runner.0.synced_lyrics.as_deref()).is_some();
            if top_synced == runner_synced
                || normalize(top.0.title()) != normalize(runner.0.title())
            {
                return None;
            }
            return Some(if top_synced { top.0 } else { runner.0 });
        }
    }
    Some(top.0)
}

pub fn cache_path(root: &Path, audio: &str) -> PathBuf {
    let digest = Sha256::digest(audio.to_lowercase().as_bytes());
    let name: String = digest[..12].iter().map(|b| format!("{b:02x}")).collect();
    root.join("Lyrics").join(format!("{name}.lrc"))
}

/// Lyrics saved by an earlier online lookup for this audio file.
pub async fn cached(root: &Path, audio: &Path) -> Option<String> {
    let path = cache_path(root, &audio.to_string_lossy());
    tokio::fs::read_to_string(path)
        .await
        .ok()
        .filter(|t| !t.trim().is_empty())
}

async fn get(
    client: &reqwest::Client,
    endpoint: &str,
    params: &[(&str, String)],
) -> Result<Option<String>, String> {
    let response = client
        .get(format!("{LRCLIB}/{endpoint}"))
        .query(params)
        .send()
        .await
        .map_err(|_| "Lyrics service could not be reached. Check your connection.".to_string())?;
    match response.status().as_u16() {
        200 => response.text().await.map(Some).map_err(|e| e.to_string()),
        404 => Ok(None),
        429 | 503 => Err("Lyrics service is busy. Try again in a little while.".into()),
        code => Err(format!("Lyrics lookup failed ({code}). Try again later.")),
    }
}

async fn search(
    client: &reqwest::Client,
    params: &[(&str, String)],
) -> Result<Vec<Record>, String> {
    Ok(match get(client, "search", params).await? {
        Some(body) => serde_json::from_str(&body).unwrap_or_default(),
        None => Vec::new(),
    })
}

async fn lookup(
    title_raw: &str,
    artist_raw: &str,
    album: &str,
    duration: Option<f64>,
) -> Result<Option<String>, String> {
    let original = title_raw.trim();
    if original.is_empty() {
        return Err("Track title is needed to search for lyrics.".into());
    }
    let (head, hints) = split_segments(original);
    let title = strip_decorations(&head);
    let title = if title.is_empty() {
        original.to_owned()
    } else {
        title
    };
    let artist = clean_artist(artist_raw);
    let artist = if looks_like_publisher(&artist) {
        String::new()
    } else {
        artist
    };
    let duration = duration
        .filter(|d| (1.0..=3600.0).contains(d))
        .map(f64::round);
    let client = reqwest::Client::builder()
        .user_agent(USER_AGENT)
        .timeout(Duration::from_secs(12))
        .build()
        .map_err(|e| e.to_string())?;

    if known_artist(&artist) {
        let mut exact = vec![
            ("track_name", original.to_owned()),
            ("artist_name", artist.clone()),
        ];
        if !album.trim().is_empty() && !album.eq_ignore_ascii_case("unknown album") {
            exact.push(("album_name", album.trim().to_owned()));
        }
        if let Some(d) = duration {
            exact.push(("duration", format!("{d}")));
        }
        if let Some(body) = get(&client, "get", &exact).await? {
            if let Ok(record) = serde_json::from_str::<Record>(&body) {
                if !record.instrumental {
                    if let Some(found) = record.lyrics() {
                        return Ok(Some(found));
                    }
                }
            }
        }
    }
    let mut params = vec![("track_name", title.clone())];
    if known_artist(&artist) {
        params.push(("artist_name", artist.clone()));
    }
    let results = search(&client, &params).await?;
    if let Some(found) = select_best(&results, &title, &artist, duration).and_then(Record::lyrics) {
        return Ok(Some(found));
    }
    if known_artist(&artist) && duration.is_some() {
        let results = search(&client, &[("track_name", title.clone())]).await?;
        if let Some(found) = select_best(&results, &title, "", duration).and_then(Record::lyrics) {
            return Ok(Some(found));
        }
    }
    // Last resort: free-text query for "artist title" (helps with swapped tags).
    let q = format!(
        "{} {}",
        if known_artist(&artist) {
            artist.as_str()
        } else {
            ""
        },
        title
    );
    let results = search(&client, &[("q", q.trim().to_owned())]).await?;
    if let Some(found) = select_best(&results, &title, &artist, duration).and_then(Record::lyrics) {
        return Ok(Some(found));
    }
    // Label uploads ("Sony Music South") hide the artist inside the title's
    // credit segments; try each one as the artist, still requiring a title,
    // artist and duration match.
    for hint in hints
        .iter()
        .filter(|h| normalize(h) != normalize(&title))
        .take(5)
    {
        let results = search(&client, &[("q", format!("{title} {hint}"))]).await?;
        if let Some(found) = select_best(&results, &title, hint, duration).and_then(Record::lyrics)
        {
            return Ok(Some(found));
        }
    }
    Ok(None)
}

/// Find synchronized lyrics online for a library track and cache them locally.
#[tauri::command]
pub async fn find_online_lyrics(
    state: State<'_, AppState>,
    path: String,
    title: String,
    artist: String,
    album: String,
    duration: Option<f64>,
) -> Result<Option<String>, String> {
    let found = lookup(&title, &artist, &album, duration).await?;
    if let Some(text) = &found {
        if !path.is_empty() {
            let target = cache_path(&state.store.root, &path);
            if let Some(parent) = target.parent() {
                let _ = tokio::fs::create_dir_all(parent).await;
            }
            let _ = tokio::fs::write(&target, text).await;
        }
    }
    Ok(found)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(id: i64, title: &str, artist: &str, duration: f64, synced: bool) -> Record {
        Record {
            id,
            track_name: Some(title.into()),
            artist_name: Some(artist.into()),
            duration: Some(duration),
            synced_lyrics: synced.then(|| "[00:01.00]hello".into()),
            plain_lyrics: Some("hello".into()),
            ..Default::default()
        }
    }

    #[test]
    fn strips_youtube_decorations() {
        assert_eq!(
            strip_decorations("Believer (Official Music Video) [4K]"),
            "Believer"
        );
        assert_eq!(strip_decorations("Song Name (Lyric Video)"), "Song Name");
        assert_eq!(strip_decorations("Song (Acoustic)"), "Song (Acoustic)");
        assert_eq!(clean_artist("ImagineDragons - Topic"), "ImagineDragons");
    }

    #[test]
    fn keeps_indic_letters_when_normalizing() {
        assert_eq!(normalize("கண்ணே கலைமானே (Official)"), "கண்ணே கலைமானே");
        assert!(looks_like_publisher("Sony Music South"));
        assert!(!looks_like_publisher("Imagine Dragons"));
    }

    #[test]
    fn selects_matching_record_and_rejects_wrong_song() {
        let records = vec![
            record(1, "Believer", "Imagine Dragons", 204.0, true),
            record(2, "Thunder", "Imagine Dragons", 187.0, true),
        ];
        let best = select_best(&records, "Believer", "Imagine Dragons", Some(204.0)).unwrap();
        assert_eq!(best.id, 1);
        assert!(select_best(&records, "Bohemian Rhapsody", "Queen", Some(354.0)).is_none());
    }

    #[test]
    fn prefers_synced_on_near_tie() {
        let records = vec![
            record(1, "Believer", "Imagine Dragons", 204.0, false),
            record(2, "Believer", "Imagine Dragons", 204.0, true),
        ];
        assert_eq!(
            select_best(&records, "Believer", "Imagine Dragons", Some(204.0))
                .unwrap()
                .id,
            2
        );
    }

    #[test]
    fn splits_youtube_credit_segments() {
        let (head, hints) = split_segments(
            "Aeroplane Lyric Video ｜ SCENE ｜ Suriya | Sushin Shyam | Sony Music South",
        );
        assert_eq!(strip_decorations(&head), "Aeroplane");
        assert_eq!(hints, vec!["SCENE", "Suriya", "Sushin Shyam"]);
        let records = vec![
            record(1, "Aeroplane", "Red Hot Chili Peppers", 285.0, true),
            record(2, "Aeroplane", "Sushin Shyam", 147.0, true),
        ];
        assert!(select_best(&records, "Aeroplane", "Suriya", Some(151.0)).is_none());
        assert_eq!(
            select_best(&records, "Aeroplane", "Sushin Shyam", Some(151.0))
                .unwrap()
                .id,
            2
        );
    }

    #[test]
    fn requires_exact_title_without_artist() {
        let records = vec![record(1, "Believer Live", "Imagine Dragons", 204.0, true)];
        assert!(select_best(&records, "Believer", "", Some(204.0)).is_none());
    }
}

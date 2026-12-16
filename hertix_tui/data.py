"""Library persistence, ffprobe metadata scanning, LRC lyrics, and ZIP archive import."""

import json
import os
import pathlib
import re
import shutil
import subprocess
import time
import uuid
import zipfile

HERTIX_DIR  = pathlib.Path(__file__).resolve().parent.parent
DATA_DIR    = pathlib.Path.home() / ".local" / "share" / "hertix-tui"
DATA_FILE   = pathlib.Path(os.environ.get("HERTIX_TUI_LIBRARY", str(DATA_DIR / "hertix-tui-library.json")))
IMPORTS_DIR = pathlib.Path(os.environ.get("HERTIX_TUI_IMPORTS", str(DATA_DIR / "imports")))

AUDIO_EXTS = {".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma", ".webm"}
LYRIC_EXTS = {".lrc", ".txt"}

REPEAT_OFF   = 0
REPEAT_ONE   = 1
REPEAT_ALL   = 2
REPEAT_LABEL = {0: "Off", 1: "One", 2: "All"}
REPEAT_ICON  = {0: "   ", 1: "R:1", 2: "R:A"}

SPEEDS    = ["0.5", "0.75", "1.0", "1.25", "1.5", "1.75", "2.0"]
SKIP_OPTS = [5, 10, 15, 30, 60]
SORT_OPTS = ["Recently Added", "Title A-Z", "Artist", "Album", "Duration", "Play Count"]
SLEEP_OPTS = [
    ("10 min",          10 * 60),
    ("15 min",          15 * 60),
    ("30 min",          30 * 60),
    ("45 min",          45 * 60),
    ("60 min",          60 * 60),
    ("End of track",    -1),
    ("End of playlist", -2),
]

EQ_PRESETS = {
    "Flat":       "",
    "Bass Boost": "lavfi=[bass=g=6:f=90:w=0.6]",
    "Vocal":      "lavfi=[equalizer=f=1000:t=q:w=1:g=4,equalizer=f=3000:t=q:w=1:g=3]",
    "Treble":     "lavfi=[equalizer=f=6000:t=q:w=1:g=5,equalizer=f=10000:t=q:w=1:g=4]",
    "Rock":       "lavfi=[bass=g=4:f=100:w=0.6,equalizer=f=1000:t=q:w=1:g=-2,equalizer=f=6000:t=q:w=1:g=4]",
    "Jazz":       "lavfi=[bass=g=3:f=100:w=0.6,equalizer=f=2000:t=q:w=1:g=2,equalizer=f=5000:t=q:w=1:g=3]",
    "Pop":        "lavfi=[bass=g=3:f=90:w=0.6,equalizer=f=1500:t=q:w=1:g=3,equalizer=f=8000:t=q:w=1:g=2]",
    "Classical":  "lavfi=[bass=g=2:f=80:w=0.6,equalizer=f=4000:t=q:w=1:g=3]",
}
EQ_PRESET_NAMES = list(EQ_PRESETS.keys())

ZIP_MAX_ENTRIES     = 2000
ZIP_MAX_FILE_BYTES  = 512 * 1024 * 1024
ZIP_MAX_TOTAL_BYTES = 2 * 1024 * 1024 * 1024

TAB_HOME      = 0
TAB_DOWNLOADS = 1
TAB_LIBRARY   = 2
TAB_QUEUE     = 3
TAB_SETTINGS  = 4
TAB_NAMES     = ["Home", "Downloads", "Library", "Queue", "Settings"]
TAB_ICONS     = ["\uf015", "\uf019", "\uf001", "\uf0cb", "\uf013"]

AUDIO_FORMATS   = ["mp3", "m4a", "opus", "flac"]
AUDIO_QUALITIES = ["320", "256", "192", "128", "best"]
VIDEO_QUALITIES = ["best", "1080", "720", "480", "360"]

ALBUM_ARTIST_SEP = "\x1f"


def default_settings() -> dict:
    return {
        "speed": 1.0,
        "skipForward": 10,
        "skipBackward": 10,
        "autoNext": True,
        "rememberPosition": True,
        "restoreTrack": True,
        "equalizer": False,
        "preset": "Flat",
        "bass": 0,
        "theme": "auto",
        "onlineLyrics": True,
        "crossfade": 0,
        "downloadDir": str(pathlib.Path.home() / "Music" / "Hertix"),
        "audioFormat": "mp3",
        "audioQuality": "320",
        "videoQuality": "720",
        "dlConcurrency": 2,
        "autoAdd": True,
        "autoPlaylist": True,
        "autoPlayDownload": False,
        "preserveOrder": True,
        "autoZip": False,
        "embedMetadata": True,
        "embedThumbnail": True,
    }


def empty_library() -> dict:
    return {
        "version": 2,
        "tracks": [],
        "playlists": [],
        "favorites": [],
        "hidden": [],
        "history": {},
        "queue": [],
        "queueIndex": 0,
        "position": 0,
        "repeat": REPEAT_OFF,
        "shuffle": False,
        "volume": 80,
        "settings": default_settings(),
        "sleepMode": "Off",
        "sleepDeadline": 0.0,
    }


def load_library() -> dict:
    if DATA_FILE.exists():
        try:
            raw = json.loads(DATA_FILE.read_text(encoding="utf-8"))
            lib = empty_library()
            lib.update(raw)
            lib["settings"] = {**default_settings(), **lib.get("settings", {})}
            live_tracks = []
            for t in lib["tracks"]:
                exists = pathlib.Path(t["path"]).exists()
                # Repair tracks previously mis-tagged with embedded cover stream title ("Album cover")
                if exists and t.get("title", "").lower() in ("album cover", "cover (front)", "cover"):
                    repaired = make_track(t["path"])
                    t["title"] = repaired["title"]
                    if repaired.get("artist") != "Unknown artist":
                        t["artist"] = repaired["artist"]
                    if repaired.get("album") != "Unknown album":
                        t["album"] = repaired["album"]
                t["available"] = exists
                live_tracks.append(t)
            lib["tracks"] = live_tracks
            known_ids = {t["id"] for t in live_tracks}
            avail_ids = {t["id"] for t in live_tracks if t.get("available", True)}
            old_q = lib["queue"]
            old_idx = lib["queueIndex"]
            cur_id = old_q[old_idx] if 0 <= old_idx < len(old_q) else None
            valid_q = [i for i in old_q if i in avail_ids]
            before = sum(1 for i in old_q[:max(0, old_idx)] if i in avail_ids)
            lib["queue"] = valid_q
            lib["queueIndex"] = before if cur_id in avail_ids else min(before, max(0, len(valid_q) - 1))
            lib["favorites"] = [i for i in lib["favorites"] if i in known_ids]
            lib["playlists"] = [
                {**p, "tracks": [x for x in p["tracks"] if x in known_ids]}
                for p in lib["playlists"]
            ]
            if lib.get("sleepDeadline", 0.0) > 0 and time.time() >= lib["sleepDeadline"]:
                lib["sleepMode"] = "Off"
                lib["sleepDeadline"] = 0.0
            return lib
        except Exception:
            pass
    return empty_library()


def save_library(lib: dict):
    try:
        DATA_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp = DATA_FILE.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(lib, indent=2), encoding="utf-8")
        tmp.replace(DATA_FILE)
    except Exception:
        pass


def album_group_key(track: dict) -> str:
    return f"{track.get('album', 'Unknown album')}{ALBUM_ARTIST_SEP}{track.get('artist', 'Unknown artist')}"


def album_group_title(key: str) -> str:
    return key.split(ALBUM_ARTIST_SEP, 1)[0]


def album_group_artist(key: str) -> str:
    parts = key.split(ALBUM_ARTIST_SEP, 1)
    return parts[1] if len(parts) > 1 else ""


def _read_sidecar_lyrics(audio_path: pathlib.Path) -> str:
    for ext in (".lrc", ".txt"):
        cand = audio_path.with_suffix(ext)
        if cand.is_file():
            try:
                return cand.read_text(encoding="utf-8", errors="ignore").strip()
            except Exception:
                pass
    return ""


def make_track(path: str) -> dict:
    p = pathlib.Path(path).resolve()
    title   = p.stem
    artist  = "Unknown artist"
    album   = "Unknown album"
    dur_ms  = 0
    bitrate = 0
    size_b  = p.stat().st_size if p.exists() else 0
    fmt     = p.suffix.lstrip(".").upper()
    lyrics  = _read_sidecar_lyrics(p)
    try:
        r = subprocess.run(
            ["ffprobe", "-v", "quiet", "-print_format", "json",
             "-show_format", "-show_streams", str(p)],
            capture_output=True, text=True, timeout=5
        )
        if r.returncode == 0:
            meta = json.loads(r.stdout)
            fmt_info = meta.get("format", {})
            tags = dict(fmt_info.get("tags", {}))
            # Only pull missing tags from audio streams; ignore attached-pic image stream tags ("Album cover")
            for st in meta.get("streams", []):
                if st.get("codec_type") == "audio" and st.get("tags"):
                    for k, v in st["tags"].items():
                        tags.setdefault(k, v)
            tags_lower = {str(k).lower(): str(v) for k, v in tags.items() if v}

            def tag(*keys):
                for k in keys:
                    if k.lower() in tags_lower:
                        return tags_lower[k.lower()].strip()
                return ""

            title  = tag("title") or title
            artist = tag("artist", "album_artist", "albumartist") or artist
            album  = tag("album") or album
            if not lyrics:
                lyrics = tag("lyrics", "unsyncedlyrics", "lyrics-eng")
            d = fmt_info.get("duration")
            if d:
                dur_ms = int(float(d) * 1000)
            b = fmt_info.get("bit_rate")
            if b:
                bitrate = int(b)
    except Exception:
        pass
    tid = str(uuid.uuid5(uuid.NAMESPACE_URL, p.as_uri()))
    return {
        "id":         tid,
        "path":       str(p),
        "title":      title,
        "artist":     artist,
        "album":      album,
        "filename":   p.name,
        "durationMs": dur_ms,
        "bytes":      size_b,
        "bitrate":    bitrate,
        "format":     fmt,
        "folder":     str(p.parent),
        "lyrics":     lyrics,
        "available":  True,
        "added":      int(time.time()),
        "downloadId": None,
    }


def merge_tracks(existing: list, incoming: list) -> list:
    by_id = {t["id"]: dict(t) for t in existing}
    for tr in incoming:
        prev = by_id.get(tr["id"])
        if prev is None:
            by_id[tr["id"]] = tr
        else:
            merged = dict(tr)
            merged["added"] = prev.get("added", tr["added"])
            if prev.get("lyrics"):
                merged["lyrics"] = prev["lyrics"]
            by_id[tr["id"]] = merged
    return list(by_id.values())


def scan_path(root: str, existing_paths: set) -> list:
    found = []
    p = pathlib.Path(root).expanduser()
    if not p.exists():
        return found
    p = p.resolve()
    if p.is_file() and p.suffix.lower() in AUDIO_EXTS:
        if str(p) not in existing_paths:
            found.append(make_track(str(p)))
    elif p.is_dir():
        for dirpath, _, filenames in os.walk(p):
            for fn in sorted(filenames):
                fp = pathlib.Path(dirpath) / fn
                if fp.suffix.lower() in AUDIO_EXTS and str(fp) not in existing_paths:
                    found.append(make_track(str(fp)))
    return found


def safe_archive_target(root: pathlib.Path, name: str) -> pathlib.Path:
    if not name or name.startswith("/") or "\\" in name or re.match(r"^[A-Za-z]:", name):
        raise ValueError("Unsafe archive path")
    root_real = root.resolve()
    target = (root_real / name).resolve()
    if root_real not in target.parents:
        raise ValueError("Archive path escapes destination")
    return target


def import_zip_archive(zip_path: pathlib.Path, existing_paths: set) -> list:
    dest = IMPORTS_DIR / f"{zip_path.stem}-{int(time.time())}"
    dest.mkdir(parents=True, exist_ok=True)
    extracted_audio = []
    try:
        with zipfile.ZipFile(zip_path, "r") as zf:
            infos = zf.infolist()
            if len(infos) > ZIP_MAX_ENTRIES:
                raise ValueError(f"ZIP exceeds max {ZIP_MAX_ENTRIES} entries")
            total_bytes = 0
            seen_targets = set()
            for info in infos:
                if info.is_dir():
                    continue
                if info.file_size > ZIP_MAX_FILE_BYTES:
                    raise ValueError("ZIP entry exceeds size limit")
                total_bytes += info.file_size
                if total_bytes > ZIP_MAX_TOTAL_BYTES:
                    raise ValueError("ZIP expanded size exceeds limit")
                target = safe_archive_target(dest, info.filename)
                if target in seen_targets or target.exists():
                    raise ValueError("Duplicate archive entry")
                seen_targets.add(target)
                ext = target.suffix.lower()
                if ext in AUDIO_EXTS or ext in LYRIC_EXTS:
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with zf.open(info, "r") as src, open(target, "wb") as dst:
                        shutil.copyfileobj(src, dst)
                    if ext in AUDIO_EXTS and str(target) not in existing_paths:
                        extracted_audio.append(target)
        tracks = [make_track(str(p)) for p in sorted(extracted_audio)]
        if not tracks:
            shutil.rmtree(dest, ignore_errors=True)
        return tracks
    except Exception:
        shutil.rmtree(dest, ignore_errors=True)
        raise


def fmt_dur(secs) -> str:
    if secs is None or secs < 0:
        return "00:00"
    s = int(secs)
    return f"{s // 60:02d}:{s % 60:02d}"


def fmt_ms(ms) -> str:
    if not ms or ms <= 0:
        return "--:--"
    return fmt_dur(ms / 1000.0)


def fmt_bytes(b: int) -> str:
    if b < 1024:
        return f"{b} B"
    if b < 1024 * 1024:
        return f"{b / 1024:.1f} KB"
    if b < 1024 * 1024 * 1024:
        return f"{b / (1024 * 1024):.1f} MB"
    return f"{b / (1024 * 1024 * 1024):.2f} GB"


def parse_lrc(text: str) -> list:
    tag = re.compile(r"\[(\d+):(\d{2})(?:[.:](\d{1,3}))?\]")
    lines = []
    for line in text.splitlines():
        matches = list(tag.finditer(line))
        if not matches:
            continue
        clean = tag.sub("", line).strip()
        for m in matches:
            frac = int((m.group(3) or "0").ljust(3, "0")[:3])
            ms   = int(m.group(1)) * 60000 + int(m.group(2)) * 1000 + frac
            lines.append((ms, clean))
    return sorted(lines, key=lambda x: x[0])

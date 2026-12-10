"""YouTube Music discovery, yt-dlp URL analysis, and concurrent download manager."""

import json
import os
import pathlib
import queue as pyqueue
import re
import shutil
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile

from .data import DATA_DIR, HERTIX_DIR, fmt_dur

DOWNLOADS_FILE = pathlib.Path(
    os.environ.get("HERTIX_TUI_DOWNLOADS", str(HERTIX_DIR / "hertix-tui-downloads.json"))
)

YTM_PARAMS = {
    "songs":     "EgWKAQIIAWoKEAkQChAFEAMQBA==",
    "videos":    "EgWKAQIQAWoKEAkQChAFEAMQBA==",
    "playlists": "EgWKAQIoAWoKEAkQChAFEAMQBA==",
    "all":       None,
}

SEARCH_FILTERS = ["songs", "videos", "playlists", "all"]


def valid_youtube_url(raw: str) -> str:
    """Validate an HTTPS YouTube / YouTube Music URL (mirrors Android Models.kt)."""
    text = raw.strip()
    parsed = urllib.parse.urlparse(text)
    if parsed.scheme != "https":
        raise ValueError("Enter a full YouTube URL starting with https://")
    host = (parsed.hostname or "").lower()
    if not (host == "youtu.be" or host == "youtube.com" or host.endswith(".youtube.com")):
        raise ValueError("Use a youtube.com or youtu.be HTTPS link.")
    if parsed.username or parsed.password or (parsed.port not in (None, 443)):
        raise ValueError("This YouTube link is not supported.")
    return text


def playlist_entry_key(url: str) -> str:
    parsed = urllib.parse.urlparse(url.strip())
    qs = urllib.parse.parse_qs(parsed.query)
    if "v" in qs and qs["v"]:
        return qs["v"][0]
    tail = parsed.path.rstrip("/").rsplit("/", 1)[-1]
    if re.fullmatch(r"[A-Za-z0-9_-]{11}", tail):
        return tail
    return url.strip().rstrip("/")


# ══════════════════════════════════════════════════ YouTube Music Search ══

def _renderer_text(obj) -> str:
    if not isinstance(obj, dict):
        return ""
    st = obj.get("simpleText")
    if st:
        return str(st)
    runs = obj.get("runs")
    if isinstance(runs, list):
        return "".join(str(r.get("text", "")) for r in runs if isinstance(r, dict))
    return ""


def _collect_objects(node, key: str, out: list):
    if isinstance(node, dict):
        if key in node and isinstance(node[key], dict):
            out.append(node[key])
        for v in node.values():
            _collect_objects(v, key, out)
    elif isinstance(node, list):
        for item in node:
            _collect_objects(item, key, out)


def _find_first_str(node, key: str) -> str:
    if isinstance(node, dict):
        val = node.get(key)
        if isinstance(val, str) and val and val != "null":
            return val
        for v in node.values():
            found = _find_first_str(v, key)
            if found:
                return found
    elif isinstance(node, list):
        for item in node:
            found = _find_first_str(item, key)
            if found:
                return found
    return ""


def _parse_ytm_results(root: dict, req_type: str) -> list:
    renderers = []
    _collect_objects(root, "musicResponsiveListItemRenderer", renderers)
    seen = set()
    results = []
    for row in renderers:
        cols = row.get("flexColumns") or []
        texts = []
        for col in cols:
            if not isinstance(col, dict):
                continue
            r = col.get("musicResponsiveListItemFlexColumnRenderer", {})
            t = _renderer_text(r.get("text"))
            if t:
                texts.append(t.strip())
        title = texts[0] if texts else ""
        browse = _find_first_str(row.get("navigationEndpoint", {}), "browseId")
        pid = browse.removeprefix("VL") if browse.startswith("VL") else ""
        vid = _find_first_str(row, "videoId") if not pid else ""
        if not pid and not vid:
            pid = _find_first_str(row, "playlistId").removeprefix("VL")
        if pid:
            rid, rtype = pid, "playlist"
            url = f"https://www.youtube.com/playlist?list={pid}"
        elif vid:
            rid, rtype = vid, "video"
            url = f"https://www.youtube.com/watch?v={vid}"
        else:
            continue
        if not title or rid in seen:
            continue
        if req_type == "playlists" and rtype != "playlist":
            continue
        if req_type in ("songs", "videos") and rtype != "video":
            continue
        seen.add(rid)

        dur_s = 0
        for txt in texts[1:]:
            m = re.search(r"(?:^|[·•])\s*(\d{1,2}):(\d{2})\s*$", txt)
            if m:
                dur_s = int(m.group(1)) * 60 + int(m.group(2))
                break

        channel = ""
        if len(texts) > 1:
            parts = [p.strip() for p in re.split(r"[·•]", texts[1]) if p.strip()]
            # Drop leading type labels like "Song" / "Video" and trailing durations
            parts = [p for p in parts if not re.fullmatch(r"\d{1,2}:\d{2}", p)
                     and p.lower() not in ("song", "video", "playlist", "album")]
            if parts:
                channel = parts[0]

        results.append({
            "id": rid,
            "type": rtype,
            "title": title,
            "channel": channel or "YouTube",
            "url": url,
            "duration": dur_s,
            "playlist": rtype == "playlist",
            "count": 0,
            "entries": [],
            "qualities": [],
        })
    return results


def _ytm_search_http(query: str, kind: str = "songs") -> list:
    version = "1.20250101.01.00"
    payload = {
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": version,
                "hl": "en",
                "gl": "US",
            },
            "user": {"lockedSafetyMode": False},
            "request": {"useSsl": True},
        },
        "query": query,
    }
    params = YTM_PARAMS.get(kind)
    if params:
        payload["params"] = params

    endpoint = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    body = json.dumps(payload).encode("utf-8")
    if shutil.which("curl"):
        result = subprocess.run(
            ["curl", "--silent", "--show-error", "--fail", "--compressed", "--max-time", "9",
             "--header", "Content-Type: application/json", "--data-binary", "@-", endpoint],
            input=body, capture_output=True, timeout=10,
        )
        if result.returncode:
            raise OSError("YouTube Music search did not respond.")
        data = json.loads(result.stdout)
    else:
        req = urllib.request.Request(endpoint, data=body, headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=6) as resp:
            data = json.load(resp)
    return _parse_ytm_results(data, kind)


def _search_youtube_videos(query: str, limit: int = 12) -> list:
    r = subprocess.run(
        ["yt-dlp", "--ignore-config", "--socket-timeout", "5", "--retries", "0",
         "--extractor-retries", "0", "--flat-playlist", "--dump-single-json",
         f"ytsearch{limit}:{query}"],
        capture_output=True, text=True, timeout=10,
    )
    if r.returncode != 0:
        raise RuntimeError(r.stderr.strip() or "YouTube search failed")
    meta = json.loads(r.stdout)
    out = []
    for e in meta.get("entries") or []:
        if not isinstance(e, dict):
            continue
        vid = e.get("id") or ""
        url = e.get("webpage_url") or e.get("url") or ""
        if url and not url.startswith("http") and vid:
            url = f"https://www.youtube.com/watch?v={vid}"
        if not url:
            continue
        out.append({
            "id": vid or url,
            "type": "video",
            "title": e.get("title") or "Untitled",
            "channel": e.get("channel") or e.get("uploader") or "YouTube",
            "url": url,
            "duration": int(e.get("duration") or 0),
            "playlist": False,
            "count": 1,
            "entries": [],
            "qualities": [],
        })
    return out


def _search_videos(query):
    finished = pyqueue.Queue()

    def work(search):
        try:
            finished.put(search(query))
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
            finished.put(None)

    for search in (_search_youtube_videos, lambda text: _ytm_search_http(text, "videos")):
        threading.Thread(target=work, args=(search,), daemon=True).start()
    deadline = time.monotonic() + 10
    reached_provider = False
    for _ in range(2):
        try:
            result = finished.get(timeout=max(0, deadline - time.monotonic()))
        except pyqueue.Empty:
            break
        if result:
            return result
        reached_provider |= result is not None
    if reached_provider:
        return []
    raise RuntimeError("YouTube search did not respond.")


def search_youtube(query: str, kind: str = "songs") -> list:
    clean = re.sub(r"\s+", " ", query.strip())[:100]
    if len(clean) < 2:
        raise ValueError("Enter at least 2 characters to search.")
    if kind == "videos":
        return _search_videos(clean)
    try:
        res = _ytm_search_http(clean, kind)
        if res or kind == "playlists":
            return res
    except (OSError, ValueError, subprocess.SubprocessError):
        if kind == "playlists":
            raise
    return _search_youtube_videos(clean)


def analyze_url(raw_url: str) -> dict:
    """Inspect a YouTube video or playlist URL via yt-dlp without downloading."""
    url = valid_youtube_url(raw_url)
    r = subprocess.run(
        ["yt-dlp", "--ignore-config", "--socket-timeout", "8", "--retries", "1",
         "--extractor-retries", "1", "--flat-playlist", "--dump-single-json",
         "--skip-download", url],
        capture_output=True, text=True, timeout=30,
    )
    if r.returncode != 0:
        raise RuntimeError(r.stderr.strip().splitlines()[-1] if r.stderr else "Could not analyze URL")
    data = json.loads(r.stdout)
    raw_entries = data.get("entries")
    entries = []
    if isinstance(raw_entries, list):
        for e in raw_entries:
            if not isinstance(e, dict):
                continue
            eid = e.get("id") or ""
            eurl = e.get("webpage_url") or e.get("url") or ""
            if eurl and not eurl.startswith("http") and eid:
                eurl = f"https://www.youtube.com/watch?v={eid}"
            if not eurl:
                continue
            entries.append({
                "id": eid or eurl,
                "url": eurl,
                "title": e.get("title") or "Untitled",
                "channel": e.get("channel") or e.get("uploader") or data.get("channel") or "",
                "duration": int(e.get("duration") or 0),
                "playlist": False,
                "entries": [],
                "qualities": [],
                "count": 1,
            })

    heights = sorted({
        int(f["height"])
        for f in (data.get("formats") or [])
        if isinstance(f, dict) and isinstance(f.get("height"), int) and f["height"] > 0
    }, reverse=True)

    is_pl = bool(entries) or data.get("_type") == "playlist"
    return {
        "id": data.get("id") or url,
        "url": data.get("webpage_url") or url,
        "title": data.get("title") or "YouTube Media",
        "channel": data.get("channel") or data.get("uploader") or "YouTube",
        "duration": int(data.get("duration") or 0),
        "playlist": is_pl,
        "entries": entries,
        "qualities": heights,
        "count": len(entries) if is_pl else 1,
    }


# ══════════════════════════════════════════════════ Download Manager ══

class DownloadManager:
    """
    Bounded concurrent yt-dlp downloader with pause/cancel/resume/retry,
    real-time progress parsing, playlist ZIP packaging, and library import hooks.
    """

    def __init__(self, get_settings):
        self._get_settings = get_settings
        self._lock = threading.RLock()
        self._items = self._load()
        self._procs = {}          # job_id -> Popen
        self._active = set()      # active job_ids
        self._stop = False
        self.events = pyqueue.SimpleQueue()  # ("completed", job_dict, saved_paths)
        self._cond = threading.Condition(self._lock)
        self._worker = threading.Thread(target=self._scheduler_loop, daemon=True)
        self._worker.start()

    def _load(self) -> list:
        if DOWNLOADS_FILE.exists():
            try:
                raw = json.loads(DOWNLOADS_FILE.read_text(encoding="utf-8"))
                if isinstance(raw, list):
                    for it in raw:
                        if it.get("state") in ("Downloading", "Processing", "Zipping"):
                            it["state"] = "Paused"
                            it["line"] = "Interrupted - resume to continue"
                    return raw
            except Exception:
                pass
        return []

    def _save_locked(self):
        try:
            DOWNLOADS_FILE.parent.mkdir(parents=True, exist_ok=True)
            tmp = DOWNLOADS_FILE.with_suffix(".json.tmp")
            tmp.write_text(json.dumps(self._items, indent=2), encoding="utf-8")
            tmp.replace(DOWNLOADS_FILE)
        except Exception:
            pass

    def items(self) -> list:
        with self._lock:
            return [dict(it) for it in self._items]

    def stop(self):
        with self._lock:
            self._stop = True
            for proc in list(self._procs.values()):
                try:
                    proc.terminate()
                except Exception:
                    pass
            self._cond.notify_all()

    def enqueue(
        self,
        media: dict,
        audio: bool = True,
        quality: str = "320",
        audio_format: str = "mp3",
        create_playlist: bool = True,
        playlist_name: str = "",
        auto_zip: bool = False,
        install_to_library: bool = False,
    ) -> str:
        opts = dict(self._get_settings())
        job_id = str(uuid.uuid4())
        item = {
            "id": job_id,
            "media": media,
            "audio": bool(audio),
            "quality": str(quality),
            "audioFormat": str(audio_format),
            "createPlaylist": bool(create_playlist),
            "installToLibrary": bool(install_to_library),
            "playlistName": (playlist_name or media.get("title") or "YouTube Playlist").strip(),
            "autoZip": bool(auto_zip),
            "downloadDir": opts.get("downloadDir") or str(pathlib.Path.home() / "Music" / "Hertix"),
            "preserveOrder": bool(opts.get("preserveOrder", True)),
            "embedMetadata": bool(opts.get("embedMetadata", True)),
            "embedThumbnail": bool(opts.get("embedThumbnail", True)),
            "created": int(time.time()),
            "state": "Queued",
            "progress": 0.0,
            "eta": "",
            "speed": "",
            "sizeStr": "",
            "line": "Queued for download",
            "error": "",
            "files": [],
            "zipPath": "",
            "completedEntryIds": [],
            "failedEntryIds": [],
        }
        with self._lock:
            self._items.insert(0, item)
            self._save_locked()
            self._cond.notify_all()
        return job_id

    def pause(self, job_id: str):
        with self._lock:
            for it in self._items:
                if it["id"] == job_id and it["state"] in ("Queued", "Downloading", "Processing", "Zipping"):
                    it["state"] = "Paused"
                    it["line"] = "Paused - press Space or [r] to resume"
                    proc = self._procs.get(job_id)
                    if proc:
                        try:
                            proc.terminate()
                        except Exception:
                            pass
                    self._save_locked()
                    break

    def cancel(self, job_id: str):
        with self._lock:
            for it in self._items:
                if it["id"] == job_id and it["state"] not in ("Completed", "Cancelled"):
                    it["state"] = "Cancelled"
                    it["line"] = "Download cancelled"
                    proc = self._procs.get(job_id)
                    if proc:
                        try:
                            proc.terminate()
                        except Exception:
                            pass
                    self._save_locked()
                    break

    def resume(self, job_id: str):
        with self._lock:
            if job_id in self._active:
                return
            for it in self._items:
                if it["id"] == job_id and it["state"] in ("Paused", "Failed", "Cancelled"):
                    it["state"] = "Queued"
                    it["error"] = ""
                    it["line"] = "Queued to resume..."
                    self._save_locked()
                    self._cond.notify_all()
                    break

    def remove(self, job_id: str):
        with self._lock:
            if job_id in self._active:
                return False
            self._items = [it for it in self._items if it["id"] != job_id]
            self._save_locked()
            return True

    def clear_finished(self):
        with self._lock:
            self._items = [
                it for it in self._items
                if it["state"] not in ("Completed", "Failed", "Cancelled")
            ]
            self._save_locked()

    def _update(self, job_id: str, save: bool = True, **fields):
        with self._lock:
            for it in self._items:
                if it["id"] == job_id:
                    it.update(fields)
                    break
            if save:
                self._save_locked()

    def _get(self, job_id: str):
        with self._lock:
            for it in self._items:
                if it["id"] == job_id:
                    return dict(it)
        return None

    def _scheduler_loop(self):
        while True:
            with self._lock:
                if self._stop:
                    return
                max_conc = max(1, min(3, int(self._get_settings().get("dlConcurrency", 2))))
                started_any = False
                for it in reversed(self._items):
                    if len(self._active) >= max_conc:
                        break
                    if it["state"] == "Queued" and it["id"] not in self._active:
                        self._active.add(it["id"])
                        it["state"] = "Downloading"
                        it["line"] = "Starting yt-dlp..."
                        self._save_locked()
                        t = threading.Thread(target=self._run_job, args=(it["id"],), daemon=True)
                        t.start()
                        started_any = True
                if not started_any:
                    self._cond.wait(timeout=0.5)

    def _run_job(self, job_id: str):
        try:
            self._perform_job(job_id)
        except Exception as e:
            cur = self._get(job_id)
            if cur and cur["state"] not in ("Paused", "Cancelled"):
                self._update(job_id, state="Failed", error=str(e), line=f"Failed: {str(e)[:120]}")
        finally:
            with self._lock:
                self._procs.pop(job_id, None)
                self._active.discard(job_id)
                self._cond.notify_all()

    def _perform_job(self, job_id: str):
        job = self._get(job_id)
        if not job:
            return
        media = job["media"]
        # If media came from search without full playlist entries, resolve playlist now
        if media.get("playlist") and not media.get("entries"):
            self._update(job_id, save=False, line="Fetching playlist items...")
            media = analyze_url(media["url"])
            self._update(job_id, media=media)

        base_dir = pathlib.Path(os.path.expanduser(job["downloadDir"]))
        if media.get("playlist"):
            safe_name = re.sub(r'[\\/:*?"<>|]+', "_", job["playlistName"]).strip() or "Playlist"
            out_dir = base_dir / safe_name
        else:
            out_dir = base_dir
        out_dir.mkdir(parents=True, exist_ok=True)

        sources = media.get("entries") if media.get("playlist") else [media]
        if not sources:
            raise RuntimeError("No downloadable entries found.")

        completed_ids = set(job.get("completedEntryIds") or [])
        failed_ids = set(job.get("failedEntryIds") or [])
        saved_files = [f for f in (job.get("files") or []) if pathlib.Path(f).exists()]

        pending = []
        for idx, entry in enumerate(sources):
            ekey = playlist_entry_key(entry["url"])
            if ekey not in completed_ids:
                pending.append((idx, entry, ekey))

        total = len(sources)
        last_ui = 0.0

        for attempt_i, (orig_idx, entry, ekey) in enumerate(pending):
            cur = self._get(job_id)
            if not cur or cur["state"] in ("Paused", "Cancelled"):
                return

            prefix = f"{orig_idx + 1:03d} - " if (media.get("playlist") and job["preserveOrder"]) else ""
            out_tpl = str(out_dir / f"{prefix}%(title).120B [%(id)s].%(ext)s")

            cmd = [
                "yt-dlp",
                "--ignore-config",
                "--no-playlist",
                "--newline",
                "--continue",
                "--no-mtime",
                "--restrict-filenames",
                "--concurrent-fragments", "4",
                "--progress-template",
                "download:__HERTIX_PROG__%(progress._percent_str)s|%(progress._speed_str)s|%(progress._eta_str)s|%(progress._downloaded_bytes_str)s|%(progress._total_bytes_str)s",
                "--print", "after_move:__HERTIX_FILE__%(filepath)s",
                "--no-simulate",
                "-o", out_tpl,
            ]
            if job["audio"]:
                fmt = job.get("audioFormat") or "mp3"
                q = job.get("quality") or "320"
                aq = "0" if q == "best" else f"{q}K"
                cmd.extend(["-f", "bestaudio/best", "--extract-audio", "--audio-format", fmt, "--audio-quality", aq])
                if job.get("embedMetadata", True):
                    cmd.append("--embed-metadata")
                if job.get("embedThumbnail", True) and fmt in ("mp3", "m4a", "flac", "opus"):
                    cmd.extend(["--embed-thumbnail", "--convert-thumbnails", "jpg"])
            else:
                vq = job.get("quality") or "best"
                limit = "" if vq == "best" else f"[height<={int(vq)}]"
                cmd.extend([
                    "-f", f"bestvideo{limit}[ext=mp4]+bestaudio[ext=m4a]/best{limit}[ext=mp4]/best{limit}",
                    "--merge-output-format", "mp4",
                ])
            cmd.append(entry["url"])

            proc = subprocess.Popen(
                cmd,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                errors="ignore",
            )
            with self._lock:
                cur_state = next((it["state"] for it in self._items if it["id"] == job_id), "")
                if cur_state in ("Paused", "Cancelled"):
                    proc.terminate()
                    try:
                        proc.wait(timeout=2)
                    except Exception:
                        pass
                    return
                self._procs[job_id] = proc

            captured_path = ""
            last_err_line = ""
            assert proc.stdout is not None
            for raw_line in proc.stdout:
                line = raw_line.strip()
                if not line:
                    continue
                if line.startswith("__HERTIX_FILE__"):
                    captured_path = line[len("__HERTIX_FILE__"):].strip()
                    continue
                if "ERROR:" in line:
                    last_err_line = line

                cur = self._get(job_id)
                if cur and cur["state"] in ("Paused", "Cancelled"):
                    proc.terminate()
                    try:
                        proc.wait(timeout=2)
                    except Exception:
                        pass
                    return

                # Parse structured yt-dlp progress or regex fallback
                now = time.time()
                if line.startswith("__HERTIX_PROG__"):
                    parts = [p.strip() for p in line[len("__HERTIX_PROG__"):].split("|")]
                    pct_raw = (parts[0] if len(parts) > 0 else "0").rstrip("%").strip()
                    spd = parts[1] if len(parts) > 1 and parts[1] not in ("N/A", "Unknown B/s", "") else ""
                    eta = parts[2] if len(parts) > 2 and parts[2] not in ("N/A", "Unknown", "") else ""
                    dl_b = parts[3] if len(parts) > 3 and parts[3] not in ("N/A", "") else ""
                    tot_b = parts[4] if len(parts) > 4 and parts[4] not in ("N/A", "") else ""
                    try:
                        pct = float(pct_raw)
                    except ValueError:
                        pct = 0.0
                    overall = ((len(completed_ids) + (pct / 100.0)) / total) * 100.0
                    size_s = f"{dl_b}/{tot_b}" if (dl_b and tot_b) else (dl_b or tot_b)
                    if now - last_ui >= 0.15:
                        last_ui = now
                        pfx = f"[{len(completed_ids) + 1}/{total}] " if total > 1 else ""
                        self._update(
                            job_id, save=False,
                            state="Downloading",
                            progress=min(99.9, overall),
                            speed=spd, eta=eta, sizeStr=size_s,
                            line=f"{pfx}Downloading audio/video stream",
                        )
                    continue

                m = re.search(r"\[download\]\s+(\d+(?:\.\d+)?)%.*?at\s+(\S+).*?ETA\s+(\S+)", line)
                if m:
                    pct = float(m.group(1))
                    spd = m.group(2)
                    eta = m.group(3)
                    overall = ((len(completed_ids) + (pct / 100.0)) / total) * 100.0
                    if now - last_ui >= 0.15:
                        last_ui = now
                        pfx = f"[{len(completed_ids) + 1}/{total}] " if total > 1 else ""
                        self._update(
                            job_id, save=False,
                            state="Downloading",
                            progress=min(99.9, overall),
                            speed=spd, eta=eta,
                            line=f"{pfx}Downloading stream",
                        )
                elif "[ExtractAudio]" in line:
                    self._update(job_id, save=False, state="Processing", line="Extracting & converting audio...")
                elif "[EmbedThumbnail]" in line or "[Metadata]" in line or "ThumbnailsConvertor" in line:
                    self._update(job_id, save=False, state="Processing", line="Embedding cover art & metadata tags...")
                elif "[Merger]" in line:
                    self._update(job_id, save=False, state="Processing", line="Merging video & audio streams...")
                elif line.startswith("[youtube]") or line.startswith("[info]"):
                    self._update(job_id, save=False, state="Downloading", line="Fetching stream info from YouTube...")

            rc = proc.wait()
            cur = self._get(job_id)
            if cur and cur["state"] in ("Paused", "Cancelled"):
                return

            if rc == 0:
                if captured_path and pathlib.Path(captured_path).is_file():
                    if captured_path not in saved_files:
                        saved_files.append(captured_path)
                completed_ids.add(ekey)
                failed_ids.discard(ekey)
            else:
                failed_ids.add(ekey)
                if not media.get("playlist"):
                    raise RuntimeError(last_err_line or f"yt-dlp exited with code {rc}")

            overall_done = (len(completed_ids) / total) * 100.0
            self._update(
                job_id,
                completedEntryIds=list(completed_ids),
                failedEntryIds=list(failed_ids),
                files=saved_files,
                progress=overall_done,
                line=f"{len(completed_ids)}/{total} complete" + (f" · {len(failed_ids)} failed" if failed_ids else ""),
            )

        # Optional ZIP archive for playlist downloads
        zip_path_str = ""
        if media.get("playlist") and job.get("autoZip") and saved_files:
            self._update(job_id, state="Zipping", line="Creating ZIP archive...")
            safe_zip = re.sub(r'[\\/:*?"<>|]+', "_", job["playlistName"]).strip() or "playlist"
            zip_target = base_dir / f"{safe_zip}.zip"
            with zipfile.ZipFile(zip_target, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                for fp in saved_files:
                    p = pathlib.Path(fp)
                    if p.is_file():
                        zf.write(p, arcname=p.name)
            zip_path_str = str(zip_target)

        if failed_ids and not saved_files:
            self._update(job_id, state="Failed", error="All items failed", line="All playlist items failed")
            return

        status_line = f"Saved {len(saved_files)} file(s)" + (f" · ZIP ready" if zip_path_str else "")
        self._update(
            job_id,
            state="Completed",
            progress=100.0,
            eta="",
            speed="",
            files=saved_files,
            zipPath=zip_path_str,
            line=status_line,
        )
        final_job = self._get(job_id)
        if final_job:
            self.events.put(("completed", final_job, saved_files))

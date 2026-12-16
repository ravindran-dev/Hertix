"""Synced lyrics from LRCLIB, matched strictly like the Android app.

Only the title, artist, album and duration of a song are sent.
"""

import json
import queue
import re
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request

API = "https://lrclib.net/api"
USER_AGENT = "Hertix-TUI (https://github.com/ravindran-dev/Hertix)"
MISS_SECONDS = 600
_NOISE = {"official", "video", "audio", "lyrics", "lyric", "lyrical", "visualizer", "music", "hd",
          "4k", "remaster", "remastered", "version", "topic", "youtube", "vevo", "full", "song"}
_PUBLISHERS = ("records", "music", "official", "vevo", "topic", "entertainment", "studios", "company")


def clean_title(title: str) -> str:
    def drop(match):
        return "" if set(tokens(match.group(0))) & _NOISE else match.group(0)

    text = re.sub(r"[\(\[\{][^\)\]\}]*[\)\]\}]", drop, title)
    text = re.split(r"\s+[|｜]\s+", text)[0]
    text = re.sub(r"(?i)\b(official\s+)?(music\s+|lyrics?\s+|audio\s+)?video\b", "", text)
    return re.sub(r"\s+", " ", text).strip(" -–—") or title.strip()


def clean_artist(artist: str) -> str:
    """A channel or label name would reject every real match, so drop it."""
    text = re.sub(r"(?i)\s*-\s*topic$", "", artist or "").strip()
    low = text.lower()
    if not text or low in ("unknown artist", "unknown") or any(w in low for w in _PUBLISHERS):
        return ""
    return text


def tokens(value: str) -> list:
    # Keep combining marks: Indic scripts are unreadable to \w without them.
    text = unicodedata.normalize("NFKC", value or "").casefold()
    return "".join(c if unicodedata.category(c)[0] in "LMN" else " " for c in text).split()


def _score(want: list, got: list) -> float:
    a, b = set(want), set(got)
    if not a or not b:
        return 0.0
    return 2 * len(a & b) / (len(a) + len(b))


def select(records: list, title: str, artist: str, seconds: float):
    """Best matching lyrics text, or None. A wrong song is worse than no lyrics."""
    best = None
    for rec in records:
        text = rec.get("syncedLyrics") or rec.get("plainLyrics")
        if not text or rec.get("instrumental"):
            continue
        title_score = _score(tokens(title), tokens(clean_title(rec.get("trackName") or "")))
        artist_score = _score(tokens(artist), tokens(rec.get("artistName") or "")) if artist else 0.0
        length = float(rec.get("duration") or 0)
        delta = abs(length - seconds) if length and seconds else None
        if artist:
            ok = title_score >= 0.72 and artist_score >= 0.34 and (delta is None or delta <= 15)
        else:
            ok = title_score >= 0.85 and delta is not None and delta <= 6
        if not ok:
            continue
        rank = (bool(rec.get("syncedLyrics")), title_score + artist_score, -(delta or 99))
        if best is None or rank > best[0]:
            best = (rank, text.strip())
    return best[1] if best else None


def _get(path: str, params: dict):
    url = f"{API}/{path}?{urllib.parse.urlencode(params)}"
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return json.loads(response.read(2_000_000))
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise


def find(track: dict, get=_get):
    title = clean_title(track.get("title") or "")
    if not title:
        return None
    artist = clean_artist(track.get("artist") or "")
    seconds = (track.get("durationMs") or 0) / 1000.0
    queries = [{"track_name": title, "artist_name": artist}] if artist else []
    queries += [{"track_name": title}, {"q": f"{title} {artist}".strip()}]
    for params in queries:
        text = select(get("search", params) or [], title, artist, seconds)
        if text:
            return text
    return None


class LyricsFetcher:
    """Looks songs up in the background; results arrive on .events."""

    def __init__(self):
        self.events = queue.SimpleQueue()
        self._busy = set()
        self._misses = {}

    def busy(self, track_id: str) -> bool:
        return track_id in self._busy

    def request(self, track: dict, force: bool = False) -> bool:
        tid = track["id"]
        if tid in self._busy or (not force and time.time() - self._misses.get(tid, 0) < MISS_SECONDS):
            return False
        self._busy.add(tid)
        snapshot = dict(track)

        def work():
            text, error = None, ""
            try:
                text = find(snapshot)
                if text is None:
                    self._misses[tid] = time.time()
            except Exception:
                error = "Lyrics service could not be reached"
            self._busy.discard(tid)
            self.events.put((tid, text, error, force))

        threading.Thread(target=work, daemon=True).start()
        return True

"""Library backup in the Android app's JSON format, and song matching.

Phone and PC give the same song different IDs, so songs are matched by ID,
then title + artist + length, then file name.
"""

import json
import pathlib
import uuid

from .lyrics import clean_title, tokens

MAX_BYTES = 16 * 1024 * 1024


def _key(title: str, artist: str):
    artist = "" if (artist or "").lower() == "unknown artist" else artist
    return " ".join(tokens(clean_title(title or ""))), " ".join(tokens(artist))


class Matcher:
    def __init__(self, tracks: list):
        self.by_id = {t["id"]: t for t in tracks}
        self.by_song, self.by_title, self.by_file = {}, {}, {}
        for track in tracks:
            title, artist = _key(track.get("title"), track.get("artist"))
            self.by_song.setdefault((title, artist), []).append(track)
            self.by_title.setdefault(title, []).append(track)
            if track.get("filename"):
                self.by_file.setdefault(track["filename"].casefold(), track)

    def find(self, title="", artist="", duration_ms=0, filename="", track_id=""):
        """Local track ID for a song described elsewhere, or None."""
        if track_id in self.by_id:
            return track_id

        def close(track, slack):
            have = track.get("durationMs") or 0
            return not duration_ms or not have or abs(have - duration_ms) <= slack

        key = _key(title, artist)
        if key[0]:
            for track in self.by_song.get(key, []):
                if close(track, 5000):
                    return track["id"]
            # Different artist spelling: accept only with a near-identical length.
            for track in self.by_title.get(key[0], []):
                if duration_ms and track.get("durationMs") and close(track, 2000):
                    return track["id"]
        match = self.by_file.get((filename or "").casefold())
        return match["id"] if match else None


def export_library(lib: dict) -> dict:
    tracks = [{
        "id": t["id"], "uri": pathlib.Path(t["path"]).as_uri(), "title": t.get("title") or t.get("filename"),
        "artist": t.get("artist") or "Unknown artist", "album": t.get("album") or "Unknown album",
        "filename": t.get("filename") or "", "durationMs": int(t.get("durationMs") or 0),
        "bytes": int(t.get("bytes") or 0), "bitrate": int(t.get("bitrate") or 0),
        "format": t.get("format") or "", "added": int(t.get("added") or 0) * 1000,
        "lyrics": t.get("lyrics") or "", "folder": t.get("folder") or "",
    } for t in lib["tracks"]]
    return {
        "version": 2, "tracks": tracks,
        "playlists": [{"id": p["id"], "name": p["name"], "tracks": p["tracks"]} for p in lib["playlists"]],
        "favorites": list(lib["favorites"]),
        "history": {k: {"count": v.get("count", 0), "lastPlayed": int(v.get("lastPlayed", 0)) * 1000}
                    for k, v in lib["history"].items()},
    }


def save_backup(lib: dict, path: str) -> pathlib.Path:
    target = pathlib.Path(path).expanduser()
    if target.is_dir():
        target = target / "hertix-library.json"
    if target.exists():
        try:
            json.loads(target.read_text(encoding="utf-8"))["tracks"]
        except (OSError, ValueError, KeyError, TypeError):
            raise ValueError(f"{target.name} exists and is not a Hertix backup") from None
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + ".tmp")
    temporary.write_text(json.dumps(export_library(lib), indent=1), encoding="utf-8")
    temporary.replace(target)
    return target


def read_backup(path: str) -> dict:
    source = pathlib.Path(path).expanduser()
    if source.stat().st_size > MAX_BYTES:
        raise ValueError("Backup is too large")
    data = json.loads(source.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or data.get("version") not in (1, 2) or not isinstance(data.get("tracks"), list):
        raise ValueError("Not a Hertix library backup")
    return data


def restore_library(lib: dict, data: dict) -> dict:
    """Merge a backup into the library. Adds and updates; never removes."""
    matcher = Matcher(lib["tracks"])
    mapping, missing = {}, 0
    for track in data["tracks"]:
        local = matcher.find(track.get("title"), track.get("artist"), track.get("durationMs") or 0,
                             track.get("filename"), track.get("id"))
        if local:
            mapping[track.get("id")] = local
            mine = matcher.by_id[local]
            if track.get("lyrics") and not mine.get("lyrics"):
                mine["lyrics"] = track["lyrics"]
        else:
            missing += 1

    favorites = set(lib["favorites"])
    added_favorites = {mapping[i] for i in data.get("favorites", []) if i in mapping} - favorites
    lib["favorites"] = sorted(favorites | added_favorites)

    playlists = 0
    for incoming in data.get("playlists", []):
        name = str(incoming.get("name") or "").strip()
        songs = list(dict.fromkeys(mapping[i] for i in incoming.get("tracks", []) if i in mapping))
        if not name or not songs:
            continue
        pid = str(incoming.get("id") or uuid.uuid4())
        current = next((p for p in lib["playlists"] if p["id"] == pid), None)
        if current is None:
            lib["playlists"].append({"id": pid, "name": name, "tracks": songs})
        else:
            current["name"] = name
            current["tracks"] = songs + [i for i in current["tracks"] if i not in songs]
        playlists += 1

    for old_id, record in (data.get("history") or {}).items():
        local = mapping.get(old_id)
        if not local:
            continue
        mine = lib["history"].get(local, {"count": 0, "lastPlayed": 0})
        lib["history"][local] = {
            "count": max(mine.get("count", 0), int(record.get("count", 0))),
            "lastPlayed": max(mine.get("lastPlayed", 0), int(record.get("lastPlayed", 0)) // 1000),
        }
    return {"matched": len(mapping), "missing": missing,
            "playlists": playlists, "favorites": len(added_favorites)}

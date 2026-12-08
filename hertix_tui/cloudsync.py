"""Library sync with the same Supabase tables the Android app uses.

Pull adds the cloud's songs, favourites and playlists to this library.
Push only creates rows that do not exist yet (expected_version 0, enforced by
the server), so nothing made on the phone can be overwritten or deleted.
Network calls take a session; apply_remote() is the only part that edits the
library and runs on the caller's thread.
"""

import hashlib
import os
import pathlib
import urllib.error
import urllib.parse
import urllib.request
import uuid

from . import cloud
from .backup import Matcher
from .data import make_track, merge_tracks

ENTITIES = {"library_items": "id", "playlists": "id", "playlist_items": "id", "favorites": "library_item_id"}
MIME = {"mp3": "audio/mpeg", "m4a": "audio/mp4", "flac": "audio/flac",
        "ogg": "audio/ogg", "opus": "audio/ogg", "wav": "audio/wav"}


def _call(sess: dict, path: str, method: str = "GET", body=None):
    url, key = cloud.get_config()
    return cloud._req(f"{url}{path}", key, method, body, token=sess["access_token"])


def fetch_remote(sess: dict, call=_call) -> dict:
    remote = {}
    for entity, order in ENTITIES.items():
        rows, offset = [], 0
        while True:
            page = call(sess, f"/rest/v1/{entity}?select=*&order={order}&limit=500&offset={offset}")
            rows += page
            if len(page) < 500:
                break
            offset += 500
        remote[entity] = rows
    return remote


def download_objects(sess: dict, call=_call):
    """Fetch cloud songs not cached yet. Returns (tracks, {library_item_id: track_id})."""
    url, key = cloud.get_config()
    objects = call(sess, "/rest/v1/cloud_objects?select=*&status=eq.ready&order=id")
    cloud.CLOUD_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    tracks, attached = [], {}
    for obj in objects:
        oid = str(uuid.UUID(obj["id"]))
        name = os.path.basename(obj.get("display_name") or f"{oid}.mp3")
        safe = "".join(c if c.isalnum() or c in "._- " else "_" for c in name)[:150]
        target = cloud.CLOUD_CACHE_DIR / f"{oid}_{safe}"
        if not target.exists():
            part = target.with_name(target.name + ".part")
            try:
                quoted = urllib.parse.quote(obj["object_path"], safe="/")
                request = urllib.request.Request(
                    f"{url}/storage/v1/object/authenticated/music-private/{quoted}",
                    headers={"apikey": key, "Authorization": f"Bearer {sess['access_token']}"})
                digest, size = hashlib.sha256(), 0
                with urllib.request.urlopen(request, timeout=60) as response, open(part, "wb") as out:
                    while chunk := response.read(65536):
                        size += len(chunk)
                        if size > int(obj["bytes"]):
                            raise ValueError("size mismatch")
                        digest.update(chunk)
                        out.write(chunk)
                if size != int(obj["bytes"]) or digest.hexdigest() != obj["sha256"]:
                    raise ValueError("integrity check failed")
                part.replace(target)
            except Exception:
                part.unlink(missing_ok=True)
                continue
        track = make_track(str(target))
        tracks.append(track)
        attached[obj["library_item_id"]] = track["id"]
    return tracks, attached


def _local_ids(lib: dict, remote: dict, attached: dict) -> dict:
    """{cloud library item: local track} using known links, then song matching."""
    matcher = Matcher(lib["tracks"])
    known = dict(lib.get("cloudMap", {}))
    result = {}
    for item in remote["library_items"]:
        cid = item["id"]
        local = attached.get(cid) or known.get(cid)
        if local not in matcher.by_id:
            local = matcher.find(item.get("title"), item.get("artist"), item.get("duration_ms") or 0)
        if local:
            result[cid] = local
    return result


def apply_remote(lib: dict, remote: dict, tracks: list, attached: dict) -> dict:
    new = [t for t in tracks if t["id"] not in {x["id"] for x in lib["tracks"]}]
    lib["tracks"] = merge_tracks(lib["tracks"], new)
    links = _local_ids(lib, remote, attached)
    lib["cloudMap"] = {**lib.get("cloudMap", {}), **links}

    favorites = set(lib["favorites"])
    pulled = {links[f["library_item_id"]] for f in remote["favorites"]
              if f.get("active") and f["library_item_id"] in links} - favorites
    lib["favorites"] = sorted(favorites | pulled)

    playlist_map = lib.setdefault("cloudPlaylists", {})
    count = 0
    for row in remote["playlists"]:
        if row.get("deleted_at"):
            continue
        items = sorted((i for i in remote["playlist_items"]
                        if i["playlist_id"] == row["id"] and not i.get("deleted_at")),
                       key=lambda i: (float(i.get("position") or 0), i["id"]))
        songs = list(dict.fromkeys(links[i["library_item_id"]] for i in items if i["library_item_id"] in links))
        pid = playlist_map.get(row["id"])
        current = next((p for p in lib["playlists"] if p["id"] == pid), None) \
            or next((p for p in lib["playlists"] if p["name"] == row["name"]), None)
        if current is None:
            if not songs:
                continue
            current = {"id": f"cloud-{row['id']}", "name": row["name"], "tracks": []}
            lib["playlists"].append(current)
        fresh = [s for s in songs if s not in current["tracks"]]
        current["tracks"] += fresh
        playlist_map[row["id"]] = current["id"]
        count += bool(fresh)
    return {"songs": len(new), "favorites": len(pulled), "playlists": count}


def item_uuid(playlist_id: str, library_item_id: str) -> str:
    """Same ID the Android app derives (Java UUID.nameUUIDFromBytes)."""
    digest = hashlib.md5(f"{playlist_id}:{library_item_id}".encode()).digest()
    return str(uuid.UUID(bytes=digest, version=3))


def plan_backup(lib: dict, remote: dict, user_id: str) -> list:
    """Create-only operations for local favourites and playlists."""
    links = _local_ids(lib, remote, {})
    cloud_of = {local: cid for cid, local in links.items()}
    by_id = {t["id"]: t for t in lib["tracks"]}
    existing = {name: {r[key]: r for r in remote[name]} for name, key in ENTITIES.items()}
    operations, planned = [], set()

    def add(entity, entity_id, patch):
        if entity_id in existing[entity] or (entity, entity_id) in planned:
            return
        planned.add((entity, entity_id))
        operations.append({"operation_id": str(uuid.uuid4()), "entity_type": entity,
                           "entity_id": entity_id, "expected_version": 0, "patch": patch})

    def library_item(local):
        if local not in cloud_of:
            cloud_of[local] = str(uuid.uuid5(uuid.NAMESPACE_URL, f"hertix:{user_id}:{local}"))
        track = by_id[local]
        add("library_items", cloud_of[local], {
            "source_type": "local", "title": track["title"], "artist": track.get("artist", ""),
            "album": track.get("album", ""), "duration_ms": int(track.get("durationMs") or 0),
            "media_format": track.get("format", "")})
        return cloud_of[local]

    for local in lib["favorites"]:
        if local in by_id:
            add("favorites", library_item(local), {"active": True})

    reverse = {local: cid for cid, local in lib.get("cloudPlaylists", {}).items()}
    for playlist in lib["playlists"]:
        songs = [s for s in playlist["tracks"] if s in by_id]
        if not songs:
            continue
        pid = reverse.get(playlist["id"]) \
            or next((r["id"] for r in remote["playlists"]
                     if r["name"] == playlist["name"] and not r.get("deleted_at")), None) \
            or str(uuid.uuid5(uuid.NAMESPACE_URL, f"hertix:{user_id}:playlist:{playlist['id']}"))
        if existing["playlists"].get(pid, {}).get("deleted_at"):
            continue  # deleted elsewhere: do not bring it back
        add("playlists", pid, {"name": playlist["name"][:200]})
        position = max((float(i.get("position") or 0) for i in remote["playlist_items"]
                        if i["playlist_id"] == pid), default=-1)
        for local in songs:
            item = library_item(local)
            iid = item_uuid(pid, item)
            if iid not in existing["playlist_items"]:
                position += 1
                add("playlist_items", iid, {"playlist_id": pid, "library_item_id": item,
                                            "position": int(position)})
    return operations


def push(sess: dict, operations: list, call=_call) -> dict:
    result = {"applied": 0, "skipped": 0}
    for operation in operations:
        answer = call(sess, "/rest/v1/rpc/apply_sync_operation", "POST", operation)
        result["applied" if answer.get("status") == "applied" else "skipped"] += 1
    return result


def upload_track(sess: dict, track: dict, call=_call) -> str:
    """Upload one song to the private cloud (same flow as the Android app)."""
    path = pathlib.Path(track["path"])
    mime = MIME.get(path.suffix.lstrip(".").lower())
    if not mime:
        raise ValueError("Cloud supports MP3, M4A, FLAC, OGG, Opus and WAV")
    limits = call(sess, "/rest/v1/rpc/storage_usage", "POST", {})
    size = path.stat().st_size
    if not 0 < size <= int(limits["max_file_bytes"]):
        raise ValueError(f"File is over the {int(limits['max_file_bytes']) // 1048576} MB cloud limit")
    data = path.read_bytes()

    remote = {"library_items": call(sess, "/rest/v1/library_items?select=*&limit=1000")}
    matcher = Matcher([track])
    item = next((r["id"] for r in remote["library_items"] if not r.get("deleted_at")
                 and matcher.find(r.get("title"), r.get("artist"), r.get("duration_ms") or 0)), None)
    if item is None:
        item = str(uuid.uuid5(uuid.NAMESPACE_URL, f"hertix:{sess['user']['id']}:{track['id']}"))
        push(sess, [{"operation_id": str(uuid.uuid4()), "entity_type": "library_items", "entity_id": item,
                     "expected_version": 0, "patch": {
                         "source_type": "local", "title": track["title"], "artist": track.get("artist", ""),
                         "album": track.get("album", ""), "duration_ms": int(track.get("durationMs") or 0),
                         "media_format": track.get("format", "")}}], call)

    reservation = call(sess, "/rest/v1/rpc/reserve_upload", "POST", {
        "item_id": item, "object_id": str(uuid.uuid4()), "file_name": path.name[-255:],
        "file_bytes": size, "checksum": hashlib.sha256(data).hexdigest(), "mime": mime})
    if reservation["status"] == "ready":
        return "Already in your cloud"
    url, key = cloud.get_config()
    request = urllib.request.Request(
        f"{url}/storage/v1/object/music-private/{reservation['object_path']}", data=data, method="POST",
        headers={"apikey": key, "Authorization": f"Bearer {sess['access_token']}", "Content-Type": mime})
    try:
        urllib.request.urlopen(request, timeout=300).close()
    except urllib.error.HTTPError as error:
        if error.code != 409:
            raise RuntimeError(f"Upload refused (HTTP {error.code})") from None
    call(sess, "/functions/v1/account-files", "POST", {"action": "complete", "object_id": reservation["id"]})
    return "Uploaded to your cloud"

"""Main HertixTUI application controller, responsive grid layout, and event loop."""

import curses
import glob
import json
import os
import pathlib
import random
import shutil
import signal
import sys
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid

from . import backup, theme
from .artwork import ArtworkManager
from .crossfade import LEAD, Crossfade, effective_fade
from .data import (
    AUDIO_FORMATS,
    AUDIO_QUALITIES,
    REPEAT_ALL,
    REPEAT_LABEL,
    REPEAT_OFF,
    REPEAT_ONE,
    SLEEP_OPTS,
    TAB_DOWNLOADS,
    TAB_HOME,
    TAB_LIBRARY,
    TAB_NAMES,
    TAB_QUEUE,
    TAB_SETTINGS,
    VIDEO_QUALITIES,
    album_group_key,
    album_group_title,
    import_zip_archive,
    load_library,
    make_track,
    merge_tracks,
    save_library,
    scan_path,
)
from .downloader import (
    DownloadManager,
    analyze_url,
)
from .header import draw_header
from .lyrics import LyricsFetcher
from .mpris import Mpris
from .now_playing import draw_now_playing
from .online_search import OnlineSearch, PlaylistPicker
from .player import MpvIPC
from .player_bar import draw_player_bar
from .preview import Preview
from .search_view import draw_online_search, draw_playlist_picker
from .sidebar import QUICK_ACCESS_ITEMS, draw_sidebar
from .theme import CP_GRAY, CP_SEARCH, C, safe_addstr
from .views import (
    SETTINGS_ROWS,
    choice_spec,
    download_option_rows,
    draw_downloads_view,
    draw_library_view,
    draw_overlay,
    draw_queue_view,
    draw_settings_view,
)
from .visualizer import draw_visualizer

os.environ.setdefault("ESCDELAY", "25")


class HertixTUI:
    """Responsive terminal UI for Hertix backed by MpvIPC + yt-dlp DownloadManager."""

    def __init__(self, stdscr, initial_paths=None):
        self.scr = stdscr
        self.lib = load_library()
        self.mpv = MpvIPC()
        self.dl  = DownloadManager(lambda: self.settings)
        self.artwork = ArtworkManager()
        self._kitty_target = None
        from . import cloud
        self.account = cloud.account_summary()

        self.tab          = TAB_HOME
        self.lib_category = "Overview"
        self.lib_group    = None
        self.lib_playlist = None
        self.sort         = "Recently Added"
        self.cursor       = 0
        self.q_cursor     = 0
        self.dl_cursor    = 0
        self.search       = ""
        self.search_mode  = False
        self.multi_sel    = set()
        self.overlay      = None
        self.ov_cursor    = 0
        self.status_msg   = ""
        self.status_exp   = 0.0
        self._quit        = False

        self.online = OnlineSearch()
        self.online_hits = []
        self.online_query_hit = None
        self.online_frame_key = None
        self.online_frame_rows = ()
        self.youtube_playlist = PlaylistPicker()
        self.playlist_hits = []
        self._playlist_return = None
        self.preview = None
        self._preview_url = None
        self._preview_due = None
        self._preview_resume = None
        self._download_return = None
        self.dl_draft = None

        self._heard_ms    = 0.0
        self._counted_id  = ""
        self._last_tick   = time.time()
        self._last_save   = time.time()
        self._initial_paths = initial_paths or []

        self.lyrics       = LyricsFetcher()
        self.mpris        = Mpris()
        self._mpv_args    = []
        self._fade        = None
        self._shuffled    = set()    # songs already heard in this shuffle round
        self._back        = []       # for "previous" while shuffling
        self._muted_from  = None
        self._theme_stamp = None
        self._cloud_busy  = False
        self._cloud_done  = []

    # ── library properties ────────────────────────────────────────────────

    @property
    def tracks(self):    return self.lib["tracks"]
    @property
    def playlists(self): return self.lib["playlists"]
    @property
    def favorites(self): return set(self.lib["favorites"])
    @property
    def history(self):   return self.lib["history"]
    @property
    def queue(self):     return self.lib["queue"]
    @property
    def qi(self):        return self.lib["queueIndex"]
    @property
    def settings(self):  return self.lib["settings"]

    def track_by_id(self, tid):
        for t in self.tracks:
            if t["id"] == tid:
                return t
        return None

    def current_track(self):
        q = self.queue
        i = self.qi
        return self.track_by_id(q[i]) if 0 <= i < len(q) else None

    # ── filtering & grouping ──────────────────────────────────────────────

    def _visible_tracks(self) -> list:
        hidden = set(self.lib["hidden"])
        base   = [t for t in self.tracks if t["id"] not in hidden]

        cat = self.lib_category
        if self.lib_playlist:
            pl = next((p for p in self.playlists if p["id"] == self.lib_playlist), None)
            by_id = {t["id"]: t for t in base}
            base = [by_id[tid] for tid in (pl["tracks"] if pl else []) if tid in by_id]
        else:
            if cat == "Favorites":
                base = [t for t in base if t["id"] in self.favorites]
            elif cat == "Recently Played":
                base = [t for t in base if t["id"] in self.history]
            if self.lib_group:
                if cat == "Albums":
                    base = [t for t in base if album_group_key(t) == self.lib_group]
                elif cat == "Artists":
                    base = [t for t in base if t["artist"] == self.lib_group]
                elif cat == "Folders":
                    base = [t for t in base if t["folder"] == self.lib_group]

        if self.search:
            q = self.search.lower()
            base = [
                t for t in base
                if q in t["title"].lower()
                or q in t["artist"].lower()
                or q in t["album"].lower()
                or q in t["filename"].lower()
            ]

        h = self.history
        if self.lib_playlist and self.sort == "Recently Added":
            return base
        if cat == "Recently Played" and self.sort == "Recently Added":
            base.sort(key=lambda t: h.get(t["id"], {}).get("lastPlayed", 0), reverse=True)
            return base

        if self.sort == "Title A-Z":
            base.sort(key=lambda t: t["title"].lower())
        elif self.sort == "Artist":
            base.sort(key=lambda t: (t["artist"].lower(), t["album"].lower(), t["title"].lower()))
        elif self.sort == "Album":
            base.sort(key=lambda t: (t["album"].lower(), t["title"].lower()))
        elif self.sort == "Duration":
            base.sort(key=lambda t: t.get("durationMs", 0))
        elif self.sort == "Play Count":
            base.sort(key=lambda t: h.get(t["id"], {}).get("count", 0), reverse=True)
        else:
            base.sort(key=lambda t: t.get("added", 0), reverse=True)

        return base

    def _group_items(self) -> list:
        hidden = set(self.lib["hidden"])
        base   = [t for t in self.tracks if t["id"] not in hidden]
        cat    = self.lib_category
        if cat == "Albums":
            keys = {album_group_key(t) for t in base}
            return sorted(keys, key=lambda k: album_group_title(k).lower())
        elif cat == "Artists":
            return sorted({t["artist"] for t in base}, key=str.lower)
        elif cat == "Folders":
            return sorted({t["folder"] for t in base}, key=str.lower)
        return []

    # ── playback controls ─────────────────────────────────────────────────

    def _play_index(self, idx: int, seek_ms: int = 0, paused: bool = False):
        self._cancel_fade()
        q = self.queue
        if not q or not (0 <= idx < len(q)):
            return
        self.lib["queueIndex"] = idx
        self._heard_ms   = 0.0
        self._counted_id = ""
        track = self.track_by_id(q[idx])
        if track:
            if not pathlib.Path(track["path"]).exists():
                track["available"] = False
                self._status(f"File missing: {track['filename']}")
                save_library(self.lib)
                return
            track["available"] = True
            self._want_lyrics(track)
            self.mpv.load(track["path"], start_secs=seek_ms / 1000.0, paused=paused)
            self.mpv.set_speed(float(self.settings.get("speed", 1.0)))
            self._apply_audio_effects()
            if not paused:
                self._status(f"Playing: {track['title']}")
            save_library(self.lib)

    def _play_tracks(self, track_list: list, start_index: int = 0):
        avail = [t for t in track_list if t.get("available", True) and pathlib.Path(t["path"]).exists()]
        if not avail:
            self._status("No accessible audio files")
            return
        target_id = track_list[start_index]["id"] if 0 <= start_index < len(track_list) else avail[0]["id"]
        idx = next((i for i, t in enumerate(avail) if t["id"] == target_id), 0)
        self.lib["queue"] = [t["id"] for t in avail]
        self._play_index(idx)

    def _upcoming(self, auto: bool):
        """Queue index that follows the current one, or None to stop.
        `auto` is the end of a song; a key press always moves on."""
        q, idx, repeat = self.queue, self.qi, self.lib["repeat"]
        if not q:
            return None
        if auto and repeat == REPEAT_ONE:
            return idx
        if self.lib["shuffle"] and len(q) > 1:
            current = q[idx] if idx < len(q) else None
            self._shuffled.add(current)
            choices = [i for i, tid in enumerate(q) if tid not in self._shuffled]
            if not choices:
                # Every song heard once: start a new round if repeating.
                self._shuffled = {current}
                if auto and repeat != REPEAT_ALL:
                    return None
                choices = [i for i in range(len(q)) if i != idx]
            return random.choice(choices)
        if idx + 1 < len(q):
            return idx + 1
        return 0 if repeat == REPEAT_ALL or not auto and repeat == REPEAT_ONE else None

    def _next(self, direction: int = 1):
        if not self.queue:
            return
        if direction > 0:
            new = self._upcoming(auto=False)
            if new is not None:
                self._back = self._back[-199:] + [self.qi]
                self._play_index(new)
            return
        if self.lib["shuffle"] and self._back:
            new = self._back.pop()
        elif self.lib["repeat"] == REPEAT_ALL:
            new = (self.qi - 1) % len(self.queue)
        else:
            new = self.qi - 1
        self._play_index(max(0, min(new, len(self.queue) - 1)))

    def _previous(self):
        if self.mpv.position > 3.0:
            self._seek_to(0.0)
        else:
            self._next(-1)

    def _seek_to(self, seconds: float):
        self._cancel_fade()
        self.mpv.seek_absolute(max(0.0, seconds))

    def _seek_by(self, delta: float):
        self._cancel_fade()
        self.mpv.seek_relative(delta)

    def _skip(self, forward: bool):
        sec = float(self.settings.get("skipForward" if forward else "skipBackward", 10))
        self._seek_by(sec if forward else -sec)
        self._status(f"{'Forward +' if forward else 'Rewind -'}{int(sec)}s")

    def _set_volume(self, volume: int):
        self.lib["volume"] = max(0, min(100, int(volume)))
        if not self._fade:
            self.mpv.set_volume(self.lib["volume"])

    # ── crossfade ─────────────────────────────────────────────────────────

    def _new_engine(self, volume: int) -> MpvIPC:
        engine = MpvIPC(self._mpv_args)
        engine.start(volume=volume, speed=float(self.settings.get("speed", 1.0)))
        return engine

    def _retire(self, engine: MpvIPC):
        threading.Thread(target=engine.stop, daemon=True).start()

    def _cancel_fade(self):
        if self._fade:
            self._retire(self._fade.incoming)
            self._fade = None
            self.mpv.set_volume(self.lib["volume"])

    def _maybe_start_fade(self):
        wanted = int(self.settings.get("crossfade", 0))
        mpv = self.mpv
        if (self._fade or not wanted or mpv.paused or mpv.idle or mpv.duration <= 0
                or not self.settings.get("autoNext", True)
                or self.lib.get("sleepMode") == "End of track"):
            return
        remaining = (mpv.duration - mpv.position) / max(0.5, float(self.settings.get("speed", 1.0)))
        if remaining > wanted + LEAD:
            return
        if self.lib.get("sleepMode") == "End of playlist" and self.qi >= len(self.queue) - 1:
            return
        index = self._upcoming(auto=True)
        track = self.track_by_id(self.queue[index]) if index is not None else None
        if not track or not pathlib.Path(track["path"]).exists():
            return
        seconds = effective_fade(wanted, mpv.duration, (track.get("durationMs") or 0) / 1000.0)
        if not seconds or remaining > seconds + LEAD:
            return
        incoming = self._new_engine(0)
        incoming.load(track["path"])
        incoming.set_audio_filters(bool(self.settings.get("equalizer", False)),
                                   str(self.settings.get("preset", "Flat")),
                                   int(self.settings.get("bass", 0)))
        self._fade = Crossfade(incoming, index, min(seconds, max(0.1, remaining)))

    def _step_fade(self, finish: bool = False):
        fade = self._fade
        if not fade:
            return
        if fade.incoming.paused != self.mpv.paused:
            fade.incoming.set_pause(self.mpv.paused)
        done = fade.step(self.mpv, self.lib["volume"], self.mpv.paused)
        if done or finish:
            outgoing, self.mpv = self.mpv, fade.incoming
            self._fade = None
            self._retire(outgoing)
            self.mpv.set_volume(self.lib["volume"])
            self._back = self._back[-199:] + [self.qi]
            self.lib["queueIndex"] = fade.index
            self._heard_ms, self._counted_id = 0.0, ""
            track = self.current_track()
            if track:
                self._want_lyrics(track)
                self._status(f"Playing: {track['title']}")
            save_library(self.lib)

    def _handle_mpv_events(self):
        while not self.mpv.events.empty():
            kind, payload = self.mpv.events.get_nowait()
            if kind == "error":
                self._status(f"Playback error: {payload}")
                continue
            if kind == "eof" and payload == self.mpv._load_gen:
                if self._fade:
                    self._step_fade(finish=True)
                    return
                self._on_track_ended()

    def _handle_download_events(self):
        while not self.dl.events.empty():
            kind, job, saved_files = self.dl.events.get_nowait()
            if kind != "completed":
                continue
            if not job.get("audio", True):
                self._status(f"Video saved: {job['media'].get('title', 'Done')}")
                continue
            if not self.settings.get("autoAdd", True) and not job.get("installToLibrary"):
                self._status(f"Downloaded: {job['media'].get('title', 'Audio')}")
                continue

            new_tracks = []
            for fp in saved_files:
                if pathlib.Path(fp).is_file():
                    tr = make_track(fp)
                    tr["downloadId"] = job["id"]
                    new_tracks.append(tr)
            if not new_tracks:
                continue

            new_ids = [t["id"] for t in new_tracks]
            self.lib["hidden"] = [h for h in self.lib["hidden"] if h not in set(new_ids)]
            self.lib["tracks"] = merge_tracks(self.tracks, new_tracks)

            if job["media"].get("playlist") and job.get("createPlaylist", True):
                pl_id = f"dl-{job['id']}"
                pl_name = job.get("playlistName") or job["media"].get("title") or "YouTube Playlist"
                existing_pl = next((p for p in self.playlists if p["id"] == pl_id), None)
                if existing_pl:
                    existing_pl["tracks"] = new_ids
                else:
                    self.playlists.append({"id": pl_id, "name": pl_name, "tracks": new_ids})
                self.lib["playlists"] = self.playlists

            save_library(self.lib)
            self._status(f"Added {len(new_tracks)} downloaded track(s) to Library")

            if self.settings.get("autoPlayDownload", False):
                self._play_tracks(new_tracks, 0)

    def _on_track_ended(self):
        q   = self.queue
        idx = self.qi
        rep = self.lib["repeat"]
        sm  = self.lib.get("sleepMode", "Off")

        if sm == "End of track":
            self.lib["sleepMode"]     = "Off"
            self.lib["sleepDeadline"] = 0.0
            self.mpv.set_pause(True)
            save_library(self.lib)
            self._status("Sleep timer: stopped at end of track")
            return

        if not self.settings.get("autoNext", True):
            self.mpv.set_pause(True)
            return

        if sm == "End of playlist" and idx >= len(q) - 1 and rep != REPEAT_ONE:
            self.lib["sleepMode"]     = "Off"
            self.lib["sleepDeadline"] = 0.0
            self.mpv.set_pause(True)
            save_library(self.lib)
            self._status("Sleep timer: stopped at end of playlist")
            return

        index = self._upcoming(auto=True)
        if index is not None:
            if index != idx:
                self._back = self._back[-199:] + [idx]
            self._play_index(index)

    def _enqueue(self, ids: list, next_up: bool = False):
        q = list(self.queue)
        if not q:
            self.lib["queue"] = list(ids)
            self.lib["queueIndex"] = 0
            self._play_index(0)
            return
        if next_up:
            insert_at = min(len(q), self.qi + 1)
            for i, tid in enumerate(ids):
                q.insert(insert_at + i, tid)
        else:
            q.extend(ids)
        self.lib["queue"] = q
        save_library(self.lib)
        self._status(f"{'Play next' if next_up else 'Added to queue'}: {len(ids)} track(s)")

    def _shuffle_upcoming(self):
        q = list(self.queue)
        if len(q) <= self.qi + 2:
            return
        head = q[:self.qi + 1]
        tail = q[self.qi + 1:]
        random.shuffle(tail)
        self.lib["queue"] = head + tail
        save_library(self.lib)
        self._status("Upcoming queue shuffled")

    def _toggle_favorite(self, tid: str):
        favs = list(self.favorites)
        if tid in favs:
            favs.remove(tid)
            msg = "Removed from favorites"
        else:
            favs.append(tid)
            msg = "Added to favorites"
        self.lib["favorites"] = favs
        save_library(self.lib)
        self._status(msg)

    def _remove_track(self, tid: str):
        before = sum(1 for i in self.queue[:self.qi] if i == tid)
        self.lib["queueIndex"] = max(0, self.qi - before)
        self.lib["tracks"]    = [t for t in self.tracks    if t["id"] != tid]
        self.lib["queue"]     = [i for i in self.queue     if i != tid]
        self.lib["favorites"] = [i for i in self.favorites if i != tid]
        self.lib["playlists"] = [
            {**p, "tracks": [x for x in p["tracks"] if x != tid]}
            for p in self.playlists
        ]
        if tid not in self.lib["hidden"]:
            self.lib["hidden"].append(tid)
        if self.lib["queueIndex"] >= max(len(self.queue), 1):
            self.lib["queueIndex"] = max(0, len(self.queue) - 1)
        self.cursor = max(0, self.cursor - 1)
        save_library(self.lib)
        self._status("Removed from library (source file kept)")

    def _add_path(self, path_str: str):
        p = pathlib.Path(os.path.expanduser(path_str.strip()))
        if not p.exists():
            self._status(f"Not found: {p}")
            return
        existing = {t["path"] for t in self.tracks}
        if p.is_file() and p.suffix.lower() == ".zip":
            try:
                self._status("Importing ZIP archive...")
                self._draw()
                new_tracks = import_zip_archive(p, existing)
                if new_tracks:
                    self.lib["tracks"] = merge_tracks(self.tracks, new_tracks)
                    self.playlists.append({
                        "id": str(uuid.uuid4()),
                        "name": p.stem,
                        "tracks": [t["id"] for t in new_tracks],
                    })
                    self.lib["playlists"] = self.playlists
                    save_library(self.lib)
                    self._status(f"Imported {len(new_tracks)} track(s) from ZIP")
                else:
                    self._status("No audio files in ZIP")
            except Exception as e:
                self._status(f"ZIP error: {e}")
            return

        self._status(f"Scanning {p.name or p}...")
        self._draw()
        new_tracks = scan_path(str(p), existing)
        if new_tracks:
            new_ids = {t["id"] for t in new_tracks}
            self.lib["hidden"] = [h for h in self.lib["hidden"] if h not in new_ids]
            self.lib["tracks"] = merge_tracks(self.tracks, new_tracks)
            save_library(self.lib)
            self._status(f"Added {len(new_tracks)} track(s)")
        else:
            self._status("No new audio files found")

    def _rescan_folders(self):
        folders = sorted({t["folder"] for t in self.tracks if t.get("folder")})
        existing = {t["path"] for t in self.tracks}
        added = 0
        for f in folders:
            if pathlib.Path(f).is_dir():
                nt = scan_path(f, existing)
                if nt:
                    self.lib["tracks"] = merge_tracks(self.tracks, nt)
                    existing.update(t["path"] for t in nt)
                    added += len(nt)
        for t in self.tracks:
            t["available"] = pathlib.Path(t["path"]).exists()
        save_library(self.lib)
        self._status(f"Rescan done: +{added} track(s)")

    def _apply_audio_effects(self):
        self.mpv.set_audio_filters(
            bool(self.settings.get("equalizer", False)),
            str(self.settings.get("preset", "Flat")),
            int(self.settings.get("bass", 0)),
        )

    def _record_play(self, tid: str):
        h = self.lib["history"]
        rec = h.get(tid, {"count": 0, "lastPlayed": 0})
        rec["count"]     += 1
        rec["lastPlayed"] = int(time.time())
        h[tid]            = rec
        self._counted_id  = tid
        save_library(self.lib)

    def _check_sleep(self):
        dl = self.lib.get("sleepDeadline", 0.0)
        if dl > 0 and time.time() >= dl:
            self.mpv.set_pause(True)
            self.lib["sleepMode"]     = "Off"
            self.lib["sleepDeadline"] = 0.0
            save_library(self.lib)
            self._status("Sleep timer: playback paused")

    def _status(self, msg: str, dur: float = 3.5):
        self.status_msg = msg
        self.status_exp = time.time() + dur

    def _single_sel_ids(self) -> list:
        if self.tab == TAB_LIBRARY:
            tracks = self._visible_tracks()
            if tracks and 0 <= self.cursor < len(tracks):
                return [tracks[self.cursor]["id"]]
        elif self.tab == TAB_QUEUE:
            if self.queue and 0 <= self.q_cursor < len(self.queue):
                return [self.queue[self.q_cursor]]
        elif self.tab == TAB_HOME:
            t = self.current_track()
            if t:
                return [t["id"]]
        return []

    # ── lyrics, themes, media keys ────────────────────────────────────────

    def _want_lyrics(self, track: dict, force: bool = False):
        if force or (not track.get("lyrics") and self.settings.get("onlineLyrics", True)):
            if self.lyrics.request(track, force=force) and force:
                self._status("Searching lyrics online...")

    def _handle_lyrics_events(self):
        while not self.lyrics.events.empty():
            tid, text, error, asked = self.lyrics.events.get_nowait()
            track = self.track_by_id(tid)
            if text and track:
                track["lyrics"] = text
                save_library(self.lib)
                if asked:
                    self._status("Lyrics found")
            elif asked:
                self._status(error or "No matching lyrics found")

    def _apply_theme(self):
        name = str(self.settings.get("theme", "auto"))
        stamp = theme.stamp(name)
        if stamp != self._theme_stamp:
            self._theme_stamp = stamp
            theme.init_colors(name, self.scr)

    def _cycle_theme(self):
        names = theme.theme_names()
        current = self.settings.get("theme", "auto")
        name = names[(names.index(current) + 1) % len(names)] if current in names else "auto"
        self.settings["theme"] = name
        save_library(self.lib)
        self._apply_theme()
        self._status(f"Theme: {name}")

    def _handle_media_keys(self):
        while not self.mpris.commands.empty():
            command, value = self.mpris.commands.get_nowait()
            preview = self._online_playback()
            if preview and self._preview_media_key(preview, command, value):
                self._publish()
                continue
            has = self.current_track() is not None
            if command == "quit":
                self._quit = True
            elif command == "next":
                self._next(1)
            elif command == "previous":
                self._previous()
            elif command in ("playpause", "play", "pause") and has:
                if command == "playpause":
                    self.mpv.toggle_pause()
                else:
                    self.mpv.set_pause(command == "pause")
            elif command == "stop" and has:
                self.mpv.set_pause(True)
                self._seek_to(0.0)
            elif command == "seek" and has:
                self._seek_by(value)
            elif command == "position" and has:
                self._seek_to(value)
            elif command == "volume":
                self._set_volume(round(value * 100))
            elif command == "shuffle":
                self.lib["shuffle"] = value
            elif command == "repeat":
                self.lib["repeat"] = value
            elif command == "rate":
                self.settings["speed"] = value
                self.mpv.set_speed(value)
            self._publish()

    def _online_playback(self):
        preview = self.preview
        if self.overlay == "online_search" and preview and preview.active and not preview.muted:
            return preview
        return None

    def _preview_media_key(self, preview, command, value):
        if command == "playpause":
            preview.toggle_pause()
        elif command in ("pause", "play"):
            preview.set_paused(command == "pause")
        elif command == "stop":
            preview.stop()
            preview.state = "Preview stopped"
            self._resume_library()
        elif command in ("seek", "position"):
            preview.seek(value, absolute=command == "position")
        elif command == "volume":
            self._set_volume(round(value * 100))
            preview.set_volume(self.lib["volume"])
        elif command not in ("next", "previous", "rate", "repeat", "shuffle"):
            return False
        return True

    def _publish(self):
        if not self.mpris.available:
            return
        preview, item = self._online_playback(), self.online.selected
        if preview and item and preview.state != "Loading preview" and self._preview_url == item["url"]:
            track = {"id": uuid.uuid5(uuid.NAMESPACE_URL, item["url"]).hex,
                     "title": item["title"], "artist": item.get("channel", "")}
            self.mpris.update(
                status="Paused" if preview.paused else "Playing", track=track,
                position=preview.position, duration=preview.duration or item.get("duration", 0),
                volume=self.lib.get("volume", 80) / 100.0, repeat=0, shuffle=False,
                rate=1.0, art="", navigable=False,
            )
            return
        track = self.current_track()
        art = self.artwork.get_artwork_path(track) if track else None
        self.mpris.update(
            status="Stopped" if not track else "Paused" if self.mpv.paused or self.mpv.idle else "Playing",
            track=track, position=self.mpv.position,
            duration=self.mpv.duration or ((track or {}).get("durationMs", 0) / 1000.0),
            volume=self.lib.get("volume", 80) / 100.0, repeat=self.lib["repeat"],
            shuffle=bool(self.lib["shuffle"]), rate=float(self.settings.get("speed", 1.0)),
            art=pathlib.Path(art).resolve().as_uri() if art else "", navigable=bool(track))

    # ── cloud (network on a worker thread, library edits on this one) ─────

    def _cloud_task(self, label: str, work, done):
        if self._cloud_busy:
            self._status("A cloud task is already running")
            return
        from . import cloud
        self._cloud_busy = True
        self._status(label, dur=60.0)

        def run():
            try:
                sess = cloud.ensure_valid_session()
                if not sess:
                    raise RuntimeError("Not signed in. Run 'hertix login' first")
                result = work(sess)
                self._cloud_done.append(lambda: self._status(done(result), dur=6.0))
            except Exception as e:
                message = f"Cloud: {str(e)[:80]}"
                self._cloud_done.append(lambda: self._status(message, dur=6.0))
            finally:
                self._cloud_busy = False

        threading.Thread(target=run, daemon=True).start()

    def _cloud_pull(self):
        from . import cloudsync

        def work(sess):
            remote = cloudsync.fetch_remote(sess)
            return (remote, *cloudsync.download_objects(sess))

        def done(result):
            summary = cloudsync.apply_remote(self.lib, *result)
            save_library(self.lib)
            return ("Synced: +{songs} songs, +{favorites} favorites, "
                    "{playlists} playlists updated").format(**summary)

        self._cloud_task("Syncing from cloud...", work, done)

    def _cloud_backup(self):
        from . import cloudsync
        snapshot = json.loads(json.dumps(self.lib))

        def work(sess):
            remote = cloudsync.fetch_remote(sess)
            plan = cloudsync.plan_backup(snapshot, remote, sess["user"]["id"])
            return cloudsync.push(sess, plan)

        self._cloud_task("Backing up favorites and playlists...", work,
                         lambda r: f"Cloud backup: {r['applied']} added, {r['skipped']} left as they were")

    def _cloud_upload(self, track: dict):
        from . import cloudsync
        song = dict(track)
        self._cloud_task(f"Uploading {song['title'][:30]}...",
                         lambda sess: cloudsync.upload_track(sess, song), lambda message: message)

    def _save_backup(self):
        path = self._prompt("Save library backup to", initial="~/hertix-library.json", path_complete=True)
        if not path:
            return
        try:
            self._status(f"Saved {backup.save_backup(self.lib, path)} (audio files not included)")
        except (OSError, ValueError) as e:
            self._status(f"Backup failed: {e}")

    def _restore_backup(self):
        path = self._prompt("Restore from backup (phone or PC .json)", initial="~/", path_complete=True)
        if not path:
            return
        try:
            result = backup.restore_library(self.lib, backup.read_backup(path))
        except (OSError, ValueError, TypeError, AttributeError) as e:
            self._status(f"Restore failed: {e}")
            return
        save_library(self.lib)
        self._status("Restored {playlists} playlists, {favorites} favorites; "
                     "{matched} songs matched, {missing} not on this PC".format(**result), dur=8.0)

    # ── YouTube search & URL workflows ────────────────────────────────────

    def _resume_library(self):
        if self._preview_resume is None:
            return
        engine, generation = self._preview_resume
        self._preview_resume = None
        if engine is self.mpv and engine._load_gen == generation and engine.paused and not engine.idle:
            engine.set_pause(False)

    def _pause_library_for_preview(self):
        self._cancel_fade()
        if not self.mpv.paused and not self.mpv.idle:
            self._preview_resume = (self.mpv, self.mpv._load_gen)
            self.mpv.set_pause(True)

    def _stop_preview(self):
        if self.preview:
            self.preview.stop()
            self.preview = None
        self._resume_library()
        self._preview_url = None
        self._preview_due = None
        self.online_frame_key = None
        self.online_frame_rows = ()

    def _start_preview(self, full=False):
        item = self.online.selected
        if not item or item.get("playlist"):
            return
        self._stop_preview()
        self._preview_url = item["url"]
        volume = self.lib.get("volume", 80)
        try:
            self.preview = Preview(item["url"], volume, full=full, muted=not full)
        except ValueError as exc:
            self._status(str(exc))
            return
        if full:
            self._pause_library_for_preview()

    def _poll_online(self):
        visible = self.overlay == "online_search"
        self.online.poll(visible)
        self.youtube_playlist.poll(self.overlay == "youtube_playlist")
        if not visible:
            if self.preview or self._preview_due is not None:
                self._stop_preview()
            return
        item = self.online.selected
        url = item["url"] if item and not item.get("playlist") else None
        if url != self._preview_url:
            self._stop_preview()
            if url:
                self._preview_url = url
                self._preview_due = time.monotonic() + 0.45
        if self._preview_due is not None and time.monotonic() >= self._preview_due:
            self._start_preview()
        if self.preview:
            self.preview.poll()
            if not self.preview.active:
                self._resume_library()

    def _download_from_feed(self, item):
        self._stop_preview()
        if item.get("playlist"):
            self._open_youtube_playlist(item, back="online_search")
        else:
            self._open_dl_options(item, back="online_search")

    def _open_youtube_playlist(self, item, back=None):
        self.youtube_playlist.open(item)
        self._playlist_return = back
        self.overlay = "youtube_playlist"

    def _key_youtube_playlist(self, key):
        picker = self.youtube_playlist
        enter = key in (10, 13, curses.KEY_ENTER)
        if key == 27:
            self.overlay = self._playlist_return
            picker.open(None)
        elif picker.error and (enter or key == ord("r")):
            picker.open(picker.item)
        elif key in (curses.KEY_UP, ord("k")):
            picker.move(-1)
        elif key in (curses.KEY_DOWN, ord("j")):
            picker.move(1)
        elif key in (curses.KEY_PPAGE, curses.KEY_NPAGE):
            picker.move(-10 if key == curses.KEY_PPAGE else 10)
        elif key in (curses.KEY_HOME, curses.KEY_END):
            picker.move(-len(picker.entries) if key == curses.KEY_HOME else len(picker.entries))
        elif key == ord(" "):
            picker.toggle(picker.cursor)
        elif key in (ord("a"), ord("A")):
            picker.checked.update(range(len(picker.entries)))
        elif key in (ord("n"), ord("N")):
            picker.checked.clear()
        elif enter:
            media = picker.selected_media()
            if media:
                self._open_dl_options(media, back="youtube_playlist", install=True)

    def _key_online_search(self, key):
        online = self.online
        enter = key in (10, 13, curses.KEY_ENTER)
        if key == 27:
            self._stop_preview()
            self.overlay = None
            return
        if key in (9, curses.KEY_BTAB):
            online.editing = not online.editing
            return
        if key == 16:
            online.set_filter("playlists")
            self._stop_preview()
            return
        if key == 6 or not online.editing and key == ord("f"):
            online.cycle_filter()
            self._stop_preview()
            return
        if online.editing:
            old = online.query
            if enter or key == curses.KEY_DOWN:
                if enter and online.error:
                    online.schedule(immediate=True, retry=True)
                elif enter and online.due is not None:
                    online.due = time.monotonic()
                online.editing = False
            elif key in (curses.KEY_BACKSPACE, 127, 8):
                online.edit("", delete_before=True)
            elif key == curses.KEY_DC:
                online.edit("", delete_after=True)
            elif key == 21:
                online.query = ""
                online.caret = 0
                online.schedule()
            elif key == curses.KEY_LEFT:
                online.caret = max(0, online.caret - 1)
            elif key == curses.KEY_RIGHT:
                online.caret = min(len(online.query), online.caret + 1)
            elif key == curses.KEY_HOME or key == 1:
                online.caret = 0
            elif key == curses.KEY_END or key == 5:
                online.caret = len(online.query)
            elif isinstance(key, str) and key.isprintable():
                online.edit(key)
            elif isinstance(key, int) and 32 <= key <= 126:
                online.edit(chr(key))
            if online.query != old:
                self._stop_preview()
            return
        item = online.selected
        if key in (curses.KEY_UP, ord("k")):
            if online.cursor == 0:
                online.editing = True
            else:
                online.move(-1)
        elif key in (curses.KEY_DOWN, ord("j")):
            online.move(1)
        elif key in (curses.KEY_PPAGE, curses.KEY_NPAGE):
            online.move(-8 if key == curses.KEY_PPAGE else 8)
        elif key in (curses.KEY_HOME, curses.KEY_END):
            online.move(-len(online.results) if key == curses.KEY_HOME else len(online.results))
        elif key in (ord("/"), ord("s")):
            online.editing = True
        elif enter and online.error:
            online.schedule(immediate=True, retry=True)
        elif item and (key == ord("d") or enter and item.get("playlist")):
            self._download_from_feed(item)
        elif item and not item.get("playlist"):
            preview = self.preview if self._preview_url == item["url"] else None
            if enter:
                self._start_preview(full=True)
            elif key == ord("m"):
                if preview and preview.active:
                    audible = preview.muted
                    if audible:
                        self._pause_library_for_preview()
                    preview.set_muted(not audible)
                    if not audible:
                        self._resume_library()
                else:
                    self._start_preview(full=True)
            elif key == ord(" "):
                if preview and preview.active:
                    preview.toggle_pause()
                else:
                    self._start_preview()
            elif key in (curses.KEY_LEFT, curses.KEY_RIGHT) and preview and preview.active:
                preview.seek(-5 if key == curses.KEY_LEFT else 5)

    def _open_dl_options(self, media: dict, back=None, install=False):
        self._download_return = back
        self.dl_draft = {
            "media": media,
            "audio": True,
            "install": install,
            "audioFormat": str(self.settings.get("audioFormat", "mp3")),
            "quality": str(self.settings.get("audioQuality", "320")),
            "createPlaylist": install or bool(self.settings.get("autoPlaylist", True)),
            "playlistName": media.get("title") or "YouTube Playlist",
            "autoZip": bool(self.settings.get("autoZip", False)),
        }
        self.overlay = "dl_options"
        self.ov_cursor = len(download_option_rows(self.dl_draft)) - 1 if install else 0

    def _analyze_and_open(self, url: str):
        try:
            if parse_qs(urlsplit(url).query).get("list"):
                self._open_youtube_playlist({"url": url.strip()})
                return
            self._status("Analyzing YouTube link...")
            self._draw()
            media = analyze_url(url)
            if media["playlist"]:
                self._open_youtube_playlist(media)
            else:
                self._open_dl_options(media)
            self._status("")
        except Exception as e:
            self._status(f"Analyze failed: {str(e)[:60]}", dur=5.0)

    # ── responsive layout rendering ───────────────────────────────────────

    def _draw(self):
        self.scr.erase()
        h, w = self.scr.getmaxyx()
        if h < 14 or w < 46:
            safe_addstr(self.scr, 0, 0, "Terminal too small (need >= 46x14).")
            self.scr.refresh()
            self.artwork.sync_kitty(None)
            return

        now = time.time()
        acct = getattr(self, "account", None) or {}
        acct_label = (
            f"{acct.get('email', '')} ({acct.get('provider', '')})"
            if acct.get("signed_in")
            else "Offline"
        )
        body_y = draw_header(self.scr, h, w, self.tab, account_label=acct_label)

        player_h = 7 if h >= 20 else 6
        player_y = h - player_h
        body_h   = max(4, player_y - body_y)

        self._kitty_target = None
        if self.tab == TAB_HOME:
            self._kitty_target = self._draw_home_grid(body_y, body_h, w, now)
        elif self.tab == TAB_DOWNLOADS:
            draw_downloads_view(self.scr, body_y, 0, body_h, w, self)
        elif self.tab == TAB_LIBRARY:
            draw_library_view(self.scr, body_y, 0, body_h, w, self)
        elif self.tab == TAB_QUEUE:
            draw_queue_view(self.scr, body_y, 0, body_h, w, self)
        elif self.tab == TAB_SETTINGS:
            draw_settings_view(self.scr, body_y, 0, body_h, w, self)

        draw_player_bar(self.scr, player_y, player_h, w, self)

        if self.overlay == "online_search":
            self._kitty_target = draw_online_search(self.scr, h, w, self)
        elif self.overlay == "youtube_playlist":
            self._kitty_target = None
            draw_playlist_picker(self.scr, h, w, self)
        elif self.overlay:
            self._kitty_target = None
            draw_overlay(self.scr, h, w, self)

        self.scr.refresh()
        self.artwork.sync_kitty(self._kitty_target)

    def _draw_home_grid(self, y: int, h: int, w: int, now: float):
        if w < 68:
            side_h = min(h, 11)
            kitty_req = draw_sidebar(self.scr, y, 0, side_h, w, self)
            rem_h = h - side_h
            if rem_h >= 5:
                draw_now_playing(self.scr, y + side_h, 0, rem_h, w, self, now)
            return kitty_req

        side_w  = max(30, min(48, int(w * 0.32)))
        right_x = side_w + 1
        right_w = max(20, w - right_x)

        kitty_req = draw_sidebar(self.scr, y, 0, h, side_w, self)

        vis_h = max(4, min(h - 5, int(h * 0.44)))
        np_h  = max(5, h - vis_h)

        draw_visualizer(self.scr, y, right_x, vis_h, right_w, self, now)
        draw_now_playing(self.scr, y + vis_h, right_x, np_h, right_w, self, now)
        return kitty_req

    # ── input handling ────────────────────────────────────────────────────

    def _prompt(self, prompt: str, initial: str = "", path_complete: bool = False):
        self.artwork.sync_kitty(None)
        buf = list(initial)
        pos = len(buf)
        hint = ""
        curses.curs_set(1)
        self.scr.nodelay(False)
        try:
            while True:
                h, w = self.scr.getmaxyx()
                y = max(0, h - 2)
                prefix = f" {prompt}: "
                text = "".join(buf)
                avail_w = max(8, w - len(prefix) - 2)
                start_idx = max(0, pos - avail_w + 1)
                shown = text[start_idx:start_idx + avail_w]
                if hint and y > 0:
                    safe_addstr(self.scr, y - 1, 0, (" " + hint).ljust(w), C(CP_GRAY))
                safe_addstr(self.scr, y, 0, (prefix + shown).ljust(w), C(CP_SEARCH) | curses.A_BOLD)
                try:
                    self.scr.move(y, min(w - 1, len(prefix) + (pos - start_idx)))
                except curses.error:
                    pass
                self.scr.refresh()

                try:
                    ch = self.scr.get_wch()
                except curses.error:
                    continue

                hint = ""
                if ch in ("\n", "\r", curses.KEY_ENTER):
                    return "".join(buf).strip()
                elif ch == "\x1b" or ch == 27:
                    return None
                elif ch in ("\x7f", "\b", curses.KEY_BACKSPACE, 127, 8):
                    if pos > 0:
                        del buf[pos - 1]
                        pos -= 1
                elif ch == curses.KEY_DC:
                    if pos < len(buf):
                        del buf[pos]
                elif ch == curses.KEY_LEFT:
                    pos = max(0, pos - 1)
                elif ch == curses.KEY_RIGHT:
                    pos = min(len(buf), pos + 1)
                elif ch in (curses.KEY_HOME, "\x01"):
                    pos = 0
                elif ch in (curses.KEY_END, "\x05"):
                    pos = len(buf)
                elif ch == "\x15":
                    buf.clear()
                    pos = 0
                elif ch == "\t" and path_complete:
                    raw = "".join(buf)
                    expanded = os.path.expanduser(raw)
                    matches = sorted(glob.glob(expanded + "*"))
                    if len(matches) == 1:
                        m = matches[0] + ("/" if os.path.isdir(matches[0]) else "")
                        buf = list(m)
                        pos = len(buf)
                    elif len(matches) > 1:
                        common = os.path.commonprefix(matches)
                        if len(common) > len(expanded):
                            buf = list(common)
                            pos = len(buf)
                        hint = "Matches: " + ", ".join(os.path.basename(m) for m in matches[:6])
                elif isinstance(ch, str) and ch.isprintable():
                    buf.insert(pos, ch)
                    pos += 1
        finally:
            self.scr.nodelay(True)
            curses.curs_set(0)

    def _handle_key(self, key):
        if key == curses.KEY_MOUSE:
            # The wheel moves the cursor in whatever list is on screen.
            try:
                _, x, y, _, state = curses.getmouse()
            except curses.error:
                return
            if self.overlay == "online_search" and state & curses.BUTTON1_CLICKED:
                if self.online_query_hit:
                    row, left, right = self.online_query_hit
                    if y == row and left <= x < right:
                        self.online.editing = True
                        self.online.caret = len(self.online.query)
                for first, past, left, right, index in self.online_hits:
                    if first <= y < past and left <= x < right:
                        self.online.editing = False
                        self.online.cursor = index
                        break
                return
            if self.overlay == "youtube_playlist" and state & curses.BUTTON1_CLICKED:
                for row, left, right, index in self.playlist_hits:
                    if y == row and left <= x < right:
                        self.youtube_playlist.cursor = index
                        self.youtube_playlist.toggle(index)
                        break
                return
            if state & curses.BUTTON4_PRESSED:
                key = curses.KEY_UP
            elif state & getattr(curses, "BUTTON5_PRESSED", 0x200000):
                key = curses.KEY_DOWN
            else:
                return
        if self.overlay == "online_search":
            self._key_online_search(key)
        elif self.overlay == "youtube_playlist":
            self._key_youtube_playlist(key)
        elif self.search_mode:
            self._key_search(key)
        elif self.overlay:
            self._key_overlay(key)
        else:
            self._key_normal(key)

    def _key_search(self, key):
        if key == 27:
            self.search_mode = False
        elif key in (10, 13, curses.KEY_ENTER):
            self.search_mode = False
            if self.tab == TAB_HOME and self.search:
                self.tab = TAB_LIBRARY
                self.lib_category = "Overview"
                self.cursor = 0
        elif key in (curses.KEY_BACKSPACE, 127, 8):
            self.search = self.search[:-1]
        elif 32 <= key <= 126:
            self.search += chr(key)
        self.cursor = 0

    def _key_overlay(self, key):
        UP    = key == curses.KEY_UP
        DOWN  = key == curses.KEY_DOWN
        LEFT  = key == curses.KEY_LEFT
        RIGHT = key == curses.KEY_RIGHT
        ESC   = key == 27
        ENTER = key in (10, 13, curses.KEY_ENTER)
        ov    = self.overlay

        if key == ord("k"): UP = True
        if key == ord("j"): DOWN = True

        if ESC or key == ord("q"):
            self.overlay = self._download_return if ov == "dl_options" else None
            self._download_return = None
            if ov == "dl_options":
                self.dl_draft = None
            return

        if ov == "dl_options" and self.dl_draft:
            opt = self.dl_draft
            media = opt["media"]
            rows = download_option_rows(opt)

            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(len(rows) - 1, self.ov_cursor + 1)
            if key == curses.KEY_HOME: self.ov_cursor = 0
            if key == curses.KEY_END: self.ov_cursor = len(rows) - 1
            cur_row = rows[min(self.ov_cursor, len(rows) - 1)][0]

            if ENTER or LEFT or RIGHT:
                step = -1 if LEFT else 1
                if cur_row == "format":
                    opt["audio"] = not opt["audio"]
                    opt["quality"] = str(self.settings.get("audioQuality" if opt["audio"] else "videoQuality", "320" if opt["audio"] else "720"))
                elif cur_row == "audio_fmt":
                    i = AUDIO_FORMATS.index(opt["audioFormat"]) if opt["audioFormat"] in AUDIO_FORMATS else 0
                    opt["audioFormat"] = AUDIO_FORMATS[(i + step) % len(AUDIO_FORMATS)]
                elif cur_row == "quality":
                    choices = AUDIO_QUALITIES if opt["audio"] else VIDEO_QUALITIES
                    i = choices.index(opt["quality"]) if opt["quality"] in choices else 0
                    opt["quality"] = choices[(i + step) % len(choices)]
                elif cur_row == "create_pl":
                    opt["createPlaylist"] = not opt["createPlaylist"]
                elif cur_row == "pl_name" and ENTER:
                    name = self._prompt("Playlist name", initial=opt["playlistName"])
                    if name:
                        opt["playlistName"] = name
                elif cur_row == "auto_zip":
                    opt["autoZip"] = not opt["autoZip"]
                elif cur_row == "start" and ENTER:
                    self.dl.enqueue(
                        media,
                        audio=opt["audio"],
                        quality=opt["quality"],
                        audio_format=opt["audioFormat"],
                        create_playlist=opt["createPlaylist"],
                        playlist_name=opt["playlistName"],
                        auto_zip=opt["autoZip"],
                        install_to_library=opt["install"] and opt["audio"],
                    )
                    action = "install" if opt["install"] and opt["audio"] else "download"
                    self._status(f"Queued {action}: {media.get('title', '')[:30]}")
                    self.overlay = None
                    self.dl_draft = None
                    if self._download_return == "youtube_playlist":
                        self.youtube_playlist.open(None)
                    self._download_return = None
                    self.tab = TAB_DOWNLOADS
            return

        if ov in ("speed", "skip_fwd", "skip_bwd", "sort", "eq_preset", "bass",
                  "audio_fmt", "audio_qual", "video_qual", "dl_conc", "theme", "crossfade"):
            _, choices, _ = choice_spec(self, ov)
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(len(choices) - 1, self.ov_cursor + 1)
            if ENTER:
                val = choices[self.ov_cursor]
                if ov == "speed":
                    self.settings["speed"] = float(val)
                    self.mpv.set_speed(float(val))
                elif ov == "skip_fwd":
                    self.settings["skipForward"] = int(val)
                elif ov == "skip_bwd":
                    self.settings["skipBackward"] = int(val)
                elif ov == "sort":
                    self.sort = val
                elif ov == "eq_preset":
                    self.settings["preset"] = val
                    self.settings["equalizer"] = val != "Flat"
                    self._apply_audio_effects()
                elif ov == "bass":
                    self.settings["bass"] = int(val.rstrip("%")) * 10
                    self._apply_audio_effects()
                elif ov == "audio_fmt":
                    self.settings["audioFormat"] = val
                elif ov == "audio_qual":
                    self.settings["audioQuality"] = val
                elif ov == "video_qual":
                    self.settings["videoQuality"] = val
                elif ov == "dl_conc":
                    self.settings["dlConcurrency"] = int(val)
                elif ov == "theme":
                    self.settings["theme"] = val
                    self._apply_theme()
                elif ov == "crossfade":
                    self.settings["crossfade"] = 0 if val == "Off" else int(val.rstrip("s"))
                self.lib["settings"] = self.settings
                save_library(self.lib)
                self.overlay = None

        elif ov == "sleep":
            sm   = self.lib.get("sleepMode", "Off")
            opts = list(SLEEP_OPTS) + ([("Cancel timer", 0)] if sm != "Off" else [])
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(len(opts) - 1, self.ov_cursor + 1)
            if ENTER:
                label, val = opts[self.ov_cursor]
                if label == "Cancel timer":
                    self.lib["sleepMode"]     = "Off"
                    self.lib["sleepDeadline"] = 0.0
                    self._status("Sleep timer cancelled")
                elif val == -1:
                    self.lib["sleepMode"]     = "End of track"
                    self.lib["sleepDeadline"] = 0.0
                    self._status("Sleep at end of current track")
                elif val == -2:
                    self.lib["sleepMode"]     = "End of playlist"
                    self.lib["sleepDeadline"] = 0.0
                    self._status("Sleep at end of playlist")
                else:
                    self.lib["sleepMode"]     = label
                    self.lib["sleepDeadline"] = time.time() + val
                    self._status(f"Sleep timer set: {label}")
                save_library(self.lib)
                self.overlay = None

        elif ov == "playlist_pick":
            rows = ["+ New playlist"] + [p["name"] for p in self.playlists]
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(len(rows) - 1, self.ov_cursor + 1)
            if ENTER:
                ids = list(self.multi_sel) if self.multi_sel else self._single_sel_ids()
                if self.ov_cursor == 0:
                    name = self._prompt("New playlist name")
                    if name:
                        self.playlists.append({"id": str(uuid.uuid4()), "name": name, "tracks": ids})
                        self.lib["playlists"] = self.playlists
                        save_library(self.lib)
                        self._status(f"Playlist '{name}' created")
                else:
                    pl = self.playlists[self.ov_cursor - 1]
                    pl["tracks"] = pl["tracks"] + [i for i in ids if i not in pl["tracks"]]
                    save_library(self.lib)
                    self._status(f"Added {len(ids)} track(s) to '{pl['name']}'")
                self.multi_sel.clear()
                self.overlay = None

        elif ov == "track_actions":
            tracks = self._visible_tracks()
            t = tracks[self.cursor] if tracks and self.cursor < len(tracks) else None
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(8, self.ov_cursor + 1)
            if ENTER and t:
                i = self.ov_cursor
                if i == 0:   self._play_tracks(tracks, self.cursor)
                elif i == 1: self._enqueue([t["id"]], next_up=True)
                elif i == 2: self._enqueue([t["id"]])
                elif i == 3: self._toggle_favorite(t["id"])
                elif i == 4:
                    self.overlay = "playlist_pick"; self.ov_cursor = 0; return
                elif i == 5:
                    self.overlay = "track_info"; return
                elif i == 6:
                    self._attach_lyrics(t)
                elif i == 7:
                    self._remove_track(t["id"])
                elif i == 8:
                    self._cloud_upload(t)
                self.overlay = None

        elif ov == "queue_actions":
            q  = list(self.queue)
            qi = self.q_cursor
            t  = self.track_by_id(q[qi]) if q and qi < len(q) else None
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor = min(6, self.ov_cursor + 1)
            if ENTER:
                i = self.ov_cursor
                if i == 0 and t:
                    self._play_index(qi)
                elif i == 1 and t:
                    tid = q.pop(qi)
                    ins = self.qi + 1 if qi >= self.qi else self.qi
                    q.insert(min(len(q), ins), tid)
                    self.lib["queue"] = q
                    save_library(self.lib)
                elif i == 2 and qi > 0:
                    q[qi], q[qi - 1] = q[qi - 1], q[qi]
                    if self.qi == qi:       self.lib["queueIndex"] = qi - 1
                    elif self.qi == qi - 1: self.lib["queueIndex"] = qi
                    self.lib["queue"] = q
                    self.q_cursor = qi - 1
                    save_library(self.lib)
                elif i == 3 and qi < len(q) - 1:
                    q[qi], q[qi + 1] = q[qi + 1], q[qi]
                    if self.qi == qi:       self.lib["queueIndex"] = qi + 1
                    elif self.qi == qi + 1: self.lib["queueIndex"] = qi
                    self.lib["queue"] = q
                    self.q_cursor = qi + 1
                    save_library(self.lib)
                elif i == 4 and t:
                    self._toggle_favorite(t["id"])
                elif i == 5:
                    self.overlay = "track_info"; return
                elif i == 6 and qi < len(q):
                    q.pop(qi)
                    self.lib["queue"] = q
                    if self.qi > qi:
                        self.lib["queueIndex"] -= 1
                    self.q_cursor = max(0, qi - 1)
                    save_library(self.lib)
                self.overlay = None

        elif ov in ("help", "lyrics", "track_info"):
            if UP:   self.ov_cursor = max(0, self.ov_cursor - 1)
            if DOWN: self.ov_cursor += 1
            if ov == "lyrics" and key == ord("r") and self.current_track():
                self._want_lyrics(self.current_track(), force=True)
            if ov == "lyrics" and key == ord("L"):
                t = self.current_track()
                if t:
                    self._attach_lyrics(t)
            if key in (ord("?"), ord("l"), ord("i")):
                self.overlay = None

    def _attach_lyrics(self, track: dict):
        p = self._prompt("Path to .lrc or .txt lyrics file", path_complete=True)
        if not p:
            return
        fp = pathlib.Path(os.path.expanduser(p))
        if not fp.is_file():
            self._status(f"Lyrics file not found: {fp}")
            return
        try:
            track["lyrics"] = fp.read_text(encoding="utf-8", errors="ignore").strip()
            save_library(self.lib)
            self._status("Lyrics attached")
        except Exception as e:
            self._status(f"Could not read lyrics: {e}")

    def _key_normal(self, key):
        if key == ord("q"):
            self._quit = True
            return

        if key == ord("t"):
            self._cycle_theme()
            return
        if key == ord("m"):
            if self._muted_from is None or self.lib["volume"] > 0:
                self._muted_from = self.lib["volume"]
                self._set_volume(0)
                self._status("Muted")
            else:
                self._set_volume(self._muted_from)
                self._status("Unmuted")
            return

        if key in (ord("k"), ord("j"), curses.KEY_PPAGE, curses.KEY_NPAGE,
                   curses.KEY_HOME, curses.KEY_END, ord("g"), ord("G")):
            if key in (ord("k"), ord("j")):
                step, times = (curses.KEY_UP if key == ord("k") else curses.KEY_DOWN), 1
            else:
                up = key in (curses.KEY_PPAGE, curses.KEY_HOME, ord("g"))
                step = curses.KEY_UP if up else curses.KEY_DOWN
                times = 10 if key in (curses.KEY_PPAGE, curses.KEY_NPAGE) else self._row_count()
            for _ in range(times):
                self._key_normal(step)
            return

        if key == ord("?"):
            self.overlay = "help"
            self.ov_cursor = 0
            return

        # Global YouTube Search (y) & URL Download (u)
        if key in (ord("y"), ord("Y")):
            self.overlay = "online_search"
            if key == ord("Y"):
                self.online.set_filter("playlists")
            self.online.editing = True
            self.online.caret = len(self.online.query)
            return
        if key == ord("u"):
            url = self._prompt("Paste YouTube video or playlist URL")
            if url:
                self._analyze_and_open(url)
            return

        if key == 9:
            self.tab = (self.tab + 1) % len(TAB_NAMES)
            self.cursor = 0
            return
        if key == curses.KEY_BTAB:
            self.tab = (self.tab - 1) % len(TAB_NAMES)
            self.cursor = 0
            return
        if ord("1") <= key <= ord("5"):
            self.tab = key - ord("1")
            self.cursor = 0
            return

        if key == curses.KEY_UP:
            self.cursor = min(self.cursor, max(0, self._row_count() - 1)) if self.tab != TAB_QUEUE else self.cursor
            if self.tab == TAB_QUEUE:
                self.q_cursor = max(0, self.q_cursor - 1)
            elif self.tab == TAB_DOWNLOADS:
                self.dl_cursor = max(0, self.dl_cursor - 1)
            else:
                self.cursor = max(0, self.cursor - 1)
            return
        if key == curses.KEY_DOWN:
            if self.tab == TAB_QUEUE:
                self.q_cursor = min(max(0, len(self.queue) - 1), self.q_cursor + 1)
            elif self.tab == TAB_DOWNLOADS:
                self.dl_cursor += 1
            else:
                self.cursor += 1
            return

        # Downloads tab controls
        if self.tab == TAB_DOWNLOADS:
            jobs = self.dl.items()
            cur_job = jobs[self.dl_cursor] if jobs and 0 <= self.dl_cursor < len(jobs) else None
            if key == ord(" ") and cur_job:
                if cur_job["state"] in ("Queued", "Downloading", "Processing", "Zipping"):
                    self.dl.pause(cur_job["id"])
                else:
                    self.dl.resume(cur_job["id"])
                return
            if key == ord("r") and cur_job:
                self.dl.resume(cur_job["id"])
                return
            if key == ord("c") and cur_job:
                self.dl.cancel(cur_job["id"])
                return
            if key == ord("x"):
                self.dl.clear_finished()
                self.dl_cursor = 0
                self._status("Cleared finished downloads")
                return
            if key == ord("d") and cur_job:
                if not self.dl.remove(cur_job["id"]):
                    self._status("Cancel or pause active download first")
                else:
                    self.dl_cursor = max(0, self.dl_cursor - 1)
                return

        if key in (curses.KEY_BACKSPACE, 127, 8, curses.KEY_LEFT):
            if self.tab == TAB_LIBRARY:
                if self.search:
                    self.search = ""; self.cursor = 0
                elif self.lib_playlist:
                    self.lib_playlist = None; self.cursor = 0
                elif self.lib_group:
                    self.lib_group = None; self.cursor = 0
                elif self.lib_category != "Overview":
                    self.lib_category = "Overview"; self.cursor = 0
                return
            if key == curses.KEY_LEFT and self.current_track():
                self._skip(False)
            return

        if key == curses.KEY_RIGHT:
            if self.tab == TAB_LIBRARY:
                self._enter_library()
            elif self.current_track():
                self._skip(True)
            return

        if key == ord("/"):
            self.search_mode = True
            self.search = ""
            self.cursor = 0
            return

        if key == 27:
            if self.multi_sel:
                self.multi_sel.clear()
            elif self.search:
                self.search = ""; self.cursor = 0
            return

        if key in (10, 13, curses.KEY_ENTER):
            self._key_enter()
            return

        if key == ord("o"):
            if self.tab == TAB_LIBRARY:
                tracks = self._visible_tracks()
                if tracks and 0 <= self.cursor < len(tracks):
                    self.overlay = "track_actions"; self.ov_cursor = 0
            elif self.tab == TAB_QUEUE and self.queue:
                self.overlay = "queue_actions"; self.ov_cursor = 0
            return

        if key == ord(" "):
            if self.current_track():
                self.mpv.toggle_pause()
            else:
                tracks = self._visible_tracks() if self.tab == TAB_LIBRARY else self.tracks
                if tracks:
                    self._play_tracks(tracks, 0)
            return

        if key == ord("n"): self._next(1);    return
        if key == ord("p"): self._previous(); return
        if key in (ord(">"), ord(".")):
            self._skip(True)
            return
        if key in (ord("<"), ord(",")):
            self._skip(False)
            return

        if key == ord("s"):
            self.lib["shuffle"] = not self.lib["shuffle"]
            self._shuffled.clear()
            self._back.clear()
            self._status("Shuffle " + ("on" if self.lib["shuffle"] else "off"))
            save_library(self.lib)
            return
        if key == ord("r"):
            m = [REPEAT_OFF, REPEAT_ONE, REPEAT_ALL]
            self.lib["repeat"] = m[(m.index(self.lib["repeat"]) + 1) % 3]
            self._status(f"Repeat: {REPEAT_LABEL[self.lib['repeat']]}")
            save_library(self.lib)
            return

        if key in (ord("+"), ord("=")):
            self._set_volume(self.lib["volume"] + 5)
            save_library(self.lib)
            return
        if key == ord("-"):
            self._set_volume(self.lib["volume"] - 5)
            save_library(self.lib)
            return

        if key == ord("f"):
            ids = list(self.multi_sel) if self.multi_sel else self._single_sel_ids()
            for tid in ids:
                self._toggle_favorite(tid)
            self.multi_sel.clear()
            return

        if key == ord("x") and self.tab == TAB_LIBRARY:
            ids = self._single_sel_ids()
            for tid in ids:
                if tid in self.multi_sel: self.multi_sel.discard(tid)
                else:                     self.multi_sel.add(tid)
            return
        if key == ord("A") and self.tab == TAB_LIBRARY:
            if self.multi_sel:
                self.multi_sel.clear()
            else:
                self.multi_sel = {t["id"] for t in self._visible_tracks()}
            return

        if key == ord("e"):
            ids = list(self.multi_sel) if self.multi_sel else self._single_sel_ids()
            if ids:
                self._enqueue(ids)
            self.multi_sel.clear()
            return
        if key == ord("N"):
            ids = list(self.multi_sel) if self.multi_sel else self._single_sel_ids()
            if ids:
                self._enqueue(ids, next_up=True)
            self.multi_sel.clear()
            return

        if key == ord("a"):
            default_dir = "~/Music" if (pathlib.Path.home() / "Music").exists() else "~/"
            path = self._prompt("Add file, folder, or .zip (Tab completes)", initial=default_dir, path_complete=True)
            if path:
                self._add_path(path)
            return

        if key == ord("d") and self.tab == TAB_LIBRARY:
            if self.lib_playlist:
                pl = next((p for p in self.playlists if p["id"] == self.lib_playlist), None)
                ids = set(self.multi_sel) if self.multi_sel else set(self._single_sel_ids())
                if pl and ids:
                    pl["tracks"] = [tid for tid in pl["tracks"] if tid not in ids]
                    save_library(self.lib)
                    self._status("Removed from playlist")
                    self.multi_sel.clear()
                return
            ids = list(self.multi_sel) if self.multi_sel else self._single_sel_ids()
            for tid in ids:
                self._remove_track(tid)
            self.multi_sel.clear()
            return

        if self.tab == TAB_LIBRARY and self.lib_category == "Playlists" and not self.lib_playlist:
            if key == ord("R") and 1 <= self.cursor <= len(self.playlists):
                pl = self.playlists[self.cursor - 1]
                new_name = self._prompt("Rename playlist", initial=pl["name"])
                if new_name:
                    pl["name"] = new_name
                    save_library(self.lib)
                    self._status(f"Renamed playlist to '{new_name}'")
                return
            if key == ord("D") and 1 <= self.cursor <= len(self.playlists):
                pl = self.playlists.pop(self.cursor - 1)
                self.cursor = max(0, self.cursor - 1)
                save_library(self.lib)
                self._status(f"Deleted playlist '{pl['name']}'")
                return

        if key == ord("U") and self.tab == TAB_QUEUE:
            q = list(self.queue); qi = self.q_cursor
            if qi > 0:
                q[qi], q[qi - 1] = q[qi - 1], q[qi]
                if self.qi == qi:       self.lib["queueIndex"] = qi - 1
                elif self.qi == qi - 1: self.lib["queueIndex"] = qi
                self.lib["queue"] = q
                self.q_cursor = qi - 1
                save_library(self.lib)
            return
        if key == ord("D") and self.tab == TAB_QUEUE:
            q = list(self.queue); qi = self.q_cursor
            if qi < len(q) - 1:
                q[qi], q[qi + 1] = q[qi + 1], q[qi]
                if self.qi == qi:       self.lib["queueIndex"] = qi + 1
                elif self.qi == qi + 1: self.lib["queueIndex"] = qi
                self.lib["queue"] = q
                self.q_cursor = qi + 1
                save_library(self.lib)
            return
        if key == ord("c") and self.tab == TAB_QUEUE:
            self._cancel_fade()
            self.lib["queue"] = []; self.lib["queueIndex"] = 0
            self.mpv.set_pause(True)
            save_library(self.lib)
            self._status("Queue cleared")
            return
        if key == ord("S") and self.tab == TAB_QUEUE:
            self._shuffle_upcoming()
            return

        if key == ord("T"): self.overlay = "sleep";      self.ov_cursor = 0; return
        if key == ord("l"): self.overlay = "lyrics";     self.ov_cursor = 0; return
        if key == ord("L"):
            t = self.current_track()
            if t:
                self._attach_lyrics(t)
            return
        if key == ord("i"): self.overlay = "track_info"; self.ov_cursor = 0; return
        if key == ord("S"): self.overlay = "sort";       self.ov_cursor = 0; return
        if key == ord("P"): self.overlay = "playlist_pick"; self.ov_cursor = 0; return

    def _row_count(self) -> int:
        """Rows in the list under the cursor (for Home/End and clamping)."""
        if self.tab == TAB_QUEUE:
            return len(self.queue)
        if self.tab == TAB_DOWNLOADS:
            return len(self.dl.items())
        if self.tab == TAB_HOME:
            return len(QUICK_ACCESS_ITEMS)
        if self.tab == TAB_SETTINGS:
            return sum(1 for r in SETTINGS_ROWS if r[2] not in ("section", "sep", "info"))
        if self.lib_category == "Overview" and not self.search:
            return 7
        if self.lib_category == "Playlists" and not self.lib_playlist:
            return len(self.playlists) + 1
        if self.lib_category in ("Albums", "Artists", "Folders") and not self.lib_group:
            return len(self._group_items())
        return len(self._visible_tracks())

    def _key_enter(self):
        if self.tab == TAB_HOME:
            if 0 <= self.cursor < len(QUICK_ACCESS_ITEMS):
                _, cat_name = QUICK_ACCESS_ITEMS[self.cursor]
                self.lib_category = cat_name
                self.lib_group    = None
                self.lib_playlist = None
                self.cursor       = 0
                self.tab          = TAB_LIBRARY
        elif self.tab == TAB_DOWNLOADS:
            jobs = self.dl.items()
            if jobs and 0 <= self.dl_cursor < len(jobs):
                job = jobs[self.dl_cursor]
                if job["state"] == "Completed" and job.get("audio", True):
                    dl_tracks = [t for t in self.tracks if t.get("downloadId") == job["id"]]
                    if not dl_tracks:
                        for fp in job.get("files", []):
                            if pathlib.Path(fp).is_file():
                                tr = make_track(fp)
                                tr["downloadId"] = job["id"]
                                dl_tracks.append(tr)
                        if dl_tracks:
                            self.lib["tracks"] = merge_tracks(self.tracks, dl_tracks)
                            save_library(self.lib)
                    if dl_tracks:
                        self._play_tracks(dl_tracks, 0)
                    else:
                        self._status("Downloaded audio files not found on disk")
                elif job["state"] in ("Paused", "Failed", "Cancelled"):
                    self.dl.resume(job["id"])
        elif self.tab == TAB_LIBRARY:
            self._enter_library()
        elif self.tab == TAB_QUEUE:
            if self.queue and 0 <= self.q_cursor < len(self.queue):
                self._play_index(self.q_cursor)
        elif self.tab == TAB_SETTINGS:
            self._enter_settings()

    def _enter_library(self):
        cat = self.lib_category
        if self.search and cat == "Overview":
            tracks = self._visible_tracks()
            if tracks and self.cursor < len(tracks):
                self._play_tracks(tracks, self.cursor)
            return

        if cat == "Overview":
            sections = ["All Songs", "Albums", "Artists", "Folders", "Favorites", "Recently Played", "Playlists"]
            if self.cursor < len(sections):
                self.lib_category = sections[self.cursor]
                self.lib_group    = None
                self.lib_playlist = None
                self.cursor       = 0
        elif cat in ("Albums", "Artists", "Folders") and not self.lib_group:
            groups = self._group_items()
            if self.cursor < len(groups):
                self.lib_group = groups[self.cursor]
                self.cursor    = 0
        elif cat == "Playlists" and not self.lib_playlist:
            if self.cursor == 0:
                name = self._prompt("New playlist name")
                if name:
                    self.playlists.append({"id": str(uuid.uuid4()), "name": name, "tracks": []})
                    self.lib["playlists"] = self.playlists
                    save_library(self.lib)
                    self._status(f"Playlist '{name}' created")
            elif self.cursor <= len(self.playlists):
                pl = self.playlists[self.cursor - 1]
                self.lib_playlist = pl["id"]
                self.cursor       = 0
        else:
            tracks = self._visible_tracks()
            if tracks and self.cursor < len(tracks):
                if self.multi_sel:
                    tid = tracks[self.cursor]["id"]
                    if tid in self.multi_sel: self.multi_sel.discard(tid)
                    else:                     self.multi_sel.add(tid)
                else:
                    self._play_tracks(tracks, self.cursor)

    def _enter_settings(self):
        rows     = SETTINGS_ROWS
        sel_rows = [i for i, r in enumerate(rows) if r[2] not in ("section", "sep", "info")]
        if not sel_rows or self.cursor >= len(sel_rows):
            return
        _, key, kind = rows[sel_rows[self.cursor]]

        if kind == "bool":
            self.settings[key] = not self.settings.get(key, False)
            self.lib["settings"] = self.settings
            if key == "equalizer":
                self._apply_audio_effects()
            save_library(self.lib)
            self._status(f"{key}: {'On' if self.settings[key] else 'Off'}")
        elif kind == "text":
            val = self._prompt("Download directory", initial=str(self.settings.get(key, "")), path_complete=True)
            if val:
                self.settings[key] = str(pathlib.Path(os.path.expanduser(val)))
                self.lib["settings"] = self.settings
                save_library(self.lib)
                self._status("Download directory updated")
        elif kind == "choice":
            ov_map = {
                "speed":         "speed",
                "skipForward":   "skip_fwd",
                "skipBackward":  "skip_bwd",
                "preset":        "eq_preset",
                "bass":          "bass",
                "audioFormat":   "audio_fmt",
                "audioQuality":  "audio_qual",
                "videoQuality":  "video_qual",
                "dlConcurrency": "dl_conc",
                "theme":         "theme",
                "crossfade":     "crossfade",
            }
            self.overlay = ov_map[key]
            _, choices, cur_val = choice_spec(self, self.overlay)
            self.ov_cursor = next((i for i, v in enumerate(choices) if v == cur_val), 0)
        elif kind == "action":
            if key == "__add__":
                default_dir = "~/Music" if (pathlib.Path.home() / "Music").exists() else "~/"
                path = self._prompt("Add file, folder, or .zip", initial=default_dir, path_complete=True)
                if path:
                    self._add_path(path)
            elif key == "__rescan__":
                self._rescan_folders()
            elif key == "__prune__":
                before = len(self.tracks)
                avail_ids = {t["id"] for t in self.tracks if pathlib.Path(t["path"]).exists()}
                self.lib["tracks"] = [t for t in self.tracks if t["id"] in avail_ids]
                self.lib["queue"]  = [i for i in self.queue if i in avail_ids]
                save_library(self.lib)
                self._status(f"Removed {before - len(self.lib['tracks'])} unavailable entries")
            elif key == "__clear_hist__":
                self.lib["history"] = {}
                save_library(self.lib)
                self._status("Play history cleared")
            elif key == "__cloud_sync__":
                self._cloud_pull()
            elif key == "__cloud_backup__":
                self._cloud_backup()
            elif key == "__backup__":
                self._save_backup()
            elif key == "__restore__":
                self._restore_backup()
            elif key == "__sign_out__":
                from . import cloud
                cloud.clear_session()
                self.account = cloud.account_summary(None)
                self._status("Signed out. Run 'hertix login' to switch accounts.", dur=5.0)
            elif key == "__help__":
                self.overlay = "help"; self.ov_cursor = 0

    # ── main loop ─────────────────────────────────────────────────────────

    def _tick(self):
        now = time.time()
        dt  = now - self._last_tick
        self._last_tick = now

        self._handle_mpv_events()
        self._handle_download_events()
        self._handle_lyrics_events()
        while self._cloud_done:
            self._cloud_done.pop(0)()
        self._apply_theme()
        self._maybe_start_fade()

        if not self._fade and self.lib.get("volume") != self.mpv.volume:
            self.lib["volume"] = self.mpv.volume
            save_library(self.lib)

        if not self.mpv.paused and not self.mpv.idle:
            self._heard_ms += dt * 1000
            t = self.current_track()
            if t and self._heard_ms >= 5000 and self._counted_id != t["id"]:
                self._record_play(t["id"])

        self._check_sleep()
        self._publish()

        if self.settings.get("rememberPosition", True):
            self.lib["position"] = int(self.mpv.position * 1000)

        if now - self._last_save >= 5.0:
            self._last_save = now
            if not self.mpv.paused and not self.mpv.idle:
                save_library(self.lib)

    def run(self):
        self.scr.nodelay(True)
        self.scr.keypad(True)
        curses.curs_set(0)
        curses.noecho()

        self._apply_theme()
        curses.mousemask(curses.BUTTON1_CLICKED | curses.BUTTON4_PRESSED
                         | getattr(curses, "BUTTON5_PRESSED", 0x200000))
        if self.mpris.start():
            # Hertix speaks MPRIS itself; mpv's own plugin would show a second
            # player whose next/previous cannot see the queue.
            self._mpv_args = ["--load-scripts=no"]
        self.mpv = MpvIPC(self._mpv_args)
        self.mpv.start(
            volume=self.lib.get("volume", 80),
            speed=float(self.settings.get("speed", 1.0)),
        )
        self._apply_audio_effects()

        for p in self._initial_paths:
            self._add_path(p)

        if self.settings.get("restoreTrack", True) and self.queue:
            qi  = self.lib.get("queueIndex", 0)
            pos = self.lib.get("position", 0) if self.settings.get("rememberPosition", True) else 0
            track = self.track_by_id(self.queue[qi]) if 0 <= qi < len(self.queue) else None
            if track and pathlib.Path(track["path"]).exists():
                self._play_index(qi, seek_ms=pos, paused=True)
                self._status(f"Restored (paused): {track['title']}")

        last_draw = 0.0
        last_tick = 0.0
        pending_nav = [0]
        pid_path = pathlib.Path(os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")) / "hertix-tui.pid"
        try:
            pid_path.write_text(str(os.getpid()))
        except OSError:
            pass
        signal.signal(signal.SIGUSR1, lambda *_: pending_nav.__setitem__(0, 1))
        signal.signal(signal.SIGUSR2, lambda *_: pending_nav.__setitem__(0, -1))
        for sig in (signal.SIGTERM, signal.SIGHUP):
            signal.signal(sig, lambda *_: setattr(self, "_quit", True))

        try:
            while not self._quit:
                if pending_nav[0] != 0:
                    nav = pending_nav[0]
                    pending_nav[0] = 0
                    if nav > 0:
                        self._next(1)
                    else:
                        self._previous()

                self._handle_media_keys()

                while True:
                    try:
                        key = self.scr.get_wch()
                    except curses.error:
                        break
                    if isinstance(key, str):
                        if ord(key) > 126:
                            # Not a shortcut, but a real letter in a search.
                            if self.overlay == "online_search":
                                self._key_online_search(key)
                            elif self.search_mode and key.isprintable():
                                self.search += key
                                self.cursor = 0
                            continue
                        key = ord(key)
                    self._handle_key(key)
                    if self._quit:
                        break

                self._poll_online()
                now = time.time()
                if self._fade and now - last_draw >= 0.05:
                    self._step_fade()
                if now - last_tick >= 0.25:
                    self._tick()
                    last_tick = now

                if now - last_draw >= 0.05:
                    self._draw()
                    last_draw = now

                time.sleep(0.02)
        finally:
            self._stop_preview()
            try:
                pid_path.unlink(missing_ok=True)
            except OSError:
                pass

        self._cancel_fade()
        if self.settings.get("rememberPosition", True):
            self.lib["position"] = int(self.mpv.position * 1000)
        save_library(self.lib)
        self.mpris.stop()
        self.artwork.sync_kitty(None)
        self.dl.stop()
        self.mpv.stop()


USAGE = """Usage: hertix [files or folders...]
  hertix login | logout        cloud account
  hertix backup [file]         save playlists, favorites and song details
  hertix restore <file>        merge a backup made on this PC or the phone
  hertix themes                list themes (change inside the player with t)
While it runs, media keys and `playerctl -p hertix` control it."""


def _running() -> bool:
    path = pathlib.Path(os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")) / "hertix-tui.pid"
    try:
        pid = int(path.read_text())
        return b"hertix" in pathlib.Path(f"/proc/{pid}/cmdline").read_bytes().lower()
    except (OSError, ValueError):
        return False


def _backup_command(action: str, args: list) -> int:
    lib = load_library()
    try:
        if action == "backup":
            print(f"Saved {backup.save_backup(lib, args[0] if args else '~/hertix-library.json')}")
            return 0
        if not args:
            print(USAGE, file=sys.stderr)
            return 2
        if _running():
            print("Hertix is open and would overwrite the change. Use Settings > Restore there, "
                  "or quit it first.", file=sys.stderr)
            return 1
        result = backup.restore_library(lib, backup.read_backup(args[0]))
        save_library(lib)
        print("Restored {playlists} playlists, {favorites} favorites; "
              "{matched} songs matched, {missing} not on this PC".format(**result))
        return 0
    except (OSError, ValueError, TypeError, AttributeError) as e:
        print(f"{action} failed: {e}", file=sys.stderr)
        return 1


def main():
    from hertix_tui import cloud

    args = sys.argv[1:]
    if args and args[0] in ("-h", "--help", "help"):
        print(USAGE)
        return
    if args and args[0] in ("-V", "--version"):
        from hertix_tui import __version__
        print(f"hertix {__version__}")
        return
    if args and args[0] == "themes":
        print("\n".join(theme.theme_names()))
        return
    if args and args[0] in ("backup", "restore"):
        sys.exit(_backup_command(args[0], args[1:]))
    if args and args[0] == "logout":
        cloud.clear_session()
        print("Signed out of Hertix.")
        return

    if not shutil.which("mpv"):
        print("Error: mpv is required but not found in PATH.", file=sys.stderr)
        sys.exit(1)

    force_login = bool(args and args[0] == "login")
    initial_paths = args[1:] if force_login else args

    if cloud.is_configured():
        sess = None if force_login else cloud.ensure_valid_session()
        if sess is None:
            sess = cloud.interactive_login()
        if sess is not None:
            email = (sess.get("user") or {}).get("email")
            if email:
                print(f"♫  Signed in as {email} — syncing songs...")
            added = cloud.sync_cloud_songs(sess)
            if added:
                print(f"   Added {added} cloud track(s) to library.")

    def _run(stdscr):
        theme.init_colors()
        app = HertixTUI(stdscr, initial_paths=initial_paths)
        app.run()

    try:
        curses.wrapper(_run)
    except KeyboardInterrupt:
        pass

    print("\n♫  Hertix TUI closed.\n")

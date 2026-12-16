"""Hertix TUI tests: python3 -B -m unittest discover -s tests/tui"""

import json
import os
import pathlib
import random
import sys
import tempfile
import threading
import time
import unittest
import uuid
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
_HOME = tempfile.mkdtemp(prefix="hertix-test-")
os.environ.update(HOME=_HOME, XDG_CONFIG_HOME=f"{_HOME}/.config")

from hertix_tui import app as app_module, backup, cloud, cloudsync, crossfade, data, downloader, lyrics, theme  # noqa: E402
from hertix_tui.app import HertixTUI  # noqa: E402
from hertix_tui.online_search import OnlineSearch  # noqa: E402


def song(tid, title, artist="Anirudh", seconds=200, **extra):
    return {"id": tid, "title": title, "artist": artist, "album": "A", "durationMs": seconds * 1000,
            "filename": f"{title}.mp3", "path": f"/music/{title}.mp3", "format": "MP3", **extra}


def library(*tracks):
    return {**data.empty_library(), "tracks": list(tracks)}


class OnlineFeed(unittest.TestCase):
    def test_video_search_does_not_wait_for_the_slower_provider(self):
        finish_slow_search = threading.Event()

        def slow_search(_query):
            finish_slow_search.wait(2)
            return []

        expected = [{"title": "Fast result"}]
        try:
            with mock.patch.object(downloader, "_search_youtube_videos", slow_search), \
                    mock.patch.object(downloader, "_ytm_search_http", return_value=expected):
                started = time.monotonic()
                self.assertEqual(downloader.search_youtube("clip", "videos"), expected)
                self.assertLess(time.monotonic() - started, 1)
        finally:
            finish_slow_search.set()

    def test_opening_with_saved_session_does_not_wait_for_cloud(self):
        with mock.patch.object(sys, "argv", ["hertix"]), \
                mock.patch.object(cloud, "is_configured", return_value=True), \
                mock.patch.object(cloud, "load_session", return_value={"access_token": "cached"}), \
                mock.patch.object(cloud, "ensure_valid_session") as refresh, \
                mock.patch.object(theme, "init_colors"), \
                mock.patch.object(app_module, "HertixTUI") as app, \
                mock.patch.object(app_module.curses, "wrapper", side_effect=lambda run: run(mock.Mock())), \
                mock.patch.object(app_module.shutil, "which", return_value="mpv"), \
                mock.patch("builtins.print"):
            app_module.main()
            app.return_value._cloud_pull.assert_called_once_with()
            app.return_value.run.assert_called_once_with()
            refresh.assert_not_called()

    def test_debounce_and_late_response(self):
        now = 0
        first_started = threading.Event()
        finish_first = threading.Event()
        requests = []

        def search(query, kind):
            requests.append((query, kind))
            if query == "first":
                first_started.set()
                finish_first.wait(2)
            return [{"title": query}]

        def poll_until(predicate):
            deadline = time.monotonic() + 2
            while not predicate() and time.monotonic() < deadline:
                feed.poll()
                time.sleep(0.005)
            self.assertTrue(predicate())

        feed = OnlineSearch(search, clock=lambda: now)
        feed.edit("fi")
        now = 0.2
        feed.edit("rst")
        feed.poll()
        self.assertEqual(requests, [])
        now = 1
        feed.poll()
        self.assertTrue(first_started.wait(1))
        feed.query = "second"
        feed.schedule(immediate=True)
        try:
            poll_until(lambda: feed.selected == {"title": "second"})
        finally:
            finish_first.set()
        poll_until(lambda: not feed._active)
        self.assertEqual(feed.selected, {"title": "second"})
        self.assertEqual(requests, [("first", "videos"), ("second", "videos")])

    def test_online_transport_pause_leaves_library_paused_until_preview_stops(self):
        app = HertixTUI(mock.Mock())
        app.mpv = mock.Mock(paused=False, idle=False, _load_gen=3)
        app.mpv.set_pause.side_effect = lambda paused: setattr(app.mpv, "paused", paused)
        preview = mock.Mock()
        app._pause_library_for_preview()
        app._preview_media_key(preview, "pause", None)
        preview.set_paused.assert_called_once_with(True)
        self.assertTrue(app.mpv.paused)
        app._preview_media_key(preview, "stop", None)
        preview.stop.assert_called_once()
        self.assertFalse(app.mpv.paused)

    def test_playlist_install_retains_selection_and_queues_only_checked_tracks(self):
        app = HertixTUI(mock.Mock())
        app.dl = mock.Mock()
        entries = [{"title": title} for title in ("First", "Second", "Third")]
        media = {"playlist": True, "title": "My mix", "entries": entries, "count": 3}
        app._open_youtube_playlist(media, back="online_search")
        picker = app.youtube_playlist
        picker.media, picker.entries = media, entries
        picker.checked = {0, 1, 2}
        picker.cursor = 1
        app._key_youtube_playlist(ord(" "))
        app._key_youtube_playlist(10)
        self.assertEqual(app.overlay, "dl_options")
        app._key_overlay(27)
        self.assertEqual(app.overlay, "youtube_playlist")
        self.assertEqual(picker.checked, {0, 2})
        app._key_youtube_playlist(10)
        app._key_overlay(10)
        job_media = app.dl.enqueue.call_args.args[0]
        self.assertEqual(job_media["entries"], [entries[0], entries[2]])
        self.assertEqual(job_media["count"], 2)
        self.assertTrue(app.dl.enqueue.call_args.kwargs["install_to_library"])
        self.assertTrue(app.dl.enqueue.call_args.kwargs["create_playlist"])


class Themes(unittest.TestCase):
    def test_auto_follows_dmon_and_falls_back(self):
        with mock.patch.object(theme, "DMON_TOKENS", pathlib.Path(_HOME) / "none.json"):
            self.assertEqual(theme.resolve("auto"), (None, False))
        tokens = pathlib.Path(_HOME) / "tokens.json"
        tokens.write_text(json.dumps({"colors": {"accent": "#FF8800", "fg": "bad"}}))
        with mock.patch.object(theme, "DMON_TOKENS", tokens):
            palette, paint = theme.resolve("auto")
        self.assertEqual((palette["accent"], palette["fg"], paint), ("#FF8800", theme.BUILTIN["void"]["fg"], False))

    def test_custom_theme_and_256_mapping(self):
        folder = pathlib.Path(_HOME) / "themes"
        folder.mkdir(exist_ok=True)
        (folder / "mine.json").write_text('{"colors": {"accent": "#123456"}}')
        with mock.patch.object(theme, "CUSTOM_DIR", folder):
            self.assertIn("mine", theme.theme_names())
            self.assertEqual(theme.resolve("mine")[0]["accent"], "#123456")
        self.assertEqual((theme.xterm256("#000000"), theme.xterm256("#FF0000"), theme.xterm256("#808080")),
                         (16, 196, 244))


class Lyrics(unittest.TestCase):
    def test_strict_matching(self):
        good = {"trackName": "Hukum", "artistName": "Anirudh", "duration": 201, "syncedLyrics": "[00:01.00]a"}
        wrong = {"trackName": "Hukum", "artistName": "Somebody Else", "duration": 90, "syncedLyrics": "x"}
        self.assertEqual(lyrics.select([wrong, good], "Hukum", "Anirudh", 200), "[00:01.00]a")
        self.assertIsNone(lyrics.select([wrong], "Hukum", "Anirudh", 200))
        self.assertIsNone(lyrics.select([good], "Different Song", "Anirudh", 200))

    def test_youtube_titles_are_cleaned(self):
        self.assertEqual(lyrics.clean_title("Hukum (Official Lyric Video) | Jailer"), "Hukum")
        self.assertEqual(lyrics.clean_title("Song (Reprise)"), "Song (Reprise)")
        self.assertEqual(lyrics.clean_artist("Sun TV Music"), "")
        self.assertEqual(lyrics.tokens("காதல் பாடல்"), ["காதல்", "பாடல்"])

    def test_find_asks_with_cleaned_title(self):
        seen = []

        def get(path, params):
            seen.append(params)
            return []

        self.assertIsNone(lyrics.find(song("1", "Hukum (Official Video)"), get=get))
        self.assertEqual(seen[0], {"track_name": "Hukum", "artist_name": "Anirudh"})


class Backups(unittest.TestCase):
    def test_phone_backup_matches_songs_by_name_not_id(self):
        lib = library(song("pc1", "Hukum"), song("pc2", "Badass"))
        lib["playlists"] = [{"id": "p", "name": "Mix", "tracks": ["pc2"]}]
        phone = {"version": 2, "tracks": [
            {"id": "a", "title": "Hukum", "artist": "Anirudh", "durationMs": 201000},
            {"id": "b", "title": "Not Here", "artist": "X", "durationMs": 1000}],
            "playlists": [{"id": "p", "name": "Road", "tracks": ["a", "b"]}],
            "favorites": ["a"], "history": {"a": {"count": 7, "lastPlayed": 5000}}}
        result = backup.restore_library(lib, phone)
        self.assertEqual(result, {"matched": 1, "missing": 1, "playlists": 1, "favorites": 1})
        self.assertEqual(lib["playlists"], [{"id": "p", "name": "Road", "tracks": ["pc1", "pc2"]}])
        self.assertEqual(lib["history"]["pc1"], {"count": 7, "lastPlayed": 5})

    def test_export_round_trip_and_refuses_to_clobber(self):
        lib = library(song("1", "Hukum", added=10))
        lib["favorites"] = ["1"]
        target = backup.save_backup(lib, f"{_HOME}/b.json")
        saved = backup.read_backup(str(target))
        self.assertEqual((saved["version"], saved["tracks"][0]["added"], saved["favorites"]), (2, 10000, ["1"]))
        other = pathlib.Path(_HOME) / "notes.txt"
        other.write_text("keep me")
        with self.assertRaises(ValueError):
            backup.save_backup(lib, str(other))


def remote(**rows):
    return {"library_items": [], "playlists": [], "playlist_items": [], "favorites": [], **rows}


class Cloud(unittest.TestCase):
    def test_pull_adds_without_removing(self):
        lib = library(song("pc1", "Hukum"), song("pc2", "Mine"))
        lib["favorites"] = ["pc2"]
        cloud = remote(
            library_items=[{"id": "c1", "title": "Hukum", "artist": "Anirudh", "duration_ms": 200000}],
            favorites=[{"library_item_id": "c1", "active": True}],
            playlists=[{"id": "pl", "name": "Phone", "deleted_at": None}],
            playlist_items=[{"id": "i", "playlist_id": "pl", "library_item_id": "c1", "position": 0}])
        summary = cloudsync.apply_remote(lib, cloud, [], {})
        self.assertEqual(summary, {"songs": 0, "favorites": 1, "playlists": 1})
        self.assertEqual(lib["favorites"], ["pc1", "pc2"])
        self.assertEqual(lib["playlists"][0]["tracks"], ["pc1"])
        self.assertEqual(cloudsync.apply_remote(lib, cloud, [], {})["playlists"], 0)

    def test_backup_only_creates_missing_rows(self):
        lib = library(song("pc1", "Hukum"), song("pc2", "New"))
        lib["favorites"] = ["pc1", "pc2"]
        lib["playlists"] = [{"id": "gone", "name": "Deleted on phone", "tracks": ["pc2"]}]
        deleted = str(uuid.uuid5(uuid.NAMESPACE_URL, "hertix:me:playlist:gone"))
        cloud = remote(
            library_items=[{"id": "c1", "title": "Hukum", "artist": "Anirudh", "duration_ms": 200000}],
            favorites=[{"library_item_id": "c1", "active": False}],
            playlists=[{"id": deleted, "name": "Deleted on phone", "deleted_at": "2026-01-01"}])
        plan = cloudsync.plan_backup(lib, cloud, "me")
        self.assertTrue(all(op["expected_version"] == 0 for op in plan))
        self.assertEqual([op["entity_type"] for op in plan], ["library_items", "favorites"])
        self.assertNotIn("c1", [op["entity_id"] for op in plan])  # unfavourite on phone stays

    def test_playlist_item_id_matches_android(self):
        value = uuid.UUID(cloudsync.item_uuid("a", "b"))
        self.assertEqual(value.version, 3)
        self.assertEqual(value, uuid.UUID(bytes=__import__("hashlib").md5(b"a:b").digest(), version=3))

    def test_startup_sync_no_longer_crashes(self):
        from hertix_tui import cloud
        track = song("new", "FromCloud")
        with mock.patch.object(cloud, "get_config", return_value=("u", "k")), \
                mock.patch.object(cloudsync, "fetch_remote", return_value=remote()), \
                mock.patch.object(cloudsync, "download_objects", return_value=([track], {})), \
                mock.patch.object(cloud, "load_library", return_value=library()), \
                mock.patch.object(cloud, "save_library") as save:
            self.assertEqual(cloud.sync_cloud_songs({"access_token": "t"}), 1)
        self.assertEqual(save.call_args[0][0]["tracks"], [track])


class Playback(unittest.TestCase):
    def app(self, size=4, **state):
        app = HertixTUI.__new__(HertixTUI)
        app.lib = {**data.empty_library(), "queue": [str(i) for i in range(size)], **state}
        app._shuffled, app._back = set(), []
        return app

    def test_repeat_one_repeats_at_end_but_next_moves_on(self):
        app = self.app(repeat=data.REPEAT_ONE)
        self.assertEqual((app._upcoming(auto=True), app._upcoming(auto=False)), (0, 1))

    def test_end_of_queue(self):
        self.assertIsNone(self.app(queueIndex=3)._upcoming(auto=True))
        self.assertEqual(self.app(queueIndex=3, repeat=data.REPEAT_ALL)._upcoming(auto=True), 0)

    def test_shuffle_plays_each_song_once_then_stops(self):
        random.seed(1)
        app = self.app(size=8, shuffle=True)
        heard = [0]
        while (index := app._upcoming(auto=True)) is not None:
            heard.append(index)
            app.lib["queueIndex"] = index
        self.assertEqual(sorted(heard), list(range(8)))

    def test_crossfade_curve_and_limits(self):
        self.assertEqual(crossfade.effective_fade(6, 8.0), 4.0)
        self.assertEqual(crossfade.effective_fade(0, 200.0), 0.0)
        down, up = crossfade.gains(0.5)
        self.assertAlmostEqual(down ** 2 + up ** 2, 1.0)

        class Engine:
            def set_volume(self, v):
                self.volume = v

        old, new = Engine(), Engine()
        fade = crossfade.Crossfade(new, 1, 2.0, now=0.0)
        self.assertFalse(fade.step(old, 80, paused=True, now=5.0))
        self.assertTrue(fade.step(old, 80, paused=False, now=7.0))
        self.assertEqual((old.volume, new.volume), (0, 80))


if __name__ == "__main__":
    unittest.main()

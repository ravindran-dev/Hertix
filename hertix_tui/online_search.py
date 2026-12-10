"""Debounced online search state. Only the UI thread changes the visible results."""

from collections import OrderedDict
import queue
import subprocess
import threading
import time

from .downloader import SEARCH_FILTERS, analyze_url, search_youtube


class OnlineSearch:
    def __init__(self, search=search_youtube, clock=time.monotonic):
        self.query = ""
        self.caret = 0
        self.editing = True
        self.kind = "videos"
        self.results = []
        self.cursor = 0
        self.top = 0
        self.error = ""
        self.due = None
        self._search = search
        self._clock = clock
        self._generation = 0
        self._active = set()
        self._completed = queue.SimpleQueue()
        self._cache = OrderedDict()

    @property
    def selected(self):
        return self.results[self.cursor] if self.cursor < len(self.results) else None

    @property
    def loading(self):
        return self.due is not None or self._generation in self._active

    def schedule(self, immediate=False, retry=False):
        self._generation += 1
        self.results = []
        self.cursor = self.top = 0
        self.error = ""
        self.due = None
        key = (" ".join(self.query.split()), self.kind)
        if len(key[0]) < 2:
            return
        if not retry and key in self._cache:
            self.results = self._cache[key]
            self._cache.move_to_end(key)
            return
        self.due = self._clock() + (0 if immediate else 0.25)

    def edit(self, text, delete_before=False, delete_after=False):
        start = self.caret - 1 if delete_before and self.caret else self.caret
        end = min(len(self.query), self.caret + int(delete_after))
        query = self.query[:start] + text + self.query[end:]
        if query != self.query and len(query) <= 100:
            self.query, self.caret = query, start + len(text)
            self.schedule()

    def cycle_filter(self):
        current = SEARCH_FILTERS.index(self.kind)
        self.set_filter(SEARCH_FILTERS[(current + 1) % len(SEARCH_FILTERS)])

    def set_filter(self, kind):
        if self.kind != kind:
            self.kind = kind
            self.schedule(immediate=True)

    def move(self, step):
        self.cursor = max(0, min(len(self.results) - 1, self.cursor + step))

    def poll(self, visible=True):
        while True:
            try:
                generation, key, results, error = self._completed.get_nowait()
            except queue.Empty:
                break
            self._active.discard(generation)
            if not error:
                self._cache[key] = results
                self._cache.move_to_end(key)
                if len(self._cache) > 24:
                    self._cache.popitem(last=False)
            if generation == self._generation:
                self.results, self.error = results, error
        if not visible or self.due is None or self._clock() < self.due or len(self._active) >= 2:
            return
        self.due = None
        generation = self._generation
        key = (" ".join(self.query.split()), self.kind)
        self._active.add(generation)

        def work():
            try:
                self._completed.put((generation, key, self._search(*key), ""))
            except Exception as exc:
                message = " ".join(str(exc).split())[:240] or "Could not reach YouTube."
                self._completed.put((generation, key, [], message))

        threading.Thread(target=work, daemon=True).start()


class PlaylistPicker:
    """Fetch playlist contents outside the UI thread and retain its current selection."""

    def __init__(self, resolve=analyze_url):
        self._resolve = resolve
        self._completed = queue.SimpleQueue()
        self._working = False
        self.open(None)

    def open(self, item):
        self.item = dict(item) if item else None
        self.media = None
        self.entries = []
        self.checked = set()
        self.error = ""
        self.cursor = self.top = 0

    def poll(self, visible):
        try:
            item, media, error = self._completed.get_nowait()
        except queue.Empty:
            pass
        else:
            self._working = False
            if item is self.item:
                self.media, self.error = media, error
                self.entries = media["entries"] if media else []
                self.checked = set(range(len(self.entries)))

        if not visible or not self.item or self.media or self.error or self._working:
            return
        item = self.item
        self._working = True

        def work():
            try:
                media = item if item.get("entries") else self._resolve(item["url"])
                if not media["playlist"] or not media["entries"]:
                    raise ValueError("This playlist has no downloadable tracks.")
                self._completed.put((item, media, ""))
            except subprocess.TimeoutExpired:
                self._completed.put((item, None, "YouTube took too long to load this playlist."))
            except Exception as exc:
                self._completed.put((item, None, " ".join(str(exc).split()) or "Could not load playlist."))

        threading.Thread(target=work, daemon=True).start()

    def move(self, step):
        self.cursor = max(0, min(len(self.entries) - 1, self.cursor + step))

    def toggle(self, index):
        if 0 <= index < len(self.entries):
            self.checked.symmetric_difference_update((index,))

    def selected_media(self):
        if not self.checked:
            return None
        entries = [self.entries[i] for i in sorted(self.checked)]
        return {**self.media, "entries": entries, "count": len(entries)}

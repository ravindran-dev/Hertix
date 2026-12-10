"""Debounced online search state. Only the UI thread changes the visible results."""

from collections import OrderedDict
import queue
import threading
import time

from .downloader import SEARCH_FILTERS, search_youtube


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
        self.due = self._clock() + (0 if immediate else 0.38)

    def edit(self, text, delete_before=False, delete_after=False):
        start = self.caret - 1 if delete_before and self.caret else self.caret
        end = min(len(self.query), self.caret + int(delete_after))
        query = self.query[:start] + text + self.query[end:]
        if query != self.query and len(query) <= 100:
            self.query, self.caret = query, start + len(text)
            self.schedule()

    def cycle_filter(self):
        current = SEARCH_FILTERS.index(self.kind)
        self.kind = SEARCH_FILTERS[(current + 1) % len(SEARCH_FILTERS)]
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

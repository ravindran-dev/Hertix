"""Capture small synchronized video frames from an isolated mpv preview process."""

import json
from functools import lru_cache
import os
from pathlib import Path
import queue
import signal
import socket
import struct
import subprocess
import tempfile
import threading
import time
from urllib.parse import parse_qs, urlsplit
from urllib.request import urlopen
import zlib

from .downloader import valid_youtube_url

PREVIEW_SECONDS = 18
FRAME_INTERVAL = 0.16
STARTUP_TIMEOUT = 14
FORMAT = "b[height<=360]/bv[height<=240]+ba/b[height<=480]/bv[height<=360]+ba/bestaudio"
THUMBNAIL_SLOTS = threading.BoundedSemaphore(2)


@lru_cache(maxsize=24)
def _thumbnail(video_id):
    with urlopen(f"https://i.ytimg.com/vi/{video_id}/mqdefault.jpg", timeout=5) as response:
        jpeg = response.read(256 * 1024)
    result = subprocess.run(
        ["ffmpeg", "-v", "error", "-i", "pipe:0", "-frames:v", "1", "-pix_fmt", "rgb24",
         "-c:v", "png", "-pred", "none", "-f", "image2pipe", "pipe:1"],
        input=jpeg, capture_output=True, check=True, timeout=2,
    )
    return result.stdout


def _terminate(proc, sig=signal.SIGTERM):
    if proc is not None and proc.poll() is None:
        try:
            os.killpg(proc.pid, sig)
        except ProcessLookupError:
            pass


class Preview:
    """One selection, with control messages and frames kept off the curses thread."""

    def __init__(self, url, volume, full=False, muted=True, *, _local=False):
        self.url = str(url) if _local else valid_youtube_url(url)
        self.full = full
        self.muted = muted
        self.paused = False
        self.position = 0.0
        self.duration = 0.0
        self.state = "Loading preview"
        self.frame = None
        self.thumbnail = None
        self.sequence = 0
        self._process = None
        self._stop = threading.Event()
        self._commands = queue.SimpleQueue()
        self._messages = queue.SimpleQueue()
        self._latest_frame = None
        self._times = {}
        threading.Thread(target=self._run, args=(volume,), daemon=True).start()
        if not _local:
            threading.Thread(target=self._load_thumbnail, daemon=True).start()

    @property
    def active(self):
        return self.state in ("Loading preview", "Previewing", "Playing")

    def stop(self):
        self._stop.set()
        _terminate(self._process)

    def set_muted(self, muted):
        self.muted = muted
        self._commands.put(["set_property", "mute", muted])

    def play_full(self):
        self.full = True
        self.set_muted(False)
        if self.paused:
            self.set_paused(False)
        if self.state == "Previewing":
            self.state = "Playing"

    def _load_thumbnail(self):
        url = urlsplit(self.url)
        video_id = parse_qs(url.query).get("v", [url.path.rsplit("/", 1)[-1]])[0]
        if len(video_id) != 11 or not all(c.isascii() and (c.isalnum() or c in "-_") for c in video_id):
            return
        if not THUMBNAIL_SLOTS.acquire(blocking=False):
            return
        try:
            if not self._stop.is_set():
                self.thumbnail = _thumbnail(video_id)
        except (OSError, subprocess.SubprocessError):
            pass
        finally:
            THUMBNAIL_SLOTS.release()

    def toggle_pause(self):
        self.set_paused(not self.paused)

    def set_paused(self, paused):
        self.paused = paused
        self._commands.put(["set_property", "pause", self.paused])

    def set_volume(self, volume):
        self._commands.put(["set_property", "volume", volume])

    def seek(self, seconds, absolute=False):
        self._commands.put(["seek", seconds, "absolute" if absolute else "relative"])

    def poll(self):
        if self._stop.is_set():
            return
        while True:
            try:
                state = self._messages.get_nowait()
            except queue.Empty:
                break
            self.state = "Playing" if self.full and state == "Previewing" else state
        latest = self._latest_frame
        if latest and latest[0] != self.sequence:
            self.sequence, self.frame = latest
        self.position = self._times.get("time-pos", 0.0)
        self.duration = self._times.get("duration", 0.0)

    def _run(self, volume):
        try:
            with tempfile.TemporaryDirectory(prefix="hertix-preview-") as directory:
                try:
                    self._session(Path(directory), volume, self.muted)
                finally:
                    proc = self._process
                    _terminate(proc)
                    if proc is not None:
                        try:
                            proc.wait(timeout=1)
                        except subprocess.TimeoutExpired:
                            _terminate(proc, signal.SIGKILL)
                            proc.wait(timeout=1)
        except (OSError, ValueError, subprocess.SubprocessError):
            if not self._stop.is_set():
                self._messages.put("Preview unavailable")

    def _session(self, directory, volume, muted):
        if self._stop.is_set():
            return
        server, image = directory / "mpv", directory / "frame.png"
        args = [
            "mpv", "--no-terminal", "--no-config", "--load-scripts=no", "--vo=null",
            "--idle=yes", "--force-window=no", "--audio-display=no", "--sub=no", "--ytdl=yes",
            "--network-timeout=6", "--cache-secs=6", "--cache-pause-initial=no",
            "--script-opts=ytdl_hook-all_formats=no",
            "--ytdl-raw-options=socket-timeout=5,retries=0,extractor-retries=0",
            "--ytdl-raw-options-append=extractor-args=youtube:player_skip=initial_data",
            f"--ytdl-format={FORMAT}", f"--input-ipc-server={server}", f"--volume={volume}",
            f"--mute={'yes' if muted else 'no'}", "--screenshot-high-bit-depth=no",
            "--screenshot-png-filter=0", "--screenshot-png-compression=1",
            "--vf=lavfi=[scale=w=320:h=180:force_original_aspect_ratio=decrease]",
        ]
        self._process = proc = subprocess.Popen(
            args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, start_new_session=True,
        )
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as ipc:
            for _ in range(100):
                try:
                    ipc.connect(str(server))
                    break
                except OSError:
                    if proc.poll() is not None or self._stop.wait(0.025):
                        if not self._stop.is_set():
                            self._messages.put("Preview unavailable")
                        return
            else:
                self._messages.put("Preview unavailable")
                return
            ipc.settimeout(0.05)
            self._play(ipc, proc, image)

    def _play(self, ipc, proc, image):
        def send(command, request_id=0):
            ipc.sendall(json.dumps({"command": command, "request_id": request_id}).encode() + b"\n")

        ready, shot_pending = False, False
        sequence, next_shot = 0, 0
        buffer = b""
        deadline = time.monotonic() + STARTUP_TIMEOUT
        send(["observe_property", 1, "time-pos"])
        send(["observe_property", 2, "duration"])
        send(["loadfile", self.url, "replace"])
        while not self._stop.is_set() and proc.poll() is None:
            try:
                while True:
                    send(self._commands.get_nowait())
            except queue.Empty:
                pass
            now = time.monotonic()
            if not ready and now >= deadline:
                self._messages.put("Preview timed out")
                return
            if ready and not shot_pending and now >= next_shot:
                send(["screenshot-to-file", str(image), "video"], 1)
                shot_pending = True
                next_shot = now + FRAME_INTERVAL
            try:
                chunk = ipc.recv(8192)
            except socket.timeout:
                continue
            except OSError:
                break
            if not chunk:
                break
            buffer += chunk
            while b"\n" in buffer:
                raw, buffer = buffer.split(b"\n", 1)
                reply = json.loads(raw)
                if reply.get("event") == "file-loaded":
                    ready = True
                    self._messages.put("Playing" if self.full else "Previewing")
                elif reply.get("event") == "property-change":
                    name, value = reply.get("name"), reply.get("data")
                    if name in ("time-pos", "duration") and isinstance(value, (int, float)):
                        self._times[name] = value
                        if name == "time-pos" and not self.full and value >= PREVIEW_SECONDS:
                            self._messages.put("Preview ended")
                            return
                elif reply.get("event") == "end-file":
                    if not self._stop.is_set():
                        self._messages.put("Preview ended" if reply.get("reason") == "eof" else "Preview unavailable")
                    return
                elif reply.get("request_id") == 1:
                    shot_pending = False
                    if reply.get("error") == "success" and image.is_file():
                        sequence += 1
                        self._latest_frame = (sequence, image.read_bytes())
        if not self._stop.is_set():
            self._messages.put("Preview ended" if ready else "Preview unavailable")


def png_rows(png, columns, lines):
    """Sample the controlled RGB PNG output into greyscale terminal cells."""
    if len(png) < 33 or png[:8] != b"\x89PNG\r\n\x1a\n":
        return ()
    width, height, depth, color_type, _, _, interlace = struct.unpack_from(">IIBBBBB", png, 16)
    channels = {0: 1, 2: 3, 4: 2, 6: 4}.get(color_type)
    if not width or not height or not channels or depth != 8 or interlace:
        return ()
    position, chunks = 8, []
    while position + 12 <= len(png):
        size, section = struct.unpack_from(">I4s", png, position)
        if section == b"IDAT":
            chunks.append(png[position + 8:position + 8 + size])
        position += size + 12
    try:
        data = zlib.decompress(b"".join(chunks))
    except zlib.error:
        return ()
    stride = width * channels + 1
    if len(data) != height * stride or any(data[i] for i in range(0, len(data), stride)):
        return ()
    ramp = " .:-=+*#%@"
    rows = []
    for y in range(lines):
        start = (y * height // lines) * stride + 1
        row = []
        for x in range(columns):
            offset = start + (x * width // columns) * channels
            if channels in (1, 2):
                light = data[offset]
            else:
                r, g, b = data[offset:offset + 3]
                light = (r * 54 + g * 183 + b * 19) // 256
            row.append(ramp[light * (len(ramp) - 1) // 255])
        rows.append("".join(row))
    return rows

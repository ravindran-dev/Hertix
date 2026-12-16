"""mpv JSON IPC audio engine with request_id tracking and EQ/bass filters."""

import itertools
import json
import os
import pathlib
import queue as pyqueue
import shlex
import socket
import subprocess
import threading
import time

from .data import EQ_PRESETS


class MpvIPC:
    """
    mpv subprocess controlled via --input-ipc-server.
    Uses explicit request_id mapping so property queries never collide.
    """

    REQ_POS = 1
    REQ_DUR = 2
    REQ_PAU = 3
    REQ_VOL = 4
    _serial = itertools.count()

    def __init__(self, args=()):
        # The runtime dir is private to the user; /tmp is shared.
        base = os.environ.get("XDG_RUNTIME_DIR") or "/tmp"
        self._sock_path = f"{base}/hertix-mpv-{os.getpid()}-{next(self._serial)}.sock"
        self._args      = list(args)
        self._proc      = None
        self._sock      = None
        self._wlock     = threading.Lock()
        self._running   = False
        self._thread    = None
        self._buf       = b""

        self.position   = 0.0
        self.duration   = 0.0
        self.paused     = True
        self.idle       = True
        self.volume     = 80
        self.events     = pyqueue.SimpleQueue()
        self._load_gen  = 0

    def start(self, volume: int = 80, speed: float = 1.0):
        self.volume = max(0, min(100, int(volume)))
        pathlib.Path(self._sock_path).unlink(missing_ok=True)
        cmd = [
            "mpv",
            "--no-video",
            "--no-terminal",
            "--idle=yes",
            "--audio-display=no",
            f"--input-ipc-server={self._sock_path}",
            f"--volume={self.volume}",
            f"--speed={speed}",
            *self._args,
        ]
        extra = os.environ.get("HERTIX_MPV_ARGS", "").strip()
        if extra:
            cmd.extend(shlex.split(extra))
        self._proc = subprocess.Popen(
            cmd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        for _ in range(80):
            if pathlib.Path(self._sock_path).exists():
                break
            time.sleep(0.05)
        self._connect()
        self._running = True
        self._thread = threading.Thread(target=self._reader, daemon=True)
        self._thread.start()

    def _connect(self):
        for _ in range(50):
            try:
                s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                s.connect(self._sock_path)
                s.settimeout(0.25)
                self._sock = s
                return
            except Exception:
                time.sleep(0.05)

    def stop(self):
        self._running = False
        self._send({"command": ["quit"]})
        try:
            if self._sock:
                self._sock.close()
        except Exception:
            pass
        try:
            if self._proc:
                self._proc.terminate()
                self._proc.wait(timeout=2)
        except Exception:
            pass
        pathlib.Path(self._sock_path).unlink(missing_ok=True)

    def _send(self, obj: dict):
        if not self._sock:
            return
        try:
            msg = json.dumps(obj) + "\n"
            with self._wlock:
                self._sock.sendall(msg.encode("utf-8"))
        except Exception:
            pass

    def _cmd(self, *args):
        self._send({"command": list(args)})

    def _poll(self):
        self._send({"command": ["get_property", "time-pos"], "request_id": self.REQ_POS})
        self._send({"command": ["get_property", "duration"], "request_id": self.REQ_DUR})
        self._send({"command": ["get_property", "pause"],    "request_id": self.REQ_PAU})
        self._send({"command": ["get_property", "volume"],   "request_id": self.REQ_VOL})

    def _reader(self):
        while self._running:
            try:
                chunk = self._sock.recv(8192) if self._sock else b""
                if chunk:
                    self._buf += chunk
                    while b"\n" in self._buf:
                        line, self._buf = self._buf.split(b"\n", 1)
                        try:
                            self._handle(json.loads(line.decode("utf-8", errors="ignore")))
                        except Exception:
                            pass
                    continue
            except (socket.timeout, BlockingIOError, OSError):
                pass
            except Exception:
                time.sleep(0.05)
            self._poll()
            time.sleep(0.15)

    def _handle(self, msg: dict):
        event = msg.get("event")
        if event:
            if event == "idle":
                self.idle = True
            elif event in ("start-file", "file-loaded"):
                self.idle = False
            elif event == "end-file":
                reason = msg.get("reason", "")
                self.idle = True
                if reason == "eof":
                    self.events.put(("eof", self._load_gen))
                elif reason == "error":
                    self.events.put(("error", msg.get("file_error", "Playback failed")))
            return

        if msg.get("error", "success") != "success":
            return

        rid  = msg.get("request_id")
        data = msg.get("data")
        if rid == self.REQ_POS and isinstance(data, (int, float)):
            self.position = float(data)
        elif rid == self.REQ_DUR and isinstance(data, (int, float)):
            self.duration = float(data)
        elif rid == self.REQ_PAU and isinstance(data, bool):
            self.paused = data
        elif rid == self.REQ_VOL and isinstance(data, (int, float)):
            self.volume = int(round(data))

    def load(self, path: str, start_secs: float = 0.0, paused: bool = False):
        self._load_gen += 1
        self.idle     = False
        self.paused   = paused
        self.position = max(0.0, start_secs)
        self.duration = 0.0
        self._cmd("set_property", "pause", bool(paused))
        if start_secs > 0:
            self._cmd("loadfile", path, "replace", 0, f"start={start_secs:.3f}")
        else:
            self._cmd("loadfile", path, "replace")

    def toggle_pause(self):
        self.paused = not self.paused
        self._cmd("set_property", "pause", self.paused)

    def set_pause(self, val: bool):
        self.paused = bool(val)
        self._cmd("set_property", "pause", self.paused)

    def seek_absolute(self, secs: float):
        self.position = max(0.0, secs)
        self._cmd("seek", secs, "absolute")

    def seek_relative(self, delta: float):
        self.position = max(0.0, self.position + delta)
        self._cmd("seek", delta, "relative")

    def set_volume(self, vol: int):
        v = max(0, min(100, int(vol)))
        self.volume = v
        self._cmd("set_property", "volume", v)

    def set_speed(self, speed: float):
        self._cmd("set_property", "speed", float(speed))

    def set_audio_filters(self, enabled: bool, preset: str, bass: int):
        if not enabled and bass <= 0:
            self._cmd("set_property", "af", "")
            return
        filters = []
        if enabled:
            p = EQ_PRESETS.get(preset, "")
            if p:
                filters.append(p)
        if bass > 0:
            gain_db = round((bass / 1000.0) * 10.0, 1)
            if gain_db > 0:
                filters.append(f"lavfi=[bass=g={gain_db}:f=85:w=0.6]")
        self._cmd("set_property", "af", ",".join(filters))

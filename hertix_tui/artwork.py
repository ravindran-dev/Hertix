"""Album artwork extraction, Kitty Graphics Protocol renderer, and 256-color half-block fallback."""

import base64
import curses
import os
import pathlib
import subprocess
import sys
import threading

from .data import DATA_DIR
from .theme import safe_addstr

ARTWORK_DIR = pathlib.Path(os.environ.get("HERTIX_TUI_ARTWORK", str(DATA_DIR / "artwork")))

SIDECAR_NAMES = (
    "cover.jpg", "cover.png", "cover.jpeg",
    "folder.jpg", "folder.png", "album.jpg", "album.png", "artwork.jpg", "artwork.png",
)


def read_png_size(png_path: pathlib.Path):
    """Read (width, height) directly from PNG IHDR header without external tools."""
    try:
        with open(png_path, "rb") as f:
            hdr = f.read(24)
        if len(hdr) == 24 and hdr[:8] == b"\x89PNG\r\n\x1a\n":
            w = int.from_bytes(hdr[16:20], "big")
            h = int.from_bytes(hdr[20:24], "big")
            if w > 0 and h > 0:
                return w, h
    except Exception:
        pass
    return 1, 1


def fit_art_cells(png_path: pathlib.Path, max_w: int, max_h: int):
    """Compute aspect-preserving (art_h, art_w) in terminal cells (~2 cols per row)."""
    img_w, img_h = read_png_size(png_path)
    aspect = img_w / img_h
    target_w = round(max_h * 2.0 * aspect)
    if target_w <= max_w:
        return max_h, max(4, target_w)
    target_h = round(max_w / (2.0 * aspect))
    return max(2, min(max_h, target_h)), max_w


def is_kitty_terminal() -> bool:
    return bool(os.environ.get("KITTY_WINDOW_ID")) or "kitty" in os.environ.get("TERM", "").lower()


def _rgb_to_xterm256(r: int, g: int, b: int) -> int:
    """Map 24-bit RGB to nearest xterm-256 color index (16..255)."""
    # Check grayscale ramp if nearly neutral
    if abs(r - g) < 10 and abs(g - b) < 10 and abs(r - b) < 10:
        avg = (r + g + b) // 3
        if avg < 8:
            return 16
        if avg > 246:
            return 231
        return 232 + min(23, max(0, (avg - 8) // 10))
    ri = min(5, max(0, round((r - 55) / 40) if r >= 48 else 0))
    gi = min(5, max(0, round((g - 55) / 40) if g >= 48 else 0))
    bi = min(5, max(0, round((b - 55) / 40) if b >= 48 else 0))
    return 16 + 36 * ri + 6 * gi + bi


class ArtworkManager:
    """
    Extracts and caches song cover images via ffmpeg in a background thread,
    and renders them inside [ Now Playing ] using Kitty Graphics Protocol
    or 256-color Unicode half-blocks (▀).
    """

    KITTY_IMAGE_ID = 42

    def __init__(self):
        self._lock = threading.Lock()
        self._cache = {}        # track_id -> pathlib.Path | None (None = checked, no art)
        self._pending = set()   # track_id currently extracting
        self._mosaic_cache = {} # (track_id, w, h) -> list of [(ch, fg, bg), ...]
        self._pair_cache = {}   # (fg, bg) -> curses pair id
        self._next_pair = 100
        self._kitty_state = None  # (track_id, y, x, h, w) currently displayed

    def get_artwork_path(self, track: dict):
        """Return cached PNG path if ready, or trigger background extraction."""
        if not track:
            return None
        tid = track["id"]
        with self._lock:
            if tid in self._cache:
                p = self._cache[tid]
                return p if (p and p.is_file()) else None
            if tid in self._pending:
                return None
            self._pending.add(tid)

        threading.Thread(target=self._extract_worker, args=(dict(track),), daemon=True).start()
        return None

    def _extract_worker(self, track: dict):
        tid = track["id"]
        audio_path = pathlib.Path(track["path"])
        ARTWORK_DIR.mkdir(parents=True, exist_ok=True)
        out_png = ARTWORK_DIR / f"{tid}.png"

        found = None
        if out_png.is_file() and out_png.stat().st_size > 0:
            found = out_png
        else:
            # 1. Try extracting embedded cover art with ffmpeg
            if audio_path.is_file():
                try:
                    tmp_png = ARTWORK_DIR / f"{tid}.tmp.png"
                    r = subprocess.run(
                        [
                            "ffmpeg", "-y", "-v", "quiet",
                            "-i", str(audio_path),
                            "-an", "-sn", "-dn",
                            "-vcodec", "png", "-frames:v", "1",
                            "-vf", "scale=960:960:force_original_aspect_ratio=decrease",
                            str(tmp_png),
                        ],
                        capture_output=True, timeout=6,
                    )
                    if r.returncode == 0 and tmp_png.is_file() and tmp_png.stat().st_size > 0:
                        tmp_png.replace(out_png)
                        found = out_png
                    else:
                        tmp_png.unlink(missing_ok=True)
                except Exception:
                    pass

            # 2. Fallback: look for sidecar image (<stem>.jpg/.png or cover.jpg/folder.jpg)
            if found is None and audio_path.parent.is_dir():
                candidates = [
                    audio_path.with_suffix(".jpg"),
                    audio_path.with_suffix(".jpeg"),
                    audio_path.with_suffix(".png"),
                ] + [audio_path.parent / name for name in SIDECAR_NAMES]
                for cand in candidates:
                    if cand.is_file() and cand.stat().st_size > 0:
                        try:
                            tmp_png = ARTWORK_DIR / f"{tid}.tmp.png"
                            r = subprocess.run(
                                [
                                    "ffmpeg", "-y", "-v", "quiet",
                                    "-i", str(cand),
                                    "-vcodec", "png", "-frames:v", "1",
                                    "-vf", "scale=960:960:force_original_aspect_ratio=decrease",
                                    str(tmp_png),
                                ],
                                capture_output=True, timeout=5,
                            )
                            if r.returncode == 0 and tmp_png.is_file() and tmp_png.stat().st_size > 0:
                                tmp_png.replace(out_png)
                                found = out_png
                                break
                            tmp_png.unlink(missing_ok=True)
                        except Exception:
                            pass

        with self._lock:
            self._cache[tid] = found
            self._pending.discard(tid)

    # ── Kitty Graphics Protocol ───────────────────────────────────────────

    def sync_kitty(self, desired):
        """
        desired: (track_id, png_path, y, x, h, w) or None.
        Transmits/places Kitty image only when state changes, avoiding flicker.
        """
        if not is_kitty_terminal():
            return
        if desired is None:
            if self._kitty_state is not None:
                self._kitty_delete()
                self._kitty_state = None
            return

        tid, png_path, y, x, h, w = desired
        key = (tid, y, x, h, w)
        if key == self._kitty_state:
            return
        if self._kitty_state is not None and (not isinstance(png_path, bytes) or self._kitty_state[1:] != key[1:]):
            self._kitty_delete()
        self._kitty_place(png_path, y, x, h, w)
        self._kitty_state = key

    def _kitty_delete(self):
        try:
            sys.stdout.buffer.write(f"\x1b_Ga=d,d=i,i={self.KITTY_IMAGE_ID},q=2\x1b\\".encode("ascii"))
            sys.stdout.buffer.flush()
        except Exception:
            pass

    def _kitty_place(self, png_path, y: int, x: int, h: int, w: int):
        try:
            raw = png_path if isinstance(png_path, bytes) else png_path.read_bytes()
            b64 = base64.standard_b64encode(raw)
            out = bytearray()
            out.extend(b"\x1b7")  # Save cursor
            out.extend(f"\x1b[{y + 1};{x + 1}H".encode("ascii"))

            chunk_size = 4096
            total = len(b64)
            offset = 0
            first = True
            while offset < total:
                chunk = b64[offset:offset + chunk_size]
                more = 1 if (offset + chunk_size < total) else 0
                if first:
                    hdr = f"\x1b_Ga=T,f=100,i={self.KITTY_IMAGE_ID},c={w},r={h},C=1,q=2,m={more};".encode("ascii")
                    first = False
                else:
                    hdr = f"\x1b_Gm={more};".encode("ascii")
                out.extend(hdr)
                out.extend(chunk)
                out.extend(b"\x1b\\")
                offset += chunk_size

            out.extend(b"\x1b8")  # Restore cursor
            sys.stdout.buffer.write(out)
            sys.stdout.buffer.flush()
        except Exception:
            pass

    # ── 256-color Half-Block Fallback ─────────────────────────────────────

    def _get_pair(self, fg: int, bg: int) -> int:
        key = (fg, bg)
        if key in self._pair_cache:
            return curses.color_pair(self._pair_cache[key])
        if self._next_pair < curses.COLOR_PAIRS - 1:
            pid = self._next_pair
            self._next_pair += 1
            try:
                curses.init_pair(pid, fg, bg)
                self._pair_cache[key] = pid
                return curses.color_pair(pid)
            except curses.error:
                pass
        return 0

    def draw_halfblock(self, scr, png_path: pathlib.Path, tid: str, y: int, x: int, h: int, w: int):
        """Render cover art using 256-color half-blocks (▀) directly in curses."""
        if h < 2 or w < 4 or curses.COLORS < 256:
            return
        key = (tid, w, h)
        grid = self._mosaic_cache.get(key)
        if grid is None:
            grid = self._build_mosaic(png_path, w, h)
            if grid is None:
                return
            if len(self._mosaic_cache) > 24:
                self._mosaic_cache.clear()
            self._mosaic_cache[key] = grid

        for ry, row in enumerate(grid):
            for rx, (fg, bg) in enumerate(row):
                safe_addstr(scr, y + ry, x + rx, "▀", self._get_pair(fg, bg))

    def _build_mosaic(self, png_path: pathlib.Path, w: int, h: int):
        px_w = w
        px_h = h * 2
        try:
            r = subprocess.run(
                [
                    "ffmpeg", "-v", "quiet",
                    "-i", str(png_path),
                    "-vf", f"scale={px_w}:{px_h}:flags=lanczos",
                    "-f", "rawvideo", "-pix_fmt", "rgb24", "-",
                ],
                capture_output=True, timeout=4,
            )
            raw = r.stdout
            expected = px_w * px_h * 3
            if r.returncode != 0 or len(raw) < expected:
                return None
            grid = []
            for cy in range(h):
                row = []
                top_row = cy * 2
                bot_row = top_row + 1
                for cx in range(w):
                    ti = (top_row * px_w + cx) * 3
                    bi = (bot_row * px_w + cx) * 3
                    fg = _rgb_to_xterm256(raw[ti], raw[ti + 1], raw[ti + 2])
                    bg = _rgb_to_xterm256(raw[bi], raw[bi + 1], raw[bi + 2])
                    row.append((fg, bg))
                grid.append(row)
            return grid
        except Exception:
            return None

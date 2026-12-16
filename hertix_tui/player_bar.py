"""Bottom player dock: Mousiki-style 3-row symmetric Braille waveform PROGRESS BAR + transport controls."""

import curses
import hashlib
import math
import pathlib
import subprocess
import threading
import time

from .data import REPEAT_ICON, fmt_dur
from .theme import (
    CP_GRAY,
    CP_MAGENTA,
    CP_PEAK,
    CP_PINK,
    CP_PROG_DIM,
    CP_PURPLE,
    CP_WHITE,
    C,
    draw_rounded_box,
    safe_addstr,
)

_LEFT_DOTS  = (0x01, 0x02, 0x04, 0x40)
_RIGHT_DOTS = (0x08, 0x10, 0x20, 0x80)

FOOTER_ITEMS = [
    ("[Tab]",   " Tab  "),
    ("[Spc]",   " Play  "),
    ("[n/p]",   " Next/Prev  "),
    ("[>/<]",   " Skip  "),
    ("[/]",     " Search  "),
    ("[y]",     " YouTube  "),
    ("[u]",     " URL  "),
    ("[a]",     " Add  "),
    ("[?]",     " Help  "),
    ("[q]",     " Quit"),
]


class WaveformCache:
    """Extracts and caches real audio amplitude envelopes via ffmpeg in the background."""

    NUM_BINS = 240

    def __init__(self):
        self._lock = threading.Lock()
        self._cache = {}     # track_id -> list[float] in [0.05, 1.0]
        self._pending = set()

    def get_peaks(self, track: dict, width_samples: int) -> list:
        """Return `width_samples` floats in [0.08, 1.0] for the track (async real peaks or seeded fallback)."""
        if not track:
            return self._fallback_peaks("idle", width_samples)
        tid = track["id"]
        with self._lock:
            cached = self._cache.get(tid)
            if cached is not None:
                return _resample(cached, width_samples)
            if tid not in self._pending:
                self._pending.add(tid)
                threading.Thread(target=self._extract_worker, args=(dict(track),), daemon=True).start()
        return self._fallback_peaks(tid, width_samples)

    def _extract_worker(self, track: dict):
        tid = track["id"]
        path = pathlib.Path(track["path"])
        peaks = None
        if path.is_file():
            try:
                r = subprocess.run(
                    [
                        "ffmpeg", "-v", "quiet",
                        "-i", str(path),
                        "-ac", "1", "-ar", "8000",
                        "-f", "u8", "-",
                    ],
                    capture_output=True, timeout=8,
                )
                raw = r.stdout
                if r.returncode == 0 and len(raw) >= 32:
                    n = self.NUM_BINS
                    step = len(raw) / n
                    bins = []
                    for i in range(n):
                        s = int(i * step)
                        e = max(s + 1, int((i + 1) * step))
                        # u8 PCM is unsigned centered at 128
                        pk = max(abs(b - 128) for b in raw[s:e]) / 128.0
                        bins.append(pk)
                    top = max(bins) or 1.0
                    # Normalize with gentle dynamic lift so quiet tracks still show clear texture
                    peaks = [max(0.12, min(1.0, (v / top) ** 0.72)) for v in bins]
            except Exception:
                pass
        with self._lock:
            self._cache[tid] = peaks if peaks is not None else self._fallback_peaks(tid, self.NUM_BINS)
            self._pending.discard(tid)

    @staticmethod
    def _fallback_peaks(seed_str: str, count: int) -> list:
        h = int.from_bytes(hashlib.blake2b(seed_str.encode("utf-8"), digest_size=8).digest(), "big")
        p1 = (h % 97) / 15.0
        p2 = ((h >> 8) % 89) / 13.0
        out = []
        for i in range(max(1, count)):
            x = i / max(1, count - 1)
            phrase = 0.30 + 0.70 * abs(math.sin(x * 7.2 + p1) * math.cos(x * 3.1 + p2))
            detail = 0.45 + 0.55 * abs(math.sin(i * 0.65 + p2) * math.cos(i * 0.27 + p1))
            out.append(max(0.12, min(1.0, phrase * detail)))
        return out


def _resample(src: list, count: int) -> list:
    if not src or count <= 0:
        return [0.2] * max(0, count)
    if len(src) == count:
        return src
    out = []
    step = len(src) / count
    for i in range(count):
        s = int(i * step)
        e = min(len(src), max(s + 1, int((i + 1) * step)))
        out.append(max(src[s:e]))
    return out


_WAVEFORM_CACHE = WaveformCache()


def _symmetric_braille_col(h_left: int, h_right: int):
    """
    Build 3 vertically stacked Braille characters forming a symmetric mirrored
    dotted waveform around the center row (half-heights 1..6 subpixel dots).
    """
    def masks(h: int, dots):
        top_m = mid_m = bot_m = 0
        if h >= 1:
            mid_m |= dots[1] | dots[2]
        if h >= 2:
            mid_m |= dots[0] | dots[3]
        if h >= 3:
            top_m |= dots[3]; bot_m |= dots[0]
        if h >= 4:
            top_m |= dots[2]; bot_m |= dots[1]
        if h >= 5:
            top_m |= dots[1]; bot_m |= dots[2]
        if h >= 6:
            top_m |= dots[0]; bot_m |= dots[3]
        return top_m, mid_m, bot_m

    tl, ml, bl = masks(h_left, _LEFT_DOTS)
    tr, mr, br = masks(h_right, _RIGHT_DOTS)
    return chr(0x2800 | tl | tr), chr(0x2800 | ml | mr), chr(0x2800 | bl | br)


def _single_row_braille(h_left: int, h_right: int) -> str:
    """Compact 1-row symmetric Braille waveform for narrow/short terminals."""
    def mask(h: int, dots):
        if h <= 1:
            return dots[1] | dots[2]
        return dots[0] | dots[1] | dots[2] | dots[3]
    return chr(0x2800 | mask(h_left, _LEFT_DOTS) | mask(h_right, _RIGHT_DOTS))


def draw_player_bar(scr, y: int, h: int, w: int, app):
    """
    Render the bottom player dock:
      - Compact track info + status line
      - Mousiki-style 3-row symmetric Braille dotted PROGRESS BAR with [MM:SS]-[MM:SS]
      - Transport boxes (<<<, PAUSE/PLAY, >>>) + VOLUME BAR + [idx/total]
      - Footer keybinds
    """
    if h < 5 or w < 30:
        return

    now     = time.time()
    track   = app.current_track()
    pos     = app.mpv.position
    dur     = app.mpv.duration
    if dur <= 0 and track:
        dur = track.get("durationMs", 0) / 1000.0
    paused  = app.mpv.paused
    vol     = app.mpv.volume
    playing = (track is not None) and (not paused) and (not app.mpv.idle)
    shuf    = "SHF" if app.lib["shuffle"] else "   "
    rep     = REPEAT_ICON[app.lib["repeat"]]
    spd     = float(app.settings.get("speed", 1.0))
    spd_s   = f" {spd}x" if spd != 1.0 else ""
    sm      = app.lib.get("sleepMode", "Off")
    state   = "\uf04c" if paused else "\uf04b"

    title   = track["title"]  if track else "Nothing playing"
    sub     = f"{track['artist']} • {track['album']}" if track else "Open Library tab → Enter to play"
    pos_s   = fmt_dur(pos)
    dur_s   = fmt_dur(dur)
    ratio   = min(1.0, max(0.0, pos / dur)) if dur > 0 else 0.0
    qi_s    = f"[{app.qi + 1}/{len(app.queue)}]" if app.queue else "[0/0]"

    # Row 0: Track title + artist + flags + flash status
    sl    = f"  [Sleep: {sm}]" if sm != "Off" else ""
    flash = f"  |  {app.status_msg}" if (now < app.status_exp and app.status_msg) else ""
    left_hdr = f" {state} {title}  -  {sub}" if track else f" {state} {title}  ({sub})"
    right_hdr = f"{shuf} {rep}{spd_s} {qi_s} ".strip()
    max_lh = max(12, w - len(right_hdr) - 3)
    safe_addstr(scr, y, 0, (left_hdr + sl + flash)[:max_lh], C(CP_PINK if track else CP_WHITE) | curses.A_BOLD)
    safe_addstr(scr, y, max(0, w - len(right_hdr) - 1), right_hdr, C(CP_GRAY))

    # Full 3-row Mousiki PROGRESS BAR + Transport panel when height >= 7 and width >= 78
    if h >= 7 and w >= 78:
        ctrl_w = 30
        prog_w = w - ctrl_w - 1
        prog_y = y + 1

        # Outer box for PROGRESS BAR (5 rows: top border, 3 waveform rows, bottom border)
        draw_rounded_box(
            scr, prog_y, 0, 5, prog_w,
            title=" PROGRESS BAR ",
            title_align="left",
            border_attr=C(CP_PURPLE),
            title_attr=C(CP_WHITE) | curses.A_BOLD,
        )

        # Embed [ MM:SS ]-[ MM:SS ] onto bottom border of PROGRESS BAR
        time_tag = f"─[ {pos_s} ]─[ {dur_s} ]"
        if len(time_tag) < prog_w - 4:
            safe_addstr(scr, prog_y + 4, 1, "─", C(CP_PURPLE))
            safe_addstr(scr, prog_y + 4, 2, f"[ {pos_s} ]", C(CP_PINK) | curses.A_BOLD)
            safe_addstr(scr, prog_y + 4, 2 + len(f"[ {pos_s} ]"), "─", C(CP_PURPLE))
            safe_addstr(scr, prog_y + 4, 3 + len(f"[ {pos_s} ]"), f"[ {dur_s} ]", C(CP_WHITE))

        # 3-row symmetric dotted Braille waveform inside PROGRESS BAR
        bar_w = max(8, prog_w - 4)
        bx = 2
        playhead = min(bar_w - 1, max(0, int(ratio * bar_w))) if (track and dur > 0) else -1
        peaks = _WAVEFORM_CACHE.get_peaks(track, bar_w * 2) if track else _WAVEFORM_CACHE.get_peaks(None, bar_w * 2)

        for bi in range(bar_w):
            p_l = peaks[bi * 2]
            p_r = peaks[bi * 2 + 1]
            # Subtle live vibration right around the active playhead when playing
            if playing and playhead >= 0 and abs(bi - playhead) <= 2:
                pulse = 0.78 + 0.25 * math.sin(now * 14.0 + bi * 1.4)
                p_l = min(1.0, p_l * pulse)
                p_r = min(1.0, p_r * pulse)

            hl = max(1, min(6, round(p_l * 6)))
            hr = max(1, min(6, round(p_r * 6)))

            if bi == playhead:
                safe_addstr(scr, prog_y + 1, bx + bi, "┃", C(CP_PEAK) | curses.A_BOLD)
                safe_addstr(scr, prog_y + 2, bx + bi, "┃", C(CP_PEAK) | curses.A_BOLD)
                safe_addstr(scr, prog_y + 3, bx + bi, "┃", C(CP_PEAK) | curses.A_BOLD)
            else:
                tc, mc, bc = _symmetric_braille_col(hl, hr)
                if playhead >= 0 and bi < playhead:
                    attr = C(CP_PINK) | curses.A_BOLD if playing else C(CP_MAGENTA)
                elif track is None:
                    attr = C(CP_PROG_DIM)
                else:
                    attr = C(CP_PURPLE)
                safe_addstr(scr, prog_y + 1, bx + bi, tc, attr)
                safe_addstr(scr, prog_y + 2, bx + bi, mc, attr)
                safe_addstr(scr, prog_y + 3, bx + bi, bc, attr)

        # Right side: Transport control boxes (<<<, PAUSE/PLAY, >>>) + VOLUME BAR
        cx = prog_w + 1
        draw_rounded_box(scr, prog_y, cx,      3, 8,  border_attr=C(CP_PURPLE))
        safe_addstr(scr,      prog_y + 1, cx + 2, "<<<", C(CP_WHITE) | curses.A_BOLD)

        mid_lbl = "PLAY " if (paused or not track) else "PAUSE"
        draw_rounded_box(scr, prog_y, cx + 9,  3, 11, border_attr=C(CP_PINK if playing else CP_PURPLE))
        safe_addstr(scr,      prog_y + 1, cx + 12, mid_lbl, C(CP_PINK if playing else CP_WHITE) | curses.A_BOLD)

        draw_rounded_box(scr, prog_y, cx + 21, 3, 8,  border_attr=C(CP_PURPLE))
        safe_addstr(scr,      prog_y + 1, cx + 23, ">>>", C(CP_WHITE) | curses.A_BOLD)

        # VOLUME BAR row (prog_y + 3) + status/info row (prog_y + 4)
        vol_bar_w = 12
        filled_v = max(0, min(vol_bar_w, round((vol / 100.0) * vol_bar_w)))
        safe_addstr(scr, prog_y + 3, cx, "VOL [", C(CP_GRAY))
        safe_addstr(scr, prog_y + 3, cx + 5, "#" * filled_v, C(CP_PINK) | curses.A_BOLD)
        safe_addstr(scr, prog_y + 3, cx + 5 + filled_v, "-" * (vol_bar_w - filled_v), C(CP_PROG_DIM))
        safe_addstr(scr, prog_y + 3, cx + 5 + vol_bar_w, f"] {vol:3d}%", C(CP_WHITE))

        state_txt = "PAUSED" if paused else ("PLAYING" if playing else "IDLE")
        safe_addstr(scr, prog_y + 4, cx, f"STATE: {state_txt}   QUEUE: {qi_s}", C(CP_GRAY))

    else:
        # Compact fallback for narrow/short terminals
        draw_rounded_box(scr, y + 1, 0, h - 2, w, border_attr=C(CP_PURPLE))
        bar_w = max(8, w - len(pos_s) - len(dur_s) - 6)
        bx = 2 + len(pos_s) + 1
        playhead = min(bar_w - 1, max(0, int(ratio * bar_w))) if (track and dur > 0) else -1
        peaks = _WAVEFORM_CACHE.get_peaks(track, bar_w * 2) if track else _WAVEFORM_CACHE.get_peaks(None, bar_w * 2)
        safe_addstr(scr, y + 2, 2, pos_s, C(CP_PINK))
        for bi in range(bar_w):
            if bi == playhead:
                safe_addstr(scr, y + 2, bx + bi, "┃", C(CP_PEAK) | curses.A_BOLD)
            else:
                hl = max(1, min(3, round(peaks[bi * 2] * 3)))
                hr = max(1, min(3, round(peaks[bi * 2 + 1] * 3)))
                ch = _single_row_braille(hl, hr)
                attr = C(CP_PINK) if (playhead >= 0 and bi < playhead) else C(CP_PURPLE)
                safe_addstr(scr, y + 2, bx + bi, ch, attr)
        safe_addstr(scr, y + 2, bx + bar_w + 1, dur_s, C(CP_WHITE))

    # Footer keybinds on the very bottom row
    fy = y + h - 1
    fx = 1
    for key_txt, desc_txt in FOOTER_ITEMS:
        if fx + len(key_txt) >= w - 1:
            break
        safe_addstr(scr, fy, fx, key_txt, C(CP_WHITE) | curses.A_BOLD)
        fx += len(key_txt)
        if fx < w - 1:
            safe_addstr(scr, fy, fx, desc_txt[:w - 1 - fx], C(CP_GRAY))
            fx += len(desc_txt)

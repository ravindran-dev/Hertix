"""Bottom-right Now Playing panel: track title, Quick Search, metadata/lyrics, centerpiece."""

import curses
import math

from .data import REPEAT_LABEL, fmt_bytes, parse_lrc
from .theme import (
    CP_GRAY,
    CP_MAGENTA,
    CP_PINK,
    CP_PURPLE,
    CP_SEARCH,
    CP_WHITE,
    C,
    draw_rounded_box,
    safe_addstr,
)

CENTERPIECE_ART = [
    r"          ┬  ┬          ",
    r"  ~·~·~·~ |──| ·~·~·~·  ",
    r"         ╭╯  ╰╮         ",
]


def draw_now_playing(scr, y: int, x: int, h: int, w: int, app, now: float):
    """
    Render the [ Now Playing ] bordered panel with inline Quick Search,
    track metadata / live synced lyrics, mini equalizer widget, and idle ASCII centerpiece.
    (Cover artwork is displayed in the Left Sidebar space.)
    """
    if h < 5 or w < 20:
        return

    draw_rounded_box(
        scr,
        y,
        x,
        h,
        w,
        title=" [ Now Playing ] ",
        title_align="center",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_WHITE) | curses.A_BOLD,
    )

    inner_x = x + 2
    inner_y = y + 1
    inner_w = max(1, w - 4)
    inner_h = max(1, h - 2)

    t = app.current_track()
    playing = (not app.mpv.paused) and (not app.mpv.idle) and (t is not None)

    # Top-left: Now Playing: "<Track Title>" or "No Track"
    title_str = f'"{t["title"]}"' if t else '"No Track"'
    safe_addstr(scr, inner_y, inner_x, "Now Playing: ", C(CP_WHITE))
    safe_addstr(scr, inner_y, inner_x + 13, title_str[:max(1, inner_w - 24)], C(CP_PINK) | curses.A_BOLD)

    # Top-right mini decorative waveform/equalizer widget
    if inner_w >= 34 and inner_h >= 2:
        wx = x + w - 12
        if playing:
            bars = "".join("|" if math.sin(now * 8 + i * 1.1) > -0.2 else ":" for i in range(9))
            top_w = "".join("_" if (int(now * 6) + i) % 3 == 0 else "─" for i in range(9))
        else:
            top_w = "._|──|─. ."[:9]
            bars  = "|||||||||"
        safe_addstr(scr, inner_y,     wx, top_w, C(CP_PINK))
        safe_addstr(scr, inner_y + 1, wx, bars,  C(CP_GRAY))

    # Row inner_y + 1: inline Quick Search with divider
    if inner_h >= 2:
        search_y = inner_y + 1
        safe_addstr(scr, search_y, x, "├", C(CP_PURPLE))
        if app.search_mode or app.search:
            cursor_blk = "_" if app.search_mode else ""
            s_lbl = f" Quick Search: {app.search}{cursor_blk} "
            safe_addstr(scr, search_y, x + 1, "─", C(CP_PURPLE))
            safe_addstr(scr, search_y, inner_x, s_lbl[:max(1, inner_w - 12)], C(CP_SEARCH) | curses.A_BOLD)
        else:
            safe_addstr(scr, search_y, x + 1, "─", C(CP_PURPLE))
            safe_addstr(scr, search_y, inner_x, " Quick Search", C(CP_GRAY))

    body_y = inner_y + 2
    body_h = (y + h - 1) - body_y
    if body_h <= 0:
        return

    # Instant matching results when Quick Search is active on Home
    if (app.search_mode or app.search) and app.tracks:
        q = app.search.lower()
        matches = [
            tr for tr in app.tracks
            if q in tr["title"].lower() or q in tr["artist"].lower() or q in tr["album"].lower()
        ][:body_h]
        if not matches:
            safe_addstr(scr, body_y, inner_x, "No matching tracks.", C(CP_GRAY))
            return
        for idx, tr in enumerate(matches):
            line = f" \uf001 {tr['title']}  -  {tr['artist']}"
            safe_addstr(scr, body_y + idx, inner_x, line[:inner_w], C(CP_WHITE if idx else CP_PINK))
        return

    # Active track: show centered metadata / live synced lyrics
    if t:
        br_txt = f"{t.get('bitrate', 0) // 1000} kbps" if t.get("bitrate") else "-- kbps"
        meta_lines = [
            (f"{t['artist']}  •  {t['album']}", C(CP_WHITE) | curses.A_BOLD),
            (f"{t.get('format', '?')}  |  {br_txt}  |  {fmt_bytes(t.get('bytes', 0))}", C(CP_GRAY)),
            (f"Speed: {app.settings.get('speed', 1.0)}x  |  Shuffle: {'On' if app.lib['shuffle'] else 'Off'}  |  Repeat: {REPEAT_LABEL[app.lib['repeat']]}", C(CP_GRAY)),
        ]
        raw_lyrics = t.get("lyrics", "")
        parsed = parse_lrc(raw_lyrics) if raw_lyrics else []
        if parsed and body_h >= 6:
            safe_addstr(scr, body_y, inner_x, meta_lines[0][0][:inner_w].center(inner_w), meta_lines[0][1])
            ly_y = body_y + 2
            ly_h = body_h - 2
            pos_ms = app.mpv.position * 1000
            active = max((i for i, (ms, _) in enumerate(parsed) if ms <= pos_ms), default=0)
            scroll = max(0, active - ly_h // 2)
            for row, (_, lyric) in enumerate(parsed[scroll:scroll + ly_h]):
                li = scroll + row
                attr = (C(CP_PINK) | curses.A_BOLD) if li == active else C(CP_GRAY)
                txt = ("> " if li == active else "  ") + lyric
                safe_addstr(scr, ly_y + row, inner_x, txt[:inner_w].center(inner_w), attr)
            return

        start_y = body_y + max(0, (body_h - len(meta_lines)) // 2)
        for i, (txt, attr) in enumerate(meta_lines):
            if start_y + i < y + h - 1:
                safe_addstr(scr, start_y + i, inner_x, txt[:inner_w].center(inner_w), attr)
        return

    # Idle centerpiece ASCII art matching the mockup
    art_start_y = body_y + max(0, (body_h - len(CENTERPIECE_ART)) // 2)
    for i, art_line in enumerate(CENTERPIECE_ART):
        if art_start_y + i < y + h - 1:
            centered = art_line.center(inner_w)
            attr = C(CP_PINK) if i != 1 else (C(CP_MAGENTA) | curses.A_BOLD)
            safe_addstr(scr, art_start_y + i, inner_x, centered[:inner_w], attr)

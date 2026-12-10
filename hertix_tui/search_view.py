"""The full-page online search feed and the currently highlighted media."""

import curses
import os
from struct import unpack_from
from unicodedata import combining, east_asian_width

from .artwork import is_kitty_terminal
from .data import fmt_dur
from .preview import png_rows
from .theme import CP_ERR, CP_GRAY, CP_PINK, CP_PURPLE, CP_SEL, CP_WHITE, C, draw_rounded_box, safe_addstr


def _one_line(value):
    return " ".join(str(value or "").split())


def _cell_width(char):
    if combining(char) or char in "\u200d\ufe0f":
        return 0
    return 2 if east_asian_width(char) in ("W", "F") else 1


def _clip(text, width):
    cells = 0
    for index, char in enumerate(text):
        cells += _cell_width(char)
        if cells > width:
            return text[:index], cells - _cell_width(char)
    return text, cells


def _fit_frame(frame, height, width):
    source_w, source_h = unpack_from(">II", frame, 16)
    width = min(width, max(1, round(height * source_w * 2 / source_h)))
    height = min(height, max(1, round(width * source_h / (source_w * 2))))
    return height, width


def draw_online_search(scr, h, w, app):
    online = app.online
    app.online_hits.clear()

    def write(y, x, text, style=CP_WHITE):
        safe_addstr(scr, y, x, text, C(style))

    safe_addstr(scr, 1, 2, "HERTIX  /  YOUTUBE", C(CP_PINK) | curses.A_BOLD)
    query_width = w - 13
    visible, cell = online.caret, 0
    while visible > 0:
        advance = _cell_width(online.query[visible - 1])
        if cell + advance >= query_width - 1:
            break
        cell += advance
        visible -= 1
    query, _ = _clip(online.query[visible:], query_width)
    write(3, 2, "Search", CP_GRAY)
    safe_addstr(scr, 3, 10, (query or "Search videos, songs and playlists")[:query_width],
                C(CP_WHITE if query else CP_GRAY))
    if online.editing:
        cursor = online.caret - visible
        mark = query[cursor:cursor + 1] or " "
        safe_addstr(scr, 3, 10 + cell, mark, C(CP_SEL) | curses.A_REVERSE)
    filter_hint = f"{online.kind.title()}  ·  Ctrl+F filter"
    count = len(online.results)
    status = "Searching…" if online.loading else ""
    if count:
        status = "1 result" if count == 1 else f"{count} results"
    write(4, 2, f"{filter_hint}  {status}"[:w - 4], CP_GRAY)

    panel_top, panel_end = 6, h - 3
    wide = w >= 92
    if wide:
        list_h = panel_end - panel_top
        list_w = max(40, min(w * 51 // 100, w - 38))
        view_x, view_y = list_w + 1, panel_top
        view_h, view_w = list_h, w - list_w - 2
    else:
        list_w = w - 2
        list_h = max(4, (panel_end - panel_top) * 45 // 100)
        view_x, view_y = 1, panel_top + list_h
        view_h, view_w = panel_end - view_y, list_w
    draw_rounded_box(scr, panel_top, 1, list_h, list_w - (1 if wide else 0), " Results ",
                     border_attr=C(CP_PINK if not online.editing else CP_PURPLE))
    inside = list_w - 4
    stride = 2 if list_h >= 5 else 1
    budget = max(1, (list_h - 2) // stride)
    online.top = max(0, min(online.top, online.cursor))
    if online.cursor >= online.top + budget:
        online.top = online.cursor - budget + 1
    if online.error:
        write(panel_top + 1, 3, _clip(online.error, inside)[0], CP_ERR)
        if list_h >= 4:
            write(panel_top + 2, 3, "Enter to retry"[:inside], CP_GRAY)
    elif not online.results:
        if online.loading:
            message = "Fetching results…"
        elif len(online.query.strip()) < 2:
            message = "Type at least 2 characters"
        else:
            message = "No matching results"
        write(panel_top + 1, 3, message[:inside], CP_GRAY)
    else:
        for offset, item in enumerate(online.results[online.top:online.top + budget]):
            index = online.top + offset
            y = panel_top + 1 + offset * stride
            selected = index == online.cursor
            app.online_hits.append((y, y + stride, 2, 2 + inside, index))
            tag = "Playlist" if item.get("playlist") else fmt_dur(item["duration"]) if item.get("duration") else "Video"
            title = _one_line(item.get("title")) or "Untitled"
            prefix = "› " if selected else "  "
            room = max(1, inside - len(tag) - 3)
            title, used = _clip(prefix + title, room)
            line = title + " " * (room - used + 2) + tag + " "
            safe_addstr(scr, y, 2, line,
                        C(CP_SEL) | curses.A_BOLD if selected else C(CP_WHITE))
            if stride == 2:
                write(y + 1, 4, _clip(_one_line(item.get("channel")), inside - 2)[0], CP_GRAY)

    target = None
    if view_h >= 2:
        draw_rounded_box(scr, view_y, view_x, view_h, view_w, " Preview ", border_attr=C(CP_PURPLE))
        item, player = online.selected, app.preview
        if item:
            preview_state = "Playlist" if item.get("playlist") else player.state if player else "Loading preview"
            if player and player.paused and player.active:
                preview_state = "Paused"
            audio = ("  ·  Muted" if not player or player.muted else "  ·  Audio on") if not item.get("playlist") else ""
            if view_h >= 3:
                write(view_y + 1, view_x + 2, (preview_state + audio)[:view_w - 4], CP_GRAY)
            frame_top = 3 if view_h >= 6 else 2
            if frame_top == 3:
                write(view_y + 2, view_x + 2, _clip(_one_line(item.get("title")), view_w - 4)[0])
            if view_h >= 4 and player and player.frame:
                frame = player.frame
                fh, fw = _fit_frame(frame, view_h - frame_top - 1, view_w - 4)
                x = view_x + max(2, (view_w - fw) // 2)
                y = view_y + frame_top
                key = ("youtube", id(player), player.sequence, fh, fw)
                if is_kitty_terminal() and not (os.environ.get("TMUX") or os.environ.get("STY")):
                    target = (key, frame, y, x, fh, fw)
                else:
                    if app.online_frame_key != key:
                        app.online_frame_key = key
                        app.online_frame_rows = png_rows(frame, fw, fh)
                    for index, row in enumerate(app.online_frame_rows):
                        write(y + index, x, row)
    first = "↓ Results   Enter Search   Tab Focus   Esc Back" if online.editing else "↑↓ Browse   / Search   Enter Play   d Download"
    write(h - 2, 2, first[:w - 4], CP_GRAY)
    if not online.editing:
        write(h - 1, 2, "m Audio   Space Pause   ←→ Seek   Esc Back"[:w - 4], CP_GRAY)
    return target

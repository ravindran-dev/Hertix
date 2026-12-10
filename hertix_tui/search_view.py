"""YouTube search and playlist selection popups."""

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


def _popup(scr, h, w, max_h, max_w, title):
    bh = min(h - (6 if h >= 24 else 2), max_h)
    bw = min(w - (12 if w >= 80 else 4), max_w)
    y, x = (h - bh) // 2, (w - bw) // 2
    draw_rounded_box(scr, y, x, bh, bw, f" {title} ", title_align="center",
                     border_attr=C(CP_PINK), title_attr=C(CP_WHITE) | curses.A_BOLD,
                     fill_attr=C(CP_WHITE))
    return scr.derwin(bh - 2, bw - 2, y + 1, x + 1), y + 1, x + 1


def draw_online_search(screen, height, width, app):
    online = app.online
    app.online_hits.clear()
    scr, dy, dx = _popup(screen, height, width, 36, 116, "YouTube Search")
    h, w = scr.getmaxyx()

    def write(y, x, text, style=CP_WHITE):
        safe_addstr(scr, y, x, text, C(style))

    query_width = w - 13
    visible, cell = online.caret, 0
    while visible > 0:
        advance = _cell_width(online.query[visible - 1])
        if cell + advance >= query_width - 1:
            break
        cell += advance
        visible -= 1
    query, _ = _clip(online.query[visible:], query_width)
    app.online_query_hit = (dy + 1, dx + 2, dx + w - 2)
    write(1, 2, "Search", CP_GRAY)
    safe_addstr(scr, 1, 10, (query or "Search YouTube")[:query_width],
                C(CP_WHITE if query else CP_GRAY))
    if online.editing:
        cursor = online.caret - visible
        mark = query[cursor:cursor + 1] or " "
        safe_addstr(scr, 1, 10 + cell, mark, C(CP_SEL) | curses.A_REVERSE)
    count = len(online.results)
    status = "Searching…" if online.loading else ""
    if count:
        status = "1 result" if count == 1 else f"{count} results"
    write(2, 2, _clip(f"{online.kind.title()}   Ctrl+F Filter   {status}", w - 4)[0], CP_GRAY)

    panel_top, panel_end = 4, h - 2
    wide = w >= 88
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
            app.online_hits.append((y + dy, y + dy + stride, 2 + dx, 2 + dx + inside, index))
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
        if item and item.get("playlist"):
            if view_h >= 3:
                write(view_y + 1, view_x + 2, "Enter to choose tracks"[:view_w - 4], CP_GRAY)
            if view_h >= 5:
                write(view_y + 2, view_x + 2, _clip(_one_line(item.get("title")), view_w - 4)[0])
        elif item:
            preview_state = "Playlist" if item.get("playlist") else player.state if player else "Loading preview"
            if player and player.paused and player.active:
                preview_state = "Paused"
            audio = ("  ·  Muted" if not player or player.muted else "  ·  Audio on") if not item.get("playlist") else ""
            if view_h >= 3:
                write(view_y + 1, view_x + 2, (preview_state + audio)[:view_w - 4], CP_GRAY)
            frame_top = 3 if view_h >= 6 else 2
            if frame_top == 3:
                write(view_y + 2, view_x + 2, _clip(_one_line(item.get("title")), view_w - 4)[0])
            frame = (player.frame or player.thumbnail) if player else None
            if view_h >= 4 and frame:
                fh, fw = _fit_frame(frame, view_h - frame_top - 1, view_w - 4)
                x = view_x + max(2, (view_w - fw) // 2)
                y = view_y + frame_top
                key = ("youtube", id(player), player.sequence, fh, fw)
                if is_kitty_terminal() and not (os.environ.get("TMUX") or os.environ.get("STY")):
                    target = (key, frame, y + dy, x + dx, fh, fw)
                else:
                    if app.online_frame_key != key:
                        app.online_frame_key = key
                        app.online_frame_rows = png_rows(frame, fw, fh)
                    for index, row in enumerate(app.online_frame_rows):
                        write(y + index, x, row)
    if online.editing:
        first = "↓ Results   Ctrl+P Playlists   Esc Back"
    elif online.selected and online.selected.get("playlist"):
        first = "Enter Open   / Search   Esc Back"
    else:
        first = "Enter Play   d Download   / Search"
    write(h - 2, 2, first[:w - 4], CP_GRAY)
    if not online.editing and online.selected and not online.selected.get("playlist"):
        write(h - 1, 2, "m Audio   Space Pause   Esc Back"[:w - 4], CP_GRAY)
    return target


def draw_playlist_picker(screen, height, width, app):
    picker = app.youtube_playlist
    app.playlist_hits.clear()
    scr, dy, dx = _popup(screen, height, width, 29, 78, "YouTube Playlist")
    h, w = scr.getmaxyx()
    inside = w - 4

    def write(y, text, style=CP_WHITE):
        safe_addstr(scr, y, 2, _clip(text, inside)[0], C(style))

    media = picker.media or picker.item or {}
    write(1, _one_line(media.get("title") or "YouTube Playlist"), CP_PINK)
    if picker.error:
        write(3, picker.error, CP_ERR)
        write(h - 2, "Enter Retry   Esc Back", CP_GRAY)
        return
    if not picker.media:
        write(3, "Loading playlist tracks…", CP_GRAY)
        write(h - 2, "Esc Back", CP_GRAY)
        return

    total = len(picker.entries)
    count = len(picker.checked)
    write(2, f"{count} of {total} selected", CP_GRAY)
    budget = h - 6
    picker.top = min(picker.top, picker.cursor)
    if picker.cursor >= picker.top + budget:
        picker.top = picker.cursor - budget + 1
    for y, item in enumerate(picker.entries[picker.top:picker.top + budget], 3):
        index = picker.top + y - 3
        selected = index == picker.cursor
        prefix = "› " if selected else "  "
        prefix += "[x] " if index in picker.checked else "[ ] "
        tag = fmt_dur(item["duration"]) if item.get("duration") else ""
        room = inside - len(tag) - 1
        text, cells = _clip(prefix + _one_line(item.get("title", "Untitled")), room)
        safe_addstr(scr, y, 2, text + " " * (room - cells + 1) + tag,
                    C(CP_SEL) | curses.A_BOLD if selected else C(CP_WHITE))
        app.playlist_hits.append((dy + y, dx + 2, dx + 2 + inside, index))

    write(h - 2, "Space Toggle   A All   N None", CP_GRAY)
    write(h - 1, "Enter Install   Esc Back" if count else "Select tracks to install   Esc Back", CP_GRAY)

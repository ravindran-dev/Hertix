"""Downloads, Library, Queue, Settings, and Modal Overlays with rounded Neon Pink panels."""

import curses
import time

from .data import (
    AUDIO_FORMATS,
    AUDIO_QUALITIES,
    EQ_PRESET_NAMES,
    REPEAT_LABEL,
    SKIP_OPTS,
    SLEEP_OPTS,
    SORT_OPTS,
    SPEEDS,
    TAB_LIBRARY,
    VIDEO_QUALITIES,
    album_group_artist,
    album_group_key,
    album_group_title,
    fmt_bytes,
    fmt_dur,
    fmt_ms,
    parse_lrc,
)
from .theme import theme_names
from .theme import (
    CP_ERR,
    CP_FAV,
    CP_GRAY,
    CP_MAGENTA,
    CP_PINK,
    CP_PLAYING,
    CP_PROG_DIM,
    CP_PURPLE,
    CP_SEARCH,
    CP_SEL,
    CP_SLEEP,
    CP_WHITE,
    C,
    draw_rounded_box,
    safe_addstr,
)

LIBRARY_SECTIONS = [
    ("\uf001", "All Songs"),
    ("\uf192", "Albums"),
    ("\uf007", "Artists"),
    ("\uf114", "Folders"),
    ("\uf08a", "Favorites"),
    ("\uf1da", "Recently Played"),
    ("\uf03a", "Playlists"),
]

SETTINGS_ROWS = [
    ("Account & Cloud",                 None,               "section"),
    ("Signed in as",                    "__acct_email__",   "info"),
    ("Auth provider",                   "__acct_provider__","info"),
    ("Cloud sync",                      "__acct_cloud__",   "info"),
    ("Sync from cloud (add to this PC)", "__cloud_sync__",  "action"),
    ("Back up favorites & playlists",   "__cloud_backup__", "action"),
    ("Sign out / Switch account",       "__sign_out__",     "action"),
    ("",                                None,               "sep"),
    ("Appearance",                      None,               "section"),
    ("Theme",                           "theme",            "choice"),
    ("",                                None,               "sep"),
    ("Playback",                        None,               "section"),
    ("Speed",                           "speed",            "choice"),
    ("Skip forward",                    "skipForward",      "choice"),
    ("Skip backward",                   "skipBackward",     "choice"),
    ("Auto-next track",                 "autoNext",         "bool"),
    ("Remember playback position",      "rememberPosition", "bool"),
    ("Restore last track on launch",    "restoreTrack",     "bool"),
    ("Crossfade",                       "crossfade",        "choice"),
    ("Find lyrics online (LRCLIB)",     "onlineLyrics",     "bool"),
    ("",                                None,               "sep"),
    ("Audio Effects (mpv)",             None,               "section"),
    ("Equalizer",                       "equalizer",        "bool"),
    ("EQ Preset",                       "preset",           "choice"),
    ("Bass boost",                      "bass",             "choice"),
    ("",                                None,               "sep"),
    ("YouTube & Downloads",             None,               "section"),
    ("Download directory",              "downloadDir",      "text"),
    ("Default audio format",            "audioFormat",      "choice"),
    ("Default audio quality",           "audioQuality",     "choice"),
    ("Default video quality",           "videoQuality",     "choice"),
    ("Concurrent downloads",            "dlConcurrency",    "choice"),
    ("Auto-add audio to Library",       "autoAdd",          "bool"),
    ("Create library playlists",        "autoPlaylist",     "bool"),
    ("Auto-play completed audio",       "autoPlayDownload", "bool"),
    ("Preserve playlist order",         "preserveOrder",    "bool"),
    ("Auto-ZIP playlists",              "autoZip",          "bool"),
    ("Embed metadata tags",             "embedMetadata",    "bool"),
    ("Embed cover thumbnail",           "embedThumbnail",   "bool"),
    ("",                                None,               "sep"),
    ("Library & Storage",               None,               "section"),
    ("Add local folder / file / ZIP",   "__add__",          "action"),
    ("Rescan existing folders",         "__rescan__",       "action"),
    ("Remove unavailable entries",      "__prune__",        "action"),
    ("Clear play history",              "__clear_hist__",   "action"),
    ("Save library backup",             "__backup__",       "action"),
    ("Restore backup (phone or PC)",    "__restore__",      "action"),
    ("Total tracks",                    "__total__",        "info"),
    ("Total library size",              "__bytes__",        "info"),
    ("Playlists / Favorites",           "__pl_fav__",       "info"),
    ("Library file",                    "__datafile__",     "info"),
    ("",                                None,               "sep"),
    ("Keyboard shortcuts [?]",          "__help__",         "action"),
]


# ═══════════════════════════════════════════════════════════════ Downloads ══

SPINNER_FRAMES = "⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏"


def draw_downloads_view(scr, y: int, x: int, h: int, w: int, app):
    if h < 5 or w < 28:
        return

    jobs = app.dl.items()
    active_cnt = sum(1 for j in jobs if j["state"] in ("Queued", "Downloading", "Processing", "Zipping"))
    done_cnt   = sum(1 for j in jobs if j["state"] == "Completed")
    title = f" [ \uf019  Downloads ({len(jobs)})" + (f" · {active_cnt} active" if active_cnt else "") + (f" · {done_cnt} ready" if done_cnt else "") + " ] "

    draw_rounded_box(
        scr, y, x, h, w,
        title=title,
        title_align="left",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_PINK) | curses.A_BOLD,
    )

    ix = x + 2
    iy = y + 1
    iw = max(1, w - 4)
    ih = max(1, h - 2)

    bar = "[y] YouTube Search  [u] Paste URL  [Enter] Play  [Space] Pause/Resume  [r] Retry  [c] Cancel  [x] Clear finished"
    safe_addstr(scr, iy, ix, bar[:iw], C(CP_GRAY))
    iy += 1
    ih -= 1

    if ih <= 0:
        return

    if not jobs:
        safe_addstr(scr, iy + 1, ix, "No downloads yet.", C(CP_WHITE) | curses.A_BOLD)
        safe_addstr(scr, iy + 2, ix, "Press [y] to search YouTube Music, or [u] to paste a YouTube video/playlist URL.", C(CP_PINK))
        return

    app.dl_cursor = max(0, min(app.dl_cursor, len(jobs) - 1))
    now = time.time()
    spin = SPINNER_FRAMES[int(now * 10) % len(SPINNER_FRAMES)]

    # Rich 4-row rounded card per download when height allows
    card_h = 4 if ih >= 6 else 2
    vis_items = max(1, ih // card_h)
    scroll = max(0, app.dl_cursor - vis_items + 1)

    for idx, job in enumerate(jobs[scroll:scroll + vis_items]):
        ji = scroll + idx
        is_sel = ji == app.dl_cursor
        cy = iy + idx * card_h
        media = job.get("media", {})
        mtitle = media.get("title", "YouTube Download")
        kind = (
            f"{job.get('audioFormat', 'mp3').upper()} {job.get('quality', '320')}"
            if job.get("audio", True)
            else f"MP4 {job.get('quality', 'best')}p"
        )
        if media.get("playlist"):
            kind += f" · PL({media.get('count', len(media.get('entries', [])))})"
        state = job.get("state", "Queued")
        pct = max(0.0, min(100.0, float(job.get("progress", 0.0))))

        state_cfg = {
            "Downloading": (spin,    C(CP_PINK) | curses.A_BOLD,    "DOWNLOADING"),
            "Processing":  (spin,    C(CP_SLEEP) | curses.A_BOLD,   "PROCESSING "),
            "Zipping":     (spin,    C(CP_SLEEP) | curses.A_BOLD,   "ZIPPING    "),
            "Queued":      ("..",    C(CP_GRAY),                    "QUEUED     "),
            "Completed":   ("\uf00c", C(CP_PLAYING) | curses.A_BOLD,"COMPLETED  "),
            "Paused":      ("\uf04c", C(CP_FAV) | curses.A_BOLD,    "PAUSED     "),
            "Failed":      ("\uf00d", C(CP_ERR) | curses.A_BOLD,    "FAILED     "),
            "Cancelled":   ("\uf00d", C(CP_GRAY),                   "CANCELLED  "),
        }
        icon, st_attr, st_label = state_cfg.get(state, ("•", C(CP_WHITE), state.upper()))

        if card_h == 4 and cy + 3 < iy + ih:
            brd_attr = (C(CP_PINK) | curses.A_BOLD) if is_sel else C(CP_PURPLE)
            badge = f" [{kind}] "
            max_t = max(8, iw - len(badge) - 8)
            sel_mark = "\uf04b " if is_sel else "  "
            card_title = f" {sel_mark}{mtitle[:max_t]} "
            draw_rounded_box(
                scr, cy, ix, 4, iw,
                title=card_title,
                title_align="left",
                border_attr=brd_attr,
                title_attr=(C(CP_PINK) if is_sel else C(CP_WHITE)) | curses.A_BOLD,
            )
            # Right-aligned format badge on top border
            if iw > len(badge) + len(card_title) + 4:
                safe_addstr(scr, cy, ix + iw - len(badge) - 2, badge, C(CP_GRAY if not is_sel else CP_WHITE))

            cx = ix + 2
            cw = max(1, iw - 4)

            # Card Row 1: Stage badge + status line + right metrics (speed / ETA / size)
            metrics = []
            if job.get("speed"):
                metrics.append(job["speed"])
            if job.get("eta"):
                metrics.append(f"ETA {job['eta']}")
            if job.get("sizeStr"):
                metrics.append(job["sizeStr"])
            right_m = " · ".join(metrics)
            detail = job.get("line", "")
            left_s = f"{icon} {st_label}  {detail}"
            avail_l = max(8, cw - len(right_m) - 2) if right_m else cw
            safe_addstr(scr, cy + 1, cx, f"{icon} {st_label}", st_attr)
            st_off = len(f"{icon} {st_label}")
            if avail_l > st_off + 2:
                safe_addstr(scr, cy + 1, cx + st_off, f"  {detail}"[:avail_l - st_off], C(CP_WHITE if is_sel else CP_GRAY))
            if right_m and cw > len(right_m) + 16:
                safe_addstr(scr, cy + 1, cx + cw - len(right_m), right_m, C(CP_PINK if state == "Downloading" else CP_GRAY))

            # Card Row 2: Full-width segmented progress bar + crisp percentage
            pct_str = f" {pct:5.1f}%"
            pbar_w = max(8, cw - len(pct_str) - 1)
            if state in ("Downloading", "Processing", "Zipping") and pct < 1.0:
                # Animated indeterminate pulse while waiting for first byte / ffmpeg
                pulse = int(now * 14) % max(1, pbar_w)
                for bi in range(pbar_w):
                    dist = min(abs(bi - pulse), pbar_w - abs(bi - pulse))
                    if dist == 0:
                        safe_addstr(scr, cy + 2, cx + bi, "█", C(CP_WHITE) | curses.A_BOLD)
                    elif dist <= 2:
                        safe_addstr(scr, cy + 2, cx + bi, "▓", C(CP_PINK))
                    else:
                        safe_addstr(scr, cy + 2, cx + bi, "▒", C(CP_PROG_DIM))
            else:
                filled = int((pct / 100.0) * pbar_w)
                shimmer_x = int(now * 16) % max(1, filled) if (state == "Downloading" and filled > 2) else -1
                for bi in range(pbar_w):
                    if bi < filled:
                        if bi == shimmer_x:
                            safe_addstr(scr, cy + 2, cx + bi, "█", C(CP_WHITE) | curses.A_BOLD)
                        else:
                            ch = "█" if bi % 2 == 0 else "▊"
                            bar_c = C(CP_PLAYING if state == "Completed" else CP_PINK)
                            safe_addstr(scr, cy + 2, cx + bi, ch, bar_c)
                    else:
                        safe_addstr(scr, cy + 2, cx + bi, "▒" if bi % 2 == 0 else "░", C(CP_PROG_DIM))
            safe_addstr(scr, cy + 2, cx + pbar_w + 1, pct_str.strip(), st_attr)
        else:
            # Compact 2-row fallback with exact non-clipping right alignment
            pct_str = f"{pct:5.1f}%"
            right_col = f"[{kind}] {st_label} {pct_str}"
            title_w = max(8, iw - len(right_col) - 4)
            head = f" {'>' if is_sel else ' '} {mtitle[:title_w]:<{title_w}}  {right_col}"
            safe_addstr(scr, cy, ix, head[:iw].ljust(iw) if is_sel else head[:iw], (C(CP_SEL) | curses.A_BOLD) if is_sel else st_attr)
            if card_h == 2 and cy + 1 < iy + ih:
                pbar_w = min(22, max(8, iw // 4))
                filled = int((pct / 100.0) * pbar_w)
                safe_addstr(scr, cy + 1, ix + 3, "█" * filled, C(CP_PLAYING if state == "Completed" else CP_PINK))
                safe_addstr(scr, cy + 1, ix + 3 + filled, "▒" * (pbar_w - filled), C(CP_PROG_DIM))
                safe_addstr(scr, cy + 1, ix + 5 + pbar_w, job.get("line", "")[:max(1, iw - pbar_w - 6)], C(CP_GRAY))


# ═══════════════════════════════════════════════════════════════ Library ══

def draw_library_view(scr, y: int, x: int, h: int, w: int, app):
    if h < 5 or w < 24:
        return

    crumb = "Library"
    if app.lib_category != "Overview":
        crumb += f" > {app.lib_category}"
    if app.lib_group:
        grp_disp = album_group_title(app.lib_group) if app.lib_category == "Albums" else app.lib_group
        crumb += f" > {grp_disp}"
    if app.lib_playlist:
        pl = next((p for p in app.playlists if p["id"] == app.lib_playlist), None)
        if pl:
            crumb += f" > {pl['name']}"
    if app.search and app.lib_category == "Overview":
        crumb += " > Search Results"

    draw_rounded_box(
        scr, y, x, h, w,
        title=f" [ {crumb} ] ",
        title_align="left",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_PINK) | curses.A_BOLD,
    )

    ix = x + 2
    iy = y + 1
    iw = max(1, w - 4)
    ih = max(1, h - 2)

    if app.search_mode or app.search:
        cur = "_" if app.search_mode else ""
        sbar = f" Quick Search: {app.search}{cur} "
        safe_addstr(scr, iy, ix, sbar[:iw].ljust(iw), C(CP_SEARCH) | curses.A_BOLD)
        iy += 1
        ih -= 1

    if ih <= 0:
        return

    if app.multi_sel:
        sub = f"{len(app.multi_sel)} selected  [e]Queue  [N]Next  [f]Fav  [P]Playlist  [d]Remove  [Esc]Clear"
        safe_addstr(scr, iy, ix, sub[:iw], C(CP_SLEEP) | curses.A_BOLD)
    else:
        extra = "  [R]Rename [D]Delete" if (app.lib_category == "Playlists" and not app.lib_playlist) else ""
        sub = f"Sort: {app.sort}  [S]Sort  [/]Search  [a]Add  [y]YouTube  [o]Options  [Backspace]Back{extra}"
        safe_addstr(scr, iy, ix, sub[:iw], C(CP_GRAY))
    iy += 1
    ih -= 1

    if ih <= 0:
        return

    cat = app.lib_category
    if app.search and cat == "Overview":
        _draw_track_list(scr, iy, ix, ih, iw, app, app._visible_tracks())
    elif cat == "Overview":
        _draw_overview(scr, iy, ix, ih, iw, app)
    elif cat in ("Albums", "Artists", "Folders") and not app.lib_group and not app.lib_playlist:
        _draw_groups(scr, iy, ix, ih, iw, app)
    elif cat == "Playlists" and not app.lib_playlist:
        _draw_playlists(scr, iy, ix, ih, iw, app)
    else:
        _draw_track_list(scr, iy, ix, ih, iw, app, app._visible_tracks())


def _draw_overview(scr, y, x, h, w, app):
    counts = {
        "All Songs":       len(app.tracks),
        "Albums":          len({album_group_key(t) for t in app.tracks}),
        "Artists":         len({t["artist"] for t in app.tracks}),
        "Folders":         len({t["folder"] for t in app.tracks}),
        "Favorites":       len(app.favorites),
        "Recently Played": len(app.history),
        "Playlists":       len(app.playlists),
    }
    app.cursor = max(0, min(app.cursor, len(LIBRARY_SECTIONS) - 1))
    for i, (icon, name) in enumerate(LIBRARY_SECTIONS[:h]):
        is_sel = i == app.cursor
        cnt = counts[name]
        name_w = max(8, w - 12)
        line = f"  {icon}  {name[:name_w]:<{name_w}} {cnt:>5}"
        if is_sel:
            safe_addstr(scr, y + i, x, line[:w].ljust(w), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, y + i, x, line[:w], C(CP_WHITE))


def _draw_groups(scr, y, x, h, w, app):
    groups = app._group_items()
    if not groups:
        safe_addstr(scr, y, x, "Empty. Press [a] to add music or [y] for YouTube.", C(CP_GRAY))
        return
    app.cursor = max(0, min(app.cursor, len(groups) - 1))
    scroll = max(0, app.cursor - h + 3)
    icon = {"Albums": "\uf192", "Artists": "\uf007", "Folders": "\uf114"}.get(app.lib_category, "•")

    for row, grp in enumerate(groups[scroll:scroll + h]):
        gi = scroll + row
        is_sel = gi == app.cursor
        if app.lib_category == "Albums":
            cnt = sum(1 for t in app.tracks if album_group_key(t) == grp)
            disp = f"{album_group_title(grp)} - {album_group_artist(grp)}"
        elif app.lib_category == "Artists":
            cnt = sum(1 for t in app.tracks if t["artist"] == grp)
            disp = grp
        else:
            cnt = sum(1 for t in app.tracks if t["folder"] == grp)
            disp = grp
        name_w = max(8, w - 16)
        line = f" {icon}  {disp[:name_w]:<{name_w}} {cnt:>4} tracks"
        if is_sel:
            safe_addstr(scr, y + row, x, line[:w].ljust(w), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, y + row, x, line[:w], C(CP_WHITE))


def _draw_playlists(scr, y, x, h, w, app):
    rows = [("+ New playlist", None)] + [(p["name"], p) for p in app.playlists]
    app.cursor = max(0, min(app.cursor, len(rows) - 1))
    scroll = max(0, app.cursor - h + 3)
    for row, (name, pl) in enumerate(rows[scroll:scroll + h]):
        ri = scroll + row
        is_sel = ri == app.cursor
        name_w = max(8, w - 16)
        if pl is None:
            line = f" +  {name}"
            attr = C(CP_PINK) | curses.A_BOLD
        else:
            line = f" \uf03a  {name[:name_w]:<{name_w}} {len(pl['tracks']):>4} tracks"
            attr = C(CP_WHITE)
        if is_sel:
            safe_addstr(scr, y + row, x, line[:w].ljust(w), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, y + row, x, line[:w], attr)


def _draw_track_list(scr, y, x, h, w, app, tracks: list):
    if not tracks:
        safe_addstr(scr, y, x, "No tracks. Press [a] to add local music or [y] to download from YouTube.", C(CP_GRAY))
        return
    app.cursor = max(0, min(app.cursor, len(tracks) - 1))
    scroll = max(0, app.cursor - h + 3)
    cur_id = app.queue[app.qi] if (app.queue and 0 <= app.qi < len(app.queue)) else ""

    for row, track in enumerate(tracks[scroll:scroll + h]):
        ri = scroll + row
        tid = track["id"]
        is_sel = ri == app.cursor
        is_now = tid == cur_id
        is_fav = tid in app.favorites
        is_ms  = tid in app.multi_sel
        avail  = track.get("available", True)
        pc     = app.history.get(tid, {}).get("count", 0)

        dur     = fmt_ms(track.get("durationMs", 0))
        art_w   = min(22, max(8, w // 4))
        title_w = max(8, w - art_w - 19)
        title   = track["title"][:title_w]
        artist  = ("Unavailable" if not avail else track["artist"])[:art_w]
        check   = "\uf00c" if is_ms else ("\uf04b" if is_now else " ")
        fav_ch  = "\uf004" if is_fav else " "
        pc_s    = f"{pc:>2}x" if pc else "   "

        line = f" {check} {fav_ch} {title:<{title_w}} {artist:<{art_w}} {dur} {pc_s}"
        if is_sel:
            safe_addstr(scr, y + row, x, line[:w].ljust(w), C(CP_SEL) | curses.A_BOLD)
        else:
            if is_ms:
                attr = C(CP_SLEEP) | curses.A_BOLD
            elif not avail:
                attr = C(CP_ERR)
            elif is_now:
                attr = C(CP_PLAYING) | curses.A_BOLD
            elif is_fav:
                attr = C(CP_FAV)
            else:
                attr = C(CP_WHITE)
            safe_addstr(scr, y + row, x, line[:w], attr)


# ═══════════════════════════════════════════════════════════════ Queue ══

def draw_queue_view(scr, y: int, x: int, h: int, w: int, app):
    if h < 5 or w < 24:
        return

    q = app.queue
    draw_rounded_box(
        scr, y, x, h, w,
        title=f" [ Queue ({len(q)}) ] ",
        title_align="left",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_PINK) | curses.A_BOLD,
    )

    ix = x + 2
    iy = y + 1
    iw = max(1, w - 4)
    ih = max(1, h - 2)

    hdr = (
        f"Shuffle: {'On' if app.lib['shuffle'] else 'Off'}  |  "
        f"Repeat: {REPEAT_LABEL[app.lib['repeat']]}  |  "
        f"[Enter]Play  [o]Actions  [U/D]Move  [S]Shuffle upcoming  [c]Clear"
    )
    safe_addstr(scr, iy, ix, hdr[:iw], C(CP_GRAY))
    iy += 1
    ih -= 1

    if ih <= 0:
        return

    if not q:
        safe_addstr(scr, iy, ix, "Queue is empty. Play tracks from Library.", C(CP_GRAY))
        return

    app.q_cursor = max(0, min(app.q_cursor, len(q) - 1))
    scroll = max(0, app.q_cursor - ih + 3)

    for row, tid in enumerate(q[scroll:scroll + ih]):
        qi = scroll + row
        is_sel = qi == app.q_cursor
        is_now = qi == app.qi
        track  = app.track_by_id(tid)
        if not track:
            continue
        dur     = fmt_ms(track.get("durationMs", 0))
        fav     = "\uf004" if tid in app.favorites else " "
        now     = "\uf04b" if is_now else " "
        art_w   = min(20, max(8, iw // 4))
        title_w = max(8, iw - art_w - 19)
        title   = track["title"][:title_w]
        artist  = track["artist"][:art_w]
        line    = f" {now} {qi + 1:>3}. {fav} {title:<{title_w}} {artist:<{art_w}} {dur}"

        if is_sel:
            safe_addstr(scr, iy + row, ix, line[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        elif is_now:
            safe_addstr(scr, iy + row, ix, line[:iw], C(CP_PLAYING) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + row, ix, line[:iw], C(CP_WHITE))


# ═══════════════════════════════════════════════════════════════ Settings ══

def draw_settings_view(scr, y: int, x: int, h: int, w: int, app):
    if h < 5 or w < 24:
        return

    draw_rounded_box(
        scr, y, x, h, w,
        title=" [ Settings ] ",
        title_align="left",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_PINK) | curses.A_BOLD,
    )

    ix = x + 2
    iy = y + 1
    iw = max(1, w - 4)
    ih = max(1, h - 2)

    s = app.settings
    rows = SETTINGS_ROWS
    sel_rows = [i for i, r in enumerate(rows) if r[2] not in ("section", "sep", "info")]
    app.cursor = max(0, min(app.cursor, len(sel_rows) - 1))
    active_row = sel_rows[app.cursor] if sel_rows else -1

    scroll = max(0, active_row - ih + 3)
    for screen_row, ri in enumerate(range(scroll, min(scroll + ih, len(rows)))):
        label, key, kind = rows[ri]
        is_sel = ri == active_row

        if kind == "section":
            attr, val = C(CP_PINK) | curses.A_BOLD, ""
        elif kind == "sep":
            attr, val = C(CP_GRAY), ""
        elif kind == "bool":
            val = "On" if s.get(key, False) else "Off"
            attr = C(CP_WHITE)
        elif kind == "text":
            val = str(s.get(key, ""))
            attr = C(CP_WHITE)
        elif kind == "choice":
            if key == "speed":
                val = f"{s.get('speed', 1.0)}x"
            elif key == "preset":
                val = str(s.get("preset", "Flat"))
            elif key == "bass":
                val = f"{s.get('bass', 0) // 10}%"
            elif key in ("skipForward", "skipBackward"):
                val = f"{s.get(key, 10)} s"
            elif key == "audioFormat":
                val = str(s.get("audioFormat", "mp3")).upper()
            elif key == "audioQuality":
                q = str(s.get("audioQuality", "320"))
                val = "Best" if q == "best" else f"{q} kbps"
            elif key == "videoQuality":
                q = str(s.get("videoQuality", "720"))
                val = "Best" if q == "best" else f"{q}p"
            elif key == "dlConcurrency":
                val = f"{s.get('dlConcurrency', 2)} worker(s)"
            elif key == "crossfade":
                val = _crossfade_label(s)
            else:
                val = str(s.get(key, ""))
            attr = C(CP_WHITE)
        elif kind == "info":
            from .data import DATA_FILE
            acct = getattr(app, "account", None) or {}
            email = acct.get("email", "Not signed in (Offline)")
            name = acct.get("name", "")
            acct_disp = f"{name} <{email}>" if name and email and name != email else email
            cloud_n = sum(1 for t in app.tracks if t.get("cloudId"))
            val = {
                "__acct_email__":    acct_disp,
                "__acct_provider__": acct.get("provider", "Offline"),
                "__acct_cloud__":    f"{cloud_n} cloud track(s)" if acct.get("signed_in") else "Offline mode",
                "__total__":         str(len(app.tracks)),
                "__bytes__":         fmt_bytes(sum(t.get("bytes", 0) for t in app.tracks)),
                "__pl_fav__":        f"{len(app.playlists)} playlists  /  {len(app.favorites)} favorites",
                "__datafile__":      str(DATA_FILE),
            }.get(key, "")
            attr = C(CP_GRAY)
        elif kind == "action":
            val = "[Enter]"
            attr = C(CP_MAGENTA) | curses.A_BOLD
        else:
            val, attr = "", C(CP_WHITE)

        lbl_w = min(34, max(12, iw - 28))
        line = f"  {label[:lbl_w]:<{lbl_w}} {val}"
        if is_sel:
            safe_addstr(scr, iy + screen_row, ix, line[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + screen_row, ix, line[:iw], attr)


# ═══════════════════════════════════════════════════════════════ Overlays ══

CROSSFADE_OPTS = ["Off", "2s", "3s", "4s", "6s", "8s", "12s"]


def _crossfade_label(settings: dict) -> str:
    seconds = int(settings.get("crossfade", 0))
    return f"{seconds}s" if seconds else "Off"


def choice_spec(app, ov: str):
    return {
        "speed":        ("Playback Speed",       SPEEDS, str(float(app.settings.get("speed", 1.0)))),
        "skip_fwd":     ("Skip Forward (s)",     [str(x) for x in SKIP_OPTS], str(app.settings.get("skipForward", 10))),
        "skip_bwd":     ("Skip Backward (s)",    [str(x) for x in SKIP_OPTS], str(app.settings.get("skipBackward", 10))),
        "sort":         ("Sort Library By",      SORT_OPTS, app.sort),
        "eq_preset":    ("Equalizer Preset",     EQ_PRESET_NAMES, str(app.settings.get("preset", "Flat"))),
        "bass":         ("Bass Boost",           [f"{i * 10}%" for i in range(11)], f"{app.settings.get('bass', 0) // 10}%"),
        "audio_fmt":    ("Default Audio Format", AUDIO_FORMATS, str(app.settings.get("audioFormat", "mp3"))),
        "audio_qual":   ("Audio Quality (kbps)", AUDIO_QUALITIES, str(app.settings.get("audioQuality", "320"))),
        "video_qual":   ("Video Quality",        VIDEO_QUALITIES, str(app.settings.get("videoQuality", "720"))),
        "dl_conc":      ("Max Concurrent DLs",   ["1", "2", "3"], str(app.settings.get("dlConcurrency", 2))),
        "theme":        ("Theme (auto follows Dmon)", theme_names(), str(app.settings.get("theme", "auto"))),
        "crossfade":    ("Crossfade",            CROSSFADE_OPTS, _crossfade_label(app.settings)),
    }[ov]


def _modal_box(scr, h, w, bh, bw, title):
    by = max(0, (h - bh) // 2)
    bx = max(0, (w - bw) // 2)
    draw_rounded_box(
        scr, by, bx, bh, bw,
        title=f" [ {title} ] ",
        title_align="center",
        border_attr=C(CP_PINK),
        title_attr=C(CP_WHITE) | curses.A_BOLD,
        fill_attr=C(CP_WHITE),
    )
    return by + 1, bx + 2, max(1, bw - 4), max(1, bh - 2)


def draw_overlay(scr, h: int, w: int, app):
    ov = app.overlay
    if   ov == "help":          _ov_help(scr, h, w, app)
    elif ov == "sleep":         _ov_sleep(scr, h, w, app)
    elif ov == "lyrics":        _ov_lyrics(scr, h, w, app)
    elif ov == "track_info":    _ov_track_info(scr, h, w, app)
    elif ov in ("speed", "skip_fwd", "skip_bwd", "sort", "eq_preset", "bass",
                "audio_fmt", "audio_qual", "video_qual", "dl_conc", "theme", "crossfade"):
        _ov_choice(scr, h, w, app)
    elif ov == "playlist_pick": _ov_playlist_pick(scr, h, w, app)
    elif ov == "track_actions": _ov_track_actions(scr, h, w, app)
    elif ov == "queue_actions": _ov_queue_actions(scr, h, w, app)
    elif ov == "yt_search":     _ov_yt_search(scr, h, w, app)
    elif ov == "dl_options":    _ov_dl_options(scr, h, w, app)


def _ov_yt_search(scr, h, w, app):
    bh = min(h - 2, 24)
    bw = min(w - 4, 86)
    f_label = app.yt_filter.upper()
    title = f"YouTube Search: {app.yt_query} [{f_label}]"
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, title)

    hint = "[Enter] Download Options  [d] Quick Audio DL  [f] Filter (Songs/Videos/PL/All)  [s] New Query  [Esc] Close"
    safe_addstr(scr, iy, ix, hint[:iw], C(CP_GRAY))
    iy += 1
    ih -= 1

    if app.yt_loading:
        safe_addstr(scr, iy + 1, ix, "Searching YouTube...", C(CP_PINK) | curses.A_BOLD)
        return
    if app.yt_error:
        safe_addstr(scr, iy + 1, ix, f"Error: {app.yt_error}"[:iw], C(CP_ERR))
        return
    results = app.yt_results
    if not results:
        safe_addstr(scr, iy + 1, ix, "No results found. Press [s] to search again or [f] to switch filter.", C(CP_GRAY))
        return

    app.ov_cursor = max(0, min(app.ov_cursor, len(results) - 1))
    scroll = max(0, app.ov_cursor - ih + 2)
    for row, res in enumerate(results[scroll:scroll + ih]):
        ri = scroll + row
        is_sel = ri == app.ov_cursor
        tag = "PL" if res.get("type") == "playlist" else ("VID" if app.yt_filter == "videos" else "YT")
        dur = fmt_dur(res.get("duration", 0)) if res.get("duration") else "--:--"
        ch_w = min(20, max(8, iw // 4))
        t_w = max(10, iw - ch_w - 16)
        line = f" [{tag:<3}] {res['title'][:t_w]:<{t_w}} {res['channel'][:ch_w]:<{ch_w}} {dur}"
        if is_sel:
            safe_addstr(scr, iy + row, ix, line[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + row, ix, line[:iw], C(CP_WHITE))


def _ov_dl_options(scr, h, w, app):
    opt = app.dl_draft
    if not opt:
        return
    media = opt["media"]
    is_pl = bool(media.get("playlist"))
    audio = bool(opt["audio"])

    rows = [
        ("Format",       "Audio" if audio else "Video (MP4)"),
    ]
    if audio:
        rows.append(("Audio codec",   opt["audioFormat"].upper()))
        rows.append(("Audio quality", "Best" if opt["quality"] == "best" else f"{opt['quality']} kbps"))
    else:
        rows.append(("Video quality", "Best" if opt["quality"] == "best" else f"{opt['quality']}p"))
    if is_pl and audio:
        rows.append(("Create playlist", "Yes" if opt["createPlaylist"] else "No"))
        if opt["createPlaylist"]:
            rows.append(("Playlist name", opt["playlistName"]))
    if is_pl:
        rows.append(("Create ZIP", "Yes" if opt["autoZip"] else "No"))
    rows.append(("Start Download", ">>> [Enter]"))

    bh = min(len(rows) + 8, h - 2)
    bw = min(64, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Download Options")

    safe_addstr(scr, iy, ix, media.get("title", "YouTube Media")[:iw], C(CP_PINK) | curses.A_BOLD)
    meta = media.get("channel", "")
    if is_pl:
        meta += f"  •  Playlist ({media.get('count', len(media.get('entries', [])))} items)"
    elif media.get("duration"):
        meta += f"  •  {fmt_dur(media['duration'])}"
    safe_addstr(scr, iy + 1, ix, meta[:iw], C(CP_GRAY))
    safe_addstr(scr, iy + 2, ix, "[↑↓] Select  [Enter / ←→] Cycle/Edit  [Esc] Cancel"[:iw], C(CP_GRAY))

    ry = iy + 3
    rh = max(1, ih - 3)
    app.ov_cursor = max(0, min(app.ov_cursor, len(rows) - 1))
    for i, (label, val) in enumerate(rows[:rh]):
        is_sel = i == app.ov_cursor
        is_go = label == "Start Download"
        line = f"  {label:<18} {val}"
        if is_sel:
            safe_addstr(scr, ry + i, ix, line[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, ry + i, ix, line[:iw], (C(CP_PINK) | curses.A_BOLD) if is_go else C(CP_WHITE))


def _ov_help(scr, h, w, app):
    HELP = [
        ("NAVIGATION", ""),
        ("Tab / Shift+Tab / 1-5", "Switch tabs (Home/Downloads/Library/Queue/Settings)"),
        ("Up / Down or k / j",    "Navigate list / Quick Access"),
        ("PgUp / PgDn / g / G",   "Page up / down / first / last"),
        ("Enter",                 "Play track / Open folder or playlist"),
        ("Backspace / Left",      "Go back / clear search"),
        ("", ""),
        ("YOUTUBE & DOWNLOADS", ""),
        ("y",       "Search YouTube Music (Songs, Videos, Playlists)"),
        ("u",       "Download or analyze a YouTube URL (video or playlist)"),
        ("Space",   "Pause / Resume selected download (Downloads tab)"),
        ("r / c",   "Retry / Cancel download (Downloads tab)"),
        ("x",       "Clear completed/failed/cancelled downloads"),
        ("", ""),
        ("PLAYBACK", ""),
        ("Space",   "Pause / Resume audio"),
        ("n / p",   "Next / Previous (p restarts if > 3s)"),
        ("> / <",   "Skip forward / backward"),
        ("s / r",   "Toggle shuffle / Cycle repeat (Off -> One -> All)"),
        ("+ / - / m", "Volume up / down / mute"),
        ("Media keys", "Play, pause, next, previous (also playerctl)"),
        ("", ""),
        ("LIBRARY & PLAYLISTS", ""),
        ("a",       "Add local file, folder, or .zip archive (Tab completes)"),
        ("/",       "Quick search across title, artist, album, file"),
        ("o",       "Track options (Play next, Queue, Info, Lyrics, Remove)"),
        ("f / P",   "Toggle favorite / Add to playlist"),
        ("x / A",   "Multi-select toggle / Clear selection"),
        ("S / R / D", "Sort library / Rename or Delete playlist"),
        ("", ""),
        ("EXTRAS & QUEUE", ""),
        ("l / L",   "Lyrics viewer / Attach .lrc file"),
        ("r (in lyrics)", "Search the lyrics online again"),
        ("t",       "Next theme"),
        ("i / T",   "Track info / Sleep timer"),
        ("U / D / c", "Move queue item up / down / Clear queue"),
        ("q / ?",   "Quit / Toggle help"),
    ]
    bh = min(len(HELP) + 3, h - 2)
    bw = min(78, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Keyboard Shortcuts")
    max_scroll = max(0, len(HELP) - ih)
    app.ov_cursor = max(0, min(app.ov_cursor, max_scroll))
    for row, (key, desc) in enumerate(HELP[app.ov_cursor:app.ov_cursor + ih]):
        if not key and not desc:
            continue
        if not desc:
            safe_addstr(scr, iy + row, ix, key[:iw], C(CP_PINK) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + row, ix, f"{key:<24}{desc}"[:iw], C(CP_WHITE))


def _ov_sleep(scr, h, w, app):
    sm = app.lib.get("sleepMode", "Off")
    dl = app.lib.get("sleepDeadline", 0.0)
    opts = list(SLEEP_OPTS)
    if sm != "Off":
        opts.append(("Cancel timer", 0))
    bh = min(len(opts) + 4, h - 2)
    bw = min(44, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Sleep Timer")
    if sm != "Off":
        remain = max(0, int(dl - time.time())) if dl > 0 else 0
        status = f"Active: {sm}" + (f" ({remain // 60}:{remain % 60:02d} left)" if remain else "")
        safe_addstr(scr, iy, ix, status[:iw], C(CP_SLEEP) | curses.A_BOLD)
        iy += 1
        ih -= 1
    app.ov_cursor = max(0, min(app.ov_cursor, len(opts) - 1))
    for i, (label, _) in enumerate(opts[:ih]):
        is_sel = i == app.ov_cursor
        if is_sel:
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            attr = C(CP_ERR) if label == "Cancel timer" else C(CP_WHITE)
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw], attr)


def _ov_lyrics(scr, h, w, app):
    t = app.current_track()
    bh = min(h - 2, 26)
    bw = min(w - 4, 74)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Lyrics ([r] find online, [L] attach, [Esc] close)")
    if not t:
        safe_addstr(scr, iy, ix, "Nothing playing.", C(CP_GRAY))
        return
    raw = t.get("lyrics", "")
    if not raw:
        searching = app.lyrics.busy(t["id"])
        safe_addstr(scr, iy, ix, "Searching online..." if searching else "No lyrics found.", C(CP_WHITE))
        safe_addstr(scr, iy + 1, ix, "[r] search online   [L] attach a .lrc or .txt file", C(CP_GRAY))
        return
    parsed = parse_lrc(raw)
    if parsed:
        pos_ms = app.mpv.position * 1000
        active = max((i for i, (ms, _) in enumerate(parsed) if ms <= pos_ms), default=0)
        scroll = max(0, active - ih // 2)
        for row, (_, text) in enumerate(parsed[scroll:scroll + ih]):
            li = scroll + row
            attr = (C(CP_PINK) | curses.A_BOLD) if li == active else C(CP_GRAY)
            safe_addstr(scr, iy + row, ix, f"{'> ' if li == active else '  '}{text}"[:iw], attr)
    else:
        lines = raw.splitlines()
        app.ov_cursor = max(0, min(app.ov_cursor, max(0, len(lines) - ih)))
        for row, text in enumerate(lines[app.ov_cursor:app.ov_cursor + ih]):
            safe_addstr(scr, iy + row, ix, text[:iw], C(CP_WHITE))


def _ov_track_info(scr, h, w, app):
    tracks = app._visible_tracks() if app.tab == TAB_LIBRARY else []
    t = (tracks[app.cursor] if app.tab == TAB_LIBRARY and tracks and app.cursor < len(tracks) else app.current_track())
    bh = min(14, h - 2)
    bw = min(w - 4, 70)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Track Information")
    if not t:
        safe_addstr(scr, iy, ix, "No track selected.", C(CP_GRAY))
        return
    pc = app.history.get(t["id"], {}).get("count", 0)
    rows = [
        ("Title",    t["title"]),
        ("Artist",   t["artist"]),
        ("Album",    t["album"]),
        ("File",     t["filename"]),
        ("Audio",    f"{t.get('format', '?')} · {t.get('bitrate', 0) // 1000 if t.get('bitrate') else '?'} kbps · {fmt_bytes(t.get('bytes', 0))}"),
        ("Duration", fmt_ms(t.get("durationMs", 0))),
        ("Played",   f"{pc} time(s)"),
        ("Lyrics",   "Attached" if t.get("lyrics") else "None"),
        ("Folder",   t.get("folder", "-")),
        ("Location", t["path"]),
    ]
    for i, (label, val) in enumerate(rows[:ih]):
        safe_addstr(scr, iy + i, ix, f"{label + ':':<11}{val}"[:iw], C(CP_WHITE))


def _ov_choice(scr, h, w, app):
    title, choices, cur_val = choice_spec(app, app.overlay)
    bh = min(len(choices) + 3, h - 2)
    bw = min(40, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, title)
    app.ov_cursor = max(0, min(app.ov_cursor, len(choices) - 1))
    for i, choice in enumerate(choices[:ih]):
        is_sel = i == app.ov_cursor
        prefix = "* " if choice == cur_val else "  "
        if is_sel:
            safe_addstr(scr, iy + i, ix, f"{prefix}{choice}"[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            attr = C(CP_PINK) if choice == cur_val else C(CP_WHITE)
            safe_addstr(scr, iy + i, ix, f"{prefix}{choice}"[:iw], attr)


def _ov_playlist_pick(scr, h, w, app):
    rows = ["+ New playlist"] + [p["name"] for p in app.playlists]
    bh = min(len(rows) + 3, h - 2)
    bw = min(44, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, "Add to Playlist")
    app.ov_cursor = max(0, min(app.ov_cursor, len(rows) - 1))
    for i, name in enumerate(rows[:ih]):
        is_sel = i == app.ov_cursor
        if is_sel:
            safe_addstr(scr, iy + i, ix, f"  {name}"[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + i, ix, f"  {name}"[:iw], C(CP_WHITE))


def _ov_track_actions(scr, h, w, app):
    tracks = app._visible_tracks()
    t = tracks[app.cursor] if tracks and app.cursor < len(tracks) else None
    name = t["title"] if t else "-"
    in_fav = t and t["id"] in app.favorites
    opts = [
        ("Play now",                             False),
        ("Play next (insert in queue)",          False),
        ("Add to end of queue",                  False),
        ("Remove favorite" if in_fav else "Add favorite", False),
        ("Add to playlist",                      False),
        ("Track information",                    False),
        ("Attach .lrc lyrics",                   False),
        ("Remove from library (keep file)",      True),
        ("Upload to my cloud",                   False),
    ]
    bh = min(len(opts) + 3, h - 2)
    bw = min(46, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, name[:max(1, bw - 8)])
    app.ov_cursor = max(0, min(app.ov_cursor, len(opts) - 1))
    for i, (label, destructive) in enumerate(opts[:ih]):
        is_sel = i == app.ov_cursor
        if is_sel:
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw], C(CP_ERR) if destructive else C(CP_WHITE))


def _ov_queue_actions(scr, h, w, app):
    q = app.queue
    t = app.track_by_id(q[app.q_cursor]) if q and app.q_cursor < len(q) else None
    name = t["title"] if t else "-"
    in_fav = t and t["id"] in app.favorites
    opts = [
        ("Play now",            False),
        ("Move to play next",   False),
        ("Move up in queue",    False),
        ("Move down in queue",  False),
        ("Remove favorite" if in_fav else "Add favorite", False),
        ("Track information",   False),
        ("Remove from queue",   True),
    ]
    bh = min(len(opts) + 3, h - 2)
    bw = min(46, w - 4)
    iy, ix, iw, ih = _modal_box(scr, h, w, bh, bw, name[:max(1, bw - 8)])
    app.ov_cursor = max(0, min(app.ov_cursor, len(opts) - 1))
    for i, (label, destructive) in enumerate(opts[:ih]):
        is_sel = i == app.ov_cursor
        if is_sel:
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw].ljust(iw), C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, iy + i, ix, f"  {label}"[:iw], C(CP_ERR) if destructive else C(CP_WHITE))

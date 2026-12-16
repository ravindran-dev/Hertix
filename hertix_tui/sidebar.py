"""Left sidebar component: stats summary, Quick Access menu, and Song Cover Art."""

import curses

from .artwork import fit_art_cells, is_kitty_terminal
from .theme import (
    CP_GRAY,
    CP_PINK,
    CP_PURPLE,
    CP_SEL,
    CP_WHITE,
    C,
    draw_rounded_box,
    safe_addstr,
)

# Nerd Font icons (FontAwesome BMP codepoints)
QUICK_ACCESS_ITEMS = [
    ("\uf001", "All Songs"),
    ("\uf08a", "Favorites"),
    ("\uf1da", "Recently Played"),
    ("\uf192", "Albums"),
    ("\uf007", "Artists"),
    ("\uf114", "Folders"),
]


def draw_sidebar(scr, y: int, x: int, h: int, w: int, app):
    """
    Draw the left sidebar (~30% width) with bordered outer frame,
    stats summary, inner Quick Access menu box, and song cover artwork
    in the lower left space.
    Returns desired Kitty image placement tuple (tid, png_path, ay, ax, ah, aw) or None.
    """
    if h < 6 or w < 18:
        return None

    draw_rounded_box(scr, y, x, h, w, border_attr=C(CP_PURPLE))

    inner_x = x + 2
    inner_w = max(1, w - 4)
    cy = y + 1

    # Stats block (2 lines)
    n_tracks = len(app.tracks)
    n_playlists = len(app.playlists)
    n_favs = len(app.favorites)
    n_played = len(app.history)

    if cy < y + h - 1:
        stat1 = f"Library: {n_tracks} tracks | {n_playlists} playlists"
        safe_addstr(scr, cy, inner_x, stat1[:inner_w], C(CP_WHITE))
        cy += 1
    if cy < y + h - 1:
        stat2 = f"Favorites: {n_favs} | Played: {n_played}"
        safe_addstr(scr, cy, inner_x, stat2[:inner_w], C(CP_WHITE))
        cy += 1

    cy += 1  # spacing before Quick Access box

    # Inner Quick Access bordered box
    qa_avail_h = (y + h - 1) - cy
    if qa_avail_h < 4 or inner_w < 12:
        return None

    qa_h = min(qa_avail_h, len(QUICK_ACCESS_ITEMS) + 2)
    qa_title = "Quick Access (↑↓ + Enter to open):"
    if len(qa_title) > inner_w - 4:
        qa_title = "Quick Access:"

    draw_rounded_box(
        scr,
        cy,
        inner_x,
        qa_h,
        inner_w,
        title=qa_title,
        title_align="left",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_GRAY),
    )

    app.cursor = max(0, min(app.cursor, len(QUICK_ACCESS_ITEMS) - 1))
    row_w = max(1, inner_w - 2)
    max_rows = qa_h - 2
    scroll = max(0, app.cursor - max_rows + 1)

    for row_idx, (icon, name) in enumerate(QUICK_ACCESS_ITEMS[scroll:scroll + max_rows]):
        item_idx = scroll + row_idx
        is_sel = item_idx == app.cursor
        row_y = cy + 1 + row_idx
        label = f"  {icon}  {name}"
        if is_sel:
            bar = label[:row_w].ljust(row_w)
            safe_addstr(scr, row_y, inner_x + 1, bar, C(CP_SEL) | curses.A_BOLD)
        else:
            safe_addstr(scr, row_y, inner_x + 1, label[:row_w], C(CP_WHITE))

    # Lower Left Sidebar space: Cover Artwork (or empty-library hint)
    art_area_y = cy + qa_h
    art_area_h = (y + h - 1) - art_area_y
    t = app.current_track()

    if not t:
        if not app.tracks and art_area_h >= 2:
            safe_addstr(scr, art_area_y + 1, inner_x, "Press [a] to add music", C(CP_PINK))
        elif app.tracks and art_area_h >= 2:
            safe_addstr(scr, art_area_y + 1, inner_x, "[y] YouTube  [a] Local", C(CP_GRAY))
        return None

    if art_area_h < 5 or inner_w < 10:
        return None

    # Use full available left-side space below Quick Access for the song cover image
    box_y = art_area_y
    box_h = (y + h - 1) - box_y
    if box_h < 4:
        return None

    box_w = inner_w
    box_x = inner_x
    max_art_h = box_h - 2
    max_art_w = box_w - 2

    draw_rounded_box(
        scr,
        box_y,
        box_x,
        box_h,
        box_w,
        title=" [ Cover ] " if box_w >= 13 else "",
        title_align="center",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_GRAY),
    )

    art_png = app.artwork.get_artwork_path(t)
    if art_png is None:
        mid_y = box_y + box_h // 2
        ph = "\uf001" if max_art_w < 10 else "\uf001  No Cover"
        safe_addstr(scr, mid_y, box_x + 1, ph[:max_art_w].center(max_art_w), C(CP_GRAY))
        return None

    art_h, art_w = fit_art_cells(art_png, max_art_w, max_art_h)
    ay = box_y + 1 + max(0, (max_art_h - art_h) // 2)
    ax = box_x + 1 + max(0, (max_art_w - art_w) // 2)
    if is_kitty_terminal() and not app.overlay and not app.search_mode:
        return (t["id"], art_png, ay, ax, art_h, art_w)

    app.artwork.draw_halfblock(scr, art_png, t["id"], ay, ax, art_h, art_w)
    return None

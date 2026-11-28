"""Color palette, curses setup, and rounded Unicode box-drawing helpers."""

import curses

# Colour pair IDs
CP_WHITE     = 1   # #F4F4F5 crisp white on default transparent/dark bg
CP_PINK      = 2   # #E879F9 neon pink on default bg
CP_MAGENTA   = 3   # #D946EF vibrant magenta on default bg
CP_PURPLE    = 4   # #701A75 / #86198F muted purple/pink for inactive bars & borders
CP_GRAY      = 5   # #71717A muted gray for inactive tabs, subtitles, keybinds
CP_PILL      = 6   # Solid pink background (#E879F9) + dark text (#0E0D0F)
CP_PILL_CAP  = 7   # Pink foreground for rounded pill endcaps
CP_SEL       = 8   # Selected row: solid pink bg + black text
CP_PLAYING   = 9   # Active playing track highlight
CP_FAV       = 10  # Favourite accent
CP_ERR       = 11  # Destructive / error red
CP_SLEEP     = 12  # Sleep / multi-select cyan
CP_SEARCH    = 13  # Active search highlight
CP_PEAK      = 14  # Visualizer peak crisp white
CP_PROG_DIM  = 15  # Remaining progress segment (muted purple/gray)


def init_colors():
    """Initialize 256-color palette faithful to the Stitch Hertix TUI theme."""
    curses.start_color()
    curses.use_default_colors()
    c256 = curses.COLORS >= 256

    pink       = 177 if c256 else curses.COLOR_MAGENTA   # ~#E879F9
    neon_pink  = 213 if c256 else curses.COLOR_MAGENTA   # bright highlight
    magenta    = 171 if c256 else curses.COLOR_MAGENTA   # ~#D946EF
    purple_brd = 96  if c256 else curses.COLOR_MAGENTA   # muted pink/purple border
    purple_dim = 54  if c256 else curses.COLOR_MAGENTA   # ~#701A75 dim bars
    white      = 255 if c256 else curses.COLOR_WHITE     # ~#F4F4F5
    pure_white = 231 if c256 else curses.COLOR_WHITE
    gray       = 244 if c256 else curses.COLOR_WHITE     # ~#71717A
    dark_fg    = 232 if c256 else curses.COLOR_BLACK

    def p(pair, fg, bg=-1):
        curses.init_pair(pair, fg, bg)

    p(CP_WHITE,    white,      -1)
    p(CP_PINK,     pink,       -1)
    p(CP_MAGENTA,  magenta,    -1)
    p(CP_PURPLE,   purple_brd, -1)
    p(CP_GRAY,     gray,       -1)
    p(CP_PILL,     dark_fg,    pink)
    p(CP_PILL_CAP, pink,       -1)
    p(CP_SEL,      dark_fg,    neon_pink)
    p(CP_PLAYING,  neon_pink,  -1)
    p(CP_FAV,      pink,       -1)
    p(CP_ERR,      curses.COLOR_RED, -1)
    p(CP_SLEEP,    curses.COLOR_CYAN, -1)
    p(CP_SEARCH,   dark_fg,    pink)
    p(CP_PEAK,     pure_white, -1)
    p(CP_PROG_DIM, purple_dim, -1)


def C(pair: int) -> int:
    return curses.color_pair(pair)


def safe_addstr(scr, y: int, x: int, text: str, attr: int = 0):
    """Clip and write text safely without raising curses.error on edge cells."""
    h, w = scr.getmaxyx()
    if y < 0 or y >= h or x >= w or not text:
        return
    if x < 0:
        text = text[-x:]
        x = 0
    max_len = w - x - (1 if y == h - 1 else 0)
    if max_len <= 0:
        return
    try:
        scr.addstr(y, x, text[:max_len], attr)
    except curses.error:
        pass


def draw_rounded_box(
    scr,
    y: int,
    x: int,
    h: int,
    w: int,
    title: str = "",
    title_align: str = "left",
    border_attr: int = 0,
    title_attr: int = 0,
    fill_attr: int = 0,
):
    """
    Draw a clean rounded Unicode border box (╭ ─ ╮ │ ╰ ╯).
    Supports left-aligned or centered embedded title on the top edge.
    """
    if h < 2 or w < 2:
        return
    if not border_attr:
        border_attr = C(CP_PURPLE)
    if not title_attr:
        title_attr = C(CP_WHITE)

    inner_w = w - 2

    # Top edge
    safe_addstr(scr, y, x, "╭", border_attr)
    if title and inner_w >= 4:
        t = title[:inner_w]
        if title_align == "center":
            left_pad = max(0, (inner_w - len(t)) // 2)
            right_pad = max(0, inner_w - left_pad - len(t))
            safe_addstr(scr, y, x + 1, "─" * left_pad, border_attr)
            safe_addstr(scr, y, x + 1 + left_pad, t, title_attr)
            safe_addstr(scr, y, x + 1 + left_pad + len(t), "─" * right_pad, border_attr)
        else:
            right_pad = max(0, inner_w - len(t))
            safe_addstr(scr, y, x + 1, t, title_attr)
            safe_addstr(scr, y, x + 1 + len(t), "─" * right_pad, border_attr)
    else:
        safe_addstr(scr, y, x + 1, "─" * inner_w, border_attr)
    safe_addstr(scr, y, x + w - 1, "╮", border_attr)

    # Sides (and optional interior clear)
    for ry in range(1, h - 1):
        safe_addstr(scr, y + ry, x, "│", border_attr)
        if fill_attr:
            safe_addstr(scr, y + ry, x + 1, " " * inner_w, fill_attr)
        safe_addstr(scr, y + ry, x + w - 1, "│", border_attr)

    # Bottom edge
    safe_addstr(scr, y + h - 1, x, "╰" + "─" * inner_w + "╯", border_attr)

"""Themes, curses colour setup, and rounded Unicode box-drawing helpers.

Themes:
  auto    follow the active Dmon desktop theme (falls back to "hertix")
  hertix  the original neon pink
  void, carbon, frost, aurora, ember, mono   built-in palettes
  <name>  any ~/.config/hertix/themes/<name>.json, same shape as a Dmon theme:
          {"colors": {"bg0": "#101010", "fg": "#eeeeee", "accent": "#ffaa00", ...}}
          Missing colours are filled in from the "void" palette.
"""

import curses
import json
import os
import pathlib
import re

# Colour pair IDs
CP_WHITE     = 1   # primary text
CP_PINK      = 2   # accent
CP_MAGENTA   = 3   # bright accent
CP_PURPLE    = 4   # borders
CP_GRAY      = 5   # muted text
CP_PILL      = 6   # active tab pill
CP_PILL_CAP  = 7   # pill end caps
CP_SEL       = 8   # selected row
CP_PLAYING   = 9   # playing track
CP_FAV       = 10  # favourite
CP_ERR       = 11  # error
CP_SLEEP     = 12  # sleep / multi-select
CP_SEARCH    = 13  # search highlight
CP_PEAK      = 14  # visualizer peak
CP_PROG_DIM  = 15  # remaining progress

CONFIG_HOME = pathlib.Path(os.environ.get("XDG_CONFIG_HOME") or pathlib.Path.home() / ".config")
DMON_TOKENS = CONFIG_HOME / "dmon" / "theme" / "tokens.json"
CUSTOM_DIR = CONFIG_HOME / "hertix" / "themes"

_KEYS = ("bg0", "fg", "fg3", "faint", "border", "accent", "accent_hover", "on_accent",
         "error", "cyan", "magenta")


def _palette(*values):
    return dict(zip(_KEYS, values))


BUILTIN = {
    "void":   _palette("#090B0E", "#F4F6F8", "#747E8A", "#46505C", "#2A323C", "#B8F53D", "#CCFF65",
                       "#0B1003", "#F87171", "#5FD7E6", "#C49BFF"),
    "carbon": _palette("#161616", "#F4F4F4", "#9A9A9A", "#6B6B6B", "#454545", "#4F9DFF", "#7DB6FF",
                       "#03101F", "#F87171", "#5FD7E6", "#C49BFF"),
    "frost":  _palette("#F7F9FC", "#0C1117", "#4B5563", "#7C8796", "#BCC5D2", "#3D6300", "#4C7A00",
                       "#FFFFFF", "#B01F1F", "#07636F", "#6E2FBF"),
    "aurora": _palette("#070B12", "#EEF4FA", "#6E8298", "#3D4F66", "#25354B", "#5EF0B4", "#8BFFD0",
                       "#03140C", "#FF7A8A", "#63D8F2", "#B79CFF"),
    "ember":  _palette("#0D0A08", "#F7F1EC", "#8A7B6E", "#5C4B3E", "#382B21", "#FF8A3D", "#FFA466",
                       "#1A0B02", "#FF6B6B", "#6FD3C9", "#E39BD9"),
    "mono":   _palette("#0A0A0B", "#E4E4E6", "#7D7D83", "#55555A", "#2E2E31", "#CFCFD2", "#E4E4E6",
                       "#0A0A0B", "#E4E4E6", "#A8A8AD", "#BCBCC0"),
}


def theme_names() -> list:
    custom = sorted(p.stem for p in CUSTOM_DIR.glob("*.json")) if CUSTOM_DIR.is_dir() else []
    names = ["auto", "hertix", *BUILTIN]
    return names + [n for n in custom if n not in names]


def _read_colors(path: pathlib.Path):
    try:
        colors = json.loads(path.read_text(encoding="utf-8"))["colors"]
        valid = {k: v for k, v in colors.items()
                 if isinstance(v, str) and re.fullmatch(r"#[0-9A-Fa-f]{6}", v)}
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return None
    return {**BUILTIN["void"], **valid} if valid else None


def resolve(name: str):
    """Return (palette or None for the original look, paint_background)."""
    if name == "auto":
        # The terminal already wears the Dmon background: keep it see-through.
        return _read_colors(DMON_TOKENS), False
    custom = _read_colors(CUSTOM_DIR / f"{name}.json") if name not in BUILTIN else None
    if name in BUILTIN or custom:
        return BUILTIN.get(name) or custom, True
    return None, False


def stamp(name: str):
    """Changes whenever the colours behind a theme name change on disk."""
    path = DMON_TOKENS if name == "auto" else CUSTOM_DIR / f"{name}.json"
    try:
        return name, path.stat().st_mtime_ns
    except OSError:
        return name, 0


def xterm256(value: str) -> int:
    """Nearest colour in the fixed part of the 256-colour palette (16..255)."""
    rgb = [int(value[i:i + 2], 16) for i in (1, 3, 5)]
    steps = (0, 95, 135, 175, 215, 255)
    cube = [min(range(6), key=lambda i: abs(steps[i] - c)) for c in rgb]
    grey = min(range(24), key=lambda i: sum((8 + 10 * i - c) ** 2 for c in rgb))
    cube_err = sum((steps[i] - c) ** 2 for i, c in zip(cube, rgb))
    grey_err = sum((8 + 10 * grey - c) ** 2 for c in rgb)
    return 232 + grey if grey_err < cube_err else 16 + 36 * cube[0] + 6 * cube[1] + cube[2]


def _original_pairs(c256: bool) -> dict:
    pink      = 177 if c256 else curses.COLOR_MAGENTA
    neon_pink = 213 if c256 else curses.COLOR_MAGENTA
    magenta   = 171 if c256 else curses.COLOR_MAGENTA
    border    = 96  if c256 else curses.COLOR_MAGENTA
    dim       = 54  if c256 else curses.COLOR_MAGENTA
    white     = 255 if c256 else curses.COLOR_WHITE
    peak      = 231 if c256 else curses.COLOR_WHITE
    gray      = 244 if c256 else curses.COLOR_WHITE
    dark      = 232 if c256 else curses.COLOR_BLACK
    return {
        CP_WHITE: (white, -1), CP_PINK: (pink, -1), CP_MAGENTA: (magenta, -1),
        CP_PURPLE: (border, -1), CP_GRAY: (gray, -1), CP_PILL: (dark, pink),
        CP_PILL_CAP: (pink, -1), CP_SEL: (dark, neon_pink), CP_PLAYING: (neon_pink, -1),
        CP_FAV: (pink, -1), CP_ERR: (curses.COLOR_RED, -1), CP_SLEEP: (curses.COLOR_CYAN, -1),
        CP_SEARCH: (dark, pink), CP_PEAK: (peak, -1), CP_PROG_DIM: (dim, -1),
    }


def _themed_pairs(p: dict, paint: bool) -> dict:
    c = {k: xterm256(v) for k, v in p.items()}
    bg = c["bg0"] if paint else -1
    selected = (c["on_accent"], c["accent"])
    return {
        CP_WHITE: (c["fg"], bg), CP_PINK: (c["accent"], bg), CP_MAGENTA: (c["accent_hover"], bg),
        CP_PURPLE: (c["faint"], bg), CP_GRAY: (c["fg3"], bg), CP_PILL: selected,
        CP_PILL_CAP: (c["accent"], bg), CP_SEL: selected, CP_PLAYING: (c["accent_hover"], bg),
        CP_FAV: (c["magenta"], bg), CP_ERR: (c["error"], bg), CP_SLEEP: (c["cyan"], bg),
        CP_SEARCH: selected, CP_PEAK: (c["fg"], bg), CP_PROG_DIM: (c["border"], bg),
    }


def init_colors(name: str = "auto", scr=None):
    """(Re)define every colour pair for a theme. Safe to call while running."""
    curses.start_color()
    curses.use_default_colors()
    c256 = curses.COLORS >= 256
    palette, paint = resolve(name)
    themed = palette is not None and c256
    pairs = _themed_pairs(palette, paint) if themed else _original_pairs(c256)
    for pair, (fg, bg) in pairs.items():
        curses.init_pair(pair, fg, bg)
    if scr is not None:
        # A chosen palette paints its own page so it reads on any terminal.
        scr.bkgd(" ", curses.color_pair(CP_WHITE) if themed and paint else 0)
        scr.clearok(True)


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

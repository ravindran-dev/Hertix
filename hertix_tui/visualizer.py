"""Top-right Visualizer panel: multi-column Unicode spectrum analyzer."""

import curses
import math

from .theme import (
    CP_MAGENTA,
    CP_PEAK,
    CP_PINK,
    CP_PURPLE,
    CP_WHITE,
    C,
    draw_rounded_box,
    safe_addstr,
)

BLOCK_LEVELS = " ▁▂▃▄▅▆▇█"
SHADE_LEVELS = " ░░░░▒▒▓▓"


def _bar_height(col: int, num_cols: int, t: float, playing: bool, volume: int, speed: float) -> float:
    """
    Compute normalized bar energy [0.08, 1.0] for column `col`.
    Generates a smooth harmonic wave when idle, and a multi-band
    beat-reactive spectrum when audio is actively playing.
    """
    x = col / max(1, num_cols - 1)
    if not playing:
        # Smooth, subtle idle wave matching the mockup aesthetic
        w1 = 0.5 + 0.5 * math.sin(x * 7.5 - t * 1.6)
        w2 = 0.5 + 0.5 * math.cos(x * 13.0 + t * 1.1)
        envelope = 0.35 + 0.65 * (0.6 * w1 + 0.4 * w2)
        return max(0.08, min(0.92, envelope * 0.72))

    vol_scale = max(0.25, min(1.0, volume / 100.0))
    rate = max(0.5, speed)
    phase = t * 5.2 * rate
    bass_pulse = 0.5 + 0.5 * math.sin(phase * 1.7)
    mid_wave   = 0.5 + 0.5 * math.sin(x * 11.0 - phase * 2.3 + math.cos(x * 4.0))
    high_wave  = 0.5 + 0.5 * math.cos(x * 23.0 + phase * 3.1)
    band_bias  = (1.0 - x * 0.35) * bass_pulse * 0.55 + mid_wave * 0.35 + high_wave * 0.28
    # Occasional crisp white harmonic peaks
    peak_spike = 0.25 if ((col * 7 + int(phase * 3)) % 17 == 0) else 0.0
    level = (band_bias + peak_spike) * vol_scale
    return max(0.10, min(1.0, level))


def draw_visualizer(scr, y: int, x: int, h: int, w: int, app, now: float):
    """Render the [ Visualizer ] bordered spectrum panel."""
    if h < 4 or w < 14:
        return

    draw_rounded_box(
        scr,
        y,
        x,
        h,
        w,
        title=" [ Visualizer ] ",
        title_align="center",
        border_attr=C(CP_PURPLE),
        title_attr=C(CP_WHITE) | curses.A_BOLD,
    )

    inner_x = x + 2
    inner_y = y + 1
    inner_w = max(1, w - 4)
    inner_h = max(1, h - 2)

    playing = (not app.mpv.paused) and (not app.mpv.idle) and (app.current_track() is not None)
    vol = app.mpv.volume
    speed = float(app.settings.get("speed", 1.0))

    # Each column occupies 1 bar char (or 2-char grouped bars with 1 gap on wide panels)
    step = 2 if inner_w >= 28 else 1
    num_cols = max(1, (inner_w + (1 if step == 2 else 0)) // step)

    for ci in range(num_cols):
        level = _bar_height(ci, num_cols, now, playing, vol, speed)
        total_eighths = int(round(level * inner_h * 8))
        bx = inner_x + ci * step
        is_shaded_col = (ci % 5 in (2, 3)) and level < 0.78
        is_peak_col   = level >= 0.78

        for row_from_bottom in range(inner_h):
            ry = inner_y + (inner_h - 1 - row_from_bottom)
            cell_eighths = total_eighths - row_from_bottom * 8
            if cell_eighths <= 0:
                continue
            cell_eighths = min(8, cell_eighths)

            if is_shaded_col:
                ch = SHADE_LEVELS[cell_eighths] if cell_eighths < 8 else "▒"
                attr = C(CP_PURPLE)
            else:
                ch = BLOCK_LEVELS[cell_eighths]
                # Gradient: muted purple bottom -> bright neon pink mid -> crisp white peak
                if is_peak_col and row_from_bottom >= max(1, int(inner_h * 0.55)):
                    attr = C(CP_PEAK) | curses.A_BOLD
                elif row_from_bottom >= int(inner_h * 0.4):
                    attr = C(CP_PINK) | curses.A_BOLD
                else:
                    attr = C(CP_MAGENTA)

            safe_addstr(scr, ry, bx, ch, attr)

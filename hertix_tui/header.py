"""Top header zone: status rule, ASCII HERTIX banner, pill nav bar, and subtitle."""

import curses

from .data import TAB_ICONS, TAB_NAMES
from .theme import (
    CP_GRAY,
    CP_PINK,
    CP_PILL,
    CP_PILL_CAP,
    CP_PURPLE,
    CP_WHITE,
    C,
    safe_addstr,
)

HERTIX_BANNER = [
    " _   _   _____   ____    _____   ___   __  __ ",
    "| | | | | ____| |  _ \\  |_   _| |_ _|  \\ \\/ / ",
    "| |_| | |  _|   | |_) |   | |    | |    \\  /  ",
    "|  _  | | |___  |  _ <    | |    | |    /  \\  ",
    "|_| |_| |_____| |_| \\_\\   |_|   |___|  /_/\\_\\ ",
]

HERTIX_BANNER_COMPACT = [
    " _   _  _____  ____   _____  ___  __  __ ",
    "| |_| || ____||  _ \\ |_   _||_ _| \\ \\/ / ",
    "|  _  ||  _|  | |_) |  | |   | |   >  <  ",
    "|_| |_||_____||_| \\_\\  |_|  |___| /_/\\_\\ ",
]


def draw_header(scr, h: int, w: int, active_tab: int, account_label: str = "") -> int:
    """
    Render the top header zone and return the starting y coordinate
    for the main content area below it.
    """
    y = 0

    # 1. Top status line: ╭─  HERTIX ─────────── terminal music player ─╮
    left_label  = " \uf001 HERTIX "
    right_label = " terminal music player "
    if w >= len(left_label) + len(right_label) + 6:
        rule_len = w - len(left_label) - len(right_label) - 4
        safe_addstr(scr, y, 0, "╭─", C(CP_PURPLE))
        safe_addstr(scr, y, 2, left_label, C(CP_WHITE) | curses.A_BOLD)
        safe_addstr(scr, y, 2 + len(left_label), "─" * rule_len, C(CP_PURPLE))
        rx = 2 + len(left_label) + rule_len
        safe_addstr(scr, y, rx, right_label, C(CP_GRAY))
        safe_addstr(scr, y, rx + len(right_label), "─╮", C(CP_PURPLE))
    else:
        safe_addstr(scr, y, 0, "╭─ \uf001 HERTIX", C(CP_WHITE) | curses.A_BOLD)
    y += 1

    # 2. Large ASCII art HERTIX banner in bright neon pink (#E879F9)
    if h >= 28 and w >= 50:
        for line in HERTIX_BANNER:
            safe_addstr(scr, y, 1, line, C(CP_PINK) | curses.A_BOLD)
            y += 1
        y += 1  # clean breathing gap before pill navigation bar
    elif h >= 23 and w >= 46:
        for line in HERTIX_BANNER_COMPACT:
            safe_addstr(scr, y, 1, line, C(CP_PINK) | curses.A_BOLD)
            y += 1
        y += 1

    # 3. Navigation bar with Nerd Font rounded pill caps ( ... ) on active tab
    x = 1
    for idx, (icon, name) in enumerate(zip(TAB_ICONS, TAB_NAMES)):
        if idx == active_tab:
            pill_text = f" {icon}  {name} "
            if x + len(pill_text) + 2 < w:
                safe_addstr(scr, y, x, "\ue0b6", C(CP_PILL_CAP))
                safe_addstr(scr, y, x + 1, pill_text, C(CP_PILL) | curses.A_BOLD)
                safe_addstr(scr, y, x + 1 + len(pill_text), "\ue0b4", C(CP_PILL_CAP))
                x += len(pill_text) + 3
        else:
            label = f" {icon}  {name}  "
            safe_addstr(scr, y, x, label, C(CP_GRAY))
            x += len(label)
    y += 1

    # 4. Subtitle below tabs
    if h >= 18:
        safe_addstr(scr, y, 1, "Welcome to Hertix", C(CP_PINK))
        if account_label and w > len("Welcome to Hertix") + len(account_label) + 4:
            rx = max(len("Welcome to Hertix") + 3, w - len(account_label) - 2)
            safe_addstr(scr, y, rx, account_label, C(CP_GRAY))
        y += 1

    return y

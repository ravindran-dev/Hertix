#!/usr/bin/env python3
"""
Hertix TUI — Terminal music player presenting Android Hertix features
in a Stitch-inspired Neon Pink / Muted Purple terminal dashboard.

Usage:
  python3 hertix-tui.py [music_folder_or_file ...]
"""

from hertix_tui.app import HertixTUI, main
from hertix_tui.data import (
    fmt_bytes,
    fmt_dur,
    fmt_ms,
    import_zip_archive,
    load_library,
    make_track,
    merge_tracks,
    parse_lrc,
    save_library,
    scan_path,
)
from hertix_tui.player import MpvIPC
from hertix_tui.theme import init_colors

__all__ = [
    "HertixTUI",
    "MpvIPC",
    "fmt_bytes",
    "fmt_dur",
    "fmt_ms",
    "import_zip_archive",
    "init_colors",
    "load_library",
    "main",
    "make_track",
    "merge_tracks",
    "parse_lrc",
    "save_library",
    "scan_path",
]

if __name__ == "__main__":
    main()

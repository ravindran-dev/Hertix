"""Hertix TUI: terminal music player, companion to the Hertix Android app."""

__version__ = "1.1.0"

from .app import HertixTUI, main  # noqa: E402

__all__ = ["HertixTUI", "main"]

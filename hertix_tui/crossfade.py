"""Equal-power crossfade between two mpv engines (rules match Android)."""

import math
import time

MIN_TRACK = 2.0
LEAD = 0.3


def clamp_seconds(seconds: int) -> int:
    return 0 if seconds <= 0 else max(1, min(12, seconds))


def effective_fade(requested: int, current: float, following: float = 0.0) -> float:
    fade = clamp_seconds(requested)
    if not fade or current < MIN_TRACK:
        return 0.0
    return min(float(fade), current / 2, following / 2 if following > 0 else float(fade))


def gains(progress: float):
    angle = max(0.0, min(1.0, progress)) * math.pi / 2
    return math.cos(angle), math.sin(angle)


class Crossfade:
    """One fade in flight: `incoming` rises while the current engine falls."""

    def __init__(self, incoming, index: int, seconds: float, now=None):
        self.incoming = incoming
        self.index = index
        self.seconds = max(0.1, seconds)
        self.elapsed = 0.0
        self.last = time.monotonic() if now is None else now

    def step(self, outgoing, volume: int, paused: bool, now=None) -> bool:
        """Apply this moment's volumes. True once the fade is complete."""
        now = time.monotonic() if now is None else now
        if not paused:
            self.elapsed += max(0.0, now - self.last)
        self.last = now
        down, up = gains(self.elapsed / self.seconds)
        outgoing.set_volume(round(volume * down))
        self.incoming.set_volume(round(volume * up))
        return self.elapsed >= self.seconds

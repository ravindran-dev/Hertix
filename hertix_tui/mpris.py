"""MPRIS service: media keys, lock screen, bar widgets and `playerctl`.

The Linux counterpart of the Android notification and lock-screen controls.
Needs python-gobject; without it Hertix runs as before.
Incoming commands are queued for the UI thread, never executed here.
"""

import os
import queue
import threading

try:
    from gi.repository import Gio, GLib
except ImportError:  # pragma: no cover - optional dependency
    Gio = GLib = None

PATH = "/org/mpris/MediaPlayer2"
ROOT = "org.mpris.MediaPlayer2"
PLAYER = "org.mpris.MediaPlayer2.Player"
TRACK_PATH = "/dev/ravindran/hertix/track/"

XML = """
<node>
 <interface name="org.mpris.MediaPlayer2">
  <method name="Raise"/><method name="Quit"/>
  <property name="CanQuit" type="b" access="read"/>
  <property name="CanRaise" type="b" access="read"/>
  <property name="HasTrackList" type="b" access="read"/>
  <property name="Identity" type="s" access="read"/>
  <property name="SupportedUriSchemes" type="as" access="read"/>
  <property name="SupportedMimeTypes" type="as" access="read"/>
 </interface>
 <interface name="org.mpris.MediaPlayer2.Player">
  <method name="Next"/><method name="Previous"/><method name="Pause"/>
  <method name="PlayPause"/><method name="Stop"/><method name="Play"/>
  <method name="Seek"><arg direction="in" type="x"/></method>
  <method name="SetPosition"><arg direction="in" type="o"/><arg direction="in" type="x"/></method>
  <method name="OpenUri"><arg direction="in" type="s"/></method>
  <signal name="Seeked"><arg type="x"/></signal>
  <property name="PlaybackStatus" type="s" access="read"/>
  <property name="LoopStatus" type="s" access="readwrite"/>
  <property name="Rate" type="d" access="readwrite"/>
  <property name="Shuffle" type="b" access="readwrite"/>
  <property name="Metadata" type="a{sv}" access="read"/>
  <property name="Volume" type="d" access="readwrite"/>
  <property name="Position" type="x" access="read"/>
  <property name="MinimumRate" type="d" access="read"/>
  <property name="MaximumRate" type="d" access="read"/>
  <property name="CanGoNext" type="b" access="read"/>
  <property name="CanGoPrevious" type="b" access="read"/>
  <property name="CanPlay" type="b" access="read"/>
  <property name="CanPause" type="b" access="read"/>
  <property name="CanSeek" type="b" access="read"/>
  <property name="CanControl" type="b" access="read"/>
 </interface>
</node>
"""

_LOOP = ["None", "Track", "Playlist"]  # same order as REPEAT_OFF/ONE/ALL


def metadata(state: dict) -> dict:
    track = state.get("track")
    if not track:
        return {}
    data = {
        "mpris:trackid": GLib.Variant("o", TRACK_PATH + track["id"].replace("-", "_")),
        "xesam:title": GLib.Variant("s", track.get("title") or ""),
        "xesam:artist": GLib.Variant("as", [track.get("artist") or ""]),
        "xesam:album": GLib.Variant("s", track.get("album") or ""),
        "mpris:length": GLib.Variant("x", int(state.get("duration", 0) * 1_000_000)),
    }
    if state.get("art"):
        data["mpris:artUrl"] = GLib.Variant("s", state["art"])
    return data


class Mpris:
    def __init__(self):
        self.commands = queue.SimpleQueue()
        self.available = False
        self._state = {"status": "Stopped", "volume": 0.8, "repeat": 0, "shuffle": False,
                       "rate": 1.0, "position": 0.0, "duration": 0.0, "track": None,
                       "art": "", "navigable": False}
        self._sent = {}
        self._conn = self._context = self._loop = None

    def start(self) -> bool:
        if Gio is None:
            return False
        ready = threading.Event()
        threading.Thread(target=self._run, args=(ready,), daemon=True).start()
        ready.wait(3)
        return self.available

    def _run(self, ready):
        try:
            self._context = GLib.MainContext()
            self._context.push_thread_default()
            self._loop = GLib.MainLoop.new(self._context, False)
            self._conn = Gio.bus_get_sync(Gio.BusType.SESSION, None)
            for interface in Gio.DBusNodeInfo.new_for_xml(XML).interfaces:
                self._conn.register_object(PATH, interface, self._call, self._get, self._set)
            name = f"{ROOT}.hertix"
            if self._conn.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus",
                                    "NameHasOwner", GLib.Variant("(s)", (name,)), None, 0, 2000, None)[0]:
                name += f".instance{os.getpid()}"
            Gio.bus_own_name_on_connection(self._conn, name, Gio.BusNameOwnerFlags.NONE, None, None)
            self.available = True
        except Exception:
            self.available = False
        finally:
            ready.set()
        if self.available:
            self._loop.run()

    def stop(self):
        if self._loop:
            self._loop.quit()

    def _property(self, interface: str, name: str):
        s = self._state
        if interface == ROOT:
            values = {"CanQuit": ("b", True), "CanRaise": ("b", False), "HasTrackList": ("b", False),
                      "Identity": ("s", "Hertix"), "SupportedUriSchemes": ("as", []),
                      "SupportedMimeTypes": ("as", [])}
        else:
            has = s["track"] is not None
            values = {
                "PlaybackStatus": ("s", s["status"]), "LoopStatus": ("s", _LOOP[s["repeat"]]),
                "Rate": ("d", s["rate"]), "Shuffle": ("b", s["shuffle"]),
                "Metadata": ("a{sv}", metadata(s)), "Volume": ("d", s["volume"]),
                "Position": ("x", int(s["position"] * 1_000_000)),
                "MinimumRate": ("d", 0.5), "MaximumRate": ("d", 2.0),
                "CanGoNext": ("b", s["navigable"]), "CanGoPrevious": ("b", s["navigable"]), "CanPlay": ("b", has),
                "CanPause": ("b", has), "CanSeek": ("b", has), "CanControl": ("b", True),
            }
        return GLib.Variant(*values[name])

    def _get(self, _conn, _sender, _path, interface, name):
        return self._property(interface, name)

    def _set(self, _conn, _sender, _path, _interface, name, value):
        value = value.unpack()
        if name == "Volume":
            self.commands.put(("volume", max(0.0, min(1.0, value))))
        elif name == "Shuffle":
            self.commands.put(("shuffle", bool(value)))
        elif name == "LoopStatus" and value in _LOOP:
            self.commands.put(("repeat", _LOOP.index(value)))
        elif name == "Rate" and 0.5 <= value <= 2.0:
            self.commands.put(("rate", value))
        return True

    def _call(self, _conn, _sender, _path, _interface, method, args, invocation):
        params = args.unpack()
        if method == "Seek":
            self.commands.put(("seek", params[0] / 1_000_000))
        elif method == "SetPosition":
            self.commands.put(("position", params[1] / 1_000_000))
        elif method != "OpenUri" and method != "Raise":
            self.commands.put((method.lower(), None))
        invocation.return_value(None)

    def update(self, **state):
        """Publish the player's state; only changed properties are signalled."""
        if not self.available:
            return
        self._state = {**self._state, **state}
        s = self._state
        keys = {
            "PlaybackStatus": s["status"], "LoopStatus": s["repeat"], "Shuffle": s["shuffle"],
            "Volume": s["volume"], "Rate": s["rate"],
            "Metadata": (s["track"] and s["track"]["id"], int(s["duration"]), s["art"]),
            "CanGoNext": s["navigable"], "CanGoPrevious": s["navigable"],
        }
        changed = [k for k, v in keys.items() if self._sent.get(k) != v]
        if not changed:
            return
        self._sent = keys
        if "Metadata" in changed:
            changed += ["CanPlay", "CanPause", "CanSeek"]

        def emit():
            body = {name: self._property(PLAYER, name) for name in changed}
            self._conn.emit_signal(None, PATH, "org.freedesktop.DBus.Properties", "PropertiesChanged",
                                   GLib.Variant("(sa{sv}as)", (PLAYER, body, [])))
            return False

        self._context.invoke_full(GLib.PRIORITY_DEFAULT, emit)

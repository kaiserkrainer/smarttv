"""Control playback on the TV box over the network (adb), using VLC.

The provider allows one stream at a time, so MyTVOnline is closed before VLC starts a stream.
"""
import re
import subprocess
import time

from common import ROOT, load_config

# Run adb without flashing a console window (the app engine itself has no window).
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)

VLC = "org.videolan.vlc"
MYTVONLINE = "tv.formuler.mol3.real"


def _adb_path(cfg: dict) -> str:
    return cfg.get("adb") or str(ROOT.parent / "adb" / "platform-tools" / "adb.exe")


def adb(*args: str, timeout: int = 30) -> str:
    cfg = load_config()
    box = cfg["box"]
    r = subprocess.run([_adb_path(cfg), "-s", box, *args], capture_output=True, text=True, creationflags=NO_WINDOW,
                       encoding="utf-8", errors="replace", timeout=timeout)
    return (r.stdout or "") + (r.stderr or "")


def connect() -> bool:
    cfg = load_config()
    box = cfg["box"]
    r = subprocess.run([_adb_path(cfg), "connect", box], capture_output=True, text=True, timeout=30,
                       creationflags=NO_WINDOW)
    out = adb("get-state").strip()
    if out != "device":
        print(f"Box {box} not reachable ({(r.stdout or r.stderr).strip()} / {out}).")
        return False
    return True


def _shell_quote(s: str) -> str:
    return "'" + s.replace("'", "") + "'"


def play(url: str, title: str) -> None:
    adb("shell", "am", "force-stop", MYTVONLINE)       # frees the single allowed stream
    adb("shell", f"am start -a android.intent.action.VIEW -t video/* -n {VLC}/.StartActivity "
                 f"-d {_shell_quote(url)} --es title {_shell_quote(title[:80])}")


def stop() -> None:
    adb("shell", "am", "force-stop", VLC)


def open_mytvonline() -> None:
    adb("shell", "monkey", "-p", MYTVONLINE, "-c", "android.intent.category.LAUNCHER", "1")


KEYS = {"up": "DPAD_UP", "down": "DPAD_DOWN", "left": "DPAD_LEFT", "right": "DPAD_RIGHT", "ok": "DPAD_CENTER",
        "back": "BACK", "home": "HOME", "vol_up": "VOLUME_UP", "vol_down": "VOLUME_DOWN", "mute": "VOLUME_MUTE",
        "playpause": "MEDIA_PLAY_PAUSE", "power": "POWER"}


def key(name: str) -> bool:
    code = KEYS.get(name)
    if not code:
        return False
    adb("shell", "input", "keyevent", f"KEYCODE_{code}")
    return True


def playback_state() -> str:
    """'playing', 'buffering', 'paused', 'stopped', 'error' or 'none', from VLC's media session."""
    out = adb("shell", "dumpsys", "media_session")
    m = re.search(r"package=" + re.escape(VLC) + r"[\s\S]*?state=PlaybackState \{state=(\d+)", out)
    if not m:
        return "none"
    return {"3": "playing", "6": "buffering", "8": "buffering", "2": "paused", "1": "stopped",
            "7": "error"}.get(m.group(1), "other")


def wait_until_playing(timeout_s: int = 15) -> bool:
    end = time.time() + timeout_s
    while time.time() < end:
        st = playback_state()
        if st == "playing":
            return True
        if st == "error":
            return False
        time.sleep(1.5)
    return False

"""The Smart Channel app's engine: a small local web server for the tablet app, plus three background jobs:
  - moves on to the next pick when a programme ends (and notices if playback was closed on the TV),
  - refreshes the guide every 6 hours (and runs the AI steps when they're set up),
  - listens to the TV box's own remote: CH+ next, CH- back, red never, green like, yellow start, blue stop.

Listens on this computer only (127.0.0.1). Start it with "Smart Channel.vbs".
Usage: py remote_server.py [--port 8765] [--dry-run]
"""
import json
import re
import subprocess
import sys
import threading
import time
import traceback
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import actions
import player
from common import DATA, ROOT, db, load_config

WEB = ROOT / "web"
LOG = DATA / "app.log"
lock = threading.RLock()            # one TV action at a time
last_message = {"text": "", "at": 0.0}
REMOTE_KEYS = {"KEY_CHANNELUP": "next", "KEY_CHANNELDOWN": "back", "KEY_RED": "never", "KEY_GREEN": "like",
               "KEY_YELLOW": "play", "KEY_BLUE": "stop"}


def log(msg: str) -> None:
    line = f"{datetime.now():%Y-%m-%d %H:%M:%S}  {msg}"
    print(line, flush=True)
    try:
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except OSError:
        pass


def say(msg: str) -> None:
    last_message.update(text=msg, at=time.time())
    log(msg)


def do(action: str, payload: dict | None = None) -> dict:
    payload = payload or {}
    with lock:
        con = db()
        try:
            if action == "play":
                choice = actions.find_pick(con, payload["key"]) if payload.get("key") else None
                if payload.get("key") and not choice:
                    return {"ok": False, "message": "That programme isn't on any more."}
                actions.close(con, "next" if choice else "stopped")
                r = actions.start(con, choice)
            elif action == "next":
                r = actions.skip(con)
            elif action == "back":
                r = actions.back(con)
            elif action == "never":
                r = actions.never(con)
            elif action == "like":
                r = actions.like(con)
            elif action == "stop":
                r = actions.stop(con, open_mytvonline=bool(payload.get("mytvonline")))
            elif action == "key":
                ok = player.connect() and player.key(payload.get("key", ""))
                return {"ok": bool(ok), "message": ""}
            elif action == "refresh":
                threading.Thread(target=refresh_job, kwargs={"force": True}, daemon=True).start()
                r = {"ok": True, "message": "Refreshing the guide in the background..."}
            else:
                return {"ok": False, "message": f"Unknown action {action}"}
        finally:
            con.close()
    if r.get("message"):
        say(r["message"])
    return r


# ---------- background jobs ----------

def advance_loop() -> None:
    while True:
        time.sleep(30)
        try:
            with lock:
                con = db()
                r = actions.advance_if_ended(con)
                con.close()
            if r and r.get("message"):
                say(r["message"])
        except Exception:
            log("advance error: " + traceback.format_exc(limit=2))


def refresh_job(force: bool = False) -> None:
    try:
        log("guide refresh starting")
        r = subprocess.run([sys.executable, "-E", "-s", "-X", "utf8", str(ROOT / "refresh.py"),
                            *(["--force"] if force else [])], capture_output=True, text=True, encoding="utf-8",
                           creationflags=player.NO_WINDOW,
                           errors="replace", cwd=ROOT, timeout=3600)
        for line in (r.stdout or "").splitlines()[-25:]:
            log("  " + line)
        if r.returncode:
            log("guide refresh failed: " + (r.stderr or "")[-500:])
        else:
            say("Guide refreshed.")
    except Exception:
        log("refresh error: " + traceback.format_exc(limit=2))


def refresh_loop() -> None:
    """Refresh the guide every 6 hours, counting from the last refresh (so restarting the app doesn't
    trigger one straight away)."""
    from common import parse_iso, utcnow
    while True:
        con = db()
        r = con.execute("SELECT v FROM meta WHERE k='refreshed'").fetchone()
        con.close()
        age = (utcnow() - parse_iso(r[0])).total_seconds() if r else 1e9
        if age >= 6 * 3600:
            refresh_job()
            continue
        time.sleep(min(6 * 3600 - age + 5, 1800))


def remote_loop() -> None:
    """Read button presses from the TV box's IR remote (adb getevent) and act on the coloured/channel keys."""
    last = {}
    while True:
        try:
            if not player.connect():
                time.sleep(30)
                continue
            cfg = load_config()
            proc = subprocess.Popen([player._adb_path(cfg), "-s", cfg["box"], "shell",
                                     "getevent", "-l"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                    creationflags=player.NO_WINDOW,
                                    text=True, encoding="utf-8", errors="replace")
            log("listening to the TV remote")
            for line in proc.stdout:
                m = re.search(r"EV_KEY\s+(KEY_\w+)\s+DOWN", line)
                if not m or m.group(1) not in REMOTE_KEYS:
                    continue
                act = REMOTE_KEYS[m.group(1)]
                if time.time() - last.get(act, 0) < 1.5:      # ignore IR repeats
                    continue
                last[act] = time.time()
                with lock:
                    con = db()
                    active = actions.current(con) is not None
                    con.close()
                # Only the yellow button works from anywhere; the others only while the smart channel is on.
                if act != "play" and not active:
                    continue
                log(f"remote: {m.group(1)} -> {act}")
                threading.Thread(target=do, args=(act, {"mytvonline": True} if act == "stop" else None),
                                 daemon=True).start()
            proc.wait()
        except Exception:
            log("remote listener error: " + traceback.format_exc(limit=2))
        time.sleep(10)


# ---------- web ----------

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):   # keep the console quiet
        pass

    def _send(self, code: int, body: bytes, ctype: str) -> None:
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _json(self, obj, code: int = 200) -> None:
        self._send(code, json.dumps(obj, default=str).encode(), "application/json")

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            self._send(200, (WEB / "index.html").read_bytes(), "text/html; charset=utf-8")
        elif self.path == "/api/state":
            with lock:
                con = db()
                try:
                    s = actions.state(con)
                    s["highlights"] = highlights(con)
                finally:
                    con.close()
            s["message"] = last_message["text"] if time.time() - last_message["at"] < 12 else ""
            self._json(s)
        else:
            self._send(404, b"not found", "text/plain")

    def do_POST(self):
        if not self.path.startswith("/api/"):
            return self._send(404, b"not found", "text/plain")
        if self.headers.get("X-Smart-Channel") != "1":          # blocks drive-by requests from other web pages
            return self._send(403, b"forbidden", "text/plain")
        n = int(self.headers.get("Content-Length") or 0)
        payload = json.loads(self.rfile.read(n) or b"{}")
        try:
            self._json(do(self.path.removeprefix("/api/"), payload))
        except Exception as e:
            log("action error: " + traceback.format_exc(limit=3))
            self._json({"ok": False, "message": f"Error: {e}"}, 500)


def highlights(con) -> list[dict]:
    from common import iso, parse_iso, to_local, utcnow
    rows = con.execute("SELECT title, kind, channel, start, why FROM priorities WHERE week_of >= ? AND "
                       "(start = '' OR start >= ?) ORDER BY CASE WHEN start='' THEN 1 ELSE 0 END, start LIMIT 12",
                       (iso(utcnow() - __import__('datetime').timedelta(days=8)), iso(utcnow()))).fetchall()
    return [{"title": r["title"], "kind": r["kind"], "channel": r["channel"], "why": r["why"],
             "when": f"{to_local(parse_iso(r['start'])):%a %H:%M}" if r["start"] else "this week"} for r in rows]


def main() -> None:
    # Retired: the smart channel now runs on the TV box itself. Running this as well makes two engines fight over
    # the TV (both react to the remote, and this one plays through VLC). Kept only for testing with --dry-run.
    if "--dry-run" not in sys.argv:
        print("The Smart Channel engine now runs on the TV box. Open http://<box-ip>:8765/ instead.")
        return
    port = 8765
    if "--port" in sys.argv:
        port = int(sys.argv[sys.argv.index("--port") + 1])
    if "--dry-run" in sys.argv:          # for testing: pretend to talk to the TV
        player.connect = lambda: True
        player.play = lambda url, title: log(f"[dry-run] would play {title}")
        player.stop = lambda: log("[dry-run] would stop")
        player.open_mytvonline = lambda: log("[dry-run] would open MyTVOnline")
        player.key = lambda k: log(f"[dry-run] key {k}") or True
        player.playback_state = lambda: "playing"
        player.wait_until_playing = lambda timeout_s=15: True
    DATA.mkdir(exist_ok=True)
    try:
        server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    except OSError:
        print(f"Port {port} is busy: the Smart Channel app is probably already running.")
        return
    log(f"Smart Channel app running at http://127.0.0.1:{port}/")
    threading.Thread(target=advance_loop, daemon=True).start()
    if "--dry-run" not in sys.argv:
        threading.Thread(target=refresh_loop, daemon=True).start()
        threading.Thread(target=remote_loop, daemon=True).start()
    server.serve_forever()


if __name__ == "__main__":
    main()

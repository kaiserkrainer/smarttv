"""Everything the smart channel can do, shared by the tablet app, the TV remote and the command line."""
import random
import time
from datetime import timedelta

import picker
import player
from common import db, iso, load_config, load_profile, parse_iso, stream_url, to_local, utcnow

WATCHED_MINUTES = 15     # leaving after this long counts as watched, not a skip
RECENT = timedelta(hours=3)


def _meta(con, k: str) -> str | None:
    r = con.execute("SELECT v FROM meta WHERE k=?", (k,)).fetchone()
    return r[0] if r else None


def current(con):
    cid = _meta(con, "current")
    if not cid:
        return None
    return con.execute("SELECT * FROM history WHERE id=? AND ended IS NULL", (int(cid),)).fetchone()


def close(con, outcome: str) -> dict | None:
    cur = current(con)
    if not cur:
        return None
    now = utcnow()
    mins = (now - parse_iso(cur["started"])).total_seconds() / 60
    if outcome == "next" and mins >= WATCHED_MINUTES:
        outcome = "watched"
    con.execute("UPDATE history SET ended=?, outcome=? WHERE id=?", (iso(now), outcome, cur["id"]))
    con.execute("DELETE FROM meta WHERE k IN ('current','current_stop','current_key','current_start')")
    con.commit()
    return {"title": cur["title"], "minutes": round(mins), "outcome": outcome}


_cache: dict = {}


def _cached(key, ttl: float, fn):
    """Keep expensive pick calculations for a short while (the app asks every few seconds)."""
    hit = _cache.get(key)
    if hit and time.time() - hit[0] < ttl:
        return hit[1]
    value = fn()
    _cache.clear() if len(_cache) > 50 else None
    _cache[key] = (time.time(), value)
    return value


def _version(con) -> tuple:
    """Changes whenever something happens that should change the picks (a play, skip, like or ban)."""
    return (con.execute("SELECT COALESCE(MAX(id),0), COUNT(*) FROM history").fetchone()[:],
            con.execute("SELECT COUNT(*) FROM bans").fetchone()[0], con.execute("SELECT COUNT(*) FROM likes").fetchone()[0],
            _meta(con, "current"), _meta(con, "refreshed"))


def _exclusions(con) -> tuple[set, set]:
    since = iso(utcnow() - RECENT)
    excl_titles = {r[0] for r in con.execute(
        "SELECT title_key FROM history WHERE started>? AND outcome IN ('next','never','watched')", (since,))}
    excl_keys = {r[0] for r in con.execute(
        "SELECT c.guide_key FROM history h JOIN channels c ON c.stream_id=h.stream_id "
        "WHERE h.started>? AND h.outcome='failed'", (since,))}
    cur = current(con)
    if cur:
        excl_titles.add(cur["title_key"])
    # skipping one of your team's matches skips that match on every channel
    teams = load_profile().get("sports_teams", {})
    for r in con.execute("SELECT reason FROM history WHERE started>? AND outcome IN ('next','never')", (since,)):
        for team in teams:
            if f"{team}!" in (r["reason"] or ""):
                excl_titles.add(f"team:{team.lower()}")
    return excl_titles, excl_keys


def _rng() -> random.Random:
    return random.Random(int(time.time() // 600))   # stable order for 10 minutes, so lists don't jump about


def picks(con, n: int = 10) -> list[dict]:
    """What's on now, in the order Next / CH+ will play it (#1 first)."""
    def calc():
        excl_titles, excl_keys = _exclusions(con)
        return picker.candidates(con, excl_titles, excl_keys, rng=_rng())
    return _cached(("picks", _version(con), int(time.time() // 30)), 30, calc)[:n]


def schedule(con, n: int = 3) -> list[dict]:
    """What the smart channel will play next: the pick for when the current programme ends, then the one after."""
    def calc():
        now = utcnow()
        cur = current(con)
        stop = _meta(con, "current_stop")
        t = max(parse_iso(stop), now) if cur and stop else now
        excl_titles, excl_keys = _exclusions(con)
        out, rng = [], _rng()
        for _ in range(n):
            if t > now + timedelta(hours=24):
                break
            cs = picker.candidates(con, excl_titles, excl_keys, rng=rng, at=t)
            if not cs:
                break
            c = cs[0]
            out.append({**c, "at": t})
            excl_titles = excl_titles | {c["title_key"]} | ({f"team:{c['team'].lower()}"} if c.get("team") else set())
            t = max(c["stop"], t + timedelta(minutes=15))
        return out
    return _cached(("schedule", _version(con), int(time.time() // 120)), 120, calc)


def _play_candidate(con, c: dict) -> bool:
    cfg = load_config()
    player.play(stream_url(cfg, c["stream_id"]), c["title"])
    cur = con.execute(
        "INSERT INTO history (started, stream_id, channel, title, title_key, genre, outcome, reason) "
        "VALUES (?,?,?,?,?,?,?,?)",
        (iso(utcnow()), c["stream_id"], c["channel"], c["title"], c["title_key"], c["genre"], "playing",
         "; ".join(c["why"])))
    for k, v in (("current", str(cur.lastrowid)), ("current_stop", iso(c["stop"])),
                 ("current_start", iso(c["start"])), ("current_key", c["guide_key"])):
        con.execute("INSERT OR REPLACE INTO meta VALUES (?,?)", (k, v))
    con.commit()
    if player.wait_until_playing():
        return True
    close(con, "failed")
    return False


def start(con, choice: dict | None = None) -> dict:
    """Play `choice` (a pick from picks()), or the best pick. Tries up to 4 picks if streams won't start."""
    if not player.connect():
        return {"ok": False, "message": "Can't reach the TV box. Is it on and on the Wi-Fi?"}
    tries = [choice] if choice else picks(con, 4)
    if not tries:
        return {"ok": False, "message": "Nothing suitable on right now."}
    for c in tries:
        if _play_candidate(con, c):
            return {"ok": True, "message": f"Playing {c['title']}", "title": c["title"], "channel": c["channel"]}
    if choice:
        return {"ok": False, "message": f"{choice['title']} wouldn't start. Try another."}
    return {"ok": False, "message": "Couldn't get a stream to start. Another device may be using the one stream."}


def skip(con) -> dict:
    close(con, "next")
    return start(con)


def never(con) -> dict:
    cur = current(con)
    if cur:
        con.execute("INSERT OR REPLACE INTO bans VALUES (?,?,?)", (cur["title_key"], cur["title"], iso(utcnow())))
        con.commit()
    close(con, "never")
    r = start(con)
    if cur:
        r["message"] = f"Won't show {cur['title']} again. " + r["message"]
    return r


def like(con) -> dict:
    cur = current(con)
    if not cur:
        return {"ok": False, "message": "Nothing is playing."}
    con.execute("INSERT OR REPLACE INTO likes VALUES (?,?,?)", (cur["title_key"], cur["title"], iso(utcnow())))
    con.commit()
    return {"ok": True, "message": f"Noted: you like {cur['title']}."}


def back(con) -> dict:
    """Go back to the last *different* programme (not another copy of what's on now)."""
    cur = current(con)
    now = utcnow()
    rows = con.execute("SELECT * FROM history WHERE ended IS NOT NULL AND outcome IN ('next','watched','stopped') "
                       "AND started>? ORDER BY id DESC", (iso(now - RECENT),)).fetchall()
    if cur:
        prev = next((r for r in rows if r["title_key"] != cur["title_key"]), None)
    else:
        prev = rows[0] if rows else None
    if not prev:
        return {"ok": False, "message": "Nothing to go back to."}
    ch = con.execute("SELECT * FROM channels WHERE stream_id=?", (prev["stream_id"],)).fetchone()
    if not ch:
        return {"ok": False, "message": "That channel is gone from the list."}
    if cur:
        close(con, "next")
    # going back means it wasn't really a skip: un-skip every recent copy of it (this also lifts a team skip)
    con.execute("UPDATE history SET outcome='watched' WHERE title_key=? AND outcome='next' AND started>?",
                (prev["title_key"], iso(now - RECENT)))
    con.commit()
    on_now = con.execute("SELECT start, stop FROM programmes WHERE guide_key=? AND start<=? AND stop>?",
                         (ch["guide_key"], iso(now), iso(now))).fetchone()
    reason = [w for w in (prev["reason"] or "").split("; ") if w and w != "you went back to it"]
    c = {"stream_id": prev["stream_id"], "title": prev["title"], "title_key": prev["title_key"], "genre": prev["genre"],
         "channel": prev["channel"], "why": reason + ["you went back to it"],
         "start": parse_iso(on_now["start"]) if on_now else now,
         "stop": parse_iso(on_now["stop"]) if on_now else now + timedelta(minutes=30), "guide_key": ch["guide_key"]}
    if not player.connect():
        return {"ok": False, "message": "Can't reach the TV box."}
    ok = _play_candidate(con, c)
    return {"ok": ok, "message": f"Back to {prev['title']}" if ok else f"{prev['title']} wouldn't start."}


def stop(con, open_mytvonline: bool = False) -> dict:
    close(con, "stopped")
    if player.connect():
        player.stop()
        if open_mytvonline:
            player.open_mytvonline()
    return {"ok": True, "message": "Stopped."}


def advance_if_ended(con) -> dict | None:
    """Called every ~30 s by the app: when the current programme has ended, move on to the next pick.
    If VLC was closed on the TV (Back/Home pressed), treat it as stopped."""
    cur = current(con)
    if not cur:
        return None
    if not player.connect():
        return None
    state = player.playback_state()
    if state == "none":
        misses = int(_meta(con, "missing") or 0) + 1
        con.execute("INSERT OR REPLACE INTO meta VALUES ('missing', ?)", (str(misses),))
        con.commit()
        if misses >= 3:
            con.execute("DELETE FROM meta WHERE k='missing'")
            close(con, "stopped")
            return {"ok": True, "message": "Playback was closed on the TV; smart channel stopped."}
        return None
    con.execute("DELETE FROM meta WHERE k='missing'")
    stop_at = _meta(con, "current_stop")
    if stop_at and utcnow() > parse_iso(stop_at) + timedelta(minutes=1) and state == "playing":
        close(con, "watched")
        return start(con)
    return None


def state(con) -> dict:
    cur = current(con)
    out = {"playing": None, "refreshed": _meta(con, "refreshed"), "now": iso(utcnow())}
    if cur:
        st, sp = _meta(con, "current_start"), _meta(con, "current_stop")
        out["playing"] = {
            "title": cur["title"], "channel": cur["channel"], "why": cur["reason"],
            "since": cur["started"], "prog_start": st, "prog_stop": sp,
            "local_range": f"{to_local(parse_iso(st)):%H:%M}-{to_local(parse_iso(sp)):%H:%M}" if st and sp else "",
        }
    out["schedule"] = [{
        "title": c["title"], "channel": c["channel"], "why": c["why"],
        "at": f"{to_local(c['at']):%H:%M}", "local_range": f"{to_local(c['start']):%H:%M}-{to_local(c['stop']):%H:%M}",
        "joins_late": (c["at"] - c["start"]).total_seconds() > 600,
    } for c in schedule(con, 3)]
    out["picks"] = [{
        "i": i, "key": c["guide_key"], "title": c["title"], "channel": c["channel"], "why": c["why"], "score": c["score"],
        "local_range": f"{to_local(c['start']):%H:%M}-{to_local(c['stop']):%H:%M}",
        "progress": max(0.0, min(1.0, (utcnow() - c["start"]) / (c["stop"] - c["start"]))) if c["stop"] > c["start"] else 0,
    } for i, c in enumerate(picks(con, 12))]
    return out


def open_db():
    return db()


def find_pick(con, key: str) -> dict | None:
    return next((c for c in picks(con, 40) if c["guide_key"] == key), None)

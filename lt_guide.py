"""Fill gaps in the guide for Lithuanian channels.

Order of sources for each Lithuanian channel:
  1. the provider's own guide (already loaded by refresh.py)
  2. tv3.lt daily listings (free, no AI), for channels tv3.lt carries
  3. the AI: Claude searches the web for the channel's schedule and returns it in a fixed format
Only time slots that nothing else covers are filled. Results are cached per channel per day.

Usage: py lt_guide.py [--no-ai]
"""
import html
import json
import re
import sys
import time
import urllib.request
from datetime import datetime, timedelta

from common import DATA, WEB_UA, db, iso, local_to_utc, parse_iso, to_local, utcnow

LT_DIR = DATA / "lt"
COVERAGE_OK = 0.9

# provider channel (normalised name) -> tv3.lt slug.  "?" marks a likely-but-unconfirmed match.
TV3_SLUGS = {
    "lrt": "lrt", "lrt plius": "lrt_plius", "lnk": "lnk", "btv": "btv", "tv8": "tv8",
    "rytas": "lietuvos_rytas_tv", "lietuvos rytas tv": "lietuvos_rytas_tv",
    "viasat nature": "viasat_nature_cee", "viasat explore": "viasat_explore_cee",
    "national geographics": "national_geographic_channel_rrf",
    "sport 1 baltic": "sport_1",
    "tv1000 action": "viasat_kino_action",   # TV1000 Action was renamed Viasat Kino Action
    "3plus": "tv3plus?", "3 sport": "go3_sport_1?", "3 sport 2": "go3_sport_2?",
}


# ---------- coverage / merging ----------

def coverage(con, guide_key: str, lo, hi) -> float:
    total = (hi - lo).total_seconds()
    got = 0.0
    for r in con.execute("SELECT start, stop FROM programmes WHERE guide_key=? AND stop>? AND start<?",
                         (guide_key, iso(lo), iso(hi))):
        s, e = max(parse_iso(r["start"]), lo), min(parse_iso(r["stop"]), hi)
        got += max(0.0, (e - s).total_seconds())
    return min(1.0, got / total)


def merge(con, guide_key: str, progs: list[dict], source: str) -> int:
    """Insert programmes that don't overlap anything already in the guide for this channel."""
    existing = [(parse_iso(r["start"]), parse_iso(r["stop"])) for r in
                con.execute("SELECT start, stop FROM programmes WHERE guide_key=?", (guide_key,))]
    added = 0
    for p in progs:
        st, sp = p["start"], p["stop"]
        if any(min(sp, e) - max(st, s) > timedelta(minutes=5) for s, e in existing):
            continue
        con.execute("INSERT OR REPLACE INTO programmes VALUES (?,?,?,?,?,?,?,?,?,?)",
                    (guide_key, iso(st), iso(sp), p["title"], p.get("descr", ""), p.get("genre", ""),
                     p.get("season", ""), p.get("episode", ""), p.get("orig_title", ""), source))
        existing.append((st, sp))
        added += 1
    con.commit()
    return added


def _with_stops(progs: list[dict]) -> list[dict]:
    progs.sort(key=lambda p: p["start"])
    for a, b in zip(progs, progs[1:]):
        a["stop"] = b["start"]
    if progs:
        progs[-1]["stop"] = progs[-1]["start"] + timedelta(minutes=60)
    return [p for p in progs if p["stop"] > p["start"]]


# ---------- tv3.lt ----------

BLOCK = re.compile(r'<div class="program-item-block"[\s\S]*?(?=<div class="program-item-block"|<footer|$)')


def _field(block: str, label: str) -> str:
    m = re.search(re.escape(label) + r'\s*</span>\s*<span class="b-font">\s*([^<]*)', block)
    return html.unescape(m.group(1)).strip() if m else ""


def tv3_day(slug: str, day: str) -> list[dict]:
    LT_DIR.mkdir(parents=True, exist_ok=True)
    cache = LT_DIR / f"tv3_{slug}_{day}.html"
    if not cache.exists() or time.time() - cache.stat().st_mtime > 6 * 3600:
        req = urllib.request.Request(f"https://www.tv3.lt/programos/{slug}?d={day}", headers={"User-Agent": WEB_UA})
        with urllib.request.urlopen(req, timeout=60) as r:
            cache.write_bytes(r.read())
    page = cache.read_text(encoding="utf-8", errors="replace")
    out, prev, date = [], None, datetime.strptime(day, "%Y-%m-%d")
    for b in BLOCK.findall(page):
        t = re.search(r'<div class="time">\s*(\d{1,2}):(\d\d)\s*</div>', b)
        title = re.search(r'<div class="title">\s*([^<]+?)\s*</div>', b)
        if not t or not title:
            continue
        hm = (int(t.group(1)), int(t.group(2)))
        if prev and hm < prev:
            date += timedelta(days=1)
        prev = hm
        desc = re.search(r'<div class="text-block">\s*([\s\S]*?)\s*</div>', b)
        out.append({
            "start": local_to_utc(date.replace(hour=hm[0], minute=hm[1])),
            "title": html.unescape(title.group(1)).strip(),
            "descr": re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", desc.group(1)))).strip()[:600] if desc else "",
            "genre": _field(b, "Žanras:"), "season": _field(b, "Sezonas:"), "episode": _field(b, "Serija:"),
            "orig_title": _field(b, "Pavadinimas originalo kalba:"),
        })
    return out


def from_tv3(slug: str) -> list[dict]:
    today = to_local(utcnow()).date()
    progs = []
    for d in (today, today + timedelta(days=1)):
        progs += tv3_day(slug, d.isoformat())
    return _with_stops(progs)


# ---------- AI (Claude with web search) ----------

SUBMIT_TOOL = {
    "name": "submit_schedule",
    "description": "Submit the TV schedule you found. Call this exactly once, at the end. "
                   "Use an empty programmes list and found=false if no reliable schedule was found.",
    "strict": True,
    "input_schema": {
        "type": "object",
        "properties": {
            "found": {"type": "boolean"},
            "source_url": {"type": "string", "description": "Page the schedule came from, or empty"},
            "programmes": {
                "type": "array",
                "items": {
                    "type": "object",
                    "properties": {
                        "date": {"type": "string", "description": "YYYY-MM-DD, Lithuanian local date"},
                        "start": {"type": "string", "description": "HH:MM, Lithuanian local time (24h)"},
                        "title": {"type": "string"},
                        "genre": {"type": "string", "description": "Short genre in English, or empty"},
                        "description": {"type": "string", "description": "One-sentence description, or empty"},
                    },
                    "required": ["date", "start", "title", "genre", "description"],
                    "additionalProperties": False,
                },
            },
            "note": {"type": "string", "description": "Anything uncertain, e.g. a channel-name mismatch"},
        },
        "required": ["found", "source_url", "programmes", "note"],
        "additionalProperties": False,
    },
}


def from_ai(channel_name: str, cache_key: str) -> list[dict]:
    LT_DIR.mkdir(parents=True, exist_ok=True)
    local_now = to_local(utcnow())
    day = local_now.date().isoformat()
    cache = LT_DIR / f"ai_{re.sub(r'[^a-z0-9]+', '_', cache_key)}_{day}.json"
    if cache.exists():
        result = json.loads(cache.read_text(encoding="utf-8"))
    else:
        result = _ask_claude(channel_name, local_now)
        if result is None:
            return []
        cache.write_text(json.dumps(result, ensure_ascii=False, indent=1), encoding="utf-8")
    progs = []
    for p in result.get("programmes", []):
        try:
            st = local_to_utc(datetime.strptime(f"{p['date']} {p['start']}", "%Y-%m-%d %H:%M"))
        except (KeyError, ValueError):
            continue
        progs.append({"start": st, "title": p["title"].strip(), "genre": p.get("genre", ""),
                      "descr": p.get("description", "")})
    if result.get("note"):
        print(f"      AI note: {result['note'][:160]}")
    return _with_stops(progs)


def _ask_claude(channel_name: str, local_now: datetime) -> dict | None:
    import ai
    day = local_now.date()
    tomorrow = day + timedelta(days=1)
    prompt = (
        f"Find today's TV schedule for the channel \"{channel_name}\" as broadcast in Lithuania.\n"
        f"Today is {day.isoformat()} and it is {local_now:%H:%M} Lithuanian time. I need everything from now "
        f"until {tomorrow.isoformat()} 06:00.\n"
        "The channel name comes from an IPTV provider's list, so it may be abbreviated or slightly off; work out "
        "which real channel it is. Useful places to look (fetch them directly if helpful):\n"
        f"- https://www.tv3.lt/programos/lietuviski-kanalai?d={day.isoformat()}\n"
        f"- https://www.tv3.lt/programos/filmu-kanalai?d={day.isoformat()}\n"
        f"- https://www.tv3.lt/programos/sporto-kanalai?d={day.isoformat()}\n"
        "- the channel's own website, or another Lithuanian or Baltic TV guide you find by searching.\n"
        "Give times in Lithuanian local time. Only include listings you actually found on a page; never invent a "
        "schedule. When you are done, call submit_schedule once with the result."
    )
    return ai.research(prompt, SUBMIT_TOOL)


# ---------- main ----------

def fill(con, use_ai: bool = True) -> None:
    now = utcnow()
    lo, hi = now - timedelta(minutes=30), now + timedelta(hours=24)
    groups = {}
    for r in con.execute("SELECT guide_key, chan_key, name FROM channels WHERE lang='lt' AND bucket='main' ORDER BY quality"):
        groups.setdefault(r["guide_key"], (r["chan_key"], r["name"]))
    print(f"  {'channel':<34} {'provider':>8} {'tv3.lt':>8} {'AI':>8}")
    for guide_key, (key, name) in sorted(groups.items(), key=lambda kv: kv[1][0]):
        before = coverage(con, guide_key, lo, hi)
        cells = [f"{before:>7.0%}", "", ""]
        cov = before
        slug = TV3_SLUGS.get(key, "")
        if cov < COVERAGE_OK and slug:
            try:
                merge(con, guide_key, from_tv3(slug.rstrip("?")), "tv3.lt")
                cov = coverage(con, guide_key, lo, hi)
                cells[1] = f"{cov:>7.0%}" + ("?" if slug.endswith("?") else " ")
            except OSError as e:
                cells[1] = "  error"
                print(f"      tv3.lt fetch failed for {slug}: {e}")
        if cov < COVERAGE_OK and use_ai:
            merge(con, guide_key, from_ai(name, key), "ai")
            cov = coverage(con, guide_key, lo, hi)
            cells[2] = f"{cov:>7.0%}"
        print(f"  {name[:34]:<34} {cells[0]:>8} {cells[1]:>8} {cells[2]:>8}")
    print("  (coverage of the next 24 hours; '?' = tv3.lt channel match not yet confirmed)")


if __name__ == "__main__":
    fill(db(), use_ai="--no-ai" not in sys.argv)

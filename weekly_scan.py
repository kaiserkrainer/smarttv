"""Weekly highlights: the AI reads TV magazines and listings for the coming week and finds
  - premieres and first-run episodes,
  - national favourites ("event TV" like I'm a Celebrity, Strictly, big Lithuanian shows),
  - matches and highlights for your teams (from profile.json).
The results go into the `priorities` table, and the picker ranks matching programmes higher.

Runs by itself from refresh.py once a week (when the AI is set up). Usage: py weekly_scan.py [--force]
"""
import sys
from datetime import datetime, timedelta, timezone

import ai
from common import _last_sunday, db, iso, load_profile, local_to_utc, parse_iso, title_key, to_local, utcnow

EVERY = timedelta(days=7)

SUBMIT = {
    "name": "submit_highlights",
    "description": "Submit this week's highlights. Call exactly once, at the end.",
    "strict": True,
    "input_schema": {
        "type": "object",
        "properties": {
            "items": {
                "type": "array",
                "items": {
                    "type": "object",
                    "properties": {
                        "title": {"type": "string", "description": "Programme title as it appears in TV listings"},
                        "kind": {"type": "string", "enum": ["premiere", "first_run", "national_favourite", "sport"]},
                        "channel": {"type": "string", "description": "Broadcaster/channel, e.g. ITV1, Sky Sports Main Event, LRT"},
                        "country": {"type": "string", "enum": ["UK", "IE", "US", "CA", "AU", "NZ", "LT", "other"]},
                        "date": {"type": "string", "description": "YYYY-MM-DD, or empty if it airs on several days"},
                        "time": {"type": "string", "description": "HH:MM 24h start time, or empty"},
                        "tz": {"type": "string", "enum": ["UK", "LT", "UTC", "unknown"]},
                        "why": {"type": "string", "description": "Short reason, e.g. 'series 26 final', 'Arsenal v Chelsea, live'"},
                    },
                    "required": ["title", "kind", "channel", "country", "date", "time", "tz", "why"],
                    "additionalProperties": False,
                },
            },
            "note": {"type": "string"},
        },
        "required": ["items", "note"],
        "additionalProperties": False,
    },
}


def _uk_to_utc(naive: datetime) -> datetime:
    y = naive.year
    start, end = _last_sunday(y, 3).replace(hour=1), _last_sunday(y, 10).replace(hour=1)
    as_utc = naive.replace(tzinfo=timezone.utc)
    return as_utc - timedelta(hours=1) if start <= as_utc - timedelta(hours=1) < end else as_utc


def _start_utc(item: dict) -> str:
    if not item["date"] or not item["time"]:
        return ""
    try:
        naive = datetime.strptime(f"{item['date']} {item['time']}", "%Y-%m-%d %H:%M")
    except ValueError:
        return ""
    if item["tz"] == "UK":
        return iso(_uk_to_utc(naive))
    if item["tz"] == "LT":
        return iso(local_to_utc(naive))
    if item["tz"] == "UTC":
        return iso(naive.replace(tzinfo=timezone.utc))
    return ""


def due(con) -> bool:
    r = con.execute("SELECT v FROM meta WHERE k='weekly_scan'").fetchone()
    return not r or utcnow() - parse_iso(r[0]) >= EVERY


def run(con, force: bool = False) -> bool:
    if not force and not due(con):
        return False
    prof = load_profile()
    teams = list(prof.get("sports_teams", {}).keys())
    today = to_local(utcnow()).date()
    end = today + timedelta(days=7)
    prompt = (
        "You help a household in Lithuania decide what to watch. They watch British, Irish, American, Canadian, "
        "Australian/New Zealand and Lithuanian TV.\n"
        f"Look through TV magazines and listings for {today.isoformat()} to {end.isoformat()} and find:\n"
        "1. Premieres and first-run episodes worth knowing about: new series, returning series, finales, "
        "big one-off dramas or documentaries. Not repeats.\n"
        "2. National favourites airing this week: the shows a lot of the UK or Lithuania will be talking about "
        "(for example I'm a Celebrity, Strictly Come Dancing, The Great British Bake Off, Gogglebox, big "
        "Lithuanian entertainment shows).\n"
        f"3. Every live match and highlights programme this week involving: {', '.join(teams) or 'none'}. "
        "Give the UK broadcaster and the kick-off or programme time.\n"
        "Good sources include Radio Times, TV Times / What's on TV, The Guardian's TV guide, Digital Spy, the "
        "clubs' and leagues' fixture pages, tv3.lt and lrt.lt. Search the web to find the current pages.\n"
        f"The household's favourites, for context: {', '.join(prof.get('favourite_titles', []))}.\n"
        "Only include items you found on a page; never guess. Use the title as it appears in TV listings. "
        "Keep the list to the 40 most useful items. When done, call submit_highlights once."
    )
    print("  Weekly highlights scan: asking the AI to read this week's TV magazines...")
    result = ai.research(prompt, SUBMIT, searches=10, fetches=8)
    if result is None:
        return False
    week_of = iso(utcnow())
    rows = [(title_key(i["title"]), i["title"].strip(), i["kind"], i["channel"], i["country"], _start_utc(i),
             i["why"].strip(), week_of) for i in result.get("items", []) if title_key(i["title"])]
    con.executemany("INSERT OR REPLACE INTO priorities VALUES (?,?,?,?,?,?,?,?)", rows)
    con.execute("INSERT OR REPLACE INTO meta VALUES ('weekly_scan', ?)", (week_of,))
    con.commit()
    print(f"  Weekly highlights: {len(rows)} items saved.")
    if result.get("note"):
        print(f"  AI note: {result['note'][:200]}")
    return True


def this_week(con) -> list[dict]:
    return [dict(r) for r in con.execute(
        "SELECT title, kind, channel, country, start, why FROM priorities WHERE week_of >= ? ORDER BY start",
        (iso(utcnow() - timedelta(days=8)),))]


if __name__ == "__main__":
    c = db()
    if not run(c, force="--force" in sys.argv):
        print("Not run (not due yet, or the AI isn't set up). Use --force to run anyway.")
    for item in this_week(c):
        when = f"{to_local(parse_iso(item['start'])):%a %d %b %H:%M}" if item["start"] else "this week"
        print(f"  {item['kind']:<18} {when:<16} {item['title'][:40]:<40} {item['channel'][:20]:<20} {item['why'][:50]}")

"""Title details from the AI: for each programme title in the coming day's guide that we haven't seen before,
ask Claude what it is: movie or series, the year it first aired, genres, whether it's a Christmas title,
whether it's news, and how well regarded it is. The guide itself has none of this.

Each title is looked up once and kept in the `title_info` table. Runs from refresh.py when the AI is set up.
Usage: py enrich.py [max_titles]
"""
import json
import sys
from datetime import timedelta

import ai
from common import db, iso, title_key, utcnow

BATCH = 120
GENRES = ["drama", "period drama", "comedy", "sitcom", "reality", "competition", "quiz/game show",
          "property/building/renovation", "lifestyle", "cooking", "documentary", "nature", "history", "sci-fi",
          "fantasy", "crime", "thriller", "horror", "action", "romance", "family", "kids", "animation", "sport",
          "news/current affairs", "talk show", "music", "religion", "shopping", "soap", "other"]

SCHEMA = {
    "type": "object",
    "properties": {
        "titles": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "kind": {"type": "string", "enum": ["movie", "series", "sport", "news", "other"]},
                    "first_year": {"type": "integer", "description": "Year first released/aired; 0 if unknown"},
                    "genres": {"type": "array", "items": {"type": "string", "enum": GENRES}},
                    "christmas": {"type": "boolean"},
                    "quality": {"type": "integer", "description": "1-5 how well regarded; 0 if unknown"},
                },
                "required": ["id", "kind", "first_year", "genres", "christmas", "quality"],
                "additionalProperties": False,
            },
        }
    },
    "required": ["titles"],
    "additionalProperties": False,
}


def ensure_table(con) -> None:
    con.execute("""CREATE TABLE IF NOT EXISTS title_info (
        title_key TEXT PRIMARY KEY, title TEXT, kind TEXT, first_year INTEGER, genres TEXT,
        christmas INTEGER, quality INTEGER, updated TEXT)""")


def pending(con, limit: int) -> list[dict]:
    ensure_table(con)
    now = utcnow()
    known = {r[0] for r in con.execute("SELECT title_key FROM title_info")}
    rows = con.execute(
        """SELECT p.title, p.descr, p.genre, p.orig_title, c.name FROM programmes p
           JOIN channels c ON c.guide_key = p.guide_key
           WHERE c.bucket = 'main' AND p.stop > ? AND p.start < ? GROUP BY p.title""",
        (iso(now), iso(now + timedelta(hours=24)))).fetchall()
    out, seen = [], set()
    for r in rows:
        tk = title_key(r["title"])
        if not tk or tk in known or tk in seen:
            continue
        seen.add(tk)
        out.append({"title_key": tk, "title": r["title"], "hint": f"{r['orig_title'] or ''} | {r['name']} | "
                    f"{(r['genre'] or '')} | {(r['descr'] or '')[:140]}"})
        if len(out) >= limit:
            break
    return out


def run(con, max_titles: int = 1500) -> int:
    todo = pending(con, max_titles)
    if not todo:
        return 0
    print(f"  Title details: asking the AI about {len(todo)} new titles...")
    done = 0
    for i in range(0, len(todo), BATCH):
        chunk = todo[i:i + BATCH]
        listing = "\n".join(f"{n}. {t['title']}  [{t['hint']}]" for n, t in enumerate(chunk))
        prompt = (
            "These are TV programme titles from tonight's and tomorrow's TV guides (UK, US, Canada, Australia, NZ, "
            "Ireland, Lithuania). Each line has an id, the title, then hints in brackets: original title, channel, "
            "genre, start of description.\n"
            "For each, say what it is from your own knowledge: movie, series, sport, news or other; the year it was "
            "first released or first aired (for a long-running series, its first season); its genres; whether it "
            "is a Christmas title; and how well regarded it is, 1-5. Use 0 when you don't know. Don't guess a year "
            "for something you don't recognise.\n\n" + listing
        )
        result = ai.structured(prompt, SCHEMA)
        if result is None:
            break
        rows = []
        for t in result.get("titles", []):
            if 0 <= t["id"] < len(chunk):
                c = chunk[t["id"]]
                rows.append((c["title_key"], c["title"], t["kind"], t["first_year"] or None,
                             ",".join(t["genres"]), int(t["christmas"]), t["quality"] or None, iso(utcnow())))
        con.executemany("INSERT OR REPLACE INTO title_info VALUES (?,?,?,?,?,?,?,?)", rows)
        con.commit()
        done += len(rows)
    print(f"  Title details: {done} titles saved.")
    return done


if __name__ == "__main__":
    c = db()
    n = run(c, int(sys.argv[1]) if len(sys.argv) > 1 else 1500)
    if not n:
        print("Nothing new to look up, or the AI isn't set up yet.")
    for r in c.execute("SELECT * FROM title_info ORDER BY updated DESC LIMIT 10"):
        print(json.dumps(dict(r), ensure_ascii=False))

"""Sort every live entry into buckets the smart channel can use.

Buckets:
  main          English or Lithuanian channel that has a guide
  main_noguide  English or Lithuanian channel without a guide (name only)
  loop247       24/7 single-show / single-theme loop (English); the name says what it plays
  event         one-off match / PPV slot whose name carries the event and time
  foreign_sport non-English sports channel (used only when a sport isn't on an English/LT channel)
  skip          everything else (separators, other languages, empty slots)

Usage as a script: py pool.py <data_dir>   -> prints a summary
"""
import json
import re
import sys
from collections import Counter
from pathlib import Path

PREFIX = re.compile(r"^\s*([A-Za-z0-9+ \-]{1,12}?)\s*[|:]")
SEPARATOR = re.compile(r"^\W*#{2,}|^\s*[-=*]{3,}|^\s*#")
EMPTY = re.compile(r"no event|^\s*(end|ended)\s*\||offline|coming soon", re.I)
EVENT = re.compile(r"\bppv\b|\bevent\b|@|\bvs\.?\b| v | - .* - |\blive \||\bnext \||\d{1,2}(:\d\d)?\s*(am|pm)\b", re.I)
SPORT = re.compile(r"sport|soccer|football|futbol|fútbol|calcio|f1|formula|moto ?gp|nba|nfl|nhl|mlb|ufc|boxing|tennis|golf|"
                   r"rugby|cricket|dazn|espn|bein|eurosport|arena|viaplay sport|setanta|premier league|liga|ligue|"
                   r"bundesliga|serie a|hockey|basket|darts|snooker|racing|wwe", re.I)
ENGLISH_CATS = re.compile(
    r"^(UK|US|AU|NZ)\s*[|:]|^CA\s*\|\s*(ENGLISH|KIDS|LOCALS|SPORT|SPORTSNET|STINGRAY|PRIME|SN\+|TSN\+|AHL|OHL|WHL|QMJHL|SOCCER)|"
    r"^IR\s*\|\s*IRELAND|^EN\s*[|:]|ENGLISH|^24/7|^4K UHD|^FORMULA 1|WORLD LIVE SPORTS", re.I)
LITHUANIAN_CATS = re.compile(r"^LT\s*\|", re.I)
FRENCH_CA = re.compile(r"^CA\s*\|\s*(FRENCH|FOREIGN)", re.I)


def _bucket(s: dict, cat: str) -> tuple[str, str]:
    name = s["name"].strip()
    if SEPARATOR.search(name) or EMPTY.search(name):
        return "skip", ""
    lang = ""
    if LITHUANIAN_CATS.search(cat) or re.match(r"\s*LT\s*[|:]", name):
        lang = "lt"
    elif ENGLISH_CATS.search(cat) and not FRENCH_CA.search(cat):
        lang = "en"
    elif re.match(r"\s*(UK|US|AU|NZ|EN|ENGLISH)\s*[|:]", name):
        lang = "en"
    # WORLD LIVE SPORTS / 4K mix languages; trust the channel's own prefix there
    if lang == "en" and re.search(r"WORLD LIVE SPORTS|4K UHD", cat, re.I):
        m = PREFIX.match(name)
        if m and m.group(1).strip().upper() not in {"UK", "US", "CA", "AU", "NZ", "EN", "4K"}:
            lang = ""
    is_247 = bool(re.match(r"\s*24/7", name) or re.search(r"24/7", cat))
    is_event = bool(EVENT.search(name)) and not s.get("epg_channel_id") and not is_247
    is_sport = bool(SPORT.search(name) or SPORT.search(cat))
    if lang:
        if is_247:
            return "loop247", lang
        if is_event and lang != "lt":   # Lithuanian channels are few; keep them all as regular channels
            return "event", lang
        # Lithuanian channels always count as main: tv3.lt / the AI fill their guide gaps
        return ("main" if s.get("epg_channel_id") or lang == "lt" else "main_noguide"), lang
    if is_sport:
        return ("event" if is_event else "foreign_sport"), "other"
    return "skip", ""


def classify(streams: list[dict], cats: dict[str, str]) -> list[dict]:
    out = []
    for s in streams:
        cat = cats.get(s["category_id"], "")
        b, lang = _bucket(s, cat)
        out.append({
            "stream_id": int(s["stream_id"]), "name": s["name"].strip(), "category": cat,
            "epg_id": s.get("epg_channel_id") or "",
            "catchup_days": int(s.get("tv_archive_duration") or 0) if str(s.get("tv_archive")) == "1" else 0,
            "bucket": b, "lang": lang,
        })
    return out


if __name__ == "__main__":
    data = Path(sys.argv[1])
    streams = json.loads((data / "get_live_streams.json").read_text(encoding="utf-8"))
    cats = {c["category_id"]: c["category_name"] for c in
            json.loads((data / "get_live_categories.json").read_text(encoding="utf-8"))}
    out = classify(streams, cats)
    for (b, lang), n in sorted(Counter((x["bucket"], x["lang"]) for x in out).items()):
        print(f"  {b:<14} {lang:<6} {n:>6}")

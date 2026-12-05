"""Download the provider's channel list and guide, sort channels, and load the guide into the database.

Also runs the weekly AI highlights scan when it's due (once a week, if the AI is set up).

Usage: py refresh.py [--force] [--no-lt] [--no-ai]
  --force  re-download even if the cached files are less than 6 hours old
  --no-lt  skip filling Lithuanian guide gaps
  --no-ai  skip both AI steps (Lithuanian gaps come from tv3.lt only)
"""
import json
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone

from common import DATA, UA, channel_key, db, iso, load_config, quality_rank, utcnow
from pool import classify

MAX_AGE = 6 * 3600


def _get(url: str, timeout: int = 300) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def download(force: bool) -> None:
    cfg = load_config()
    auth = urllib.parse.urlencode({"username": cfg["username"], "password": cfg["password"]})
    base = cfg["server"].rstrip("/")
    targets = {
        "get_live_categories.json": f"{base}/player_api.php?{auth}&action=get_live_categories",
        "get_live_streams.json": f"{base}/player_api.php?{auth}&action=get_live_streams",
        "epg.xml": f"{base}/xmltv.php?{auth}",
    }
    DATA.mkdir(exist_ok=True)
    for fname, url in targets.items():
        p = DATA / fname
        if not force and p.exists() and time.time() - p.stat().st_mtime < MAX_AGE:
            print(f"  {fname}: cached ({(time.time() - p.stat().st_mtime) / 3600:.1f}h old)")
            continue
        t = time.time()
        raw = _get(url)
        tmp = p.with_suffix(p.suffix + ".part")
        tmp.write_bytes(raw)
        tmp.replace(p)
        print(f"  {fname}: {len(raw) / 1e6:.1f} MB in {time.time() - t:.0f}s")


def _ts(v: str) -> datetime:
    v = v.strip()
    try:
        return datetime.strptime(v, "%Y%m%d%H%M%S %z").astimezone(timezone.utc)
    except ValueError:
        return datetime.strptime(v[:14], "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)


def load(con) -> None:
    streams = json.loads((DATA / "get_live_streams.json").read_text(encoding="utf-8"))
    cats = {c["category_id"]: c["category_name"] for c in
            json.loads((DATA / "get_live_categories.json").read_text(encoding="utf-8"))}
    pool = classify(streams, cats)
    con.execute("DELETE FROM channels")
    rows = []
    for c in pool:
        if c["bucket"] == "skip":
            continue
        key = channel_key(c["name"])
        guide_key = f"epg:{c['epg_id']}" if c["epg_id"] else (f"lt:{key}" if c["lang"] == "lt" else "")
        rows.append((c["stream_id"], c["name"], c["category"], c["epg_id"], c["bucket"], c["lang"],
                     c["catchup_days"], key, quality_rank(c["name"]), guide_key))
    con.executemany("INSERT INTO channels VALUES (?,?,?,?,?,?,?,?,?,?)", rows)
    print(f"  channels kept: {len(rows)} of {len(pool)}")

    wanted = {r[0] for r in con.execute(
        "SELECT DISTINCT epg_id FROM channels WHERE epg_id != '' AND bucket IN ('main','foreign_sport')")}
    now = utcnow()
    lo, hi = now - timedelta(hours=6), now + timedelta(hours=48)
    con.execute("DELETE FROM programmes WHERE source = 'provider'")
    con.execute("DELETE FROM programmes WHERE stop < ?", (iso(now - timedelta(days=1)),))
    batch, n = [], 0
    for _, el in ET.iterparse(DATA / "epg.xml", events=("end",)):
        if el.tag != "programme":
            if el.tag == "channel":
                el.clear()
            continue
        cid = el.get("channel")
        if cid in wanted:
            st, sp = _ts(el.get("start")), _ts(el.get("stop"))
            if sp > lo and st < hi:
                t, d = el.find("title"), el.find("desc")
                cat = el.find("category")
                batch.append((f"epg:{cid}", iso(st), iso(sp), (t.text or "").strip() if t is not None else "",
                              (d.text or "").strip() if d is not None and d.text else "",
                              (cat.text or "").strip() if cat is not None and cat.text else "",
                              "", "", "", "provider"))
                if len(batch) >= 5000:
                    con.executemany("INSERT OR REPLACE INTO programmes VALUES (?,?,?,?,?,?,?,?,?,?)", batch)
                    n += len(batch)
                    batch = []
        el.clear()
    con.executemany("INSERT OR REPLACE INTO programmes VALUES (?,?,?,?,?,?,?,?,?,?)", batch)
    n += len(batch)
    print(f"  guide programmes loaded (next 48h, your pool): {n}")
    con.execute("INSERT OR REPLACE INTO meta VALUES ('refreshed', ?)", (iso(now),))
    con.commit()


def main() -> None:
    args = set(sys.argv[1:])
    print("Downloading provider data...")
    download("--force" in args)
    con = db()
    print("Loading into the database...")
    load(con)
    if "--no-lt" not in args:
        import lt_guide
        print("Filling Lithuanian guide gaps...")
        lt_guide.fill(con, use_ai="--no-ai" not in args)
    if "--no-ai" not in args:
        import ai
        if ai.available()[0]:
            import enrich
            import weekly_scan
            enrich.run(con)
            if weekly_scan.due(con):
                weekly_scan.run(con)


if __name__ == "__main__":
    main()

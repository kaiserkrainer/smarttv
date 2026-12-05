"""Send likes, bans and viewing history from this PC's database to the Smart Channel app on the TV box.

Usage: py export_for_box.py <box_address>
"""
import json
import sqlite3
import sys
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

if len(sys.argv) < 2:
    sys.exit("Usage: py export_for_box.py <box_address>")
box = sys.argv[1]
con = sqlite3.connect(Path(__file__).parent / "data" / "tv.db")
con.row_factory = sqlite3.Row


def epoch(s):
    return int(datetime.strptime(s, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp()) if s else 0


data = {
    "likes": [{"title_key": r["title_key"], "title": r["title"], "created": epoch(r["created"])}
              for r in con.execute("SELECT * FROM likes")],
    "bans": [{"title_key": r["title_key"], "title": r["title"], "created": epoch(r["created"])}
             for r in con.execute("SELECT * FROM bans")],
    "history": [{"started": epoch(r["started"]), "ended": epoch(r["ended"]) or epoch(r["started"]),
                 "stream_id": r["stream_id"], "channel": r["channel"], "title": r["title"], "title_key": r["title_key"],
                 "genre": r["genre"] or "", "reason": r["reason"] or "",
                 "outcome": "stopped" if r["outcome"] == "playing" else r["outcome"]}
                for r in con.execute("SELECT * FROM history ORDER BY id")],
}
req = urllib.request.Request(f"http://{box}:8765/api/import", data=json.dumps(data).encode(), method="POST",
                             headers={"Content-Type": "application/json", "X-Smart-Channel": "1"})
with urllib.request.urlopen(req, timeout=30) as r:
    print(json.loads(r.read())["message"], f"({len(data['likes'])} likes, {len(data['bans'])} bans, {len(data['history'])} history)")

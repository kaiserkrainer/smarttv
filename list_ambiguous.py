"""List categories whose language isn't obvious from the prefix, with example channel names."""
import json
import re
import sys
from collections import defaultdict
from pathlib import Path

data = Path(sys.argv[1])
cats = json.loads((data / "get_live_categories.json").read_text(encoding="utf-8"))
streams = json.loads((data / "get_live_streams.json").read_text(encoding="utf-8"))
n = defaultdict(int)
ex = defaultdict(list)
for x in streams:
    n[x["category_id"]] += 1
    if len(ex[x["category_id"]]) < 3:
        ex[x["category_id"]].append(x["name"][:38])
P = re.compile(r"^\s*([A-Za-z0-9+ ]{1,12}?)\s*[|:]")
want = {"PRIME", "PLAY+", "T2", "TV", "STC", "YP", "CRB", "MO", "KU", "VIX", "JOYN", "IS", "EN", "AU", "NZ",
        "IE", "IRL", "IRE", "CA", "AFR", "WORLD", "24/7"}
for x in cats:
    m = P.match(x["category_name"])
    p = m.group(1).strip().upper() if m else "?"
    if p in want or p == "?" or re.search(r"NZ|NEW ZEALAND|IRELAND|IRISH|AUSTRAL|ENGLISH|\bEN\b", x["category_name"], re.I):
        print(f"{x['category_name'][:45]:<45} {n[x['category_id']]:>5}  e.g. {' / '.join(ex[x['category_id']])}")

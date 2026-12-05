"""Summarise the live channel list: regions, placeholders, duplicates, guide and catch-up coverage.

Usage: py analyze_channels.py <data_dir>
"""
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

data = Path(sys.argv[1])
streams = json.loads((data / "get_live_streams.json").read_text(encoding="utf-8"))
cats = {c["category_id"]: c["category_name"] for c in
        json.loads((data / "get_live_categories.json").read_text(encoding="utf-8"))}

PREFIX = re.compile(r"^\s*([A-Za-z0-9+ ]{1,12}?)\s*[|:]")
PLACEHOLDER = re.compile(r"no event|^\W*#|^\s*-{2,}|^\s*={2,}|^\s*\*{2,}|offline|coming soon", re.I)
EVENT = re.compile(r"\bppv\b|event \d|\bevent\b|@|\bvs\.?\b| v ", re.I)
QUALITY = re.compile(
    r"\b(fhd|uhd|hd|sd|hq|lq|4k|8k|hevc|h265|h\.265|raw|50fps|60fps|1080p?|720p?|backup|bk|alt|vip|plus|"
    r"exclusive|multi|east|west|\+1)\b|[ᴴᴰᵁˢᶠ]+|\(.*?\)|\[.*?\]", re.I)


def region(s):
    m = PREFIX.match(s["name"])
    if m:
        return m.group(1).strip().upper()
    m = PREFIX.match(cats.get(s["category_id"], ""))
    return m.group(1).strip().upper() if m else "?"


def norm(name):
    n = PREFIX.sub("", name, count=1)
    n = QUALITY.sub(" ", n)
    n = re.sub(r"[^\w]+", " ", n).strip().lower()
    return n


by_region = defaultdict(list)
for s in streams:
    by_region[region(s)].append(s)

placeholders = [s for s in streams if PLACEHOLDER.search(s["name"])]
events = [s for s in streams if not PLACEHOLDER.search(s["name"]) and EVENT.search(s["name"])]
adult = [s for s in streams if str(s.get("is_adult")) == "1"]

excluded = {s["stream_id"] for s in placeholders} | {s["stream_id"] for s in events} | {s["stream_id"] for s in adult}
regular = [s for s in streams if s["stream_id"] not in excluded]

print(f"Total entries: {len(streams)}")
print(f"  placeholders / separators / 'no event' slots: {len(placeholders)}")
print(f"  one-off event / PPV / match slots: {len(events)}")
print(f"  adult-flagged: {len(adult)}")
print(f"  regular channels: {len(regular)}")
uniq = {(region(s), norm(s['name'])) for s in regular}
print(f"  regular channels after merging HD/FHD/SD/backup copies: {len(uniq)}")
with_epg = [s for s in regular if s.get("epg_channel_id")]
print(f"  regular with a guide id: {len(with_epg)} ({100 * len(with_epg) / max(1, len(regular)):.0f}%)")
arch = [s for s in regular if str(s.get("tv_archive")) == "1"]
print(f"  regular with catch-up: {len(arch)}")
d = Counter(str(s.get("tv_archive_duration")) for s in arch)
print(f"  catch-up length (days -> channels): {dict(d.most_common(8))}")
print(f"  distinct guide ids: {len({s['epg_channel_id'] for s in with_epg})}")

print("\nTop regions (regular channels | unique | with guide | catch-up):")
rows = []
for r, lst in by_region.items():
    reg = [s for s in lst if s["stream_id"] not in excluded]
    if not reg:
        continue
    u = len({norm(s["name"]) for s in reg})
    g = sum(1 for s in reg if s.get("epg_channel_id"))
    a = sum(1 for s in reg if str(s.get("tv_archive")) == "1")
    rows.append((len(reg), r, u, g, a))
for n, r, u, g, a in sorted(rows, reverse=True)[:45]:
    print(f"  {r:<10} {n:>6} | {u:>6} | {g:>6} | {a:>5}")

for r in ("UK", "LT", "US", "EN", "IE"):
    reg = [s for s in by_region.get(r, []) if s["stream_id"] not in excluded]
    cnt = Counter(cats.get(s["category_id"], "?") for s in reg)
    print(f"\n{r} categories ({len(cnt)}):", "; ".join(f"{k} ({v})" for k, v in cnt.most_common(30)))

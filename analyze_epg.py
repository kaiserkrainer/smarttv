"""Summarise the XMLTV guide and how well it covers the channel list.

Usage: py analyze_epg.py <data_dir>
"""
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

data = Path(sys.argv[1])
streams = json.loads((data / "get_live_streams.json").read_text(encoding="utf-8"))


def ts(v):
    # XMLTV: "20261204193000 +0000"
    try:
        return datetime.strptime(v.strip(), "%Y%m%d%H%M%S %z")
    except ValueError:
        return datetime.strptime(v.strip()[:14], "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)


now = datetime.now(timezone.utc)
chan_names = {}
progs = Counter()
with_desc = with_cat = with_ep = 0
first = last = None
on_now = {}
per_chan_span = defaultdict(lambda: [None, None])
categories = Counter()

for ev, el in ET.iterparse(data / "epg.xml", events=("end",)):
    if el.tag == "channel":
        dn = el.find("display-name")
        chan_names[el.get("id")] = dn.text if dn is not None else ""
        el.clear()
    elif el.tag == "programme":
        cid = el.get("channel")
        st, sp = ts(el.get("start")), ts(el.get("stop"))
        progs[cid] += 1
        first = st if first is None or st < first else first
        last = sp if last is None or sp > last else last
        span = per_chan_span[cid]
        span[0] = st if span[0] is None or st < span[0] else span[0]
        span[1] = sp if span[1] is None or sp > span[1] else span[1]
        d = el.find("desc")
        if d is not None and (d.text or "").strip():
            with_desc += 1
        cs = el.findall("category")
        if cs:
            with_cat += 1
            for c in cs:
                if c.text:
                    categories[c.text.strip()] += 1
        if el.find("episode-num") is not None:
            with_ep += 1
        if st <= now < sp:
            t = el.find("title")
            on_now[cid] = ((t.text or "").strip() if t is not None else "", (d.text or "").strip()[:90] if d is not None and d.text else "", st, sp)
        el.clear()

total = sum(progs.values())
print(f"Guide channels: {len(chan_names)}, channels with programmes: {len(progs)}, programmes: {total}")
print(f"Time range: {first} -> {last}")
print(f"Programmes with description: {100 * with_desc / total:.0f}%, with genre: {100 * with_cat / total:.0f}%, with episode number: {100 * with_ep / total:.0f}%")
spans = sorted(((s[1] - now).total_seconds() / 3600) for s in per_chan_span.values() if s[1])
if spans:
    print(f"Hours of guide ahead per channel: median {spans[len(spans) // 2]:.0f}h")
print("Top genres:", ", ".join(f"{k} ({v})" for k, v in categories.most_common(25)))

ids = {s.get("epg_channel_id") for s in streams if s.get("epg_channel_id")}
matched = ids & set(progs)
print(f"\nStream guide ids: {len(ids)}, found in guide with programmes: {len(matched)}")
print(f"Guide channels with something on right now: {len(on_now)}")
streams_now = [s for s in streams if s.get("epg_channel_id") in on_now]
print(f"Stream entries with a known current programme: {len(streams_now)}")

PREFIX = re.compile(r"^\s*([A-Za-z0-9+ ]{1,12}?)\s*[|:]")
for region in ("UK", "LT", "US"):
    print(f"\n--- On now, {region} (sample) ---")
    seen = set()
    for s in streams_now:
        m = PREFIX.match(s["name"])
        if not m or m.group(1).strip().upper() != region:
            continue
        cid = s["epg_channel_id"]
        if cid in seen:
            continue
        seen.add(cid)
        title, desc, st, sp = on_now[cid]
        print(f"  {s['name'][:38]:<38} {st:%H:%M}-{sp:%H:%M}  {title[:45]}")
        if len(seen) >= 18:
            break
    print(f"  ({len({s['epg_channel_id'] for s in streams_now if (m := PREFIX.match(s['name'])) and m.group(1).strip().upper() == region})} {region} guide channels with a current programme)")

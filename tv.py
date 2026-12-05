"""The smart channel from the command line (the tablet app does the same with buttons).

  py tv.py now [N]     list the top N picks for right now (doesn't touch the TV)
  py tv.py play        pick the best programme and play it on the TV
  py tv.py next        not this one: skip to the next pick (remembered as a skip)
  py tv.py back        go back to the previous programme
  py tv.py never       never show this programme again, then skip
  py tv.py like        remember that you like what's playing
  py tv.py stop        stop playback
  py tv.py status      what's playing
  py tv.py history     recent picks and what you did with them
  py tv.py refresh     re-download the guide (add --force to ignore the 6-hour cache)
"""
import sys

import actions
import picker
from common import db, parse_iso, to_local


def main() -> None:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    cmd = args[0] if args else "status"
    con = db()
    if cmd == "now":
        n = int(args[1]) if len(args) > 1 else 15
        picker.show(actions.picks(con, n), n)
    elif cmd in ("play", "next", "back", "never", "like", "stop"):
        fn = {"play": actions.start, "next": actions.skip, "back": actions.back, "never": actions.never,
              "like": actions.like, "stop": actions.stop}[cmd]
        if cmd == "play":
            actions.close(con, "stopped")
        print(fn(con)["message"])
    elif cmd == "status":
        s = actions.state(con)
        p = s["playing"]
        print(f"Playing '{p['title']}' on {p['channel']} ({p['local_range']})" if p else "Nothing playing.")
    elif cmd == "history":
        for r in con.execute("SELECT * FROM history ORDER BY id DESC LIMIT 25"):
            st = to_local(parse_iso(r["started"]))
            mins = ((parse_iso(r["ended"]) - parse_iso(r["started"])).total_seconds() / 60) if r["ended"] else None
            dur = f"{mins:>4.0f}m" if mins is not None else "  now"
            print(f"  {st:%a %H:%M} {dur}  {r['outcome']:<8} {r['title'][:40]:<40} {r['channel'][:30]}")
    elif cmd == "refresh":
        import refresh
        sys.argv = ["refresh.py", *sys.argv[2:]]
        refresh.main()
    else:
        print(__doc__)


if __name__ == "__main__":
    main()

"""Download account info, live categories and live streams from the Xtream Codes API.

Usage: py fetch.py <config.json> <out_dir>
"""
import json
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

UA = "Mozilla/5.0 (Linux; Android 11) ExoPlayer"


def get(url: str, timeout: int = 120) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Encoding": "identity"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def main() -> None:
    cfg = json.loads(Path(sys.argv[1]).read_text())
    out = Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    base = cfg["server"].rstrip("/") + "/player_api.php?" + urllib.parse.urlencode(
        {"username": cfg["username"], "password": cfg["password"]}
    )

    t = time.time()
    info = json.loads(get(base))
    (out / "account.json").write_bytes(json.dumps(info, indent=1).encode())
    ui, si = info.get("user_info", {}), info.get("server_info", {})
    exp = ui.get("exp_date")
    print("status:", ui.get("status"))
    print("max_connections:", ui.get("max_connections"), " active_cons:", ui.get("active_cons"))
    print("is_trial:", ui.get("is_trial"))
    if exp and str(exp).isdigit():
        print("expires:", datetime.fromtimestamp(int(exp), timezone.utc).date())
    print("allowed_output_formats:", ui.get("allowed_output_formats"))
    print("server timezone:", si.get("timezone"), " server time:", si.get("time_now"))
    print(f"account fetched in {time.time() - t:.1f}s")

    for action in ("get_live_categories", "get_live_streams"):
        t = time.time()
        raw = get(base + "&action=" + action, timeout=300)
        (out / f"{action}.json").write_bytes(raw)
        data = json.loads(raw)
        print(f"{action}: {len(data)} items, {len(raw) / 1e6:.1f} MB, {time.time() - t:.1f}s")


if __name__ == "__main__":
    main()

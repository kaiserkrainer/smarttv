"""Shared helpers: paths, config, database, time zones, name normalisation."""
import json
import os
import re
import sqlite3
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "data"
DB_PATH = Path(os.environ.get("SMART_CHANNEL_DB") or DATA / "tv.db")   # override only for testing
UA = "Mozilla/5.0 (Linux; Android 11) ExoPlayer"
WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"


def load_config() -> dict:
    return json.loads((ROOT / "config.json").read_text(encoding="utf-8"))


def load_profile() -> dict:
    return json.loads((ROOT / "profile.json").read_text(encoding="utf-8"))


def stream_url(cfg: dict, stream_id: int, ext: str = "ts") -> str:
    return f"{cfg['server'].rstrip('/')}/live/{cfg['username']}/{cfg['password']}/{stream_id}.{ext}"


# ---------- time ----------

def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def _last_sunday(year: int, month: int) -> datetime:
    d = datetime(year, month + 1, 1, tzinfo=timezone.utc) - timedelta(days=1) if month < 12 else datetime(year, 12, 31, tzinfo=timezone.utc)
    return d - timedelta(days=(d.weekday() + 1) % 7)


def vilnius_offset(dt_utc: datetime) -> timedelta:
    """Lithuania: UTC+2, or UTC+3 between the last Sunday of March and the last Sunday of October (01:00 UTC)."""
    y = dt_utc.year
    start = _last_sunday(y, 3).replace(hour=1)
    end = _last_sunday(y, 10).replace(hour=1)
    return timedelta(hours=3 if start <= dt_utc < end else 2)


def to_local(dt_utc: datetime) -> datetime:
    off = vilnius_offset(dt_utc)
    return (dt_utc + off).replace(tzinfo=timezone(off))


def local_to_utc(naive_local: datetime) -> datetime:
    guess = naive_local.replace(tzinfo=timezone.utc) - timedelta(hours=2)
    return naive_local.replace(tzinfo=timezone.utc) - vilnius_offset(guess)


def iso(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def parse_iso(s: str) -> datetime:
    return datetime.strptime(s, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)


# ---------- names ----------

PREFIX = re.compile(r"^\s*([A-Za-z0-9+ \-]{1,12}?)\s*[|:]")
QUALITY = re.compile(r"\b(fhd|uhd|hd|sd|hevc|h265|raw|4k|8k|backup|vip|60fps|50fps|europe|eu|lietuva)\b"
                     r"|[ᴴᴰᵁˢᶠᴿᴬᵂ⁶⁰ᶠᵖˢ]+|\(.*?\)|\[.*?\]", re.I)


def channel_key(name: str) -> str:
    """'UK| BBC 1 FHD' -> 'bbc 1' : used to merge HD/FHD/SD copies of the same channel."""
    n = PREFIX.sub("", name, count=1)
    return re.sub(r"[^\w]+", " ", QUALITY.sub(" ", n)).strip().lower()


def title_key(title: str) -> str:
    """Normalise a programme title for bans/likes: lower-case, drop episode/season tails and punctuation."""
    t = title.lower()
    t = re.sub(r"\(.*?\)|\[.*?\]", " ", t)
    t = re.sub(r"\b(s\d+\s*e\d+|season \d+|series \d+|episode \d+|\d+ sezonas|\d+ serija)\b.*$", " ", t)
    t = re.sub(r"[^\w]+", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def quality_rank(name: str) -> int:
    """Lower is better when choosing among copies of one channel."""
    n = name.upper()
    if "HEVC" in n or "H265" in n:
        return 3
    if re.search(r"\bFHD\b|ᶠᴴᴰ", n):
        return 0
    if re.search(r"\bHD\b|ᴴᴰ", n):
        return 1
    if re.search(r"\bSD\b", n):
        return 4
    return 2


# ---------- database ----------

SCHEMA = """
CREATE TABLE IF NOT EXISTS channels (
  stream_id INTEGER PRIMARY KEY, name TEXT, category TEXT, epg_id TEXT, bucket TEXT, lang TEXT,
  catchup_days INTEGER, chan_key TEXT, quality INTEGER, guide_key TEXT
);
CREATE INDEX IF NOT EXISTS ix_channels_guide ON channels(guide_key);
CREATE TABLE IF NOT EXISTS programmes (
  guide_key TEXT, start TEXT, stop TEXT, title TEXT, descr TEXT, genre TEXT, season TEXT, episode TEXT,
  orig_title TEXT, source TEXT, PRIMARY KEY (guide_key, start)
);
CREATE INDEX IF NOT EXISTS ix_prog_time ON programmes(start, stop);
CREATE TABLE IF NOT EXISTS history (
  id INTEGER PRIMARY KEY AUTOINCREMENT, started TEXT, ended TEXT, stream_id INTEGER, channel TEXT,
  title TEXT, title_key TEXT, genre TEXT, outcome TEXT, reason TEXT
);
CREATE TABLE IF NOT EXISTS bans (title_key TEXT PRIMARY KEY, title TEXT, created TEXT);
CREATE TABLE IF NOT EXISTS likes (title_key TEXT PRIMARY KEY, title TEXT, created TEXT);
CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE IF NOT EXISTS priorities (
  title_key TEXT, title TEXT, kind TEXT, channel TEXT, country TEXT, start TEXT, why TEXT, week_of TEXT,
  PRIMARY KEY (title_key, kind, week_of)
);
CREATE TABLE IF NOT EXISTS title_info (
  title_key TEXT PRIMARY KEY, title TEXT, kind TEXT, first_year INTEGER, genres TEXT,
  christmas INTEGER, quality INTEGER, updated TEXT
);
"""


def db() -> sqlite3.Connection:
    DATA.mkdir(exist_ok=True)
    # WAL lets the app read while the guide refresh writes; the timeout makes a button press wait for a
    # refresh to finish writing instead of failing with "database is locked".
    con = sqlite3.connect(DB_PATH, timeout=60)
    con.execute("PRAGMA journal_mode=WAL")
    con.row_factory = sqlite3.Row
    con.executescript(SCHEMA)
    return con

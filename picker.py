"""Rule-based picker: rank what's on now across your pool.

Signals: the household profile (profile.json), this week's highlights from the weekly AI scan, title details
from the AI (year, genre, movie, Christmas), and your feedback (likes, skips, bans, what you watched).

Usage: py picker.py [N]   -> prints the top N (default 15)
"""
import random
import re
import sys
from datetime import timedelta

from common import PREFIX, db, iso, load_profile, parse_iso, title_key, to_local, utcnow

KIDS_CHANNEL = re.compile(r"kids|cbeebies|cbbc|nick|cartoon|disney ?jr|junior|boomerang|baby|pbs kids|treehouse|"
                          r"kidzone|duo ?[36]|vaikams|cocomelon", re.I)
NEWS_TITLE = re.compile(r"\bnews|žinios|panorama|\bweather\b|\borai\b|\bbriefing\b|newsnight|newsday|"
                        r"\bheadlines\b|labas rytas|\bthe briefing\b|good morning (britain|america)|\btoday\b$|"
                        r"\bbreakfast\b|politics|question time|\bdienos tema\b|\bkas vyksta\b", re.I)
NEWS_CHANNEL = re.compile(r"news|cnn|msnbc|cnbc|bloomberg|euronews|al ?jazeera|gb news|talk ?tv|parliament|"
                          r"c-span|sky news|newsmax|\bcpac\b|weather", re.I)
CLASSIC_CHANNEL = re.compile(r"\bgold\b|talking pictures|antenna tv|\bmetv\b|\bcozi\b|decades|\bh&i\b|forces|retro|"
                             r"classic|rewind|that'?s tv|grit|\bstart tv\b|catchy comedy|\bdrama\b uk", re.I)
MOVIE_CHANNEL = re.compile(r"movie|cinema|film|kino|tv1000|hallmark|\bamc\b|\btcm\b|\btmc\b|\bmgm\b|lifetime movies|"
                           r"\bhbo\b|showtime|starz|cinemax|sony movies|great! movies|\bepix\b", re.I)
# Pre-1990 shows without a modern remake of the same name (remakes like Star Trek or Magnum P.I. are left to
# the AI title details, which know the year).
KNOWN_OLD = {"dad s army", "minder", "only fools and horses", "airwolf", "maude", "m a s h", "columbo",
             "the a team", "knight rider", "cheers", "the jeffersons", "all in the family", "sanford and son",
             "happy days", "bonanza", "gunsmoke", "the brady bunch", "i love lucy", "the waltons", "adam 12",
             "hart to hart", "rising damp", "porridge", "steptoe and son", "are you being served",
             "last of the summer wine", "the good life", "open all hours", "allo allo", "on the buses",
             "the professionals", "the sweeney", "bergerac", "juliet bravo", "the golden girls", "taxi",
             "three s company", "little house on the prairie", "the dukes of hazzard", "quincy m e",
             "murder she wrote", "the love boat", "alfred hitchcock presents",
             "bewitched", "i dream of jeannie", "gilligan s island", "the andy griffith show",
             "leave it to beaver", "the rockford files", "kojak", "the streets of san francisco"}
FIRST_RUN = re.compile(r"\bnew series\b|\bnew episode\b|\bseries premiere\b|\bseason premiere\b|\bpremiere\b|"
                       r"\bbrand new\b|^new:|\bnaujas sezonas\b|\bpremjera\b|\bnauja serija\b", re.I)
CHRISTMAS = re.compile(r"christmas|xmas|\bsanta\b(?! (barbara|maria|monica|clara|ana|fe|cruz|rosa|anita))|holiday movie|kalėd|grinch|\belf\b|home alone|nutcracker|"
                       r"\bnoel\b|mistletoe|snowman|jingle|scrooge|polar express|kalėdinis", re.I)
LIVE = re.compile(r"\blive\b|\btiesiogiai\b|\btiesioginė\b", re.I)
EVENT_DONE = re.compile(r"^\s*(end|ended|next)\b|\|\s*(end|ended|next)\s*\|", re.I)


def _contains(title: str, fav: str) -> bool:
    """Same show: exact match, or the title starts with the favourite ("I'm a Celebrity... Get Me Out")."""
    return bool(title and fav) and (title == fav or title.startswith(fav + " "))


def kids_time(prof: dict, now) -> bool:
    local = to_local(now)
    windows = prof.get("kids_windows", {}).get("weekend" if local.weekday() >= 5 else "weekday",
                                               [["07:00", "19:30"]])
    hm = local.strftime("%H:%M")
    return any(a <= hm < b for a, b in windows)


def in_season(prof: dict, name: str, now) -> bool:
    w = prof.get("seasons", {}).get(name)
    if not w:
        return False
    md = to_local(now).strftime("%m-%d")
    return w[0] <= md <= w[1] if w[0] <= w[1] else (md >= w[0] or md <= w[1])


MONTHS = {m: i for i, m in enumerate(["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov",
                                       "dec"], 1)}


def _event_is_today(name: str, now) -> bool:
    """Event slot names often carry a date ("(2026-12-21 00:50)", "@ Dec 4 2:50 PM", "Fri 04 Dec"). If they do,
    keep only events dated within a day of today. Undated names are kept."""
    today = now.date()
    m = re.search(r"(20\d\d)-(\d\d)-(\d\d)", name)
    if m:
        d = today.replace(year=int(m.group(1)), month=int(m.group(2)), day=int(m.group(3)))
        return abs((d - today).days) <= 1
    m = re.search(r"\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})\b", name, re.I) or \
        re.search(r"\b(\d{1,2})\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\b", name, re.I)
    if m:
        a, b = m.group(1), m.group(2)
        mon, day = (MONTHS[a[:3].lower()], int(b)) if not a.isdigit() else (MONTHS[b[:3].lower()], int(a))
        try:
            d = today.replace(month=mon, day=day)
        except ValueError:
            return False
        return abs((d - today).days) <= 1
    return True


def _team_hit(text: str, teams: dict) -> str:
    for team, aliases in teams.items():
        if any(re.search(r"\b" + re.escape(a.lower()) + r"\b", text) for a in [team, *aliases]):
            return team
    return ""


def candidates(con, exclude_titles: set[str] = frozenset(), exclude_keys: set[str] = frozenset(),
               rng: random.Random | None = None, at=None) -> list[dict]:
    """Rank what's on at `at` (default: now). For a future time only guide listings are used."""
    prof = load_profile()
    rng = rng or random.Random()
    now = at or utcnow()
    future = at is not None and at > utcnow() + timedelta(minutes=5)
    kids_ok = kids_time(prof, now)
    xmas = in_season(prof, "christmas", now)
    min_left = timedelta(minutes=prof.get("min_minutes_left", 10))
    min_year = prof.get("min_year", 0)
    avoid_news = prof.get("avoid_news", False)
    movie_min_q = prof.get("movies", {}).get("min_quality", 4)

    prio = {title_key(t): why for t, why in prof.get("priority_titles", {}).items()}
    favs = [title_key(t) for t in prof.get("favourite_titles", [])]
    kids = [title_key(t) for t in prof.get("kids_titles", [])]
    liked_genres = set(prof.get("liked_genres", []))
    likes_w = [w.lower() for w in prof.get("like_words", [])]
    dislikes_w = [w.lower() for w in prof.get("dislike_words", [])]
    sports_w = [w.lower() for w in prof.get("sports", [])]
    teams = prof.get("sports_teams", {})
    region_w = {k.upper(): v for k, v in prof.get("region_weight", {}).items()}

    bans = {r[0] for r in con.execute("SELECT title_key FROM bans")}
    liked = {r[0] for r in con.execute("SELECT title_key FROM likes")}
    rejected = {r["title_key"]: r["n"] for r in con.execute(
        "SELECT title_key, COUNT(*) n FROM history WHERE outcome='next' AND started>? GROUP BY title_key",
        (iso(now - timedelta(days=7)),))}
    watched = {r[0] for r in con.execute(
        "SELECT title_key FROM history WHERE outcome IN ('watched','like','stopped') "
        "AND (julianday(ended)-julianday(started))*1440 >= 20")}
    priorities = [dict(r) for r in con.execute(
        "SELECT title_key, title, kind, why FROM priorities WHERE week_of >= ?", (iso(now - timedelta(days=8)),))]
    info = {r["title_key"]: dict(r) for r in con.execute("SELECT * FROM title_info")}

    def score_item(*, title, descr, genre, orig, category, name, bucket, source, start, stop, extra_why=()):
        tk = title_key(title)
        otk = title_key(orig)
        text = " ".join([title, descr, genre, orig, category, name]).lower()
        ti = info.get(tk) or (info.get(otk) if otk else None) or {}
        ti_genres = set((ti.get("genres") or "").split(",")) - {""}
        team = _team_hit(text, teams)
        if team and f"team:{team.lower()}" in exclude_titles:
            return None

        # hard filters
        if bucket == "foreign_sport" and not team and not any(w in text for w in sports_w):
            return None
        if avoid_news and not team and (NEWS_TITLE.search(title) or NEWS_CHANNEL.search(name)
                                        or ti.get("kind") == "news" or "news/current affairs" in ti_genres):
            return None
        is_movie = ti.get("kind") == "movie" or (not ti and bool(MOVIE_CHANNEL.search(name + " " + category)))
        year = ti.get("first_year") or 0
        if min_year and not is_movie and year and year < min_year:
            return None
        if min_year and not is_movie and (tk in KNOWN_OLD or any(_contains(tk, o) for o in KNOWN_OLD)):
            return None

        score, why = 0.0, list(extra_why)
        m = PREFIX.match(name)
        region = m.group(1).strip().upper() if m else "?"
        score += 2 * region_w.get(region, 0.2)

        if team:
            score += 15; why.append(f"{team}!")
            if LIVE.search(text):
                score += 3; why.append("live")
        elif any(w in text for w in sports_w):
            score += 3; why.append("your sport")
        if bucket == "foreign_sport":
            score -= 3; why.append("foreign commentary")
        for p_key, p_why in prio.items():
            if _contains(tk, p_key) or (otk and _contains(otk, p_key)):
                score += 12; why.append(p_why)
                break
        for p in priorities:
            if _contains(tk, p["title_key"]) or _contains(p["title_key"], tk) or (otk and _contains(otk, p["title_key"])):
                score += {"sport": 8, "national_favourite": 5, "premiere": 4, "first_run": 4}.get(p["kind"], 3)
                why.append(f"this week: {p['why'][:60]}" if p["why"] else f"this week's {p['kind'].replace('_', ' ')}")
                break
        if any(_contains(tk, f) or _contains(otk, f) for f in favs):
            score += 6; why.append("a favourite")

        is_kids_show = any(_contains(tk, k) or _contains(otk, k) for k in kids)
        is_kids = is_kids_show or bool(KIDS_CHANNEL.search(name + " " + category)) or "kids" in ti_genres
        if is_kids_show and kids_ok:
            score += 4; why.append("kids' favourite")
        elif is_kids and not kids_ok:
            score -= 6

        if tk in liked:
            score += 5; why.append("you liked it")
        if tk in watched:
            score += 3; why.append("you watched it before")
        n_rej = rejected.get(tk, 0)
        if n_rej:
            score -= min(8, 4 * n_rej); why.append(f"skipped {n_rej}x this week")

        g_hits = sorted(liked_genres & ti_genres)
        w_hits = [w for w in likes_w if w in text]
        if g_hits:
            score += min(4.0, 2 * len(g_hits)); why.append(", ".join(g_hits[:2]))
        elif w_hits:
            score += min(4.0, 1.5 * len(w_hits)); why.append("matches: " + ", ".join(w_hits[:3]))
        if any(w in text for w in dislikes_w) or {"shopping", "religion"} & ti_genres:
            score -= 6; why.append("disliked type")
        if not ti and CLASSIC_CHANNEL.search(name):
            score -= 4          # likely old shows; the AI title details will settle it
        if FIRST_RUN.search(title + " " + descr):
            score += 2; why.append("new episode")

        is_xmas = bool(ti.get("christmas")) or bool(CHRISTMAS.search(title + " " + orig + ("" if start else " " + name)))
        if xmas and is_xmas:
            score += 5; why.append("Christmas season")
        if is_movie:
            q = ti.get("quality") or 0
            if q >= movie_min_q:
                score += 4; why.append(f"well-regarded film ({q}/5)")
            elif not (xmas and is_xmas):
                score -= 2

        if start and stop and stop > start:
            mins_in = (now - start).total_seconds() / 60
            frac = max(0.0, min(1.0, (now - start) / (stop - start)))
            if -5 <= mins_in <= 10:
                score += 2; why.append("just starting")
            elif is_movie and frac > 0.2:
                score -= 5
            elif frac > 0.5 and not team:
                score -= 2
        if source and source != "provider":
            why.append(f"guide from {source}")
        score += rng.uniform(-0.75, 0.75)
        return score, why, tk, region, team

    out = []
    show_excl = {e for e in exclude_titles if not e.startswith("team:")}

    def add(score_res, *, title, genre, descr, channel, stream_id, guide_key, start, stop, catchup_days=0):
        score, why, tk, region, team = score_res
        if not tk or guide_key in exclude_keys:
            return
        # the same show under a longer/shorter title counts too ("I'm a Celebrity... Get Me" / "... Get Me Out")
        if any(tk == e or _contains(tk, e) or _contains(e, tk) for e in (bans | show_excl)):
            return
        out.append({"score": round(score, 2), "why": why, "title": title, "title_key": tk, "genre": genre,
                    "descr": descr, "channel": channel, "stream_id": stream_id, "guide_key": guide_key,
                    "start": start, "stop": stop, "region": region, "catchup_days": catchup_days, "team": team})

    # 1. channels with a guide
    rows = con.execute(
        """SELECT p.guide_key, p.start, p.stop, p.title, p.descr, p.genre, p.orig_title, p.source,
                  c.stream_id, c.name, c.category, c.bucket, c.catchup_days
           FROM programmes p JOIN channels c ON c.guide_key = p.guide_key
           WHERE c.bucket IN ('main', 'foreign_sport') AND p.start <= ? AND p.stop > ?
           ORDER BY c.quality""",
        (iso(now + timedelta(minutes=5)), iso(now + min_left))).fetchall()
    best = {}
    for r in rows:
        best.setdefault(r["guide_key"], r)       # first row per channel = best-quality copy
    for gk, r in best.items():
        st, sp = parse_iso(r["start"]), parse_iso(r["stop"])
        res = score_item(title=r["title"], descr=r["descr"] or "", genre=r["genre"] or "", orig=r["orig_title"] or "",
                         category=r["category"], name=r["name"], bucket=r["bucket"], source=r["source"],
                         start=st, stop=sp)
        if res:
            add(res, title=r["title"], genre=r["genre"] or "", descr=r["descr"] or "", channel=r["name"],
                stream_id=r["stream_id"], guide_key=gk, start=st, stop=sp, catchup_days=r["catchup_days"])

    # 2. match/PPV slots naming one of your teams (skipping ones whose name dates them to another day)
    if teams and not future:
        for r in con.execute("SELECT stream_id, name, category, lang FROM channels WHERE bucket='event'"):
            if EVENT_DONE.search(r["name"]) or not _team_hit((r["name"] + " " + r["category"]).lower(), teams):
                continue
            if not _event_is_today(r["name"], now):
                continue
            res = score_item(title=r["name"], descr="", genre="", orig="", category=r["category"], name=r["name"],
                             bucket="event", source="", start=None, stop=None,
                             extra_why=["match stream" + ("" if r["lang"] in ("en", "lt") else ", foreign")])
            if not res:
                continue
            s, why, tk, region, team = res
            s -= (3 if r["lang"] not in ("en", "lt") else 0) + (0 if LIVE.search(r["name"]) else 6)
            add((s, why, tk, region, team), title=r["name"], genre="sport", descr="", channel=r["category"],
                stream_id=r["stream_id"], guide_key=f"ev:{r['stream_id']}", start=now, stop=now + timedelta(hours=2))

    # 3. 24/7 and no-guide channels whose name says they play something you want (a priority, a favourite,
    #    or Christmas films in season). Lower base score: we can't see what episode/film is on.
    wanted = list(prio) + favs
    loop_rows = [] if future else con.execute(
        "SELECT stream_id, name, category FROM channels WHERE bucket IN ('loop247','main_noguide')").fetchall()
    for r in loop_rows:
        nk = title_key(re.sub(r"^\s*24/7\s*", "", PREFIX.sub("", r["name"], count=1)))
        hit = next((w for w in wanted if _contains(nk, w)), None)
        is_xmas_chan = xmas and bool(CHRISTMAS.search(r["name"]))
        if not hit and not is_xmas_chan:
            continue
        res = score_item(title=r["name"], descr="", genre="", orig="", category=r["category"], name=r["name"],
                         bucket="loop", source="", start=None, stop=None, extra_why=["24/7 channel"])
        if res:
            s, why, tk, region, team = res
            add((s - 4, why, tk, region, team), title=r["name"], genre="", descr="", channel=r["category"] or r["name"],
                stream_id=r["stream_id"], guide_key=f"loop:{r['stream_id']}", start=now, stop=now + timedelta(hours=2))

    out.sort(key=lambda c: -c["score"])
    seen, uniq = set(), []
    for c in out:      # the same show on several channels, or the same team's match: keep only the best one
        k = f"team:{c['team']}" if c.get("team") else c["title_key"]
        if k in seen:
            continue
        seen.add(k)
        uniq.append(c)
    return uniq


def show(cands: list[dict], n: int) -> None:
    for i, c in enumerate(cands[:n], 1):
        st, sp = to_local(c["start"]), to_local(c["stop"])
        print(f"{i:>2}. {c['score']:>5.1f}  {st:%H:%M}-{sp:%H:%M}  {c['title'][:42]:<42}  {c['channel'][:28]:<28}  "
              f"{'; '.join(c['why'])}")


if __name__ == "__main__":
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 15
    con = db()
    cs = candidates(con)
    print(f"{len(cs)} programmes on now across your pool (Lithuanian time):")
    show(cs, n)

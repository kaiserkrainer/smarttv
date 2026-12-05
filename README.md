# Smart Channel

One TV channel that picks what to watch for you from a huge IPTV line-up. It reads the TV guide for every channel,
ranks what's on against your household's tastes, plays the best pick, and learns from what you skip, like and watch.

Built for a Formuler Z11 Pro MAX (Android 11 TV box) with an Xtream Codes IPTV subscription.

## What's here

| Folder / file | What it is |
|---|---|
| `android/app` | **The app that runs on the TV box.** Plays the picks full screen (Google Media3), shows a banner with what's on, why it was picked and what's next, handles the remote, refreshes the guide, looks up show details and artwork, runs the optional AI jobs, and serves the tablet/phone app. |
| `android/remote` | **The phone app**: a tiny Android app that finds the box on the home Wi-Fi and shows its app full screen. |
| `windows` | **The Windows app** (`Smart Channel.exe`) for a Windows tablet or PC: finds the box on the home Wi-Fi by itself, remembers it, and opens the tablet app in its own window. |
| `web/index.html` | **The tablet/phone app**: now playing, up next, skip order, highlights, volume, subtitles, your preferences and settings. Served by the box at `http://<box-ip>:8765/`. |
| `*.py` | The first prototype, which ran on a PC and drove the box over adb/VLC. Kept for reference and testing; the box app replaces it. |
| `config.example.json` | IPTV login template → copy to `config.json`. |
| `profile.example.json` | Household taste profile template → copy to `profile.json`. |

## Looks

Three looks, chosen under **Settings → Look** in the app: **Black & gold** (the default), **White & gold**, or the
original **Retro 80s**. The choice is kept on the box, so the TV, the tablet/phone page, the phone app and the Windows app
all change together.

The logo is a TV with a two-pronged aerial and an "on air" signal on its screen, drawn from one shape on a 100-unit grid
in three places: `windows/SmartChannel.cs` (which also makes every icon: the Windows icon, the page's favicon, and the
Android launcher icon and TV banner via `--make-android-art icon.png banner.png`), `android/app/.../Look.kt` (the TV
banner) and an SVG in `web/index.html`.

## How it picks

Every programme on now gets a score. Hard rules first (never-again bans, no repeats within 3 hours, optional news filter,
no TV shows made before a chosen year, channels whose guide you've flagged as wrong), then points: a sport or team you follow,
priority titles, this week's AI-found highlights, favourites, likes, liked genres, Christmas titles in season,
well-regarded films, region weights, "just starting" and "new episode" bonuses; minus points for skips, kids' shows outside
kids' hours, and so on. Skipping within 15 minutes counts as a skip; watching longer counts as watched.

**Learning from watching:** every play is also a vote about the kind of show it was (genres, film or series, sport,
Christmas) at that time of the week (weekday or weekend; morning, afternoon, evening, late evening, night). Watching a
while, choosing something by hand or liking it counts for; skipping or "never" counts against (a skip within 10 seconds
counts less). Votes fade over about three weeks. Each kind of show is compared with how often anything is kept at that
time, with thin evidence held back, and the result moves a pick by at most ±3 points: it sorts the ordinary picks but
never outweighs your own rules. A pick it boosts says why ("you often watch comedy on weekend late evenings"), and the
app's **Learned from watching** list shows what it has picked up so far.

**Your preferences** can be edited from the app: the "Your preferences" panel on a tablet, or the top of **Settings** on a
phone. Add or remove top-priority shows, sports you follow (a sport or a team: "snooker", "darts", "Arsenal"), favourite shows, things you like or don't, and kids'
shows. Changes are saved on the box and the picks update within a second or two.

The ranked list is kept ready in the background (re-ranked every 30 s and after every change), so Next / Back / taps
switch straight away; the player starts as soon as ~0.4 s of video is buffered.

**Guide sources:** the provider's XMLTV guide, plus [tv3.lt](https://www.tv3.lt/programos) for Lithuanian channels. Guides
that clearly belong to another channel (a free-streaming channel's guide on a normal channel, an East Coast guide on a West
Coast feed) are ignored.

**Show details and artwork:** [TVmaze](https://www.tvmaze.com/api) for TV shows (no key) and
[TMDB](https://www.themoviedb.org/) for films and anything TVmaze doesn't know (your key). Programmes of 85 minutes or more
are looked up as films first.

**Optional AI** (your Anthropic API key): a weekly scan of TV magazines for premieres, national favourites and what's on
for your sports; details for titles nobody else knows; schedules for Lithuanian channels with no guide.

## On the TV

| Button | What it does |
|---|---|
| CH+ / CH− | next pick / back to the previous one |
| OK or Info | show the banner (with what plays next and what CH+ would switch to); press again for the full episode details and the next three of each |
| Red | never show this again (while the banner is expanded: this channel's guide is wrong) |
| Green | like |
| Yellow or ▶ | the skip-order list (▲▼ choose, OK watch) |
| Blue | stop and go back to the IPTV app |
| Subtitles / CC (if the remote has one) | subtitles on or off |

**Soundtracks:** where a channel carries more than one, the player picks English (Lithuanian on Lithuanian channels). It
notes which soundtracks each channel has, and a foreign sports channel heard carrying English commentary is no longer
marked down as "foreign commentary".

**Subtitles** can also be switched with the **CC** button next to the volume in the app. The setting is remembered, but
it only shows anything on channels that actually send subtitles or closed captions (many UK channels do; plenty of IPTV
feeds don't). When it's on, subtitles appear as soon as you land on a channel that has them.

## Setting up

1. Copy `config.example.json` → `config.json` and `profile.example.json` → `profile.json`, fill them in, and copy both
   into `android/app/src/main/assets/`.
2. Build both apps (Android SDK with platform 35, JDK 17–21):
   ```
   cd android
   gradle assembleDebug
   ```
   On Windows, if the build fails with "Invalid file path", pass `-PbuildRoot=C:\short\folder` to keep build output on
   a short path.
3. Install the box app with `adb install -r app-debug.apk`, then open **Smart Channel** from the box's home screen.
4. To offer the phone app for download from the box:
   ```
   adb push remote-debug.apk /data/local/tmp/remote.apk
   adb shell run-as tv.smartchannel cp /data/local/tmp/remote.apk files/remote.apk
   ```
   Then on an Android phone on the same Wi-Fi, open `http://<box-ip>:8765/remote.apk` and install it.
5. On a Windows tablet or PC, build the Windows app (uses the C# compiler that comes with Windows, nothing to install):
   ```
   powershell -ExecutionPolicy Bypass -File windows\build.ps1
   ```
   then run `windows\dist\Smart Channel Setup.exe` and press **Install**. It installs for the current Windows user (no
   admin rights), adds Desktop and Start menu shortcuts, and appears in Settings → Apps for removal. (`Smart Channel.exe`
   next to it is the app on its own, if you'd rather just copy one file.) It needs Microsoft Edge, which Windows already
   has. If it can't find the box it asks for the address.

   Note: the TV box's APK has your `config.json` (IPTV login) and `profile.json` built in, so never share that file. The
   phone app and the Windows app contain nothing personal.
6. Or open `http://<box-ip>:8765/` in any browser on a tablet or PC. In **Settings** you can add:
   - a **TMDB** key (film posters and ratings): https://www.themoviedb.org/settings/api
   - an **Anthropic API** key and pick the model (Claude Opus 5.5, Sonnet 5.5 or Haiku 5.5):
     https://platform.claude.com/settings/keys

Keys are stored only on the box.

---

This product uses the TMDB API but is not endorsed or certified by TMDB. TV show data from TVmaze.

# Smart Channel

One TV channel that picks what to watch for you from a huge IPTV line-up. It reads the TV guide for every channel,
ranks what's on against your household's tastes, plays the best pick, and learns from what you skip, like and watch.

Built for a Formuler Z11 Pro MAX (Android 11 TV box) with an Xtream Codes IPTV subscription, and now also as a product
edition for any Android TV box (Fire TV Sticks, Google TV and Android TV devices) and as **Smart Channel Player** for
Windows, Mac, Linux and the Steam Deck (see below).

## What's here

| Folder / file | What it is |
|---|---|
| `android/app` | **The app that runs on the TV box**, in two editions: `home` (one household's own box, with its login and tastes built in) and `product` (for anyone: set up from a phone on first start). Plays the picks full screen (Google Media3), shows a banner with what's on, why it was picked and what's next, handles the remote, refreshes the guide, looks up show details and artwork, runs the optional AI jobs, and serves the tablet/phone app. |
| `android/desktop` | **Smart Channel Player**, the computer version: the same engine as the box (it compiles the box app's code with small stand-ins for the Android parts), playing in a browser window of its own. Windows, Mac, Linux, Steam Deck. |
| `android/remote` | **The phone app**: a tiny Android app that finds the box on the home Wi-Fi and shows its app full screen. |
| `windows` | **The Windows remote** (`Smart Channel.exe`) for a Windows tablet or PC: finds the box on the home Wi-Fi by itself, remembers it, and opens the tablet app in its own window. Also the Windows installers, for it and for Smart Channel Player. |
| `web/index.html` | **The tablet/phone app**: now playing, up next, skip order, highlights, volume, subtitles, your preferences and settings. Served by the box at `http://<box-ip>:8765/`. |
| `remote-buttons` | **RemoteButtons**, a stand-alone drop-in for other Android TV apps: hears the remote buttons a box keeps for itself (through an accessibility service), with notes on how to find what a button sends. |
| `*.py` | The first prototype, which ran on a PC and drove the box over adb/VLC. Kept for reference and testing; the box app replaces it. |
| `config.example.json` | IPTV login template → copy to `config.json`. |
| `profile.example.json` | Household taste profile template → copy to `profile.json`. |

## Looks

Four looks, chosen under **Settings → Look** in the app: **Black & gold** (the default), **White & gold**, the
original **Retro 80s**, or **Freakshake**: pearlescent pinks that shimmer, clouds, whipped-cream drips, sprinkles, glitter,
bubblegum sticker lettering, a candy-cane progress bar and emoji everywhere. Deliberately far too much. (Its TV pieces are
drawn in `android/app/.../Candy.kt`.) The choice is kept on the box, so the TV, the tablet/phone page, the phone app and the Windows app
all change together (and Smart Channel Player follows its own setting the same way).

The logo is a TV with a two-pronged aerial and an "on air" signal on its screen, drawn from one shape on a 100-unit grid
in three places: `windows/SmartChannel.cs` (which also makes every icon: the Windows icon, the page's favicon, and the
Android launcher icon and TV banner via `--make-android-art icon.png banner.png`), `android/app/.../Look.kt` (the TV
banner) and an SVG in `web/index.html`.

## Two editions

| | `home` | `product` |
|---|---|---|
| App id | `tv.smartchannel` | `tv.smartchannel.player` (both can sit on one box) |
| Android | 11+ | 8+ (older Fire TV Sticks run Fire OS 7, i.e. Android 9) |
| TV service | `config.json` built in (`android/app/src/home/assets/`, never committed) | entered on first start |
| Tastes | `profile.json` built in | asked on first start, then learned |
| Time zone | Europe/Vilnius | the box's own setting |
| Lithuanian guide from tv3.lt | yes | no |

**First start (product):** the TV shows a welcome screen with an address and a QR code. On a phone or computer on the same
Wi-Fi, the setup page asks for:
1. the TV service: an IPTV login (server, username, password) or a playlist link (M3U) with its guide link (XMLTV, plain
   or gzipped; many playlists name their guide in the header). A provider's `get.php?username=...` playlist link is used as
   the login it really is. **Check** tries it before anything is saved.
2. the countries the household watches, most important first. Their channels count as "home"; channels from elsewhere
   are only used for sport. Country prefixes are matched loosely ("UK" also covers "GB" and "EN", "IE" covers "IR").
   A playlist without prefixes counts as all home.
3. tastes: genres, favourite shows, sports and teams, skip the news, children at home, hide old series.

Then it loads the channels and the TV starts playing by itself. **Settings → TV service → Change** fixes a typo later.
Everything entered stays on the box. Smart Channel is a player only: it doesn't include, sell or point to any channels.

If port 8765 is taken (another app, or the home edition on the same box) the box uses the next free one (8766...), and the
welcome screen shows the right address.

## How it picks

Every programme on now gets a score. Hard rules first (never-again bans, no repeats within 3 hours, optional news filter,
no TV shows made before a chosen year, a channel just reported as showing the wrong thing until that programme ends), then points: a sport or team you follow,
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

**Wrong show?** If a channel isn't showing what its guide says, "Wrong show?" (on the TV's expanded banner, or in the
app's Settings) notes it in the **wrong-show log**: the channel, its guide ID, what the guide said and when. That channel is
skipped until the programme ends and the next pick plays; nothing is blocked for good, and it doesn't count against the
show. The log is listed in Settings (✕ removes a report made by mistake) and served at `/api/wrong`. A guide fix points a
channel at another guide from the provider, or at none (`POST /api/guide_fix` with `chan_key` and `epg_id`); fixes are
kept on the box through guide refreshes, so they need no app update.

**Show details and artwork:** [TVmaze](https://www.tvmaze.com/api) for TV shows (no key) and
[TMDB](https://www.themoviedb.org/) for films and anything TVmaze doesn't know (your key). Programmes of 85 minutes or more
are looked up as films first.

**Optional AI** (your Anthropic API key): a weekly scan of TV magazines for premieres, national favourites and what's on
for your sports; details for titles nobody else knows. (Filling in schedules for Lithuanian channels with no guide by
web research is switched off: it rarely found anything and was most of the API bill.)

## On the TV

| Button | What it does |
|---|---|
| CH+ / CH− (or ⏩ / ⏪) | next pick / back to the previous one |
| ▲ / ▼ | show the banner, like OK (if it's already up, nothing changes) |
| OK | show the banner: up next and the reasons for this pick, then what CH+ and CH− would switch to; press again for the expanded view (below) |
| Info | **Coming up**, from the left: the 7 best programmes starting in the next three hours, in time order. OK books one: at its start time the TV switches to it, whatever is on then ("✓ Booked"); OK again un-books it. ▶, Info or Back closes it. Several can be booked; one within five minutes of another replaces it |
| ▶, Yellow or Guide | the skip-order list (▲▼ choose, OK watch, ◀ or Back close); the banner closes first, so the list never opens behind it |
| ☰ (menu) | your history: the last shows watched (newest first, up to 15, over two days, leaving out moments spent flicking past). Ones still on say so (OK goes straight back); ones that have ended say when they're next on. It opens in the same panel as the skip-order list, so one replaces the other |
| ★ Favourite (Formuler IR remote) | who's watching: the profiles (▲▼ choose, OK switch); see Profiles below |
| The three programmable buttons (Formuler IR remote) | subtitles on or off / the next look / Santa mode (see below). The box keeps these for itself, so the app hears them through an accessibility service, **Smart Channel buttons**, switched on once in the box's Accessibility settings; the Guide button comes through the same way |
| In the expanded view | **On now** above **Up next**, each in full: artwork, title, channel and times, reasons and description. ▲ ▼ choose one of them (or the buttons below: Like, Never again, Wrong show?, Stop); the chosen one is highlighted with ◀ ▶ arrows beside it. ◀ ▶ browse what else is on now, or the other choices for next, without changing anything; OK watches the one shown under On now, or locks in the one shown under Up next ("✓ Locked in": it plays when this ends). Moving off a half while browsing puts it back. A line at the bottom says what the keys do. Back closes |
| Red | never show this again (while the banner is expanded: wrong show, see below) |
| Green | like |
| Blue | stop and go back to the IPTV app |
| Subtitles / CC (if the remote has one) | subtitles on or off |

The banner sits low, about 1 cm above the bottom of the screen, inside the bottom 40%, with wider gaps at the sides; the
expanded view has the same small gap above and below, and trims long descriptions to fit (up next's first). The list has
that same small gap above, below and to the right (Coming up: to the left), and a clock in its top corner. The list and the history show
as many rows as fit in the current look (measured, so the bigger Freakshake fonts get fewer), scroll with the choice
past that with a "▼ 4 more" line, and shrink a long title a little to keep it on one line. Remote buttons the app doesn't
use are noted in the log (`/api/log`), to help map unusual remotes. Holding a key only repeats in the list. The key hints on the banner follow the remote: CH+/CH− and the colour dots on remotes that have them, ⏩/⏪ and ☰
otherwise; if they'd be too wide for one line they're drawn a little smaller. The tablet app's Up next marks booked shows. If there's nothing else worth switching to, Next stays on the current programme.

**Soundtracks:** where a channel carries more than one, the player picks English (Lithuanian on Lithuanian channels). It
notes which soundtracks each channel has, and a foreign sports channel heard carrying English commentary is no longer
marked down as "foreign commentary".

**Subtitles** can also be switched with the **CC** button next to the volume in the app. The setting is remembered, but
it only shows anything on channels that actually send subtitles or closed captions. The player always looks for the
closed captions North American channels carry inside the picture (IPTV streams almost never announce them), and reads
DVB subtitles; teletext subtitles (some UK and European channels) it can't read. When it's on, subtitles appear as soon
as you land on a channel that has them.

**When a programme ends:** the next pick is normally one starting as it ends, and the switch happens at that start time,
within a few seconds, so it's seen from the beginning. A show may be left up to 2 minutes before its listed end for that
(its last minutes are credits); a film is never cut before its end. Live sport, and anything with no new programme
starting as it ends, runs on past its guide end (20 minutes for sport, 8 for films, 3 otherwise), since broadcasts often
run late; if the best pick then starts within a few minutes it waits for that. "Up next" shows when the switch will be.

**Profiles:** each person can have their own profile, with their own preferences, likes, bans, history and what's been
learned from their watching, so one person's skips don't change the picks for anyone else. "Everyone" is the household
profile the app always had (it keeps all the earlier history), and a **Kids** profile comes ready to use. A kids profile
only ever gets children's programmes: kids' channels, programmes described as for children or families, family films and
the kids' favourite shows, and never news, sport, horror, thrillers, crime, grown-up cartoons or adult channels. Switch
with the ★ button on the TV or the profile button at the top of the tablet app; switching changes what's on straight
away. Add, rename or remove profiles, or make one a kids profile, in the tablet app's Settings. There's no lock: anyone
can switch. Countries, the guide and the weekly AI scan are shared by everyone.

**Santa mode** (the third programmable button, or Santa in the tablet app's remote): switches to the Freakshake look, puts
cartoon Santa hats on faces (Android's own face finder; a hat appears once a face is confirmed, follows it, tilts with the
head, and goes at a change of shot), and lets snow fall and settle into drifts along the bottom. Now and then something
pops up: Santa's sleigh with bells, a peeking reindeer / Santa / snowman, angels with a fanfare, a gingerbread man,
presents, a forest of Christmas trees, golden bells ringing, a frame of fairy lights, holly drifting down. Everything is
drawn and the sounds are made in code; nothing is downloaded.

## On a computer: Smart Channel Player

The smart channel itself on a Windows PC, Mac, Linux computer or Steam Deck, with the same picks, learning, banner,
list and settings as the TV box, and the same phone/tablet app as its remote (at `http://<computer-ip>:8765/`). It is
always the product edition: nothing personal inside, set up on first start right in its window.

**Installing**
- **Windows:** run `Smart Channel Player Setup.exe` and press **Install** (for the current user, no admin rights). It adds
  Desktop and Start menu shortcuts and an entry in Settings → Apps; removing it there asks whether to delete your TV service
  details and history too.
- **Mac:** unzip `Smart Channel Player (Mac).zip` and drag the app to Applications. It isn't signed by Apple, so the first
  time, right-click it and choose **Open**.
- **Linux and Steam Deck:** unpack `Smart Channel Player (Linux).tar.gz` and run `Smart Channel Player/bin/Smart Channel Player`.
  On the Steam Deck, in Desktop Mode, add that file to Steam with **Add a Non-Steam Game**; it then opens full screen in
  Game Mode and works with the controller.

Each download has its own Java inside; nothing else to install. It plays in Microsoft Edge, Google Chrome, Chromium or
Brave (found by itself, also as a Flatpak on the Steam Deck), in an "app" window of its own with no tabs or address bar;
Edge comes first on Windows as it plays the most sound and video formats. Closing the window quits the app.

| Key | Controller | What it does |
|---|---|---|
| Page Up / Page Down (or N / B) | RB / LB | next pick / back to the previous one |
| ▲ ▼ | D-pad, left stick | show the banner (in the list: choose) |
| Enter | A | banner, then the expanded view; presses a button there |
| ▶ / L | Y | the skip-order list (◀ closes it) |
| Esc / Backspace | B | close what's open; with nothing open, stop (then Esc again quits) |
| Space | X | pause / play |
| + / − / M | RT / LT | volume up / down, mute |
| S | View | subtitles on or off |
| F, or double-click | | full screen |
| O, or the gear (top right) | Menu | settings, preferences and what it has learned |

The mouse works too: click for the banner, click the banner to expand it, click a list entry to watch it.

**Good to know**
- Most IPTV services allow **one stream at a time**: if the TV box and the computer use the same login, whichever starts
  last wins. Smart Channel Player keeps to one connection itself and lets go of the old stream the moment it switches.
- Browsers can't play every format a TV box can: channels using HEVC video or AC-3 (Dolby) sound may not play, mainly in
  Chrome; Edge on Windows manages more. A channel that won't start counts as failed and the next pick plays, as on the box.
- Settings, the guide and history live in `%LOCALAPPDATA%\Smart Channel Player` (Windows),
  `~/Library/Application Support/Smart Channel Player` (Mac) or `~/.local/share/smart-channel-player` (Linux).
  Options: `--fullscreen`, `--data <folder>`, `--no-window` (only the engine, for the phone/tablet app), `--stay` (keep
  running after the window closes).

**How it works:** the app runs the box's engine and web server on the computer. The player page (`/player`, this
computer only) shows the video with [mpegts.js](https://github.com/xqq/mpegts.js) for plain streams and
[hls.js](https://github.com/video-dev/hls.js) for playlists (both Apache 2.0, bundled), fetched through the app, which
also lets the page show the same banner, list and keys as the TV.

## Setting up

1. For the home edition: copy `config.example.json` → `config.json` and `profile.example.json` → `profile.json`, fill
   them in, and put both in `android/app/src/home/assets/`. (The product edition needs neither.)
2. Build (Android SDK with platform 35, JDK 17–21):
   ```
   cd android
   gradle :app:assembleHomeDebug :app:assembleProductDebug :remote:assembleDebug
   ```
   This makes `app-home-debug.apk`, `app-product-debug.apk` and the phone app `remote-debug.apk`. On Windows, if the build
   fails with "Invalid file path", pass `-PbuildRoot=C:\short\folder` to keep build output on a short path.
3. Install the box app with `adb install -r app-home-debug.apk` (or `app-product-debug.apk`; on a Fire TV Stick, turn on
   Developer options → ADB debugging, or sideload the file with the Downloader app), then open **Smart Channel** from the
   home screen.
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

   Note: the home edition's APK has your `config.json` (IPTV login) and `profile.json` built in, so never share that file.
   The product edition, the phone app, the Windows app and Smart Channel Player contain nothing personal.
6. Smart Channel Player (needs JDK 17+ with `jpackage`, such as Java 21; Android Studio's own Java will do):
   ```
   gradle -p android :desktop:packageApp
   ```
   makes `android/desktop/build/package/Smart Channel Player` (a `.app` on a Mac), a ready-to-run app with its own Java.
   Each system's package must be made on that system. On Windows, then pack it into the installer with
   `powershell -ExecutionPolicy Bypass -File windows\build-player.ps1`. Or let GitHub build all three: **Actions → Smart
   Channel Player → Run workflow** (it only runs when started by hand); the downloads appear on the run's page.
   `gradle -p android :desktop:installDist` gives a quicker build to try (it uses the Java already on the computer).
7. Or open `http://<box-ip>:8765/` in any browser on a tablet or PC. In **Settings** you can add:
   - a **TMDB** key (film posters and ratings): https://www.themoviedb.org/settings/api
   - an **Anthropic API** key and pick the model (Claude Opus 5.5, Sonnet 5.5 or Haiku 5.5):
     https://platform.claude.com/settings/keys

Keys are stored only on the box (or the computer running Smart Channel Player).

---

This product uses the TMDB API but is not endorsed or certified by TMDB. TV show data from TVmaze.

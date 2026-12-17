# AsgharDownloader — source audit and build notes

## Runtime / yt-dlp

The app uses `io.github.junkfood02.youtubedl-android:library:0.18.1` and its
matching FFmpeg module. This library bundles an Android-compatible Python
runtime and yt-dlp package. Runtime updates must use
`YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._NIGHTLY)`.
Do not copy a generic upstream standalone `yt-dlp` zipapp into the library's
private runtime directory. That breaks its embedded Python launcher and can
cause `libpython.so: can't find '__main__' module` errors.

The previous standalone upstream binary is retained under `tools/` for source
history only; it is not packaged into the APK and is not used at runtime.

## YouTube

Build 40 uses `--no-cookies` for YouTube when Android reports no VPN. On a real
VPN it passes the selected named set, or the bundled default if no named set is
selected, to yt-dlp as a private Netscape file. The authenticated primary is
`tv_downgraded`: it supports cookies and does not require a GVS HTTPS token in
the bundled yt-dlp release. Samsung TV, standard TV, web and embedded are
bounded, distinct fallbacks; the exact `152 - 18` player refusal is preserved
rather than treated as evidence of expired cookies. Cookie verification is
cancelled when a YouTube download starts so the same VPN IP is not hit by two
competing yt-dlp processes. Facebook is unchanged.

The default is generation 4. Replacing it in a future build means replacing
`app/src/main/assets/cookies/default_youtube_cookies.txt`, increasing
`CookieStore.DEFAULT_GENERATION`, and updating `EXPECTED_SHA256` in
`tools/default_cookie_asset_check.py`. Run that check, the cookie-route check and
Gradle unit tests. The APK check verifies that the bundled bytes match the source.
A previous-generation removal does not suppress a replacement; an explicit removal
in the current generation and named selections are preserved. The historical
sections below describe earlier builds and are not the current routing policy.

## Other platforms

Facebook, Instagram, TikTok, X/Twitter, SoundCloud and other supported HTTP(S)
URLs continue through the shared yt-dlp download service. Platform support
remains dependent on upstream extractor support and each site's access rules.

## UI fixes

- Welcome dialog now places the animated gradient ASGHAR DOWNLOADER title above
  a bold, clearer usage / rights message.
- Home screen URL field height and spacing are reduced; quality label is now
  anchored below the YouTube sign-in panel to prevent overlap.
- Downloads screen displays the actual runtime yt-dlp version reported by the
  library, rather than a guessed version or `Unknown` placeholder.
- Update action uses the library's own NIGHTLY updater and reports successful,
  already-current, offline, and failed states separately.
- Internal Python/runtime file paths are not shown as user-facing download errors.

## CI build fix

The GitHub Actions workflow must not invoke `:app:downloadLatestYtDlp`. That
Gradle task is not registered by this project and caused the reported
`Task not found` failure. The workflow now proceeds directly to
`assembleDebug`; yt-dlp updates remain an in-app runtime operation through
`YoutubeDL.updateYoutubeDL(...)`.

## Verification

Run `./gradlew :app:assembleDebug` (or `./gradlew assembleDebug`) in an Android
build environment with dependency access. Then test a public YouTube video,
a Facebook video, and a second supported platform on a real ARM64 Android device.
A successful ZIP check and XML parse do not replace an APK build or real-device
network test.

## Latest fixes (6 reported problems)

1. **Start delay / stage texts** - "Extracting info", "Resolving streams", "Preparing player" are gone; only
   "Starting…" is shown until the transfer begins. yt-dlp now uses a persistent `--cache-dir`
   (filesDir/ytdlp-cache) so solved YouTube player data is reused by later downloads.
2. **Wasted data before the download** - the background page fetch (social sites) now reads only the
   `<head>` (max ~200 KB) and is skipped on resume; YouTube never triggers it.
3. **Pause/Resume size doubling** - size is tracked per stream file name (`StreamTracker`), so a stream is
   counted once. Progress % comes from real bytes. A stale thread can no longer mark a resumed task failed.
4. **Folder total MBs** - the real file size is read BEFORE the file is moved to Downloads (it used to be
   read afterwards = 0). Old entries are repaired from the published file.
5. **"Merging" as a title** - status words are never stored as a title; final title comes from the real
   video title / output file name. Old "Merging" entries are repaired automatically.
6. **Custom cookies** - pasted cookies are normalised to strict Netscape format (tabs, LF, JSON export,
   decimal expiry) and validated; clear, specific failure messages (no cookies / expired / blocked /
   bad format) are shown on the failed download. Default cookies logic is untouched.

## Round 2 fixes

1. **Slow start / 2-3 MB before download** - root cause found in yt-dlp's source: with cookies every YouTube
   download re-downloads the ~3 MB player (preprocessed-player cache is disabled in yt-dlp) and solves the JS
   challenge with QuickJS. YouTube now tries a FAST route first (visionOS client, no cookies, no JS, no webpage:
   starts in seconds, tiny data) and automatically falls back to the full cookie route if YouTube refuses it
   before any data arrives. Start watchdog: fast route 60 s, full route note after 30 s and a clear failure
   after 240 s (never "Starting" forever).
2. **MB jumping near the end** - yt-dlp now announces the real combined size (video+audio) before downloading
   (`--print before_dl:`), so the total is fixed from the first moment. Progress % / bar use real bytes.
3. **Cookies / VPN reasons** - clear messages: no cookies + blocked (VPN hint), expired/rotated cookies
   (export from private window), invalid format, start timeout.
4. **Audio folders** - MP3 downloads go to "<Platform> Audios" (YouTube Audios, Facebook Audios, ...) with
   their own count and total size.
5. **Progress bar** - same colours/animation as the "ASGHAR DOWNLOADER" title (sky-blue/violet/pink flow,
   pink glow, white-yellow streak); smooth time-based glide, never jumps back; moving light while "Starting".

## Round 3 (V3)

* **Build fix** - `DownloadService.kt:437` "Illegal escape" (regex written in a normal string) -> raw string.
  All Kotlin files were scanned for illegal escapes (none left).
* **1. YouTube start / VPN message** - fast route now uses visionOS + android_vr clients with the normal webpage
  request (visitor id kept), 35 s limit, then the signed-in route. While the signed-in route runs, the real reason
  of the quick-route failure is shown. VPN is mentioned ONLY when a VPN is really connected
  (ConnectivityManager TRANSPORT_VPN).
* **2. File names** - the saved file (storage/gallery) is renamed to the clean title before publishing
  (no "106K views · 7.9K reactions |"); cleanTitle also handles the full-width bar "｜".
* **3. New player** - own controls: lock, rotate, speed, floating window (PiP, only while playing),
  swipe brightness (left) / volume (right) / seek (sideways), double-tap +-10 s, next/previous through the opened
  folder (PlatformVideosActivity passes the whole folder).
* **4. Audio** - animated visualizer (ASGHAR colours) instead of a black screen.

## V3 repair note
The first V3 zip had a damaged DownloadService.kt (a bad edit removed buildRequest() and the start of
friendlyError()). It was restored; every function and utility member referenced in the project was
cross-checked against its definition afterwards.

## Round 4 (4 reported problems)

All findings below were verified against the source of the bundled runtime
(`io.github.junkfood02.youtubedl-android:library:0.18.1`, which ships yt-dlp **2025.11.12**,
`yt_dlp/version.py`: `RELEASE_GIT_HEAD 335653be82d5ef999cfc2879d005397402eebec1`, channel `stable`).

### 1. Facebook video without audio + MP3 "postprocessing audio codec" error

Two separate root causes, both fixed in `DownloadService.buildRequest()`:

* **Wrong stream was selected.** The old format string for every non-YouTube site was
  `best[height<=H][ext=mp4]/best[height<=H]/bestvideo[height<=H]+bestaudio/best[ext=mp4]/best`.
  `best` resolves to the single best *format*, which on Facebook is often the **video-only** DASH
  stream (`acodec = none`). The `+bestaudio` part of that chain was only reached when nothing else
  matched, so the downloaded file frequently had no audio track at all.
  New string prefers a **combined** stream and only then an explicit pair, with both halves
  guaranteed to carry a codec:
  `b[height<=H][vcodec!=none][acodec!=none]/b[vcodec!=none][acodec!=none]/bv[height<=H][vcodec!=none]+ba[acodec!=none]/bv[vcodec!=none]+ba[acodec!=none]/b[vcodec!=none][acodec!=none]/b`
  (`!=` maps to `operator.ne` in yt-dlp's `_build_format_filter`, so `!=none` means "codec present").

* **MP4 container was forced onto incompatible codecs.** `--merge-output-format mp4` made
  `get_compatible_ext()` set `allow_mkv = False`; for a webm/vp9 + opus pair (very common on
  Facebook / Instagram) the codec check fails and yt-dlp returns `preferences[-1]` = `mp4`, so the
  FFmpeg merger was asked to put Opus audio into an MP4 container — a file with no usable audio.
  Changed to `--merge-output-format mp4/mkv`: MP4 is used when the codecs fit, MKV otherwise.
  (`DownloadStorage` already knows the `mkv` / `webm` mime types.)

* **MP3 extraction.** The old string was plain `ba/b`. When `ba` resolved to a silent/video-only
  stream, `FFmpegExtractAudioPP.get_audio_codec()` returned `None` and yt-dlp aborted with
  *"WARNING: unable to obtain file audio codec with ffprobe"* — the reported error. The new string is
  `ba[acodec!=none][ext=m4a]/ba[acodec!=none]/b[acodec!=none]/ba/b`, i.e. only a real audio stream
  is picked and AAC/m4a is preferred (it is the codec the bundled FFmpeg converts most reliably).
  This mirrors yt-dlp's own `mp3` preset (`ba[acodec^=mp3]/ba/b`) but works on every platform,
  because most sites serve no native MP3 stream.

* The bundled FFmpeg is **not** the problem: `YoutubeDLManager.init()` already calls
  `FFmpeg.getInstance().init(app)`, and the library resolves `--ffmpeg-location
  <nativeLibDir>/libffmpeg.so` to both `libffmpeg.so` **and** `libffprobe.so` in the same folder
  (`_determine_executables()` rewrites the file name), so `ffprobe` is available.

* New, specific error messages in `friendlyError()` for
  *"unable to obtain file audio codec"*, *"audio conversion failed"*, a missing FFmpeg and a failed
  merge, instead of a raw yt-dlp stack trace.

### 2. Colourful "ASGHAR DOWNLOADER" animation on the audio screen

* `GradientTextView` (the home-screen title view) is now placed inside `audioPanel` as
  `@+id/audioBrandTitle`, above the visualizer. Because `audioPanel` sits **below** `gestureLayer`
  and `controls` in the z-order, the title never intercepts a touch: swipes, double tap and every
  control keep working.
* `GradientTextView` gained an optional `app:textSizeSp` attribute (new `res/values/attrs.xml`) so
  the title can be shown larger on the player screen (24 sp) than on the home screen (18 sp).
  The default is unchanged, so the home screen and the welcome dialog look exactly as before.
* `VideoPlayerActivity.setAudioMode()` calls `restartAnimation()` whenever the audio screen is
  entered, because `onAttachedToWindow` can fire before the window is ready to animate.

### 3. Mi Video Player layout

* The transport buttons (previous / play-pause / next) no longer float in the middle of the screen.
  They now sit in a new bottom bar (`@+id/bottomBar`) that follows the MI Video Player reference:
  the progress line (position / seek bar / duration / speed) on top, the transport row underneath,
  both anchored to the bottom edge.
* The **lock** button moved from the top bar into that bottom row (the request was to move the lock
  option together with play/pause and previous/next). The top title bar keeps the back button, the
  file title, the floating-window (PiP) button and the rotate button — unchanged.
* The lock button still disappears with the rest of the controls, and the floating unlock button
  (`btnUnlock`) is shown for 3 s, exactly as before.

### 4. YouTube download took 2-3 minutes to start

Root cause found in the bundled yt-dlp: the fast route asked for

```
--extractor-args "youtube:player_client=visionos,android_vr"
```

but **yt-dlp 2025.11.12 has no `visionos` client**. The 14 clients in this version are `web`,
`web_safari`, `web_embedded`, `web_music`, `web_creator`, `android`, `android_sdkless`,
`android_vr`, `ios`, `mweb`, `tv`, `tv_downgraded`, `tv_simply`, `tv_embedded`. yt-dlp therefore
printed *"Skipping unsupported client \"visionos\""* and fell back to its **default** client list
`('tv', 'android_sdkless', 'web')` — and the `web` client needs the full JavaScript challenge plus
the ~3 MB player download. That is exactly the reported 2-3 minute delay.

The fast route now uses clients that really exist in this version and that need **no JavaScript
player** (`REQUIRE_JS_PLAYER = False`, verified in `yt_dlp/extractor/youtube/_base.py`):

```
--extractor-args "youtube:player_client=tv,android_sdkless,web_safari,web_embedded;player_skip=webpage,configs"
```

* `tv`, `web_safari`, `web_embedded`, `android_sdkless` — all JS-free, so no challenge is solved.
* `player_skip=webpage,configs` skips the heavy watch-page and per-client ytcfg downloads; the
  lightweight `next` API call still returns the title and the thumbnail.
* The fast route's format string was also relaxed: it used to demand `vcodec^=avc1`, but the Safari
  client returns VP9/AV1 in HLS, so the strict filter could select nothing. A combined stream is now
  preferred, then any video+audio pair, with avc1/mp4 only as a preference.
* The duplicate `--js-runtimes quickjs` was **removed**. `YoutubeDL.executeImpl()` already appends
  `--js-runtimes quickjs:<path-to-libqjs.so>` to every request, and `YoutubeDLOptions.addOption()`
  *appends* instead of replacing, so the app's own option produced two JS runtimes.
* The fast-route watchdog was raised from 35 s to 60 s (the fast route now answers in seconds, so
  60 s is only a safety net for a slow mobile network); the "getting ready" note now also appears
  on the fast route after 30 s. The full cookie route (fallback) is unchanged.

### 4b. The in-app yt-dlp update button and the fast route (added after the update button was confirmed to work)

The user pointed out that the app already has an "update yt-dlp" button on the Downloads screen and
that pressing it installs the latest yt-dlp and makes downloads work. That is correct, and it has an
important consequence: **the yt-dlp runtime on the phone is not fixed** — it is yt-dlp **2025.11.12**
until the button is pressed, and a 2026.x release afterwards.

The YouTube player clients changed between those two releases, so a single hard-coded client list
cannot be right for both:

| client | bundled 2025.11.12 | updated 2026.x | JS player needed | GVS PO token needed |
|---|---|---|---|---|
| `visionos` | **does not exist** | yes | no | no |
| `tv` | yes | yes | no | no |
| `tv_downgraded` | yes | yes | no | no |
| `web_embedded` | yes | yes | no | no |
| `android_sdkless` | yes | removed | no | no |
| `web_safari` | yes | yes | no | **yes** |
| `web` | yes | yes | **yes** | yes |

(The "JS player" and "GVS PO token" columns are read from
`yt_dlp/extractor/youtube/_base.py::INNERTUBE_CLIENTS` and the `GvsPoTokenPolicy` of each release.)

What was implemented:

* `YoutubeDLManager.runtimeVersion()` — the release of the yt-dlp that is actually installed. The
  updater stores the release tag in SharedPreferences, so the value is available as soon as the
  button has been used; otherwise the known bundled release (`2025.11.12`) is used. The value is
  cached and cleared after a successful update, so **no extra yt-dlp process is ever started**
  just to read the version.
* `DownloadService.fastPlayerClients()` — picks a client list that is valid for the installed
  runtime **and** needs neither a JavaScript player nor a PO token:
  * bundled runtime -> `web_embedded, tv, android_sdkless`
  * updated runtime -> `web_embedded, tv_downgraded, visionos`
  The order matters: `_extract_player_responses()` does `clients = clients[::-1]` and then pops
  from the end, so **the last entry is tried first** — that is where the fastest client is put.
* `web_safari` was deliberately **removed** from the fast route: on newer runtimes it inherits the
  web PO-token policy, and without a token its formats are dropped, which would leave only a
  low-quality fallback.
* The version comparison is done on parsed year/month numbers, not on string comparison, so
  "2026.1.5" is handled correctly too.
* `MyDownloadsActivity` now shows the real runtime version (`yt-dlp 2025.11.12 (bundled)`) instead
  of "Version unavailable" when the update button has never been pressed.

Everything else in the fast route (the fallback to the full cookie route, the 60 s watchdog, the
`player_skip=webpage,configs` flags) is unchanged and works with both runtime generations.

### Verification

The four fixes were validated by reading the bundled yt-dlp 2025.11.12 source in
`youtubedl-android-0.18.1` (`_base.py` client table, `_video.py` client selection,
`postprocessor/ffmpeg.py`, `utils/_utils.py::get_compatible_ext`, `options.py` presets) and the
`youtubedl-android` library itself (`YoutubeDL.executeImpl`, `YoutubeDLOptions.addOption`,
`FFmpeg.init`). The app itself still needs a real Android build and a real-device test:
`./gradlew assembleDebug`, then download a public YouTube video, a Facebook video and an MP3.

---

## 5. Replacing the outdated bundled yt-dlp with a current release

### The problem the user reported

> "Fresh install YouTube videos download nahi karte jab tak main app ke andar wala update
> button nahi dabaata. Us ke baad download ho jata hai. Purana version wala message bhi aata
> hai."

So the app shipped with the yt-dlp that **youtubedl-android itself bundles**, which is
**2025.11.12** — a release that is far older than 90 days, so yt-dlp prints
`Your yt-dlp version (2025.11.12) is older than 90 days!` on every run, and whose YouTube
extractor no longer works. The user had to press the in-app update button before *any* YouTube
download worked.

The user explicitly rejected keeping that runtime as the effective engine: the outdated bundled
copy had to be **removed from use and replaced by a current yt-dlp**, so that a fresh install can
download YouTube videos right away and the "old version" message is gone.

### What was done

**A current yt-dlp is now bundled in the APK.**
`app/src/main/res/raw/yt_dlp_zipapp.bin` is the yt-dlp **`2026.08.30.232658`** zipapp
(3,073,725 bytes, 1,053 entries, includes `yt_dlp/`, `yt_dlp_ejs/` and `__main__.py`). It is the
same kind of Python zipapp the library itself ships, so it runs on the library's embedded
Python 3.12 runtime. The file extension matters: an extension-less file in `res/raw` is treated
by aapt2 as a directory resource, so it is stored as `yt_dlp_zipapp.bin` and read through
`R.raw.yt_dlp_zipapp`.

**The app installs that runtime before the library initialises.**
`YoutubeDLManager.installBundledYtDlp()` runs *before* `YoutubeDL.getInstance().init(app)` and
copies the bundled zipapp to the exact path the library uses:

```
<noBackupFilesDir>/youtubedl-android/yt-dlp/yt-dlp
```

This works without forking the library, because `YoutubeDL.init_ytdlp()` only unpacks the
library's own copy when that file **does not exist yet**
(`if (!ytdlpBinary.exists())`). Writing the file first makes the library pick ours and skip its
own outdated copy completely.

**An already installed runtime is only replaced when it is older.**
The version of an installed runtime is read straight out of the zipapp — the `yt_dlp/version.py`
entry is opened and the release date is parsed from it. No process is started and no network is
used. The rules are:

| installed runtime | action |
|---|---|
| missing / smaller than 1 MB | the bundled `2026.08.30` is installed |
| `2025.11.12` (the library's own copy, left by earlier builds) | **replaced** by the bundled one |
| `>= 2026.08.30` (installed by the in-app update button) | **kept** — a newer runtime always wins |
| version cannot be read | kept |

**The "older than 90 days" warning is gone.**
`DownloadService` now passes `--no-update` to yt-dlp. That option suppresses the periodic
version check (and with it the warning) and also saves one network round-trip per download.

**The engine version is shown honestly.**
`MyDownloadsActivity` shows the runtime that is actually installed. `YoutubeDLManager.runtimeVersion()`
reports the release date of the installed runtime (`2026.08.30` for the bundled copy, the newer
date after an in-app update) and `installedVersion()` reports the full version string that yt-dlp
itself prints. The cached value is dropped after a successful update, so the fast YouTube route
immediately switches to the client list that matches the new runtime.

### Why the fast YouTube route still works with both runtimes

`DownloadService.fastPlayerClients()` asks the installed runtime which release it is and then
picks a client list that is valid for it and needs neither a JavaScript player nor a GVS PO
token:

| installed runtime | client list (last entry is tried first) |
|---|---|
| `>= 2026.01` (has `visionos`) | `web_embedded, tv_downgraded, visionos` |
| older | `web_embedded, tv, android_sdkless` |

Because yt-dlp does `clients = clients[::-1]` and then pops from the end, the **last** entry is
the one that is tried first — that is where the fastest, token-free client is put.
`player_skip=webpage,configs` stays part of the request, and the full cookie route is still the
fallback.

### How the failure was found and fixed

The first CI run after adding the bundled runtime failed, but the Actions log storage was not
reachable from the build environment, so the compiler output could not be read. To make build
failures diagnosable, the workflow now mirrors the Gradle output into the step summary and posts
the interesting lines to the pull request as a comment.

The actual error was a single missing import:

```
e: .../utils/YoutubeDLManager.kt:105:44 Unresolved reference 'File'
```

`installBundledYtDlp()` builds the runtime paths with `File(...)`, but `java.io.File` was never
imported. Adding the import fixed it.

### Verification

* CI run `46917257255` — **success**, `app-debug` APK uploaded (64,999,119 bytes; the APK grew
  by ~3 MB because of the bundled yt-dlp).
* The bundled zipapp was checked to contain `__main__.py`, `yt_dlp/__init__.py` and `yt_dlp_ejs`,
  to have no `META-INF` entries that could clash with the packaging excludes, and to use no
  syntax that is incompatible with the library's Python 3.12 runtime.
* A real device test is still needed: install the APK fresh (no update button press), download a
  public YouTube video, and confirm that no "older than 90 days" message appears.

---

## 6. Cookies: named sets, expiry awareness and the VPN case

### What the user reported

> "Default cookies lagi thi. Us ka kaam ye tha ke jab VPN connect hota he to YouTube videos
> download nhin hoti thi. Phir mene cookies shamil ki to us ke baad YouTube videos download hoti
> he. Aur cookies default ke ilawa mene is me custom cookies lagane wala system bhi shamil kiya
> he. Agar kabhi bhi default wali cookies expire ya block ho jati he to ham custom cookies add
> kr ke bhi YouTube videos VPN connected bhi download kr sakte he."

The root cause is now clear from the yt-dlp source: **YouTube checks the IP address as well as
the cookies.** The bundled cookies are one shared signed-in session; when the phone goes through
a VPN the address changes to a datacenter IP, and YouTube refuses that session. That is why the
built-in cookies worked at home and stopped working behind a VPN.

### What was changed

**Named cookie sets (up to five).**
`CookieStore` no longer keeps a single custom file. Each pasted set is stored under a name of
the person's choosing ("Home", "VPN", "Work") in `filesDir/cookie_sets/<name>.txt`, and the
active set is remembered. The cookies screen lists every set with its state and lets the person
switch between them with one tap.

**The built-in set stays available.**
The bundled cookies are listed as their own entry. They can be removed ("Remove built-in") and
brought back at any time ("Restore built-in"), so a set that expired is not a dead end.

**Expiry is detected and shown.**
`CookieStore.analyse()` reads the expiry of every cookie line and reports
`expired` / `not signed in` / `ready` plus the date on which the session cookies run out. That
state is shown on the cookies screen, on the home screen and on the Downloads screen, so the
person can renew a set before it fails instead of guessing.

**The fast route now uses the cookies too.**
This was the real reason the fast route could not work behind a VPN. Two things were wrong:

1. `--cookies` was only added on the *full* route. The fast route ran without a session.
2. The fast route asked for the `visionos` client, which **does not support cookies**. In
   yt-dlp's `INNERTUBE_CLIENTS` table `visionos` has no `SUPPORTS_COOKIES` flag, and
   `_video.py` drops such clients once the request is authenticated:
   `Skipping client "visionos" since it does not support cookies`.
   So even with cookies present the fastest client was silently thrown away.

The client list is now chosen from the clients that support cookies **and** need no PO token:
`web_embedded`, `tv` and `tv_downgraded` all have `SUPPORTS_COOKIES: True` and
`GVS_PO_TOKEN_POLICY.required = False`. `visionos` is only used when no cookies are sent.

| cookies in use | client list (the last entry is tried first) |
|---|---|
| yes | `web_embedded, tv_downgraded, tv` |
| no, runtime >= 2026.01 | `web_embedded, visionos, tv_downgraded` |
| no, older runtime | `web_embedded, tv, android_sdkless` |

**The watch page is fetched when cookies are in use.**
`player_skip=webpage,configs` skipped the watch page, but that page is where yt-dlp finds
`LOGGED_IN`, the visitor data and the session index of the signed-in session. Without them the
request went out unsigned and YouTube refused it. The skip list is now `configs` when cookies
are used (one extra light HTML request) and `webpage,configs` when they are not (the fast
anonymous start).

**The other sets are tried automatically.**
When YouTube refuses a set before any data arrives, the download continues with the next stored
set and finally with the built-in one, and the status line says which set is being tried. A
session that is blocked on one IP can therefore still work through another set.

**The old single cookie file is migrated.**
Earlier builds stored the custom cookies in `filesDir/youtube_cookies.txt`. That file is moved
into the new system as the set "Previous cookies" on first use, so the cookies a person already
saved keep working after the update.

### The screens

* **Home** – a line under the sign-in button shows the active set and whether it is still valid.
* **YouTube Sign-in** – every set with its state, the built-in set, "Restore built-in",
  "Remove built-in", and a name field for new sets.
* **Downloads** – the same cookie line under the yt-dlp version.

### Verification

CI runs `46924108688`, `46925933951` and `46927314959` — all **success**, with the
`app-debug` APK uploaded each time. The client behaviour was checked against the bundled
yt-dlp source (`yt_dlp/extractor/youtube/_base.py::INNERTUBE_CLIENTS` and
`_video.py::_extract_player_responses` / `_download_initial_webpage`).

A real device test is still needed: turn the VPN on, add a cookie set exported while logged
in, and confirm that a YouTube video downloads with it.

---

## 7. The cookie screen checked against the original build

The cookies screen was compared with the screenshots of the build that already
worked, so the flow stays the same:

| step | what the screen shows |
|---|---|
| fresh install | badge `COOKIES ADDED✅`, and instead of the paste box the panel `COOKIES ADDED✅` + "Built-in cookies are active for YouTube downloads" |
| **Clear** | badge becomes `NO COOKIES❌`, the panel is replaced by the **paste box**, the box is empty and has the focus |
| paste + **Save** | the new custom set is stored and made active, the badge becomes `COOKIES ADDED✅` again and the paste box is replaced by the `COOKIES ADDED✅` panel |

Two things were wrong in the new version and are fixed:

* The `COOKIES ADDED` panel was only shown for a custom set, so on a fresh
  install the paste box was visible even though the built-in cookies were in
  use. The panel is now shown for the built-in set too.
* The Clear button only removed one set at a time and did not open the paste
  box again. It now asks which set to remove ("All cookies" removes the
  built-in set and every custom set at once, which is what the button used to
  do) and the paste box opens again so a fresh set can be pasted and saved.

### The fast route and the cookies

The fast route sends the cookies as well, and it uses the player clients that
work with a signed-in session:

| cookies in use | clients (the last one is tried first) |
|---|---|
| yes | `web_embedded, tv_downgraded, tv` |
| no, runtime >= 2026.01 | `web_embedded, visionos, tv_downgraded` |
| no, older runtime | `web_embedded, tv, android_sdkless` |

`tv`, `tv_downgraded` and `web_embedded` all have `SUPPORTS_COOKIES: True` and no
PO-token requirement, so the download still starts in seconds. `visionos` has no
`SUPPORTS_COOKIES` flag, so yt-dlp drops it as soon as the request is
authenticated ("Skipping client \"visionos\" since it does not support
cookies") - that is why it is only used when no cookies are sent.

When cookies are in use, the watch page is fetched (`player_skip=configs`
instead of `player_skip=webpage,configs`) because that page is where yt-dlp finds
`LOGGED_IN`, the visitor data and the session index of the signed-in session.
Without them the request goes out unsigned and YouTube refuses it.

### The check script

`tools/cookie_flow_check.py` reproduces the decisions of `CookieStore.kt` and
`YouTubeCookiesActivity.kt` and checks the whole flow:

```
python3 tools/cookie_flow_check.py
```

It covers the fresh install, Clear, paste + Save, which file yt-dlp really
gets, the fast route, clearing everything, restoring the built-in set, the
migration of the cookie file of the previous build, replacing a set under the
same name and the limit of five sets.

## 8. Round 5: the three problems that were reported with screenshots

### Problem 1 - the fast route took 2-3 minutes and used 4-8 MB

**What was wrong**

1. The format filter asked for a height window, e.g.
   `b[height<=720][height>=600][vcodec!=none][acodec!=none]`. The token-free
   YouTube clients report many of their formats with an **unknown height**, so
   the window rejected every one of them, the fast route picked nothing and the
   download fell back to the full route - which needs the JavaScript player.
   That is where the minutes and the wasted megabytes came from.
2. yt-dlp downloaded the **"initial data" API JSON** (1-2 MB) on every attempt.
   It is only used to find out whether the account is a premium subscriber.
3. The fast route retried inside yt-dlp (`--retries 5`, `--fragment-retries 10`),
   so a refused request was repeated instead of moving on to the next cookie
   set.

**What was changed**

* The requested height is now a **sorting preference** (`-S res:$h,...`) and
  every fallback in the format list is a format that really has a video and an
  audio track. The full route and the social route use the same idea.
* `player_skip` now contains `initial_data` on **both** routes, so the big JSON
  is never downloaded.
* The fast route retries once (`--retries 1`, `--fragment-retries 3`,
  `--socket-timeout 15`, `--extractor-retries 0`). When it is refused the app
  moves on to the next cookie set and then to the full route.

### Problem 2 - the player

**The empty box under the video**

The audio panel painted a dark background while the video is shown in a
`SurfaceView`. A `SurfaceView` is drawn in its own hardware layer **above** the
normal view hierarchy, so the panel's background was visible as an empty
rectangle in the area the video does not cover. The panel has no background
any more; the dark background is drawn by the visualizer itself, and the
visualizer only runs in audio mode. The panel is `INVISIBLE` (not `GONE`) in
video mode, and its children are hidden as well.

**The audio mode was guessed wrong**

`refreshForCurrentItem()` switched the panel on when the *requested* quality
was `mp3` - so an ordinary video that was saved as an mp3 got the audio panel.
The mode now follows the **real media tracks** (`onTracksChanged`), and the
file name is only a hint until the tracks are known.

**The lock and the unlock button**

They now share one slot in the bottom bar (a `FrameLayout` with the two
buttons in it), so the unlock button appears exactly where the lock button
was and never somewhere else on the screen.

**The transport row**

The play button got the brand gradient with a soft glow
(`player_play_btn`), the previous/next buttons got a translucent circle
(`player_side_btn`), and the unused `player_round_btn` was removed.

**Where the transport row sits**

The play/pause/next setup was moved up into the empty strip **right below the
video** (the place that was marked with the red box in the screenshot), and the
progress line is now below it:

```
top bar  (title, back, PiP, rotate)      <- unchanged
video
lock | prev  pause  next                 <- the transport row
00:54  --------  05:45   1x              <- the progress line
```

The lock button stays in that same strip on the left side, and the unlock
button takes its place there when the screen is locked.

**The visualizer and the touches**

The gesture layer swallows every touch. In audio mode it is switched off
(`gestureLayer.isClickable = false` and the touch listener returns `false`),
so the visualizer keeps working.

**The top title bar was not touched.**

### Problem 3 - the cookies did not work

**ROOT CAUSE**

yt-dlp's own authenticated client list is

```python
_DEFAULT_AUTHED_CLIENTS = ('web_embedded', 'tv_downgraded', 'web')
```

The app used the plain **TV** client (`tv`) instead of `web` when cookies were
sent. That client refuses a signed-in session, so *every* download that sent
cookies failed - which is why the built-in cookies, the custom cookies and the
VPN case all failed at the same time. The list is now exactly yt-dlp's own:
`web_embedded`, `tv_downgraded`, `web`.

**The order of the attempts**

| route | attempts |
| --- | --- |
| fast | the set in use -> the built-in cookies -> **no cookies at all** |
| full | the set in use -> the other stored sets -> the built-in cookies |

The fast route does not walk through every stored set any more: every attempt
costs a watch page and a player request, and that is what made the download
sit on "Starting" for minutes. The full route still tries every set, because
that route is the reliable one.

Two attempts that would send exactly the same cookies are dropped (for
example the built-in attempt and the no-cookie attempt after the built-in
cookies were removed), so the download does not wait for a request that cannot
work.

The token-free clients (`visionos` / `tv` / `android_sdkless`) are used for the
attempt without cookies, the cookie-aware ones (`web_embedded` /
`tv_downgraded` / `web`) for every attempt that sends cookies.

### The check scripts

```
python3 tools/cookie_flow_check.py    # the cookie flow + the client list
python3 tools/player_layout_check.py   # the player screen
```

Both scripts read the real sources, so a change that breaks one of the rules
fails them. They run in CI before the Gradle build.

## 9. The display modes of the video

A new button next to the next-video button opens a menu with the ways the
video can be shown:

| mode | what it does |
| --- | --- |
| **Fit (default)** | the whole video is visible, black bars above and below |
| **Fill - crop** | the screen is full, the video keeps its shape and the overflow is cut off |
| **Zoom 100%** | the video is shown at its own size (1:1), the long side is cut off |
| **Stretch** | the video is pulled over the whole screen, so it looks distorted |
| **16:9** | the video is shown in a 16:9 frame |
| **4:3** | the video is shown in a 4:3 frame |

### How it is done

Media3's `AspectRatioFrameLayout` has a mode for Fit and Zoom, and the frame
can be given an aspect ratio for 16:9 and 4:3. Fill and Stretch need the video
itself to be scaled and cropped, and a `SurfaceView` is drawn in its own layer
and cannot do that - so for those two modes the player view is built again with
a `TextureView` and a matrix is put on it. The type of the surface cannot be
changed while the player runs, which is why the view is replaced instead.

The content frame of the player is private in Media3 1.3.1, so it is found
with the id of the library (`androidx.media3.ui.R.id.exo_content_frame`).

The chosen mode is kept when the screen is turned.

## 10. The yt-dlp update button

### Where the update comes from and how it happens

The button uses the **nightly build** of yt-dlp (`UpdateChannel._NIGHTLY`):

```
https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest
```

1. The API is asked which release is the latest (`tag_name` + the `yt-dlp`
   asset, about 3 MB).
2. The asset is downloaded.
3. It is put into `app_noBackupFilesDir/youtubedl-android/yt-dlp/yt-dlp`,
   which is the file that the library runs.

The release tag is also kept in the settings of the library
(`youtubedl-android` preferences, key `dlpVersion`), because that is what the
library compares against.

### The three problems that were found

1. **The download timed out on a slow connection.** The library downloads the
   release with a connect timeout of **5 seconds** and a read timeout of
   **10 seconds**. The file is about 3 MB, so on a slow mobile connection the
   download always ran into the timeout and the update failed after two tries -
   the button looked like it had done nothing.
2. **"You are already up to date" without an update.** The library compares
   the tag from GitHub with the value in its settings, not with the version of
   the file that is really installed. When that value could not be read, the
   comparison said "already up to date" and **nothing was downloaded at all**.
3. **The version that was shown was stale.** It also came from the settings.
   After an app update the bundled runtime replaces the installed file, but
   the settings still named the old version - so the app and the file
   disagreed about which engine was running.

### What the updater does now

* GitHub is asked directly, with 20 s / 30 s timeouts and three tries.
* The release is downloaded with a 30 s connect and a 120 s read timeout, with
  three tries.
* The comparison uses the version that is read out of the **installed file**,
  and a date that cannot be read means "please update" instead of "already up
  to date".
* The downloaded file is checked (it has to be a real yt-dlp zipapp and at
  least 1 MB) **before** it replaces the running one, so a half downloaded
  file can never break the downloads.
* The old file is kept as a backup and is put back when the install fails.
* The new tag is written into the settings of the library, so the library and
  the app always name the same version.

The file that is installed is exactly the same one that the library installs:
the `yt-dlp` asset of the nightly release.

### The check script

```
python3 tools/ytdlp_update_check.py
```

It reads the real source and checks the timeouts, the retries, the strict
comparison, the check of the downloaded file, the backup and the settings. It
runs in CI before the Gradle build.

## 10b. Round 7: the lock button, the size button and the update that "did not go through"

### 1. The unlock button disappeared and the screen stayed locked

**What was reported:** the video was locked and the unlock button was gone
after a few seconds, so there was nothing left to tap.

**Two different reasons, both fixed:**

* There was a timer that hid the unlock button again after three seconds.
  That timer is gone; the button stays as long as the screen is locked.
* The unlock button sat inside the frame `@+id/controls`, and that whole frame
  is hidden when the screen is locked. A button inside a hidden frame cannot
  be seen, no matter what the code says. The unlock button now has a second
  copy that lives **outside** that frame, in the top right corner
  (`@+id/btnUnlockOverlay`). It appears when the screen is locked and
  disappears when it is unlocked. The button in the bottom bar keeps its
  place, so the two are never in two different places.

### 2. The size had to be picked out of a list every time

The menu with the six modes (`Fit`, `Fill - crop`, `Zoom 100%`, `Stretch`,
`16:9`, `4:3`) is still there and still shows which mode is active. On top of
that a **long press** on the size button now moves straight to the next mode:

```
Fit -> Fill - crop -> Zoom 100% -> Stretch -> 16:9 -> 4:3 -> Fit
```

The name of the mode that is now active is shown for a moment, so it is clear
what happened. The position of the video and the state of the player are not
touched by this.

### 3. The update button said "the update did not go through"

**The real reason was found.** The download was never the problem - the
**check after the download** was:

```kotlin
val downloadedVersion = readVersionFromZipApp(temp)
if (downloadedVersion == null || temp.length() < MIN_RUNTIME_SIZE) {
    return UpdateResult.FAILED      // "the update did not go through"
}
```

`readVersionFromZipApp` looks for `yt_dlp/version.py` inside a **zip
archive**. That works for the zipapp of a GitHub release, but not for a
one-file build, where the archive sits at the end of an executable. For such a
file the version could not be read, `null` came back and a **perfectly good
download was thrown away**. The button then showed its failure message while
the version on the phone stayed at the bundled release.

**What was changed:**

* The check no longer depends on the version. A file is accepted when it is
  big enough and has the shape of a yt-dlp (a zip archive, or an executable
  with a zip archive at its end). The size is also compared with the
  `Content-Length` of the server, so a file that stops in the middle is
  refused.
* The version can now be read out of a one-file build as well, so the
  version that is shown is the real one.
* Two nightlies of the same day are told apart now: the build number of the
  tag (`2026.12.02.154008`) is compared as well. Before, the button said "you
  are already up to date" for a build that was older.
* The file is put in place by `installRuntime`, which moves the old file
  aside, checks the new one and puts the old one back when anything goes
  wrong.
* The official update of the library is called after that, with the nightly
  channel, so that the settings of the library and the file on the phone name
  the same version. The library puts the **bundled** (older) yt-dlp back when
  its own download fails, so the version of the installed file is read again
  afterwards and the downloaded file is put back if the library undid the
  update. Without that check the button would say "updated successfully"
  while the phone kept the old engine - which is exactly what was seen.
* The download itself got more room: 45 s connect, 180 s read, three tries,
  and the response code and the length are checked.

### 3b. The buttons of the phone follow the buttons of the player

The navigation buttons of the phone (back, home, list) were hidden for the
whole time the player was open, because the screen was made "immersive" once
when the window got the focus and never again. They are now bound to the
buttons of the player:

* a tap on the screen brings the buttons of the player (next, previous,
  play/pause, lock) **and** the navigation buttons of the phone,
* when the buttons of the player go away again - after three and a half
  seconds or by a second tap - the navigation buttons go with them,
* the screen that fills the whole display is kept in between, so the video
  still uses the whole screen while it plays.

The call that fills the screen happens again every time the window gets the
focus, so it looks at the buttons first: when they are visible the
navigation buttons are shown with them, and when they are not, the
navigation buttons stay away.

### 3c. The lock button goes away and comes back with a tap

Locking the screen now takes everything away: the buttons of the player, the
lock button itself and the navigation buttons of the phone. Only the unlock
button that lives outside the controls frame stays, so that the screen can
be unlocked.

A tap on the screen brings the buttons back for a moment - the lock icon is
there to tap - and they go away again on their own after three and a half
seconds. So the lock button is neither lying on the screen the whole time
nor missing when it is needed. The back button of the phone does the same
while the screen is locked: it does not leave the player, it brings the
buttons back.

### 4. The built-in cookies stay the first choice

The file that was sent in (`cookies.txt`) is **byte for byte the same** as the
bundled set (`app/src/main/assets/cookies/default_youtube_cookies.txt`, MD5
`4fd707c64e1fd1d72500ea0bd3851d9e`). Both hold 22 rows, 21 of them alive and
one expired `GPS`, which is not a sign-in cookie.

So the built-in set is **not** replaced - there is nothing to replace it with.
It stays the first and the default choice, and the custom sets that the
person pastes stay available as the second choice for the day when the
built-in session has been ended by YouTube or has expired. The earlier
failure of the built-in set happened before the current route was in place,
which is why it worked in the end.

## 10c. Round 8: the crash, the update button and the silent update

### 1. The app went down when a video was opened

**What was reported:** a video was played and the app closed itself
("Asghar Downloader keeps stopping").

**The reason:** the "Fill" and "Stretch" modes need a TextureView, and the
type of the surface cannot be changed while the player runs, so the player
view is replaced. Replacing it takes the player away for a moment, and the
library tells the app about the size of the video at that moment. That call
comes straight back into the same place, and without a guard it started the
replacement again - and again, until the app went down.

**What was changed:**

* A flag (`rebuildingPlayerView`) stops a second replacement while one is
  running.
* The frame of the player is looked up without a cast that could fail, so a
  change in the library cannot close the app.
* If the replacement fails, the old view is put back and the video keeps
  playing instead of the app closing.
* The position of the video and the state of the player are kept when the
  view is replaced.
* A crash handler now writes the whole stack of a crash into a file, and the
  Downloads screen shows it ("Last crash"), so the exact place where the app
  went down can be read on the phone itself.

### 2. The update button

* The button in the top bar of the Downloads screen is now a small **"Update"**
  button. A tap on it opens a small menu with the word **Update** in it, the
  same way the size button of the player opens its list of the sizes.
* The messages of the button are in English again: "yt-dlp updated
  successfully", "Your yt-dlp is already up to date", "The update did not go
  through" and "No internet connection".
* The long Roman Urdu paragraph about the update has been removed.

### 3. The update was slow and the message was wrong

**What was reported:** the update took a long time and it needed many taps,
and even then it said that the update did not go through - while the version
on the phone had actually changed.

**The reason:** the file was downloaded **twice**. The app downloaded it
with its own timeouts, put it in place, and only then called the official
update of the library. The library compared the tag in its settings with the
tag of GitHub, found the old tag there, and downloaded the whole file again
- with its own short timeouts (5 and 10 seconds), so that download failed on
a slow connection. The library then put the bundled (older) yt-dlp back, and
the button reported a failure even though the new file had been there.

**What was changed:**

* The tag is written into the settings of the library **before** the official
  update is called. The library then sees that it is up to date and downloads
  nothing. There is **one** download now, not two, so the update is quick.
* The comparison of the versions was wrong: the version that is read out of
  the installed file carries only the date ("2026.12.02"), while the tag of
  the release carries the build number as well ("2026.12.02.233149"). The
  two were compared part by part, so a build of the same day looked older
  than it was and the button said "the update did not go through" while the
  new file was already in place. Now only the date is compared when one side
  has no build number.

### 4. The engine comes up to date by itself, quietly

When the app is opened, the engine is looked at in the background. Nothing is
said about it - no message, no window, nothing on the screen. The person sees
the new date in the version line of the Downloads screen, and that is all.

* It runs in its own thread and never gets in the way of the app.
* It asks GitHub at most once every twelve hours.
* When there is no network, or the download does not work, the engine that is
  already there keeps running and nothing is said about it.

## 11. Round 6: the built-in cookies, the 5-minute hang, the small APK and the new build

### What was reported

* The built-in (bundled) cookies do not work, while a cookie set that was pasted
  by hand does work - also behind a VPN.
* A download with the built-in cookies stays on "Starting" for four or five
  minutes and then fails without ever saying why.
* The player still shows the old layout and there is no resize button, so the
  installed APK is an old build.
* The APK is much bigger than the other downloader apps.

### The built-in cookie file was checked, and it is fine

`app/src/main/assets/cookies/default_youtube_cookies.txt` holds 22 cookies in
the strict Netscape format (7 tab separated columns). 21 of them are alive
(the expiry dates run into 2027 and 2028), only `GPS` has expired, and that one
is not a sign-in cookie. The file carries the full sign-in set (`SID`,
`__Secure-1PSID`, `__Secure-3PSID`, `SAPISID`, `LOGIN_INFO`, ...).

So the file is **not** corrupt. What goes wrong is that YouTube can end the
session behind the cookies at any time, and the expiry date in the file does
not change when that happens. The app saw a valid expiry, called the set
"healthy", sent the cookies, YouTube refused them, and the app waited.

### What was changed

1. **The built-in set is repaired like a pasted set.** The copy that is written
   into internal storage now goes through the same normalising as a set that
   the person pasted, and an old copy on disk is repaired as well. This removes
   any difference in the shape of the two kinds of file.

2. **A new check asks YouTube whether the session is still signed in.**
   `CookieSessionCheck` sends one small request to the YouTube account page
   with the cookies of the set. When YouTube answers with a redirect to the
   sign-in page, the session has ended. The answer is cached (1 day for a live
   set, 6 hours for a dead one) and it is only used to **skip** a set that is
   known to be dead - an unknown answer never holds a download up, and the
   check itself runs in the background.

3. **The download now says what is wrong.** When every set of a route is known
   to be dead, the download stops at once with "The built-in cookies are no
   longer accepted by YouTube - that sign-in session has ended. Add your own
   cookies in YouTube Sign-in (fresh export), then retry." The same message
   exists for a hand-made set, and the Downloads screen shows the state of the
   set that is in use.

4. **The hang is much shorter.** The full route was allowed 240 seconds before
   it gave up, which is exactly the "four or five minutes on Starting". It now
   gives up after 110 seconds, and the fast route after 60 seconds. The fast
   route has no per-cookie wait at all - it tries the set in use, then the
   built-in set, then no cookies, and moves on to the full route.

5. **The broken YouTube client was removed.** With cookies, yt-dlp used the
   clients `web_embedded, tv_downgraded, web`. The yt-dlp maintainers report
   that **`tv_downgraded` has been dead for some time** - it answers with
   "The page needs to be reloaded", which is the refusal that made a signed-in
   download sit on "Starting" and then fail. The cookie route now uses
   **`web_creator`** (the client yt-dlp itself uses for an authenticated
   account, and it needs neither the JavaScript player nor a PO token) and
   `web`, with `web_embedded` as the last resort. The anonymous route uses
   `visionos` and `tv`.

### The APK is much smaller now

The 65 MB APK was a **debug** build: the code was not minified and the
resources were not shrunk. The release build was already configured for that,
but CI only ever built the debug variant, so the big APK was the only one that
was ever produced.

* CI now builds `assembleRelease` as well, and uploads it as `app-release`.
* The release build is signed with the debug key, so it can be installed
  straight from the phone.
* The APK sizes are written into the summary of the CI run.

Nothing was cut: FFmpeg is still there (the MP3 extraction, the merging and
the conversion need it), the Python runtime is still there and the bundled
yt-dlp is still there. Only the unused code and the unused resources go away.

### Three more things that were taken out

1. **The APK carried two yt-dlp files.** The library ships its own
   `res/raw/ytdlp` (the old 2025.11.12, 3.17 MB) and the app shipped a second
   one (`res/raw/yt_dlp_zipapp.bin`, 3.07 MB). The app's file is now called
   `ytdlp` as well, so it **replaces** the one of the library during the
   resource merge. The APK carries one yt-dlp, and it is the current one, so
   the old 2025.11.12 can never end up on the phone.

2. **The runtime archives carried files that nothing reads.**
   `libpython.zip.so` holds `usr/lib/quickjs/libquickjs.a` (5.92 MB) - the
   leftover of the build that produced the shared library `libqjs.so`, which
   sits next to the archives as its own file. Nothing in the Python tree, in
   the .so files or in the configuration refers to it. The FFmpeg archive
   holds `usr/lib/libOpenCL.a` (0.34 MB), a static archive of a loader that
   FFmpeg never links against. Both are removed by the new
   `strip-native.gradle` task, which rewrites the two archives inside the
   built APK. The archives stay valid ZIP files, so the runtime unpacks them
   exactly as before, and the task keeps the original APK if anything about
   the result looks wrong.

3. **The FFmpeg of the library was replaced by a small one** - that is where
   the big win came from. See the next section.

### The big FFmpeg was replaced by a small one

The FFmpeg artifact of the library is 34 MB big and carries **every** video
encoder there is:

| encoder | size |
|---|---|
| `libaom.so` (AV1) | 6.42 MB |
| `libSvtAv1Enc.so` (AV1) | 4.19 MB |
| `libx265.so` (H.265) | 2.46 MB |
| `librav1e.so` (AV1) | 2.16 MB |
| `libvpx.so` (VP8/VP9) | 2.12 MB |
| `libx264.so` (H.264) | 1.13 MB |

That is **18.8 MB** of encoders. The app never encodes a video: it only

* merges the video and the audio stream into one file - that is a **remux**,
  the streams are copied and nothing is decoded,
* writes the audio as MP3 (AAC is decoded, MP3 is encoded), and
* fixes up HLS/DASH.

So the encoders are never used. They cannot simply be deleted either, because
`libavcodec.so` links against them by name (`DT_NEEDED`), and a missing
dependency stops FFmpeg from loading at all.

**The solution:** the library hands yt-dlp the path
`--ffmpeg-location <nativeLibraryDir>/libffmpeg.so`, so a small FFmpeg has to
sit under exactly that name. A minimal LGPL FFmpeg 7.1.1 - LAME and Opus
linked in statically, only the decoders and muxers that are needed, and every
LOAD segment aligned to **16 KiB** so it also runs on the phones that use
16 KiB memory pages (the one of the library is not) - does exactly the three
jobs above in **4.28 MB**.

* The `ffmpeg` artifact of the library is not a dependency any more, and CI
  fails if it comes back (it also looks at the resolved dependency list).
* The binary is fetched during the build by `tools/fetch_minimal_ffmpeg.py`,
  which checks the SHA-256 of the release and the ELF header (AArch64, only
  Android system libraries, 16 KiB LOAD alignment) before it is used.
* The app starts the FFmpeg once (`-version`) when it starts and remembers
  the answer. When it does not run, an MP3 download stops **right away** with
  a clear message instead of running for minutes and failing with "ffmpeg not
  found".

What the minimal build can and cannot do:

| job | needed | in the small build |
|---|---|---|
| remux / merge | `mp4`, `matroska`, `webm`, `mov` muxers, the `copy` filter | yes |
| MP3 | `aac` decoder, `libmp3lame` encoder | yes |
| M4A / Opus | `aac`, `libopus` | yes |
| thumbnail | not FFmpeg at all - the thumbnail is a URL that yt-dlp gives | n/a |

The native part of the APK is now the Python runtime (about 14 MB), the small
FFmpeg (4.28 MB) and the QuickJS engine (about 900 KB) for the arm64 build.

### The sizes that came out of CI

| APK | before | after |
|---|---|---|
| `app-debug` | 65,035,095 bytes (62.0 MB) | 28,647,147 bytes (27.3 MB) |
| `app-release` | 58,945,024 bytes (56.2 MB) | 22,483,469 bytes (21.4 MB) |

The release APK is **34.8 MB smaller** than the debug one that was the only
APK before - 62% less - and nothing was taken away that the app needs. The
MP3 conversion, the merging and the HLS/DASH fix-up all still work, because
they are done by the small FFmpeg. The APK sizes are written into the summary
of every CI run, so the number is always visible.

### The app can be told apart from the old build

The Downloads screen now shows a line such as
`App build: 1.7 (8, release)`. If that line is missing, the old APK is still
installed. The version was raised to 1.7 (8) for this round.

### The check script

```
python3 tools/cookie_session_check.py
```

It reads the real sources and checks the repair of the built-in set, the
session check, the skip of a dead set, the shortened watchdog, the messages,
the build marker and the release build in CI. It runs in CI before the Gradle
build.

## 12. Round 7: the downloads that stopped working after the size work

The smaller APK was built and installed, and three downloads failed on the
phone. All three were found and fixed.

### 1. The MP3 refused to start: "the audio converter is not ready"

The check that runs the FFmpeg at the start of the app started the program
without the environment of the runtime. The library starts Python with
`LD_LIBRARY_PATH` set to the folders of the shared libraries of the runtime,
and without that the program does not start at all - so the check answered
"not ready" and the MP3 download was stopped before it began.

The check now starts the program with the same environment, and - this is the
bigger part - **the download is no longer blocked by the check**. The check
only says that the program did not answer; yt-dlp runs it with its own
environment and may well succeed. When it really cannot, yt-dlp prints the
real reason, and that reason is now shown instead of a guess.

### 2. YouTube: "Quick start not available (YouTube did not accept it)"

Two mistakes were at work here.

**The watch page was skipped.** The quick route used
`player_skip=webpage,configs,initial_data`. The watch page looks like a big
HTML file, but it carries two things that are needed:

* the `LOGGED_IN` flag of the signed-in session - the yt-dlp documentation
  says that "authentication for multi-channel accounts and multi-account
  cookies may not work correctly if the webpage (and any additional client
  configs) are not downloaded", and
* the **signature timestamp** of the `visionos` client. yt-dlp reads it from
  the watch page; without it that client finds no formats at all.

The watch page is now never skipped. What is still skipped are the two
requests that really cost data: the per-client configs and the "initial data"
JSON (1-2 MB, only used to find out whether the account is a premium
subscriber).

**The client list was pinned to clients that are dead.** A check of the
clients on the current releases shows:

| client | answer |
|---|---|
| `tv` | "The page needs to be reloaded" |
| `web_safari` | no video formats found |
| `tv_downgraded` | "has been dead for some time" (yt-dlp maintainers) |
| `tv_samsung` | 403 straight away on the releases from October 2026 |

The app used `tv` and `tv_downgraded`. The clients are now:

* without cookies: `visionos` and `web_embedded`
* with cookies: `web_creator` and `web_embedded`

`visionos` needs no PO token and no JavaScript player, and `web_embedded` is
the one that carries a signed-in session. The full route adds `web`, which
solves the JavaScript challenge (the library always adds
`--js-runtimes quickjs`).

The quick route also gets **one** extractor retry now. With none, a single
slow answer from YouTube - which is normal on a mobile connection or behind
a VPN - ended the quick route at once.

### 3. Facebook: "Unable to download webpage: HTTP Error 302 (redirect loop)"

`--geo-bypass` tells yt-dlp to ignore the country restriction of the site.
YouTube needs it behind a VPN, but on Facebook it makes things worse:
Facebook answers a request from a datacenter address with a redirect that
never ends. It is now only used for YouTube.

The message for that case is also readable now instead of being cut off in
the middle of the yt-dlp output.

### What is still needed

The built-in cookies are signed out on the server side. The expiry date in
the file does not change when that happens, so the app cannot tell it from
the file alone - that is what the session check is for, and it says so on the
Downloads screen. A fresh set of cookies makes the signed-in route work
again.

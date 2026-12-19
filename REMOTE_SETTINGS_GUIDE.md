# Live text: build 49 and later

The only live file for this build is `live-settings-v1.json` on the `main`
branch of the public `aliasghar317/AsgharDownloader-Settings` repository:
https://github.com/aliasghar317/AsgharDownloader-Settings/blob/main/live-settings-v1.json
The copy in this source repository is a reference/test fixture, not the live file.
The public settings repo must remain public; do not put credentials in it. The
JSON on GitHub is readable for editing. The local source copy is also readable;
its welcome/credit fallback strings are obfuscated at build time. Downloaded
settings are stored locally in an authenticated encrypted no-backup cache using
an Android Keystore key. For upgrades, a valid old plaintext cache is deleted
only after its encrypted replacement is saved. Keystore failure leaves the last
good legacy copy in place, and new settings may apply only until app restart.
The app must decode text while displaying it; neither APK obfuscation nor the
cache protects against a modified app or privileged attacker. It is a
fresh schema: the app requires `schema_version` **2**, and does not read the
old `labels` or `ui_text` trees. The old cache is not reused. Do not change
keys, rename groups or change the schema version.

## Changing a supported item

The `screens` section groups items by screen. For example:

```json
"download": {
  "text": "DOWNLOAD",
  "size_sp": null,
  "move_x_dp": 0,
  "move_y_dp": 0
}
```

Change only the values: `text` is the displayed wording. On items with the
other three fields, `built_in_size_sp` shows the design size in sp. It is informational; some views shrink automatically to fit. `size_sp` is the optional override (5–32 sp, or `null` to
keep the built-in responsive sizing); `move_x_dp` is left/right and `move_y_dp` is up/down
(negative = left/up, positive = right/down; each between -16 and +16 dp).
Out-of-range values are ignored. Offsets move the associated view and its tap
target, not the background frame. Small fixed frames may clip large text or
make it overlap; test on several devices. A field without these three options
has wording only — it does not claim to support positioning or size.

`messages` contains one readable ID per supported fixed message. Edit the
value, not the ID. System toasts/dialogs and bitmap- or canvas-drawn text do
not all expose independent size or position. In particular the quality names
are part of an image. Dynamic filenames, media titles, yt-dlp diagnostics,
some status messages and future features are not all covered; they cannot be
made configurable merely by adding a new key to this file.

`cookie_instructions` is read when the cookie screen opens. `announcements`
can show a message or popup: set `show` to true and use a new `id` for each
new announcement. Popup display is intentionally suppressed when launched
from a share. `links` are public WhatsApp/Telegram URLs. `app_options`
preserves existing behavior; avoid changing it without testing. Never put
private cookies, passwords or tokens in this public file.

## Publishing and testing

Edit the settings repository file on GitHub and commit it to its `main` branch.
The legacy `tools/settings.sh` publisher is disabled; it must never send the old
schema to V2. A push to a feature branch is not live: merge the file to `main`. The app
checks asynchronously on opening and about once a minute while foregrounded.
GitHub/CDN caching, offline devices and Android scheduling can delay changes;
instant delivery cannot be guaranteed. Some screens apply updates only when
reopened. A malformed or wrong-version file is rejected; the last valid cache
is retained. This has not yet been verified on a physical device.

Older APKs have different built-in URLs and schemas; the new schema cannot
retrofit those apps. The previous `main/remote-config.json` is removed on this
branch as requested; older APKs that fall back to that path can be affected.
Install and test this new build before sharing it. APK signing keys must match
for in-place updates; back up app data before any uninstall.

The one-line confirmation after starting a download is
`screens.downloads.download_starting` (15 sp before overrides). The separate
messages in `screens.download_progress` are the small status line inside the
active download card, not the confirmation. Dynamic diagnostics and numbers
are not replaced. `platforms` changes displayed names only; URL matching,
grouping, and background selection still use the original platform names.
Offsets start at zero relative to each view's existing responsive layout, not
absolute screen coordinates. `built_in_size_sp` describes the built-in design,
not a measurement from your phone; Android font scaling and fitting can change
the actual rendered size. `null` for `size_sp` is deliberate: it leaves that
responsive behavior intact until you enter a number.

## Welcome dialog

`screens.welcome_dialog` controls the top brand, Welcome banner, greeting
words, both message lines and Get Started button. The top brand uses one shared
size/position control for its two words. The greeting uses the prefix's shared
size/position for all three colored parts; each message line has its own
position but they share the first line's font size. Button offsets move its
text, not the button's artwork or tap target. `built_in_size_sp` shows a
responsive formula where text is scaled from the dialog width rather than a
fixed sp size; actual rendered size varies by device and fitting. Changes to
these settings refresh an open dialog when the app receives new settings.
Long text may not fit: check it on a physical device.

## Downloads and platform folders

`screens.download_progress` includes the connection messages from the
Downloads card, including the generic server message and YouTube stages.
`screens.download_status` includes Starting, Downloading, Not open and watched
words. Platform folder names use `screens.platforms`, shared by all video and
audio folders for that platform. `dynamic_layouts` controls only the style of
numbers, sizes, file titles and quality labels; their values come from real
downloads and cannot be edited like fixed wording. The video quality itself,
actual storage space, counts and filenames remain factual. Folder and status
styles are shared where a single view is reused for multiple platforms.

## Home engine date and quality selection dots (build 54+)

`dynamic_layouts.engine_date` styles the actual engine date without changing
its value; its default override is 9sp and 1dp right. The seven
`dynamic_layouts.quality_dot_*` entries set extra offsets for the selected
indicator only, relative to its built-in position. They do not move the ring,
labels, or the tap target. These controls require build 54 or newer; adding the
keys cannot make older installed builds respond to them. The new defaults are
also built into build 54 before its first successful settings fetch.

## Opening credit (build 57+)

`screens.splash.developer_credit` changes the developer credit text and its
optional size/offset on the two-second opening screen. Older APKs cannot show
this new screen or use its setting. The opening artwork and launcher icon are
APK resources, not remotely replaceable through this JSON.

### Opening credit ornament (build 59+)

`screens.splash.credit_ornament` controls the gold line and star below the
credit. Change `text` to adjust the line/star characters, `size_sp` (5–32)
to scale them, or `move_x_dp` and `move_y_dp` (-16 to 16) to shift the
ornament. `null` size keeps the responsive built-in size. This is a separate
entry from `developer_credit`; the setting requires build 59 or later. The
live JSON must be published to main before remote changes reach installed apps.

Build 60 places the credit group near the lower part of the screen; the same
per-item size and offset controls still work. Change `credit_ornament.text`
to adjust its length or star; the thin line is built into build 60.

### Automatic engine update networks (build 61+)

`app_options.ytdlp.auto_on_metered` and `auto_on_vpn` default to `true`; set
either to `false` to defer automatic engine updates on that network. The
manual button is unaffected. Updates may download several MB of mobile data.
Automatic checks still defer to active downloads/cookie checks and are not
continuous background jobs. Older APKs do not support these switches.

Build 62 anchors the splash credit group 3dp above the usable bottom edge.
The ornament text, size and per-item offsets remain adjustable in JSON; the
70-second VPN startup windows are built-in, not remote settings.

### Home update and cookies subtitle (build 63+)

`screens.home.update` and `screens.home.cookies_subtitle` use their existing
text/size/offset entries. Their offsets are relative to the adjusted built-in
positions (update text 0dp horizontal, 0.5dp down; subtitle 1.5dp left). The update
refresh-arrow graphic is part of the background image and is not independently
positionable through these text settings.

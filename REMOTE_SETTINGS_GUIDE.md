# Remote settings guide (build 46 and later)

The app reads `remote-config.json` from the **main** branch of this repository.
Edit the file, validate it as JSON and merge the change to main. A push to a
feature branch alone does not publish settings. The app checks at launch and
approximately once a minute while an activity is open. Downloads and the UI do
not wait for the network. When offline or the file is invalid the last good
file remains in use. GitHub/CDN caching, Android scheduling, network failures,
and screens that only load their text on opening can delay visible changes;
this is not a push notification and cannot guarantee instant delivery.

Build 45 and earlier still read `config-live` first. This new app cannot change
which URL is hard-coded into copies already installed. To give friends this new
behavior, they must install the new build before you give it to them. The old
and new build signatures also need to match for an in-place install.

## Text you can edit

* `labels`: Home download button, quality heading, URL hint, social labels,
  update button, engine marks, `tagline`, `footer`, `engine_subtitle` and
  `cookies_subtitle`. Some UI uses an image with text already drawn into it;
  those pixels (including quality names) cannot change through JSON.
* `downloads.labels`: Downloads heading, empty state, actions and
  `download_starting`. The latter is a single line, maximum 40 characters.
  `downloads.status`, `downloads.parts`, `downloads.show` and
  `downloads.extra_text` provide existing supported options. Some dynamically
  generated error/progress messages are still code and cannot be edited here.
* `folders.labels`: section headings, available, video/audio/other names and
  `open`. Folder contents and platform names are determined by the app.
* `cookies.labels`, `cookies.parts`, `cookies.steps`: the supported cookies
  screen labels and instructions. Status details derived from cookie health
  and some dialogs are still generated in code. Reopen the screen to refresh
  the instruction list.
* `player.labels` and `player.parts`: supported player labels and visibility.
  Player settings are read on opening the player, not always on a screen that
  is already open.
* `ui_text`: fixed messages and welcome-dialog text added in build 46. Keep
  each **key** unchanged; edit its value. Missing, blank or overly long values
  fall back to built-in text. Welcome text is read when the dialog is opened;
  it does not redraw automatically while already visible. Some text drawn in
  images/custom canvas, variable messages, media titles, errors from yt-dlp,
  and text that has no entry are not remotely editable.
* `message` and `popup`: optional announcements. Set `show` to true and use a
  new `id` each time you want an already-seen announcement shown again.
  On a share-to-app launch popups are intentionally suppressed.

The JSON contains legacy fields for compatibility; presence of a field alone
is not proof it is used. In particular, the old `dialogs.welcome` refers to a
legacy dialog, not the current illustrated welcome screen. The editable parts
of the current welcome are in `ui_text`.

Changes to code, image assets, fonts, or new app behavior require a new APK.
Never place private cookies, passwords or tokens in this public JSON.

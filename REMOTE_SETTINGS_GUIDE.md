# Live settings (build 47 and later)

`live-settings-v1.json` is the new independent settings file. The app checks
`main/live-settings-v1.json` asynchronously when it opens, and roughly every
minute while any app activity is open. A push to a feature branch is not live;
the file must be merged to `main`. Network/CDN delays and Android scheduling
mean there is no guarantee that every device updates instantly. The app keeps
its last validated settings if the network fails, the response is too large,
the file is invalid, or its schema version is not 1. A new cache prevents old
settings on a device from silently replacing the new defaults.

To change text, change the **value**, not its key. `schema_version` must stay
`1`; the root `labels` object must remain present. JSON syntax must be valid.

* `labels`: Home labels, footer, tag line, engine status words and subtitle.
  The picture contains some text (especially quality names): image pixels do
  not change through JSON. Do not put a huge sentence into a tiny label.
* `downloads.labels` and `downloads.status`: download heading, actions,
  empty state, common status labels and `download_starting` (one line, max
  40 characters). `folders.labels` controls section and folder words.
* `cookies.labels`, `cookies.steps` and `ui_text`: the listed cookie screen
  labels, steps, badge texts and fixed messages. Cookie health and server errors
  can include diagnostic values and are not all editable. Steps are read on
  opening the screen.
* `dialogs.labels` and `ui_text`: listed dialog buttons and fixed messages.
  In `ui_text`, the exact original English text is the key; edit the value.
  Welcome dialog text is loaded when that dialog opens, not while it is drawn.
* `player.labels`: listed player labels, read on opening the player. The
  existing player options, quality list, parts and engine defaults are retained
  to preserve the working app; do not change those without testing.
* `message` and `popup`: optional announcements. Change `id` for a new
  announcement; a given id is displayed only once per installation. Share
  launches intentionally suppress popups.
* `links`: public WhatsApp and Telegram destinations. Never add credentials,
  cookies or private information: this file is public.

The new system does not magically control arbitrary code-generated messages,
video titles, filenames, external yt-dlp errors, strings drawn into bitmap
images, or future features. Those need an app update to add a binding. Check
`tools/remote_text_check.py` for the bound `ui_text` entries. Avoid deleting
or changing fields needed by older distributed builds: older versions may use
`config-live/remote-config.json` or `main/remote-config.json` instead. The old
main file is removed in this change as requested; this can affect old builds
that fall back to it. A build already installed cannot be made to read the new
URL without an APK update.

Before distributing, merge the new file to main and test on a physical phone:
change a harmless text, publish it, verify it after opening the app, restore it,
and verify offline/invalid-JSON behavior. No live Android test is available in
this development environment. APK signing keys must match for an in-place update.

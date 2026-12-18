"""
Checks the part of the app that is kept up to date without a new APK.

  1. the settings file is read from the internet and kept on the phone
  2. the parts of the home screen can be put in a new order and hidden
  3. the texts, the list of the qualities and the theme can be changed
  4. a message and a small window can be shown, once each
  5. the built-in cookies can be brought up to date from the internet
  6. the file that holds the settings is in the repository and is valid

The script reads the real sources and the real settings file, so a change
that breaks one of the rules shows up here.
"""
import json
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(REPO_ROOT, "app", "src", "main")
KT = os.path.join(SRC, "java", "com", "asghar", "downloader")
UTILS = os.path.join(KT, "utils")
LAYOUT = os.path.join(SRC, "res", "layout", "activity_main.xml")
CONFIG = os.path.join(REPO_ROOT, "remote-config.json")


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def read(path):
    if not os.path.exists(path):
        return ""
    with open(path, encoding="utf-8") as f:
        return f.read()


def strip_comments(text):
    text = re.sub(r"//[^\n]*", "", text)
    text = re.sub(r"/\*(?:.|\n)*?\*/", "", text)
    return text


def main():
    remote = read(os.path.join(UTILS, "RemoteConfig.kt"))
    home = read(os.path.join(KT, "MainActivity.kt"))
    cookies = read(os.path.join(UTILS, "CookieStore.kt"))
    player = read(os.path.join(KT, "VideoPlayerActivity.kt"))
    downloads = read(os.path.join(KT, "MyDownloadsActivity.kt"))
    manager = read(os.path.join(UTILS, "YoutubeDLManager.kt"))
    adapter = read(os.path.join(KT, "adapters", "DownloadsAdapter.kt"))
    service = read(os.path.join(KT, "services", "DownloadService.kt"))
    layout = read(LAYOUT)
    gradient = read(os.path.join(KT, "views", "GradientTextView.kt"))

    print("1) the settings file is read from the internet")
    check("there is a class for the settings", "object RemoteConfig" in remote)
    check("the file is read from the internet",
          "raw.githubusercontent.com" in remote)
    check("the address of the settings file is there",
          "remote-config.json" in remote)
    check("the file is read in the background", "Thread {" in remote)
    check("the settings are kept on the phone",
          "cacheFile" in remote and "filesDir" in remote)
    check("the settings are not read every time",
          "REFRESH_AFTER_MS" in remote)
    check("the app does not wait for the internet",
          "fun load(" in remote)
    # A failure must never break the app.
    check("a failure is caught", "catch (e: Throwable)" in remote)
    # When the file on the phone cannot be read, the settings that are
    # already in the memory of the app are kept. The app keeps working.
    check("the settings that are there are kept",
          "getOrDefault(JSONObject())" in remote or
          ("getOrNull()" in remote and "if (cached.length() > 0) return cached" in remote))

    print("2) the parts of the home screen")
    check("the parts are in a box of their own",
          '@+id/homeSections' in layout)
    for part in ("sectionUrl", "sectionQuality", "sectionYtDlp", "sectionCookies"):
        check(f"{part} is in the layout", f"@+id/{part}" in layout)
    check("the order is read from the settings", "applyRemoteSections" in home)
    check("the parts are moved", "container.removeAllViews()" in home)
    check("the parts can be hidden", "View.GONE" in home)
    check("the parts that are named are found",
          "sectionView(id)" in home and "fun sectionView" in home)
    check("the url part is found", '"url" ->' in home)
    check("the quality part is found", '"quality" ->' in home)
    check("the cookies part is found", '"cookies" ->' in home)
    check("the engine part is found", '"ytdlp" ->' in home)

    print("3) the texts, the qualities and the theme")
    check("the texts can be changed", "fun label(" in remote)
    check("the texts are put on the screen", "applyRemoteSettings" in home)
    check("the download button can be renamed",
          'label(this, "download")' in home)
    check("the quality label can be renamed",
          'label(this, "quality")' in home)
    check("the list of the qualities is read", "fun qualities(" in remote)
    check("the list is put on the screen", "applyRemoteQualities" in home)
    check("a name the app does not know is left out",
          "?: continue" in home)
    check("the theme can be changed", "fun theme(" in remote)
    check("the theme is put on the screen", "applyRemoteTheme" in home)

    print("4) the message and the small window")
    check("there is a message", "fun message(" in remote)
    check("the message is shown once", "KEY_LAST_MESSAGE_ID" in remote)
    check("the message is shown on the screen", "showRemoteMessage" in home)
    check("there is a small window", "fun popup(" in remote)
    check("the window is shown once", "KEY_LAST_POPUP_ID" in remote)
    check("the window is shown on the screen", "showRemotePopup" in home)

    print("4d) the downloads screen")
    check("the downloads have their own part in the settings",
          "fun downloadsPart(" in remote and "fun downloadsLabel(" in remote and
          "fun downloadsStatus(" in remote)
    check("the screen uses the settings",
          "RemoteConfig.downloadsLabel" in downloads)
    check("the parts of the screen are hidden",
          "hideDownloadPart(" in downloads)
    check("the words of the list are changed",
          "RemoteConfig.downloadsLabel" in adapter)
    check("the state of a download is changed",
          "RemoteConfig.downloadsStatus" in adapter)
    check("the delete box uses the words of the file",
          'word("delete_title"' in adapter)
    check("the number of the build is not changed",
          "App build:" in downloads and "versionName" in downloads)

    print("4e) the engine of the app")
    check("the engine has its own part in the settings",
          "fun ytdlpIntervalMinutes(" in remote and
          "fun ytdlpShowBuild(" in remote)
    check("the time between the checks comes from the file",
          "RemoteConfig.ytdlpIntervalMinutes(" in manager)
    # The word after the number in a folder has to be the one of the
    # folder: a folder of audios says "audios" and not "videos". The
    # kind of the folder is kept apart from its name, because the name
    # can be changed from the settings file.
    # The welcome window is only as big as the words need, the note under
    # the message can be taken away from the settings file, and a tap
    # outside the window closes it as well.
    check("the welcome window is only as big as the words need",
          "WRAP_CONTENT" in home and "setLayout(" in home)
    # The name of the app is written in the middle by the view itself, so
    # it stays in the middle of the window. The view is not a TextView,
    # so it has no gravity of its own.
    check("the name of the app stays in the middle of the window",
          "GradientTextView" in home and
          "Paint.Align.CENTER" in gradient)
    check("the note under the message can be taken away",
          'dialogText(this@MainActivity, "note")' in home)
    check("a tap outside the window closes it as well",
          "setCancelable(true)" in home and
          "setOnCancelListener" in home and "setOnDismissListener" in home)
    check("the permissions are asked for once and once only",
          "permissionsAsked" in home and "compareAndSet" in home)
    check("the folder says what it holds",
          'val kind: String' in adapter and
          'item.kind == "audios"' in adapter)
    check("the time between the readings comes from the file",
          "fun settingsIntervalMinutes(" in remote and
          "settingsIntervalMinutes(" in remote)
    # There can be more than one screen at a time: the home screen and
    # the screen of the downloads. One screen must not take the place of
    # the other one.
    check("the screens that listen are kept in a list",
          "fun addSettingsListener(" in remote and
          "fun removeSettingsListener(" in remote and
          "settingsListeners" in remote)
    check("the home screen listens in that list",
          "RemoteConfig.addSettingsListener(" in home and
          "RemoteConfig.removeSettingsListener(" in home)
    check("the downloads screen listens in that list",
          "RemoteConfig.addSettingsListener(" in downloads and
          "RemoteConfig.removeSettingsListener(" in downloads)
    check("the single slot is not used by the screens any more",
          "RemoteConfig.onSettingsChanged =" not in home and
          "RemoteConfig.onSettingsChanged =" not in downloads)
    # The line about the cookies is written again and again. Every time
    # it is written, the line is put right as the settings file says, so
    # that a line that is to be hidden cannot come back by itself.
    check("the line about the cookies is put right after it is written",
          downloads.count("hideDownloadPart(\"cookies\"") >= 2)
    check("the parts of the downloads are put right when the screen comes back",
          "applyRemoteDownloadsSettings()" in downloads)
    # The file on the phone is read every time, so that a change is seen
    # at once. Before, it was only read once, and the old one was used
    # for the whole time the app was open.
    check("the file on the phone is read every time",
          "fun load(" in remote and "file.readText()" in remote)
    # The file on the phone is written down again when the file on github
    # is the same, so that the two agree.
    check("the file on the phone is written down again",
          remote.count("cacheFile(app).writeText(goodText)") >= 2)
    # A text can be put in the place of a part that is hidden.
    check("a text can be put in the place of a hidden part",
          "fun downloadsExtraText(" in remote and
          "RemoteConfig.downloadsExtraText(" in downloads)
    # The name of the part is looked for in the "parts" box and NOT in
    # the "downloads" box. Before, it was looked for in both, and it was
    # never in the "downloads" box - so it always gave nothing, and a
    # line that the settings file says is to be hidden was never hidden.
    # The name of the part is looked for in the "parts" box and NOT in the
    # box of the screen. Before, it was looked for in both, and it was
    # never in the box of the screen - so it always gave nothing, and a
    # part that the settings file says is to be hidden was never hidden.
    # This was the case for the downloads, for the cookies and for the
    # player.
    check("the parts are looked for in the parts box",
          'if (!box.has(key)) return null' not in remote and
          'if (!player.has(key)) return null' not in remote and
          remote.count('optJSONObject("parts")') >= 3)
    check("the build number can be shown",
          "RemoteConfig.ytdlpShowBuild(" in manager)

    print("4f) the settings file reaches the phone at once")
    # When there is nothing on the phone yet, the file is read at once.
    check("the file is read at once when the phone has nothing",
          "nothingOnPhone" in remote)
    # The file on github is compared with the one on the phone, so that a
    # change shows up without waiting for the next time.
    check("the file on github is compared with the one on the phone",
          "markOf(" in remote and "KEY_LAST_HASH" in remote)
    check("the same file does not put the screen on again",
          "The settings on github are the same" in remote)
    # The screen of the downloads reads the file as well.
    check("the downloads screen reads the file too",
          "RemoteConfig.refresh(" in downloads)
    # The state of the engine is looked at, not only the date.
    check("the state of the engine is found out",
          "fun engineState(" in manager and "enum class EngineState" in manager)
    check("the mark of the state is shown next to the date",
          "markEngineState(" in home and "refreshEngineState(" in home)
    check("the newest build that was seen is kept on the phone",
          "KEY_LATEST_SEEN" in manager and "fun latestSeen(" in manager)

    print("4c) the video player")
    check("the player has its own part in the settings",
          "fun playerPart(" in remote and "fun playerLabel(" in remote and
          "fun playerNumbers(" in remote and "fun playerPresets(" in remote)
    check("the parts of the player are hidden",
          "hidePart(" in player)
    # The size of the picture when the video is opened comes from the
    # settings file, so that it can be changed without a new APK.
    check("the size the video starts with comes from the file",
          "fun playerDefaultResize(" in remote and
          "defaultResizeMode()" in player)
    check("the sound button follows the file",
          'playerPart(this, "eq")' in player or 'hidePart("eq"' in player)
    check("the words on the buttons are changed",
          'playerLabel(this, "speed")' in player)
    check("the speed comes from the file",
          'playerNumbers(this, "speeds")' in player)
    check("the order of the sizes comes from the file",
          'playerNumbers(this, "resize_order")' in player)
    check("the sound settings come from the file",
          'playerPresets(this, "eq_presets")' in player)
    # A size that does not exist must never reach the video.
    check("a size that does not exist is left out",
          "else -> -1" in player)
    # A sound that the phone does not have must never be used.
    check("a sound the phone does not have is left out",
          "onPhone.equals(name, true)" in player)

    print("4b) the switches of the features are really used")
    # A switch that is read but never used is of no use to anybody.
    check("the sound switch is used", 'feature(this, "eq"' in player)
    check("the remote fast switch cannot override the YouTube policy",
          'feature(this, "fast_youtube"' not in service and 'YoutubeDownloadPolicy.mode(activeVpn, selection.source)' in service and
          'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in service)
    check("remote config cannot accidentally disable its own updates",
          'feature(context, "remote_settings"' not in remote)
    check("a switch that is not in the file keeps it on",
          "if (!features.has(key)) return default" in remote)

    print("5) the fresh cookies from the internet")
    check("the address of the cookies is read", "fun cookiesUrl(" in remote)
    check("the cookies are brought up to date",
          "refreshDefaultCookiesFromInternet" in cookies)
    check("remote cookies only fill a missing default",
          'if (target.exists()) return@synchronized false' in cookies and 'atomicCreate(target' in cookies)
    check("the file has to be locally valid Netscape cookies",
          'YoutubeCookieFormat.validate(good)' in cookies and 'if (!validation.usable) continue' in cookies)
    check("a wrong page cannot replace the cookies",
          'if (!validation.usable) continue' in cookies and 'if (target.exists()) return@synchronized false' in cookies)
    check("an existing current default is kept when a remote fetch fails",
          'target.takeIf { it.isFile }' in cookies and 'if (target.exists()) return@synchronized false' in cookies)
    check("the obsolete public cookie asset is never fetched again",
          'legacyCookieUrl(named)' in remote and 'path.endsWith("/app/src/main/assets/cookies/default_youtube_cookies.txt")' in remote and
          'COOKIE_URLS_FALLBACK' not in remote)
    check("it happens in the background", "refreshCookiesFromInternet" in home)

    print("6) the file that holds the settings")
    check("the file is in the repository", os.path.exists(CONFIG))
    if os.path.exists(CONFIG):
        raw = read(CONFIG)
        try:
            data = json.loads(raw)
            check("the file is valid json", True)
        except Exception as exc:
            data = {}
            check("the file is valid json", False, exc)
        if data:
            check("the file names the parts", "sections" in data)
            check("the file names the texts", "labels" in data)
            check("the file names the qualities", "qualities" in data)
            check("the file names the switches", "features" in data)
            check("the file names the theme", "theme" in data)
            check("the file names the player", "player" in data)
            check("the file names the downloads", "downloads" in data)
            check("the file names the engine", "ytdlp" in data)
            if "labels" in data:
                lb = data["labels"]
                check("the words of the state of the engine are there",
                      "engine_latest" in lb and "engine_newer" in lb)
            check("the file names its own reading", "settings" in data)
            if "settings" in data:
                st = data["settings"]
                minutes = st.get("interval_minutes")
                check("the time between the readings makes sense",
                      isinstance(minutes, int) and 5 <= minutes <= 1440,
                      minutes)
            if "ytdlp" in data:
                yt = data["ytdlp"]
                check("the engine names the time between the checks",
                      "interval_minutes" in yt)
                minutes = yt.get("interval_minutes")
                check("the time between the checks makes sense",
                      isinstance(minutes, int) and 5 <= minutes <= 1440,
                      minutes)
                check("the engine can show the build number",
                      isinstance(yt.get("show_build"), bool))
            if "downloads" in data:
                dl = data["downloads"]
                check("the downloads name their parts", "parts" in dl)
                check("the downloads name the words", "labels" in dl)
                check("the downloads name the states", "status" in dl)
                known_dl = {"cookies", "build", "crash", "empty"}
                got_dl = set(dl.get("parts", {}).keys())
                check("the parts of the downloads are the ones the app has",
                      got_dl <= known_dl, sorted(got_dl - known_dl))
                check("the words of the downloads are not empty",
                      all(isinstance(v, str) and v.strip()
                          for v in dl.get("labels", {}).values()))
                # The text that is put in the place of a hidden part.
                extra = dl.get("extra_text", {})
                if extra:
                    check("the text of the extra parts is not empty",
                          all(isinstance(v, str) and v.strip()
                              for k, v in extra.items() if not k.startswith("_")),
                          [k for k, v in extra.items()
                           if not k.startswith("_") and not (isinstance(v, str) and v.strip())])
            if "dialogs" in data:
                dg = data["dialogs"]
                check("the dialogs name the welcome window", "welcome" in dg)
                if "welcome" in dg:
                    wm = dg["welcome"]
                    check("the welcome window has a title", "title" in wm)
                    check("the welcome window has a body", "body" in wm)
                    check("the welcome window has a note", "note" in wm)
            if "player" in data:
                pl = data["player"]
                check("the player names its parts", "parts" in pl)
                check("the player names the words", "labels" in pl)
                check("the player names the speeds", "speeds" in pl)
                check("the player names the order of the sizes",
                      "resize_order" in pl)
                check("the player names the size it starts with",
                      "default_resize" in pl)
                default_resize = pl.get("default_resize")
                check("the size it starts with is one the app knows",
                      isinstance(default_resize, int) and 1 <= default_resize <= 6,
                      default_resize)
                check("the player names the sound settings",
                      "eq_presets" in pl)
                # The parts that the app knows.
                known_parts = {"lock", "eq", "speed", "resize", "rotate",
                               "pip", "audio"}
                got = set(pl.get("parts", {}).keys())
                check("the parts of the player are the ones the app has",
                      got <= known_parts, sorted(got - known_parts))
                # The speeds have to be numbers.
                check("the speeds are numbers",
                      all(isinstance(x, (int, float)) and x > 0
                          for x in pl.get("speeds", [])))
                # The sizes have to be the six that exist.
                check("the sizes are the six that exist",
                      all(x in (1, 2, 3, 4, 5, 6)
                          for x in pl.get("resize_order", [])))
                # The sounds have to have names.
                check("the sound settings have names",
                      all(isinstance(x, str) and x.strip()
                          for x in pl.get("eq_presets", [])))
            check("the file names the optional cookie source",
                  "cookies_url" in data)
            # No public account cookies are shipped or fetched by default.
            url = str(data.get("cookies_url", ""))
            check("an optional cookie source is a full HTTPS address",
                  not url or url.startswith("https://"), url)
            check("the obsolete public asset is not configured",
                  not url.endswith("/app/src/main/assets/cookies/default_youtube_cookies.txt"), url)
            # The settings live on a branch that holds only the settings,
            # so that they can be changed without touching the code.
            check("main is the active settings source",
                  "CONFIG_URLS = listOf(CONFIG_URL_BRANCH)" in remote)
            check("the main branch address is present",
                  "/main/remote-config.json" in remote)
            # The names of the qualities have to be the ones the app knows.
            names = [str(q).lower() for q in data.get("qualities", [])]
            known = {"4k", "1080p", "720p", "480p", "360p", "240p", "mp3"}
            check("the names of the qualities are known",
                  all(n in known for n in names), names)
            # The parts of the home screen have to be the ones the app has.
            ids = [str(s.get("id", "")) for s in data.get("sections", [])]
            check("the parts are the ones the app has",
                  all(i in {"url", "quality", "cookies", "ytdlp"} for i in ids), ids)
            # The message and the window may be on or off. What matters is
            # that they have a name, so that they are shown once each.
            for part in ("message", "popup"):
                box = data.get(part, {})
                check(f"the {part} has a name", bool(str(box.get("id", "")).strip()))
                check(f"the {part} is on or off",
                      isinstance(box.get("show"), bool))
            check("the message has a text",
                  bool(str(data.get("message", {}).get("text", "")).strip()))
            check("the window has a title and a text",
                  bool(str(data.get("popup", {}).get("title", "")).strip()) and
                  bool(str(data.get("popup", {}).get("body", "")).strip()))

    print("7) nothing waits for the internet")
    # The home screen must come up at once. The internet is only used in
    # the background.
    check("the settings are used straight away",
          "applyRemoteSettings()" in home and "RemoteConfig.refresh(this)" in home)
    check("the refresh is in the background", "fun refresh(" in remote)
    # The button that does it by hand. The small "Updates" button at the
    # bottom was taken away, so that there is only one button for the
    # engine on the screen. Holding the name of the app at the top does
    # the same work.
    check("there is a way to do it by hand",
          'setOnLongClickListener' in home and 'forceRemoteRefresh()' in home)
    check("the button is handled", "forceRemoteRefresh()" in home)
    check("the old Updates button is gone", '@+id/btnRemoteRefresh' not in layout)

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

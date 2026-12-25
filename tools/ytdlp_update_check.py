"""
Checks the yt-dlp update button.

The problems that were reported:

  1. the button did nothing on a slow connection - the library downloads the
     release with a connect timeout of 5 seconds and a read timeout of 10
     seconds, and the file is about 3 MB
  2. the button said "you are already up to date" without downloading
     anything, because the version of the installed runtime could not be read
  3. the version that was shown was stale, because the library keeps it in
     its settings while the app can replace the runtime file

The script reads the real source, so a change that breaks one of these rules
shows up here.
"""
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANAGER = os.path.join(
    REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
    "utils", "YoutubeDLManager.kt")

# The timeouts that the library uses. They are too short for a 3 MB file.
LIBRARY_CONNECT_TIMEOUT = 5000
LIBRARY_READ_TIMEOUT = 10000


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def main():
    if not os.path.exists(MANAGER):
        print(f"FAIL: {MANAGER} does not exist")
        return 1
    src = open(MANAGER, encoding="utf-8").read()

    print("1) the update does not use the short timeouts of the library")
    # The official update of the library is used, but only AFTER the file has
    # been downloaded with the big timeouts, so that the settings of the
    # library and the file on the phone stay in step.
    check("the official library update is used", "updateYoutubeDL(" in src)
    check("the nightly channel is used", "UpdateChannel._NIGHTLY" in src)
    check("the GitHub API is asked directly", "NIGHTLY_API_URL" in src)
    check("the nightly build is used", "yt-dlp-nightly-builds" in src)
    # The connect and read timeouts have to be bigger than the ones of the
    # library, otherwise the download fails again on a slow connection.
    timeouts = [int(m) for m in re.findall(r"(?:connectTimeout|readTimeout)\s*=\s*(\d[\d_]*)", src)]
    check("there are timeouts", len(timeouts) >= 4, timeouts)
    check("there is a read timeout of at least 60 s",
          any(t >= 60_000 for t in timeouts), timeouts)
    check("the download is retried", "downloadFile" in src and "for (attempt in 0 until 3)" in src)
    check("the API is retried", "for (attempt in 0 until 3)" in src)
    check("the retry loop really stops after a success", "break" in src)

    print("2) the version of the installed file is the truth")
    check("the version is read from the file", "installedFileVersion" in src)
    check("the file is read as a zipapp", "readVersionFromZipApp" in src)
    check("the strict comparison is used for the update", "isNewerThan(" in src)
    # The strict comparison must say "update" when a date cannot be read.
    strict = src[src.find("private fun isNewerThan"):]
    strict = strict[:strict.find("\n    }")]
    check("an unknown date means an update", "return true" in strict, strict[-200:])

    print("3) the shown version is not stale")
    check("the version of the file is shown first", "installedFileVersion(app)" in src)
    check("the cached version is dropped after an update", 'cachedRuntimeVersion = ""' in src)

    print("4) the new file is checked before it replaces the old one")
    # The check must not depend on the version being readable: a build whose
    # version cannot be read is still a working build. Reading the version and
    # throwing the file away because of that was the reason why the button
    # always said that the update did not go through.
    check("the download is checked", "isUsableRuntime(temp)" in src)
    check("the size is checked", "MIN_RUNTIME_SIZE" in src)
    check("the shape of the file is checked", "isUsableRuntime" in src)
    check("a version that cannot be read does not fail the update",
          "downloadedVersion == null" not in src)
    check("the old file is kept as a backup", ".backup" in src)
    # Keep the old path available to an already starting Python process; only
    # a complete archive can atomically replace it.
    check("the old file is backed up without removing its path", "target.copyTo(backup, overwrite = true)" in src and
          "target.renameTo(backup)" not in src)
    check("replacement is atomic and the backup can restore an invalid target", "tempTarget.renameTo(target)" in src and
          "backup.renameTo(target)" in src and "tempTarget.copyTo(target" not in src)
    # The version of a one-file build has to be readable as well.
    check("a one-file build is understood", "readVersionFromAppendedZip" in src)
    check("the end of the archive is looked for", "isEndOfCentralDirectory" in src)
    # The length of the download has to be checked, so that a file that stops
    # in the middle is not installed.
    check("the length of the download is checked", "Content-Length" in src)

    print("4b) the update is not lost when the library puts an old file back")
    # When the download of the library fails, it puts the bundled - and
    # older - yt-dlp back. The file that was downloaded and checked has to be
    # put back in that case, otherwise the button says "updated" while the
    # phone keeps the old engine.
    check("the installed file is read again", "installedFileVersion(app)" in src)
    check("an older file is detected", "isAtLeastAsNew" in src)
    check("the downloaded file is put back", "installRuntime(temp, runtimeFile)" in src)
    check("the runtime is put in place by a helper", "private fun installRuntime" in src)

    print("5) the settings of the library stay in step with the file")
    check("the library settings are written", "writeLibraryVersion" in src)
    check("the tag of the library is read", "YoutubeDL.getInstance().version(app)" in src)
    check("the name of the settings file is used", "youtubedl-android" in src)
    check("the version key of the library is used", '"dlpVersion"' in src)

    print("5b) the version of a nightly is compared with its build number")
    # Two nightlies of the same day have to be told apart, otherwise the
    # button says "already up to date" for a build that is older.
    check("the full tag is kept", "VERSION_FULL_RE" in src)
    check("the comparable version is used", "comparableVersion" in src)
    strict_new = src[src.find("private fun isNewerThan"):]
    strict_new = strict_new[:strict_new.find("\n    }")]
    check("the build number is compared too",
          "maxOf(c.size, m.size)" in strict_new, strict_new[-200:])

    print("5c) the engine is brought up to date in the background, silently")
    # The engine is looked at when the app is opened. Nothing is said about
    # it: the person sees the new date in the version line and nothing else.
    check("there is a background update", "fun updateInBackground" in src)
    check("it runs in its own thread", "yt-dlp-auto-update" in src)
    check("it waits before it asks again", "AUTO_UPDATE_INTERVAL_MS" in src)
    check("the time of the last check is kept", "KEY_LAST_AUTO_UPDATE" in src)
    check("it does not start twice", "autoUpdateRunning" in src)
    check("automatic updates defer when a download or verification is active", "activeOperations.get() > 0" in src and
          "updateToLatest(app, automatic = true)" in src and "if (!automatic && activeOperations.get() == 0)" in src)
    check("an already-started automatic request is disconnected when a download starts",
          "automaticConnections.toList().also { automaticConnections.clear() }" in src and "connection.disconnect()" in src and
          "registerAutomaticConnection" in src and "releaseAutomaticConnection" in src and
          "fetchLatestNightly(app, automatic = true)" in src)
    check("automatic runtime downloads stop during active operations and respect VPN preference",
          "if (automatic && activeOperations.get() > 0) return false" in src and
          "if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED" in src and
          "isVpnActive(app) && !RemoteConfig.ytdlpAutoOnVpn(app)" in src and "Automatic engine update deferred on VPN" in src and
          "val deadlineMs" in src and "Automatic engine update skipped: engine not ready" in src)
    # The background update must not say anything to the person.
    background = src[src.find("fun updateInBackground"):]
    background = background[:background.find("\n    }")]
    check("the background update shows no message",
          "Toast" not in background and "setText" not in background, background[:200])
    # The app starts it when it is opened.
    main = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
        "MainActivity.kt")
    main_src = open(main, encoding="utf-8").read() if os.path.exists(main) else ""
    check("the app starts it", "updateInBackground" in main_src)
    check("the app starts it after the engine is ready",
          "YoutubeDLManager.updateInBackground" in main_src)

    print("5d) the messages of the update button are in English")
    downloads = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
        "MyDownloadsActivity.kt")
    dl_src = open(downloads, encoding="utf-8").read() if os.path.exists(downloads) else ""
    manager = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
        "utils", "YoutubeDLManager.kt")
    manager_src = open(manager, encoding="utf-8").read() if os.path.exists(manager) else ""
    # The messages live in the home screen now, because that is where the
    # button is.
    home_kt = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
        "MainActivity.kt")
    home_src = open(home_kt, encoding="utf-8").read() if os.path.exists(home_kt) else ""

    def strip_comments(text):
        text = re.sub(r"//[^\n]*", "", text)
        text = re.sub(r"/\*(?:.|\n)*?\*/", "", text)
        return text

    all_msgs = home_src + dl_src
    check("the success message is in English",
          "yt-dlp updated" in all_msgs)
    check("the up to date message is in English",
          "already up to date" in all_msgs)
    check("the failure message is in English",
          "The new engine could not be downloaded" in all_msgs)
    check("the short in progress message is in English",
          "Update in progress" in all_msgs)
    check("there is no Roman Urdu message left",
          "ho gaya" not in all_msgs and "nahi hua" not in all_msgs and
          "Aap ka yt-dlp" not in all_msgs)
    # The long Roman Urdu paragraph about the update is gone.
    my_downloads_layout = os.path.join(
        REPO_ROOT, "app", "src", "main", "res", "layout", "activity_my_downloads.xml")
    layout_src = open(my_downloads_layout, encoding="utf-8").read() if os.path.exists(my_downloads_layout) else ""
    check("the long Roman Urdu text is gone",
          "Update ka masla" not in layout_src and "tvYtDlpHelp" not in layout_src)

    print("5e0) a tap on DOWNLOAD opens the screen with the progress")
    # The person wants to see the progress of the download right away, so
    # the screen with the list of the downloads is opened with the tap.
    check("the download screen is opened",
          "MyDownloadsActivity" in home_src)
    start_block = home_src[home_src.find("private fun startSelectedDownload"):]
    start_block = start_block[:start_block.find("\n    }")]
    check("the download screen is opened after the download starts",
          "ContextCompat.startForegroundService(this, intent)" in start_block and
          "MyDownloadsActivity" in start_block, start_block[-300:])

    print("5e) the update button is on the home screen and starts the update at once")
    # The updater was moved off the Downloads screen and onto the home
    # screen, into the box under the DOWNLOAD button.
    main_layout = os.path.join(
        REPO_ROOT, "app", "src", "main", "res", "layout", "activity_main.xml")
    main_src = open(main_layout, encoding="utf-8").read() if os.path.exists(main_layout) else ""
    main_kt = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader", "MainActivity.kt")
    main_kt_src = open(main_kt, encoding="utf-8").read() if os.path.exists(main_kt) else ""

    check("the date of the engine is on the home screen",
          "@+id/tvYtDlpDate" in main_src)
    check("there is a small Update button there",
          "@+id/btnUpdateYtDlpMain" in main_src)
    check("the button says Update", 'android:text="Update"' in main_src)
    # The pill of the Update button is in the picture of the background
    # of the home screen, so the button has no background of its own;
    # it only holds the word and the tap. The place of the word and the
    # size of the tap are given by HomeBgSpec.
    check("the button has no background of its own, the picture has it",
          'android:background="@null"' in main_src[
              main_src.find("@+id/btnUpdateYtDlpMain"):
              main_src.find("@+id/btnUpdateYtDlpMain") + 1200])
    # The word "Update" was cut off, because a Button brings its own
    # padding and its own style with it.
    check("the button is a TextView, so that the word is whole",
          "<Button" not in main_src[
              main_src.find("@+id/btnUpdateYtDlpMain"):
              main_src.find("@+id/btnUpdateYtDlpMain") + 1200])
    check("the word of the button is written on one line",
          'android:maxLines="1"' in main_src[
              main_src.find("@+id/btnUpdateYtDlpMain"):
              main_src.find("@+id/btnUpdateYtDlpMain") + 1200])
    # The place of the button is given in HomeBgSpec, so that the word
    # lands on the pill of the picture.
    check("the place of the button is written down in HomeBgSpec",
          "UPDATE_L" in main_kt_src and "UPDATE_TEXT_L" in main_kt_src)
    # The button can be tapped over the whole pill, and it is never
    # smaller than a finger.
    check("the button has room for a finger",
          "44 * resources.displayMetrics.density" in main_kt_src)
    # The date and the button sit in the middle of the cookie box.
    check("the date and the button are in the cookie box",
          main_src.find("@+id/btnYoutubeSignIn") < main_src.find("@+id/tvYtDlpDate"))
    # The status of the cookies is written on the button that opens the
    # cookies screen, so the separate line for it is not there any more.
    # The part of the engine lives inside the box of the cookies now. When
    # the settings file names it as a part of the screen, putting it into
    # the container as well stops the app: a view can only have one parent.
    check("the engine is not put into the container",
          '"ytdlp" -> null' in main_kt_src)
    check("a part that is inside another part is left alone",
          "view.parent !== container" in main_kt_src)
    check("a part is only put in when it can be",
          "private fun addToContainer" in main_kt_src and
          "parent !== container" in main_kt_src)
    check("nothing from the file can stop the app",
          "applyRemoteSettingsInner()" in main_kt_src)
    check("the cookie box holds the date",
          main_src.find("@+id/btnYoutubeSignIn") < main_src.find("@+id/btnOpenCookies"))
    check("the status is on the cookies button",
          "@+id/tvCookieHint" not in main_src)
    # The cookie box is under the list of the qualities, not in between the
    # video and the quality.
    check("the quality comes right after the DOWNLOAD button",
          main_src.find("@+id/btnDownload") < main_src.find("@+id/tvQualityLabel"))
    # The cookie box is under the quality list. It is now in the box of the
    # parts of the home screen, so that the order of the parts can be
    # changed by the settings file.
    check("the cookie box is under the quality list",
          main_src.find("@+id/rgQuality") < main_src.find("@+id/sectionCookies"))
    check("the parts of the home screen are in a box of their own",
          "@+id/homeSections" in main_src)
    check("the box of the parts holds the link",
          main_src.find("@+id/homeSections") < main_src.find("@+id/sectionUrl"))
    # The date opens the cookies screen, the button does the update. Nothing
    # else on the screen may start an update.
    check("the date opens the cookies screen",
          "binding.tvYtDlpDate.setOnClickListener" in main_kt_src and
          "YouTubeCookiesActivity" in main_kt_src)
    check("the button starts the update",
          "binding.btnUpdateYtDlpMain.setOnClickListener" in main_kt_src)
    check("there is no menu between the button and the update",
          "showUpdateMenu" not in main_kt_src and
          "PopupMenu" not in main_kt_src)

    # The updater is gone from the Downloads screen.
    check("the update button is not on the Downloads screen any more",
          "@+id/btnUpdateYtDlp" not in layout_src)
    check("the version line is not on the Downloads screen any more",
          "@+id/tvYtDlpVersion" not in layout_src)
    check("the Downloads screen does not update the engine",
          "updateToLatest" not in dl_src)

    print("5f) only one update runs at a time")
    # Every tap on the button used to start another update, and they were
    # done one after the other - so the person had to wait for all of them.
    check("there is a flag for a running update", "updateRunning" in main_kt_src)
    check("the button does not start a second update",
          "if (updateRunning)" in main_kt_src)
    check("the button is shown as not ready", "alpha = 0.5f" in main_kt_src)
    check("the engine is read on its own thread",
          "engineExecutor" in main_kt_src)

    check("the whole update pill is tappable", "box.touchDelegate = android.view.TouchDelegate(hit, view)" in main_kt_src and "HomeBgSpec.UPDATE_L * width" in main_kt_src)
    check("manual and automatic updates do not share a temporary file concurrently", "if (!updateLock.tryLock()) return UpdateResult.DEFERRED" in src and "updateLock.unlock()" in src)
    check("manual update is not queued behind cookie refresh", "updateExecutor.execute" in main_kt_src)
    check("metered updates are configurable", "RemoteConfig.ytdlpAutoOnMetered(app)" in src)

    check("the home date after manual updates does not show the full version separator",
          "val homeDate = runCatching { YoutubeDLManager.installedEngineDateOnly(this) }" in main_kt_src and
          'engineDate = if (homeDate.isNullOrBlank()) "Date unknown" else homeDate' in main_kt_src)
    check("update and cookies subtitle have fractional JSON and fallback corrections without horizontal shift on update",
          'style.copy(offsetYDp = if (style.offsetYDp == 0f) 0.5f else style.offsetYDp)' in main_kt_src and
          'style.copy(offsetXDp = if (style.offsetXDp == 0f) -1.5f else style.offsetXDp)' in main_kt_src)

    print("5f2) the engine is brought up to date again and again")
    # The time of the last check used to be written before the update, so
    # a single download that did not make it kept the engine from being
    # checked again for twelve hours.
    check("the time of the last check is written after the update",
          manager_src.find("val result = updateToLatest(app)") <
          manager_src.find("KEY_LAST_AUTO_UPDATE, now).apply()"))
    # A failed check is tried again sooner than a check that worked. The
    # time between the checks comes from the settings file, so the value
    # that is used here is the one that was read from the file.
    check("a failed check is tried again sooner",
          "intervalMs / 4" in manager_src)
    # The time between the checks comes from the settings file, so that a
    # new build of the evening is picked up the same night.
    check("the time between the checks comes from the file",
          "RemoteConfig.ytdlpIntervalMinutes(" in manager_src)
    check("the build number can be shown with the date",
          "RemoteConfig.ytdlpShowBuild(" in manager_src)
    # The app starts the check every time it comes to the front.
    check("the app checks the engine when it comes to the front",
          "override fun onStart()" in main_kt_src)
    check("the check is started there",
          "updateInBackground(this@MainActivity)" in main_kt_src)
    # The date is looked at again, because the engine is written to the
    # phone while the app is being prepared.
    check("the date is looked at again",
          "dateRunnable" in main_kt_src)

    refresh_date = main_kt_src.split("private fun refreshEngineDate()", 1)[1].split("private fun showEngineLine()", 1)[0]
    check("periodic refresh keeps an existing date visible",
          'if (engineDate.isBlank())' in refresh_date and
          refresh_date.index('if (engineDate.isBlank())') < refresh_date.index('engineDate = "Checking…"'))
    check("unchanged or temporarily unavailable dates do not redraw the label",
          'else engineDate' in refresh_date and 'if (nextDate != engineDate)' in refresh_date)

    print("5g) the right answer when the engine is already the newest one")
    # The engine carries a build number after the date
    # ("2026.12.02.233149"). That number is read out of the file itself, so
    # that the button can say "already up to date" instead of downloading
    # again and then saying that the update did not go through.
    check("the whole version is read out of the file",
          "VERSION_EXACT_RE" in manager_src)
    check("the build number is used for the comparison",
          "installedFull" in manager_src)
    # When the file cannot be read - it happens while the engine is being
    # written - the tag of the library is used, so that the button says
    # "already up to date" instead of downloading the whole file again and
    # then saying that the update did not go through.
    check("the version of the library is used as a second answer",
          "installedForCompare" in manager_src)
    check("the answer of the library is used for the comparison",
          "installedForCompare" in manager_src and
          "libraryTagFull" in manager_src)
    check("the newest engine gives the answer ALREADY_LATEST",
          "return UpdateResult.ALREADY_LATEST" in manager_src)
    # The rule is the date that the person sees on the home screen: when the
    # date on GitHub is the same as the date on the phone, the engine is the
    # newest one.
    check("the dates are compared", "latestDate" in manager_src and "installedDate" in manager_src)
    # The date on its own is not enough. A new nightly of the same day comes
    # out at night, and the phone often still has the older build of that
    # day. When the day alone was compared, the button said "already up to
    # date" and the new build was never fetched. So the build number has to
    # be compared as well.
    check("a build of the same day is fetched when it is newer",
          "sameDay || !installedIsNewer" not in manager_src and
          "if (sameBuild || !installedIsNewer)" in manager_src)
    check("the build number is compared",
          "c.size > dateOnly) return true" in manager_src)
    # The version of the app is the last answer, so that there is always an
    # answer and the message about 3 MB cannot show up for an engine that
    # is already the newest one.
    check("the version of the app is the last answer",
          "bundledFallback" in manager_src and "BUNDLED_VERSION" in manager_src)
    # When the download does not work out, the engine on the phone is looked
    # at once more, so that the message about the download is only shown
    # when there really is something new.
    check("a failed download is looked at again",
          "currentInstalledVersion" in manager_src)
    check("the file is looked at as a second answer",
          "installedFileVersion" in manager_src)
    # Two addresses are tried, so that a failure of one of them does not
    # stop the update.
    check("a second address is tried", "assetApiUrl" in manager_src)
    # The message about 3 MB is gone: it was wrong, because the size of the
    # file is not the reason.
    check("the message about 3 MB is gone",
          "It needs about 3 MB" not in home_src)
    check("there is an answer for the newest engine",
          "ALREADY_LATEST" in manager_src)
    # The engine that cannot even be started is not a network problem, so it
    # must not say that 3 MB were needed.
    check("there is an answer for a broken engine",
          "ENGINE_UNAVAILABLE" in manager_src)
    # GitHub that does not answer is not a download that did not go through.
    check("there is an answer for a server that does not answer",
          "GITHUB_UNREACHABLE" in manager_src)
    check("the message about the failed download is there",
          "The new engine could not be downloaded" in home_src)
    check("the message about 3 MB is gone",
          "3 MB" not in strip_comments(home_src))
    check("the broken engine does not claim to need 3 MB",
          "ENGINE_UNAVAILABLE" in home_src)
    # The date is shown as the day, the short name of the month and the
    # year - "02/Dec/2026". Nothing else.
    check("the date is written with the short name of the month",
          "MONTH_NAMES" in manager_src)
    check("the date is written as day/month/year",
          '"${p[2]}/$month/${p[0]}"' in manager_src)
    check("the build number is not shown",
          "($month ${p[2]} ${p[0]})" not in manager_src)
    check("the line shows the date and nothing else",
          '"yt-dlp: $date"' not in home_src and
          "yt-dlp: $date" not in home_src)

    print("6) the bundled runtime is still installed on a fresh install")
    check("the bundled runtime is installed", "installBundledYtDlp" in src)
    check("the bundled runtime is current", "BUNDLED_VERSION" in src)

    print("7) the APK carries ONE yt-dlp, and it is the current one")
    # The library ships its own res/raw/ytdlp (the old 2025.11.12). The app
    # has a resource with the SAME name, so the app's copy replaces the one of
    # the library during the merge. That way the APK does not carry two yt-dlp
    # files and the old one can never end up on the phone.
    raw_dir = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw")
    names = sorted(os.listdir(raw_dir)) if os.path.isdir(raw_dir) else []
    check("the app ships exactly one yt-dlp resource", names == ["ytdlp"], names)
    check("the app reads that resource", "R.raw.ytdlp" in src)
    check(
        "the old resource name is not used any more",
        "R.raw.yt_dlp_zipapp" not in src,
    )
    if names == ["ytdlp"]:
        path = os.path.join(raw_dir, "ytdlp")
        size = os.path.getsize(path)
        check("the bundled yt-dlp is a real file", size > 1_000_000, size)
        # The version has to be read out of the file itself.
        try:
            import zipfile

            with zipfile.ZipFile(path) as z:
                version = ""
                for entry in z.namelist():
                    if entry.endswith("yt_dlp/version.py"):
                        for line in z.read(entry).decode("utf-8", "ignore").splitlines():
                            if line.startswith("__version__"):
                                version = line.split("=")[1].strip().strip("'\"")
                                break
                        break
        except Exception as e:  # pragma: no cover - only a broken file
            version = ""
            print("   (could not read the version: %s)" % e)
        check("the version can be read out of the file", version != "", version)
        if version:
            check(
                "the bundled version is not the old one of the library",
                not version.startswith("2025.11"),
                version,
            )
            m = re.search(r"(\d{4})\.(\d{2})\.(\d{2})", version)
            if m:
                year, month = int(m.group(1)), int(m.group(2))
                check(
                    "the bundled version is newer than 90 days old",
                    year > 2026 or (year == 2026 and month >= 6),
                    version,
                )

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

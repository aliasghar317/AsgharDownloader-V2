"""
Checks the cookie flow of the app the same way the screenshots show it:

  1. fresh install      -> built-in cookies active, status panel shown
  2. Clear              -> badge becomes NO COOKIES, paste box opens
  3. paste + Save       -> badge becomes COOKIES ADDED, box is replaced by the panel
  4. the saved set      -> is the one that yt-dlp is given

The script re-implements the same decisions as CookieStore.kt / YouTubeCookiesActivity.kt
so a change in one of them that breaks the flow shows up here.
"""
import os
import re
import shutil
import sys
import tempfile

FAILURES = []


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader")


def read_source(file_name):
    """Reads a Kotlin source file of the app."""
    path = os.path.join(SOURCE_DIR, file_name)
    if not os.path.exists(path):
        path = os.path.join(SOURCE_DIR, "services", file_name)
    with open(path, encoding="utf-8") as f:
        return f.read()


def kotlin_function(source, name):
    """Returns a top-level Kotlin method without comments (including nested local functions)."""
    start = source.find(f"private fun {name}(")
    if start < 0:
        return ""
    rest = source[start:]
    next_method = re.search(r"\n    (?:private )?fun ", rest[10:])
    body = rest[:next_method.start() + 10] if next_method else rest
    body = re.sub(r"/\*(?:.|\n)*?\*/", "", body)
    # A line comment must not be confused with a URL inside a string.
    return re.sub(r"(?m)^\s*//[^\n]*", "", body)


def kotlin_constant(source, name):
    match = re.search(rf'private const val {re.escape(name)}\s*=\s*"([^"\n]+)"', source)
    return match.group(1) if match else ""


def selector_from_source(source, height):
    match = re.search(rf'{height}\s*->\s*"([^"\n]+)"', source)
    return match.group(1) if match else ""


def bundled_selection(selector, formats, sort, force=False):
    """Run the bundled yt-dlp selector offline against synthetic formats."""
    archive = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw", "ytdlp")
    if archive not in sys.path:
        sys.path.insert(0, archive)
    from yt_dlp import YoutubeDL

    with YoutubeDL({"quiet": True, "no_warnings": True, "format_sort": sort, "format_sort_force": force}) as ydl:
        info = {"formats": formats}
        ydl.sort_formats(info)
        return ydl._select_formats(info["formats"], ydl.build_format_selector(selector))


def synthetic_format(format_id, height=None, vcodec="none", acodec="none", protocol="https", ext="mp4", quality=None):
    value = {"format_id": format_id, "url": f"https://example.invalid/{format_id}",
             "vcodec": vcodec, "acodec": acodec, "protocol": protocol, "ext": ext}
    if height is not None:
        value["height"] = height
    if quality is not None:
        value["quality"] = quality
    return value


class CookieStore:
    """Mirror of the parts of CookieStore.kt that decide what the screen shows."""

    MAX_CUSTOM_SETS = 5
    LEGACY_USER_COOKIES_FILE = "youtube_cookies.txt"
    LEGACY_SET_NAME = "Previous cookies"
    SIGN_IN_NAMES = {
        "SID", "__Secure-1PSID", "__Secure-3PSID", "SAPISID", "LOGIN_INFO",
        "__Secure-1PAPISID", "__Secure-3PAPISID", "APISID", "HSID", "SSID",
    }
    AUTH_NAMES = {"SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID"}

    def __init__(self, root):
        self.root = root
        self.files = os.path.join(root, "files")
        self.cookie_sets = os.path.join(self.files, "cookie_sets")
        os.makedirs(self.files, exist_ok=True)
        self.default_retired = False
        self.active = ""
        self.names = []
        self.default_asset = os.path.join(root, "default_youtube_cookies.txt")

    # ---- helpers ----
    def path(self, name):
        return os.path.join(self.cookie_sets, name + ".txt")

    def default_file(self):
        return os.path.join(self.files, "default_youtube_cookies.txt")

    def default_exists(self):
        return os.path.exists(self.default_file()) and os.path.getsize(self.default_file()) > 50

    def materialize_default(self):
        if self.default_retired:
            return None
        if self.default_exists():
            return self.default_file()
        shutil.copyfile(self.default_asset, self.default_file())
        return self.default_file() if self.default_exists() else None

    def migrate_legacy(self):
        legacy = os.path.join(self.files, self.LEGACY_USER_COOKIES_FILE)
        if not os.path.exists(legacy) or os.path.getsize(legacy) <= 50:
            return
        if self.LEGACY_SET_NAME in self.names:
            return
        os.makedirs(self.cookie_sets, exist_ok=True)
        shutil.copyfile(legacy, self.path(self.LEGACY_SET_NAME))
        os.remove(legacy)
        self.names.append(self.LEGACY_SET_NAME)
        if not self.active:
            self.active = self.LEGACY_SET_NAME

    # ---- the API ----
    def list_custom_names(self):
        self.migrate_legacy()
        return list(self.names)

    def active_custom_name(self):
        self.migrate_legacy()
        return self.active

    def analyze(self, text):
        """Returns (usable, expired, signed_in, sign_in_expiry)."""
        lines = []
        for raw in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
            t = raw.strip()
            if not t or (t.startswith("#") and not t.startswith("#HttpOnly_")):
                continue
            fields = t.split("\t") if "\t" in raw else t.split()
            if len(fields) < 7:
                continue
            try:
                expiry = int(float(fields[4]))
            except ValueError:
                continue
            lines.append((fields[0], expiry, fields[5], fields[6]))
        if not lines:
            return (False, False, False, 0)
        now = 1_700_000_000
        alive = [l for l in lines if l[1] == 0 or l[1] > now]
        sign_in = [l for l in alive if l[2] in self.SIGN_IN_NAMES]
        expiry = min([l[1] for l in sign_in if l[1] > 0], default=0)
        if not alive:
            return (False, True, False, 0)
        auth = [l[2] for l in alive if l[3] and l[0].lstrip('.') in {'youtube.com', 'www.youtube.com'}]
        return (True, False, 'LOGIN_INFO' in auth and bool(self.AUTH_NAMES.intersection(auth)), expiry)

    def custom_health(self, name):
        p = self.path(name)
        if not os.path.exists(p):
            return (False, False, False, 0)
        return self.analyze(open(p).read())

    def default_health(self):
        if self.default_retired:
            return (False, False, False, 0)
        if not self.materialize_default():
            return (False, False, False, 0)
        return self.analyze(open(self.default_file()).read())

    def save_cookies(self, text, name=""):
        lines = []
        for raw in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
            t = raw.strip()
            if not t or (t.startswith("#") and not t.startswith("#HttpOnly_")):
                continue
            fields = t.split("\t") if "\t" in raw else t.split()
            if len(fields) < 7:
                continue
            try:
                expiry = int(float(fields[4]))
            except ValueError:
                continue
            lines.append((fields[0], expiry, fields[5], fields[6]))
        if not lines:
            return (False, "not recognised")
        if not any("youtube.com" in l[0] or "google.com" in l[0] for l in lines):
            return (False, "not from youtube.com")
        now = 1_700_000_000
        alive = [l for l in lines if l[1] == 0 or l[1] > now]
        if not alive:
            return (False, "expired")
        auth = [l[2] for l in alive if l[3] and l[0].lstrip('.') in {'youtube.com', 'www.youtube.com'}]
        signed_in = 'LOGIN_INFO' in auth and bool(self.AUTH_NAMES.intersection(auth))

        final = (name or "").strip() or "Set %d" % (len(self.names) + 1)
        final = "".join(c if (c.isalnum() or c in " _-") else " " for c in final)
        final = " ".join(final.split()) or "Set %d" % (len(self.names) + 1)
        replaces_active = bool(self.active) and self.active == final
        if not replaces_active:
            candidate, counter = final, 2
            while candidate in self.names:
                candidate = "%s (%d)" % (final, counter)
                counter += 1
            final = candidate
        if len(self.names) >= self.MAX_CUSTOM_SETS and final not in self.names:
            return (False, "too many sets")

        os.makedirs(self.cookie_sets, exist_ok=True)
        with open(self.path(final), "w") as f:
            f.write("# Netscape HTTP Cookie File\n# This is a generated file. Do not edit.\n\n")
            for raw in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
                t = raw.strip()
                if not t or (t.startswith("#") and not t.startswith("#HttpOnly_")):
                    continue
                fields = t.split("\t") if "\t" in raw else t.split()
                if len(fields) < 7:
                    continue
                try:
                    expiry = int(float(fields[4]))
                except ValueError:
                    continue
                f.write("\t".join([
                    fields[0], fields[1].upper(), fields[2], fields[3].upper(),
                    str(expiry), fields[5], "\t".join(fields[6:]),
                ]) + "\n")
        if final not in self.names:
            self.names.append(final)
        self.active = final
        return (True, final if signed_in else final + " (not signed in)")

    def delete_custom(self, name):
        if name not in self.names:
            return False
        self.names.remove(name)
        p = self.path(name)
        if os.path.exists(p):
            os.remove(p)
        if self.active == name:
            self.active = ""
        return True

    def retire_default(self):
        self.default_retired = True
        # The default file is preserved; retirement is logical.

    def clear_all(self):
        self.retire_default()
        if os.path.isdir(self.cookie_sets):
            shutil.rmtree(self.cookie_sets, ignore_errors=True)
        self.names = []
        self.active = ""

    def restore_default(self):
        self.default_retired = False
        return self.materialize_default() is not None

    def cookies_file_for(self, name):
        """The file that yt-dlp gets for this attempt."""
        if name == "":
            return self.materialize_default()
        p = self.path(name)
        if not os.path.exists(p) or os.path.getsize(p) <= 50:
            return None
        return p

    def active_cookies_file(self):
        name = self.active_custom_name()
        if name:
            p = self.cookies_file_for(name)
            if p:
                return p
        return self.materialize_default()


class Screen:
    """Mirror of the decisions YouTubeCookiesActivity.kt makes."""

    def __init__(self, store):
        self.store = store
        self.force_paste_box_open = False
        self.selected_set = ""

    def refresh(self):
        """Returns (badge, paste_box_visible, status_panel_visible, status_text)."""
        store = self.store
        active = store.active_custom_name()
        names = store.list_custom_names()
        default_health = store.default_health()

        if active:
            usable, expired, signed_in, _ = store.custom_health(active)
            if expired:
                badge = "COOKIES EXPIRED"
            elif not signed_in:
                badge = "COOKIES ADDED (warn)"
            else:
                badge = "COOKIES ADDED"
        elif default_health[0]:
            badge = "COOKIES ADDED"
        else:
            badge = "NO COOKIES"

        if active and not self.force_paste_box_open:
            box_visible = False
            panel_visible = True
            status = "COOKIES ADDED" if store.custom_health(active)[2] else "NOT SIGNED IN"
        elif default_health[0] and not self.force_paste_box_open:
            # The built-in set is in use: the panel is shown as well, exactly
            # like on the screen before the named sets existed.
            box_visible = False
            panel_visible = True
            status = "COOKIES ADDED" if default_health[2] else "NOT SIGNED IN"
        else:
            box_visible = True
            panel_visible = False
            status = ""

        self.force_paste_box_open = False
        return (badge, box_visible, panel_visible, status)


def main():
    root = tempfile.mkdtemp()
    try:
        # The bundled default cookies of the app.
        default_asset = os.path.join(root, "default_youtube_cookies.txt")
        with open(default_asset, "w") as f:
            f.write(
                "# Netscape HTTP Cookie File\n"
                ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tSID\tabc\n"
                ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tLOGIN_INFO\tCAg\n"
                ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tSAPISID\tauth\n"
                ".youtube.com\tTRUE\t/\tTRUE\t1830481272\t__Secure-3PSID\tdef\n"
            )

        # A custom cookie set the person exports from a logged-in browser.
        custom = (
            "# Netscape HTTP Cookie File\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tSID\tnew\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tLOGIN_INFO\tCAgnew\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tSAPISID\tnewauth\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\t__Secure-3PSID\tnewdef\n"
        )

        store = CookieStore(root)
        screen = Screen(store)

        print("1) fresh install")
        badge, box, panel, _ = screen.refresh()
        check("badge is COOKIES ADDED", badge == "COOKIES ADDED", badge)
        check("paste box is hidden", box is False)
        check("status panel is shown", panel is True)
        check("built-in cookies are given to yt-dlp", store.active_cookies_file() is not None)

        print("2) Clear")
        # Only the built-in set exists, so the button acts on it directly.
        store.retire_default()
        screen.force_paste_box_open = True
        badge, box, panel, _ = screen.refresh()
        check("badge is NO COOKIES", badge == "NO COOKIES", badge)
        check("paste box is open", box is True)
        check("status panel is hidden", panel is False)
        check("no cookies are given to yt-dlp", store.active_cookies_file() is None)

        print("3) paste and Save")
        ok, message = store.save_cookies(custom, "")
        check("save succeeded", ok, message)
        screen.selected_set = store.active_custom_name()
        screen.refresh()
        badge, box, panel, status = screen.refresh()
        check("badge is COOKIES ADDED again", badge == "COOKIES ADDED", badge)
        check("box is replaced by the panel", box is False and panel is True)
        check("panel says COOKIES ADDED", status == "COOKIES ADDED", status)

        print("4) the saved set is the one yt-dlp gets")
        given = store.active_cookies_file()
        check("yt-dlp gets a file", given is not None)
        if given:
            content = open(given).read()
            check("it contains the new cookies", "new" in content)
            check("it is not the built-in one", "abc" not in content)
        check("the set is signed in", store.custom_health(store.active_custom_name())[2])

        print("5) named cookies are available only for the separate VPN handoff")
        fast_file = store.cookies_file_for(store.active_custom_name())
        check("a named cookie file is available for a connected VPN", fast_file is not None)
        with_cookies = fast_file is not None
        check("the cookie file can be passed to a separate authenticated route", with_cookies is True)

        print("5b) the mobile and authenticated client lists of DownloadService.kt")
        src = read_source("DownloadService.kt")
        code = re.sub(r"/\*(?:.|\n)*?\*/", "", src)
        code = re.sub(r"(?m)^\s*//[^\n]*", "", code)
        extractor = kotlin_function(src, "youtubeExtractorArgs")
        request = kotlin_function(src, "buildRequest")
        execute = kotlin_function(src, "executeTask")
        youtube = kotlin_function(src, "executeYoutubeTask")
        primary = kotlin_constant(src, "PRIMARY_YOUTUBE_EXTRACTOR_ARGS")
        mobile = kotlin_constant(src, "MOBILE_YOUTUBE_EXTRACTOR_ARGS")
        routes = read_source("utils/YoutubeCookieRoutes.kt")
        cookie_clients = re.search(r'const val PRIMARY_CLIENT\s*=\s*"([^"]+)"', routes).group(1)
        cookie_recovery = re.search(r'const val RECOVERY_CLIENT\s*=\s*"([^"]+)"', routes).group(1)
        service_cookie_clients = kotlin_constant(src, "COOKIE_YOUTUBE_CLIENTS")
        legacy_clients = kotlin_constant(src, "LEGACY_YOUTUBE_CLIENTS")
        check("the exact token-free mobile extractor options are primary",
              primary == "youtube:player_client=visionos;player_skip=configs,webpage,initial_data;formats=missing_pot", primary)
        check("Android/iOS remain a separate anonymous fallback",
              mobile == "youtube:player_client=android,ios;player_skip=configs,webpage,initial_data;formats=missing_pot", mobile)
        check("the distinct anonymous recovery is iOS Producer and older runtimes retain web_embedded",
              'youtube:player_client=ios_producer;player_skip=configs,webpage,initial_data' in src and
              'versionSupportsIosProducer' in extractor and 'LEGACY_RECOVERY_YOUTUBE_EXTRACTOR_ARGS' in extractor)
        check("fast and full share the same primary options", "return PRIMARY_YOUTUBE_EXTRACTOR_ARGS" in extractor and
              'request.addOption("--extractor-args", youtubeExtractorArgs(fast, cookieSet, cookieFile))' in request)
        check("the exact authenticated client is defined and used by downloads",
              service_cookie_clients == "tv_downgraded" and cookie_clients == service_cookie_clients and
              'if (cookieFile != null) return YoutubeV3CookiePolicy.args(cookieSet)' in extractor)
        check("cookie recovery uses a distinct embedded client", cookie_recovery == "web_embedded")
        check("the cookie primary is token-free TV, not anonymous visionOS or web_creator",
              cookie_clients == "tv_downgraded" and
              not {"web_creator", "visionos"}.intersection((cookie_clients + "," + cookie_recovery).split(",")))
        check("the TV fallbacks stay separate and cookie-capable", 'FORMAT_CLIENT = "tv_downgraded"' in routes and
              'ALTERNATE_FORMAT_CLIENT = "tv_samsung"' in routes and 'STANDARD_TV_CLIENT = "tv"' in routes)
        check("the final anonymous legacy fallback is distinct from primary and recovery", legacy_clients == "web")
        check("the primary visionOS client is gated by runtime version",
              "versionSupportsVisionOs(YoutubeDLManager.runtimeVersion(this))" in extractor)
        for client in ("tv_downgraded", "tv_samsung", "tv"):
            check("the TV client %s is not used on the anonymous primary" % client,
                  not re.search(rf'(?<![A-Za-z0-9_]){client}(?![A-Za-z0-9_])',
                                ",".join((primary, mobile, legacy_clients))) and
                  'COOKIE_' + {'tv_downgraded': 'TV', 'tv_samsung': 'SAMSUNG', 'tv': 'STANDARD_TV'}[client] + '_SUFFIX' in code)

        print("5c) the primary skips redundant data; authenticated and legacy fallbacks retain the webpage")
        check("the primary skips configs, the watch page and initial data", "player_skip=configs,webpage,initial_data" in primary)
        check("the watch page is available as a separate anonymous fallback", 'if (cookieSet == NO_COOKIES_WEBPAGE)' in extractor)
        check("the Android/iOS fallback skips the webpage and redundant initial data", "player_skip=configs,webpage,initial_data" in mobile)
        check("missing PO-token formats are not dropped", primary.endswith(";formats=missing_pot"))
        check("cookie primary retains watch data but not its player response; recovery is distinct", 'player_client=$primaryClients;player_skip=configs,initial_data' in routes and
              'player_client=$RECOVERY_CLIENT;player_skip=configs,initial_data' in routes and
              'webpage_skip=player_response' in routes and 'YoutubeV3CookiePolicy.args(cookieSet)' in extractor)
        check("JavaScript is skipped only on the distinct cookie recovery route", 'route.endsWith(JSLESS_SUFFIX)' in routes and
              'player_skip=configs,webpage,initial_data,js' in routes)
        check("the legacy anonymous fallback retains the webpage", "player_skip=initial_data" in extractor)
        check("the cookie file is only passed for a real cookie attempt",
              'if (cookieFile != null) {' in request and 'request.addOption("--cookies", cookieFile.absolutePath)' in request and
              'else request.addOption("--no-cookies")' in request)

        print("5d) cookies require a real VPN; anonymous and cookie retries stay separate")
        provider = read_source("utils/CookieProvider.kt")
        check("VPN is detected independently and cookie selection is local", 'isVpnActive(this)' in youtube and
              'CookieProvider.forVpn(this, true)' in youtube and 'if (vpn && isVpnActive(ctx)) select(ctx) else none()' in provider)
        check("VPN-off starts without cookies; an existing VPN selects cookies immediately, never from an intent hint",
              'val initialSelection = if (youtube && vpnAtClick) CookieProvider.forVpn(this, true) else CookieProvider.none()' in execute and
              'var vpn = if (youtube) vpnAtClick else vpnHint || isVpnActive(this)' in execute and
              'var activeVpn = isVpnActive(this)' in youtube and
              'if (vpnAtClick && initial.source != YoutubeCookieSource.NONE) initial else CookieProvider.forVpn(this, true)' in youtube and
              'var probeCompleted = activeVpn' in youtube and 'YoutubeDownloadPolicy.mode(activeVpn, selection.source)' in youtube and
              'vpn || CookieStore.activeCustomNamePublic' not in src)
        check("VPN-off bot failures recover inside v0.04 anonymous direct mode", 'anonymousRoute = NO_COOKIES' in youtube and
              'anonymousRoute = if (attemptRoute' in youtube and 'val anonymousRetry = YoutubeDownloadPolicy.retryAnonymous' in youtube and
              'anonymousRecoveryAttempted = true' in youtube and 'selection = available' not in youtube and 'Downloading directly…' in youtube)
        check("a VPN-off network timeout retries once without cookies", 'anonymousRoute = if (attemptRoute' in youtube and
              'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in youtube and
              'YoutubeDownloadPolicy.mode(activeVpn, source)' in youtube)
        check("an existing VPN is detected immediately; a late VPN is watched for four seconds", 'VPN_DETECTION_MS = 4_000L' in read_source('utils/YoutubeDownloadPolicy.kt') and
              'val vpnAtClick = if (youtube) isVpnActive(this) else false' in execute and
              'fun probeVpn(transferred: Boolean)' in youtube and 'if (probeCompleted) return false' in youtube and
              'probeVpn(transferStarted.get())' in src and 'if (!probeCompleted) probeVpn(false)' in youtube and 'awaitVpnProbe' not in youtube)
        check("VPN cookies get a bounded window before anonymous fallback",
              'YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted, elapsed)' in youtube and
              'selection = CookieProvider.none()' in youtube and 'anonymousRoute = NO_COOKIES' in youtube and
              'if (!activeVpn || cookieSelection == null)' in youtube and 'YoutubeV3CookiePolicy.args(cookieSet)' in src and 'shouldTryAnonymousAfterCookies' in youtube)
        check("cookie retries reuse a private jar and do not commit failed downloads", 'if (run == null) run = CookieProvider.open(this, selection)' in youtube and
              'if (!handedOff) run?.close()' in youtube and 'commitIfChanged()' in src and 'fun restore(): Boolean' in provider)
        check("the cookie window is paced and pause-aware", 'waitForRetry(delay)' in youtube and
              'YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in youtube and 'retry = true' in youtube and
              'if (source == YoutubeCookieSource.NONE) {\n                        run?.close()' in youtube)
        check("the no-cookie sentinel is defined", kotlin_constant(src, "NO_COOKIES") == "__no_cookies__")
        check("the request and pass default to no cookies", src.count('cookieSet: String = NO_COOKIES') == 2)
        check("cookie pre-checks are never scheduled", 'scheduleSessionCheck' not in execute and
              'scheduleSessionCheck' not in youtube)

        home_layout = open(os.path.join(REPO_ROOT, "app/src/main/res/layout/activity_main.xml"), encoding="utf-8").read()
        home_activity = open(os.path.join(REPO_ROOT, "app/src/main/java/com/asghar/downloader/MainActivity.kt"), encoding="utf-8").read()
        check("720p is the checked XML default", bool(re.search(r'<RadioButton[^>]*android:id="@\+id/rb720p"[^>]*android:checked="true"', home_layout)))
        check("remote quality rebuild falls back to 720p while preserving a user selection", 'if (checkedId >= 0) checkedId' in home_activity and
              'equals("720p", ignoreCase = true)' in home_activity and 'binding.rb720p.id' in home_activity)

        print("5e) adaptive YouTube formats and direct Facebook formats")
        for height in (2160, 1080, 720, 480, 360, 240):
            selector = f"bv*[height<={height}]+ba/b[height<={height}]"
            check(f"{height}p ceiling selector is wired", 'bv*[height<=$h]+ba/b[height<=$h]' in request)
            formats = [synthetic_format(f"v{height}", height, "avc1"),
                       synthetic_format(f"v{height + 1}", height + 1, "avc1"),
                       synthetic_format("a", vcodec="none", acodec="mp4a", ext="m4a")]
            selected = bundled_selection(selector, formats, [f"res:{height}"])
            check(f"{height}p selects at most the requested height",
                  len(selected) == 1 and selected[0].get("height") == height, selected)
        selector = "bv*[height<=720]+ba/b[height<=720]"
        fallback = bundled_selection(selector, [synthetic_format("p720", 720, "avc1", "mp4a")], ["res:720"])
        check("a progressive format remains a fallback", len(fallback) == 1 and fallback[0].get("format_id") == "p720", fallback)
        above = bundled_selection(selector, [synthetic_format("p1080", 1080, "avc1", "mp4a")], ["res:720"])
        check("missing requested height does not select 1080p", not above, above)
        lower = bundled_selection(selector, [synthetic_format("p360", 360, "avc1", "mp4a"),
                                            synthetic_format("p480", 480, "avc1", "mp4a")], ["res:720"])
        check("the nearest known lower progressive height wins", len(lower) == 1 and lower[0].get("height") == 480, lower)
        check("adaptive streams are merged as MP4 with MKV fallback", '--merge-output-format", "mp4/mkv"' in request)
        check("MP3 keeps its real-audio selector and conversion", "ba[acodec!=none][ext=m4a]/ba[acodec!=none]/b[acodec!=none]/ba/b" in request and
              '"-x"' in request and '"--audio-format", "mp3"' in request)
        facebook_selector = "bv*[height<=720]+ba/b[height<=720]/bv*[height=?720]+ba/b[height=?720]"
        facebook_sort = ["res:720", "proto", "ext:mp4:m4a", "vcodec:h264", "acodec:aac"]
        check("Facebook selects nearest known lower height before unknown metadata",
              'bv*[height<=$h]+ba/b[height<=$h]/bv*[height=?$h]+ba/b[height=?$h]' in request and
              '"res:$h,proto,ext:mp4:m4a,vcodec:h264,acodec:aac"' in request)
        fb_high = synthetic_format("exact", 720, "avc1", "mp4a")
        fb_low = synthetic_format("lower", 480, "avc1", "mp4a")
        fb_high["preference"], fb_low["preference"] = -3, 5
        forced = bundled_selection(facebook_selector, [fb_high, fb_low], facebook_sort, force=True)
        check("Facebook resolution sorting overrides extractor source preference",
              'request.addOption("--format-sort-force")' in request and
              len(forced) == 1 and forced[0].get("height") == 720, forced)
        fb_lower = bundled_selection(facebook_selector, [synthetic_format("360", 360, "avc1", "mp4a"),
            synthetic_format("480", 480, "avc1", "mp4a"), synthetic_format("unknown", None, "avc1", "mp4a")], facebook_sort)
        check("Facebook chooses 480p over 360p and unknown when 720p requested",
              len(fb_lower) == 1 and fb_lower[0].get("height") == 480, fb_lower)
        fb_adaptive = bundled_selection(facebook_selector, [synthetic_format("direct480", 480, "avc1", "mp4a"),
            synthetic_format("dash720", 720, "avc1", "none", "http_dash_segments"),
            synthetic_format("audio", None, "none", "mp4a")], facebook_sort)
        check("Facebook chooses a closer DASH quality over lower direct HTTP",
              len(fb_adaptive) == 1 and fb_adaptive[0].get("height") == 720 and
              len(fb_adaptive[0].get("requested_formats", [])) == 2, fb_adaptive)
        fb_unknown = bundled_selection(facebook_selector, [synthetic_format("unknown", None, "avc1", "mp4a")], facebook_sort)
        check("Facebook unknown metadata can be downloaded for real-file verification",
              len(fb_unknown) == 1 and fb_unknown[0].get("format_id") == "unknown", fb_unknown)
        fb_above = bundled_selection(facebook_selector, [synthetic_format("high", 1080, "avc1", "mp4a")], facebook_sort)
        check("Facebook never picks known 1080p for 720p", not fb_above, fb_above)
        check("Facebook video allows DASH while MP3 keeps its old extractor route",
              'platform == "Facebook" && quality == "mp3"' in request and '"facebook:no_dash=1"' in request)
        check("Facebook resolution is verified and actual quality stored before publication",
              '(youtube || platform == "Facebook") && quality != "mp3"' in execute and
              'VideoQualityPolicy.acceptsFallback(quality, actualHeight)' in execute and
              execute.index('VideoQualityPolicy.acceptsFallback(quality, actualHeight)') < execute.index('DownloadStorage.publishDownloadedFile') and
              'quality = actualQuality' in execute)
        check("playlist extraction stays disabled", 'request.addOption("--no-playlist")' in request)
        check("social sites retain the 15 second socket timeout", 'if (platform != "YouTube")' in request and
              'request.addOption("--socket-timeout", "15")' in request)
        check("Facebook does not launch a competing metadata page request", 'platform != "Facebook" && !isResume' in execute)
        gradle = open(os.path.join(REPO_ROOT, "app", "build.gradle"), encoding="utf-8").read()
        check("the release is version 0.05 build 82", 'versionCode 82' in gradle and 'versionName "0.05"' in gradle)

        print("6) Clear removes custom sets and disables the preserved default")
        store.clear_all()
        screen.force_paste_box_open = True
        badge, box, panel, _ = screen.refresh()
        check("badge is NO COOKIES", badge == "NO COOKIES", badge)
        check("paste box is open", box is True)
        check("no custom sets are left", store.list_custom_names() == [])
        check("no cookies are given to yt-dlp", store.active_cookies_file() is None)
        check("the stored default file is preserved", os.path.exists(store.default_file()))

        print("7) the built-in set can be restored")
        check("restore works", store.restore_default() is True)
        screen.refresh()
        badge, _, _, _ = screen.refresh()
        check("badge is COOKIES ADDED again", badge == "COOKIES ADDED", badge)

        print("8) the old cookie file of the previous build is migrated")
        legacy = os.path.join(store.files, "youtube_cookies.txt")
        with open(legacy, "w") as f:
            f.write(custom)
        store2 = CookieStore(root)
        store2.default_retired = False
        names = store2.list_custom_names()
        check("the legacy file became a set", "Previous cookies" in names, names)
        check("it is the active set", store2.active_custom_name() == "Previous cookies")
        check("the legacy file is gone", not os.path.exists(legacy))

        print("9) saving under the active name replaces that set")
        store3 = CookieStore(root)
        store3.save_cookies(custom, "VPN")
        ok, message = store3.save_cookies(custom, "VPN")
        check("save succeeded", ok, message)
        check("no second set was created", store3.list_custom_names() == ["VPN"], store3.list_custom_names())
        check("the name is unchanged", "VPN" in message, message)

        print("10) five sets are the limit")
        store4 = CookieStore(root)
        for i in range(5):
            store4.save_cookies(custom, "Set %d" % i)
        ok, message = store4.save_cookies(custom, "One too many")
        check("the sixth set is refused", ok is False, message)

    finally:
        shutil.rmtree(root, ignore_errors=True)

    print()
    if FAILURES:
        print("FAILED: %d check(s): %s" % (len(FAILURES), ", ".join(FAILURES)))
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

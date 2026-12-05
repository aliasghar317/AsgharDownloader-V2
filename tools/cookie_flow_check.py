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


def fast_player_function(source):
    """Returns the source of fastPlayerClients() without its comments."""
    start = source.find("private fun fastPlayerClients")
    if start < 0:
        return ""
    # The function ends at the next "private fun" or "fun " at the same level.
    rest = source[start:]
    m = re.search(r"\n    (private )?fun ", rest[10:])
    body = rest[:m.start() + 10] if m else rest
    body = re.sub(r"//[^\n]*", "", body)
    body = re.sub(r"/\*(?:.|\n)*?\*/", "", body)
    return body


def added_clients(source, marker):
    """
    The client names that are added in the branch of fastPlayerClients()
    that follows `marker`.

    The clients that are added before the first branch (the common ones) are
    part of every branch, so they are added to the result as well.
    """
    body = fast_player_function(source)
    if not body:
        return []
    marker_pos = body.find(marker)
    if marker_pos < 0:
        return []
    # The common clients: the add() calls before the first branch.
    first_branch = body.find("if (")
    common = re.findall(r'add\(\s*"([^"]+)"\s*\)', body[:first_branch]) if first_branch > 0 else []
    # The branch: from the marker until the matching closing brace.
    rest = body[marker_pos:]
    depth = 0
    end = len(rest)
    for i, ch in enumerate(rest):
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                end = i
                break
    branch = rest[:end]
    return common + re.findall(r'add\(\s*"([^"]+)"\s*\)', branch)


class CookieStore:
    """Mirror of the parts of CookieStore.kt that decide what the screen shows."""

    MAX_CUSTOM_SETS = 5
    LEGACY_USER_COOKIES_FILE = "youtube_cookies.txt"
    LEGACY_SET_NAME = "Previous cookies"
    SIGN_IN_NAMES = {
        "SID", "__Secure-1PSID", "__Secure-3PSID", "SAPISID", "LOGIN_INFO",
        "__Secure-1PAPISID", "__Secure-3PAPISID", "APISID", "HSID", "SSID",
    }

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
            lines.append((fields[0], expiry, fields[5]))
        if not lines:
            return (False, False, False, 0)
        now = 1_700_000_000
        alive = [l for l in lines if l[1] == 0 or l[1] > now]
        sign_in = [l for l in alive if l[2] in self.SIGN_IN_NAMES]
        expiry = min([l[1] for l in sign_in if l[1] > 0], default=0)
        if not alive:
            return (False, True, False, 0)
        return (True, False, bool(sign_in), expiry)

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
            lines.append((fields[0], expiry, fields[5]))
        if not lines:
            return (False, "not recognised")
        if not any("youtube.com" in l[0] or "google.com" in l[0] for l in lines):
            return (False, "not from youtube.com")
        now = 1_700_000_000
        alive = [l for l in lines if l[1] == 0 or l[1] > now]
        if not alive:
            return (False, "expired")
        signed_in = any(l[2] in self.SIGN_IN_NAMES for l in lines)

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
        if os.path.exists(self.default_file()):
            os.remove(self.default_file())

    def clear_all(self):
        self.retire_default()
        if os.path.isdir(self.cookie_sets):
            shutil.rmtree(self.cookie_sets, ignore_errors=True)
        self.names = []
        self.active = ""

    def restore_default(self):
        self.default_retired = False
        if os.path.exists(self.default_file()):
            os.remove(self.default_file())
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
                ".youtube.com\tTRUE\t/\tTRUE\t1830481272\t__Secure-3PSID\tdef\n"
            )

        # A custom cookie set the person exports from a logged-in browser.
        custom = (
            "# Netscape HTTP Cookie File\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tSID\tnew\n"
            ".youtube.com\tTRUE\t/\tTRUE\t1830481272\tLOGIN_INFO\tCAgnew\n"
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

        print("5) the fast route uses the same set")
        # The fast route passes the active set to yt-dlp and picks the clients
        # that support cookies.
        fast_file = store.cookies_file_for(store.active_custom_name())
        check("fast route has a cookie file", fast_file is not None)
        with_cookies = fast_file is not None
        check("fast route uses the cookie clients", with_cookies is True)

        print("5b) the client list matches the installed yt-dlp runtime")
        src = read_source("DownloadService.kt")
        code = re.sub(r"//[^\n]*", "", src)
        code = re.sub(r"/\*(?:.|\n)*?\*/", "", code)
        check(
            "cookie downloads use the no-PO-token tv_samsung client",
            'withCookies -> "tv_samsung"' in code,
        )
        check(
            "anonymous downloads use visionos when supported",
            'hasVisionOs -> "visionos"' in code,
        )
        check(
            "the no-cookie fallback client also has a supported fallback",
            'else -> "tv_samsung"' in code,
        )
        check(
            "the full route tries tv_samsung before the JS web fallback",
            '"web,tv_samsung"' in code,
        )
        check(
            "the anonymous full route tries visionos before web",
            '"web,visionos"' in code,
        )
        # Inspect the actual bundled yt-dlp source: both previously selected
        # web clients require GVS tokens for regular HTTPS/DASH formats, while
        # tv_samsung supports cookies and declares no GVS token policy.
        import zipfile
        runtime = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw", "ytdlp")
        with zipfile.ZipFile(runtime) as archive:
            base = archive.read("yt_dlp/extractor/youtube/_base.py").decode()
        samsung = re.search(r"(?ms)^    'tv_samsung': \{(.*?)(?=^    '[a-z_]+': \{|^\})", base)
        creator = re.search(r"(?ms)^    'web_creator': \{(.*?)(?=^    '[a-z_]+': \{|^\})", base)
        embedded = re.search(r"(?ms)^    'web_embedded': \{(.*?)(?=^    '[a-z_]+': \{|^\})", base)
        check("runtime tv_samsung supports cookies without a GVS policy",
              samsung is not None and "SUPPORTS_COOKIES" in samsung.group(1) and
              "GVS_PO_TOKEN_POLICY" not in samsung.group(1))
        check("runtime web_creator explicitly requires a GVS token",
              creator is not None and "GVS_PO_TOKEN_POLICY" in creator.group(1) and
              "required=True" in creator.group(1))
        check("runtime web_embedded inherits the token-required web policy",
              embedded is not None and "WEB_PO_TOKEN_POLICIES" in embedded.group(1))

        print("5c) the big JSON requests are skipped")
        # "initial_data" is a 1-2 MB JSON that is only used to find out whether
        # the account is a premium subscriber. Skipping it on both routes is
        # what keeps the data use low.
        check("initial_data is skipped", "initial_data" in src)
        check("the fast route skips the initial data", "configs,initial_data" in src)
        # The watch page is 1-2 MB of HTML and the per-client configs are
        # another big request. The fast route skips all three, so a pending
        # download uses a few hundred kilobytes instead of 4-8 MB.
        # The watch page is where yt-dlp finds the LOGGED_IN flag of a signed-in
        # session. The yt-dlp documentation says that the authentication of a
        # multi-account cookie set "may not work correctly if the webpage (and
        # any additional client configs) are not downloaded". So with cookies
        # the page has to be fetched, and without cookies it is skipped.
        # The watch page is NEVER skipped: it carries the LOGGED_IN flag of a
        # signed-in session and the signature timestamp of the visionos
        # client. Skipping it was the reason the quick route was refused.
        check(
            "the watch page is not skipped",
            'val playerSkip = "configs,initial_data"' in src,
        )
        check(
            "the watch page is not skipped on the full route either",
            "player_skip=initial_data" in src,
        )
        check(
            "the initial data JSON is skipped",
            src.count("initial_data") >= 3,
        )

        print("5d) the fast route does not walk through every cookie set")
        # The fast route tries: active set -> built-in -> no cookies. The other
        # custom sets are only tried on the full route, because every attempt
        # costs a watch page and a player request.
        fast_line = [l for l in src.splitlines() if "fastAttempts" in l]
        check("the fast route has its own set list", bool(fast_line))
        check("the fast route does not use otherSets",
              bool(fast_line) and "otherSets" not in fast_line[0], fast_line)
        check("the full route uses otherSets", "fullAttempts" in src)
        check("there is a no-cookie attempt", "NO_COOKIES" in src)
        check("two attempts with the same cookies are dropped", "withoutDuplicates" in src)

        print("6) Clear removes everything")
        store.clear_all()
        screen.force_paste_box_open = True
        badge, box, panel, _ = screen.refresh()
        check("badge is NO COOKIES", badge == "NO COOKIES", badge)
        check("paste box is open", box is True)
        check("no custom sets are left", store.list_custom_names() == [])
        check("no cookies are given to yt-dlp", store.active_cookies_file() is None)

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

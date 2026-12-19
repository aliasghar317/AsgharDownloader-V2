The APK bundles default_youtube_cookies.bin, an AES-GCM obfuscated cookie export.
This prevents casual reading, not extraction: the app must contain the decryption
material and an attacker can recover it. Treat bundled session cookies as exposed.
The Git history and older APKs may still contain previous plaintext exports.

To replace the default with a fresh Netscape export, keep the input outside the
repository and run from the repo root with JDK 17:

  java tools/DefaultCookieAsset.java encrypt /secure/path/cookies.txt app/src/main/assets/cookies/default_youtube_cookies.bin
  python3 tools/default_cookie_asset_check.py

Never commit the plaintext export. The app uses an app-private plaintext cookie
file while operating (and a temporary private file for yt-dlp); it is not protected
from a rooted device, debugging, backups, or code running with the app's privileges.
Custom cookie sets and VPN-off direct downloads keep their existing behavior.

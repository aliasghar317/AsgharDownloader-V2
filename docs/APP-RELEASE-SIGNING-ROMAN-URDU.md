# App ki permanent release signing

Android sirf usi package ko update karne deta hai jo pehle installed app ki
signing key se sign ho. Build 76 temporary CI debug key se bana tha; usi key ke
baghair naya APK uske upar install nahin hoga. APK se private key wapas nahin
nikalti. Nayi key future updates ko stable banayegi, purane mismatched builds
ko update nahin karegi. Backup ke baghair purani app uninstall na karen.

## Malik ki zimmedari

1. Apne private, bharosemand computer par Android Studio ke **Generate Signed
   Bundle / APK** se naya release keystore aur key banayen, ya pehle se mehfooz
   original release key istemal karen. Keystore aur passwords kisi chat ya
   public repository mein na bhejen. Inka offline secure backup rakhen; kho jane
   par us key se future updates sign nahin ho sakenge.
2. Certificate ka SHA-256 fingerprint `keytool -list -v -keystore FILE -alias
   ALIAS` se dekhen. Fingerprint public certificate ki pehchan hai, password
   nahin. Fingerprint ko apne secure record mein alag save karke confirm karen.
3. GitHub par **AsgharDownloader-V2 > Settings > Secrets and variables > Actions
   > New repository secret** mein ye paanch values khud add karen:
   - `ASGHAR_KEYSTORE_BASE64`: keystore file ki single-line Base64 encoding.
     Linux par `base64 -w 0 FILE`; macOS par `base64 -i FILE | tr -d '\n'`.
   - `ASGHAR_STORE_PASSWORD`: keystore password.
   - `ASGHAR_KEY_ALIAS`: signing key ka alias.
   - `ASGHAR_KEY_PASSWORD`: key password.
   - `ASGHAR_RELEASE_CERT_SHA256`: upar record kiya hua certificate fingerprint.

   In values ko kabhi chat mein na bhejen. Secrets repository ke trusted admins
   hi set karen. Apne original keystore ka backup sirf GitHub par na chhoren.
4. **Actions > Build > Run workflow** mein sirf trusted code/branch chunen,
   `signed_release` ko `true` karen. Agar workspace transfer chahiye to
   `transfer_apk` bhi `true` karen. Verify step fingerprint match na hone par
   release fail karega. Download se pehle verify karen ke workflow kamyab hai.
   `signed_release=false` wale APK sirf test hain; users ko distribute na karen.
5. Har agle release mein yahi keystore aur key rakhen aur `versionCode` barhayen.
   Key ya certificate pin baghair sochay na badlen. Fingerprint pin galti se
   wrong key lagne ka check hai, trusted admins se security boundary nahin.

GitHub Actions ka runner temporary hai. Keystore sirf explicitly requested signed
release ke waqt runner par banta hai aur job ke end par delete hota hai. Sirf
trusted branch se workflow run karen: us branch ka code secrets access kar sakta
hai. Pull request aur normal builds mein release secrets expose nahin hote.

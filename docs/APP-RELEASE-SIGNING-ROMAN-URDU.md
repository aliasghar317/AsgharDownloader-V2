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
4. Trusted `main` branch par push ke baad GitHub Actions khud signed release
   build karega. Manually banana ho to **Actions > Build > Run workflow** mein
   trusted branch chunen: `signed_release` ab default `true` hai. Workspace
   transfer ke liye `transfer_apk` bhi `true` kar sakte hain. Certificate,
   package name aur version verify honay ke baad hi release artifact banta hai.
   Pull-request aur `signed_release=false` builds test-only hain: distribute na
   karen. Sirf wahi branch run karen jis ke code par aap bharosa karte hain.
5. Fresh GitHub Build workflow ka run number use karke release ka version code
   automatic banta hai (run number + 1000), isliye Build 82 se bada hoga. Fail
   hone par purana run rerun karne ke bajaye **naya workflow run** shuru karen.
   Purani release ko nayi samajh kar install na karen; Android downgrade roke ga.
6. Automatic numbering sirf isi repository ke isi GitHub workflow ke liye hai.
   Termux, Android Studio, doosri repository ya naya workflow use karen to woh
   is counter se coordinate nahin karte. Unmein wahi key aur package rakhein,
   aur `ASGHAR_VERSION_CODE` ko installed release se bada integer set karen;
   kisi doosri jagah bani build se pehle version check karna zaroori hai.
   Workflow delete/recreate karne par run-number counter reset ho sakta hai;
   aisa karne se pehle numbering manually theek karni hogi. Apna same key,
   alias aur certificate pin kabhi baghair sochay na badlen.

GitHub Actions ka runner temporary hai. Keystore sirf signed release ke waqt
runner par banta hai aur job ke end par delete hota hai. Pull requests mein
release secrets expose nahin hote. GitHub Secrets repository ke trusted code
se istemal hote hain, isliye sirf trusted changes `main` mein merge karen ya
trusted branch se manual release run karen. Key aur passwords ka secure offline
backup rakhen; certificate pin trusted admins ke khilaf security boundary nahin.

Ye changes branch par test hone ke baad `main` mein merge hone par hi `main` ke
push par automatic chalenge. Phone par actual update test alag se karna hoga.

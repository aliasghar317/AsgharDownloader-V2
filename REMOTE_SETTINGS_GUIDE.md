# Live JSON settings ki guide

## Asal file kahan hai?

Live file public **AsgharDownloader-Settings** repo ki `main` branch mein hai:

https://github.com/aliasghar317/AsgharDownloader-Settings/blob/main/live-settings-v1.json

V2 repo mein jo isi naam ki file hai woh source aur tests ke liye reference copy
hai; use badalne se live app update nahin hoti. Settings repo public honi
chahiye. Usmein cookies, passwords, tokens ya koi private data kabhi na rakhen.

## GitHub par change kaise karen?

1. Upar wale link par apne GitHub account se jayen aur pencil/Edit dabayen.
2. Sirf jis value ko badalna hai woh badlen. Keys, quotes, commas, brackets
   aur `schema_version` ko baghair zaroorat na badlen.
3. `Commit changes` dabakar Settings repo ki `main` branch mein save karen.
4. Naye settings link wali app mein result check karen. App foreground mein
   takriban har minute check karti hai. Network ya GitHub cache se der ho
   sakti hai; kuch screens ya opening credit ke liye app dobara kholni pad
   sakti hai. Har device par foran update ki guarantee nahin hai.

JSON ghalat ya galat schema ki ho to app use reject karke aakhri valid cached
settings ya built-in defaults istemal karti hai. Purana `config-live` wala
`tools/settings.sh` publisher band hai; use live updates ke liye na chalayein.

## Text, size aur position

Misal:

```json
"download": {
  "text": "DOWNLOAD",
  "size_sp": null,
  "move_x_dp": 0,
  "move_y_dp": 0
}
```

- `text`: screen par dikhne wala likha hua text.
- `size_sp`: text size. `null` app ka responsive built-in size rakhta hai;
  number dena ho to 5 se 32 ke darmiyan den. Text fit karne ke liye app use
  chhota kar sakti hai. `built_in_size_sp` sirf maloomat hai, live control nahin.
- `move_x_dp`: negative se left, positive se right. Had -16 se +16 dp hai.
- `move_y_dp`: negative se upar, positive se neeche. Had -16 se +16 dp hai.

Har item ke paas ye saare controls nahin hain. Bohat lamba text ya bari size
frame se bahar ja sakti hai; phone par check karen. Button ke text ka offset
hamesha uski artwork ya touch area ko move nahin karta.

## Welcome dialog

`screens` -> `welcome_dialog` mein:

- `brand_first` aur `brand_second`: upar wale naam ke do hisse; size aur
  position ka control `brand_first` se dono par lagta hai.
- `banner`: Welcome banner ka text, size aur position.
- `greeting_prefix`, `greeting_first`, `greeting_second`: greeting ke hisse;
  `greeting_prefix` ka size aur position group par lagta hai.
- `message_line_1` aur `message_line_2`: message ki dono lines. Size pehli line
  ke `size_sp` se dono par lagta hai; position dono ki alag badal sakte hain.
- `button`: Get Started button ka text, size aur text ki position.

Lamba message do maujooda lines mein fit rakhen. Nayi line ya naya feature sirf
JSON key add karne se nahin banega; uske liye app mein support chahiye.

## Opening credit

`screens` -> `splash` -> `developer_credit` se opening credit ka `text`,
`size_sp`, `move_x_dp` aur `move_y_dp` badalte hain. Neeche line aur star ke
liye `credit_ornament` ka alag entry hai. Text ek line mein fit karna hota hai.

## Doosri settings

- `screens.downloads.download_starting`: download start hone ka confirmation.
- `screens.download_progress`: active download ke connection/status messages.
- `screens.download_status`: Starting, Downloading aur doosre status words.
- `screens.platforms`: platform ke displayed naam; URL pehchan nahin badalti.
- `dynamic_layouts`: kuch dynamic text ki size/position. Asal file size,
  counts, filename aur video resolution JSON se badal kar nahin dikhaye jaate.
- `dynamic_layouts.home_cookie_status`: home screen par Cookies: VPN Only aur
  isi jagah ke doosre cookie statuses ka size aur position. Text alag se
  `screens.cookies.default_active` aur `messages.cookies_vpn_only` mein hai.
- `dynamic_layouts.cookie_page_badge`, `cookie_page_default_state`,
  `cookie_page_status`, `cookie_page_status_detail`: cookies screen ke dynamic
  status ka layout; status ka sach ya health nahin badalta.
- `dynamic_layouts.downloads_cookie_status`, `downloads_build_info`,
  `downloads_crash_info`: Downloads screen ki dynamic lines ka layout.
- `dynamic_layouts.platform_page_title`, `video_item_title`,
  `video_item_quality`: platform screen aur video item ka layout.
- `dynamic_layouts.engine_date`: engine date ka style, asal date nahin.
- `dynamic_layouts.quality_dot_*`: quality indicator ki extra position.
- `messages`: supported messages ke text. ID/key wahi rakhen, value badlen.
- `cookie_instructions`: cookies screen ki instructions.
- `announcements`: message ya popup. Naya announcement dikhane ke liye naya
  `id` aur `show: true` istemal karen; shared link se kholne par popup dab
  sakta hai.
- `app_options.ytdlp.auto_on_metered` aur `auto_on_vpn`: automatic engine
  update ki network settings. Manual Update button alag hai.

Naye `dynamic_layouts` controls Build 82 ya baad mein (jab ye code release ho)
hi kaam karenge. Unhein Settings repo ki live JSON mein bhi copy karna hoga;
purani apps unknown entries ignore karengi. Existing remote text entries ko
mat hatayen ya do baar na likhen. Home ka cookie-status view move karne se uska
click target bhi move ho sakta hai; chhoti tabdeeli ke baad phone par check karen.

Artwork mein pehle se bani tasveer, system permission screens, OS ke dialogs,
buttons ki asli functionality aur har third-party message JSON se independently
control nahin hote. Har screen ya naya feature remotely editable nahin hai.
Agar support APK mein maujood nahin, naya APK install karna padta hai.

## APK aur cache ki zaroori baat

Naye settings link wali app mein online settings phone ki local cache mein
Android Keystore se encrypt hoti hain. Upgrade par purani readable cache tabhi
hatayi jaati hai jab encrypted copy successfully ban jaye. Agar Keystore kaam
na kare to valid nayi setting us session mein apply ho sakti hai, lekin agle
restart ke liye save na ho. Text screen par dikhate waqt memory mein readable
hota hai; yeh modified app ya privileged attacker ke khilaf 100% lock nahin.

Build 77 aur pehle wale APK purana V2 settings link use karte hain. V2 private
karne se pehle naye APK par live update test karen. App ki in-place update ke
liye signing key match honi chahiye; data backup ke baghair uninstall na karen.

package com.asghar.downloader

import android.Manifest
import android.content.Intent
import android.util.Log
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.asghar.downloader.databinding.ActivityMainBinding
import com.asghar.downloader.views.BrandTypefaces
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.utils.UiTextDefaults
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.EdgeToEdge
import com.asghar.downloader.utils.LiveTextStyler
import com.asghar.downloader.utils.LinkParser
import com.asghar.downloader.utils.SharedLinkParser
import com.asghar.downloader.utils.ClipboardVideoLinkParser
import com.asghar.downloader.utils.GalleryThumbnailFixer
import com.asghar.downloader.utils.YoutubeDLManager
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    /** The place of this screen in the list of those that want to know
     *  when new settings have arrived. */
    private var settingsListener: (() -> Unit)? = null
    private lateinit var binding: ActivityMainBinding
    private var engineReady = false
    private val liveTextStyler = LiveTextStyler()
    private var suppressSharePopups = false
    private var startupSplash: View? = null
    private var startupCredit: android.widget.TextView? = null
    private var startupOrnament: android.widget.TextView? = null
    private var startupAnnouncementsPending = false
    private var activityResumed = false

    /**
     * True while the tap on the button of the download is still being
     * answered, so that one tap starts one download.
     */
    private var downloadBusy = false

    // The engine is checked and updated on its own thread, so that the home
    // screen never waits for a download of 3 MB.
    private val engineExecutor = Executors.newSingleThreadExecutor()
    private val updateExecutor = Executors.newSingleThreadExecutor()

    // The date is read on its own thread. The update thread can be busy
    // for minutes with a download of 3 MB, and the date must not wait for
    // that.
    private val dateExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // True while an update of the engine is running, so that a second tap
    // does not start a second update.
    @Volatile
    private var updateRunning = false

    // The date of the engine, and the word that is written after it.
    //
    // The date is put on the screen again and again, because the engine
    // is written to the phone while the app is being prepared. The word
    // says whether the engine on the phone is the newest one, and it is
    // put back after the date every time, so that it does not get lost.
    //
    // The word can be anything: it comes from the settings file.
    @Volatile
    private var engineDate: String = ""

    @Volatile
    private var engineMarkWord: String = ""

    // The number of the build of the engine on the phone. It is only
    // shown when the engine on the phone is not the newest one, so that
    // the person can see how old it is.
    @Volatile
    private var engineBuild: String = ""

    // The date of the engine is looked at again from time to time. The
    // engine is written to the phone while the app is being prepared, so
    // the date is not known right at the start.
    private val dateRunnable = object : Runnable {
        override fun run() {
            refreshEngineDate()
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(binding.root)
        makeTheBarsTransparent()
        if (savedInstanceState == null) showStartupSplash()

        // The picture of the background is the ground of the screen, and
        // the words are put on the frames of that picture. Everything is
        // put in its place as soon as the screen has been measured.
        binding.homeRoot.post { applyHomeLayout() }
        binding.homeRoot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyHomeLayout()
        }
        // The picture of the background is measured twice: the first time
        // when the screen is laid out, and the second time when the bars
        // of the system have been given to the screen. The parts that are
        // drawn on top of the picture are told where the picture stands
        // every time, and not only the first time, so that the ring of
        // the chosen quality never stands on the edge of the screen.
        binding.homeBg.onPicturePlaced = {
            // The picture tells the screen when it has found its place.
            // The screen is put together then, because the places of the
            // words are counted from the picture. The picture only tells
            // this when its own size has changed, so the screen is not
            // put together again and again.
            applyHomeLayout()
            // The screen is put together once more after the screen of
            // the phone has been laid out, because where the picture
            // stands on the screen is only then the right one. Without
            // this second round the ring of the chosen quality can
            // stand a little to the left of the ring of the picture,
            // and the words can stand a little away from their frames.
            binding.homeRoot.post { applyHomeLayout() }
        }

        binding.btnDownload.setOnClickListener { onDownloadTapped() }
        // The date of the engine opens the cookies screen. The Update button
        // next to it does the update on its own - there is no menu in
        // between, one tap is enough.
        binding.tvYtDlpDate.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        binding.btnUpdateYtDlpMain.setOnClickListener { updateEngineManually() }
        binding.btnOpenCookies.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        // The addresses come from the settings file, so that they can be
        // changed without a new APK.
        binding.btnWhatsapp.setOnClickListener {
            openUrl(RemoteConfig.linkUrl(this, "whatsapp") ?: "https://wa.me/923093472919")
        }
        binding.tvWhatsappLabel.setOnClickListener { binding.btnWhatsapp.performClick() }

        binding.btnTelegram.setOnClickListener {
            openUrl(RemoteConfig.linkUrl(this, "telegram") ?: "https://t.me/FsOfFullMargin")
        }
        binding.tvTelegramLabel.setOnClickListener { binding.btnTelegram.performClick() }

        binding.btnDownloads.setOnClickListener {
            startActivity(Intent(this, MyDownloadsActivity::class.java))
        }
        binding.tvDownloadsLabel.setOnClickListener { binding.btnDownloads.performClick() }

        // The three round buttons give a small answer when they are
        // pressed, so that the finger sees that the tap was taken.
        installPressFeedback(binding.btnWhatsapp)
        installPressFeedback(binding.btnDownloads)
        installPressFeedback(binding.btnTelegram)
        // The settings are read again by hand when something must be there
        // right now. The app does it by itself every few hours as well.
        // The small "Updates" button that used to be at the bottom is gone.
        // The same work is done by holding the name of the app at the top,
        // so that there is only one button for the engine on the screen.
        binding.tvTitle.setOnLongClickListener {
            forceRemoteRefresh()
            true
        }
        // The dot of the chosen quality follows the choice that is made.
        binding.rgQuality.setOnCheckedChangeListener { _, checkedId ->
            syncQualitySelection()
        }

        binding.rb4k.tag = "4k"
        binding.rb1080p.tag = "1080p"
        binding.rb720p.tag = "720p"
        binding.rb480p.tag = "480p"
        binding.rb360p.tag = "360p"
        binding.rb240p.tag = "240p"
        binding.rbMp3.tag = "mp3"

        binding.etUrl.addTextChangedListener(object : android.text.TextWatcher {
            private var prevLen = 0

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                prevLen = s?.length ?: 0
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: android.text.Editable?) {
                val len = s?.length ?: 0
                if (len > 0 && (len - prevLen > 1 || prevLen == 0)) {
                    binding.etUrl.post {
                        if (binding.etUrl.text?.isNotEmpty() == true) {
                            binding.etUrl.setSelection(0)
                            binding.etUrl.scrollTo(0, 0)
                        }
                    }
                }
            }
        })

        binding.etUrl.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && binding.etUrl.text?.isNotEmpty() == true) {
                binding.etUrl.setSelection(0)
                binding.etUrl.scrollTo(0, 0)
            }
        }

        binding.btnPasteUrl.setOnClickListener {
            // Clipboard is accessed only when the user taps the chain, never in background.
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            pasteClipboardVideoLink()
        }

        binding.btnClearUrl.setOnClickListener {
            binding.etUrl.setText("")
            binding.etUrl.requestFocus()
        }

        if (savedInstanceState != null) {
            welcomeShownThisSession = savedInstanceState.getBoolean("welcome_shown", false)
        }

        val incomingShare = savedInstanceState == null && intent?.action == Intent.ACTION_SEND
        suppressSharePopups = incomingShare || savedInstanceState?.getBoolean("share_popups_suppressed") == true
        if (incomingShare) acceptSharedIntent(intent)
        if (!suppressSharePopups && startupSplash == null) showWelcomeDialog()
        prepareEngine()
        runCatching { GalleryThumbnailFixer.repairExistingVideos(this) }
        refreshCookieHint()
        refreshEngineDate()

        // The settings that come from the internet.
        //
        // What is already on the phone is used at once, and the file on
        // GitHub is read in the background. The next time the app is
        // opened, the new settings are there.
        applyRemoteSettings()
        // When the settings have been read, the screen is put on at once.
        settingsListener = {
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    applyRemoteSettings()
                    updateStartupCredit()
                    // The message and the small window are shown now, when
                    // the settings that were on the phone have been
                    // replaced by the ones from the internet. They are
                    // shown once each, so that the same one does not come
                    // back every time the app is opened.
                    if (!suppressSharePopups && startupSplash == null && !startupAnnouncementsPending) {
                        showRemoteMessage()
                        showRemotePopup()
                    }
                }
            }
        }
        settingsListener?.let { RemoteConfig.addSettingsListener(it) }
        RemoteConfig.refresh(this)
        if (!suppressSharePopups && startupSplash == null) {
            showRemoteMessage()
            showRemotePopup()
        }
        // The cookies are brought up to date a little later, because the
        // place they come from is in the settings file and that file is
        // still being read.
        mainHandler.postDelayed({ refreshCookiesFromInternet() }, 6000L)
    }

    /** Opening artwork is time-bounded and never blocks engine initialization. */
    private fun showStartupSplash() {
        val overlay = layoutInflater.inflate(R.layout.view_startup_splash, binding.homeRoot, false)
        startupSplash = overlay
        // Keep the splash above elevated home-screen controls without changing them.
        overlay.elevation = 100f * resources.displayMetrics.density
        startupCredit = overlay.findViewById(R.id.startupCredit)
        startupOrnament = overlay.findViewById(R.id.startupOrnament)
        startupAnnouncementsPending = true
        binding.homeRoot.addView(overlay, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        updateStartupCredit()
        // Start the timer after the overlay is laid out so it is actually visible.
        overlay.post {
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && startupSplash === overlay) {
                    binding.homeRoot.removeView(overlay)
                    startupSplash = null
                    startupCredit = null
                    startupOrnament = null
                    showPendingStartupAnnouncements()
                }
            }, 2_000L)
        }
    }

    private fun updateStartupCredit() {
        val view = startupCredit ?: return
        view.text = RemoteConfig.screenText(this, "splash", "developer_credit", UiTextDefaults.get("developer_credit")).replace(Regex("\\s+"), " ").trim()
        liveTextStyler.apply(view, RemoteConfig.textStyle(this, "splash", "developer_credit"))
        startupOrnament?.let { ornament ->
            ornament.text = RemoteConfig.screenText(this, "splash", "credit_ornament", "────────── ✦ ──────────").replace(Regex("\\s+"), " ").trim()
            liveTextStyler.apply(ornament, RemoteConfig.textStyle(this, "splash", "credit_ornament"))
        }
    }

    private fun showPendingStartupAnnouncements() {
        if (!activityResumed || !startupAnnouncementsPending || startupSplash != null || isFinishing || isDestroyed) return
        startupAnnouncementsPending = false
        if (!suppressSharePopups) {
            showWelcomeDialog()
            showRemoteMessage()
            showRemotePopup()
        }
    }

    /**
     * Brings the settings from the internet again, right now.
     *
     * The small button at the bottom of the home screen does this. A short
     * message says that it worked, so that the person knows that the new
     * settings are really there.
     */
    private fun forceRemoteRefresh() {
        RemoteConfig.refresh(this, force = true)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                // The settings that were read are put on the screen.
                applyRemoteSettings()
                Toast.makeText(this, RemoteConfig.uiText(this, "Updates are being fetched"), Toast.LENGTH_SHORT).show()
            }
        }, 3000L)
    }

    // ------------------------------------------------------------------
    // The look of the home screen.
    // ------------------------------------------------------------------

    /**
     * The bar of the system at the top is see-through, so that the
     * picture of the background is seen behind it. The bar at the bottom
     * takes the colour of the bottom of the picture, so that the two do
     * not meet in a hard line.
     */
    private fun makeTheBarsTransparent() {
        val window = window ?: return
        val controller = ViewCompat.getWindowInsetsController(window.decorView)
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        val bottom = bottomColourOfThePicture()
        @Suppress("DEPRECATION")
        window.navigationBarColor = bottom
    }

    /** The colour of the picture at the bottom of the screen. */
    private fun bottomColourOfThePicture(): Int {
        val image = binding.homeBg.image()
        if (image != null && image.width > 0 && image.height > 0) {
            return image.getPixel(image.width / 2, image.height - 1)
        }
        return HomeBgSpec.BASE_COLOR
    }

    /**
     * Puts every part of the screen on the frame of the picture that
     * belongs to it.
     *
     * The places are fractions of the picture, so the same code puts the
     * screen in the same place on a small phone and on a big one.
     */
    private fun applyHomeLayout() {
        val root = binding.homeRoot
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return
        // The picture of the background is the ground of the screen, and
        // everything is put on its frames. Until the picture has been
        // measured there are no frames, so nothing is put anywhere yet.
        // The picture tells the screen when it has found its place, and
        // then the whole screen is put together.
        val picture = pictureSize() ?: return

        // The parts that are drawn on top of the picture cover the whole
        // screen. The picture itself has a negative margin, so that it
        // reaches behind the bars of the system; its own place is left
        // as it is in the file of the screen.
        binding.homeOverlay.layoutParams = frameParams(binding.homeOverlay, width, height)
        // The overlay is pulled back under the bars of the system as
        // well, so that it stands on the whole of the picture.
        val overlayParams =
            binding.homeOverlay.layoutParams as? android.widget.FrameLayout.LayoutParams
        if (overlayParams != null) {
            val m = (40 * resources.displayMetrics.density).toInt()
            overlayParams.leftMargin = -m
            overlayParams.topMargin = -m
            overlayParams.rightMargin = -m
            overlayParams.bottomMargin = -m
            binding.homeOverlay.layoutParams = overlayParams
        }
        binding.homeOverlay.setImageSize(
            binding.homeBg.image()?.width ?: HomeBgSpec.REF_IMAGE_WIDTH.toInt(),
            binding.homeBg.image()?.height ?: HomeBgSpec.REF_IMAGE_HEIGHT.toInt()
        )
        // The picture does not always fill the screen, so the parts that
        // are drawn on top of it are told where the picture stands.
        // The picture may not have been measured yet, and then it has no
        // place, and the parts must not be told a place that is not
        // there: they would stand on the edge of the screen.
        if (picture[2] > 0f && picture[3] > 0f) {
            // The picture is given in the coordinates of the screen, and
            // the overlay wants the place of the picture inside itself.
            // The place of the overlay on the screen is asked here, so
            // that the ring of the chosen row always stands on the ring
            // that is drawn in the picture.
            val overlayPlace = IntArray(2)
            binding.homeOverlay.getLocationOnScreen(overlayPlace)
            binding.homeOverlay.setPictureRect(
                picture[0] - overlayPlace[0],
                picture[1] - overlayPlace[1],
                picture[2],
                picture[3]
            )
        }

        // The names of the app, under the crown of the picture. The name
        // is painted by the view itself, so it is only given its place;
        // its right end is at the right end of the place, so that the
        // crown of the picture sits above the last letters.
        placeView(
            binding.tvTitle,
            HomeBgSpec.TITLE_L, HomeBgSpec.TITLE_CENTER_Y - HomeBgSpec.TITLE_HEIGHT / 2f,
            HomeBgSpec.TITLE_R, HomeBgSpec.TITLE_CENTER_Y + HomeBgSpec.TITLE_HEIGHT / 2f
        )
        binding.tvTitle.setPadding(0, 0, 0, 0)
        // The name stands in the middle of its own place. The place was
        // moved a little to the right, so that the name stands clear of
        // the tile of the app and still ends before the crown.
        binding.tvTitle.alignToEnd = false
        // The line under the name.
        binding.tvTagline.text = RemoteConfig.label(this, "tagline") ?: "Fast • Secure • Premium"
        binding.tvTagline.tag = SECOND_FACE
        placeText(
            binding.tvTagline,
            HomeBgSpec.TAGLINE_TEXT_L, HomeBgSpec.TAGLINE_Y - 0.010f,
            HomeBgSpec.TAGLINE_TEXT_R, HomeBgSpec.TAGLINE_Y + 0.010f,
            alignEnd = false
        )
        binding.tvTagline.gravity = android.view.Gravity.CENTER
        binding.tvTagline.maxLines = 1
        binding.tvTagline.ellipsize = null
        binding.tvTagline.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC)
        binding.tvTagline.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
        paintTheBullets(binding.tvTagline)

        // The field of the link.
        placeText(
            binding.etUrl,
            HomeBgSpec.LINK_TEXT_L, HomeBgSpec.LINK_TEXT_CENTER_Y - 0.014f,
            HomeBgSpec.LINK_TEXT_R, HomeBgSpec.LINK_TEXT_CENTER_Y + 0.014f,
            alignEnd = false
        )

        // A ripple-enabled hit area sits over the existing chain art. It ends at
        // the text field's left edge so editing and the clear button stay usable.
        placeView(binding.btnPasteUrl, HomeBgSpec.LINK_L + 0.005f, HomeBgSpec.LINK_T + 0.005f,
            HomeBgSpec.LINK_TEXT_L, HomeBgSpec.LINK_B - 0.005f)

        // The round clear button on the right of the link field.
        placeView(
            binding.btnClearUrl,
            HomeBgSpec.LINK_CLEAR_CENTER_X - HomeBgSpec.LINK_CLEAR_RADIUS - 0.015f,
            HomeBgSpec.LINK_CLEAR_CENTER_Y - HomeBgSpec.LINK_CLEAR_RADIUS - 0.015f,
            HomeBgSpec.LINK_CLEAR_CENTER_X + HomeBgSpec.LINK_CLEAR_RADIUS + 0.015f,
            HomeBgSpec.LINK_CLEAR_CENTER_Y + HomeBgSpec.LINK_CLEAR_RADIUS + 0.015f
        )

        // The word on the DOWNLOAD pill.
        placeText(
            binding.btnDownload,
            HomeBgSpec.DOWNLOAD_TEXT_L, HomeBgSpec.DOWNLOAD_CENTER_Y - 0.018f,
            HomeBgSpec.DOWNLOAD_TEXT_R, HomeBgSpec.DOWNLOAD_CENTER_Y + 0.018f,
            alignEnd = false
        )
        // The whole pill can be tapped, not only the word on it.
        placeView(
            binding.btnDownload,
            HomeBgSpec.DOWNLOAD_L, HomeBgSpec.DOWNLOAD_T,
            HomeBgSpec.DOWNLOAD_R, HomeBgSpec.DOWNLOAD_B
        )
        binding.btnDownload.setPadding(0, 0, 0, 0)

        // The words of the tab of the quality card.
        binding.tvQualityLabel.tag = SECOND_FACE
        placeText(
            binding.tvQualityLabel,
            HomeBgSpec.QUALITY_TAB_TEXT_L, HomeBgSpec.QUALITY_TAB_TEXT_CENTER_Y - 0.012f,
            HomeBgSpec.QUALITY_TAB_TEXT_R, HomeBgSpec.QUALITY_TAB_TEXT_CENTER_Y + 0.012f,
            alignEnd = false
        )
        binding.tvQualityLabel.text = RemoteConfig.label(this, "quality")?.uppercase() ?: "SELECT QUALITY"
        binding.tvQualityLabel.letterSpacing = 0.06f
        binding.tvQualityLabel.maxLines = 1
        binding.tvQualityLabel.ellipsize = null
        binding.tvQualityLabel.typeface = BrandTypefaces.bold(this)
        binding.tvQualityLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)

        // The seven choices. They are put on the rings of the picture,
        // and the words of them are hidden, because the picture has them
        // already.
        val buttons = listOf(
            binding.rb4k, binding.rb1080p, binding.rb720p,
            binding.rb480p, binding.rb360p, binding.rb240p, binding.rbMp3
        )
        placeQualityButtons(buttons)

        // The bar of the cookies.
        placeText(
            binding.btnOpenCookies,
            HomeBgSpec.COOKIES_TEXT_L, HomeBgSpec.COOKIES_LINE1_CENTER_Y - 0.012f,
            HomeBgSpec.COOKIES_TEXT_R, HomeBgSpec.COOKIES_LINE1_CENTER_Y + 0.012f,
            alignEnd = false
        )
        binding.btnOpenCookies.maxLines = 1
        binding.btnOpenCookies.ellipsize = null
        binding.btnOpenCookies.typeface = BrandTypefaces.bold(this)
        binding.btnOpenCookies.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)

        placeText(
            binding.tvCookiesHint,
            HomeBgSpec.COOKIES_TEXT_L, HomeBgSpec.COOKIES_LINE2_CENTER_Y - 0.009f,
            HomeBgSpec.COOKIES_TEXT_R, HomeBgSpec.COOKIES_LINE2_CENTER_Y + 0.009f,
            alignEnd = false
        )
        binding.tvCookiesHint.maxLines = 1
        binding.tvCookiesHint.ellipsize = null
        binding.tvCookiesHint.typeface = android.graphics.Typeface.DEFAULT
        binding.tvCookiesHint.text = RemoteConfig.label(this, "cookies_subtitle") ?: "Enjoy Fast Downloads"
        binding.tvCookiesHint.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 7f)

        placeText(
            binding.tvYtDlpDate,
            HomeBgSpec.DATE_TEXT_L, HomeBgSpec.COOKIES_LINE1_CENTER_Y - 0.010f,
            HomeBgSpec.DATE_TEXT_R, HomeBgSpec.COOKIES_LINE1_CENTER_Y + 0.010f,
            alignEnd = false
        )
        binding.tvYtDlpDate.maxLines = 1
        binding.tvYtDlpDate.ellipsize = null
        binding.tvYtDlpDate.typeface = BrandTypefaces.bold(this)
        binding.tvYtDlpDate.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)

        placeText(
            binding.tvYtDlpSub,
            HomeBgSpec.DATE_TEXT_L, HomeBgSpec.COOKIES_LINE2_CENTER_Y - 0.009f,
            HomeBgSpec.DATE_TEXT_R, HomeBgSpec.COOKIES_LINE2_CENTER_Y + 0.009f,
            alignEnd = false
        )
        binding.tvYtDlpSub.text = RemoteConfig.label(this, "engine_subtitle") ?: "Last Updated"
        binding.tvYtDlpSub.maxLines = 1
        binding.tvYtDlpSub.ellipsize = null
        binding.tvYtDlpSub.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC)
        binding.tvYtDlpSub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 8.5f)

        // The Update button can be tapped over the whole pill of the
        // picture, and it is never smaller than a finger. The word of it
        // stands on the right of the picture of the refresh, inside the
        // pill, so that the word does not run over that picture and
        // does not run out of the pill.
        placeUpdateButton()

        // The three round buttons and the words under them.
        val orbs = listOf(
            Triple(binding.btnWhatsapp, binding.tvWhatsappLabel, HomeBgSpec.ORB_1_X),
            Triple(binding.btnDownloads, binding.tvDownloadsLabel, HomeBgSpec.ORB_2_X),
            Triple(binding.btnTelegram, binding.tvTelegramLabel, HomeBgSpec.ORB_3_X)
        )
        val pillLefts = listOf(
            HomeBgSpec.PILL_1_L to HomeBgSpec.PILL_1_R,
            HomeBgSpec.PILL_2_L to HomeBgSpec.PILL_2_R,
            HomeBgSpec.PILL_3_L to HomeBgSpec.PILL_3_R
        )
        for (i in orbs.indices) {
            val (button, label, centerX) = orbs[i]
            val r = HomeBgSpec.ORB_RADIUS
            placeView(
                button,
                centerX - r, HomeBgSpec.ORB_CLICK_T,
                centerX + r, HomeBgSpec.ORB_CLICK_B
            )
            val (pl, pr) = pillLefts[i]
            placeText(
                label,
                pl, HomeBgSpec.PILL_CENTER_Y - 0.008f,
                pr, HomeBgSpec.PILL_CENTER_Y + 0.008f,
                alignEnd = false
            )
            label.gravity = android.view.Gravity.CENTER
        }

        // The words at the bottom of the screen.
        binding.tvFooterTagline.text = RemoteConfig.label(this, "footer") ?: "Download Anything, Anytime..."
        placeText(
            binding.tvFooterTagline,
            HomeBgSpec.FOOTER_TEXT_L, HomeBgSpec.FOOTER_TEXT_CENTER_Y - 0.010f,
            HomeBgSpec.FOOTER_TEXT_R, HomeBgSpec.FOOTER_TEXT_CENTER_Y + 0.010f,
            alignEnd = false
        )
        // The lines of the picture used to be painted over with a dark
        // patch, so that the words would stand clear of them. The patch
        // was much wider than the words and it showed as a black box at
        // the bottom of the screen. The words now stand on the lines
        // with a shadow around them instead, so nothing is painted over.
        binding.tvFooterTagline.setShadowLayer(
            5f * resources.displayMetrics.density,
            0f,
            0f,
            0xFF000000.toInt()
        )

        // The line that says whether the engine is ready. It is put out
        // of the way, because the picture does not have a place for it.
        binding.tvEngineStatus.visibility = View.GONE

        syncQualitySelection()
        // Status text changes with VPN/cookie state; one layout control styles all states.
        liveTextStyler.apply(binding.btnOpenCookies,
            RemoteConfig.dynamicStyle(this, "home_cookie_status"))
        // Keep the date's actual text dynamic; only its view's layout is remotely adjustable.
        liveTextStyler.apply(binding.tvYtDlpDate,
            RemoteConfig.dynamicStyle(this, "engine_date", defaultSizeSp = 9f, defaultXDp = 1f))
        val qualityDotKeys = listOf("quality_dot_4k", "quality_dot_1080p", "quality_dot_720p",
            "quality_dot_480p", "quality_dot_360p", "quality_dot_240p", "quality_dot_mp3")
        qualityDotKeys.forEachIndexed { index, key ->
            val style = RemoteConfig.dynamicStyle(this, key,
                defaultXDp = if (index == 0 || index == 1) 1f else 0f,
                defaultYDp = if (index == 2 || index == 6) 1f else 0f)
            binding.homeOverlay.setQualityOffset(index, style.offsetXDp, style.offsetYDp)
        }
        val styled = listOf(
            "download" to binding.btnDownload, "quality" to binding.tvQualityLabel,
            "url_hint" to binding.etUrl,
            "whatsapp" to binding.tvWhatsappLabel, "downloads" to binding.tvDownloadsLabel,
            "telegram" to binding.tvTelegramLabel, "update" to binding.btnUpdateYtDlpMain,
            "tagline" to binding.tvTagline, "footer" to binding.tvFooterTagline,
            "engine_subtitle" to binding.tvYtDlpSub, "cookies_subtitle" to binding.tvCookiesHint
        )
        for ((key, view) in styled) {
            val style = RemoteConfig.textStyle(this, "home", key)
            val corrected = when (key) {
                "update" -> style.copy(offsetYDp = if (style.offsetYDp == 0f) 0.5f else style.offsetYDp)
                "cookies_subtitle" -> style.copy(offsetXDp = if (style.offsetXDp == 0f) -1.5f else style.offsetXDp)
                else -> style
            }
            liveTextStyler.apply(view, corrected)
        }
    }

    /**
     * The place of a view that is a direct child of the root: it fills
     * the whole screen.
     */
    private fun frameParams(
        view: View,
        width: Int,
        height: Int
    ): android.widget.FrameLayout.LayoutParams {
        val params = view.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: android.widget.FrameLayout.LayoutParams(width, height)
        params.width = width
        params.height = height
        params.leftMargin = 0
        params.topMargin = 0
        params.rightMargin = 0
        params.bottomMargin = 0
        return params
    }

    /**
     * Puts the seven choices on the rings of the picture.
     *
     * The choices live inside a RadioGroup, and a RadioGroup lays its
     * children out one under the other. The group is therefore given the
     * whole screen, and each choice is moved to its ring with a margin,
     * so that the group still knows which one is chosen and the choice
     * that is chosen is still the one that is read when the download
     * starts.
     *
     * The words of the choices are in the picture already, so they are
     * hidden here.
     */
    private fun placeQualityButtons(
        buttons: List<android.widget.RadioButton>
    ) {
        val group = binding.rgQuality
        val box = group.parent as? View ?: return
        if (box.width <= 0 || box.height <= 0) return
        val size = pictureSize() ?: return
        val rect = pictureRectOnScreen(box, size)
        val width = rect[2]
        val height = rect[3]
        if (width <= 0f || height <= 0f) return

        // Confine RadioGroup strictly to the bounds of the Quality Card
        // so it physically cannot intercept or overlap any touches outside the card
        // (such as DOWNLOAD button, URL field, Cookies button, etc.)
        val groupParams = group.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: return
        val cardLeft = (rect[0] + HomeBgSpec.QUALITY_L * width).toInt()
        val cardTop = (rect[1] + HomeBgSpec.QUALITY_T * height).toInt()
        val cardWidth = ((HomeBgSpec.QUALITY_R - HomeBgSpec.QUALITY_L) * width).toInt().coerceAtLeast(1)
        val cardHeight = ((HomeBgSpec.QUALITY_B - HomeBgSpec.QUALITY_T) * height).toInt().coerceAtLeast(1)
        groupParams.leftMargin = cardLeft
        groupParams.topMargin = cardTop
        groupParams.width = cardWidth
        groupParams.height = cardHeight
        group.layoutParams = groupParams

        group.isClickable = false
        group.isFocusable = false
        group.setOnTouchListener(null)

        var currentChildTop = 0
        val rowHeight = (HomeBgSpec.QUALITY_ROW_HEIGHT * height).toInt().coerceAtLeast(1)

        for (i in buttons.indices) {
            val button = buttons[i]
            val isLeft = i < 3
            val rowLeft = if (isLeft) HomeBgSpec.QUALITY_ROW_LEFT_L else HomeBgSpec.QUALITY_ROW_MIDDLE_L
            val rowRight = if (isLeft) HomeBgSpec.QUALITY_ROW_LEFT_R else HomeBgSpec.QUALITY_ROW_MIDDLE_R
            val cy = HomeBgSpec.ringY(i)
            val targetTop = ((cy - HomeBgSpec.QUALITY_T) * height - rowHeight / 2f).toInt()
            val targetLeft = ((rowLeft - HomeBgSpec.QUALITY_L) * width).toInt()
            val rowWidth = ((rowRight - rowLeft) * width).toInt().coerceAtLeast(1)

            val params = button.layoutParams as? android.widget.RadioGroup.LayoutParams
                ?: continue
            params.width = rowWidth
            params.height = rowHeight
            params.leftMargin = targetLeft
            params.topMargin = targetTop - currentChildTop
            button.layoutParams = params

            currentChildTop = targetTop + rowHeight

            button.tag = when (button.id) {
                binding.rb4k.id -> "4k"
                binding.rb1080p.id -> "1080p"
                binding.rb720p.id -> "720p"
                binding.rb480p.id -> "480p"
                binding.rb360p.id -> "360p"
                binding.rb240p.id -> "240p"
                binding.rbMp3.id -> "mp3"
                else -> button.tag?.toString() ?: "720p"
            }
            button.setTextColor(android.graphics.Color.TRANSPARENT)
            button.textSize = 1f
            button.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            button.setButtonDrawable(R.drawable.invisible_radio_button)
            button.gravity = android.view.Gravity.CENTER_VERTICAL
            button.setPadding(0, 0, 0, 0)
            button.isClickable = true
            button.isFocusable = false
            button.setOnClickListener {
                if (!button.isChecked) group.check(button.id)
                syncQualitySelection()
            }
        }
    }

    /**
     * Puts a view on a place of the picture.
     *
     * The place is given in fractions of the picture, so it is the same
     * on every phone.
     */
    private fun placeView(
        view: View,
        left: Float, top: Float, right: Float, bottom: Float
    ) {
        val box = view.parent as? View ?: return
        if (box.width <= 0 || box.height <= 0) return
        // The places are fractions of the picture, and the picture does
        // not always fill the screen, so the place is found inside the
        // picture and the picture is then placed on the screen.
        val size = pictureSize() ?: return
        val rect = pictureRectOnScreen(box, size)
        val width = rect[2]
        val height = rect[3]
        if (width <= 0f || height <= 0f) return
        val params = view.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: return
        params.width = ((right - left) * width).toInt().coerceAtLeast(1)
        params.height = ((bottom - top) * height).toInt().coerceAtLeast(1)
        params.leftMargin = (rect[0] + left * width).toInt()
        params.topMargin = (rect[1] + top * height).toInt()
        view.layoutParams = params
    }

    /**
     * Where the picture stands inside a box of the screen.
     *
     * The picture is drawn in the whole of the root, and the parts that
     * are on top of it are in the same boxes, so the picture is first
     * found in the root and then the same place is taken inside the box
     * of the part.
     */
    private fun pictureRectOnScreen(box: View, picture: FloatArray): FloatArray {
        // The picture is given in the coordinates of the screen, and the
        // box is given in the coordinates of the root. Both are put into
        // the coordinates of the root, so that the difference between
        // them is the place of the picture inside the box.
        val boxPlace = IntArray(2)
        box.getLocationOnScreen(boxPlace)
        return floatArrayOf(
            picture[0] - boxPlace[0],
            picture[1] - boxPlace[1],
            picture[2],
            picture[3]
        )
    }

    /**
     * Where the picture stands on the screen: the left edge, the top
     * edge, the width and the height. Nothing when the picture has not
     * been measured yet.
     *
     * The picture is measured twice, and between the two times the parts
     * of the screen can be laid out. When the picture has no size yet,
     * the parts are not put anywhere, because a place that is computed
     * from a picture of no size is a wrong place.
     *
     * The place is asked of the screen itself, so that it is the place
     * where the picture really stands and not the place where it stood
     * when the screen was laid out.
     */
    private fun pictureSize(): FloatArray? =
        binding.homeBg.pictureRectOnScreen()

    /**
     * Puts a view on a place of the picture, and never makes it smaller
     * than a finger can hit.
     */
    private fun placeTouchable(
        view: View,
        left: Float, top: Float, right: Float, bottom: Float
    ) {
        placeView(view, left, top, right, bottom)
        val box = view.parent as? View ?: return
        val params = view.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: return
        val minimum = (44 * resources.displayMetrics.density).toInt()
        if (params.height < minimum) {
            params.height = minimum
            view.layoutParams = params
        }
    }

    /**
     * Puts the Update button on the pink pill of the picture.
     *
     * The whole pill can be tapped, so the button stands on all of it.
     * The word is written at the right end of the pill, because the
     * picture of the refresh is at the left of it, and the word must
     * not stand on top of that picture. The word is also a little
     * higher than the middle of the pill, because it was sitting on the
     * lower edge of it.
     */
    private fun placeUpdateButton() {
        val view = binding.btnUpdateYtDlpMain
        placeTouchable(
            view,
            HomeBgSpec.UPDATE_L, HomeBgSpec.UPDATE_T,
            HomeBgSpec.UPDATE_R, HomeBgSpec.UPDATE_B
        )
        val box = view.parent as? View ?: return
        val size = pictureSize() ?: return
        val rect = pictureRectOnScreen(box, size)
        val width = rect[2]
        val height = rect[3]
        if (width <= 0f || height <= 0f) return
        val params = view.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: return

        val pillHeight = ((HomeBgSpec.UPDATE_B - HomeBgSpec.UPDATE_T) * height).toInt()
        val minimum = (44 * resources.displayMetrics.density).toInt()
        val buttonHeight = maxOf(pillHeight, minimum)
        params.height = buttonHeight
        val pillCentre = rect[1] + (HomeBgSpec.UPDATE_T + HomeBgSpec.UPDATE_B) / 2f * height
        params.topMargin = (pillCentre - buttonHeight / 2f).toInt()

        // Place the text view cleanly within the text space of the pill
        // (UPDATE_TEXT_L to UPDATE_TEXT_R), centered with no padding clipping.
        val textLeft = (rect[0] + HomeBgSpec.UPDATE_TEXT_L * width).toInt()
        val textRight = (rect[0] + HomeBgSpec.UPDATE_TEXT_R * width).toInt()
        params.leftMargin = textLeft
        params.width = (textRight - textLeft).coerceAtLeast(1)
        view.layoutParams = params
        // Text stays at the right of the pill, but the whole visible pill is tappable.
        box.post {
            if (view.parent === box) {
                val hit = android.graphics.Rect()
                view.getHitRect(hit)
                hit.left = (rect[0] + HomeBgSpec.UPDATE_L * width).toInt()
                hit.right = (rect[0] + HomeBgSpec.UPDATE_R * width).toInt()
                box.touchDelegate = android.view.TouchDelegate(hit, view)
            }
        }

        view.typeface = BrandTypefaces.bold(this)
        view.gravity = android.view.Gravity.CENTER
        view.setPadding(0, 0, 0, 0)
        view.maxLines = 1
        view.ellipsize = null
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 8.5f)

        val scaled = resources.displayMetrics.scaledDensity
        val sizeSp = if (scaled > 0f) view.textSize / scaled else view.textSize
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            view,
            (sizeSp * 0.70f).toInt().coerceAtLeast(6),
            sizeSp.toInt().coerceAtLeast(8),
            1,
            android.util.TypedValue.COMPLEX_UNIT_SP
        )
    }

    /**
     * Puts a piece of text on a place of the picture.
     *
     * The text is always on one line and it is never cut off: it grows
     * smaller when the place is too small for it.
     */
    private fun placeText(
        view: android.widget.TextView,
        left: Float, top: Float, right: Float, bottom: Float,
        alignEnd: Boolean
    ) {
        val box = view.parent as? View ?: return
        if (box.width <= 0 || box.height <= 0) return
        val size = pictureSize() ?: return
        val rect = pictureRectOnScreen(box, size)
        val width = rect[2]
        val height = rect[3]
        if (width <= 0f || height <= 0f) return
        val params = view.layoutParams as? android.widget.FrameLayout.LayoutParams
            ?: return
        val density = resources.displayMetrics.density
        val offsetX = when (view.id) {
            R.id.tvQualityLabel -> (1f * density).toInt()
            R.id.tvYtDlpDate, R.id.tvYtDlpSub -> (2f * density).toInt()
            else -> 0
        }
        val offsetY = when (view.id) {
            R.id.tvQualityLabel -> (1f * density).toInt()
            R.id.tvFooterTagline -> (3f * density).toInt()
            else -> 0
        }
        params.width = ((right - left) * width).toInt().coerceAtLeast(1)
        params.height = ((bottom - top) * height).toInt().coerceAtLeast(1)
        params.leftMargin = (rect[0] + left * width).toInt() + offsetX
        params.topMargin = (rect[1] + top * height).toInt() + offsetY
        view.layoutParams = params

        if (view.id == R.id.tvTagline || view.id == R.id.tvYtDlpSub) {
            view.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC)
        } else if (view.id == R.id.tvCookiesHint) {
            view.typeface = android.graphics.Typeface.DEFAULT
        } else {
            view.typeface = BrandTypefaces.bold(this)
        }

        if (view.id == R.id.etUrl) {
            view.maxLines = 1
            view.ellipsize = null
            view.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            view.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        } else {
            val scaled = resources.displayMetrics.scaledDensity
            val sizeSp = if (scaled > 0f) view.textSize / scaled else view.textSize
            val minSp = if (view.id == R.id.tvCookiesHint) 6 else (sizeSp * 0.70f).toInt().coerceAtLeast(7)
            val maxSp = if (view.id == R.id.tvCookiesHint) 7 else sizeSp.toInt().coerceAtLeast(8)
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                view,
                minSp,
                maxSp,
                1,
                android.util.TypedValue.COMPLEX_UNIT_SP
            )
            view.maxLines = 1
            view.ellipsize = null
            if (alignEnd) {
                view.gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            } else {
                view.gravity = android.view.Gravity.CENTER
            }
        }
        view.setPadding(0, 0, 0, 0)
    }

    /**
     * Paints the two dots of the line under the name.
     *
     * They are the magenta of the design, and they have a soft violet
     * light around them, so that the line reads as one piece.
     */
    private fun paintTheBullets(view: android.widget.TextView) {
        val text = view.text?.toString() ?: return
        // The two dots of the line are not the same mark: one of them is
        // a full stop and the other one is a small middle dot. Both of
        // them are painted, so that neither of them is left in the white
        // of the words.
        val marks = listOf("•", "·", "∙")
        if (marks.none { text.contains(it) }) return
        val styled = android.text.SpannableString(text)
        for (mark in marks) {
            var i = text.indexOf(mark)
            while (i >= 0) {
                // Every dot gets its own colour of its own. When the
                // same colour is used for the two dots, the text keeps
                // the white of the words for the first one of them.
                styled.setSpan(
                    android.text.style.ForegroundColorSpan(0xFFC026D3.toInt()),
                    i, i + 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                i = text.indexOf(mark, i + 1)
            }
        }
        view.text = styled
        // The soft violet light around the whole line, so that the two
        // dots stand out of it.
        view.setShadowLayer(
            4f * resources.displayMetrics.density,
            0f,
            0f,
            0xFFA855F7.toInt()
        )
    }

    /**
     * Makes some letters of a line bigger than the rest of it.
     *
     * The first letter of a name is often written bigger than the rest
     * of the name, so that the name can be told apart at once. The
     * letters are made bigger by a span, so that the line keeps one
     * height and the letters do not jump about.
     */
    private fun raiseLetters(view: android.widget.TextView, letters: String, factor: Float) {
        val text = view.text?.toString() ?: return
        if (text.isEmpty()) return
        val styled = android.text.SpannableString(text)
        var i = 0
        while (i < text.length) {
            // The letter is looked for without the case, so that the big
            // letter is found whether the word begins with a big Q or
            // with a small one.
            if (letters.indexOf(text[i].uppercaseChar()) >= 0) {
                styled.setSpan(
                    android.text.style.RelativeSizeSpan(factor),
                    i, i + 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            i++
        }
        view.text = styled
    }

    /**
     * Puts the dot of the chosen quality on the ring of that row.
     *
     * The order of the rows in the picture is the order of the choices:
     * the three video qualities in the left column, and the rest in
     * the middle one.
     */
    private fun syncQualitySelection() {
        val group = binding.rgQuality
        val order = listOf(

            binding.rb4k, binding.rb1080p, binding.rb720p,
            binding.rb480p, binding.rb360p, binding.rb240p, binding.rbMp3
        )
        var checked = group.checkedRadioButtonId
        if (checked == -1) {
            // The group can be empty for a moment, while the list of the
            // choices is built again. The first choice is then the one
            // that is on, so that the dot is never missing.
            val first = order.firstOrNull { group.indexOfChild(it) >= 0 } ?: return
            group.check(first.id)
            checked = first.id
        }
        val index = order.indexOfFirst { it.id == checked }
        if (index < 0) return
        binding.homeOverlay.setSelected(index)
    }

    /**
     * A small answer when a round button is pressed, so that the finger
     * sees that the tap was taken.
     */
    private fun installPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80L).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80L).start()
            }
            false
        }
    }

    /**
     * Starts the download and turns the pill over.
     *
     * The work of the button is done at once; the turning is only a
     * picture that plays over it. A tap that comes while the pill is
     * turning does nothing, so that two downloads are not started by
     * one nervous finger.
     */
    private fun onDownloadTapped() {
        if (downloadBusy) return
        downloadBusy = true
        startSelectedDownload()
        // The pill that turns over was taken away: it hid the pill of the
        // picture for a moment and it looked as if the button had been
        // pressed twice. The button now only answers the finger: the
        // word grows a little brighter and then goes back.
        flashTheDownloadButton()
        // The button can be used again after a moment, so that one tap
        // still starts one download.
        mainHandler.postDelayed({
            downloadBusy = false
        }, 400L)
    }

    /**
     * Shows that the tap was taken.
     *
     * The word of the button grows a little and then goes back, and a
     * light shines over the pill for a moment. Nothing covers the pill
     * and nothing turns over.
     */
    private fun flashTheDownloadButton() {
        val button = binding.btnDownload
        button.animate()
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setDuration(90L)
            .withEndAction {
                button.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(150L)
                    .start()
            }
            .start()
        button.setTextColor(0xFFFFE9FF.toInt())
        mainHandler.postDelayed({
            button.setTextColor(0xFFFFFFFF.toInt())
        }, 220L)
    }

    /**
     * Shows the message that comes from the settings file.
     *
     * A message with a name is only shown once, so that the same message
     * does not come back every time the app is opened.
     */
    private fun showRemoteMessage() {
        val text = RemoteConfig.message(this) ?: return
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    /**
     * Shows the small window that comes from the settings file.
     *
     * It is the way a new thing is announced to the people who have the
     * app, without a new APK.
     */
    private fun showRemotePopup() {
        val (title, body) = RemoteConfig.popup(this) ?: return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton(RemoteConfig.dialogLabel(this, "ok") ?: "OK", null)
            .show()
    }

    /**
     * Fills a missing built-in cookie file from an optional bundled or explicitly configured source.
     * Existing defaults are never replaced by a remote fetch; downloads do not wait for this work.
     */
    private fun refreshCookiesFromInternet() {
        if (!DownloadService.isVpnConnected(this)) return
        engineExecutor.execute {
            if (DownloadService.isVpnConnected(this@MainActivity)) {
                runCatching { CookieStore.refreshDefaultCookiesFromInternet(this@MainActivity) }
            }
        }
    }

    /**
     * Uses the settings that come from the internet.
     *
     * The order of the parts of the home screen, the ones that are shown,
     * the texts, the list of the qualities and the theme are all in the
     * settings file. This is what makes it possible to change the screen
     * of everybody's phone without a new APK.
     */
    private fun applyRemoteSettings() {
        // Nothing that comes from the settings file may stop the app. A
        // file that says something the screen does not understand is only
        // ignored: the screen stays as it is and the app keeps working.
        try {
            applyRemoteSettingsInner()
        } catch (e: Throwable) {
            Log.w("RemoteConfig", "The settings from the file could not be put on the screen", e)
        }
    }

    private fun applyRemoteSettingsInner() {
        // 1) The order of the parts and the ones that are hidden.
        applyRemoteSections()

        // 2) The texts.
        RemoteConfig.label(this, "download")?.let { binding.btnDownload.text = it }
        // The words of the line under the name are put back after the
        // settings have been read, because the settings can bring a new
        // line with it, and then the dots of that line have to be
        // painted as well.
        paintTheBullets(binding.tvTagline)
        RemoteConfig.label(this, "quality")?.let {
            binding.tvQualityLabel.text = it.uppercase()
            binding.tvQualityLabel.letterSpacing = 0.06f
        }
        RemoteConfig.label(this, "url_hint")?.let { binding.etUrl.hint = it }
        binding.btnPasteUrl.contentDescription = RemoteConfig.uiText(this, "Paste a video link")
        RemoteConfig.label(this, "whatsapp")?.let { binding.tvWhatsappLabel.text = it }
        RemoteConfig.label(this, "downloads")?.let { binding.tvDownloadsLabel.text = it }
        RemoteConfig.label(this, "telegram")?.let { binding.tvTelegramLabel.text = it }
        RemoteConfig.label(this, "update")?.let { binding.btnUpdateYtDlpMain.text = it }
        RemoteConfig.label(this, "cookies")?.let {
            val label = if (it.equals("Cookies active", ignoreCase = true)) "Cookies Active" else it
            binding.btnOpenCookies.text = label
        }

        val brandStyle = RemoteConfig.textStyle(this, "home", "brand_first")
        binding.tvTitle.setLiveTitle(
            RemoteConfig.label(this, "brand_first") ?: "Asghar",
            RemoteConfig.label(this, "brand_second") ?: "Downloader",
            brandStyle.sizeSp, brandStyle.offsetXDp, brandStyle.offsetYDp
        )

        // 3) The list of the qualities.
        applyRemoteQualities()

        // 4) The status of the cookies is written on the button that opens
        // the cookies screen, so it is put back after the words of the
        // settings have been put on the screen. Otherwise the button would
        // say "Cookies" and the status would be lost.
        refreshCookieHint()

        // 4) The theme.
        applyRemoteTheme()

        // 5) The list of the qualities may have been built again, so the
        // choices are put on their rings once more, and the dot of the
        // chosen one is put back.
        applyHomeLayout()
    }

    /**
     * Puts the parts of the home screen in the order of the settings file
     * and hides the ones that are not wanted.
     */
    private fun applyRemoteSections() {
        val sections = RemoteConfig.sections(this) ?: return
        val container = binding.homeSections ?: return
        // The parts that the file names, in the order of the file.
        val wanted = ArrayList<View>()
        val hidden = ArrayList<View>()
        for ((id, visible) in sections) {
            val view = sectionView(id) ?: continue
            // A part that is not a direct child of the container cannot be
            // put in it: the engine of the engine says that a view can
            // only have one parent, and the app stops when it is given a
            // second one. The part of the engine lives inside the box of
            // the cookies now, so it is only hidden or shown there.
            if (view.parent !== container) {
                view.visibility = if (visible) View.VISIBLE else View.GONE
                continue
            }
            if (visible) wanted.add(view) else hidden.add(view)
        }
        if (wanted.isEmpty() && hidden.isEmpty()) return
        // The parts that the file does not name keep the place they have.
        val named = (wanted + hidden).toSet()
        val rest = ArrayList<View>()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child !in named) rest.add(child)
        }
        container.removeAllViews()
        for (view in wanted) addToContainer(container, view)
        for (view in rest) addToContainer(container, view)
        for (view in hidden) {
            view.visibility = View.GONE
            addToContainer(container, view)
        }
    }

    /**
     * Puts a part into the container, but only when it can be put there.
     *
     * A view can only have one parent. When the settings file names a part
     * that lives inside another part, putting it into the container as well
     * stops the app. That is caught here, and the part is left where it is.
     */
    private fun addToContainer(container: ViewGroup, view: View) {
        val parent = view.parent
        if (parent != null && parent !== container) {
            Log.w("RemoteConfig", "A part was left where it is, because it is inside another part")
            return
        }
        runCatching { container.addView(view) }
    }

    /** The part of the home screen with this name. */
    private fun sectionView(id: String): View? = when (id) {
        "url" -> binding.sectionUrl
        "quality" -> binding.sectionQuality
        "cookies" -> binding.sectionCookies
        // The engine is inside the box of the cookies now, so it is not a
        // part of the screen on its own.
        "ytdlp" -> null
        else -> null
    }

    /**
     * Builds the list of the qualities from the settings file.
     *
     * The names in the file are the ones the app knows: "4k", "1080p",
     * "720p", "480p", "360p", "240p" and "mp3". A name that the app does
     * not know is left out, so that a wrong file cannot break the screen.
     */
    private fun applyRemoteQualities() {
        val names = RemoteConfig.qualities(this) ?: return
        val buttons = listOf(
            binding.rb4k to "4k",
            binding.rb1080p to "1080p",
            binding.rb720p to "720p",
            binding.rb480p to "480p",
            binding.rb360p to "360p",
            binding.rb240p to "240p",
            binding.rbMp3 to "mp3"
        )
        val group = binding.rgQuality
        // The button that is on now is remembered, so that it can be put
        // back when the list is built again.
        val wasChecked = group.checkedRadioButtonId
        group.setOnCheckedChangeListener(null)
        group.removeAllViews()
        var firstId = -1
        var checkedId = -1
        for (name in names) {
            val key = name.lowercase().trim()
            val button = buttons.firstOrNull { it.second == key }?.first ?: continue
            val label = RemoteConfig.label(this, "quality_$key")
            if (label != null) button.text = label
            button.tag = key
            group.addView(button)
            if (firstId < 0) firstId = button.id
            if (button.id == wasChecked) checkedId = button.id
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i) as? android.widget.RadioButton ?: continue
                child.isChecked = child.id == checkedId
            }
            // The dot of the chosen quality follows the choice.
            syncQualitySelection()
        }
        // Preserve the user's selection; otherwise default to 720p when available.
        val toCheck = if (checkedId >= 0) checkedId
            else if (names.any { it.trim().equals("720p", ignoreCase = true) }) binding.rb720p.id
            else firstId
        if (toCheck >= 0) group.check(toCheck)
        // The group only tells the app when the choice really changes.
        // When the same choice is put back, it says nothing at all, and
        // then the dot of the chosen quality would stay missing. So the
        // dot is set here as well, every time the list is built.
        syncQualitySelection()
    }

    /** The look of the app: "dark", "purple" or "light". */
    private fun applyRemoteTheme() {
        when (RemoteConfig.theme(this)?.lowercase()?.trim()) {
            "light" -> binding.root.setBackgroundColor(0xFFF3F4F6.toInt())
            "purple" -> binding.root.setBackgroundColor(0xFF1A0B2E.toInt())
            "dark" -> binding.root.setBackgroundColor(0xFF0A0B10.toInt())
            else -> Unit
        }
    }

    override fun onDestroy() {
        welcomeDialog?.dismiss()
        welcomeDialog = null
        // The thread that reads the engine is not needed any more when the
        // screen is gone, and it would keep the screen alive otherwise.
        engineExecutor.shutdownNow()
        updateExecutor.shutdownNow()
        dateExecutor.shutdownNow()
        mainHandler.removeCallbacks(dateRunnable)
        mainHandler.removeCallbacksAndMessages(null)
        // The screen is taken out of the list of those that want to know
        // about new settings. The home screen and the screen of the
        // downloads can both be open, so neither one may take the place
        // of the other one.
        RemoteConfig.removeSettingsListener(settingsListener)
        settingsListener = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("welcome_shown", welcomeShownThisSession)
        outState.putBoolean("share_popups_suppressed", suppressSharePopups)
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        showPendingStartupAnnouncements()
        // The cookie sets can be changed on the cookies screen, so the hint on
        // the home screen is refreshed every time the app comes back to front.
        refreshCookieHint()
        if (DownloadService.isVpnConnected(this)) refreshCookiesFromInternet()
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        // The engine is brought up to date every time the app comes to
        // front. Nothing is said about it: the date on the home screen
        // changes by itself, and no message is shown.
        engineExecutor.execute {
            runCatching { YoutubeDLManager.updateInBackground(this@MainActivity) }
        }
        // Whether the engine on the phone is the newest one is found out
        // when the app comes to the front, not every few seconds.
        engineExecutor.execute {
            runCatching { refreshEngineState() }
        }
        // The date is looked at again from time to time. The engine is
        // written to the phone while the app is being prepared, and the
        // date is only known after that.
        mainHandler.removeCallbacks(dateRunnable)
        mainHandler.post(dateRunnable)
    }

    /**
     * Shows the date of the YouTube engine that is really installed.
     *
     * Only the date is shown, because that is what matters: a newer date
     * means a newer engine. The full version with the build number is
     * shown in the log of the app and on the Downloads screen.
     */
    private fun refreshEngineDate() {
        if (engineDate.isBlank()) {
            engineDate = "Checking…"
            showEngineLine()
        }
        dateExecutor.execute {
            val date = YoutubeDLManager.installedEngineDateOnly(this)
            val build = YoutubeDLManager.installedEngineBuild(this)
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    val nextDate = if (!date.isNullOrBlank()) date
                        else if (engineDate.isBlank() || engineDate == "Checking…") "Date unknown"
                        else engineDate
                    if (nextDate != engineDate) {
                        engineDate = nextDate
                        showEngineLine()
                    }
                    engineBuild = build
                }
            }
        }
    }

    /**
     * Puts the date of the engine on the screen, with the word that says
     * whether it is the newest one after it.
     *
     * The number of the build is a part of the date, so that the two can
     * be put back together. It is only shown when there is something to
     * say about it: when the engine on the phone is not the newest one.
     * When it is the newest one, the date and the word are enough.
     */
    private fun showEngineLine() {
        binding.tvYtDlpDate.text = engineDate
    }

    /**
     * Says whether the engine on the phone is the newest one, and shows a
     * small mark next to the date when it can be found out.
     *
     * This is not done every few seconds: the date on the screen is put
     * on again and again, but the newest one on github is only looked at
     * from time to time, so that the phone does not keep asking.
     */
    private fun refreshEngineState() {
        YoutubeDLManager.engineState(this) { state ->
            mainHandler.post {
                if (!isFinishing && !isDestroyed) markEngineState(state)
            }
        }
    }

    /**
     * The word that says the engine on the phone is the newest one.
     *
     * It is the word of the settings file. When the file names another
     * word, that one is used, and the number of the build is then shown
     * together with it, because the line is then a bit longer anyway.
     */
    private val LATEST_WORD: String
        get() = RemoteConfig.label(this, "engine_latest") ?: "Latest"

    /**
     * Shows a small mark next to the date of the engine: whether the
     * engine on the phone is the newest one, or whether a newer one is
     * there.
     *
     * The words come from the settings file, so that they can be changed
     * without a new APK. When the file does not name them, the English
     * words are used.
     */
    private fun markEngineState(state: YoutubeDLManager.EngineState) {
        if (state == YoutubeDLManager.EngineState.UNKNOWN) return
        val word = if (state == YoutubeDLManager.EngineState.LATEST) {
            RemoteConfig.label(this, "engine_latest") ?: "Latest"
        } else {
            RemoteConfig.label(this, "engine_newer") ?: "New build"
        }
        engineMarkWord = word
        showEngineLine()
    }

    /**
     * Updates the engine when the small Update button is tapped.
     *
     * One tap is enough: there is no menu in between. While the update is
     * running the button is dimmed and a second tap does nothing, so that
     * the update is not done several times one after the other.
     */
    private fun updateEngineManually() {
        if (updateRunning) {
            Toast.makeText(this, RemoteConfig.uiText(this, "An update is already running…"), Toast.LENGTH_SHORT).show()
            return
        }
        updateRunning = true
        binding.btnUpdateYtDlpMain.isEnabled = false
        binding.btnUpdateYtDlpMain.alpha = 0.5f
        Toast.makeText(this, RemoteConfig.uiText(this, "Update in progress…"), Toast.LENGTH_SHORT).show()
        updateExecutor.execute {
            val result = runCatching { YoutubeDLManager.updateToLatest(this) }
                .getOrDefault(YoutubeDLManager.UpdateResult.FAILED)
            val date = runCatching { YoutubeDLManager.installedEngineDate(this) }.getOrNull()
            // The full date can include a dot and nightly build; only the short date
            // belongs in the narrow home-screen field. Keep full details in the toast.
            val homeDate = runCatching { YoutubeDLManager.installedEngineDateOnly(this) }.getOrNull()
            mainHandler.post {
                updateRunning = false
                if (!isFinishing && !isDestroyed) {
                    binding.btnUpdateYtDlpMain.isEnabled = true
                    binding.btnUpdateYtDlpMain.alpha = 1f
                    engineDate = if (homeDate.isNullOrBlank()) "Date unknown" else homeDate
                    showEngineLine()
                    // The mark next to the date is put right again, so
                    // that it shows the state of the engine that is on the
                    // phone after the update.
                    refreshEngineState()
                    val msg = when (result) {
                        YoutubeDLManager.UpdateResult.UPDATED ->
                            "yt-dlp updated to $date"
                        YoutubeDLManager.UpdateResult.ALREADY_LATEST ->
                            "yt-dlp is already up to date ($date)."
                        YoutubeDLManager.UpdateResult.DEFERRED ->
                            "A download, cookie check or engine update is running. Try again after it finishes."
                        YoutubeDLManager.UpdateResult.NO_INTERNET ->
                            "No internet connection. Connect and try again."
                        YoutubeDLManager.UpdateResult.GITHUB_UNREACHABLE ->
                            "Could not reach the server for the new engine. Try again in a minute."
                        YoutubeDLManager.UpdateResult.ENGINE_UNAVAILABLE ->
                            "The YouTube engine could not be started. Restart the app and try again."
                        YoutubeDLManager.UpdateResult.FAILED ->
                            "The new engine could not be downloaded. Check the connection and try again."
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Shows which cookie set is used for YouTube downloads right on the home
     * screen. YouTube blocks datacenter/VPN addresses, so the person needs to
     * see at a glance whether a signed-in session is in use.
     */
    private fun refreshCookieHint() {
        if (!DownloadService.isVpnConnected(this)) {
            binding.btnOpenCookies.text = RemoteConfig.uiText(this, "Cookies: VPN only")
            return
        }
        val active = CookieStore.activeCustomNamePublic(this)
        // The status is written on the button that opens the cookies
        // screen, so that both things are in one place. The button says
        // "Cookies" when the cookies are the ones that came with the app,
        // and the name of the set when a custom one is being used.
        val shortText: String
        if (active.isNotEmpty()) {
            val health = CookieStore.customHealth(this, active)
            val name = if (active.length > 18) active.take(16) + "…" else active
            shortText = when {
                health.expired -> RemoteConfig.cookiesLabel(this, "custom_expired")
                    ?.replace("{name}", name) ?: "$name expired"
                !health.usable -> "$name needs refresh"
                !health.signedIn -> RemoteConfig.cookiesLabel(this, "custom_not_signed_in")
                    ?.replace("{name}", name) ?: "$name not signed in"
                else -> RemoteConfig.cookiesLabel(this, "custom_active")
                    ?.replace("{name}", name) ?: "$name active"
            }
        } else {
            val health = CookieStore.defaultHealth(this)
            // YouTube refuses the built-in cookies more and more often. When
            // that has been seen, the button says so, because otherwise the
            // person sees "active" while the downloads are being refused.
            val dead = CookieStore.defaultSessionDead(this)
            shortText = when {
                !health.exists -> RemoteConfig.cookiesLabel(this, "none")
                    ?: "Cookies: none"
                health.expired -> RemoteConfig.cookiesLabel(this, "expired")
                    ?: "Cookies: expired"
                !health.usable -> "Cookies: needs refresh"
                dead -> RemoteConfig.cookiesLabel(this, "not_accepted")
                    ?: "Cookies: not accepted"
                else -> RemoteConfig.cookiesLabel(this, "default_active")
                    ?: "Cookies Active"
            }
        }
        val finalText = if (shortText.equals("Cookies active", ignoreCase = true)) {
            "Cookies Active"
        } else {
            shortText
        }
        binding.btnOpenCookies.text = finalText
    }

    private var welcomeDialog: com.asghar.downloader.dialogs.WelcomeDialog? = null
    private var welcomeShownThisSession: Boolean = false

    private fun showWelcomeDialog() {
        if (isFinishing || isDestroyed) return
        if (welcomeShownThisSession) return

        if (!com.asghar.downloader.dialogs.WelcomeDialogSpec.WELCOME_SHOW_EVERY_LAUNCH) {
            val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
            if (prefs.getBoolean(com.asghar.downloader.dialogs.WelcomeDialogSpec.PREF_KEY_HAS_SHOWN_WELCOME, false)) {
                return
            }
            prefs.edit().putBoolean(com.asghar.downloader.dialogs.WelcomeDialogSpec.PREF_KEY_HAS_SHOWN_WELCOME, true).apply()
        }

        welcomeShownThisSession = true

        val permissionsAsked = java.util.concurrent.atomic.AtomicBoolean(false)
        val askOnce = {
            if (permissionsAsked.compareAndSet(false, true)) requestRequiredPermissions()
        }

        welcomeDialog = com.asghar.downloader.dialogs.WelcomeDialog(this) {
            askOnce()
        }
        welcomeDialog?.show()
    }

    private fun showOpeningMessage() {
        // Reuse the same animated gradient view used for the home-screen
        // title, so the welcome dialog's heading animates exactly like it
        // used to (colorful gradient sweep + lightning glow), instead of a
        // plain static TextView.
        val density = resources.displayMetrics.density
        val content = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // The window is only as big as the words need. The extra
            // space around them is taken away, so that the window is not
            // taller than the message.
            setPadding((18 * density).toInt(), (6 * density).toInt(), (18 * density).toInt(), (2 * density).toInt())
        }
        val titleView = com.asghar.downloader.views.GradientTextView(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                (46 * density).toInt()
            )
            // The name of the app on the welcome window comes from the
            // settings file, so that it can be changed without a new APK.
            RemoteConfig.dialogText(this@MainActivity, "title")?.let { setTitle(it) }
            // The name of the app is written in the middle of the view by
            // the view itself, so it stays in the middle of the window.
        }
        val messageView = android.widget.TextView(this).apply {
            // The words come from the settings file, so that they can be
            // changed without a new APK.
            text = RemoteConfig.dialogText(this@MainActivity, "body")
                ?: (UiTextDefaults.get("greeting_prefix") + " " + UiTextDefaults.get("greeting_first") + " " +
                    UiTextDefaults.get("greeting_second") + "\n\n" + UiTextDefaults.get("message_line_1") + " " +
                    UiTextDefaults.get("message_line_2"))
            setTextColor(0xFF20202A.toInt())
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.START
            setLineSpacing(1f, 1.02f)
            setPadding((2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
        }
        content.addView(titleView)
        content.addView(messageView)

        // The small note under the message - the line that says that only
        // own content should be downloaded. It is a part of its own in the
        // settings file, so that it can be taken away without changing the
        // rest of the message.
        val noteText = RemoteConfig.dialogText(this@MainActivity, "note")
        if (!noteText.isNullOrBlank()) {
            val noteView = android.widget.TextView(this).apply {
                text = noteText
                setTextColor(0xFF4A4A55.toInt())
                textSize = 12f
                gravity = android.view.Gravity.START
                setLineSpacing(0f, 1f)
                setPadding((2 * density).toInt(), (8 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
            }
            content.addView(noteView)
        }

        // The permissions are asked for once and once only: the button,
        // the tap outside the window and the closing of the window all
        // come here, and only the first one counts.
        val permissionsAsked = java.util.concurrent.atomic.AtomicBoolean(false)
        val askOnce = {
            if (permissionsAsked.compareAndSet(false, true)) requestRequiredPermissions()
        }
        val dialog = AlertDialog.Builder(this)
            .setView(content)
            .setPositiveButton(RemoteConfig.dialogLabel(this, "get_started") ?: "GET STARTED") { _, _ -> askOnce() }
            // The window can be closed by a tap outside it as well, not
            // only by the button. The person should not be stuck on it.
            .setCancelable(true)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(0xFF8B5CF6.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            // The window is only as wide and as tall as the words need.
            dialog.window?.let { w ->
                val screenWidth = resources.displayMetrics.widthPixels
                val wanted = (screenWidth * 0.86f).toInt()
                w.setLayout(wanted, android.view.WindowManager.LayoutParams.WRAP_CONTENT)
                // The space around the words that the window adds by
                // itself is taken away.
                val decor = w.decorView
                val pad = (18 * density).toInt()
                decor.setPadding(pad, (4 * density).toInt(), pad, 0)
            }
            // Safety net: force the gradient title to (re)start its
            // animation once the dialog window is actually visible, in
            // case onAttachedToWindow fired before the window was ready
            // to animate.
            titleView.restartAnimation()
        }
        // A tap on the dark space around the window closes it as well.
        dialog.setOnCancelListener { askOnce() }
        dialog.setOnDismissListener { askOnce() }
        dialog.show()
    }

    /** Initialize yt-dlp/FFmpeg once while the home screen is open so the first download does not wait. */
    private fun prepareEngine() {
        engineReady = false
        binding.tvEngineStatus.text = "Preparing YouTube engine…"
        binding.btnDownload.isEnabled = false
        thread(name = "engine-init") {
            // Startup is strictly offline: only initialize the bundled engine.
            val initialized = YoutubeDLManager.ready || YoutubeDLManager.init(this@MainActivity) || YoutubeDLManager.init(this@MainActivity)
            val ok = initialized && YoutubeDLManager.ready
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                engineReady = ok
                binding.tvEngineStatus.text = if (ok) "Downloader ready" else "Downloader unavailable"
                binding.btnDownload.isEnabled = ok
                // The first download has priority; the manager defers updates while it runs.
                if (ok) runCatching { YoutubeDLManager.updateInBackground(this@MainActivity) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            suppressSharePopups = true
            welcomeDialog?.dismiss()
            acceptSharedIntent(intent)
        }
    }

    private fun acceptSharedIntent(intent: Intent) {
        val sharedText = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
        val url = SharedLinkParser.extract(sharedText) ?: intent.clipData?.let { clip ->
            (0 until clip.itemCount).firstNotNullOfOrNull { index ->
                SharedLinkParser.extract(clip.getItemAt(index).text)
            }
        }
        if (url == null || LinkParser.detectPlatform(url) == "Unknown") {
            Toast.makeText(this, RemoteConfig.uiText(this, "No valid video link was found in the share."), Toast.LENGTH_LONG).show()
            return
        }
        binding.etUrl.setText(url)
    }

    private fun pasteClipboardVideoLink() {
        val url = runCatching {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = clipboard.primaryClip ?: return@runCatching null
            (0 until minOf(clip.itemCount, 20)).firstNotNullOfOrNull { index ->
                val item = clip.getItemAt(index)
                ClipboardVideoLinkParser.extract(item.text ?: item.uri?.toString())
            }
        }.getOrNull()
        if (url == null) {
            // Leave any existing input untouched; this message already has a JSON binding.
            Toast.makeText(this, RemoteConfig.uiText(this, "Paste a video link"), Toast.LENGTH_SHORT).show()
            return
        }
        binding.etUrl.setText(url) // paste only; quality and Download stay under user control
    }

    private fun startSelectedDownload() {
        if (!engineReady) {
            Toast.makeText(this, RemoteConfig.uiText(this, "Downloader is still preparing"), Toast.LENGTH_SHORT).show()
            return
        }
        val url = binding.etUrl.text.toString().trim()
        if (url.isEmpty()) {
            binding.etUrl.error = RemoteConfig.uiText(this, "Paste a video link")
            return
        }
        if (LinkParser.detectPlatform(url) == "Unknown") {
            Toast.makeText(this, RemoteConfig.uiText(this, "Invalid or unsupported URL"), Toast.LENGTH_SHORT).show()
            return
        }
        val selectedId = binding.rgQuality.checkedRadioButtonId
        if (selectedId == -1) {
            Toast.makeText(this, RemoteConfig.uiText(this, "Select a quality first"), Toast.LENGTH_SHORT).show()
            return
        }
        val quality = when (selectedId) {
            binding.rb4k.id -> "4k"
            binding.rb1080p.id -> "1080p"
            binding.rb720p.id -> "720p"
            binding.rb480p.id -> "480p"
            binding.rb360p.id -> "360p"
            binding.rb240p.id -> "240p"
            binding.rbMp3.id -> "mp3"
            else -> findViewById<RadioButton>(selectedId)?.tag?.toString()?.lowercase() ?: "720p"
        }
        val vpnActive = DownloadService.isVpnConnected(this)
        val intent = Intent(this, DownloadService::class.java).apply {
            putExtra("ACTION", "START")
            putExtra("URL", url)
            putExtra("QUALITY", quality)
            putExtra("VPN_ACTIVE", vpnActive)
        }
        try {
            // Foreground service: the download keeps running while another
            // app (Facebook, browser, ...) is in front of this one.
            checkNotNull(ContextCompat.startForegroundService(this, intent))
        } catch (_: Exception) {
            Toast.makeText(this, RemoteConfig.uiText(this, "Could not start the download. Please try again."), Toast.LENGTH_LONG).show()
            return
        }
        binding.etUrl.setText("")
        // The download goes on in the background, and the screen that shows
        // the progress of it is opened right away. That is where the person
        // wants to be after a tap on DOWNLOAD.
        startActivity(Intent(this, MyDownloadsActivity::class.java).apply {
            putExtra(MyDownloadsActivity.EXTRA_STARTED_TYPE, if (quality == "mp3") "audio" else "video")
        })
    }

    private fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, RemoteConfig.uiText(this, "Could not open link"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestRequiredPermissions() {
        // Downloads are written through MediaStore.Downloads on Android 10+, so no
        // runtime storage permission is required on those versions. The legacy
        // WRITE_EXTERNAL_STORAGE permission is only needed on Android 9 and below.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    /**
     * The mark of the words that are written in the second face.
     *
     * The line under the name of the app and the words of the tab of the
     * card of the qualities stand on their own, and they look better in
     * a face that is not the face of the whole screen.
     */
    private val SECOND_FACE = "second-face"
}

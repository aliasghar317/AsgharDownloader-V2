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
import com.asghar.downloader.databinding.ActivityMainBinding
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.EdgeToEdge
import com.asghar.downloader.utils.LinkParser
import com.asghar.downloader.utils.YoutubeDLManager
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    /** The place of this screen in the list of those that want to know
     *  when new settings have arrived. */
    private var settingsListener: (() -> Unit)? = null
    private lateinit var binding: ActivityMainBinding
    private var engineReady = false

    // The engine is checked and updated on its own thread, so that the home
    // screen never waits for a download of 3 MB.
    private val engineExecutor = Executors.newSingleThreadExecutor()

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
        // The insets are put on the content, not on the root: the neon
        // background of the root must stay edge to edge, under the status
        // bar and the navigation bar, while the content keeps its padding.
        EdgeToEdge.apply(binding.homeContent)
        // Wire the XML quality rows immediately. On a fresh install the
        // remote quality list is not cached yet, so its first read can be
        // empty while the remote settings download runs in the background.
        bindQualitySelectionHandlers()

        binding.btnDownload.setOnClickListener { startSelectedDownload() }
        // The date of the engine opens the cookies screen. The Update button
        // next to it does the update on its own - there is no menu in
        // between, one tap is enough.
        binding.tvYtDlpDate.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        binding.btnUpdateYtDlpMain.setOnClickListener { updateEngineManually() }
        binding.btnOpenCookies.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        // The whole cookie row is a tap target as well, so the screen opens
        // from the icon, the words and the check badge alike.
        applyBrandTypefaces()
        setQualityHeading(binding.tvQualityLabel.text.toString())
        positionTitleCrown()
        installDownloadPressFeedback()
        binding.rowCookies.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        // The round button on the right of the link field empties it.
        binding.btnClearUrl.setOnClickListener { binding.etUrl.setText("") }
        // The addresses come from the settings file, so that they can be
        // changed without a new APK.
        binding.btnWhatsapp.setOnClickListener {
            openUrl(RemoteConfig.linkUrl(this, "whatsapp") ?: "https://wa.me/923093472919")
        }
        binding.btnTelegram.setOnClickListener {
            openUrl(RemoteConfig.linkUrl(this, "telegram") ?: "https://t.me/FsOfFullMargin")
        }
        binding.btnDownloads.setOnClickListener { startActivity(Intent(this, MyDownloadsActivity::class.java)) }
        // The settings are read again by hand when something must be there
        // right now. The app does it by itself every few hours as well.
        // The small "Updates" button that used to be at the bottom is gone.
        // The same work is done by holding the name of the app at the top,
        // so that there is only one button for the engine on the screen.
        binding.tvTitle.setOnLongClickListener {
            forceRemoteRefresh()
            true
        }

        showOpeningMessage()
        prepareEngine()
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
                    // The message and the small window are shown now, when
                    // the settings that were on the phone have been
                    // replaced by the ones from the internet. They are
                    // shown once each, so that the same one does not come
                    // back every time the app is opened.
                    showRemoteMessage()
                    showRemotePopup()
                }
            }
        }
        settingsListener?.let { RemoteConfig.addSettingsListener(it) }
        RemoteConfig.refresh(this)
        showRemoteMessage()
        showRemotePopup()
        // The cookies are brought up to date a little later, because the
        // place they come from is in the settings file and that file is
        // still being read.
        mainHandler.postDelayed({ refreshCookiesFromInternet() }, 6000L)
    }

    /**
     * Brings the settings from the internet again, right now.
     *
     * The small button at the bottom of the home screen does this. A short
     * message says that it worked, so that the person knows that the new
     * settings are really there.
     */
    /**
     * Puts the brand faces on every text of the home screen.
     *
     * The device this app was screenshotted on renders its system font in
     * a serif face, so the faces cannot be inherited from the device: they
     * are chosen here, per role, from the ones that ship in the assets.
     */
    private fun applyBrandTypefaces() {
        fun walk(v: android.view.View) {
            if (v is android.widget.TextView && v.id != R.id.ivTitleCrown &&
                v !is com.asghar.downloader.views.BrandTitleView) {
                v.typeface = when (v.id) {
                    R.id.tvHeaderTagline, R.id.tvFooterTagline ->
                        com.asghar.downloader.views.BrandTypefaces.italic(this)
                    R.id.btnDownloadLabel, R.id.tvQualityLabel, R.id.btnOpenCookies,
                    R.id.tvYtDlpDate, R.id.btnUpdateYtDlpMain ->
                        com.asghar.downloader.views.BrandTypefaces.bold(this)
                    R.id.tvWhatsappLabel, R.id.tvDownloadsLabel, R.id.tvTelegramLabel ->
                        com.asghar.downloader.views.BrandTypefaces.semibold(this)
                    else -> com.asghar.downloader.views.BrandTypefaces.regular(this)
                }
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(binding.root)
    }

    /** Capitalizes and emphasizes the Q in the quality heading. */
    private fun setQualityHeading(label: String) {
        val normalized = label.replace(Regex("(?i)quality"), "Quality")
        val q = normalized.indexOf("Quality")
        if (q < 0) {
            binding.tvQualityLabel.text = label
            return
        }
        val styled = android.text.SpannableString(normalized)
        styled.setSpan(
            android.text.style.RelativeSizeSpan(1.2f),
            q,
            q + 1,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        binding.tvQualityLabel.text = styled
    }

    /** Places the crown sticker above the final letters of Downloader. */
    private fun positionTitleCrown() {
        val title = binding.tvTitle
        val crown = binding.ivTitleCrown
        val density = resources.displayMetrics.density
        // Keep the actual crown emoji and give it a soft golden sticker glow.
        crown.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
        crown.setShadowLayer(5f * density, 0f, 0f, 0xFFFFC83D.toInt())
        title.post {
            if (title.width > 0 && crown.width > 0) {
                // Keep the crown above the ending "er", as in the supplied
                // reference, rather than over the join between the two words.
                crown.x = title.x + title.width - crown.width + 2f * resources.displayMetrics.density
                crown.translationY = -10f * resources.displayMetrics.density
            }
        }
    }

    /** A brief scale-and-lift response on press, while preserving the click. */
    private fun installDownloadPressFeedback() {
        val container = binding.downloadButtonContainer
        val button = binding.btnDownload
        val lift = 2f * resources.displayMetrics.density
        button.setOnTouchListener { _, event ->
            if (!button.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    container.animate().cancel()
                    container.animate().scaleX(0.985f).scaleY(0.94f)
                        .translationY(lift).setDuration(85L).start()
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    container.animate().cancel()
                    container.animate().scaleX(1f).scaleY(1f)
                        .translationY(0f).setDuration(135L).start()
                }
            }
            // Let the underlying button receive the gesture and run its
            // existing download click listener.
            false
        }
    }

    private fun forceRemoteRefresh() {
        RemoteConfig.refresh(this, force = true)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                // The settings that were read are put on the screen.
                applyRemoteSettings()
                Toast.makeText(this, "Updates are being fetched", Toast.LENGTH_SHORT).show()
            }
        }, 3000L)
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
     * Brings the built-in cookies up to date when they are old.
     *
     * It happens in the background and nothing is said about it. The
     * download of the fresh cookies is made by [CookieStore] and the file
     * on the phone is only replaced when the new one really is a cookie
     * file.
     */
    private fun refreshCookiesFromInternet() {
        engineExecutor.execute {
            runCatching { CookieStore.refreshDefaultCookiesFromInternet(this@MainActivity) }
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
        RemoteConfig.label(this, "download")?.let { binding.btnDownloadLabel.text = it }
        RemoteConfig.label(this, "quality")?.let { setQualityHeading(it) }
        RemoteConfig.label(this, "url_hint")?.let { binding.etUrl.hint = it }
        RemoteConfig.label(this, "whatsapp")?.let { binding.tvWhatsappLabel.text = it }
        RemoteConfig.label(this, "downloads")?.let { binding.tvDownloadsLabel.text = it }
        RemoteConfig.label(this, "telegram")?.let { binding.tvTelegramLabel.text = it }
        RemoteConfig.label(this, "update")?.let { binding.btnUpdateYtDlpMain.text = it }
        RemoteConfig.label(this, "cookies")?.let { binding.btnOpenCookies.text = it }

        // 3) The list of the qualities.
        applyRemoteQualities()

        // 4) The status of the cookies is written on the button that opens
        // the cookies screen, so it is put back after the words of the
        // settings have been put on the screen. Otherwise the button would
        // say "Cookies" and the status would be lost.
        refreshCookieHint()

        // 4) The theme.
        applyRemoteTheme()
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
     * Installs selection handlers on whichever quality rows currently exist.
     * This is called on the XML-inflated rows before RemoteConfig is fetched,
     * and again after the remote list reorders/rebuilds those same buttons.
     */
    private fun bindQualitySelectionHandlers() {
        val group = binding.rgQuality
        for (i in 0 until group.childCount) {
            val button = group.getChildAt(i) as? RadioButton ?: continue
            button.setOnClickListener {
                group.check(button.id)
                if (!button.isChecked) button.isChecked = true
            }
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i) as? RadioButton ?: continue
                child.isChecked = child.id == checkedId
            }
        }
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
            group.addView(button)
            if (firstId < 0) firstId = button.id
            if (button.id == wasChecked) checkedId = button.id
        }
        bindQualitySelectionHandlers()
        // The button that was on stays on. When there is none, the first
        // one is used.
        val toCheck = if (checkedId >= 0) checkedId else firstId
        if (toCheck >= 0) group.check(toCheck)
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
        // The thread that reads the engine is not needed any more when the
        // screen is gone, and it would keep the screen alive otherwise.
        engineExecutor.shutdownNow()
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

    override fun onResume() {
        super.onResume()
        // The cookie sets can be changed on the cookies screen, so the hint on
        // the home screen is refreshed every time the app comes back to front.
        refreshCookieHint()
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
        engineDate = "Checking…"
        showEngineLine()
        dateExecutor.execute {
            val date = YoutubeDLManager.installedEngineDateOnly(this)
            val build = YoutubeDLManager.installedEngineBuild(this)
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    engineDate = if (date.isNullOrBlank()) "Date unknown" else date
                    engineBuild = build
                    showEngineLine()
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
        val date = engineDate
        val word = engineMarkWord
        val build = engineBuild
        val text = when {
            // The engine on the phone is the newest one: the date and the
            // word are enough.
            word.isBlank() -> date
            word == LATEST_WORD -> "$date · $word"
            // The engine on the phone is older: the number of the build
            // is shown as well, so that the person can see which one it
            // is.
            build.isBlank() -> "$date · $word"
            else -> "$date · $build · $word"
        }
        binding.tvYtDlpDate.text = text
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
            Toast.makeText(this, "An update is already running…", Toast.LENGTH_SHORT).show()
            return
        }
        updateRunning = true
        binding.btnUpdateYtDlpMain.isEnabled = false
        binding.btnUpdateYtDlpMain.alpha = 0.5f
        Toast.makeText(this, "Update in progress…", Toast.LENGTH_SHORT).show()
        engineExecutor.execute {
            val result = YoutubeDLManager.updateToLatest(this)
            val date = YoutubeDLManager.installedEngineDate(this)
            mainHandler.post {
                updateRunning = false
                if (!isFinishing && !isDestroyed) {
                    binding.btnUpdateYtDlpMain.isEnabled = true
                    binding.btnUpdateYtDlpMain.alpha = 1f
                    engineDate = if (date.isNullOrBlank()) "Date unknown" else date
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
                dead -> RemoteConfig.cookiesLabel(this, "not_accepted")
                    ?: "Cookies: not accepted"
                else -> RemoteConfig.cookiesLabel(this, "default_active")
                    ?: "Cookies active"
            }
        }
        binding.btnOpenCookies.text = shortText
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
                ?: "Welcome to Asghar Downloader\n\nPaste a video link, choose your preferred quality, and tap Download."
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
        // The pill is the thing that is switched off; the word on it is
        // dimmed with it, because the word sits in a label of its own now
        // so that the icon and the word can be centred together.
        binding.btnDownload.isEnabled = false
        binding.btnDownloadLabel.isEnabled = false
        thread(name = "engine-init") {
            // Startup is strictly offline: only initialize the bundled engine.
            val initialized = YoutubeDLManager.init(this@MainActivity)
            val ok = initialized && YoutubeDLManager.ready
            // The engine is brought up to date in the background. Nothing is
            // said about it: the person sees the new date in the version
            // line on the Downloads screen, and nothing else changes.
            if (ok) {
                runCatching { YoutubeDLManager.updateInBackground(this@MainActivity) }
            }
            runOnUiThread {
                engineReady = ok
                binding.tvEngineStatus.text = if (ok) "Downloader ready" else "Downloader unavailable"
                binding.btnDownload.isEnabled = ok
                binding.btnDownloadLabel.isEnabled = ok
            }
        }
    }

    private fun startSelectedDownload() {
        if (!engineReady) {
            Toast.makeText(this, "Downloader is still preparing", Toast.LENGTH_SHORT).show()
            return
        }
        val url = binding.etUrl.text.toString().trim()
        if (url.isEmpty()) {
            // The message is a toast and not the error of the field: the
            // inline error paints a red badge inside the link card and a
            // tooltip under it, and that tooltip landed on top of the
            // download button instead of sitting with the design.
            Toast.makeText(this, "Paste a video link", Toast.LENGTH_SHORT).show()
            return
        }
        if (LinkParser.detectPlatform(url) == "Unknown") {
            Toast.makeText(this, "Invalid or unsupported URL", Toast.LENGTH_SHORT).show()
            return
        }
        val selectedId = binding.rgQuality.checkedRadioButtonId
        if (selectedId == -1) {
            Toast.makeText(this, "Select a quality first", Toast.LENGTH_SHORT).show()
            return
        }
        val quality = findViewById<RadioButton>(selectedId).tag?.toString() ?: "1080p"
        val intent = Intent(this, DownloadService::class.java).apply {
            putExtra("ACTION", "START")
            putExtra("URL", url)
            putExtra("QUALITY", quality)
        }
        startService(intent)
        binding.etUrl.setText("")
        // The download goes on in the background, and the screen that shows
        // the progress of it is opened right away. That is where the person
        // wants to be after a tap on DOWNLOAD.
        startActivity(Intent(this, MyDownloadsActivity::class.java))
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open link", Toast.LENGTH_SHORT).show()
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
}

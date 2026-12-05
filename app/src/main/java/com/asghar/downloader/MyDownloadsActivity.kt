package com.asghar.downloader

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.asghar.downloader.adapters.DownloadsAdapter
import com.asghar.downloader.databinding.ActivityMyDownloadsBinding
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.CrashReporter
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.views.DownloadsBgSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

class MyDownloadsActivity : AppCompatActivity() {

    /** The place of this screen in the list of those that want to know
     *  when new settings have arrived. */
    private var settingsListener: (() -> Unit)? = null
    private lateinit var binding: ActivityMyDownloadsBinding
    private lateinit var mainAdapter: DownloadsAdapter
    private val handler = Handler(Looper.getMainLooper())
    private var backgroundArtMode = false
    private var statusBarInsetPx = 0
    private var navigationBarInsetPx = 0
    private var lastBackgroundWidth = -1
    private var lastBackgroundHeight = -1
    private var lastBackgroundStatusInset = -1
    private var lastBackgroundNavigationInset = -1

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 600L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMyDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = DownloadsBgSpec.NAVIGATION_COLOR
        binding.navScrim.setBackgroundColor(DownloadsBgSpec.NAVIGATION_COLOR)
        WindowInsetsControllerCompat(window, binding.root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        backgroundArtMode = binding.downloadsBackground.loadBackground()
        if (backgroundArtMode) {
            configureBackgroundArt()
        } else {
            binding.tvTitle.setShadowLayer(
                10f * resources.displayMetrics.density, 0f, 0f,
                android.graphics.Color.parseColor("#9D795BFF")
            )
        }
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyBackgroundBounds() }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            statusBarInsetPx = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            navigationBarInsetPx = bars.bottom
            binding.downloadsBackground.setSystemInsets(statusBarInsetPx, navigationBarInsetPx)
            binding.downloadsContent.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            binding.downloadsRibbons.setNavigationBarInset(bars.bottom)
            val navParams = binding.navScrim.layoutParams
            navParams.height = bars.bottom
            binding.navScrim.layoutParams = navParams
            binding.navScrim.visibility = if (bars.bottom > 0) View.VISIBLE else View.GONE
            if (!backgroundArtMode) {
                (binding.bottomDecoration.layoutParams as FrameLayout.LayoutParams).apply {
                    bottomMargin = bars.bottom + (10 * resources.displayMetrics.density).toInt()
                }.also { binding.bottomDecoration.layoutParams = it }
            }
            applyBackgroundBounds()
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
        val action: (DownloadStore.Task, String) -> Unit = { task, command ->
            val intent = Intent(this, DownloadService::class.java).apply {
                putExtra("ACTION", command)
                putExtra("TASK_ID", task.id)
            }
            startService(intent)
        }

        mainAdapter = DownloadsAdapter(this, action, ::updateStorageSummary)
        mainAdapter.backgroundArtMode = backgroundArtMode
        binding.rvMain.layoutManager = LinearLayoutManager(this)
        binding.rvMain.adapter = mainAdapter
        binding.rvMain.itemAnimator = null
        binding.rvMain.setHasFixedSize(true)
        binding.rvMain.setItemViewCacheSize(6)
        showAppBuild()
        binding.btnBack.setOnClickListener { finish() }
        // The words and the parts of this screen come from the settings
        // file, so that they can be changed without a new APK.
        applyRemoteDownloadsSettings()
        loadCookieStatus()

        // The settings are read from the internet in the background. When
        // they arrive, the parts of this screen that can be hidden are put
        // right again - otherwise the line about the cookies or the line
        // about the build would stay on the screen until the app is opened
        // the next time.
        settingsListener = {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) applyRemoteDownloadsSettings()
            }
        }
        // The screen is put in the list of those that want to know when
        // new settings have arrived. The home screen can be open at the
        // same time, so neither one may take the place of the other one.
        settingsListener?.let { RemoteConfig.addSettingsListener(it) }

        // The file is read here as well, so that the parts of this screen
        // that the file says are to be hidden are hidden even when the
        // home screen was not opened for a long time. Nothing is shown to
        // the person: a failure here is not an error for them.
        RemoteConfig.refresh(this)
    }

    private fun configureBackgroundArt() {
        binding.downloadsRibbons.visibility = View.GONE
        binding.bottomDecoration.visibility = View.GONE
        binding.ivDownloadsSparkle.clearAnimation()

        moveToRoot(binding.rvMain)
        moveToRoot(binding.tvEmpty)
        moveToRoot(binding.tvTitle)
        moveToRoot(binding.btnBack)
        binding.downloadsContent.visibility = View.GONE

        binding.btnBack.apply {
            setImageDrawable(null)
            imageTintList = null
            background = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                this@MyDownloadsActivity, R.drawable.downloads_back_ripple
            )
            contentDescription = "Back"
            isClickable = true
            isFocusable = true
            setPadding(0, 0, 0, 0)
        }
        binding.tvTitle.apply {
            dualGlowEnabled = true
            paint.clearShadowLayer()
            visibility = View.VISIBLE
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, DownloadsBgSpec.TITLE_TEXT_SP)
        }
        binding.tvStorageTitle.visibility = View.VISIBLE
        binding.tvStorageAvailable.visibility = View.VISIBLE
        binding.tvStorageTitle.setShadowLayer(
            DownloadsBgSpec.STORAGE_TITLE_GLOW_RADIUS_DP * resources.displayMetrics.density,
            0f, 0f, DownloadsBgSpec.STORAGE_TITLE_GLOW_COLOR
        )
        binding.tvEmpty.apply {
            setTextColor(DownloadsBgSpec.EMPTY_LAVENDER)
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(
                dp(DownloadsBgSpec.EMPTY_HORIZONTAL_PADDING_DP), 0,
                dp(DownloadsBgSpec.EMPTY_HORIZONTAL_PADDING_DP), 0
            )
        }
        binding.rvMain.apply {
            background = null
            clipChildren = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, dp(DownloadsBgSpec.LIST_TOP_PADDING_DP), 0, dp(DownloadsBgSpec.LIST_BOTTOM_PADDING_DP))
            setVerticalFadingEdgeEnabled(true)
            setFadingEdgeLength(dp(DownloadsBgSpec.LIST_FADE_DP))
        }
    }

    private fun moveToRoot(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
        binding.root.addView(view)
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun applyBackgroundBounds() {
        if (!backgroundArtMode) return
        val width = binding.root.width
        val height = binding.root.height
        if (width <= 0 || height <= 0) return

        val scale = width / DownloadsBgSpec.IMAGE_WIDTH
        val textScale = (width / resources.displayMetrics.density / DownloadsBgSpec.REFERENCE_TEXT_WIDTH_DP)
            .coerceIn(DownloadsBgSpec.TEXT_SCALE_MIN, DownloadsBgSpec.TEXT_SCALE_MAX)
        val shift = max(0f, statusBarInsetPx - DownloadsBgSpec.STATUS_ANCHOR_Y * scale)
        // The background's top slice includes the downloaded banner. Let the
        // scrolling list begin a little before the slice ends so its first row
        // doesn't look stranded far below that banner.
        val listTop = shift + DownloadsBgSpec.TOP_SLICE_HEIGHT * scale - dp(DownloadsBgSpec.LIST_TOP_OVERLAP_DP)
        val bottomSliceTop = height - navigationBarInsetPx - DownloadsBgSpec.BOTTOM_SLICE_HEIGHT * scale
        val listBottom = bottomSliceTop - dp(DownloadsBgSpec.LIST_BOTTOM_GAP_DP)
        val listHeight = (listBottom - listTop).roundToInt().coerceAtLeast(0)
        if (width == lastBackgroundWidth && height == lastBackgroundHeight &&
            statusBarInsetPx == lastBackgroundStatusInset && navigationBarInsetPx == lastBackgroundNavigationInset
        ) {
            positionEmptyState(width, listTop, listHeight)
            return
        }
        lastBackgroundWidth = width
        lastBackgroundHeight = height
        lastBackgroundStatusInset = statusBarInsetPx
        lastBackgroundNavigationInset = navigationBarInsetPx

        val titleWidth = ((DownloadsBgSpec.TITLE_RIGHT - DownloadsBgSpec.TITLE_LEFT) * scale)
            .roundToInt().coerceAtMost(width - (DownloadsBgSpec.TITLE_LEFT * scale).roundToInt()).coerceAtLeast(1)
        binding.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, DownloadsBgSpec.TITLE_TEXT_SP * textScale)
        val titleFont = binding.tvTitle.paint.fontMetricsInt
        val titleHeight = (titleFont.bottom - titleFont.top + binding.tvTitle.paddingTop + binding.tvTitle.paddingBottom).coerceAtLeast(dp(1f))
        binding.tvTitle.layoutParams = FrameLayout.LayoutParams(titleWidth, titleHeight).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (DownloadsBgSpec.TITLE_LEFT * scale).roundToInt()
            topMargin = (shift + DownloadsBgSpec.TITLE_CENTER_Y * scale - titleHeight / 2f).roundToInt()
        }

        val storageWidth = ((DownloadsBgSpec.STORAGE_RIGHT - DownloadsBgSpec.STORAGE_LEFT) * scale)
            .roundToInt().coerceAtLeast(1)
        binding.tvStorageTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, DownloadsBgSpec.STORAGE_TITLE_TEXT_SP * textScale)
        val storageTitleFont = binding.tvStorageTitle.paint.fontMetricsInt
        val storageTitleHeight = (storageTitleFont.bottom - storageTitleFont.top + binding.tvStorageTitle.paddingTop + binding.tvStorageTitle.paddingBottom).coerceAtLeast(dp(1f))
        binding.tvStorageTitle.layoutParams = FrameLayout.LayoutParams(storageWidth, storageTitleHeight).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (DownloadsBgSpec.STORAGE_LEFT * scale).roundToInt()
            topMargin = (shift + DownloadsBgSpec.STORAGE_TITLE_CENTER_Y * scale - storageTitleHeight / 2f).roundToInt()
        }

        binding.tvStorageAvailable.setTextSize(TypedValue.COMPLEX_UNIT_SP, DownloadsBgSpec.STORAGE_VALUE_TEXT_SP * textScale)
        val scaledDensity = resources.displayMetrics.scaledDensity
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            binding.tvStorageAvailable,
            (DownloadsBgSpec.STORAGE_VALUE_MIN_SP * textScale * scaledDensity).roundToInt().coerceAtLeast(1),
            (DownloadsBgSpec.STORAGE_VALUE_TEXT_SP * textScale * scaledDensity).roundToInt().coerceAtLeast(1),
            scaledDensity.roundToInt().coerceAtLeast(1),
            TypedValue.COMPLEX_UNIT_PX
        )
        val storageValueFont = binding.tvStorageAvailable.paint.fontMetricsInt
        val storageValueHeight = (storageValueFont.bottom - storageValueFont.top + binding.tvStorageAvailable.paddingTop + binding.tvStorageAvailable.paddingBottom).coerceAtLeast(dp(1f))
        binding.tvStorageAvailable.layoutParams = FrameLayout.LayoutParams(storageWidth, storageValueHeight).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (DownloadsBgSpec.STORAGE_LEFT * scale).roundToInt()
            topMargin = (shift + DownloadsBgSpec.STORAGE_VALUE_CENTER_Y * scale - storageValueHeight / 2f).roundToInt()
        }

        val backSize = max(
            DownloadsBgSpec.BACK_SIZE * scale,
            dp(DownloadsBgSpec.BACK_MIN_TOUCH_DP).toFloat()
        ).roundToInt()
        binding.btnBack.layoutParams = FrameLayout.LayoutParams(backSize, backSize).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (DownloadsBgSpec.BACK_CENTER_X * scale - backSize / 2f).roundToInt()
            topMargin = (shift + DownloadsBgSpec.BACK_CENTER_Y * scale - backSize / 2f).roundToInt()
        }

        binding.rvMain.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            listHeight
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            topMargin = listTop.roundToInt()
        }
        binding.tvEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, DownloadsBgSpec.EMPTY_TEXT_SP * textScale)
        positionEmptyState(width, listTop, listHeight)
        binding.downloadsBackground.setDebugListBounds(listTop, listBottom)
    }

    private fun positionEmptyState(width: Int, listTop: Float, listHeight: Int) {
        if (!backgroundArtMode || width <= 0) return
        binding.tvEmpty.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(listHeight, View.MeasureSpec.AT_MOST)
        )
        val topMargin = (listTop + (listHeight - binding.tvEmpty.measuredHeight) / 2f).roundToInt()
        val current = binding.tvEmpty.layoutParams as? FrameLayout.LayoutParams
        if (current != null && current.topMargin == topMargin &&
            current.width == ViewGroup.LayoutParams.MATCH_PARENT &&
            current.height == ViewGroup.LayoutParams.WRAP_CONTENT
        ) return
        binding.tvEmpty.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            this.topMargin = topMargin
        }
    }

    private fun updateStorageSummary(title: String, available: String) {
        if (!backgroundArtMode) return
        var changed = false
        if (binding.tvStorageTitle.text.toString() != title) {
            binding.tvStorageTitle.text = title
            changed = true
        }
        if (binding.tvStorageAvailable.text.toString() != available) {
            val label = RemoteConfig.folderLabel(this, "available")
                ?: RemoteConfig.downloadsLabel(this, "available")
                ?: "available"
            val labelAt = available.lastIndexOf(label, ignoreCase = true)
            val labelStart = if (labelAt > 0 && available[labelAt - 1].isWhitespace()) labelAt - 1 else labelAt
            val styled = SpannableString(available)
            if (labelStart > 0) {
                styled.setSpan(
                    ForegroundColorSpan(DownloadsBgSpec.STORAGE_GREEN), 0, labelStart,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                styled.setSpan(StyleSpan(Typeface.BOLD), 0, labelStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                styled.setSpan(
                    ForegroundColorSpan(DownloadsBgSpec.STORAGE_MINT), labelStart, available.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                styled.setSpan(
                    TypefaceSpan("sans-serif-medium"), labelStart, available.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                styled.setSpan(
                    RelativeSizeSpan(DownloadsBgSpec.STORAGE_SUFFIX_TEXT_SP / DownloadsBgSpec.STORAGE_VALUE_TEXT_SP),
                    labelStart, available.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            binding.tvStorageAvailable.text = styled
            changed = true
        }
        if (changed) applyBackgroundBounds()
    }

    /**
     * Uses the parts and the words of this screen that come from the
     * settings file.
     *
     * A part that the file does not name is left as it is, so that a file
     * that changes one thing does not change the rest.
     */
    private fun applyRemoteDownloadsSettings() {
        // The words.
        RemoteConfig.downloadsLabel(this, "title")?.let { binding.tvTitle.text = it }
        RemoteConfig.downloadsLabel(this, "empty")?.let { binding.tvEmpty.text = it }

        // The parts that can be hidden.
        hideDownloadPart("cookies", binding.tvCookieStatus)
        hideDownloadPart("build", binding.tvAppBuild)
        hideDownloadPart("empty", binding.tvEmpty)
        // The crash line is only shown when there was a crash, so it is
        // left to the code that knows about it.
        if (RemoteConfig.downloadsPart(this, "crash") == false) {
            binding.tvCrashReport.visibility = View.GONE
        }
        applyBackgroundBounds()
    }

    /**
     * Hides a part of this screen when the settings file says so.
     *
     * When the part is hidden and the settings file has a text for that
     * place, the text is put there instead. That way the person sees
     * something instead of an empty space, and the text can be changed
     * from the settings file without a new APK.
     */
    private fun hideDownloadPart(key: String, view: View?) {
        if (view == null) return
        val wanted = RemoteConfig.downloadsPart(this, key)
        if (wanted == null) {
            // The settings file does not name this part. It is left as it
            // is, so that an old file does not change the screen.
            return
        }
        if (wanted) {
            view.visibility = View.VISIBLE
            return
        }
        val extra = RemoteConfig.downloadsExtraText(this, key)
        if (!extra.isNullOrBlank() && view is TextView) {
            view.text = extra
            view.visibility = View.VISIBLE
            return
        }
        view.visibility = View.GONE
    }

    private val updateExecutor = Executors.newSingleThreadExecutor()



    /**
     * Shows which build of the app is running. This is the quickest way to see
     * that the freshly installed APK really is the new one and not an old copy
     * that was still on the phone.
     */
    private fun showAppBuild() {
        val version = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("?")
        val code = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionCode
        }.getOrDefault(0)
        val kind = if (BuildConfig.DEBUG) "debug" else "release"
        // The number of the build is the important part: it is different for
        // every build, so an old APK cannot be mistaken for a new one. The
        // commit is written after it, but it is of no use on its own: the
        // build of the pull request is made on a merged copy, and its
        // commit is not the one of the branch.
        binding.tvAppBuild.text = "App build: $version ($code, $kind) · ${BuildConfig.GIT_COMMIT}"
        showLastCrash()
    }

    /**
     * Shows the last crash, when there was one.
     *
     * The text is the whole stack of the crash, so the exact place where the
     * app went down can be read on the phone itself. It can be shared from
     * here, and it is forgotten as soon as it has been read.
     */
    private fun showLastCrash() {
        val crash = runCatching { CrashReporter.lastCrash(this) }.getOrDefault("")
        if (crash.isBlank()) {
            binding.tvCrashReport.visibility = View.GONE
            return
        }
        binding.tvCrashReport.visibility = View.VISIBLE
        val word = RemoteConfig.downloadsLabel(this, "crash") ?: "Last crash:"
        binding.tvCrashReport.text = "$word\n$crash\n\nTap to copy and to forget it."
        binding.tvCrashReport.setOnClickListener {
            runCatching {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("crash", crash))
                Toast.makeText(this, "The crash was copied. Paste it in the chat.", Toast.LENGTH_LONG).show()
            }
            CrashReporter.clear(this)
            binding.tvCrashReport.visibility = View.GONE
        }
    }

    /**
     * Shows which cookie set is used for YouTube downloads, and how long it is
     * still valid. This is the place the person looks when YouTube refuses a
     * download, so the answer has to be visible without opening another screen.
     */
    /**
     * The word that is put in front of the line about the cookies.
     *
     * It comes from the settings file, so that it can be changed without a
     * new APK.
     */
    private fun cookieWord(): String =
        RemoteConfig.downloadsLabel(this, "cookies") ?: "Cookies:"

    private fun loadCookieStatus() {
        updateExecutor.execute {
            val active = CookieStore.activeCustomNamePublic(this)
            val text: String
            val color: Int
            if (active.isNotEmpty()) {
                val health = CookieStore.customHealth(this, active)
                val dead = CookieStore.customSessionDead(this, active)
                val word = cookieWord()
                text = when {
                    health.expired -> "$word \"$active\" - EXPIRED, export a fresh set"
                    dead -> "$word \"$active\" - YouTube no longer accepts it, export a fresh set"
                    !health.signedIn -> "$word \"$active\" - not signed in"
                    health.signInExpiry > 0L -> {
                        val until = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                            .format(Date(health.signInExpiry * 1000L))
                        "$word \"$active\" - valid until about $until"
                    }
                    else -> "$word \"$active\" - ready"
                }
                color = if (health.expired || dead || !health.signedIn) 0xFFF59E0B.toInt() else 0xFFB9A5F4.toInt()
            } else {
                val health = CookieStore.defaultHealth(this)
                val dead = CookieStore.defaultSessionDead(this)
                val word = cookieWord()
                text = when {
                    !health.exists -> "$word none - tap YouTube Sign-in to add your own"
                    health.expired -> "$word built-in - EXPIRED, add your own set"
                    dead -> "$word built-in - YouTube no longer accepts it, add your own set"
                    else -> "$word built-in"
                }
                color = if (health.expired || dead) 0xFFF59E0B.toInt() else 0xFFB9A5F4.toInt()
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    binding.tvCookieStatus.text = text
                    binding.tvCookieStatus.setTextColor(color)
                    // The word is put on the line again and again, and
                    // every time the line is put right as the settings
                    // file says. Without this, a line that the file says
                    // is to be hidden could come back by itself.
                    hideDownloadPart("cookies", binding.tvCookieStatus)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!backgroundArtMode) {
            binding.ivDownloadsSparkle.startAnimation(
                AnimationUtils.loadAnimation(this, R.anim.downloads_sparkle_pulse)
            )
        }
        // The parts that can be hidden are put right every time the screen
        // comes back, so that a change in the settings file is seen at once.
        applyRemoteDownloadsSettings()
        refresh()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        binding.ivDownloadsSparkle.clearAnimation()
        // The screen is taken out of the list, so that a screen that is
        // closed does not keep the screen alive.
        RemoteConfig.removeSettingsListener(settingsListener)
        settingsListener = null
        super.onDestroy()
    }

    private fun refresh() {
        val all = DownloadStore.all(this)
        mainAdapter.submitAll(all)
        binding.tvEmpty.visibility =
            if (all.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        // The line is also hidden when the settings file says so.
        if (RemoteConfig.downloadsPart(this, "empty") == false) {
            binding.tvEmpty.visibility = android.view.View.GONE
        }
        applyBackgroundBounds()
    }
}

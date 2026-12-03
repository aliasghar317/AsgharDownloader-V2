package com.asghar.downloader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.RadioButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.asghar.downloader.databinding.ActivityMainBinding
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.EdgeToEdge
import com.asghar.downloader.utils.LinkParser
import com.asghar.downloader.utils.YoutubeDLManager
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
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

        binding.btnDownload.setOnClickListener { startSelectedDownload() }
        // The date of the engine opens the cookies screen. The Update button
        // next to it does the update on its own - there is no menu in
        // between, one tap is enough.
        binding.tvYtDlpDate.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        binding.btnUpdateYtDlpMain.setOnClickListener { updateEngineManually() }
        binding.tvCookieHint.setOnClickListener { startActivity(Intent(this, YouTubeCookiesActivity::class.java)) }
        binding.btnWhatsapp.setOnClickListener { openUrl("https://wa.me/923093472919") }
        binding.btnTelegram.setOnClickListener { openUrl("https://t.me/FsOfFullMargin") }
        binding.btnDownloads.setOnClickListener { startActivity(Intent(this, MyDownloadsActivity::class.java)) }

        showOpeningMessage()
        prepareEngine()
        refreshCookieHint()
        refreshEngineDate()
    }

    override fun onDestroy() {
        // The thread that reads the engine is not needed any more when the
        // screen is gone, and it would keep the screen alive otherwise.
        engineExecutor.shutdownNow()
        dateExecutor.shutdownNow()
        mainHandler.removeCallbacks(dateRunnable)
        mainHandler.removeCallbacksAndMessages(null)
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
        binding.tvYtDlpDate.text = "Checking…"
        dateExecutor.execute {
            val date = YoutubeDLManager.installedEngineDate(this)
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    binding.tvYtDlpDate.text = if (date.isNullOrBlank()) {
                        "Date unknown"
                    } else {
                        date
                    }
                }
            }
        }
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
                    binding.tvYtDlpDate.text = if (date.isNullOrBlank()) {
                        "Date unknown"
                    } else {
                        date
                    }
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
                            "The download did not finish. It needs about 3 MB - check the connection and try again."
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
        val text: String
        val color: Int
        if (active.isNotEmpty()) {
            val health = CookieStore.customHealth(this, active)
            text = when {
                health.expired -> "Cookies: \"$active\" expired - tap to renew"
                !health.signedIn -> "Cookies: \"$active\" not signed in - tap to fix"
                else -> "Cookies: \"$active\" active"
            }
            color = if (health.expired || !health.signedIn) 0xFFF59E0B.toInt() else 0xFF22C55E.toInt()
        } else {
            val health = CookieStore.defaultHealth(this)
            // YouTube refuses the built-in cookies more and more often. When
            // that has been seen, the line says so, because otherwise the
            // person sees "active" while the downloads are being refused.
            val dead = CookieStore.defaultSessionDead(this)
            text = when {
                !health.exists -> "Cookies: none - tap to add your own (needed for VPN)"
                health.expired -> "Cookies: built-in expired - tap to add your own"
                dead -> "Cookies: built-in not accepted by YouTube - tap to add your own"
                else -> "Cookies: built-in active"
            }
            color = if (health.expired || dead) 0xFFF59E0B.toInt() else 0xFF22C55E.toInt()
        }
        binding.tvCookieHint.text = text
        binding.tvCookieHint.setTextColor(color)
    }

    private fun showOpeningMessage() {
        // Reuse the same animated gradient view used for the home-screen
        // title, so the welcome dialog's heading animates exactly like it
        // used to (colorful gradient sweep + lightning glow), instead of a
        // plain static TextView.
        val density = resources.displayMetrics.density
        val content = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((22 * density).toInt(), (14 * density).toInt(), (22 * density).toInt(), (4 * density).toInt())
        }
        val titleView = com.asghar.downloader.views.GradientTextView(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                (58 * density).toInt()
            )
        }
        val messageView = android.widget.TextView(this).apply {
            text = "Welcome to Asghar Downloader\n\nPaste a video link, choose your preferred quality, and tap Download.\n\nPlease download only content you own or have permission to save."
            setTextColor(0xFF20202A.toInt())
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.START
            setLineSpacing(2f, 1.05f)
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (12 * density).toInt())
        }
        content.addView(titleView)
        content.addView(messageView)
        val dialog = AlertDialog.Builder(this)
            .setView(content)
            .setPositiveButton("GET STARTED") { _, _ -> requestRequiredPermissions() }
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(0xFF8B5CF6.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            // Safety net: force the gradient title to (re)start its
            // animation once the dialog window is actually visible, in
            // case onAttachedToWindow fired before the window was ready
            // to animate.
            titleView.restartAnimation()
        }
        dialog.show()
    }

    /** Initialize yt-dlp/FFmpeg once while the home screen is open so the first download does not wait. */
    private fun prepareEngine() {
        engineReady = false
        binding.tvEngineStatus.text = "Preparing YouTube engine…"
        binding.btnDownload.isEnabled = false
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
            binding.etUrl.error = "Paste a video link"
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

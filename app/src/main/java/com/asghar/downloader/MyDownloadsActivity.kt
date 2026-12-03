package com.asghar.downloader

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.asghar.downloader.adapters.DownloadsAdapter
import com.asghar.downloader.databinding.ActivityMyDownloadsBinding
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.CrashReporter
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.EdgeToEdge
import com.asghar.downloader.utils.YoutubeDLManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MyDownloadsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMyDownloadsBinding
    private lateinit var mainAdapter: DownloadsAdapter
    private val handler = Handler(Looper.getMainLooper())

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 600L)
        }
    }

    // The engine is brought up to date in the background when the app is
    // opened, so the version line is looked at again from time to time. When
    // the background update was done, the new date shows up by itself - no
    // message is shown for it.
    private val versionRunnable = object : Runnable {
        override fun run() {
            loadYtDlpVersion()
            handler.postDelayed(this, 10_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMyDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(binding.root)

        val action: (DownloadStore.Task, String) -> Unit = { task, command ->
            val intent = Intent(this, DownloadService::class.java).apply {
                putExtra("ACTION", command)
                putExtra("TASK_ID", task.id)
            }
            startService(intent)
        }

        mainAdapter = DownloadsAdapter(this, action)
        binding.rvMain.layoutManager = LinearLayoutManager(this)
        binding.rvMain.adapter = mainAdapter
        binding.rvMain.itemAnimator = null
        binding.rvMain.setHasFixedSize(true)
        binding.rvMain.setItemViewCacheSize(6)
        showAppBuild()
        binding.btnBack.setOnClickListener { finish() }
        binding.btnUpdateYtDlp.setOnClickListener { showUpdateMenu(it) }
        loadYtDlpVersion()
        loadCookieStatus()
        // The engine is also brought up to date when the Downloads screen is
        // opened, not only on the home screen. The person often comes
        // straight here, and the engine should be current either way.
        // Nothing is said about it: the date in the version line changes by
        // itself.
        versionExecutor.execute {
            runCatching { YoutubeDLManager.init(this@MyDownloadsActivity) }
            runCatching { YoutubeDLManager.updateInBackground(this@MyDownloadsActivity) }
        }
    }

    private val updateExecutor = Executors.newSingleThreadExecutor()

    // The version is read on its own thread. The update thread can be busy
    // for minutes with a download of 3 MB, and the version line must not
    // wait for that.
    private val versionExecutor = Executors.newSingleThreadExecutor()

    // True while an update of the engine is running. Without it every tap
    // on the button started another update, and they were done one after the
    // other - so the person had to wait for all of them.
    @Volatile
    private var updateRunning = false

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
        // The commit of the build is in the line as well: it says at once
        // which APK is on the phone, so an old APK cannot be mistaken for a
        // new one.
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
        binding.tvCrashReport.text = "Last crash:\n$crash\n\nTap to copy and to forget it."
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
     * Opens the small menu of the "Update" button.
     *
     * It works the same way as the size button of the player: a tap opens a
     * list, and the entry in the list is the action itself.
     */
    private fun showUpdateMenu(anchor: View) {
        if (updateRunning) {
            // An update is already on its way. Starting a second one would
            // only make the person wait longer, because the updates are done
            // one after the other.
            Toast.makeText(this, "An update is already running…", Toast.LENGTH_SHORT).show()
            return
        }
        val popup = android.widget.PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_update_ytdlp, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.menu_update_ytdlp) {
                // The menu is closed first, so that a tap on the button
                // again cannot start a second update.
                popup.dismiss()
                onUpdateYtDlpClicked()
            }
            true
        }
        popup.show()
    }

    private fun onUpdateYtDlpClicked() {
        if (updateRunning) return
        updateRunning = true
        binding.btnUpdateYtDlp.isEnabled = false
        binding.btnUpdateYtDlp.alpha = 0.5f
        Toast.makeText(this, "Checking for the latest YouTube engine…", Toast.LENGTH_SHORT).show()
        updateExecutor.execute {
            val result = YoutubeDLManager.updateToLatest(this)
            val version = YoutubeDLManager.installedVersion(this)
            val display = if (version == "Version unavailable") {
                YoutubeDLManager.runtimeVersion(this).let { "yt-dlp $it" }
            } else version
            runOnUiThread {
                updateRunning = false
                binding.btnUpdateYtDlp.isEnabled = true
                binding.btnUpdateYtDlp.alpha = 1f
                val msg = when (result) {
                    YoutubeDLManager.UpdateResult.UPDATED ->
                        "yt-dlp updated successfully. Running version: $display"
                    YoutubeDLManager.UpdateResult.ALREADY_LATEST ->
                        "Your yt-dlp is already up to date ($display)."
                    YoutubeDLManager.UpdateResult.NO_INTERNET ->
                        "No internet connection. Connect and try again."
                    YoutubeDLManager.UpdateResult.FAILED ->
                        "The update did not go through. It needs about 3 MB - check the connection and try again."
                }
                binding.tvYtDlpVersion.text = "Installed yt-dlp version: $display"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }


    private fun loadYtDlpVersion() {
        // The text is only cleared the first time. When it is looked at again
        // later - for example because the engine was brought up to date in
        // the background - the old text stays until the new one is there, so
        // the line does not jump around.
        if (binding.tvYtDlpVersion.text.isNullOrBlank() ||
            binding.tvYtDlpVersion.text == "Installed yt-dlp version: Checking…"
        ) {
            binding.tvYtDlpVersion.text = "Installed yt-dlp version: Checking…"
        }
        versionExecutor.execute {
            val version = YoutubeDLManager.installedVersion(this)
            // "Version unavailable" is shown when the library has no stored version, which is
            // the case until the update button has been used once. The runtime that ships
            // with the APK is a known release, so show that instead of an empty label.
            val display = if (version == "Version unavailable") {
                YoutubeDLManager.runtimeVersion(this).let { "yt-dlp $it (bundled)" }
            } else version
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    binding.tvYtDlpVersion.text = "Installed yt-dlp version: $display"
                }
            }
        }
    }

    /**
     * Shows which cookie set is used for YouTube downloads, and how long it is
     * still valid. This is the place the person looks when YouTube refuses a
     * download, so the answer has to be visible without opening another screen.
     */
    private fun loadCookieStatus() {
        updateExecutor.execute {
            val active = CookieStore.activeCustomNamePublic(this)
            val text: String
            val color: Int
            if (active.isNotEmpty()) {
                val health = CookieStore.customHealth(this, active)
                val dead = CookieStore.customSessionDead(this, active)
                text = when {
                    health.expired -> "Cookies: \"$active\" - EXPIRED, export a fresh set"
                    dead -> "Cookies: \"$active\" - YouTube no longer accepts it, export a fresh set"
                    !health.signedIn -> "Cookies: \"$active\" - not signed in"
                    health.signInExpiry > 0L -> {
                        val until = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                            .format(Date(health.signInExpiry * 1000L))
                        "Cookies: \"$active\" - valid until about $until"
                    }
                    else -> "Cookies: \"$active\" - ready"
                }
                color = if (health.expired || dead || !health.signedIn) 0xFFF59E0B.toInt() else 0xFFB9A5F4.toInt()
            } else {
                val health = CookieStore.defaultHealth(this)
                val dead = CookieStore.defaultSessionDead(this)
                text = when {
                    !health.exists -> "Cookies: none - tap YouTube Sign-in to add your own"
                    health.expired -> "Cookies: built-in - EXPIRED, add your own set"
                    dead -> "Cookies: built-in - YouTube no longer accepts it, add your own set"
                    else -> "Cookies: built-in"
                }
                color = if (health.expired || dead) 0xFFF59E0B.toInt() else 0xFFB9A5F4.toInt()
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    binding.tvCookieStatus.text = text
                    binding.tvCookieStatus.setTextColor(color)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
        handler.removeCallbacks(versionRunnable)
        handler.post(versionRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        handler.removeCallbacks(versionRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        versionExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refresh() {
        val all = DownloadStore.all(this)
        mainAdapter.submitAll(all)
        binding.tvEmpty.visibility =
            if (all.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }
}

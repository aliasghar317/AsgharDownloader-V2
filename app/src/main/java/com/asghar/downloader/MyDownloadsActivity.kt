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
        loadCookieStatus()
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

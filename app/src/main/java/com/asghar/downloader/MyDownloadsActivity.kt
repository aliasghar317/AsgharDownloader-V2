package com.asghar.downloader

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.asghar.downloader.adapters.DownloadsAdapter
import com.asghar.downloader.databinding.ActivityMyDownloadsBinding
import com.asghar.downloader.services.DownloadService
import com.asghar.downloader.utils.CookieStore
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
        binding.btnUpdateYtDlp.setOnClickListener { onUpdateYtDlpClicked() }
        loadYtDlpVersion()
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
        binding.tvAppBuild.text = "App build: $version ($code, $kind)"
    }

    private fun onUpdateYtDlpClicked() {
        binding.btnUpdateYtDlp.isEnabled = false
        Toast.makeText(this, "Latest YouTube engine dhoondha ja raha hai…", Toast.LENGTH_SHORT).show()
        updateExecutor.execute {
            val result = YoutubeDLManager.updateToLatest(this)
            val version = YoutubeDLManager.installedVersion(this)
            val display = if (version == "Version unavailable") {
                YoutubeDLManager.runtimeVersion(this).let { "yt-dlp $it" }
            } else version
            runOnUiThread {
                binding.btnUpdateYtDlp.isEnabled = true
                val msg = when (result) {
                    YoutubeDLManager.UpdateResult.UPDATED ->
                        "yt-dlp update ho gaya. Jo chal raha hai woh hai: $display"
                    YoutubeDLManager.UpdateResult.ALREADY_LATEST ->
                        "Aap ka yt-dlp pehle se hi latest hai ($display)."
                    YoutubeDLManager.UpdateResult.NO_INTERNET ->
                        "Internet nahi chal raha. Connect karke dobara dabayein."
                    YoutubeDLManager.UpdateResult.FAILED ->
                        "Update nahi hua. Ye lagbhag 3 MB ka file hai - connection check karke dobara dabayein."
                }
                binding.tvYtDlpVersion.text = "Installed yt-dlp version: $display"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }


    private fun loadYtDlpVersion() {
        binding.tvYtDlpVersion.text = "Installed yt-dlp version: Checking…"
        updateExecutor.execute {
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
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun refresh() {
        val all = DownloadStore.all(this)
        mainAdapter.submitAll(all)
        binding.tvEmpty.visibility =
            if (all.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }
}

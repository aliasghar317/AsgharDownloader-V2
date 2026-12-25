package com.asghar.downloader

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.Toast
import com.asghar.downloader.utils.DownloadStorage
import com.asghar.downloader.utils.GalleryThumbnailFixer
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.ThumbnailCache
import com.asghar.downloader.views.BrandTypefaces
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.utils.LiveTextStyler
import java.io.File
import java.util.concurrent.Executors

class PlatformVideosActivity : AppCompatActivity() {
    private val liveTextStyler = LiveTextStyler()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_platform_videos)

        // Make window completely edge-to-edge transparent so background extends under system bars
        val win = window
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false)
            val controller = WindowInsetsControllerCompat(win, win.decorView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            @Suppress("DEPRECATION")
            win.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            win.navigationBarColor = Color.TRANSPARENT
        }

        findViewById<View>(R.id.llContent)?.let { content ->
            ViewCompat.setOnApplyWindowInsetsListener(content) { target, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                target.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(content)
        }

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<Button>(R.id.btnRepairThumbs).setOnClickListener {
            Toast.makeText(this, "Repairing video thumbnails, please wait...", Toast.LENGTH_LONG).show()
            GalleryThumbnailFixer.repairExistingVideos(this, force = true) { message ->
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }

        val platform = intent.getStringExtra("PLATFORM")
            ?: (com.asghar.downloader.utils.RemoteConfig.downloadsLabel(this, "videos_title") ?: "Videos")

        // Set matching background based on platform (Facebook vs YouTube/Other)
        val isFacebook = platform.contains("Facebook", ignoreCase = true) || platform.contains("fb", ignoreCase = true)
        val bgRes = if (isFacebook) R.drawable.bg_platform_facebook else R.drawable.bg_platform_youtube
        findViewById<ImageView>(R.id.ivPlatformBg)?.setImageResource(bgRes)

        val tvTitle = findViewById<TextView>(R.id.tvTitle)
        tvTitle.typeface = BrandTypefaces.bold(this)
        tvTitle.text = displayPlatformName(platform)
        tvTitle.isSelected = true
        liveTextStyler.apply(tvTitle, RemoteConfig.dynamicStyle(this, "platform_page_title"))

        val ids = intent.getStringArrayListExtra("TASK_IDS") ?: arrayListOf()
        val recycler = findViewById<RecyclerView>(R.id.rvVideos)
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.itemAnimator = null
        recycler.setHasFixedSize(true)
        recycler.setItemViewCacheSize(6)
        recycler.adapter = VideoListAdapter(ids, platform)
    }

    private fun displayPlatformName(platform: String): String {
        val original = listOf("Facebook", "YouTube", "TikTok", "Instagram", "Twitter", "SoundCloud")
            .firstOrNull { platform.startsWith("$it ") } ?: return platform
        return RemoteConfig.screenText(this, "platforms", original.lowercase(), original) + platform.removePrefix(original)
    }

    private val remoteSettingsListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                intent.getStringExtra("PLATFORM")?.let { findViewById<TextView>(R.id.tvTitle).text = displayPlatformName(it) }
                liveTextStyler.apply(findViewById(R.id.tvTitle), RemoteConfig.dynamicStyle(this, "platform_page_title"))
                findViewById<RecyclerView>(R.id.rvVideos).adapter?.notifyDataSetChanged()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RemoteConfig.addSettingsListener(remoteSettingsListener)
    }

    override fun onStop() {
        RemoteConfig.removeSettingsListener(remoteSettingsListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        (findViewById<RecyclerView>(R.id.rvVideos).adapter as? VideoListAdapter)?.refreshTasks()
    }

    private inner class VideoListAdapter(
        private val ids: List<String>,
        private val platformName: String
    ) : RecyclerView.Adapter<VideoListAdapter.Holder>() {
        private var tasks: List<DownloadStore.Task> = loadTasks()
        private fun durationPrefix() = RemoteConfig.screenText(this@PlatformVideosActivity, "folder_items", "duration", "Duration")

        private fun loadTasks(): List<DownloadStore.Task> = ids.mapNotNull { id ->
            DownloadStore.get(this@PlatformVideosActivity, id)?.let {
                DownloadStore.repairCompleted(this@PlatformVideosActivity, it)
            }
        }
        private val executor = Executors.newFixedThreadPool(3)
        private val main = Handler(Looper.getMainLooper())
        private val cache = android.util.LruCache<String, Bitmap>(16)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false))

        override fun getItemCount() = tasks.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val task = tasks[position]
            holder.itemView.tag = task.id
            val boldFace = BrandTypefaces.bold(this@PlatformVideosActivity)

            // Line 1: Marquee Title
            holder.title.typeface = boldFace
            holder.title.text = displayTitle(task, position)
            holder.title.isSelected = true
            liveTextStyler.apply(holder.title, RemoteConfig.dynamicStyle(this@PlatformVideosActivity, "video_item_title"))
            liveTextStyler.apply(holder.qualityBadge, RemoteConfig.dynamicStyle(this@PlatformVideosActivity, "video_item_quality"))

            // Line 2: File Size with "File Size/" prefix in gold
            val rawBytes = when {
                task.totalBytes > 0L -> task.totalBytes
                DownloadStorage.fileSize(this@PlatformVideosActivity, task.outputPath) > 0L ->
                    DownloadStorage.fileSize(this@PlatformVideosActivity, task.outputPath)
                else -> {
                    val fromDisk = runCatching {
                        val dir = File(task.workDir)
                        dir.listFiles()?.filter {
                            it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
                        }?.maxByOrNull { it.length() }?.length() ?: 0L
                    }.getOrDefault(0L)
                    if (fromDisk > 0L) fromDisk else 0L
                }
            }
            val formattedSize = if (rawBytes > 0L) {
                DownloadStore.formatBytes(rawBytes)
            } else if (task.sizeLabel.isNotBlank()) {
                task.sizeLabel.replace(" ", "")
            } else ""
            holder.size.typeface = boldFace
            val sizeLabel = RemoteConfig.screenText(this@PlatformVideosActivity, "folder_items", "file_size", "File Size")
            holder.size.text = if (formattedSize.isNotBlank()) "$sizeLabel/$formattedSize" else "$sizeLabel/--"
            liveTextStyler.apply(holder.size, RemoteConfig.textStyle(this@PlatformVideosActivity, "folder_items", "file_size"))

            // Line 3: Watch % with dynamic color coding (Red <= 10%, Orange <= 40%, Gold <= 70%, Green > 70%)
            val watched = task.watchedPercent.coerceIn(0, 100)
            val notOpen = RemoteConfig.downloadsStatus(this@PlatformVideosActivity, "not_open") ?: "Not open"
            val watchedLabel = RemoteConfig.downloadsStatus(this@PlatformVideosActivity, "watched") ?: "watched"
            val (watchColor, watchText) = when {
                watched == 0 -> Pair(0xFFD4AF37.toInt(), notOpen)
                watched <= 10 -> Pair(0xFFFF5252.toInt(), "$watched% $watchedLabel")
                watched <= 40 -> Pair(0xFFFF9800.toInt(), "$watched% $watchedLabel")
                watched <= 70 -> Pair(0xFFFFD700.toInt(), "$watched% $watchedLabel")
                else -> Pair(0xFF20E6A1.toInt(), "$watched% $watchedLabel")
            }
            holder.status.typeface = boldFace
            holder.status.text = watchText
            liveTextStyler.apply(holder.status, RemoteConfig.textStyle(this@PlatformVideosActivity, "download_status", if (watched == 0) "not_open" else "watched"))
            holder.status.setTextColor(watchColor)

            // Thumbnail watch line with matching color
            holder.watchProgress.visibility = if (watched > 0) View.VISIBLE else View.GONE
            if (watched > 0) {
                holder.watchProgress.progress = watched
                holder.watchProgress.progressTintList = ColorStateList.valueOf(watchColor)
            }

            liveTextStyler.apply(holder.duration, RemoteConfig.textStyle(this@PlatformVideosActivity, "folder_items", "duration"))
            // Line 4: Duration with "Duration " prefix
            holder.duration.typeface = boldFace
            val durMs = task.durationMs
            if (durMs > 0L) {
                holder.duration.text = durationPrefix() + " " + formatDuration(durMs)
            } else {
                holder.duration.text = durationPrefix() + " --:--"
                val currentTaskId = task.id
                val currentPath = task.outputPath
                if (currentPath.isNotBlank()) {
                    executor.execute {
                        val resolved = resolveDurationMs(currentPath)
                        if (resolved > 0L) {
                            DownloadStore.get(this@PlatformVideosActivity, currentTaskId)?.let { fresh ->
                                DownloadStore.upsert(this@PlatformVideosActivity, fresh.copy(durationMs = resolved))
                            }
                            main.post {
                                if (holder.itemView.tag == currentTaskId) {
                                    holder.duration.text = durationPrefix() + " " + formatDuration(resolved)
                                }
                            }
                        }
                    }
                }
            }

            // Quality Badge: Visible only for videos, hidden for audios
            val isAudio = task.quality.equals("mp3", ignoreCase = true) ||
                          task.kind.equals("audio", ignoreCase = true) ||
                          platformName.contains("Audios", ignoreCase = true)
            if (isAudio) {
                holder.qualityBadge.visibility = View.GONE
            } else {
                holder.qualityBadge.visibility = View.VISIBLE
                holder.qualityBadge.typeface = boldFace
                val q = task.quality.lowercase().trim()
                holder.qualityBadge.text = when {
                    q == "4k" -> "4K"
                    q == "1080p" || q == "1080" -> "1080P"
                    q == "720p" || q == "720" -> "720P"
                    q == "480p" || q == "480" -> "480P"
                    q == "360p" || q == "360" -> "360P"
                    q == "240p" || q == "240" -> "240P"
                    q.isNotBlank() && q.all { it.isDigit() } -> "${q}P"
                    else -> task.quality.uppercase().ifBlank { "HD" }
                }
            }

            loadThumb(holder.thumb, task.thumbnailUrl, task.outputPath)
            holder.play.setOnTouchListener { v, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(80).start()
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).withEndAction {
                            play(task)
                        }.start()
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).start()
                    }
                }
                true
            }
            holder.itemView.setOnClickListener { play(task) }
            holder.itemView.setOnLongClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@PlatformVideosActivity)
                    .setTitle(
                        com.asghar.downloader.utils.RemoteConfig.dialogLabel(this@PlatformVideosActivity, "delete_video")
                            ?: "Delete video?"
                    )
                    .setMessage(task.title)
                    .setNegativeButton(
                        com.asghar.downloader.utils.RemoteConfig.dialogLabel(this@PlatformVideosActivity, "cancel")
                            ?: "Cancel", null
                    )
                    .setPositiveButton(
                        com.asghar.downloader.utils.RemoteConfig.dialogLabel(this@PlatformVideosActivity, "delete")
                            ?: "Delete"
                    ) { _, _ ->
                        DownloadStorage.deletePublishedFile(this@PlatformVideosActivity, task.outputPath)
                        File(task.workDir).deleteRecursively()
                        DownloadStore.remove(this@PlatformVideosActivity, task.id)
                        refreshTasks()
                    }.show()
                true
            }
        }

        fun refreshTasks() {
            tasks = loadTasks()
            notifyDataSetChanged()
        }

        private fun displayTitle(task: DownloadStore.Task, position: Int): String =
            DownloadStore.cleanTitle(task.title)
                .takeIf { !DownloadStore.isPlaceholderTitle(it) }
                ?: DownloadStore.titleFromFileName(DownloadStorage.displayName(this@PlatformVideosActivity, task.outputPath))
                    .ifBlank { "Video ${position + 1}" }

        private fun formatDuration(ms: Long): String {
            val total = (ms / 1000L).coerceAtLeast(0L)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
        }

        private fun resolveDurationMs(outputPath: String): Long = runCatching {
            if (outputPath.isBlank()) return@runCatching 0L
            val retriever = MediaMetadataRetriever()
            try {
                if (outputPath.startsWith("content://")) {
                    val uri = Uri.parse(outputPath)
                    contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        retriever.setDataSource(pfd.fileDescriptor)
                    } ?: retriever.setDataSource(this@PlatformVideosActivity, uri)
                } else {
                    val file = File(outputPath)
                    if (file.exists()) {
                        retriever.setDataSource(file.absolutePath)
                    } else {
                        retriever.setDataSource(outputPath)
                    }
                }
                val timeStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                timeStr?.toLongOrNull() ?: 0L
            } finally {
                retriever.release()
            }
        }.getOrDefault(0L)

        private fun play(task: DownloadStore.Task) {
            if (task.outputPath.isBlank()) return
            val playable = tasks.filter { it.outputPath.isNotBlank() }
            val index = playable.indexOfFirst { it.id == task.id }.coerceAtLeast(0)
            startActivity(Intent(this@PlatformVideosActivity, VideoPlayerActivity::class.java).apply {
                putStringArrayListExtra("URIS", ArrayList(playable.map { it.outputPath }))
                putStringArrayListExtra("TITLES", ArrayList(playable.mapIndexed { i, t -> displayTitle(t, i) }))
                putStringArrayListExtra("TASK_IDS", ArrayList(playable.map { it.id }))
                putExtra("INDEX", index)
            })
        }

        private fun loadThumb(view: ImageView, remote: String, local: String) {
            val key = remote.ifBlank { local }
            view.tag = key
            if (key.isBlank()) return
            val cached = cache.get(key) ?: ThumbnailCache.get(this@PlatformVideosActivity, key)
            if (cached != null) {
                cache.put(key, cached)
                view.setImageBitmap(cached)
                return
            }
            view.setImageDrawable(null)
            executor.execute {
                val bmp = if (remote.isNotBlank()) ThumbnailCache.loadRemote(this@PlatformVideosActivity, remote) else null
                    ?: ThumbnailCache.loadLocal(this@PlatformVideosActivity, local)
                if (bmp != null) {
                    ThumbnailCache.put(this@PlatformVideosActivity, key, bmp)
                    cache.put(key, bmp)
                    main.post { if (view.isAttachedToWindow && view.tag == key) view.setImageBitmap(bmp) }
                }
            }
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.ivThumb)
            val title: TextView = v.findViewById(R.id.tvTitle)
            val size: TextView = v.findViewById(R.id.tvSize)
            val status: TextView = v.findViewById(R.id.tvStatus)
            val duration: TextView = v.findViewById(R.id.tvDuration)
            val qualityBadge: TextView = v.findViewById(R.id.tvQualityBadge)
            val play: View = v.findViewById(R.id.btnPlay)
            val watchProgress: ProgressBar = v.findViewById(R.id.watchProgress)
        }
    }
}

package com.asghar.downloader.adapters

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.asghar.downloader.PlatformVideosActivity
import com.asghar.downloader.R
import com.asghar.downloader.VideoPlayerActivity
import com.asghar.downloader.views.AnimatedProgressBar
import com.asghar.downloader.databinding.ItemDownloadBinding
import com.asghar.downloader.utils.LiveTextStylePolicy
import com.asghar.downloader.utils.LiveTextStyler
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.DownloadStatusText
import com.asghar.downloader.utils.ThumbnailCache
import com.asghar.downloader.utils.DownloadStorage
import com.asghar.downloader.utils.isYoutubeUrl
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class DownloadsAdapter(
    private val context: Context,
    private val action: (DownloadStore.Task, String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /**
     * A word for the list, from the settings file.
     *
     * The names of the folders come from the "folders" part of the file,
     * and the other words from the "downloads" part. The word that is
     * built into the app is used when the file does not name one.
     */
    private fun word(key: String, fallback: String): String =
        RemoteConfig.folderLabel(context, key)
            ?: RemoteConfig.downloadsLabel(context, key)
            ?: fallback

    /** A word for the state of a download, from the settings file. */
    private fun stateWord(key: String, fallback: String): String =
        RemoteConfig.downloadsStatus(context, key) ?: fallback


    companion object {
        const val TYPE_SECTION_HEADER = 0
        const val TYPE_DOWNLOAD_ITEM = 1
        const val TYPE_FOLDER = 2
    }

    sealed class ListItem {
        data class SectionHeader(val title: String, val actionText: String = "") : ListItem()
        data class DownloadItem(val task: DownloadStore.Task) : ListItem()
        /**
         * A folder of the list.
         *
         * The kind says what is in the folder: "videos" or "audios". It is
         * kept apart from the name, because the name can be changed from
         * the settings file, and the word after the number has to be the
         * right one in any case.
         */
        data class FolderItem(
            val platform: String,
            val tasks: List<DownloadStore.Task>,
            val kind: String
        ) : ListItem()
    }

    private val liveTextStyler = LiveTextStyler()
    private val titleStyles = java.util.WeakHashMap<TextView, LiveTextStylePolicy.Style>()
    private var items = emptyList<ListItem>()
    private val thumbExecutor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bitmapCache = android.util.LruCache<String, Bitmap>(24)
    private val thumbnailInFlight = ConcurrentHashMap<String, MutableSet<ImageView>>()
    private val thumbnailRetryAt = ConcurrentHashMap<String, Long>()

    fun submitAll(rawTasks: List<DownloadStore.Task>) {
        val all = rawTasks.map { DownloadStore.repairCompleted(context, it) }
        val result = mutableListOf<ListItem>()
        val active = all.filter { it.status != "completed" }
        val completed = all.filter { it.status == "completed" }

        if (active.isNotEmpty()) {
            result += ListItem.SectionHeader(
                word("downloading", "Downloading"), active.size.toString()
            )
            active.forEach { result += ListItem.DownloadItem(it) }
        }

        val free = runCatching { android.os.Environment.getExternalStorageDirectory().freeSpace }.getOrDefault(0L)
        result += ListItem.SectionHeader(
            word("downloaded", "Downloaded"),
            if (free > 0) "${DownloadStore.formatBytes(free)} ${word("available", "available")}" else ""
        )

        // Platform folders. MP3/audio downloads get their own "<Platform> Audios" folder next to the videos one.
        val order = listOf(
            "Facebook" to listOf("facebook", "fb.com", "fb.watch"),
            "YouTube" to listOf("youtube", "youtu.be"),
            "TikTok" to listOf("tiktok"),
            "Instagram" to listOf("instagram", "instagr.am"),
            "Twitter" to listOf("twitter", "x.com"),
            "SoundCloud" to listOf("soundcloud")
        )
        val groups = linkedMapOf<String, MutableList<DownloadStore.Task>>()
        // The kind of every folder: "videos" or "audios". It is kept
        // apart from the name of the folder, because the name can be
        // changed from the settings file.
        val kinds = linkedMapOf<String, String>()
        // The names of the folders come from the settings file, so that
        // they can be changed without a new APK.
        val videosWord = word("videos", "Videos")
        val audiosWord = word("audios", "Audios")
        val otherWord = word("other", "Other")
        order.forEach {
            groups["${it.first} $videosWord"] = mutableListOf()
            groups["${it.first} $audiosWord"] = mutableListOf()
            kinds["${it.first} $videosWord"] = "videos"
            kinds["${it.first} $audiosWord"] = "audios"
        }
        groups["$otherWord $videosWord"] = mutableListOf()
        groups["$otherWord $audiosWord"] = mutableListOf()
        kinds["$otherWord $videosWord"] = "videos"
        kinds["$otherWord $audiosWord"] = "audios"

        completed.forEach { task ->
            val u = task.url.lowercase()
            val platform = order.firstOrNull { (_, keys) -> keys.any(u::contains) }?.first ?: otherWord
            val kind = if (task.quality == "mp3" || task.kind == "audio") audiosWord else videosWord
            groups["$platform $kind"]?.add(task)
        }
        groups.forEach { (name, tasks) ->
            if (tasks.isNotEmpty()) {
                result += ListItem.FolderItem(
                    name,
                    tasks.sortedByDescending { it.id },
                    kinds[name] ?: "videos"
                )
            }
        }

        val oldItems = items
        val newItems = result.toList()
        if (oldItems == newItems) return
        items = newItems
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldItems.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return itemKey(oldItems[oldItemPosition]) == itemKey(newItems[newItemPosition])
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition] == newItems[newItemPosition]
            }
        }).dispatchUpdatesTo(this)
    }

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is ListItem.SectionHeader -> TYPE_SECTION_HEADER
        is ListItem.DownloadItem -> TYPE_DOWNLOAD_ITEM
        is ListItem.FolderItem -> TYPE_FOLDER
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SECTION_HEADER -> HeaderHolder(inflater.inflate(R.layout.item_section_header, parent, false))
            TYPE_FOLDER -> FolderHolder(inflater.inflate(R.layout.item_folder, parent, false))
            else -> ItemHolder(ItemDownloadBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is ListItem.SectionHeader -> bindHeader(holder as HeaderHolder, item)
            is ListItem.DownloadItem -> bindDownload(holder as ItemHolder, item.task)
            is ListItem.FolderItem -> bindFolder(holder as FolderHolder, item)
        }
    }

    private fun bindHeader(holder: HeaderHolder, item: ListItem.SectionHeader) {
        holder.title.text = item.title
        holder.action.text = item.actionText
        val boldFace = com.asghar.downloader.views.BrandTypefaces.bold(context)
        val isDownloading = item.title.equals(word("downloading", "Downloading"), ignoreCase = true) ||
            item.title.contains("downloading", ignoreCase = true)
        if (isDownloading) {
            holder.downloadingContainer?.visibility = View.VISIBLE
            holder.downloadedContainer?.visibility = View.GONE
            holder.titleDownloading?.typeface = boldFace
            holder.titleDownloading?.text = item.title
            holder.titleDownloading?.let { liveTextStyler.apply(it, RemoteConfig.textStyle(context, "folders", "downloading")) }
            holder.countDownloading?.typeface = boldFace
            holder.countDownloading?.text = item.actionText
            holder.countDownloading?.let { liveTextStyler.apply(it, RemoteConfig.dynamicStyle(context, "downloading_count")) }
        } else {
            holder.downloadingContainer?.visibility = View.GONE
            holder.downloadedContainer?.visibility = View.VISIBLE
            holder.titleDownloaded?.typeface = boldFace
            holder.titleDownloaded?.text = item.title
            holder.titleDownloaded?.let { liveTextStyler.apply(it, RemoteConfig.textStyle(context, "folders", "downloaded")) }
            val parts = item.actionText.trim().split(Regex("\\s+"))
            val mem = parts.firstOrNull().orEmpty()
            val avail = if (parts.size > 1) parts.drop(1).joinToString(" ").uppercase() else word("available", "AVAILABLE").uppercase()
            holder.memoryDownloaded?.typeface = boldFace
            holder.memoryDownloaded?.text = mem
            holder.memoryDownloaded?.let { liveTextStyler.apply(it, RemoteConfig.dynamicStyle(context, "available_storage")) }
            holder.availableDownloaded?.typeface = boldFace
            holder.availableDownloaded?.text = avail
            holder.availableDownloaded?.let { liveTextStyler.apply(it, RemoteConfig.textStyle(context, "folders", "available")) }
        }
    }

    private fun bindFolder(holder: FolderHolder, item: ListItem.FolderItem) {
        val boldFace = com.asghar.downloader.views.BrandTypefaces.bold(context)
        holder.name.typeface = boldFace
        // Translate only the label: task grouping and platform identification stay unchanged.
        val platformNames = listOf("Facebook", "YouTube", "TikTok", "Instagram", "Twitter", "SoundCloud")
        val original = platformNames.firstOrNull { item.platform.startsWith("$it ") }
        val shown = original?.let { RemoteConfig.screenText(context, "platforms", it.lowercase(), it) }
        holder.name.text = if (original != null && shown != null) shown + item.platform.removePrefix(original) else item.platform
        liveTextStyler.apply(holder.name, RemoteConfig.dynamicStyle(context, "folder_name"))
        holder.name.isSelected = true

        // Prefer stored totalBytes; if missing (older tasks), fall back to on-disk / published size.
        val total = item.tasks.sumOf { task ->
            when {
                task.totalBytes > 0L -> task.totalBytes
                else -> resolveFileSize(task)
            }
        }
        val showMeta = RemoteConfig.downloadsShowMeta(context, "meta", true)
        val folderWord = if (item.kind == "audios") word("audios", "Audios") else word("videos", "Videos")
        val sizePart = if (total > 0L) " · ${DownloadStore.formatBytes(total)}" else ""
        holder.meta.typeface = boldFace
        holder.meta.text = if (showMeta) "${item.tasks.size} $folderWord$sizePart" else ""
        liveTextStyler.apply(holder.meta, RemoteConfig.dynamicStyle(context, "folder_count_and_size"))

        if (item.kind == "audios") {
            holder.iconType?.setImageResource(R.drawable.ic_sticker_audio)
        } else {
            holder.iconType?.setImageResource(R.drawable.ic_sticker_video)
        }
        holder.iconType?.imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFD700.toInt())

        val watched = if (item.tasks.isNotEmpty()) {
            item.tasks.map { it.watchedPercent }.average().toInt().coerceIn(0, 100)
        } else 0

        val (watchColor, watchText) = when {
            watched == 0 -> Pair(0xFFD4AF37.toInt(), stateWord("not_open", "Not open"))
            watched <= 10 -> Pair(0xFFFF5252.toInt(), "$watched% ${stateWord("watched", "watched")}")
            watched <= 40 -> Pair(0xFFFF9800.toInt(), "$watched% ${stateWord("watched", "watched")}")
            watched <= 70 -> Pair(0xFFFFD700.toInt(), "$watched% ${stateWord("watched", "watched")}")
            else -> Pair(0xFF20E6A1.toInt(), "$watched% ${stateWord("watched", "watched")}")
        }
        holder.status.typeface = boldFace
        holder.status.text = watchText
        liveTextStyler.apply(holder.status, RemoteConfig.textStyle(context, "download_status", if (watched == 0) "not_open" else "watched"))
        holder.status.setTextColor(watchColor)
        holder.iconEye?.imageTintList = android.content.res.ColorStateList.valueOf(watchColor)

        holder.open.text = word("open", "Open")
        holder.open.typeface = boldFace
        holder.open.textSize = 9.5f
        liveTextStyler.apply(holder.open, RemoteConfig.textStyle(context, "folders", "open"))

        val thumbTask = item.tasks.firstOrNull { it.thumbnailUrl.isNotBlank() } ?: item.tasks.firstOrNull()
        loadThumbnail(holder.thumb, thumbTask?.thumbnailUrl, thumbTask?.outputPath)

        val open = View.OnClickListener {
            context.startActivity(Intent(context, PlatformVideosActivity::class.java).apply {
                putExtra("PLATFORM", item.platform)
                putStringArrayListExtra("TASK_IDS", ArrayList(item.tasks.map { it.id }))
            })
        }
        holder.itemView.setOnClickListener(open)
        holder.open.setOnClickListener(open)
    }

    /** Best-effort size for completed tasks that were stored without totalBytes. */
    private fun resolveFileSize(task: DownloadStore.Task): Long {
        if (task.totalBytes > 0L) return task.totalBytes
        val published = DownloadStorage.fileSize(context, task.outputPath)
        if (published > 0L) return published
        runCatching {
            val dir = java.io.File(task.workDir)
            if (dir.isDirectory) {
                val files = dir.listFiles()?.filter {
                    it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
                }.orEmpty()
                val sum = files.sumOf { it.length() }
                if (sum > 0L) return sum
            }
        }
        return 0L
    }

    private fun bindDownload(holder: ItemHolder, task: DownloadStore.Task) {
        val b = holder.binding
        if (b.progress.tag != task.id) {          // row view reused for another download
            b.progress.tag = task.id
            b.progress.reset()
        }
        val thumbKey = task.thumbnailUrl.ifBlank { task.outputPath }
        if (b.ivThumb.tag != thumbKey) {
            b.ivThumb.tag = thumbKey
            b.ivThumb.setImageResource(R.drawable.thumb_placeholder)
        }
        b.watchProgress.visibility = if (task.watchedPercent > 0) View.VISIBLE else View.GONE
        if (task.watchedPercent > 0) b.watchProgress.progress = task.watchedPercent
        loadThumbnail(b.ivThumb, task.thumbnailUrl, task.outputPath)
        b.tvQualityBadge.text = when (task.quality) {
            "4k" -> "4K"; "1080p" -> "1080P"; "720p" -> "720P"; "480p" -> "480P"
            "360p" -> "360P"; "240p" -> "240P"; "mp3" -> "MP3"; else -> task.quality.uppercase()
        }
        val title = DownloadStore.cleanTitle(task.title).ifBlank { word("starting", "Starting") }
        val displayedTitle = if (task.status == "failed" && DownloadStore.isPlaceholderTitle(task.title))
            word("failed", "Download failed") else title
        // Progress refreshes must not restart the title's marquee every 600 ms.
        // Update text/style only when they actually change; remote edits still apply.
        if (b.tvFileName.text.toString() != displayedTitle) b.tvFileName.text = displayedTitle
        val titleStyle = RemoteConfig.dynamicStyle(context, "download_title")
        if (titleStyles[b.tvFileName] != titleStyle) {
            liveTextStyler.apply(b.tvFileName, titleStyle)
            titleStyles[b.tvFileName] = titleStyle
        }
        liveTextStyler.apply(b.tvQualityBadge, RemoteConfig.dynamicStyle(context, "quality_badge"))
        liveTextStyler.apply(b.tvMeta, RemoteConfig.dynamicStyle(context, "download_size"))
        if (!b.tvFileName.isSelected) b.tvFileName.isSelected = true
        if (b.tvFileName.typeface != android.graphics.Typeface.DEFAULT)
            b.tvFileName.typeface = android.graphics.Typeface.DEFAULT
        holder.itemView.setOnLongClickListener { showDeleteDialog(task); true }

        val totalFormatted = when {
            // Approximate totals are explicitly labelled, never shown as exact.
            task.sizeLabel.startsWith("~") && task.totalBytes > 0L -> task.sizeLabel
            task.totalBytes > 0L -> DownloadStore.formatBytes(task.totalBytes)
            task.sizeLabel.isNotBlank() -> task.sizeLabel
            else -> ""
        }
        b.tvMeta.text = when {
            task.status == "completed" && totalFormatted.isNotBlank() -> totalFormatted
            task.downloadedBytes > 0L && totalFormatted.isNotBlank() ->
                "${DownloadStore.formatBytes(task.downloadedBytes)} / $totalFormatted"
            task.downloadedBytes > 0L -> DownloadStore.formatBytes(task.downloadedBytes)
            totalFormatted.isNotBlank() -> totalFormatted
            else -> ""
        }

        val boldFace = com.asghar.downloader.views.BrandTypefaces.bold(context)
        b.tvMeta.typeface = boldFace
        b.btnPause.typeface = boldFace
        b.tvQualityBadge.typeface = boldFace

        fun statusStrip(text: String, failed: Boolean = false) {
            val progressKey = when (text.trim()) {
                "Trying YouTube without cookies…" -> "trying_without_cookies"
                "Trying YouTube cookies…" -> "trying_with_cookies"
                "Downloading directly…" -> "downloading_directly"
                "Connecting to server, please wait…" -> "connecting_to_server"
                "Connecting to the YouTube player API…" -> "youtube_player_api"
                "Loading the YouTube webpage…" -> "youtube_webpage"
                "Loading the YouTube player script…" -> "youtube_player_script"
                "Solving the YouTube player challenge…" -> "youtube_challenge"
                "Connecting to the video stream…" -> "video_stream"
                "Connecting to YouTube…" -> "connecting_to_youtube"
                "Waiting for YouTube to respond…" -> "waiting_for_youtube"
                else -> null
            }
            val value = if (progressKey == null) DownloadStatusText.forRow(text) else
                RemoteConfig.screenText(context, "download_progress", progressKey, text)
            liveTextStyler.apply(b.tvError, if (progressKey == null)
                LiveTextStylePolicy.resolve(null, null, null)
                else RemoteConfig.textStyle(context, "download_progress", progressKey))
            b.tvError.visibility = if (value.isBlank()) View.GONE else View.VISIBLE
            // Do not reset a running marquee on every 600 ms store refresh.
            if (b.tvError.text.toString() != value) b.tvError.text = value
            b.tvError.isSelected = value.isNotBlank()
            b.tvError.setTextColor(if (failed) 0xFFFF8A80.toInt() else 0xFFE0C068.toInt())
        }

        when (task.status) {
            "paused", "cancelled" -> {
                setProgress(b.progress, task.progress)
                b.tvStatus.text = if (task.status == "cancelled") stateWord("cancelled", "Cancelled")
                    else if (task.totalBytes > 0L) "${stateWord("paused", "Paused")} · ${task.progress}%"
                    else stateWord("paused", "Paused")
                b.tvStatus.setTextColor(0xFFFFD700.toInt())
                statusStrip("")
                b.btnPause.text = if (task.status == "cancelled") word("retry", "Retry") else word("resume", "Resume")
                b.btnPause.textSize = 8.0f
                b.btnPause.setBackgroundResource(R.drawable.gold_circle_btn_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { action(task, "RESUME") }
            }
            "failed" -> {
                setProgress(b.progress, task.progress)
                b.tvStatus.text = stateWord("failed", "Failed")
                b.tvStatus.setTextColor(0xFFFF5B5B.toInt())
                statusStrip(task.error, failed = true)
                b.btnPause.text = word("retry", "Retry")
                b.btnPause.textSize = 8.5f
                b.btnPause.setBackgroundResource(R.drawable.gold_circle_btn_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { action(task, "RESUME") }
            }
            "completed" -> {
                setProgress(b.progress, 100)
                val watched = task.watchedPercent
                b.tvStatus.text = if (watched > 0)
                    "$watched% ${stateWord("watched", "watched")}"
                else stateWord("finished", "Finished")
                b.tvStatus.setTextColor(0xFF20E6A1.toInt())
                statusStrip("")
                b.btnPause.text = word("play", "Play")
                b.btnPause.textSize = 8.5f
                b.btnPause.setBackgroundResource(R.drawable.gold_circle_btn_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { openFile(task) }
            }
            else -> {
                b.progress.setAnimated(true)
                val hasBytes = task.totalBytes > 0L && task.downloadedBytes > 0L
                if (hasBytes) {
                    val fine = task.downloadedBytes * 100f / task.totalBytes
                    b.progress.setProgress(fine.coerceIn(0f, 99.5f), true, true)
                } else {
                    b.progress.setIndeterminate(true)   // "Starting…": moving light inside the groove
                }
                val live = mutableListOf<String>()
                // Percentage comes first so a long ETA or speed cannot hide it at the end.
                if (hasBytes) live += (if (task.sizeLabel.startsWith("~")) "~" else "") + "${task.progress}%"
                if (task.speed.isNotBlank()) live += task.speed
                if (task.eta.isNotBlank()) live += task.eta
                b.tvStatus.text = live.joinToString(" · ").ifBlank {
                    if (hasBytes) stateWord("downloading_in_progress", "Downloading…") else stateWord("starting_in_progress", "Starting…")
                }
                b.tvStatus.setTextColor(0xFFE0C068.toInt())
                if (!hasBytes && live.isEmpty()) statusStrip(task.error) else statusStrip("")
                b.btnPause.text = word("pause", "Pause")
                b.btnPause.textSize = 8.5f
                b.btnPause.setBackgroundResource(R.drawable.gold_circle_btn_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { action(task, "PAUSE") }
            }
        }
        val actionKey = when (task.status) {
            "paused" -> "resume"
            "cancelled", "failed" -> "retry"
            "completed" -> "play"
            else -> "pause"
        }
        liveTextStyler.apply(b.btnPause, RemoteConfig.textStyle(context, "downloads", actionKey))
        val statusKey = when (task.status) {
            "paused" -> "paused"
            "cancelled" -> "cancelled"
            "failed" -> "failed"
            "completed" -> if (task.watchedPercent > 0) "watched" else "finished"
            else -> if (task.totalBytes > 0L && task.downloadedBytes > 0L) "downloading_in_progress" else "starting_in_progress"
        }
        if (statusKey != null) liveTextStyler.apply(b.tvStatus, RemoteConfig.textStyle(context, "download_status", statusKey))
        else liveTextStyler.apply(b.tvStatus, LiveTextStylePolicy.resolve(null, null, null))
    }

    private fun setProgress(progress: AnimatedProgressBar, value: Int) {
        progress.setIndeterminate(false)
        progress.setAnimated(false)
        progress.setProgress(value.toFloat(), false, true)
    }

    private fun showDeleteDialog(task: DownloadStore.Task) {
        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle(word("delete_title", "Delete download?"))
            .setMessage(task.title.ifBlank { word("this_download", "This download") })
            .setNegativeButton(word("cancel", "Cancel"), null)
            .setPositiveButton(word("delete", "Delete")) { _, _ ->
                if (isYoutubeUrl(task.url) && task.status in setOf("queued", "downloading")) action(task, "CANCEL")
                DownloadStorage.deletePublishedFile(context, task.outputPath)
                java.io.File(task.workDir).deleteRecursively()
                DownloadStore.remove(context, task.id)
                submitAll(DownloadStore.all(context))
            }
            .show()
    }

    private fun itemKey(item: ListItem): String = when (item) {
        is ListItem.SectionHeader -> "header:${item.title}"
        is ListItem.DownloadItem -> "task:${item.task.id}"
        is ListItem.FolderItem -> "folder:${item.platform}"
    }

    private fun loadThumbnail(view: ImageView, remoteUrl: String?, localPath: String?) {
        val remote = remoteUrl.orEmpty()
        val local = localPath.orEmpty()
        val key = remote.ifBlank { local }
        view.tag = key
        if (key.isBlank()) return
        val cached = bitmapCache.get(key) ?: ThumbnailCache.get(context, key)
        if (cached != null) {
            bitmapCache.put(key, cached)
            view.setImageBitmap(cached)
            return
        }
        // Recycled rows must not keep showing the previous video's picture
        // (or an old black frame) while this one loads.
        view.setImageDrawable(null)
        val youtube = ThumbnailCache.isYoutubeThumbnail(remote)
        if (!youtube) {
            thumbExecutor.execute {
                val bitmap = if (remote.isNotBlank()) ThumbnailCache.loadRemote(context, remote) else null
                    ?: ThumbnailCache.loadLocal(context, local)
                if (bitmap != null) {
                    ThumbnailCache.put(context, key, bitmap)
                    bitmapCache.put(key, bitmap)
                    mainHandler.post {
                        if (view.isAttachedToWindow && view.tag == key) view.setImageBitmap(bitmap)
                    }
                }
            }
            return
        }
        synchronized(thumbnailInFlight) {
            val waiting = thumbnailInFlight[key]
            if (waiting != null) { waiting.add(view); return }
            if ((thumbnailRetryAt[key] ?: 0L) > SystemClock.elapsedRealtime()) {
                if (local.isNotBlank()) {
                    val localKey = "local:$local"
                    if ((thumbnailRetryAt[localKey] ?: 0L) <= SystemClock.elapsedRealtime()) {
                        thumbnailRetryAt[localKey] = SystemClock.elapsedRealtime() + 60_000L
                        thumbExecutor.execute {
                            val bitmap = ThumbnailCache.loadLocal(context, local) ?: return@execute
                            ThumbnailCache.put(context, key, bitmap)
                            bitmapCache.put(key, bitmap)
                            mainHandler.post { if (view.isAttachedToWindow && view.tag == key) view.setImageBitmap(bitmap) }
                        }
                    }
                }
                return
            }
            thumbnailInFlight[key] = linkedSetOf(view)
        }
        thumbExecutor.execute {
            val bitmap = ThumbnailCache.loadRemote(context, remote) ?: ThumbnailCache.loadLocal(context, local)
            val waiting = synchronized(thumbnailInFlight) {
                val views = thumbnailInFlight.remove(key).orEmpty().toList()
                if (bitmap == null) {
                    val now = SystemClock.elapsedRealtime()
                    thumbnailRetryAt.entries.removeAll { it.value <= now }
                    if (thumbnailRetryAt.size >= 128) thumbnailRetryAt.clear()
                    thumbnailRetryAt[key] = now + 60_000L
                } else thumbnailRetryAt.remove(key)
                views
            }
            if (bitmap != null) {
                ThumbnailCache.put(context, key, bitmap)
                bitmapCache.put(key, bitmap)
                mainHandler.post {
                    waiting.forEach { if (it.isAttachedToWindow && it.tag == key) it.setImageBitmap(bitmap) }
                }
            }
        }
    }

    private fun openFile(task: DownloadStore.Task) {
        if (task.outputPath.isBlank()) {
            Toast.makeText(context, RemoteConfig.uiText(context, "File path not available"), Toast.LENGTH_SHORT).show(); return
        }
        context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
            putExtra("URI", task.outputPath); putExtra("TITLE", DownloadStore.cleanTitle(task.title)); putExtra("TASK_ID", task.id)
        })
    }

    class ItemHolder(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)
    class HeaderHolder(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.tvHeaderTitle)
        val action: TextView = v.findViewById(R.id.tvHeaderAction)
        val downloadingContainer: View? = v.findViewById(R.id.headerDownloadingContainer)
        val downloadedContainer: View? = v.findViewById(R.id.headerDownloadedContainer)
        val titleDownloading: TextView? = v.findViewById(R.id.tvHeaderTitleDownloading)
        val countDownloading: TextView? = v.findViewById(R.id.tvDownloadingCount)
        val titleDownloaded: TextView? = v.findViewById(R.id.tvHeaderTitleDownloaded)
        val memoryDownloaded: TextView? = v.findViewById(R.id.tvDownloadedMemory)
        val availableDownloaded: TextView? = v.findViewById(R.id.tvDownloadedAvailable)
    }
    class FolderHolder(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.ivFolderThumb)
        val name: TextView = v.findViewById(R.id.tvFolderName)
        val meta: TextView = v.findViewById(R.id.tvFolderMeta)
        val status: TextView = v.findViewById(R.id.tvFolderStatus)
        val open: Button = v.findViewById(R.id.btnFolderOpen)
        val iconType: ImageView? = v.findViewById(R.id.ivFolderTypeIcon)
        val iconEye: ImageView? = v.findViewById(R.id.ivFolderEyeIcon)
    }
}

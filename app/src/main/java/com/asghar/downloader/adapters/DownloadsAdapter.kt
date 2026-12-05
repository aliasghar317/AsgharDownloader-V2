package com.asghar.downloader.adapters

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.util.TypedValue
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.core.widget.TextViewCompat
import com.asghar.downloader.PlatformVideosActivity
import com.asghar.downloader.R
import com.asghar.downloader.VideoPlayerActivity
import com.asghar.downloader.views.AnimatedProgressBar
import com.asghar.downloader.views.CardFrameSpec
import com.asghar.downloader.views.PlatformFolderCardRow
import com.asghar.downloader.databinding.ItemDownloadBinding
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.ThumbnailCache
import com.asghar.downloader.utils.DownloadStorage
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class DownloadsAdapter(
    private val context: Context,
    private val action: (DownloadStore.Task, String) -> Unit,
    private val onStorageSummary: (String, String) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var backgroundArtMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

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

    private var items = emptyList<ListItem>()
    private val thumbExecutor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bitmapCache = android.util.LruCache<String, Bitmap>(24)

    fun submitAll(rawTasks: List<DownloadStore.Task>) {
        val all = rawTasks.map { DownloadStore.repairCompleted(context, it) }
        val result = mutableListOf<ListItem>()
        val active = all.filter { it.status != "completed" }
        val completed = all.filter { it.status == "completed" }

        if (active.isNotEmpty()) {
            // Background-art mode draws its own section title; keeping an
            // invisible header here still reserves its XML margins and pushes
            // the first visible card away from the downloaded banner.
            if (!backgroundArtMode) {
                result += ListItem.SectionHeader(
                    word("downloading", "Downloading"), active.size.toString()
                )
            }
            active.forEach { result += ListItem.DownloadItem(it) }
        }

        val free = runCatching { android.os.Environment.getExternalStorageDirectory().freeSpace }.getOrDefault(0L)
        val downloadedTitle = word("downloaded", "Downloaded")
        val availableText = if (free > 0) {
            "${DownloadStore.formatBytes(free)} ${word("available", "available")}"
        } else {
            ""
        }
        onStorageSummary(downloadedTitle, availableText)
        if (!backgroundArtMode) result += ListItem.SectionHeader(downloadedTitle, availableText)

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
            is ListItem.DownloadItem -> {
                // The background art replaces decorative labels and headers,
                // not the live download cards. Keep active jobs visible so
                // their progress and pause/resume controls remain reachable.
                val view = holder.itemView
                val params = view.layoutParams
                view.visibility = View.VISIBLE
                if (params != null && params.height == 0) {
                    params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    view.layoutParams = params
                }
                bindDownload(holder as ItemHolder, item.task)
            }
            is ListItem.FolderItem -> bindFolder(holder as FolderHolder, item)
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        val view = holder.itemView
        if (holder.itemViewType == TYPE_FOLDER) {
            // Folder art contains precise visual coordinates. Avoid the
            // stagger/translation animation here so it stays put on every return.
            view.animate().cancel()
            view.alpha = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        if (view.getTag(R.id.downloads_fade_in_done) == true) return
        view.setTag(R.id.downloads_fade_in_done, true)
        view.alpha = 0f
        view.translationY = 12f * view.resources.displayMetrics.density
        val position = holder.bindingAdapterPosition.coerceAtLeast(0)
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay((position.coerceAtMost(10) * 60L))
            .setDuration(300L)
            .start()
    }

    private fun bindHeader(holder: HeaderHolder, item: ListItem.SectionHeader) {
        val isDownloadingTitle = item.title.equals(word("downloading", "Downloading"), ignoreCase = true)
        val params = holder.itemView.layoutParams
        if (backgroundArtMode || isDownloadingTitle) {
            holder.itemView.visibility = View.GONE
            if (params != null) { params.height = 0; holder.itemView.layoutParams = params }
            return
        }
        holder.itemView.visibility = View.VISIBLE
        if (params != null && params.height == 0) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            holder.itemView.layoutParams = params
        }
        holder.title.text = item.title
        holder.action.visibility = if (item.actionText.isBlank()) View.GONE else View.VISIBLE
        val availableLabel = word("available", "available")
        val availableAt = item.actionText.lastIndexOf(availableLabel, ignoreCase = true)
        if (availableAt > 0) {
            val actionText = SpannableString(item.actionText)
            actionText.setSpan(
                ForegroundColorSpan(Color.parseColor("#39E635")), 0, availableAt,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            actionText.setSpan(
                ForegroundColorSpan(Color.parseColor("#D9FFE3")), availableAt, item.actionText.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            holder.action.text = actionText
            holder.action.setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_check_inline, 0)
            holder.action.compoundDrawablePadding = (6f * context.resources.displayMetrics.density).toInt()
        } else {
            holder.action.text = item.actionText
            holder.action.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
        }
    }

    private fun bindFolder(holder: FolderHolder, item: ListItem.FolderItem) {
        // RecyclerView may rebind a still-attached holder after returning from
        // a player. Keep the whole card and baked Open capsule at its baseline.
        holder.row.animate().cancel()
        holder.row.alpha = 1f
        holder.row.translationX = 0f
        holder.row.translationY = 0f
        holder.row.scaleX = 1f
        holder.row.scaleY = 1f
        val frame = CardFrameSpec.load(context)
        holder.row.setCardFrame(frame)
        val recycler = holder.itemView.parent as? RecyclerView
        val parentWidth = recycler?.width ?: 0
        if (parentWidth > 0) {
            holder.row.layoutForWidth(parentWidth)
        } else {
            holder.row.post {
                val width = (holder.itemView.parent as? RecyclerView)?.width ?: 0
                if (width > 0) holder.row.layoutForWidth(width)
            }
        }
        val density = context.resources.displayMetrics.density
        val rowWidthDp = if (parentWidth > 0) {
            minOf(parentWidth - (2f * CardFrameSpec.ROW_SIDE_MARGIN_DP * density),
                CardFrameSpec.MAX_ROW_WIDTH_DP * density) / density
        } else CardFrameSpec.BASE_ROW_WIDTH_DP
        val k = (rowWidthDp / CardFrameSpec.BASE_ROW_WIDTH_DP).coerceIn(0.85f, 1.25f)
        val textZoneWidthPx = ((rowWidthDp * (CardFrameSpec.TEXT_R - CardFrameSpec.TEXT_L) - 24f) * density)
            .roundToInt().coerceAtLeast((64f * density).roundToInt())
        holder.name.gravity = android.view.Gravity.CENTER
        holder.metaRow.gravity = android.view.Gravity.CENTER
        holder.statusRow.gravity = android.view.Gravity.CENTER
        holder.meta.gravity = android.view.Gravity.CENTER
        holder.status.gravity = android.view.Gravity.CENTER
        holder.meta.maxWidth = textZoneWidthPx
        holder.status.maxWidth = textZoneWidthPx
        holder.name.text = item.platform
        holder.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * k)
        TextViewCompat.setAutoSizeTextTypeUniformWithPresetSizes(
            holder.name, intArrayOf((12f * k).roundToInt(), (13f * k).roundToInt(), (14f * k).roundToInt()).distinct().sorted().toIntArray(),
            TypedValue.COMPLEX_UNIT_SP
        )
        holder.meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * k)
        TextViewCompat.setAutoSizeTextTypeUniformWithPresetSizes(
            holder.meta, intArrayOf((10.5f * k).roundToInt(), (11f * k).roundToInt(), (11.5f * k).roundToInt()).distinct().sorted().toIntArray(),
            TypedValue.COMPLEX_UNIT_SP
        )
        holder.status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * k)
        TextViewCompat.setAutoSizeTextTypeUniformWithPresetSizes(
            holder.status, intArrayOf((10.5f * k).roundToInt(), (11f * k).roundToInt(), (11.5f * k).roundToInt()).distinct().sorted().toIntArray(),
            TypedValue.COMPLEX_UNIT_SP
        )
        holder.name.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        holder.name.setShadowLayer(3f * k * density, 0f, 0f, Color.parseColor("#CC9B6EFF"))
        holder.openText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * k)
        holder.openText.setShadowLayer(2f * k * density, 0f, 0f, Color.parseColor("#99FFFFFF"))
        // Prefer stored totalBytes; if missing (older tasks), fall back to on-disk / published size.
        val total = item.tasks.sumOf { task ->
            when {
                task.totalBytes > 0L -> task.totalBytes
                else -> resolveFileSize(task)
            }
        }
        // The line with the number of the videos and the size. It can be
        // hidden from the settings file.
        val showMeta = RemoteConfig.downloadsShowMeta(context, "meta", true)
        // The word after the number is the one of the folder: a folder of
        // audios says "audios", and not "videos". Before, every folder
        // said "videos", even the ones that hold audios.
        val folderWord = if (item.kind == "audios") {
            word("audios", "audios").lowercase()
        } else {
            word("videos", "videos").lowercase()
        }
        holder.meta.text = if (showMeta)
            "${item.tasks.size} $folderWord${if (total > 0) " · ${DownloadStore.formatBytes(total)}" else ""}"
        else ""
        holder.metaRow.visibility = if (showMeta) View.VISIBLE else View.GONE
        holder.kindIcon.setImageResource(
            when {
                item.kind == "audios" -> R.drawable.ic_folder_audio
                item.platform.equals("YouTube Videos", ignoreCase = true) -> R.drawable.ic_folder_youtube
                else -> R.drawable.ic_folder_video
            }
        )
        val watched = item.tasks.map { it.watchedPercent }.average().toInt().coerceIn(0, 100)
        holder.status.text = if (watched > 0)
            "$watched% ${stateWord("watched", "watched")}"
        else stateWord("not_open", "Not open")
        // A clear progress colour: red at 0%, amber at halfway, and green
        // at 100%. Both the percentage and eye glyph always use the same hue.
        val watchedColor = if (watched == 0) {
            Color.parseColor("#9CA3C7")
        } else {
            Color.HSVToColor(floatArrayOf(120f * watched / 100f, 0.82f, 1f))
        }
        holder.status.setTextColor(watchedColor)
        holder.statusIcon.setColorFilter(watchedColor)
        val thumbTask = item.tasks.firstOrNull { it.thumbnailUrl.isNotBlank() } ?: item.tasks.firstOrNull()
        loadThumbnail(holder.thumb, thumbTask?.thumbnailUrl, thumbTask?.outputPath)

        val open = View.OnClickListener {
            context.startActivity(Intent(context, PlatformVideosActivity::class.java).apply {
                putExtra("PLATFORM", item.platform)
                putStringArrayListExtra("TASK_IDS", ArrayList(item.tasks.map { it.id }))
            })
        }
        holder.itemView.setOnClickListener(open)
        // Recycled rows must not keep a pressed/focused transform from the
        // previous folder, otherwise the baked-in Open capsule appears to jump.
        holder.open.animate().cancel()
        holder.openContent.animate().cancel()
        holder.open.scaleX = 1f
        holder.open.scaleY = 1f
        holder.open.translationX = 0f
        holder.open.translationY = 0f
        holder.openContent.scaleX = 1f
        holder.openContent.scaleY = 1f
        holder.openContent.translationX = 0f
        holder.openContent.translationY = 0f
        holder.openHighlight.visibility = View.GONE
        holder.open.setOnClickListener(open)
        holder.open.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> holder.openHighlight.visibility = View.VISIBLE
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    holder.openHighlight.visibility = View.GONE
            }
            false
        }
        holder.open.onFocusChangeListener = null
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
            b.ivThumb.setImageResource(R.drawable.downloads_thumb_placeholder)
        }
        b.watchProgress.visibility = if (task.watchedPercent > 0) View.VISIBLE else View.GONE
        if (task.watchedPercent > 0) b.watchProgress.progress = task.watchedPercent
        loadThumbnail(b.ivThumb, task.thumbnailUrl, task.outputPath)
        b.tvQualityBadge.text = when (task.quality) {
            "4k" -> "4K"; "1080p" -> "1080P"; "720p" -> "720P"; "480p" -> "480P"
            "360p" -> "360P"; "240p" -> "240P"; "mp3" -> "MP3"; else -> task.quality.uppercase()
        }
        b.tvFileName.text = DownloadStore.cleanTitle(task.title)
            .ifBlank { word("starting", "Starting") }
        holder.itemView.setOnLongClickListener { showDeleteDialog(task); true }

        b.tvMeta.text = when {
            task.status == "completed" && task.totalBytes > 0 -> DownloadStore.formatBytes(task.totalBytes)
            task.totalBytes > 0 -> "${DownloadStore.formatBytes(task.downloadedBytes)} / ${DownloadStore.formatBytes(task.totalBytes)}"
            task.downloadedBytes > 0 -> DownloadStore.formatBytes(task.downloadedBytes)
            task.sizeLabel.isNotBlank() -> task.sizeLabel
            else -> ""
        }

        when (task.status) {
            "paused" -> {
                setProgress(b.progress, task.progress)
                b.tvStatus.text = "${stateWord("paused", "Paused")} · ${task.progress}%"
                b.tvStatus.setTextColor(0xFFFFB020.toInt())
                b.btnPause.text = word("resume", "Resume")
                b.btnPause.setBackgroundResource(R.drawable.play_button_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { action(task, "RESUME") }
            }
            "failed" -> {
                setProgress(b.progress, task.progress)
                b.tvStatus.text = if (task.error.isNotBlank())
                    "${stateWord("failed", "Failed")} · ${task.error}"
                else stateWord("failed", "Failed")
                b.tvStatus.setTextColor(0xFFFF5B5B.toInt())
                b.btnPause.text = word("retry", "Retry")
                b.btnPause.setBackgroundResource(R.drawable.play_button_bg)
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
                b.btnPause.text = word("play", "Play")
                b.btnPause.setBackgroundResource(R.drawable.play_button_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { openFile(task) }
            }
            else -> {
                b.progress.setAnimated(true)
                val hasBytes = task.totalBytes > 0L && task.downloadedBytes > 0L
                if (hasBytes || task.progress > 0) {
                    val fine = if (hasBytes) (task.downloadedBytes * 100f / task.totalBytes) else task.progress.toFloat()
                    b.progress.setProgress(fine.coerceIn(0f, 99.5f), true)
                } else {
                    b.progress.setIndeterminate(true)   // "Starting…": moving light instead of an empty bar
                }
                val live = mutableListOf<String>()
                if (task.speed.isNotBlank()) live += task.speed
                if (task.eta.isNotBlank()) live += task.eta
                if (task.progress > 0) live += "${task.progress}%"
                // While nothing is transferring yet, show the reason note (slow start / VPN) under "Starting…".
                b.tvStatus.text = live.joinToString(" · ").ifBlank {
                    if (task.error.isNotBlank()) task.error else "Starting…"
                }
                b.tvStatus.setTextColor(if (live.isEmpty() && task.error.isNotBlank()) 0xFFFFB020.toInt() else 0xFFAAAAAA.toInt())
                b.btnPause.text = word("pause", "Pause")
                b.btnPause.setBackgroundResource(R.drawable.pause_button_bg)
                b.btnPause.isEnabled = true
                b.btnPause.setOnClickListener { action(task, "PAUSE") }
            }
        }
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
        if (key.isBlank()) {
            view.tag = ""
            view.setImageResource(R.drawable.downloads_thumb_placeholder)
            return
        }
        if (view.tag != key) {
            view.tag = key
            view.setImageResource(R.drawable.downloads_thumb_placeholder)
        }
        val cached = bitmapCache.get(key) ?: ThumbnailCache.get(context, key)
        if (cached != null) {
            bitmapCache.put(key, cached)
            view.setImageBitmap(cached)
            return
        }
        thumbExecutor.execute {
            val bitmap = (if (remote.isNotBlank()) ThumbnailCache.loadRemote(context, remote) else null)
                ?: ThumbnailCache.loadLocal(context, local)
            if (bitmap != null) {
                ThumbnailCache.put(context, key, bitmap)
                bitmapCache.put(key, bitmap)
                mainHandler.post {
                    if (view.isAttachedToWindow && view.tag == key) view.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun openFile(task: DownloadStore.Task) {
        if (task.outputPath.isBlank()) {
            Toast.makeText(context, "File path not available", Toast.LENGTH_SHORT).show(); return
        }
        context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
            putExtra("URI", task.outputPath); putExtra("TITLE", DownloadStore.cleanTitle(task.title)); putExtra("TASK_ID", task.id)
        })
    }

    class ItemHolder(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)
    class HeaderHolder(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.tvHeaderTitle)
        val action: TextView = v.findViewById(R.id.tvHeaderAction)
    }
    class FolderHolder(v: View) : RecyclerView.ViewHolder(v) {
        val row: PlatformFolderCardRow = v as PlatformFolderCardRow
        val thumb: ImageView = v.findViewById(R.id.ivFolderThumb)
        val name: TextView = v.findViewById(R.id.tvFolderName)
        val meta: TextView = v.findViewById(R.id.tvFolderMeta)
        val metaRow: android.widget.LinearLayout = v.findViewById(R.id.llFolderMetaRow)
        val kindIcon: ImageView = v.findViewById(R.id.ivFolderKind)
        val statusRow: android.widget.LinearLayout = v.findViewById(R.id.folderStatusRow)
        val statusIcon: ImageView = v.findViewById(R.id.ivFolderStatus)
        val status: TextView = v.findViewById(R.id.tvFolderStatus)
        val open: View = v.findViewById(R.id.btnFolderOpen)
        val openContent: View = v.findViewById(R.id.folderOpenContent)
        val openText: TextView = v.findViewById(R.id.tvFolderOpenText)
        val openHighlight: View = v.findViewById(R.id.folderOpenHighlight)
    }
}

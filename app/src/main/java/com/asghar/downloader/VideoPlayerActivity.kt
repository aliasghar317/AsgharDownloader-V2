package com.asghar.downloader

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Matrix
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Rational
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.LiveTextStyler
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.views.AudioVisualizerView
import com.asghar.downloader.views.GradientTextView
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full featured in-app player (Media3 / ExoPlayer) with its own controls:
 *  - screen lock, rotate, playback speed
 *  - floating window (picture-in-picture) - only while a video is really playing
 *  - swipe up/down on the left side = brightness, right side = volume, swipe sideways = seek,
 *    double tap left/right = -10 s / +10 s
 *  - next / previous buttons that move through the videos of the opened folder
 *  - animated visualizer for audio files (no black screen)
 */
@OptIn(UnstableApi::class)
class VideoPlayerActivity : AppCompatActivity() {
    private val liveTextStyler = LiveTextStyler()


    private companion object {
        const val TAG = "VideoPlayer"
        const val G_NONE = 0
        const val G_BRIGHT = 1
        const val G_VOLUME = 2
        const val G_SEEK = 3
        val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "wma")

        /** The ways the video can be shown on the screen. */
        const val RESIZE_FIT = 0
        const val RESIZE_FILL = 1
        const val RESIZE_ZOOM = 2
        const val RESIZE_STRETCH = 3
        const val RESIZE_16_9 = 4
        const val RESIZE_4_3 = 5

        /** The key under which the display mode is kept when the screen turns. */
        const val KEY_RESIZE_MODE = "resize_mode"
    }

    /**
     * The display mode of the video.
     *
     * 0 = Fit, 1 = Fill (crop), 2 = Zoom 100%, 3 = Stretch, 4 = 16:9, 5 = 4:3.
     */
    private var resizeMode = RESIZE_16_9

    /**
     * True while the player shows the video in a TextureView.
     *
     * A TextureView is needed for the "Fill" and "Stretch" modes, because a
     * SurfaceView is drawn in its own layer and cannot be scaled or cropped.
     */
    private var usingTextureSurface = false

    // True while the player view is being replaced.
    //
    // Replacing the view takes the player away for a moment, and the library
    // tells the app about the size of the video at that moment. That call
    // comes straight back into this class, and without this flag it would
    // start the replacement again - and again, until the app goes down.
    private var rebuildingPlayerView = false

    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var playerView: PlayerView
    // The frame with the buttons.
    //
    // It is not a "lateinit" field on purpose: the screen is filled right
    // after the layout is set, and that happens before this frame has been
    // looked up. A "lateinit" field that is read too early closes the app
    // with "lateinit property controls has not been initialized".
    private var controls: View? = null
    private lateinit var gestureLayer: View
    private lateinit var audioPanel: View
    // True when the settings file lets the sound panel be shown. When it
    // does not, the panel stays out of the way for good.
    private var audioPanelAllowed = true
    private lateinit var audioVisual: AudioVisualizerView
    private lateinit var audioTitle: TextView
    private lateinit var audioBrandTitle: GradientTextView
    private lateinit var tvTitle: TextView
    private lateinit var tvPosition: TextView
    private lateinit var tvDuration: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnPlay: ImageButton
    private lateinit var btnPrev: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var btnLock: ImageButton
    private lateinit var btnUnlock: ImageButton
    // The unlock button that lives outside the hidden "controls" frame, so it
    // stays on the screen while the screen is locked.
    private lateinit var btnSpeed: TextView
    private lateinit var btnEqualizer: TextView

    // The equalizer of the phone. It changes the sound of the audio the
    // way the music app of the phone does it.
    private var equalizer: Equalizer? = null
    private var equalizerIndex = 0
    private var equalizerAttached = false
    // The audio session the equalizer was made for. The equalizer of the
    // phone cannot tell it itself, so it is kept here.
    private var equalizerSession = 0
    private lateinit var btnResize: ImageButton
    private lateinit var bottomBar: View
    private lateinit var topBar: View
    private lateinit var indicator: View
    private lateinit var indIcon: ImageView
    private lateinit var indText: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var audioManager: AudioManager

    private var uris: List<String> = emptyList()
    private var titles: List<String> = emptyList()
    private var ids: List<String> = emptyList()

    private var locked = false
    private var inPip = false
    private var audioMode = false

    /**
     * True once the player has reported the real tracks of the current item.
     * Until then the audio mode is only a guess from the file name.
     */
    private var tracksKnown = false
    private var userSeeking = false
    private var speedIndex = 1
    /**
     * The speeds of the video.
     *
     * The list comes from the settings file when it names one, so that it
     * can be changed without a new APK. The list that is built into the
     * app is used when the file says nothing.
     */
    private val speeds: FloatArray by lazy {
        RemoteConfig.playerNumbers(this, "speeds") ?: floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f)
    }
    private var saveTick = 0

    // gesture state
    private var gMode = G_NONE
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var seekStartPos = 0L
    private var seekTarget = 0L

    private val ticker = object : Runnable {
        override fun run() {
            updateProgressUi()
            if (++saveTick % 2 == 0) savePlayback()
            handler.postDelayed(this, 500L)
        }
    }
    private val hideControlsRunnable = Runnable { hideControls() }
    private val hideIndicatorRunnable = Runnable { indicator.visibility = View.GONE }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The display mode survives a rotation of the screen.
        // The size of the picture when the video is opened comes from the
        // settings file, so that it can be changed without a new APK. The
        // size that was in use when the screen was left is kept, so that
        // turning the phone does not change it.
        resizeMode = savedInstanceState?.getInt(KEY_RESIZE_MODE, defaultResizeMode())
            ?: defaultResizeMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_video_player)
        enterImmersive()

        playerView = findViewById(R.id.playerView)
        controls = findViewById(R.id.controls)
        gestureLayer = findViewById(R.id.gestureLayer)
        audioPanel = findViewById(R.id.audioPanel)
        audioVisual = findViewById(R.id.audioVisual)
        audioTitle = findViewById(R.id.audioTitle)
        audioBrandTitle = findViewById(R.id.audioBrandTitle)
        tvTitle = findViewById(R.id.tvTitle)
        tvPosition = findViewById(R.id.tvPosition)
        tvDuration = findViewById(R.id.tvDuration)
        seekBar = findViewById(R.id.seekBar)
        btnPlay = findViewById(R.id.btnPlay)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnLock = findViewById(R.id.btnLock)
        btnUnlock = findViewById(R.id.btnUnlock)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnEqualizer = findViewById(R.id.btnEqualizer)
        btnResize = findViewById(R.id.btnResize)
        // The parts of the player and the words on the buttons come from
        // the settings file, so that they can be changed without a new APK.
        applyRemotePlayerSettings()
        bottomBar = findViewById(R.id.bottomBar)
        topBar = findViewById(R.id.topBar)
        indicator = findViewById(R.id.indicator)
        indIcon = findViewById(R.id.indIcon)
        indText = findViewById(R.id.indText)
        spinner = findViewById(R.id.bufferingSpinner)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        // ---- what to play: a whole folder (URIS + INDEX) or one file (URI) ----
        var startIndex = 0
        val listUris = intent.getStringArrayListExtra("URIS")
        if (!listUris.isNullOrEmpty()) {
            uris = listUris
            titles = intent.getStringArrayListExtra("TITLES") ?: arrayListOf()
            ids = intent.getStringArrayListExtra("TASK_IDS") ?: arrayListOf()
            startIndex = intent.getIntExtra("INDEX", 0).coerceIn(0, uris.size - 1)
        } else {
            val raw = intent.getStringExtra("URI") ?: run { finish(); return }
            uris = listOf(raw)
            titles = listOf(intent.getStringExtra("TITLE").orEmpty())
            ids = listOf(intent.getStringExtra("TASK_ID").orEmpty())
        }

        val items = uris.mapIndexed { i, raw ->
            val uri = if (raw.contains("://")) Uri.parse(raw) else Uri.fromFile(File(raw))
            MediaItem.Builder().setUri(uri).setMediaId(ids.getOrNull(i).orEmpty().ifBlank { "item-$i" }).build()
        }

        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(), true
            )
            .build()
        player = exo
        playerView.player = exo
        exo.addListener(playerListener)

        var startPos = 0L
        DownloadStore.get(this, ids.getOrNull(startIndex).orEmpty())?.let { t ->
            if (t.playbackPositionMs > 0 && t.playbackPositionMs < t.durationMs - 1500) startPos = t.playbackPositionMs
        }
        exo.setMediaItems(items, startIndex, startPos)
        exo.prepare()
        exo.playWhenReady = true

        setupControls()
        setupGestures()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) {
                    Toast.makeText(this@VideoPlayerActivity, RemoteConfig.uiText(this@VideoPlayerActivity, "Screen is locked. Tap the lock icon to unlock."), Toast.LENGTH_SHORT).show()
                    // The buttons come back, so that the lock icon can be
                    // tapped to unlock the screen.
                    showControls()
                } else finishAndSave()
            }
        })

        refreshForCurrentItem()
        updatePlayIcon()
        // The display mode that was picked before the screen was turned is
        // applied again.
        applyResizeMode()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    // ------------------------------------------------------------------ player events
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayIcon()
            audioVisual.setPlaying(isPlaying)
            if (isPlaying) scheduleHide() else handler.removeCallbacks(hideControlsRunnable)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            // The size of the video is only known once it starts, and the
            // "Fill" and "Stretch" modes need it for their matrix.
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            applyResizeMode()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updatePlayIcon()

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The next item has its own tracks, so the guess is reset.
            tracksKnown = false
            refreshForCurrentItem()
            showControls()
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (tracks.groups.isEmpty()) return
            // The real tracks decide whether this is an audio file. A file that
            // carries a video track is always played as a video, even when it
            // was saved with an "mp3" quality.
            tracksKnown = true
            val hasVideo = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
            val hasAudio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
            if (hasVideo) setAudioMode(false) else if (hasAudio) setAudioMode(true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            spinner.visibility = if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            updatePlayIcon()
            if (playbackState == Player.STATE_ENDED) {
                val id = player?.currentMediaItem?.mediaId.orEmpty()
                DownloadStore.get(this@VideoPlayerActivity, id)?.let { task ->
                    val dur = player?.duration?.takeIf { it > 0 } ?: task.durationMs
                    DownloadStore.upsert(
                        this@VideoPlayerActivity,
                        task.copy(watchedPercent = 100, playbackPositionMs = dur, durationMs = dur)
                    )
                }
                showControls()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            spinner.visibility = View.GONE
            Toast.makeText(this@VideoPlayerActivity, RemoteConfig.uiText(this@VideoPlayerActivity, "This file cannot be played."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshForCurrentItem() {
        val p = player ?: return
        val index = p.currentMediaItemIndex.coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        val title = titles.getOrNull(index).orEmpty().ifBlank {
            File(uris.getOrNull(index).orEmpty()).nameWithoutExtension
        }
        tvTitle.text = title
        audioTitle.text = title
        btnPrev.alpha = if (uris.size > 1) 1f else 0.35f
        btnNext.alpha = if (p.hasNextMediaItem()) 1f else 0.35f

        // The audio mode is decided by the REAL media tracks (see
        // onTracksChanged), not by the file name or the quality that was
        // requested. Guessing from the extension switched the audio panel on
        // for videos that were saved with an "mp3" quality, and the dark
        // panel then showed up over the video.
        //
        // Until the tracks are known, the file name is only a hint: a file
        // that really is an audio file gets the audio panel as soon as the
        // player reports its tracks. When the new item is NOT an audio file
        // the panel is switched off straight away, so a panel of the previous
        // item can never stay on the screen.
        if (!tracksKnown) {
            val ext = uris.getOrNull(index).orEmpty().substringBefore('?').substringAfterLast('.', "").lowercase()
            if (ext in AUDIO_EXT) setAudioMode(true) else setAudioMode(false)
        }
    }

    private fun setAudioMode(on: Boolean) {
        audioMode = on
        // The panel is INVISIBLE and not GONE when it is not in use.
        //
        // The player uses a SurfaceView, and a SurfaceView renders in its own
        // hardware layer that sits ABOVE the normal view hierarchy on some
        // devices. A GONE parent is not enough there: the panel's dark
        // background still showed up as a black rectangle under the video
        // (that is the empty box that was seen in the middle of the screen).
        // INVISIBLE keeps the panel in the hierarchy but draws nothing, so
        // nothing can leak through the surface.
        if (!audioPanelAllowed) {
            audioPanel.visibility = View.GONE
            audioBrandTitle.visibility = View.GONE
            audioTitle.visibility = View.GONE
            audioVisual.visibility = View.GONE
            audioVisual.setPlaying(false)
            return
        }
        audioPanel.visibility = if (on) View.VISIBLE else View.INVISIBLE
        // The children are hidden as well, so a leftover title can never show
        // up over a video.
        audioBrandTitle.visibility = if (on) View.VISIBLE else View.GONE
        audioTitle.visibility = if (on) View.VISIBLE else View.GONE
        audioVisual.visibility = if (on) View.VISIBLE else View.GONE
        audioVisual.setPlaying(on && player?.isPlaying == true)
        // The gesture layer swallows every touch. In audio mode it is switched
        // off, so the visualizer and the title are not covered by it.
        gestureLayer.isClickable = !on
        if (on) {
            // The colorful "ASGHAR DOWNLOADER" title is the same animated view the home screen
            // uses. restartAnimation() is called on every switch into audio mode because the
            // view can be attached while the window is not yet ready to animate.
            audioBrandTitle.post { audioBrandTitle.restartAnimation() }
            showControls()
        }
    }

    // ------------------------------------------------------------------ display mode
    /**
     * Applies the display mode of the video.
     *
     * Media3's `AspectRatioFrameLayout` has three modes that are used here:
     *   RESIZE_MODE_FIT  - the whole video is visible, black bars above/below
     *   RESIZE_MODE_ZOOM - the video is 1:1, so the long side is cut off
     *   RESIZE_MODE_FILL - the frame ignores the aspect ratio
     *
     * "Fill" and "Stretch" both need the frame to be scaled and cropped, and
     * a SurfaceView cannot do that - so for those two modes the player view is
     * built again with a TextureView, and a matrix is put on it:
     *   Fill    - the video keeps its shape, the screen is full and the
     *              overflow is cut off
     *   Stretch - the video is pulled over the whole screen and looks
     *              distorted
     *
     * 16:9 and 4:3 simply give the frame that aspect ratio.
     */
    private fun applyResizeMode() {
        // The content frame of the player is the AspectRatioFrameLayout of the
        // Media3 library - it is the one that carries the aspect ratio.
        // The frame is looked up without a cast that could fail: if the
        // library ever puts another view there, the video still plays and
        // only the resizing does not work.
        val frame = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                as? AspectRatioFrameLayout
        if (frame == null) {
            Toast.makeText(this, RemoteConfig.uiText(this, "This video cannot be resized"), Toast.LENGTH_SHORT).show()
            return
        }
        // Fill and Stretch need a TextureView, and the type of the surface
        // cannot be changed while the player runs - so the player view is
        // built again when the type has to change.
        val needsTexture = false
        if (needsTexture != usingTextureSurface && !rebuildingPlayerView) {
            // The player is put aside for a moment while the view is
            // replaced, and it is attached again right afterwards. The
            // position of the video is kept, so that the video does not
            // start again from the beginning.
            val position = player?.currentPosition ?: 0L
            val wasPlaying = player?.playWhenReady == true
            rebuildPlayerView(needsTexture)
            player?.seekTo(position)
            player?.playWhenReady = wasPlaying
            return
        }
        //
        // The frame of the library only listens to the aspect ratio when the
        // ratio is a real number. With -1 it leaves the frame the whole
        // screen, and the video is then pulled over that whole frame - which
        // is why a portrait video opened as a full screen picture. So the
        // ratio of the video itself is read out of the player and given to
        // the frame.
        val videoRatio = playerVideoRatio()

        when (resizeMode) {
            RESIZE_FIT -> {
                // The whole video is visible and it keeps its own shape.
                // There are black bars above and below when the video is
                // not as wide as the screen.
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                frame.setAspectRatio(if (videoRatio > 0f) videoRatio else 16f / 9f)
                clearSurfaceMatrix()
            }
            RESIZE_ZOOM -> {
                // The video is shown at its own size (1:1), so the long side
                // is cut off.
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
                frame.setAspectRatio(if (videoRatio > 0f) videoRatio else 16f / 9f)
                clearSurfaceMatrix()
            }
            RESIZE_FILL -> {
                // The screen is full and the video keeps its shape - the
                // overflow is cut off.
                //
                // This is done by the frame itself and not by a matrix: a
                // matrix cannot change the shape of the video, it can only
                // move it and scale it. That is why this mode looked the
                // same as "Fit" before.
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
                frame.setAspectRatio(if (videoRatio > 0f) videoRatio else 16f / 9f)
                clearSurfaceMatrix()
            }
            RESIZE_STRETCH -> {
                // The video is pulled over the whole screen, so it looks
                // distorted.
                //
                // The frame is told to ignore the ratio: that is what
                // RESIZE_MODE_FILL is for. The surface is left alone, so
                // that the video is not stretched twice.
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL)
                frame.setAspectRatio(if (videoRatio > 0f) videoRatio else 16f / 9f)
                clearSurfaceMatrix()
            }
            RESIZE_16_9 -> {
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                frame.setAspectRatio(16f / 9f)
                clearSurfaceMatrix()
            }
            RESIZE_4_3 -> {
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                frame.setAspectRatio(4f / 3f)
                clearSurfaceMatrix()
            }
        }
        // The number in front of the size button always says which size is
        // on, also right at the start.
    }

    /**
     * The width-to-height ratio of the video that is playing.
     *
     * It is 0 when the size of the video is not known yet.
     */
    private fun playerVideoRatio(): Float {
        val size = player?.videoSize ?: return 0f
        if (size.width <= 0 || size.height <= 0) return 0f
        return size.width.toFloat() / size.height.toFloat()
    }

    /**
     * The TextureView that shows the video, or null when the player uses a
     * SurfaceView.
     *
     * Media3 puts the surface into the content frame as its first child, so
     * the frame is asked first and the whole player view is searched after
     * that.
     */
    private fun videoTexture(): TextureView? {
        val frame = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_content_frame)
        (frame?.getChildAt(0) as? TextureView)?.let { return it }
        val group = playerView as? ViewGroup ?: return null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is TextureView) return child
            (child as? ViewGroup)?.let { nested ->
                for (j in 0 until nested.childCount) {
                    val n = nested.getChildAt(j)
                    if (n is TextureView) return n
                }
            }
        }
        return null
    }

    /**
     * Puts a matrix on the video surface.
     *
     * With `stretch` the video is pulled over the whole surface, so it looks
     * distorted. Without it the video keeps its shape and is cut off on the
     * long side (that is the "Fill" mode).
     */
    private fun applySurfaceMatrix(stretch: Boolean) {
        val texture = videoTexture() ?: return
        val size = player?.videoSize ?: return
        if (size.width <= 0 || size.height <= 0) return
        val viewW = texture.width
        val viewH = texture.height
        if (viewW <= 0 || viewH <= 0) {
            texture.post { applySurfaceMatrix(stretch) }
            return
        }
        val videoW = size.width.toFloat()
        val videoH = size.height.toFloat()
        val matrix = Matrix()
        if (stretch) {
            // The video is pulled over the whole surface in both directions,
            // so it looks distorted.
            matrix.setScale(viewW / videoW, viewH / videoH)
        } else {
            // "Fill": the video keeps its shape and covers the whole surface.
            // The overflow on the long side is cut off.
            val scale = maxOf(viewW / videoW, viewH / videoH)
            matrix.setScale(scale, scale)
        }
        texture.setTransform(matrix)
    }

    private fun clearSurfaceMatrix() {
        videoTexture()?.setTransform(Matrix())
    }

    /**
     * Builds the player view again with the other kind of surface.
     *
     * A SurfaceView is fast but it cannot be scaled or cropped, so the
     * "Fill" and "Stretch" modes need a TextureView. The type of the surface
     * cannot be changed while the player runs, so the view is replaced.
     */
    private fun rebuildPlayerView(texture: Boolean) {
        if (rebuildingPlayerView) return
        val parent = playerView.parent as? ViewGroup ?: return
        val index = parent.indexOfChild(playerView)
        val layoutParams = playerView.layoutParams
        val oldView = playerView
        // The old view is put aside first and only thrown away when the new
        // one is really there. If anything goes wrong on the way, the old
        // one is put back, so that the player keeps working instead of the
        // app closing.
        var newView: PlayerView? = null
        var failed = false
        rebuildingPlayerView = true
        try {
            oldView.player = null
            parent.removeView(oldView)
            val created = LayoutInflater.from(this)
                .inflate(
                    if (texture) R.layout.view_player_surface_texture else R.layout.view_player_surface,
                    parent, false
                ) as PlayerView
            created.layoutParams = layoutParams
            parent.addView(created, index)
            newView = created
        } catch (e: Throwable) {
            Log.w(TAG, "The player view could not be rebuilt", e)
            failed = true
            // Put the old view back, so that the video keeps playing.
            runCatching {
                if (newView?.parent == null && oldView.parent == null) {
                    parent.addView(oldView, index.coerceAtMost(parent.childCount))
                }
                oldView.player = player
            }
            usingTextureSurface = !texture
        } finally {
            rebuildingPlayerView = false
        }
        if (failed) return
        val view = newView ?: return
        playerView = view
        usingTextureSurface = texture
        view.player = player
        // The size of the video is only known after the player is attached, so
        // the mode is applied once more.
        view.post { applyResizeMode() }
    }

    /**
     * Moves to the next display mode.
     *
     * The six modes go in a fixed order and the list starts again at the
     * beginning, so a long press on the resize button walks through all of
     * them: Fit -> Fill - crop -> Zoom 100% -> Stretch -> 16:9 -> 4:3 -> Fit.
     * The name of the mode that is now active is shown for a moment, so it is
     * clear what happened.
     */
    /**
     * Uses the parts of the player and the words on the buttons that come
     * from the settings file.
     *
     * A part that the file does not name is left as it is, so that a file
     * that changes one thing does not change the rest.
     */
    private fun applyRemotePlayerSettings() {
        // The parts that can be hidden.
        // The sound button follows the switch of the features as well, so
        // that it can be turned off from either place.
        val eqAllowed = RemoteConfig.feature(this, "eq", true)
        hidePart("eq", btnEqualizer, eqAllowed)
        hidePart("speed", btnSpeed, true)
        hidePart("resize", btnResize, true)
        hidePart("rotate", findViewById(R.id.btnRotate), true)
        hidePart("pip", findViewById(R.id.btnPip), true)
        hidePart("lock", btnLock, true)
        hidePart("audio", audioPanel, true)

        // The words on the buttons. The two buttons that carry a picture
        // have no word on them, so they are left alone.
        RemoteConfig.playerLabel(this, "eq")?.let { btnEqualizer.text = it }
        RemoteConfig.playerLabel(this, "speed")?.let { btnSpeed.text = it }
        RemoteConfig.playerLabel(this, "audio")?.let { audioTitle.text = it }
        RemoteConfig.playerLabel(this, "brand")?.let { audioBrandTitle.setTitle(it) }
        liveTextStyler.apply(btnEqualizer, RemoteConfig.textStyle(this, "player", "eq"))
        liveTextStyler.apply(btnSpeed, RemoteConfig.textStyle(this, "player", "speed"))
        liveTextStyler.apply(audioTitle, RemoteConfig.textStyle(this, "player", "audio"))
    }

    /**
     * Hides a part of the player when the settings file says so.
     *
     * A part that the file does not name is left alone.
     */
    private fun hidePart(key: String, view: android.view.View?, allowed: Boolean = true) {
        if (view == null) return
        if (key == "audio") audioPanelAllowed = wantedPart("audio") && allowed
        val wanted = RemoteConfig.playerPart(this, key) ?: return
        view.visibility = if (wanted && allowed) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** True when the settings file lets this part of the player be shown. */
    private fun wantedPart(key: String): Boolean =
        RemoteConfig.playerPart(this, key) ?: true

    /**
     * The order of the sizes of the picture, from the settings file.
     *
     * The file names the sizes by their number: 1 is 16:9, 2 is 4:3, 3 is
     * Fit, 4 is Fill - crop, 5 is Zoom 100% and 6 is Stretch. A number that
     * is not one of these is left out, so that the video never gets a size
     * that does not exist.
     */
    private fun remoteResizeOrder(): List<Int> {
        val numbers = RemoteConfig.playerNumbers(this, "resize_order") ?: return emptyList()
        val result = ArrayList<Int>()
        for (n in numbers) {
            // The file names the sizes by the number that is shown on the
            // screen: 1 is 16:9, 2 is 4:3, 3 is Fit, 4 is Fill - crop,
            // 5 is Zoom 100% and 6 is Stretch.
            val mode = when (n.toInt()) {
                1 -> RESIZE_16_9
                2 -> RESIZE_4_3
                3 -> RESIZE_FIT
                4 -> RESIZE_FILL
                5 -> RESIZE_ZOOM
                6 -> RESIZE_STRETCH
                else -> -1
            }
            if (mode < 0) continue
            if (result.contains(mode)) continue
            result.add(mode)
        }
        return result
    }

    private fun cycleResizeMode() {
        // The order of the sizes comes from the settings file when it names
        // one, so that it can be changed without a new APK. The order that
        // is built into the app is used when the file says nothing: 16:9,
        // 4:3, Fit, Fill - crop, Zoom 100%, Stretch.
        val order = remoteResizeOrder()
        resizeMode = if (order.isNotEmpty()) {
            val at = order.indexOf(resizeMode)
            order[(at + 1) % order.size]
        } else {
            when (resizeMode) {
                RESIZE_16_9 -> RESIZE_4_3
                RESIZE_4_3 -> RESIZE_FIT
                RESIZE_FIT -> RESIZE_FILL
                RESIZE_FILL -> RESIZE_ZOOM
                RESIZE_ZOOM -> RESIZE_STRETCH
                else -> RESIZE_16_9
            }
        }
        applyResizeMode()
        Toast.makeText(this, "${resizeModeNumber(resizeMode)} - ${resizeModeName(resizeMode)}",
            Toast.LENGTH_SHORT).show()
        scheduleHide()
    }

    // ------------------------------------------------------------------ sound
    /**
     * The sound of the audio is changed with the equalizer of the phone.
     *
     * The presets are the ones that every phone has - Flat, Jazz, Rock,
     * Pop, Classical, Hip-Hop, Dance and Bass. A tap on the button moves to
     * the next one, and the name of the preset is shown.
     *
     * The equalizer needs the audio session of the player, so it can only
     * be made once the sound is really playing. When the phone has no
     * equalizer, the button says so and nothing else happens.
     */
    /**
     * The sound settings that the settings file names, and that the phone
     * really has.
     *
     * The phone gives every sound setting a name of its own. A name that
     * the phone does not have is left out, so that the sound never gets
     * one that is not there.
     */
    private fun remoteEqPresets(eq: android.media.audiofx.Equalizer): List<Int> {
        val names = RemoteConfig.playerPresets(this, "eq_presets") ?: return emptyList()
        val total = eq.numberOfPresets.toInt()
        val result = ArrayList<Int>()
        for (name in names) {
            for (i in 0 until total) {
                try {
                    val onPhone = eq.getPresetName(i.toShort())
                    if (!onPhone.isNullOrBlank() && onPhone.equals(name, true)) {
                        if (!result.contains(i)) result.add(i)
                        break
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "The name of the sound setting could not be read", e)
                }
            }
        }
        return result
    }

    private fun cycleEqualizer() {
        val eq = ensureEqualizer()
        if (eq == null) {
            Toast.makeText(this, RemoteConfig.uiText(this, "This phone has no sound effects"), Toast.LENGTH_SHORT).show()
            return
        }
        val presets = eq.numberOfPresets.toInt()
        if (presets <= 1) {
            Toast.makeText(this, RemoteConfig.uiText(this, "This phone has only one sound effect"), Toast.LENGTH_SHORT).show()
            return
        }
        // The button shows the sound that is on, so the person knows which
        // one it is. The phone gives every preset a name of its own
        // ("Flat", "Jazz", "Rock", "Pop" and so on), and a tap walks
        // through all of them, one after the other.
        //
        // When the settings file names the sounds that are wanted, only
        // those are walked through, and only the ones that the phone really
        // has. The voice of the video is left as it is.
        val wanted = remoteEqPresets(eq)
        val pool = if (wanted.isEmpty()) (0 until presets).toList() else wanted
        equalizerIndex = (equalizerIndex + 1) % pool.size
        val chosen = pool[equalizerIndex]
        try {
            eq.usePreset(chosen.toShort())
            val name = eq.getPresetName(chosen.toShort())
            btnEqualizer.text = if (name.isNullOrBlank()) "EQ" else name
            Toast.makeText(this, "Sound: ${if (name.isNullOrBlank()) chosen else name}",
                Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Log.w(TAG, "The sound effect could not be changed", e)
        }
    }

    /**
     * Makes the equalizer of the phone and connects it to the player.
     *
     * It is made again when the audio session of the player changes, because
     * the equalizer belongs to that session.
     */
    private fun ensureEqualizer(): Equalizer? {
        val p = player ?: return null
        val session = runCatching { p.audioSessionId }.getOrNull() ?: return null
        // 0 means the sound of the whole phone (the old way) and -1 means
        // the player has not opened an audio session yet. In both cases the
        // equalizer cannot be made.
        if (session <= 0) return null
        if (equalizerAttached && equalizer != null && equalizerSession == session) {
            return equalizer
        }
        equalizerAttached = false
        runCatching { equalizer?.release() }
        equalizer = null
        try {
            val eq = Equalizer(0, session)
            eq.enabled = true
            equalizer = eq
            equalizerAttached = true
            equalizerSession = session
            return eq
        } catch (e: Throwable) {
            Log.w(TAG, "This phone has no equalizer", e)
            equalizer = null
            equalizerAttached = false
            return null
        }
    }

    /** Puts the sound of the phone back the way it was. */
    private fun releaseEqualizer() {
        runCatching { equalizer?.release() }
        equalizer = null
        equalizerAttached = false
        equalizerSession = 0
    }

    /**
     * The number of the size that is on: 1 is 16:9, 2 is 4:3, 3 is Fit,
     * 4 is Fill - crop, 5 is Zoom 100% and 6 is Stretch.
     *
     * The number is shown in front of the size button, so that it is clear
     * which size it is and which one comes next.
     */
    /**
     * The size of the picture that the file names, as a mode of the app.
     *
     * The file names it by the number that is shown on the button: 1 is
     * 16:9, 2 is 4:3, 3 is Fit, 4 is Fill - crop, 5 is Zoom 100% and 6
     * is Stretch.
     */
    private fun resizeModeFromNumber(number: Int): Int = when (number) {
        1 -> RESIZE_16_9
        2 -> RESIZE_4_3
        3 -> RESIZE_FIT
        4 -> RESIZE_FILL
        5 -> RESIZE_ZOOM
        6 -> RESIZE_STRETCH
        else -> RESIZE_16_9
    }

    /**
     * The size of the picture that the video has when it is opened.
     *
     * It comes from the settings file, under "player.default_resize", so
     * that it can be changed without a new APK. When the file says
     * nothing, 16:9 is used.
     */
    private fun defaultResizeMode(): Int {
        return resizeModeFromNumber(RemoteConfig.playerDefaultResize(this))
    }

    private fun resizeModeNumber(mode: Int): Int = when (mode) {
        RESIZE_16_9 -> 1
        RESIZE_4_3 -> 2
        RESIZE_FIT -> 3
        RESIZE_FILL -> 4
        RESIZE_ZOOM -> 5
        RESIZE_STRETCH -> 6
        else -> 1
    }

    /** Puts the number of the size that is on in front of the button. */
    /** The name of a display mode, for the message after a long press. */
    private fun resizeModeName(mode: Int): String = when (mode) {
        RESIZE_FILL -> "Fill - crop"
        RESIZE_ZOOM -> "Zoom 100%"
        RESIZE_STRETCH -> "Stretch"
        RESIZE_16_9 -> "16:9"
        RESIZE_4_3 -> "4:3"
        else -> "Fit (default)"
    }

    // ------------------------------------------------------------------ controls
    private fun setupControls() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finishAndSave() }
        btnPlay.setOnClickListener { togglePlay(); scheduleHide() }
        btnNext.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.hasNextMediaItem()) { p.seekToNextMediaItem(); p.play() }
            else Toast.makeText(this, RemoteConfig.uiText(this, "This is the last video"), Toast.LENGTH_SHORT).show()
        }
        btnPrev.setOnClickListener {
            val p = player ?: return@setOnClickListener
            when {
                p.currentPosition > 3000L -> p.seekTo(0L)
                p.hasPreviousMediaItem() -> { p.seekToPreviousMediaItem(); p.play() }
                else -> p.seekTo(0L)
            }
        }
        btnLock.setOnClickListener { setLocked(true) }
        btnUnlock.setOnClickListener { setLocked(false) }
        findViewById<ImageButton>(R.id.btnRotate).setOnClickListener {
            val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        findViewById<ImageButton>(R.id.btnPip).setOnClickListener {
            if (canEnterPip()) enterPip()
            else Toast.makeText(this, RemoteConfig.uiText(this, "Floating window works while a video is playing."), Toast.LENGTH_SHORT).show()
        }
        btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speeds.size
            player?.setPlaybackSpeed(speeds[speedIndex])
            val s = speeds[speedIndex]
            btnSpeed.text = if (s == s.toInt().toFloat()) "${s.toInt()}x" else "${s}x"
            scheduleHide()
        }
        btnEqualizer.setOnClickListener {
            cycleEqualizer()
            scheduleHide()
        }
        // A tap on the button moves straight to the next size. There is no
        // list of the sizes in between: the button shows the number of the
        // size that is on, and the next tap shows the next one.
        btnResize.setOnClickListener {
            cycleResizeMode()
            scheduleHide()
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = player?.duration ?: return
                if (dur > 0) tvPosition.text = fmt(dur * progress / 1000L)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userSeeking = true
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val p = player
                val dur = p?.duration ?: 0L
                if (p != null && dur > 0) p.seekTo(dur * (sb?.progress ?: 0) / 1000L)
                userSeeking = false
                scheduleHide()
            }
        })
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playWhenReady && p.playbackState != Player.STATE_ENDED) p.pause()
        else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
            p.play()
        }
    }

    private fun updatePlayIcon() {
        val p = player ?: return
        val playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        btnPlay.setImageResource(if (playing) R.drawable.ic_player_pause else R.drawable.ic_player_play)
    }

    private fun updateProgressUi() {
        val p = player ?: return
        if (userSeeking) return
        val dur = p.duration
        val pos = p.currentPosition
        if (dur > 0) {
            seekBar.progress = (pos * 1000L / dur).toInt().coerceIn(0, 1000)
            tvDuration.text = fmt(dur)
        }
        tvPosition.text = fmt(pos)
        seekBar.secondaryProgress = if (dur > 0) (p.bufferedPosition * 1000L / dur).toInt().coerceIn(0, 1000) else 0
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    /**
     * Shows the buttons of the player and the buttons of the phone.
     *
     * The navigation buttons of the phone (back, home, list) belong to the
     * screen as well, so they are shown and hidden together with the buttons
     * of the player: a tap on the screen brings both, and when the buttons of
     * the player go away again the buttons of the phone go with them.
     */
    private fun showControls() {
        if (inPip) return
        if (locked) {
            // While the screen is locked only the top bar stays, because the
            // unlock button is in it. Without it there would be nothing left
            // to tap to unlock the phone.
            controls?.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.GONE
            showUnlockTemporarily()
            showSystemBars()
            handler.removeCallbacks(hideControlsRunnable)
            handler.postDelayed(hideControlsRunnable, 3500L)
            return
        }
        controls?.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        // The lock button is in the top bar, so it comes back by hand.
        if (!locked) btnLock.visibility = View.VISIBLE
        showSystemBars()
        scheduleHide()
    }

    /**
     * Hides the buttons of the player and the buttons of the phone.
     *
     * The lock button goes away with the rest, so that the screen is clean
     * while the video plays. A tap on the screen brings it back.
     */
    private fun hideControls() {
        if (audioMode) return            // nothing else to look at, keep controls on screen
        // The lock button is in the top bar. While the screen is locked the
        // top bar stays, because the unlock button is in it - without it
        // there would be nothing left to tap to unlock the phone. The rest
        // of the controls go away.
        if (locked) {
            controls?.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.GONE
            btnLock.visibility = View.GONE
            btnUnlock.visibility = View.VISIBLE
        } else {
            controls?.visibility = View.GONE
            btnLock.visibility = View.GONE
        }
        hideSystemBars()
    }

    /**
     * Shows the navigation buttons of the phone.
     *
     * They are shown only for a short time, because a tap on the screen is
     * what brings them back. When they are hidden again the player keeps
     * running, nothing is interrupted.
     */
    private fun showSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    /** Hides the navigation buttons of the phone again. */
    private fun hideSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (player?.isPlaying == true && !audioMode && !locked) handler.postDelayed(hideControlsRunnable, 3500L)
    }

    // ------------------------------------------------------------------ screen lock
    private fun setLocked(value: Boolean) {
        locked = value
        handler.removeCallbacks(hideControlsRunnable)
        if (value) {
            // The bar of the buttons goes away, and so do the navigation
            // buttons of the phone. The top bar stays, because the unlock
            // button is in it - without it there would be nothing left to
            // tap to unlock the phone.
            bottomBar.visibility = View.GONE
            indicator.visibility = View.GONE
            btnLock.visibility = View.GONE
            btnUnlock.visibility = View.VISIBLE
            hideSystemBars()
            Toast.makeText(this, RemoteConfig.uiText(this, "Screen locked. Tap the padlock to unlock."), Toast.LENGTH_SHORT).show()
        } else {
            // The unlock button disappears and the lock button takes its place
            // again - both live in the same place on the screen, so the
            // player never shows a button in one place and its counterpart in
            // another.
            btnUnlock.visibility = View.GONE
            btnLock.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            controls?.visibility = View.VISIBLE
            scheduleHide()
        }
    }

    /**
     * Makes sure that the way to unlock the screen is there.
     *
     * The unlock button sits in the top bar, in the same slot as the lock
     * button, so that one always takes the place of the other. The top bar
     * stays on the screen while the screen is locked, so there is always
     * something to tap to unlock the phone.
     *
     * The button used to disappear again after three seconds, which meant
     * that the lock could not be undone: the button was gone and the lock
     * icon was gone as well, so there was nothing left to tap.
     */
    private fun showUnlockTemporarily() {
        btnLock.visibility = View.GONE
        btnUnlock.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ gestures
    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // A tap on the screen brings the buttons of the player and the
                // navigation buttons of the phone. A second tap takes them
                // away again.
                if (locked) showControls()
                else if (controls?.visibility == View.VISIBLE && !audioMode) hideControls()
                else showControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked || inPip) return true
                val w = gestureLayer.width.toFloat()
                when {
                    e.x < w / 3f -> seekBy(-10_000L)
                    e.x > w * 2f / 3f -> seekBy(10_000L)
                    else -> togglePlay()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (locked || inPip || e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (gMode == G_NONE) {
                    if (abs(dy) > abs(dx) && abs(dy) > slop) {
                        gMode = if (e1.x < gestureLayer.width / 2f) G_BRIGHT else G_VOLUME
                        startBrightness = currentBrightness()
                        startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    } else if (abs(dx) > abs(dy) && abs(dx) > slop * 2 && (player?.duration ?: 0L) > 0L) {
                        gMode = G_SEEK
                        seekStartPos = player?.currentPosition ?: 0L
                    } else return true
                }
                val height = gestureLayer.height.toFloat().coerceAtLeast(1f)
                val fraction = (e1.y - e2.y) / (height * 0.75f)
                when (gMode) {
                    G_BRIGHT -> {
                        val b = (startBrightness + fraction).coerceIn(0.02f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = b
                        window.attributes = lp
                        showIndicator(R.drawable.ic_player_brightness, "${(b * 100).roundToInt()}%")
                    }
                    G_VOLUME -> {
                        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val v = (startVolume + fraction * max).roundToInt().coerceIn(0, max)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        showIndicator(R.drawable.ic_player_volume, "${v * 100 / max}%")
                    }
                    G_SEEK -> {
                        val dur = player?.duration ?: 0L
                        val w = gestureLayer.width.toFloat().coerceAtLeast(1f)
                        seekTarget = (seekStartPos + dx / w * 90_000f).toLong().coerceIn(0L, dur.coerceAtLeast(0L))
                        showIndicator(R.drawable.ic_player_seek, "${fmt(seekTarget)} / ${fmt(dur)}")
                    }
                }
                return true
            }
        })
        gestureLayer.setOnTouchListener { _, ev ->
            // In audio mode the gesture layer must NOT swallow the touches: the
            // visualizer and the audio title live under it and have to be able
            // to receive them (the panel is above the player, the layer is
            // above the panel).
            if (audioMode) return@setOnTouchListener false
            detector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) endGesture()
            true
        }
    }

    private fun endGesture() {
        if (gMode == G_SEEK) player?.seekTo(seekTarget)
        if (gMode != G_NONE) {
            handler.removeCallbacks(hideIndicatorRunnable)
            handler.postDelayed(hideIndicatorRunnable, 700L)
        }
        gMode = G_NONE
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + deltaMs).coerceIn(0L, dur))
        showIndicator(R.drawable.ic_player_seek, if (deltaMs > 0) "+10s" else "-10s")
        handler.removeCallbacks(hideIndicatorRunnable)
        handler.postDelayed(hideIndicatorRunnable, 700L)
    }

    private fun showIndicator(iconRes: Int, text: String) {
        indIcon.setImageResource(iconRes)
        indText.text = text
        indicator.visibility = View.VISIBLE
        handler.removeCallbacks(hideIndicatorRunnable)
    }

    private fun currentBrightness(): Float {
        val set = window.attributes.screenBrightness
        if (set >= 0f) return set
        return runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f)
    }

    // ------------------------------------------------------------------ floating window (PiP)
    private fun canEnterPip(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            !audioMode && player?.isPlaying == true

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val size = player?.videoSize
        var num = size?.width ?: 16
        var den = size?.height ?: 9
        if (num <= 0 || den <= 0) { num = 16; den = 9 }
        val ratio = num.toFloat() / den
        if (ratio > 2.39f || ratio < 0.4184f) { num = 16; den = 9 }
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(num, den)).build())
        }
    }

    // Pressing Home while a video is playing opens the floating window; paused video does not.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (canEnterPip()) enterPip()
    }

    override fun onPictureInPictureModeChanged(inPipMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPipMode, newConfig)
        inPip = inPipMode
        if (inPipMode) {
            controls?.visibility = View.GONE
            btnUnlock.visibility = View.GONE
            indicator.visibility = View.GONE
            // The floating window has no buttons of its own, so the
            // navigation buttons of the phone go away as well.
            hideSystemBars()
        } else if (!locked) {
            controls?.visibility = View.VISIBLE
            showSystemBars()
            scheduleHide()
        }
    }

    // ------------------------------------------------------------------ lifecycle
    /**
     * The screen fills the whole display and the navigation buttons of the
     * phone follow the buttons of the player: they are shown by a tap on the
     * screen and they go away again with the buttons of the player.
     *
     * The call happens again every time the window gets the focus, so the
     * state of the buttons is looked at before something is hidden that
     * should be visible.
     */
    private fun enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // The buttons of the player are visible at this moment, so the
        // navigation buttons of the phone belong to them and are shown as
        // well.
        //
        // This is called right after the layout is set, before the buttons
        // have been looked up. So it is checked whether they are there at
        // all - asking for a button that was not looked up yet would close
        // the app.
        val buttonsVisible = controls?.visibility == View.VISIBLE
        if (buttonsVisible && !inPip) {
            c.show(WindowInsetsCompat.Type.systemBars())
        } else {
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    private fun finishAndSave() {
        savePlayback()
        finish()
    }

    override fun onPause() {
        savePlayback()
        // The navigation buttons of the phone are given back, so that they
        // are there in the app that comes next.
        runCatching {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // The display mode is kept when the screen is turned.
        outState.putInt(KEY_RESIZE_MODE, resizeMode)
    }

    private val remoteSettingsListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) applyRemotePlayerSettings()
        }
    }

    override fun onStart() {
        super.onStart()
        RemoteConfig.addSettingsListener(remoteSettingsListener)
    }

    override fun onStop() {
        RemoteConfig.removeSettingsListener(remoteSettingsListener)
        // Also reached when the floating window is closed: stop playback then.
        player?.pause()
        savePlayback()
        super.onStop()
    }

    override fun onDestroy() {
        releaseEqualizer()
        handler.removeCallbacksAndMessages(null)
        player?.removeListener(playerListener)
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun savePlayback() {
        val p = player ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        if (id.startsWith("item-")) return
        val pos = p.currentPosition
        val dur = p.duration
        if (dur <= 0) return
        val percent = ((pos * 100L) / dur).toInt().coerceIn(0, 100)
        DownloadStore.get(this, id)?.let { task ->
            DownloadStore.upsert(this, task.copy(watchedPercent = percent, playbackPositionMs = pos, durationMs = dur))
        }
    }
}

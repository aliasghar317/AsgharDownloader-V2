package com.asghar.downloader.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Fixed, slice-rendered artwork for the Downloads screen; the list never scrolls this view. */
class DownloadsBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private var bitmap: Bitmap? = null
    private var baseColor = DownloadsBgSpec.BASE_FALLBACK_COLOR
    private var bitmapAttempted = false
    private var statusInsetPx = 0
    private var navigationInsetPx = 0
    private var debugListTopPx = 0f
    private var debugListBottomPx = 0f

    val hasBackgroundArt: Boolean get() = bitmap != null
    val sampledBaseColor: Int get() = baseColor
    val statusInset: Int get() = statusInsetPx
    val navigationInset: Int get() = navigationInsetPx

    fun loadBackground(): Boolean {
        loadBitmapOnce()
        invalidate()
        return hasBackgroundArt
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    fun setSystemInsets(statusBarPx: Int, navigationBarPx: Int) {
        if (statusInsetPx == statusBarPx && navigationInsetPx == navigationBarPx) return
        statusInsetPx = statusBarPx
        navigationInsetPx = navigationBarPx
        invalidate()
    }

    fun setDebugListBounds(top: Float, bottom: Float) {
        debugListTopPx = top
        debugListBottomPx = bottom
        if (DownloadsBgSpec.DEBUG_BG_GUIDES) invalidate()
    }

    private fun loadBitmapOnce() {
        if (bitmapAttempted) return
        bitmapAttempted = true
        bitmap = runCatching {
            val resourceId = resources.getIdentifier("bg_downloads", "drawable", context.packageName)
            if (resourceId == 0) return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeResource(resources, resourceId, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val targetWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            var sample = 1
            while (ceil(bounds.outWidth.toDouble() / sample).toInt() > targetWidth) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inDither = true
            }
            BitmapFactory.decodeResource(resources, resourceId, options)
        }.getOrNull()
        bitmap?.let { image ->
            val x = (DownloadsBgSpec.BASE_SAMPLE_X.toFloat() * image.width / DownloadsBgSpec.IMAGE_WIDTH)
                .roundToInt().coerceIn(0, image.width - 1)
            val y = (DownloadsBgSpec.BASE_SAMPLE_Y.toFloat() * image.height / DownloadsBgSpec.IMAGE_HEIGHT)
                .roundToInt().coerceIn(0, image.height - 1)
            baseColor = image.getPixel(x, y)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        loadBitmapOnce()
        canvas.drawColor(baseColor)
        val image = bitmap ?: return
        if (width <= 0 || height <= 0) return

        val scale = width / DownloadsBgSpec.IMAGE_WIDTH
        val shiftDown = max(0f, statusInsetPx - DownloadsBgSpec.STATUS_ANCHOR_Y * scale)
        val sourceScaleY = image.height / DownloadsBgSpec.IMAGE_HEIGHT
        val imageSourceWidth = image.width
        val topSource = Rect(
            0,
            0,
            imageSourceWidth,
            (DownloadsBgSpec.TOP_SLICE_HEIGHT * sourceScaleY).roundToInt().coerceIn(1, image.height)
        )
        val topDestination = RectF(0f, shiftDown, width.toFloat(), shiftDown + DownloadsBgSpec.TOP_SLICE_HEIGHT * scale)

        if (shiftDown > 0f) {
            val edgeRows = (DownloadsBgSpec.TOP_GAP_STRETCH_SOURCE_PX * sourceScaleY).roundToInt().coerceAtLeast(1).coerceAtMost(image.height)
            canvas.drawBitmap(
                image,
                Rect(0, 0, imageSourceWidth, edgeRows),
                RectF(0f, 0f, width.toFloat(), shiftDown),
                imagePaint
            )
        }
        canvas.drawBitmap(image, topSource, topDestination, imagePaint)

        val bottomTop = height - navigationInsetPx - DownloadsBgSpec.BOTTOM_SLICE_HEIGHT * scale
        val bottomSource = Rect(
            0,
            (DownloadsBgSpec.BOTTOM_SLICE_TOP * sourceScaleY).roundToInt().coerceIn(0, image.height - 1),
            imageSourceWidth,
            image.height
        )
        val bottomDestination = RectF(0f, bottomTop, width.toFloat(), height - navigationInsetPx.toFloat())
        canvas.drawBitmap(image, bottomSource, bottomDestination, imagePaint)

        val fadePx = DownloadsBgSpec.TOP_FADE_DP * density
        val topFadeStart = topDestination.bottom - fadePx
        fadePaint.shader = LinearGradient(
            0f, topFadeStart, 0f, topDestination.bottom,
            intArrayOf(Color.TRANSPARENT, baseColor), null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, topFadeStart, width.toFloat(), topDestination.bottom, fadePaint)
        val bottomFadeEnd = bottomTop + fadePx
        fadePaint.shader = LinearGradient(
            0f, bottomTop, 0f, bottomFadeEnd,
            intArrayOf(baseColor, Color.TRANSPARENT), null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, bottomTop, width.toFloat(), bottomFadeEnd, fadePaint)
        fadePaint.shader = null

        if (DownloadsBgSpec.DEBUG_BG_GUIDES) drawGuides(canvas, scale, shiftDown)
    }

    private fun drawGuides(canvas: Canvas, scale: Float, shift: Float) {
        fun x(imageX: Float) = imageX * scale
        fun y(imageY: Float) = imageY * scale + shift
        val touch = max(DownloadsBgSpec.BACK_SIZE * scale, DownloadsBgSpec.BACK_MIN_TOUCH_DP * density)
        canvas.drawRect(
            x(DownloadsBgSpec.BACK_CENTER_X) - touch / 2f,
            y(DownloadsBgSpec.BACK_CENTER_Y) - touch / 2f,
            x(DownloadsBgSpec.BACK_CENTER_X) + touch / 2f,
            y(DownloadsBgSpec.BACK_CENTER_Y) + touch / 2f,
            guidePaint
        )
        canvas.drawRect(
            x(DownloadsBgSpec.TITLE_LEFT), y(DownloadsBgSpec.TITLE_CENTER_Y - DownloadsBgSpec.TITLE_GUIDE_HALF_HEIGHT),
            x(DownloadsBgSpec.TITLE_RIGHT), y(DownloadsBgSpec.TITLE_CENTER_Y + DownloadsBgSpec.TITLE_GUIDE_HALF_HEIGHT), guidePaint
        )
        canvas.drawRect(
            x(DownloadsBgSpec.STORAGE_LEFT), y(DownloadsBgSpec.STORAGE_TITLE_CENTER_Y - DownloadsBgSpec.STORAGE_TITLE_GUIDE_HALF_HEIGHT),
            x(DownloadsBgSpec.STORAGE_RIGHT), y(DownloadsBgSpec.STORAGE_TITLE_CENTER_Y + DownloadsBgSpec.STORAGE_TITLE_GUIDE_HALF_HEIGHT), guidePaint
        )
        canvas.drawRect(
            x(DownloadsBgSpec.STORAGE_LEFT), y(DownloadsBgSpec.STORAGE_VALUE_CENTER_Y - DownloadsBgSpec.STORAGE_VALUE_GUIDE_HALF_HEIGHT),
            x(DownloadsBgSpec.STORAGE_RIGHT), y(DownloadsBgSpec.STORAGE_VALUE_CENTER_Y + DownloadsBgSpec.STORAGE_VALUE_GUIDE_HALF_HEIGHT), guidePaint
        )
        canvas.drawRect(0f, debugListTopPx, width.toFloat(), debugListBottomPx, guidePaint)
    }
}

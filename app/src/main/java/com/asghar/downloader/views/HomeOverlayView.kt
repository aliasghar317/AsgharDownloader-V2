package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.asghar.downloader.HomeBgSpec

/**
 * The parts of the home screen that are drawn over the picture.
 *
 * The picture already holds the frames of everything, but a few things
 * have to be drawn on top of it:
 *
 *  - the dot of the quality that is chosen, in the ring of that row,
 *  - the small star and the two short lines under the words at the
 *    bottom of the screen.
 *
 * The view never takes a touch: it is only paint.
 */
class HomeOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    // ---- the chosen quality -------------------------------------------

    /** The row of the ring that carries the dot, or -1 for none. */
    private var selectedIndex = -1

    /** How far the dot has grown, for the little bounce when it appears. */
    private var dotScale = 1f
    /** How much the dot is there, from 0 to 1. */
    private var dotAlpha = 1f

    private var dotAnimator: ValueAnimator? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = 0xFFD946EF.toInt()
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99E040FB.toInt()
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val lineGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---- the star at the bottom ----------------------------------------

    private var starScale = 1f
    private var starAnimator: ValueAnimator? = null

    // ---- the guides for the people who build the screen ----------------

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0xFFFF0000.toInt()
    }

    /** The picture the places are measured on is drawn behind, so the
     *  places have to be found in it. */
    private var imageWidth = 841f
    private var imageHeight = 1870f

    /** Where the picture stands on the screen. */
    private var pictureLeft = 0f
    private var pictureTop = 0f
    private var pictureWidth = 0f
    private var pictureHeight = 0f

    init {
        setWillNotDraw(false)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent?): Boolean = false
    override fun onTouchEvent(event: android.view.MotionEvent?): Boolean = false

    /** Tells the view how big the picture is, so that the places can be
     *  found in it. */
    fun setImageSize(width: Int, height: Int) {
        if (width > 0) imageWidth = width.toFloat()
        if (height > 0) imageHeight = height.toFloat()
        invalidate()
    }

    /**
     * Tells the view where the picture stands on the screen, so that the
     * parts that are drawn on top of it land on the right place.
     */
    fun setPictureRect(left: Float, top: Float, width: Float, height: Float) {
        pictureLeft = left
        pictureTop = top
        pictureWidth = width
        pictureHeight = height
        invalidate()
    }

    /**
     * Puts the dot on the ring of the row that is chosen.
     *
     * The dot of the row that was chosen before fades away, and the new
     * one grows a little past its size before it settles, so that the
     * eye follows it.
     */
    fun setSelected(index: Int) {
        if (selectedIndex == index) return
        selectedIndex = index
        dotAnimator?.cancel()
        dotScale = 0.6f
        dotAlpha = 0f
        dotAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedValue as Float
                dotAlpha = f
                // It grows past its size a little, and then settles.
                dotScale = 0.6f + 0.55f * f - 0.15f * f * f
                invalidate()
            }
            start()
        }
        invalidate()
    }

    /** The row that carries the dot. */
    fun selectedIndex(): Int = selectedIndex

    private fun startStarPulse() {
        starAnimator = ValueAnimator.ofFloat(0.9f, 1.1f).apply {
            duration = 2000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                starScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        dotAnimator?.cancel()
        starAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    /**
     * Turns a place of the picture into a place of the screen.
     *
     * The picture does not always fill the screen, so the place is found
     * inside the picture and the picture is then placed on the screen.
     */
    private fun x(fraction: Float): Float =
        pictureLeft + fraction * (if (pictureWidth > 0f) pictureWidth else width.toFloat())

    private fun y(fraction: Float): Float =
        pictureTop + fraction * (if (pictureHeight > 0f) pictureHeight else height.toFloat())

    /** How wide the picture is on the screen, used for the round things. */
    private fun pictureSize(): Float =
        if (pictureWidth > 0f) pictureWidth else width.toFloat()

    override fun onDraw(canvas: Canvas) {
        drawTaglineLines(canvas)
        drawChosenRing(canvas)
        if (HomeBgSpec.DEBUG_HOME_GUIDES) drawGuides(canvas)
    }

    // ------------------------------------------------------------------
    // The two short lines beside the words under the name.
    // ------------------------------------------------------------------

    /**
     * The two short lines that stand on each side of the words under
     * the name of the app.
     *
     * The picture of the background does not have them, so they are
     * drawn here: a thin line whose colour fades towards the outside.
     */
    private fun drawTaglineLines(canvas: Canvas) {
        val cy = y(HomeBgSpec.TAGLINE_Y)
        val leftStart = x(HomeBgSpec.TAGLINE_LINE_L_L)
        val leftEnd = x(HomeBgSpec.TAGLINE_LINE_L_R)
        val rightStart = x(HomeBgSpec.TAGLINE_LINE_R_L)
        val rightEnd = x(HomeBgSpec.TAGLINE_LINE_R_R)

        // The soft light around the lines.
        lineGlowPaint.shader = LinearGradient(
            leftStart, 0f, leftEnd, 0f,
            intArrayOf(0x00A855F7, 0x55A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(leftStart, cy, leftEnd, cy, lineGlowPaint)
        lineGlowPaint.shader = LinearGradient(
            rightStart, 0f, rightEnd, 0f,
            intArrayOf(0x55A855F7, 0x00A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(rightStart, cy, rightEnd, cy, lineGlowPaint)
        lineGlowPaint.shader = null

        // The lines themselves.
        linePaint.shader = LinearGradient(
            leftStart, 0f, leftEnd, 0f,
            intArrayOf(0x00A855F7, 0xFFA855F7.toInt()), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(leftStart, cy, leftEnd, cy, linePaint)
        linePaint.shader = LinearGradient(
            rightStart, 0f, rightEnd, 0f,
            intArrayOf(0xFFA855F7.toInt(), 0x00A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(rightStart, cy, rightEnd, cy, linePaint)
        linePaint.shader = null
    }

    // ------------------------------------------------------------------
    // The dot of the chosen quality.
    // ------------------------------------------------------------------

    // Additional offsets are separate for each quality and do not move the tap areas.
    private val qualityOffsetX = FloatArray(7)
    private val qualityOffsetY = FloatArray(7)
    fun setQualityOffset(index: Int, xDp: Float, yDp: Float) {
        if (index !in qualityOffsetX.indices) return
        if (qualityOffsetX[index] == xDp && qualityOffsetY[index] == yDp) return
        qualityOffsetX[index] = xDp
        qualityOffsetY[index] = yDp
        invalidate()
    }

    private fun drawChosenRing(canvas: Canvas) {
        val index = selectedIndex
        if (index < 0) return
        val cx = x(HomeBgSpec.ringX(index)) + dp(qualityOffsetX[index])
        val dotOffsetY = when (index) {
            0 -> dp(1f)   // 4K Video: 1dp neeche
            1 -> -dp(1f)  // 1080p HD: 1dp opar
            2 -> -dp(1f)  // 720p HD: 1dp opar
            3 -> dp(1f)   // 480p: 1dp neeche
            4 -> dp(1f)   // 360p: 1dp neeche
            5 -> dp(1f)   // 240p: 1dp neeche
            else -> 0f    // MP3 Audio: unchanged
        }
        val cy = y(HomeBgSpec.ringY(index)) + dotOffsetY + dp(qualityOffsetY[index])
        val dotRadius = HomeBgSpec.RING_DOT_RADIUS * pictureSize()
        val r = dotRadius * dotScale

        // The dot in the middle: it is a glowing ball of light fitting neatly
        // inside the baked ring of the background image, brighter at the upper left.
        dotPaint.alpha = (255 * dotAlpha).toInt().coerceIn(0, 255)
        dotPaint.shader = RadialGradient(
            cx - r * 0.28f, cy - r * 0.32f, r * 1.25f,
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFF0ABFC.toInt(),
                0xFFD946EF.toInt(),
                0xFF7C3AED.toInt()
            ),
            floatArrayOf(0f, 0.35f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, dotPaint)
        dotPaint.shader = null

        // The little white shine highlight on the ball.
        shinePaint.alpha = (230 * dotAlpha).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx - r * 0.28f, cy - r * 0.32f, r * 0.22f, shinePaint)
    }

    // ------------------------------------------------------------------
    // The star and the two short lines at the bottom.
    // ------------------------------------------------------------------

    private fun drawBottomRow(canvas: Canvas) {
        val cx = x(HomeBgSpec.STAR_CENTER_X)
        val cy = y(HomeBgSpec.STAR_CENTER_Y)
        val half = HomeBgSpec.STAR_HEIGHT * pictureSize() * 0.5f * starScale

        // The two short lines, one on each side of the star.
        val leftStart = x(HomeBgSpec.FOOTER_LINE_L_L)
        val leftEnd = x(HomeBgSpec.FOOTER_LINE_L_R)
        val rightStart = x(HomeBgSpec.FOOTER_LINE_R_L)
        val rightEnd = x(HomeBgSpec.FOOTER_LINE_R_R)

        lineGlowPaint.shader = LinearGradient(
            leftStart, 0f, leftEnd, 0f,
            intArrayOf(0x00A855F7, 0x66A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(leftStart, cy, leftEnd, cy, lineGlowPaint)
        lineGlowPaint.shader = LinearGradient(
            rightStart, 0f, rightEnd, 0f,
            intArrayOf(0x66A855F7, 0x00A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(rightStart, cy, rightEnd, cy, lineGlowPaint)
        lineGlowPaint.shader = null

        linePaint.shader = LinearGradient(
            leftStart, 0f, leftEnd, 0f,
            intArrayOf(0x00A855F7, 0xFFA855F7.toInt()), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(leftStart, cy, leftEnd, cy, linePaint)
        linePaint.shader = LinearGradient(
            rightStart, 0f, rightEnd, 0f,
            intArrayOf(0xFFA855F7.toInt(), 0x00A855F7), null, Shader.TileMode.CLAMP
        )
        canvas.drawLine(rightStart, cy, rightEnd, cy, linePaint)
        linePaint.shader = null

        // The star: four points, with a light in the middle.
        val path = android.graphics.Path()
        path.moveTo(cx, cy - half)
        path.lineTo(cx + half * 0.22f, cy - half * 0.22f)
        path.lineTo(cx + half, cy)
        path.lineTo(cx + half * 0.22f, cy + half * 0.22f)
        path.lineTo(cx, cy + half)
        path.lineTo(cx - half * 0.22f, cy + half * 0.22f)
        path.lineTo(cx - half, cy)
        path.lineTo(cx - half * 0.22f, cy - half * 0.22f)
        path.close()

        starGlowPaint.shader = LinearGradient(
            cx - half, cy, cx + half, cy,
            intArrayOf(0xFFE040FB.toInt(), 0xFFA855F7.toInt()), null, Shader.TileMode.CLAMP
        )
        starGlowPaint.maskFilter = android.graphics.BlurMaskFilter(8f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
        canvas.drawPath(path, starGlowPaint)
        starGlowPaint.maskFilter = null

        starPaint.shader = LinearGradient(
            cx - half, cy, cx + half, cy,
            intArrayOf(0xFFE040FB.toInt(), 0xFFA855F7.toInt()), null, Shader.TileMode.CLAMP
        )
        canvas.drawPath(path, starPaint)
        starPaint.shader = null

        shinePaint.alpha = 230
        canvas.drawCircle(cx, cy, half * 0.16f, shinePaint)
        shinePaint.alpha = 255
    }

    // ------------------------------------------------------------------
    // The red frames, for the people who build the screen.
    // ------------------------------------------------------------------

    private fun drawGuides(canvas: Canvas) {
        fun box(l: Float, t: Float, r: Float, b: Float) {
            canvas.drawRect(x(l), y(t), x(r), y(b), guidePaint)
        }
        box(HomeBgSpec.APP_ICON_L, HomeBgSpec.APP_ICON_T, HomeBgSpec.APP_ICON_R, HomeBgSpec.APP_ICON_B)
        box(HomeBgSpec.CROWN_L, HomeBgSpec.CROWN_T, HomeBgSpec.CROWN_R, HomeBgSpec.CROWN_B)
        box(HomeBgSpec.TITLE_L, HomeBgSpec.TITLE_CENTER_Y - HomeBgSpec.TITLE_HEIGHT / 2f,
            HomeBgSpec.TITLE_R, HomeBgSpec.TITLE_CENTER_Y + HomeBgSpec.TITLE_HEIGHT / 2f)
        box(HomeBgSpec.TAGLINE_LINE_L_L, HomeBgSpec.TAGLINE_Y - 0.004f,
            HomeBgSpec.TAGLINE_LINE_L_R, HomeBgSpec.TAGLINE_Y + 0.004f)
        box(HomeBgSpec.TAGLINE_TEXT_L, HomeBgSpec.TAGLINE_Y - 0.006f,
            HomeBgSpec.TAGLINE_TEXT_R, HomeBgSpec.TAGLINE_Y + 0.006f)
        box(HomeBgSpec.TAGLINE_LINE_R_L, HomeBgSpec.TAGLINE_Y - 0.004f,
            HomeBgSpec.TAGLINE_LINE_R_R, HomeBgSpec.TAGLINE_Y + 0.004f)
        box(HomeBgSpec.LINK_L, HomeBgSpec.LINK_T, HomeBgSpec.LINK_R, HomeBgSpec.LINK_B)
        box(HomeBgSpec.LINK_TEXT_L, HomeBgSpec.LINK_TEXT_CENTER_Y - 0.010f,
            HomeBgSpec.LINK_TEXT_R, HomeBgSpec.LINK_TEXT_CENTER_Y + 0.010f)
        box(HomeBgSpec.DOWNLOAD_L, HomeBgSpec.DOWNLOAD_T, HomeBgSpec.DOWNLOAD_R, HomeBgSpec.DOWNLOAD_B)
        box(HomeBgSpec.DOWNLOAD_TEXT_L, HomeBgSpec.DOWNLOAD_CENTER_Y - 0.012f,
            HomeBgSpec.DOWNLOAD_TEXT_R, HomeBgSpec.DOWNLOAD_CENTER_Y + 0.012f)
        box(HomeBgSpec.QUALITY_L, HomeBgSpec.QUALITY_T, HomeBgSpec.QUALITY_R, HomeBgSpec.QUALITY_B)
        box(HomeBgSpec.QUALITY_TAB_L, HomeBgSpec.QUALITY_TAB_T, HomeBgSpec.QUALITY_TAB_R, HomeBgSpec.QUALITY_TAB_B)
        box(HomeBgSpec.QUALITY_TAB_TEXT_L, HomeBgSpec.QUALITY_TAB_TEXT_CENTER_Y - 0.008f,
            HomeBgSpec.QUALITY_TAB_TEXT_R, HomeBgSpec.QUALITY_TAB_TEXT_CENTER_Y + 0.008f)
        box(HomeBgSpec.COOKIES_L, HomeBgSpec.COOKIES_T, HomeBgSpec.COOKIES_R, HomeBgSpec.COOKIES_B)
        box(HomeBgSpec.COOKIES_TEXT_L, HomeBgSpec.COOKIES_LINE1_CENTER_Y - 0.008f,
            HomeBgSpec.COOKIES_TEXT_R, HomeBgSpec.COOKIES_LINE2_CENTER_Y + 0.008f)
        box(HomeBgSpec.DATE_TEXT_L, HomeBgSpec.COOKIES_LINE1_CENTER_Y - 0.008f,
            HomeBgSpec.DATE_TEXT_R, HomeBgSpec.COOKIES_LINE2_CENTER_Y + 0.008f)
        box(HomeBgSpec.UPDATE_L, HomeBgSpec.UPDATE_T, HomeBgSpec.UPDATE_R, HomeBgSpec.UPDATE_B)
        box(HomeBgSpec.UPDATE_TEXT_L, HomeBgSpec.UPDATE_TEXT_CENTER_Y - 0.006f,
            HomeBgSpec.UPDATE_TEXT_R, HomeBgSpec.UPDATE_TEXT_CENTER_Y + 0.006f)
        box(HomeBgSpec.PILL_1_L, HomeBgSpec.PILL_T, HomeBgSpec.PILL_1_R, HomeBgSpec.PILL_B)
        box(HomeBgSpec.PILL_2_L, HomeBgSpec.PILL_T, HomeBgSpec.PILL_2_R, HomeBgSpec.PILL_B)
        box(HomeBgSpec.PILL_3_L, HomeBgSpec.PILL_T, HomeBgSpec.PILL_3_R, HomeBgSpec.PILL_B)
        box(HomeBgSpec.FOOTER_TEXT_L, HomeBgSpec.FOOTER_TEXT_CENTER_Y - 0.008f,
            HomeBgSpec.FOOTER_TEXT_R, HomeBgSpec.FOOTER_TEXT_CENTER_Y + 0.008f)
        for (i in 0 until HomeBgSpec.RING_QUALITIES.size) {
            val r = HomeBgSpec.RING_RADIUS * pictureSize()
            canvas.drawCircle(
                x(HomeBgSpec.ringX(i)), y(HomeBgSpec.ringY(i)), r, guidePaint
            )
        }
    }
}

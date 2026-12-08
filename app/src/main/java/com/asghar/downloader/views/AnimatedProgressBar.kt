package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Download progress line that uses the same colours and the same animation style as the
 * "ASGHAR DOWNLOADER" title (sky-blue -> violet -> pink flowing gradient, soft pink glow and a
 * fast white/yellow light streak).
 *
 * The fill follows the real progress smoothly: the shown value glides toward the latest real value
 * every frame (time based), never jumps and never moves backwards while downloading.
 */
class AnimatedProgressBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var displayed = 0f          // value currently drawn (0..100)
    private var target = 0f             // latest real value (0..100)
    private var indeterminate = false
    private var lastFrameNs = 0L

    private var phaseSlow = 0f          // flowing gradient (3 s loop, same as the title)
    private var phaseFast = 0f          // light streak (1.2 s loop, same as the title)
    private var boltAlpha = 0f
    private var animator: ValueAnimator? = null
    private var animatedOn = true       // false = static drawing (paused / failed / finished rows)

    private val goldLight = 0xFFFFE57F.toInt()
    private val goldMain = 0xFFFFD700.toInt()
    private val goldDeep = 0xFFF59E0B.toInt()
    private val goldGlow = 0xFFFFC107.toInt()

    init {
        isFocusable = false
        bgPaint.color = Color.TRANSPARENT
    }

    /** [value] 0..100. Values only move forward unless [allowBackward] is true (e.g. a new download). */
    fun setProgress(value: Int, animate: Boolean = true) = setProgress(value.toFloat(), animate)

    fun setProgress(value: Float, animate: Boolean = true, allowBackward: Boolean = false) {
        val next = value.coerceIn(0f, 100f)
        target = if (allowBackward || next >= target || !animate) next else target
        indeterminate = false
        if (!animate) {
            displayed = target
            invalidate()
        }
        ensureRunning()
    }

    /** Shows a moving light segment while the download is still starting (no bytes yet). */
    fun setIndeterminate(on: Boolean) {
        if (indeterminate == on) return
        indeterminate = on
        if (on) { target = 0f; displayed = 0f }
        ensureRunning()
        invalidate()
    }

    /** Starts/stops the flowing animation. Only downloading rows need it; others are drawn still. */
    fun setAnimated(on: Boolean) {
        animatedOn = on
        if (on) ensureRunning() else { animator?.cancel(); animator = null; invalidate() }
    }

    /** Forget the previous download's value (the list reuses row views for different downloads). */
    fun reset() {
        target = 0f; displayed = 0f; indeterminate = false
        invalidate()
    }

    private fun ensureRunning() {
        if (!animatedOn || animator?.isRunning == true || !isAttachedToWindow) return
        lastFrameNs = 0L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = System.nanoTime()
                val dt = if (lastFrameNs == 0L) 16f else ((now - lastFrameNs) / 1_000_000f).coerceIn(1f, 100f)
                lastFrameNs = now
                phaseSlow = it.animatedValue as Float
                phaseFast = (phaseFast + dt / 1200f) % 1f
                val v = (phaseFast + 0f)
                boltAlpha = if (v < 0.15f) v / 0.15f else if (v < 0.35f) 1f else 1f - ((v - 0.35f) / 0.65f)
                // Time-based glide toward the real value: smooth, no jumping.
                val gap = target - displayed
                if (kotlin.math.abs(gap) < 0.05f) displayed = target
                else displayed += gap * (1f - Math.exp((-dt / 320f).toDouble()).toFloat())
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureRunning()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Inset vertically and horizontally so the bar flows purely inside the silver groove.
        val insetY = (h * 0.22f).coerceAtLeast(3f)
        val insetX = 6f
        val innerH = h - 2 * insetY
        val radius = innerH / 2f

        if (bgPaint.color != Color.TRANSPARENT) {
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, bgPaint)
        }

        // Filled area: real progress, or a travelling segment while starting.
        val left: Float
        val right: Float
        val usableW = (w - 2 * insetX).coerceAtLeast(innerH)
        if (indeterminate) {
            val segment = usableW * 0.32f
            val pos = phaseSlow * (usableW + segment) - segment
            left = (insetX + pos).coerceIn(insetX, insetX + usableW)
            right = (insetX + pos + segment).coerceIn(insetX, insetX + usableW)
            if (right <= left) return
        } else {
            if (displayed <= 0.05f) return
            left = insetX
            right = (insetX + usableW * (displayed / 100f)).coerceAtLeast(left + innerH).coerceAtMost(insetX + usableW)
        }
        val fillWidth = right - left
        rect.set(left, insetY, right, h - insetY)

        // Flowing rich golden-yellow gradient (pure gold aesthetic).
        val gw = fillWidth.coerceAtLeast(1f) * 0.9f + 1f
        val off = phaseSlow * (fillWidth + gw) - gw
        fillPaint.shader = LinearGradient(
            left + off, 0f, left + off + gw, 0f,
            intArrayOf(goldLight, goldMain, goldDeep, goldMain, goldLight),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            Shader.TileMode.MIRROR
        )
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        fillPaint.shader = null

        // Soft golden glow.
        glowPaint.color = goldGlow
        glowPaint.alpha = (75f * (0.4f + 0.6f * kotlin.math.abs(kotlin.math.sin(phaseSlow * 6.28f)))).toInt()
        canvas.drawRoundRect(rect, radius, radius, glowPaint)

        // Fast liquid white water-shine streak across the golden bar.
        val sw = fillWidth * 0.45f + 1f
        val so = phaseFast * (fillWidth + sw) - sw
        boltPaint.shader = LinearGradient(
            left + so, 0f, left + so + sw, 0f,
            intArrayOf(Color.TRANSPARENT, 0x40FFFFFF.toInt(), Color.WHITE, 0x40FFFFFF.toInt(), Color.TRANSPARENT),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        boltPaint.alpha = (230f * boltAlpha).toInt()
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawRoundRect(rect, radius, radius, boltPaint)
        canvas.restore()
        boltPaint.shader = null
    }
}

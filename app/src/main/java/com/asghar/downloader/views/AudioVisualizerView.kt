package com.asghar.downloader.views

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated music visualizer shown instead of a black screen when an audio file plays.
 * A ring of glowing bars (sky-blue -> violet -> pink, same colours as the app title) dances
 * around a pulsing disc. It reacts to play / pause: bars fall quietly when paused.
 */
class AudioVisualizerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val barCount = 48
    private val levels = FloatArray(barCount)
    private val phases = FloatArray(barCount) { it * 0.61f }
    private val speeds = FloatArray(barCount) { 1.4f + (it % 9) * 0.33f }
    private val colors = IntArray(barCount)

    companion object {
        /** The dark background of the audio screen (same tone as before). */
        const val BACKGROUND_COLOR = 0xFF0B0B14.toInt()
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var playing = false
    private var energy = 0.1f
    private var time = 0f
    private var lastNs = 0L
    private var animator: ValueAnimator? = null

    init {
        val eval = ArgbEvaluator()
        val skyBlue = 0xFF38BDF8.toInt()
        val violet = 0xFF8B5CF6.toInt()
        val pink = 0xFFEC4899.toInt()
        for (i in 0 until barCount) {
            val f = i / barCount.toFloat()
            colors[i] = if (f < 0.5f) eval.evaluate(f * 2f, skyBlue, violet) as Int
            else eval.evaluate((f - 0.5f) * 2f, violet, pink) as Int
        }
    }

    fun setPlaying(value: Boolean) {
        playing = value
        if (value) ensureRunning()
    }

    private fun ensureRunning() {
        if (animator?.isRunning == true || !isAttachedToWindow) return
        lastNs = 0L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = System.nanoTime()
                val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
                lastNs = now
                time += dt
                val targetEnergy = if (playing) 1f else 0.06f
                energy += (targetEnergy - energy) * (1f - Math.exp((-dt / 0.35f).toDouble()).toFloat())
                for (i in 0 until barCount) {
                    val wave = abs(sin(time * speeds[i] + phases[i]))
                    val swell = 0.6f + 0.4f * sin(time * 0.9f + i * 0.35f)
                    val target = energy * (0.18f + 0.82f * wave * swell)
                    levels[i] += (target - levels[i]) * 0.28f
                }
                invalidate()
                // Pause finished falling: stop spending battery.
                if (!playing && energy < 0.065f) { cancel(); animator = null }
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (playing) ensureRunning()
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
        val cx = w / 2f
        val cy = h * 0.42f
        val base = min(w, h)
        val discR = base * 0.17f
        val maxBar = base * 0.20f

        // The dark background belongs to the VISUALIZER and not to the panel
        // that holds it.
        //
        // The player shows its video in a SurfaceView, and a SurfaceView is
        // rendered in its own hardware layer that sits above the normal view
        // hierarchy. A dark background on the panel therefore showed up as an
        // empty box under the video. Drawing the background here - inside the
        // visualizer, which is only visible in audio mode - keeps the video
        // screen completely clean.
        canvas.drawColor(BACKGROUND_COLOR)

        // Soft pulsing background glow.
        val glowR = base * (0.45f + 0.08f * energy * (0.5f + 0.5f * sin(time * 2.2f)))
        glowPaint.shader = RadialGradient(
            cx, cy, glowR,
            intArrayOf(0x66EC4899, 0x336D28D9, 0x00000000),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowR, glowPaint)
        glowPaint.shader = null

        // Bars around the disc.
        barPaint.strokeWidth = base * 0.012f
        for (i in 0 until barCount) {
            val angle = (i / barCount.toFloat()) * 2f * PI.toFloat() - PI.toFloat() / 2f
            val len = base * 0.012f + maxBar * levels[i]
            val r0 = discR + base * 0.035f
            val r1 = r0 + len
            barPaint.color = colors[i]
            canvas.drawLine(
                cx + cos(angle) * r0, cy + sin(angle) * r0,
                cx + cos(angle) * r1, cy + sin(angle) * r1, barPaint
            )
        }

        // Centre disc with a gentle beat.
        val beat = 1f + 0.05f * energy * (0.5f + 0.5f * sin(time * 5f))
        discPaint.shader = RadialGradient(
            cx, cy, discR * beat,
            intArrayOf(0xFF1E1B4B.toInt(), 0xFF6D28D9.toInt(), 0xFFEC4899.toInt()),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, discR * beat, discPaint)
        discPaint.shader = null
        ringPaint.strokeWidth = base * 0.006f
        ringPaint.color = 0xAAFFFFFF.toInt()
        canvas.drawCircle(cx, cy, discR * beat * 0.5f, ringPaint)
        ringPaint.color = 0x55FFFFFF
        canvas.drawCircle(cx, cy, discR * beat * 0.78f, ringPaint)
    }
}

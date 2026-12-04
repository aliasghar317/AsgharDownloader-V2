package com.asghar.downloader.views

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.withSave
import com.asghar.downloader.R

/** Compact, vector-only welcome dialog matching the neon premium home screen. */
class WelcomeDialog(
    private val context: Context,
    private val onGetStarted: () -> Unit
) {
    companion object {
        /** Change to false to show the welcome dialog only on its first acceptance. */
        const val SHOW_EVERY_LAUNCH = true
        private const val PREFS = "welcome_dialog"
        private const val SEEN = "seen"
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float) = (value * density + 0.5f).toInt()

    fun show() {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!SHOW_EVERY_LAUNCH && preferences.getBoolean(SEEN, false)) return

        val dialog = Dialog(context)
        val root = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val card = WelcomeCardSurface(context).apply {
            alpha = 0.78f
        }
        root.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            leftMargin = dp(7f)
            rightMargin = dp(7f)
            topMargin = dp(22f)
            bottomMargin = dp(2f)
        })

        val artwork = WelcomeLogoArtwork(context)
        root.addView(artwork, FrameLayout.LayoutParams(dp(152f), dp(70f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val floatArtwork = ObjectAnimator.ofFloat(artwork, "translationY", -dp(2f).toFloat(), dp(2f).toFloat()).apply {
            duration = 2000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
        }

        val title = BrandTitleView(context)
        root.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(27f), Gravity.TOP).apply {
            leftMargin = dp(14f)
            rightMargin = dp(14f)
            topMargin = dp(67f)
        })

        root.addView(WelcomeDivider(context), FrameLayout.LayoutParams(dp(220f), dp(16f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(96f)
        })

        val info = makeInfoPanel(context)
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f), Gravity.TOP).apply {
            leftMargin = dp(17f)
            rightMargin = dp(17f)
            topMargin = dp(114f)
        })

        val startButton = WelcomeStartButton(context)
        buildButtonContents(context, startButton)
        root.addView(startButton, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(39f), Gravity.TOP).apply {
            leftMargin = dp(26f)
            rightMargin = dp(26f)
            topMargin = dp(171f)
        })

        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        // Outside taps dismiss the dialog, but keep the original Back-key lock.
        dialog.setOnKeyListener { _, keyCode, _ -> keyCode == KeyEvent.KEYCODE_BACK }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.60f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.86f).toInt(), dp(212f))
        }

        // Keep the home screen crisp behind the scrim; the dark dim is enough
        // for readable dialog text without blurring the controls underneath.
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val finishWelcome = {
            if (finished.compareAndSet(false, true)) {
                if (!SHOW_EVERY_LAUNCH) preferences.edit().putBoolean(SEEN, true).apply()
                onGetStarted()
            }
        }
        dialog.setOnShowListener { floatArtwork.start() }
        dialog.setOnDismissListener { floatArtwork.cancel() }
        dialog.setOnCancelListener { finishWelcome() }
        startButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
            }
            false
        }
        startButton.setOnClickListener {
            root.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(170L).withEndAction {
                if (dialog.isShowing) dialog.dismiss()
                finishWelcome()
            }.start()
        }

        dialog.show()
        dialog.window?.setLayout((context.resources.displayMetrics.widthPixels * 0.86f).toInt(), dp(212f))
        root.alpha = 0.12f
        root.translationX = context.resources.displayMetrics.widthPixels * 0.90f
        root.animate().alpha(1f).translationX(0f).setDuration(420L)
            .setInterpolator(DecelerateInterpolator(1.35f)).start()
    }

    private fun makeInfoPanel(context: Context): View {
        val panel = WelcomeInfoSurface(context)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        }
        row.addView(WelcomeClapperArtwork(context), LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7f), 0, 0, 0)
        }
        val welcome = PremiumWelcomeLineView(context)
        val body = AppCompatTextView(context).apply {
            text = bodySpanned()
            maxLines = 2
            includeFontPadding = false
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            typeface = BrandTypefaces.bold(context)
            gravity = Gravity.CENTER_VERTICAL
            setLineSpacing(0f, 0.96f)
            setShadowLayer(dp(1f).toFloat(), 0f, 1f, 0x44000000.toInt())
        }
        words.addView(welcome, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18f)))
        words.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26f)))
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        panel.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return panel
    }

    private fun buildButtonContents(context: Context, button: WelcomeStartButton) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), 0, dp(12f), 0)
            isClickable = false
        }
        row.addView(WelcomeRocketArtwork(context), LinearLayout.LayoutParams(dp(28f), dp(28f)))
        val divider = View(context).apply { setBackgroundColor(0xBFFFFFFF.toInt()) }
        row.addView(divider, LinearLayout.LayoutParams(dp(1f), dp(25f)).apply {
            leftMargin = dp(10f)
            rightMargin = dp(10f)
        })
        val label = TextView(context).apply {
            text = "Get Started"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create(BrandTypefaces.bold(context), Typeface.BOLD_ITALIC)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setShadowLayer(dp(2f).toFloat(), 0f, 0f, 0x88FFFFFF.toInt())
            isClickable = false
        }
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val chevrons = TextView(context).apply {
            text = "»"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 27f)
            typeface = BrandTypefaces.bold(context)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = false
        }
        row.addView(chevrons, LinearLayout.LayoutParams(dp(25f), ViewGroup.LayoutParams.MATCH_PARENT))
        button.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        button.isClickable = true
        button.isFocusable = true
    }

    private fun bodySpanned(): CharSequence {
        val value = "Paste a video link, choose quality, and tap Download."
        return SpannableString(value).apply {
            fun color(word: String, tint: Int) {
                val start = value.indexOf(word)
                if (start >= 0) setSpan(ForegroundColorSpan(tint), start, start + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            setSpan(ForegroundColorSpan(0xFFF7F7FF.toInt()), 0, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            color("video link", 0xFFFFD600.toInt())
            color("quality", 0xFF22D3EE.toInt())
            color("Download", 0xFF39E635.toInt())
        }
    }
}

/** Crisp segmented gradient text with a sharp moving glass reflection; no drop shadow. */
private class PremiumWelcomeLineView(context: Context) : View(context) {
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val prefix = "Welcome to "
    private val brand = "AsgharDownloader"
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(BrandTypefaces.bold(context), Typeface.BOLD_ITALIC)
        textAlign = Paint.Align.LEFT
        color = 0xFFF8FAFF.toInt()
    }
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = basePaint.typeface
        textAlign = Paint.Align.LEFT
    }
    private var sweep = 0f
    private var prefixWidth = 0f
    private var brandWidth = 0f
    private var textSizePx = 13f * scaledDensity
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2600L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { sweep = it.animatedValue as Float; postInvalidateOnAnimation() }
    }

    init {
        contentDescription = "$prefix$brand"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        textSizePx = 13f * scaledDensity
        basePaint.textSize = textSizePx
        var total = basePaint.measureText(prefix) + basePaint.measureText(brand)
        val minSize = 10f * scaledDensity
        while (total > available && textSizePx > minSize) {
            textSizePx -= 0.5f * scaledDensity
            basePaint.textSize = textSizePx
            total = basePaint.measureText(prefix) + basePaint.measureText(brand)
        }
        prefixWidth = basePaint.measureText(prefix)
        brandWidth = basePaint.measureText(brand)
        shinePaint.textSize = textSizePx
        val fm = basePaint.fontMetrics
        val desiredHeight = (fm.bottom - fm.top + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(width, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val fm = basePaint.fontMetrics
        val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
        val start = paddingLeft.toFloat()
        val brandStart = start + prefixWidth
        basePaint.shader = null
        basePaint.color = 0xFFF8FAFF.toInt()
        canvas.drawText(prefix, start, baseline, basePaint)
        basePaint.shader = LinearGradient(
            brandStart, baseline - textSizePx, brandStart + brandWidth, baseline,
            intArrayOf(0xFFFF35D3.toInt(), 0xFFA02BFF.toInt(), 0xFF35E8FF.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawText(brand, brandStart, baseline, basePaint)
        basePaint.shader = null

        // A narrow white reflection passes over the actual letter shapes, not the panel.
        val totalWidth = prefixWidth + brandWidth
        val band = (totalWidth * 0.22f).coerceAtLeast(1f)
        val shineX = start - band + sweep * (totalWidth + band)
        shinePaint.shader = LinearGradient(
            shineX, 0f, shineX + band, 0f,
            intArrayOf(0x00FFFFFF.toInt(), 0xAFFFFFFF.toInt(), 0x00FFFFFF.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawText(prefix, start, baseline, shinePaint)
        canvas.drawText(brand, brandStart, baseline, shinePaint)
        shinePaint.shader = null
    }
}

/** Draws the dark glass card, neon perimeter, catchlights and lower swooshes. */
private class WelcomeCardSurface(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glowPhase = 0f
    private val pulse = ValueAnimator.ofFloat(0.70f, 1f).apply {
        duration = 2000L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        addUpdateListener { glowPhase = it.animatedValue as Float; invalidate() }
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (!pulse.isStarted) pulse.start() }
    override fun onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 8f * d
        rect.set(inset, inset, width - inset, height - inset)
        path.reset()
        path.addRoundRect(rect, 28f * d, 28f * d, Path.Direction.CW)
        canvas.withSave {
            clipPath(path)
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom,
                intArrayOf(0xFF0A0A2A.toInt(), 0xFF12123F.toInt(), 0xFF1A0F5C.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawPath(path, paint)
            paint.shader = RadialGradient(rect.left + 18f * d, rect.bottom - 10f * d, 110f * d,
                intArrayOf(0x397E22CE.toInt(), 0x007E22CE.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
            paint.shader = RadialGradient(rect.right - 12f * d, rect.bottom - 10f * d, 115f * d,
                intArrayOf(0x333B82F6.toInt(), 0x003B82F6.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
            paint.shader = null

            // Fine glass catchlights on both upper inner corners.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * d
            paint.color = 0x4DFFFFFF.toInt()
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(rect.left + 3f * d, rect.top + 3f * d, rect.left + 58f * d, rect.top + 37f * d, 190f, 78f, false, paint)
            canvas.drawArc(rect.right - 58f * d, rect.top + 3f * d, rect.right - 3f * d, rect.top + 37f * d, 270f, 78f, false, paint)

            // Faint, mirrored waves at the lower corners.
            paint.strokeWidth = 1.2f * d
            paint.color = 0x668B5CF6.toInt()
            val wave = Path().apply { moveTo(rect.left + 2f * d, rect.bottom - 24f * d); cubicTo(rect.left + 32f * d, rect.bottom - 11f * d, rect.left + 55f * d, rect.bottom - 11f * d, rect.left + 83f * d, rect.bottom - 20f * d) }
            canvas.drawPath(wave, paint)
            paint.color = 0x663B82F6.toInt()
            val waveRight = Path().apply { moveTo(rect.right - 83f * d, rect.bottom - 20f * d); cubicTo(rect.right - 55f * d, rect.bottom - 11f * d, rect.right - 32f * d, rect.bottom - 11f * d, rect.right - 2f * d, rect.bottom - 24f * d) }
            canvas.drawPath(waveRight, paint)
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * d
        paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(0xFFD946EF.toInt(), 0xFFA855F7.toInt(), 0xFF3B82F6.toInt(), 0xFF22D3EE.toInt()), null, Shader.TileMode.CLAMP)
        paint.alpha = (178 + 77 * glowPhase).toInt().coerceIn(0, 255)
        paint.setShadowLayer(15f * d, -2f * d, 1f * d, 0xA5D946EF.toInt())
        canvas.drawPath(path, paint)
        paint.clearShadowLayer()
        paint.shader = null
        // A separate cyan-blue outer aura on the right side balances the purple glow.
        val blueEdge = Path().apply {
            moveTo(rect.right - 2f * d, rect.top + 34f * d)
            cubicTo(rect.right + 2f * d, rect.top + 62f * d, rect.right + 2f * d, rect.bottom - 56f * d, rect.right - 2f * d, rect.bottom - 24f * d)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = 0xAA22D3EE.toInt()
        paint.setShadowLayer(17f * d, 2f * d, 0f, 0xAA168BFF.toInt())
        canvas.drawPath(blueEdge, paint)
        paint.clearShadowLayer()
        paint.alpha = 255
    }
}

private class WelcomeInfoSurface(context: Context) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    init { setWillNotDraw(false); setLayerType(LAYER_TYPE_SOFTWARE, null) }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        r.set(1.5f * d, 1.5f * d, width - 1.5f * d, height - 1.5f * d)
        p.style = Paint.Style.FILL
        p.color = 0xD90B0B2B.toInt()
        canvas.drawRoundRect(r, 18f * d, 18f * d, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.3f * d
        p.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xFFA855F7.toInt(), 0xFF3B82F6.toInt()), null, Shader.TileMode.CLAMP)
        p.setShadowLayer(3f * d, 0f, 0f, 0x664B7BFF.toInt())
        canvas.drawRoundRect(r, 18f * d, 18f * d, p)
        p.clearShadowLayer(); p.shader = null
    }
}

/** Sunburst, glass app tile, orbit, download glyph and a five-point gold crown. */
private class WelcomeLogoArtwork(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tile = RectF()
    private val crown = Path()
    private val orbit = RectF()
    init { setLayerType(LAYER_TYPE_SOFTWARE, null); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = 43f * d
        // Fine alternating magenta and blue sun rays behind the badge.
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        val rayEnd = arrayOf(-72f to -12f, -60f to -36f, -76f to 9f, -66f to 36f, -46f to -55f,
            72f to -12f, 60f to -36f, 76f to 9f, 66f to 36f, 46f to -55f)
        rayEnd.forEachIndexed { index, pair ->
            val color = if (pair.first < 0) 0xB8C026D3.toInt() else 0xB83B82F6.toInt()
            p.color = color; p.strokeWidth = if (index % 3 == 0) 1.5f * d else 0.8f * d
            p.setShadowLayer(5f * d, 0f, 0f, color)
            canvas.drawLine(cx, cy, cx + pair.first * d, cy + pair.second * d, p)
            p.clearShadowLayer()
        }

        // Planet ring sits behind the tile; its gradient travels magenta to cyan.
        orbit.set(cx - 49f * d, cy - 18f * d, cx + 49f * d, cy + 19f * d)
        canvas.withSave {
            rotate(-17f, cx, cy)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.2f * d
            p.shader = LinearGradient(orbit.left, orbit.top, orbit.right, orbit.bottom,
                intArrayOf(0xFFE040FB.toInt(), 0xFF9B4DFF.toInt(), 0xFF22D3EE.toInt()), null, Shader.TileMode.CLAMP)
            p.setShadowLayer(6f * d, 0f, 0f, 0xB3BA3FFF.toInt())
            canvas.drawOval(orbit, p)
            p.clearShadowLayer(); p.shader = null
        }

        val size = 46f * d
        tile.set(cx - size / 2f, 18f * d, cx + size / 2f, 18f * d + size)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(tile.left, tile.top, tile.right, tile.bottom,
            intArrayOf(0xFFC026D3.toInt(), 0xFF7C3AED.toInt(), 0xFF3B82F6.toInt()), null, Shader.TileMode.CLAMP)
        p.setShadowLayer(7f * d, 0f, 2f * d, 0xAA8B3DFF.toInt())
        canvas.drawRoundRect(tile, 15f * d, 15f * d, p)
        p.clearShadowLayer(); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * d; p.color = 0xCFFFFFFF.toInt()
        canvas.drawRoundRect(tile, 15f * d, 15f * d, p)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, tile.top, 0f, tile.centerY(), intArrayOf(0x59FFFFFF.toInt(), 0x00FFFFFF.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(tile.left + 2f * d, tile.top + 2f * d, tile.right - 2f * d, tile.centerY(), 13f * d, 13f * d, p)
        p.shader = null

        // White download arrow and its tray.
        val arrow = Path().apply {
            moveTo(cx - 4f * d, tile.top + 11f * d); lineTo(cx + 4f * d, tile.top + 11f)
            lineTo(cx + 4f * d, tile.top + 26f * d); lineTo(cx + 11f * d, tile.top + 26f * d)
            lineTo(cx, tile.top + 39f * d); lineTo(cx - 11f * d, tile.top + 26f * d)
            lineTo(cx - 4f * d, tile.top + 26f * d); close()
        }
        p.color = Color.WHITE; p.style = Paint.Style.FILL
        p.setShadowLayer(3f * d, 0f, 0f, 0xDFFFFFFF.toInt()); canvas.drawPath(arrow, p); p.clearShadowLayer()
        canvas.drawRoundRect(cx - 12f * d, tile.bottom - 8f * d, cx + 12f * d, tile.bottom - 5f * d, 2f * d, 2f * d, p)

        // Foreground part of the orbital loop passes over the tile's lower edge.
        canvas.withSave {
            rotate(-17f, cx, cy)
            p.style = Paint.Style.STROKE; p.strokeWidth = 4.2f * d
            p.shader = LinearGradient(orbit.left, orbit.top, orbit.right, orbit.bottom,
                intArrayOf(0xFFE040FB.toInt(), 0xFF9B4DFF.toInt(), 0xFF22D3EE.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawArc(orbit, 28f, 112f, false, p)
            p.shader = null
        }

        // Five-point polished crown placed over the top edge of the tile.
        val crownWidth = 48f * d
        val crownHeight = 27f * d
        val left = cx - crownWidth / 2f
        val top = 0.5f * d
        crown.reset()
        crown.moveTo(left + 2f * d, top + 7f * d)
        crown.lineTo(left + 10f * d, top + 17f * d)
        crown.lineTo(left + 13f * d, top + 5f * d)
        crown.lineTo(left + 20f * d, top + 14f * d)
        crown.lineTo(left + 24f * d, top + 1f * d)
        crown.lineTo(left + 28f * d, top + 14f * d)
        crown.lineTo(left + 35f * d, top + 5f * d)
        crown.lineTo(left + 38f * d, top + 17f * d)
        crown.lineTo(left + 46f * d, top + 7f * d)
        crown.lineTo(left + 42f * d, top + 26f * d)
        crown.quadTo(cx, top + 30f * d, left + 6f * d, top + 26f * d)
        crown.close()
        p.style = Paint.Style.FILL; p.setShadowLayer(6f * d, 0f, 0f, 0xDDFFB300.toInt())
        p.shader = LinearGradient(0f, top, 0f, top + crownHeight,
            intArrayOf(0xFFFFF3A6.toInt(), 0xFFFFD54F.toInt(), 0xFFFFA000.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawPath(crown, p); p.clearShadowLayer(); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = 0xFFFFF1A8.toInt(); canvas.drawPath(crown, p)
        // Crisp glass-like specular sweep on the gold face (no muddy blur).
        val crownGloss = Path().apply {
            moveTo(left + 8f * d, top + 11f * d)
            cubicTo(left + 15f * d, top + 6f * d, left + 25f * d, top + 6f * d, left + 34f * d, top + 10f * d)
            lineTo(left + 29f * d, top + 11f * d)
            cubicTo(left + 22f * d, top + 8f * d, left + 15f * d, top + 9f * d, left + 10f * d, top + 13f * d)
            close()
        }
        canvas.withSave {
            clipPath(crown)
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(left, top + 6f * d, left + crownWidth, top + 17f * d,
                intArrayOf(0xAFFFFFFF.toInt(), 0x44FFFFFF, 0x00FFFFFF.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawPath(crownGloss, p)
            p.shader = null
        }
        p.style = Paint.Style.FILL
        // Glossy lower band, three gold tip beads and colored jewels.
        p.shader = LinearGradient(0f, top + 22f * d, 0f, top + 28f * d, intArrayOf(0xFFFFE88C.toInt(), 0xFFFFA000.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(left + 8f * d, top + 21f * d, left + 40f * d, top + 27f * d, 2f * d, 2f * d, p); p.shader = null
        p.color = 0xFFFFF3C4.toInt()
        listOf(left + 2f to top + 7f, left + 13f to top + 5f, left + 24f to top + 1f, left + 35f to top + 5f, left + 46f to top + 7f).forEach { (x, y) -> canvas.drawCircle(x * d, y * d, 2.1f * d, p) }
        p.color = 0xFF9333EA.toInt(); canvas.drawCircle(cx, top + 18f * d, 2.5f * d, p)
        p.color = 0xFF22D3EE.toInt(); canvas.drawCircle(cx - 12f * d, top + 20f * d, 1.5f * d, p); canvas.drawCircle(cx + 12f * d, top + 20f * d, 1.5f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.1f * d; p.strokeCap = Paint.Cap.ROUND; p.color = 0xBFFFFFFF.toInt()
        canvas.drawLine(left + 8f * d, top + 10f * d, left + 13f * d, top + 15f * d, p)
    }
}

private class WelcomeDivider(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val star = Path()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height / 2f
        val cx = width / 2f
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f * d; paint.strokeCap = Paint.Cap.ROUND
        paint.shader = LinearGradient(0f, cy, cx - 13f * d, cy, intArrayOf(0x00D946EF.toInt(), 0xFFD946EF.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawLine(0f, cy, cx - 15f * d, cy, paint)
        paint.shader = LinearGradient(cx + 15f * d, cy, width.toFloat(), cy, intArrayOf(0xFF3B82F6.toInt(), 0x0022D3EE.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawLine(cx + 15f * d, cy, width.toFloat(), cy, paint)
        paint.shader = null
        star.reset()
        for (i in 0 until 10) {
            val angle = Math.toRadians(-90.0 + i * 36.0)
            val radius = if (i % 2 == 0) 8f * d else 3.8f * d
            val x = cx + kotlin.math.cos(angle).toFloat() * radius
            val y = cy + kotlin.math.sin(angle).toFloat() * radius
            if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
        }
        star.close()
        paint.style = Paint.Style.FILL; paint.setShadowLayer(4f * d, 0f, 0f, 0xDDFFC12E.toInt())
        paint.shader = LinearGradient(cx - 7f * d, cy - 8f * d, cx + 7f * d, cy + 8f * d,
            intArrayOf(0xFFFFF3A6.toInt(), 0xFFFFB300.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawPath(star, paint); paint.clearShadowLayer(); paint.shader = null
    }
}

private class WelcomeClapperArtwork(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val board = Path()
    private val ring = RectF()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        ring.set(1f * d, 2f * d, width - 1f * d, height - 2f * d)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f * d
        paint.shader = LinearGradient(ring.left, ring.top, ring.right, ring.bottom,
            intArrayOf(0xFFE040FB.toInt(), 0xFF8B5CF6.toInt(), 0xFF22D3EE.toInt()), null, Shader.TileMode.CLAMP)
        paint.setShadowLayer(5f * d, 0f, 0f, 0xAA9A3CFF.toInt())
        canvas.drawOval(ring, paint); paint.clearShadowLayer(); paint.shader = null
        canvas.withSave {
            rotate(-13f, cx, cy)
            val left = 7f * d; val top = 6f * d; val w = 29f * d; val h = 31f * d
            paint.style = Paint.Style.FILL; paint.color = 0xFF17153E.toInt(); paint.setShadowLayer(3f * d, 0f, 1f * d, 0xBB9B32FF.toInt())
            canvas.drawRoundRect(left, top + 7f * d, left + w, top + h, 4f * d, 4f * d, paint); paint.clearShadowLayer()
            // Slate bar with alternating white and violet diagonal slashes.
            board.reset(); board.moveTo(left, top + 5f * d); board.lineTo(left + w, top); board.lineTo(left + w - 2f * d, top + 8f * d); board.lineTo(left + 2f * d, top + 13f * d); board.close()
            paint.color = 0xFF8B5CF6.toInt(); canvas.drawPath(board, paint)
            for (i in 0..3) {
                val x = left + (i * 8f + 2f) * d
                paint.color = if (i % 2 == 0) Color.WHITE else 0xFFC4B5FD.toInt()
                canvas.drawRect(x, top + (7f - i * 0.7f) * d, x + 4f * d, top + (10f - i * 0.7f) * d, paint)
            }
            // A hard glossy streak on the clapper edge makes the small icon read as glass.
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f * d; paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0xBFFFFFFF.toInt()
            canvas.drawLine(left + 4f * d, top + 11f * d, left + 22f * d, top + 7f * d, paint)
            paint.style = Paint.Style.FILL
            val play = Path().apply { moveTo(left + 11f * d, top + 17f * d); lineTo(left + 11f * d, top + 29f * d); lineTo(left + 22f * d, top + 23f * d); close() }
            paint.color = Color.WHITE; canvas.drawPath(play, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f * d; paint.color = 0xFF22D3EE.toInt(); canvas.drawRoundRect(left, top + 7f * d, left + w, top + h, 4f * d, 4f * d, paint)
        }
    }
}

private class WelcomeRocketArtwork(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        canvas.withSave {
            rotate(45f, cx, cy)
            path.reset()
            path.moveTo(cx, cy - 12f * d)
            path.cubicTo(cx + 8f * d, cy - 8f * d, cx + 9f * d, cy + 2f * d, cx, cy + 8f * d)
            path.cubicTo(cx - 9f * d, cy + 2f * d, cx - 8f * d, cy - 8f * d, cx, cy - 12f * d)
            path.close()
            p.style = Paint.Style.FILL; p.color = Color.WHITE; canvas.drawPath(path, p)
            p.color = 0xFFB8D7FF.toInt(); canvas.drawCircle(cx, cy - 3f * d, 2.3f * d, p)
            val fins = Path().apply { moveTo(cx - 5f * d, cy + 2f * d); lineTo(cx - 11f * d, cy + 8f * d); lineTo(cx - 4f * d, cy + 7f * d); close(); moveTo(cx + 5f * d, cy + 2f * d); lineTo(cx + 11f * d, cy + 8f * d); lineTo(cx + 4f * d, cy + 7f * d); close() }
            p.color = 0xFFE8F1FF.toInt(); canvas.drawPath(fins, p)
            p.color = 0xFFFFD166.toInt(); canvas.drawOval(cx - 2f * d, cy + 8f * d, cx + 2f * d, cy + 13f * d, p)
        }
    }
}

private class WelcomeStartButton(context: Context) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var sweep = -1f
    private var pulse = 0f
    private val shine = ValueAnimator.ofFloat(-1f, 1f).apply {
        duration = 3000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { sweep = it.animatedValue as Float; invalidate() }
    }
    private val glow = ValueAnimator.ofFloat(0.72f, 1f).apply {
        duration = 1700L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
    }
    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        setBackgroundResource(R.drawable.bg_download_pill)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); shine.start(); glow.start() }
    override fun onDetachedFromWindow() { shine.cancel(); glow.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 2f * d
        rect.set(inset, inset, width - inset, height - inset)
        val radius = height / 2f
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(rect.left, 0f, rect.right, 0f,
            intArrayOf(0xFFB026FF.toInt(), 0xFF5B3BFF.toInt(), 0xFF2F6BFF.toInt(), 0xFF3BA0FF.toInt()), null, Shader.TileMode.CLAMP)
        paint.setShadowLayer((12f + 7f * pulse) * d, 0f, 0f, if (isPressed) 0xEE8B5CFF.toInt() else 0x998050FF.toInt())
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.clearShadowLayer(); paint.shader = null
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.8f * d; paint.color = 0xBFFFFFFF.toInt()
        canvas.drawRoundRect(rect, radius, radius, paint)
        // White glass cap along the upper half.
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(0f, rect.top, 0f, rect.centerY(), intArrayOf(0x42FFFFFF.toInt(), 0x00FFFFFF.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect.left + d, rect.top + d, rect.right - d, rect.centerY(), radius, radius, paint)
        paint.shader = null
        // A narrow moving reflection crosses the button once per cycle.
        val x = rect.left + ((sweep + 1f) / 2f) * rect.width()
        paint.shader = LinearGradient(x - 18f * d, 0f, x + 18f * d, 0f,
            intArrayOf(0x00FFFFFF.toInt(), 0x55FFFFFF.toInt(), 0x00FFFFFF.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }
}

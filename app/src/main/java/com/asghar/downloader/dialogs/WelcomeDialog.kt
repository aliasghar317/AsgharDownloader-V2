package com.asghar.downloader.dialogs

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.asghar.downloader.R
import com.asghar.downloader.utils.RemoteConfig
import com.asghar.downloader.utils.UiTextDefaults
import com.asghar.downloader.views.BrandTitleView
import com.asghar.downloader.views.BrandTypefaces

/**
 * Image-based premium welcome dialog shown when the app opens.
 * Uses res/drawable-nodpi/dialog_welcome_bg.png as background frame and
 * draws all text, titles and icons via code on top of it.
 */
class WelcomeDialog(
    context: Context,
    private val onDismissAction: () -> Unit
) : Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) {

    private val density = context.resources.displayMetrics.density
    private var isDismissing = false

    private lateinit var rootLayout: FrameLayout
    private lateinit var container: WelcomeDialogContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(WelcomeDialogSpec.DIM_AMOUNT)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
        }

        setCancelable(WelcomeDialogSpec.DISMISS_ON_BACK)
        setCanceledOnTouchOutside(true)

        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        val maxDialogW = (WelcomeDialogSpec.MAX_DIALOG_WIDTH_DP * density).toInt()
        val dialogW = minOf((screenW * WelcomeDialogSpec.SCREEN_WIDTH_FRACTION).toInt(), maxDialogW)
        val dialogH = (dialogW / WelcomeDialogSpec.IMAGE_ASPECT).toInt()

        rootLayout = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithFade() }
        }

        container = WelcomeDialogContainer(context, dialogW, dialogH).apply {
            val lp = FrameLayout.LayoutParams(dialogW, dialogH).apply {
                gravity = Gravity.CENTER
                topMargin = (screenH * WelcomeDialogSpec.VERTICAL_SHIFT_SCREEN_HEIGHT).toInt()
            }
            layoutParams = lp
            onGetStartedClicked = { dismissWithFade() }
            onXClicked = { dismissWithFade() }
        }

        rootLayout.addView(container)
        setContentView(rootLayout)

        setOnDismissListener {
            onDismissAction()
        }
    }

    override fun onStart() {
        super.onStart()
        RemoteConfig.addSettingsListener(settingsListener)
        container.applyLiveSettings()
        // Entrance animation: 300ms fade-in and scale from 0.9 to 1.0 with overshoot
        rootLayout.alpha = 0f
        container.alpha = 0f
        container.scaleX = 0.9f
        container.scaleY = 0.9f

        rootLayout.animate()
            .alpha(1f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        container.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(300L)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()
    }

    private val settingsListener: () -> Unit = {
        rootLayout.post { if (isShowing) container.applyLiveSettings() }
    }

    override fun onStop() {
        RemoteConfig.removeSettingsListener(settingsListener)
        super.onStop()
    }

    override fun onBackPressed() {
        if (WelcomeDialogSpec.DISMISS_ON_BACK) {
            dismissWithFade()
        }
    }

    fun dismissWithFade() {
        if (isDismissing) return
        isDismissing = true

        rootLayout.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        container.animate()
            .alpha(0f)
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    super@WelcomeDialog.dismiss()
                }
            })
            .start()
    }

    // ==================================================================
    // DIALOG CONTAINER VIEW
    // ==================================================================

    private class WelcomeDialogContainer(
        context: Context,
        private val dialogW: Int,
        private val dialogH: Int
    ) : FrameLayout(context) {

        var onGetStartedClicked: (() -> Unit)? = null
        var onXClicked: (() -> Unit)? = null

        private val titleView = BrandTitleView(context).apply {
            alignStart = true
        }

        private val overlayView = WelcomeDialogOverlayView(context, dialogW, dialogH)

        private val btnGetStarted = GetStartedButtonView(context, dialogW, dialogH).apply {
            setOnClickListener { onGetStartedClicked?.invoke() }
        }

        private val btnDismissX = DismissXButtonView(context, dialogW, dialogH).apply {
            setOnClickListener { onXClicked?.invoke() }
        }

        init {
            // Consume touches anywhere inside the dialog container so only buttons act
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(context, R.drawable.dialog_welcome_bg)

            addView(titleView)
            addView(overlayView)
            addView(btnGetStarted)
            addView(btnDismissX)
        }

        fun applyLiveSettings() {
            val style = RemoteConfig.textStyle(context, "welcome_dialog", "brand_first")
            titleView.setLiveTitle(
                RemoteConfig.screenText(context, "welcome_dialog", "brand_first", UiTextDefaults.get("brand_first")),
                RemoteConfig.screenText(context, "welcome_dialog", "brand_second", UiTextDefaults.get("brand_second")),
                style.sizeSp, style.offsetXDp, style.offsetYDp
            )
            overlayView.invalidate()
            btnGetStarted.invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val wSpec = MeasureSpec.makeMeasureSpec(dialogW, MeasureSpec.EXACTLY)
            val hSpec = MeasureSpec.makeMeasureSpec(dialogH, MeasureSpec.EXACTLY)
            setMeasuredDimension(dialogW, dialogH)

            // Measure Title View
            val titleW = ((WelcomeDialogSpec.TITLE_R - WelcomeDialogSpec.TITLE_L) * dialogW).toInt()
            val titleH = (WelcomeDialogSpec.TITLE_HEIGHT_FRAC * dialogH).toInt()
            titleView.measure(
                MeasureSpec.makeMeasureSpec(titleW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(titleH, MeasureSpec.AT_MOST)
            )

            // Measure Overlay View
            overlayView.measure(wSpec, hSpec)

            // Measure Get Started Button
            val pillW = ((WelcomeDialogSpec.PILL_OUTER_R - WelcomeDialogSpec.PILL_OUTER_L) * dialogW).toInt()
            val pillH = ((WelcomeDialogSpec.PILL_OUTER_B - WelcomeDialogSpec.PILL_OUTER_T) * dialogH).toInt()
            btnGetStarted.measure(
                MeasureSpec.makeMeasureSpec(pillW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(pillH, MeasureSpec.EXACTLY)
            )

            // Measure X Button (at least 48dp)
            val density = resources.displayMetrics.density
            val xRadiusPx = WelcomeDialogSpec.X_RADIUS_FRAC * dialogW
            val xTouchSize = maxOf((xRadiusPx * 2f).toInt(), (48f * density).toInt())
            btnDismissX.measure(
                MeasureSpec.makeMeasureSpec(xTouchSize, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(xTouchSize, MeasureSpec.EXACTLY)
            )
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val titleL = (WelcomeDialogSpec.TITLE_L * dialogW).toInt()
            val titleW = ((WelcomeDialogSpec.TITLE_R - WelcomeDialogSpec.TITLE_L) * dialogW).toInt()
            val titleCenterY = (WelcomeDialogSpec.TITLE_CENTER_Y * dialogH).toInt()
            val titleH = titleView.measuredHeight
            titleView.layout(
                titleL,
                titleCenterY - titleH / 2,
                titleL + titleW,
                titleCenterY + titleH / 2
            )

            overlayView.layout(0, 0, dialogW, dialogH)

            val pillL = (WelcomeDialogSpec.PILL_OUTER_L * dialogW).toInt()
            val pillT = (WelcomeDialogSpec.PILL_OUTER_T * dialogH).toInt()
            btnGetStarted.layout(
                pillL,
                pillT,
                pillL + btnGetStarted.measuredWidth,
                pillT + btnGetStarted.measuredHeight
            )

            val xCenterPx = (WelcomeDialogSpec.X_CENTER_X * dialogW).toInt()
            val yCenterPx = (WelcomeDialogSpec.X_CENTER_Y * dialogH).toInt()
            val xW = btnDismissX.measuredWidth
            val xH = btnDismissX.measuredHeight
            btnDismissX.layout(
                xCenterPx - xW / 2,
                yCenterPx - xH / 2,
                xCenterPx + xW / 2,
                yCenterPx + xH / 2
            )
        }
    }

    // ==================================================================
    // TEXT OVERLAY VIEW (Banner, Greeting, Message, Guides)
    // ==================================================================

    private class WelcomeDialogOverlayView(
        context: Context,
        private val dialogW: Int,
        private val dialogH: Int
    ) : View(context) {

        private val density = resources.displayMetrics.density

        private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = BrandTypefaces.bold(context)
            color = 0xFF0B0B0B.toInt()
            textAlign = Paint.Align.CENTER
            setShadowLayer(1.2f * density, 0f, 0.5f * density, 0x40FFFFFF)
        }

        private val greetingWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = BrandTypefaces.bold(context)
            color = 0xFFFFFFFF.toInt()
            textAlign = Paint.Align.LEFT
            setShadowLayer(2f * density, 0f, 1f * density, 0x80000000.toInt())
        }

        private val greetingAsgharPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = BrandTypefaces.bold(context)
            textAlign = Paint.Align.LEFT
            setShadowLayer(2f * density, 0f, 1f * density, 0x80000000.toInt())
        }

        private val greetingDownloaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = BrandTypefaces.bold(context)
            textAlign = Paint.Align.LEFT
            setShadowLayer(2f * density, 0f, 1f * density, 0x80000000.toInt())
        }

        private val messagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            color = 0xFFFFFFFF.toInt()
            textAlign = Paint.Align.LEFT
            setShadowLayer(1.5f * density, 0f, 1f * density, 0x99000000.toInt())
        }

        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0xFFFF0000.toInt()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = dialogW.toFloat()
            val h = dialogH.toFloat()

            // 1. BANNER TEXT: "Welcome"
            canvas.save(); offsetCanvas(canvas, "banner"); drawBannerText(canvas, w, h); canvas.restore()

            // 2. GREETING LINE: "Welcome to Asghar Downloader"
            canvas.save(); offsetCanvas(canvas, "greeting_prefix"); drawGreetingLine(canvas, w, h); canvas.restore()

            // 3. MESSAGE PARAGRAPH: 2 lines in serif
            drawMessage(canvas, w, h)

            // 4. DEBUG GUIDES
            if (WelcomeDialogSpec.DEBUG_DIALOG_GUIDES) {
                drawGuides(canvas, w, h)
            }
        }

        private fun text(key: String, fallback: String) =
            RemoteConfig.screenText(context, "welcome_dialog", key, fallback)
        private fun targetSize(key: String, fallbackPx: Float): Float =
            RemoteConfig.textStyle(context, "welcome_dialog", key).sizeSp?.let { it * resources.displayMetrics.scaledDensity } ?: fallbackPx
        private fun offsetCanvas(canvas: Canvas, key: String) {
            val style = RemoteConfig.textStyle(context, "welcome_dialog", key)
            canvas.translate(style.offsetXDp * density, style.offsetYDp * density)
        }

        private fun drawBannerText(canvas: Canvas, w: Float, h: Float) {
            val text = text("banner", UiTextDefaults.get("banner"))
            val availableW = (WelcomeDialogSpec.BANNER_R - WelcomeDialogSpec.BANNER_L) * w
            val targetSize = targetSize("banner", WelcomeDialogSpec.BANNER_TEXT_SIZE_FRAC * w)
            val minSize = WelcomeDialogSpec.BANNER_MIN_TEXT_SIZE_FRAC * w

            var size = targetSize
            bannerPaint.textSize = size
            while (bannerPaint.measureText(text) > availableW && size > minSize) {
                size -= 0.5f * density
                bannerPaint.textSize = size
            }

            val cx = WelcomeDialogSpec.BANNER_CENTER_X * w
            val cy = WelcomeDialogSpec.BANNER_CENTER_Y * h
            val fm = bannerPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(text, cx, baseline, bannerPaint)
        }

        private fun drawGreetingLine(canvas: Canvas, w: Float, h: Float) {
            val str1 = text("greeting_prefix", UiTextDefaults.get("greeting_prefix")) + " "
            val str2 = text("greeting_first", UiTextDefaults.get("greeting_first"))
            val strGap = " "
            val str3 = text("greeting_second", UiTextDefaults.get("greeting_second"))

            val availableW = (WelcomeDialogSpec.GREETING_R - WelcomeDialogSpec.GREETING_L) * w
            val targetSize = targetSize("greeting_prefix", WelcomeDialogSpec.GREETING_TEXT_SIZE_FRAC * w)
            val minSize = WelcomeDialogSpec.GREETING_MIN_TEXT_SIZE_FRAC * w

            var size = targetSize
            fun applySize(s: Float) {
                greetingWhitePaint.textSize = s
                greetingAsgharPaint.textSize = s
                greetingDownloaderPaint.textSize = s
            }
            applySize(size)

            var w1 = greetingWhitePaint.measureText(str1)
            var w2 = greetingAsgharPaint.measureText(str2)
            var wGap = greetingWhitePaint.measureText(strGap)
            var w3 = greetingDownloaderPaint.measureText(str3)
            var totalW = w1 + w2 + wGap + w3

            while (totalW > availableW && size > minSize) {
                size -= 0.5f * density
                applySize(size)
                w1 = greetingWhitePaint.measureText(str1)
                w2 = greetingAsgharPaint.measureText(str2)
                wGap = greetingWhitePaint.measureText(strGap)
                w3 = greetingDownloaderPaint.measureText(str3)
                totalW = w1 + w2 + wGap + w3
            }

            val cx = WelcomeDialogSpec.GREETING_CENTER_X * w
            val cy = WelcomeDialogSpec.GREETING_CENTER_Y * h
            val startX = cx - totalW / 2f

            val fm = greetingWhitePaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f

            // Asghar: light cyan #22D3EE to sky blue #60A5FA
            val xAsghar = startX + w1
            greetingAsgharPaint.shader = LinearGradient(
                xAsghar, 0f, xAsghar + w2, 0f,
                0xFF22D3EE.toInt(), 0xFF60A5FA.toInt(),
                Shader.TileMode.CLAMP
            )

            // Downloader: magenta #E040FB to violet #A855F7 to cyan #22D3EE
            val xDownloader = xAsghar + w2 + wGap
            greetingDownloaderPaint.shader = LinearGradient(
                xDownloader, 0f, xDownloader + w3, 0f,
                intArrayOf(0xFFE040FB.toInt(), 0xFFA855F7.toInt(), 0xFF22D3EE.toInt()),
                null,
                Shader.TileMode.CLAMP
            )

            canvas.drawText(str1, startX, baseline, greetingWhitePaint)
            canvas.drawText(str2, xAsghar, baseline, greetingAsgharPaint)
            canvas.drawText(str3, xDownloader, baseline, greetingDownloaderPaint)

            greetingAsgharPaint.shader = null
            greetingDownloaderPaint.shader = null
        }

        private fun drawMessage(canvas: Canvas, w: Float, h: Float) {
            val line1 = text("message_line_1", UiTextDefaults.get("message_line_1"))
            val line2 = text("message_line_2", UiTextDefaults.get("message_line_2"))

            val availableW = (WelcomeDialogSpec.MESSAGE_R - WelcomeDialogSpec.MESSAGE_L) * w
            val targetSize = targetSize("message_line_1", WelcomeDialogSpec.MESSAGE_TEXT_SIZE_FRAC * w)
            val minSize = WelcomeDialogSpec.MESSAGE_MIN_TEXT_SIZE_FRAC * w

            var size = targetSize
            messagePaint.textSize = size
            var w1 = messagePaint.measureText(line1)
            var w2 = messagePaint.measureText(line2)

            while (maxOf(w1, w2) > availableW && size > minSize) {
                size -= 0.5f * density
                messagePaint.textSize = size
                w1 = messagePaint.measureText(line1)
                w2 = messagePaint.measureText(line2)
            }

            val startX = WelcomeDialogSpec.MESSAGE_L * w
            val line1Y = WelcomeDialogSpec.MESSAGE_LINE1_Y * h
            val line2Y = WelcomeDialogSpec.MESSAGE_LINE2_Y * h

            val fm = messagePaint.fontMetrics
            val baselineOffset = (fm.ascent + fm.descent) / 2f

            canvas.save(); offsetCanvas(canvas, "message_line_1")
            canvas.drawText(line1, startX, line1Y - baselineOffset, messagePaint)
            canvas.restore()
            canvas.save(); offsetCanvas(canvas, "message_line_2")
            canvas.drawText(line2, startX, line2Y - baselineOffset, messagePaint)
            canvas.restore()
        }

        private fun drawGuides(canvas: Canvas, w: Float, h: Float) {
            // Title zone
            canvas.drawRect(
                WelcomeDialogSpec.TITLE_L * w,
                (WelcomeDialogSpec.TITLE_CENTER_Y - WelcomeDialogSpec.TITLE_HEIGHT_FRAC / 2f) * h,
                WelcomeDialogSpec.TITLE_R * w,
                (WelcomeDialogSpec.TITLE_CENTER_Y + WelcomeDialogSpec.TITLE_HEIGHT_FRAC / 2f) * h,
                guidePaint
            )
            // Banner zone
            canvas.drawRect(
                WelcomeDialogSpec.BANNER_L * w,
                (WelcomeDialogSpec.BANNER_CENTER_Y - 0.05f) * h,
                WelcomeDialogSpec.BANNER_R * w,
                (WelcomeDialogSpec.BANNER_CENTER_Y + 0.05f) * h,
                guidePaint
            )
            // Greeting zone
            canvas.drawRect(
                WelcomeDialogSpec.GREETING_L * w,
                (WelcomeDialogSpec.GREETING_CENTER_Y - 0.03f) * h,
                WelcomeDialogSpec.GREETING_R * w,
                (WelcomeDialogSpec.GREETING_CENTER_Y + 0.03f) * h,
                guidePaint
            )
            // Message zone
            canvas.drawRect(
                WelcomeDialogSpec.MESSAGE_L * w,
                (WelcomeDialogSpec.MESSAGE_LINE1_Y - 0.025f) * h,
                WelcomeDialogSpec.MESSAGE_R * w,
                (WelcomeDialogSpec.MESSAGE_LINE2_Y + 0.025f) * h,
                guidePaint
            )
            // Pill button zone
            canvas.drawRect(
                WelcomeDialogSpec.PILL_OUTER_L * w,
                WelcomeDialogSpec.PILL_OUTER_T * h,
                WelcomeDialogSpec.PILL_OUTER_R * w,
                WelcomeDialogSpec.PILL_OUTER_B * h,
                guidePaint
            )
            // X button zone
            val xRadius = WelcomeDialogSpec.X_RADIUS_FRAC * w
            canvas.drawCircle(
                WelcomeDialogSpec.X_CENTER_X * w,
                WelcomeDialogSpec.X_CENTER_Y * h,
                xRadius,
                guidePaint
            )
        }
    }

    // ==================================================================
    // GET STARTED BUTTON VIEW (Pill content + press feedback scale 0.96)
    // ==================================================================

    private class GetStartedButtonView(
        context: Context,
        private val dialogW: Int,
        private val dialogH: Int
    ) : View(context) {

        private val density = resources.displayMetrics.density

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = BrandTypefaces.bold(context)
            color = 0xFFFFFFFF.toInt()
            textAlign = Paint.Align.LEFT
            setShadowLayer(3f * density, 0f, 1f * density, 0x80001030.toInt())
        }

        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            setShadowLayer(2f * density, 0f, 1f * density, 0x80001030.toInt())
        }

        init {
            isClickable = true
            isFocusable = true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    animate().scaleX(0.96f).scaleY(0.96f).setDuration(80L).start()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    animate().scaleX(1.0f).scaleY(1.0f).setDuration(80L).start()
                    if (event.x in 0f..width.toFloat() && event.y in 0f..height.toFloat()) {
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    animate().scaleX(1.0f).scaleY(1.0f).setDuration(80L).start()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bw = width.toFloat()
            val bh = height.toFloat()

            val text = RemoteConfig.screenText(context, "welcome_dialog", "button", UiTextDefaults.get("button"))
            val style = RemoteConfig.textStyle(context, "welcome_dialog", "button")
            val targetSize = style.sizeSp?.let { it * resources.displayMetrics.scaledDensity }
                ?: (WelcomeDialogSpec.BUTTON_TEXT_SIZE_FRAC * dialogW)
            val minSize = WelcomeDialogSpec.BUTTON_MIN_TEXT_SIZE_FRAC * dialogW

            var size = targetSize
            textPaint.textSize = size
            val maxAvailableTextW = bw * 0.55f
            while (textPaint.measureText(text) > maxAvailableTextW && size > minSize) {
                size -= 0.5f * density
                textPaint.textSize = size
            }

            val iconH = WelcomeDialogSpec.BUTTON_ICON_SIZE_FRAC * dialogW
            val iconW = iconH * 0.85f
            val gap = WelcomeDialogSpec.BUTTON_GAP_FRAC * dialogW
            val textW = textPaint.measureText(text)

            // Group: Download Icon + gap + "Get Started"
            val groupW = iconW + gap + textW
            val groupStartX = (bw - groupW) / 2f
            val centerY = bh / 2f

            // 1. Draw Download Icon (arrow down + tray)
            val iconX = groupStartX
            val iconY = centerY - iconH / 2f

            // Vector arrow + tray path
            val arrowPath = Path().apply {
                // Vertical stem
                moveTo(iconX + iconW / 2f, iconY + iconH * 0.10f)
                lineTo(iconX + iconW / 2f, iconY + iconH * 0.62f)
                // Left arrow head
                moveTo(iconX + iconW * 0.18f, iconY + iconH * 0.38f)
                lineTo(iconX + iconW / 2f, iconY + iconH * 0.64f)
                // Right arrow head
                lineTo(iconX + iconW * 0.82f, iconY + iconH * 0.38f)
                // Bottom tray
                moveTo(iconX + iconW * 0.10f, iconY + iconH * 0.78f)
                lineTo(iconX + iconW * 0.10f, iconY + iconH * 0.95f)
                lineTo(iconX + iconW * 0.90f, iconY + iconH * 0.95f)
                lineTo(iconX + iconW * 0.90f, iconY + iconH * 0.78f)
            }
            canvas.drawPath(arrowPath, iconPaint)

            // 2. Draw Text "Get Started"
            val textX = groupStartX + iconW + gap
            val fm = textPaint.fontMetrics
            val baseline = centerY - (fm.ascent + fm.descent) / 2f
            canvas.drawText(text, textX + style.offsetXDp * density, baseline + style.offsetYDp * density, textPaint)

            // 3. Draw Right Chevron ">" on the right side
            val chevW = iconH * 0.32f
            val chevH = iconH * 0.52f
            val chevX = bw * 0.88f
            val chevPath = Path().apply {
                moveTo(chevX - chevW, centerY - chevH / 2f)
                lineTo(chevX, centerY)
                lineTo(chevX - chevW, centerY + chevH / 2f)
            }
            canvas.drawPath(chevPath, iconPaint)
        }
    }

    // ==================================================================
    // DISMISS X BUTTON VIEW (top-right click area + press feedback scale 0.9)
    // ==================================================================

    private class DismissXButtonView(
        context: Context,
        private val dialogW: Int,
        private val dialogH: Int
    ) : View(context) {

        init {
            isClickable = true
            isFocusable = true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    animate().scaleX(0.90f).scaleY(0.90f).setDuration(80L).start()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    animate().scaleX(1.0f).scaleY(1.0f).setDuration(80L).start()
                    if (event.x in 0f..width.toFloat() && event.y in 0f..height.toFloat()) {
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    animate().scaleX(1.0f).scaleY(1.0f).setDuration(80L).start()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }
}

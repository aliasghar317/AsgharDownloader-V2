package com.asghar.downloader.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import com.asghar.downloader.R

/**
 * A radio button that carries a small badge behind its label.
 *
 * The reference design of the quality card puts a little chip next to some
 * of the options: a golden "4K" chip, a cyan "HD" chip and, for the audio
 * option, a bright green music note. The badge is drawn here (and not put
 * into the label text) for two reasons:
 *
 *  - the label text is replaced at runtime by the settings file
 *    (RemoteConfig.label("quality_...")), which would delete a badge that
 *    lived inside the text, and
 *  - a chip cannot be expressed with a plain TextView.
 *
 * The badge is configured with the attributes badgeText, badgeColor,
 * badgeIcon and badgeFilled of this view.
 *
 * The chip is placed after the label and is kept small: the two columns of
 * the quality card are narrow, and a chip drawn at the size of a sentence
 * ran into the words of its own option. When there is genuinely not enough
 * room the chip is pulled back inside the button rather than allowed to
 * hang over its edge.
 */
class QualityRadioButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RadioButton(context, attrs, defStyleAttr) {

    private var badgeText: String = ""
    private var badgeColor: Int = Color.WHITE
    private var badgeIcon: Int = 0
    private var badgeFilled: Boolean = false
    private var badgeStartOverride: Float? = null

    /** Whether this row has a text chip that should share a column anchor. */
    internal val hasTextBadge: Boolean
        get() = badgeText.isNotEmpty()

    /** The natural left edge of this row's badge, in this button's coordinates. */
    internal fun naturalBadgeStart(): Float =
        compoundPaddingLeft + paint.measureText(text?.toString().orEmpty()) + 5f * resources.displayMetrics.density

    /** Aligns matching badges without shifting the radio or its label. */
    internal fun setBadgeStartOverride(start: Float?) {
        if (badgeStartOverride != start) {
            badgeStartOverride = start
            invalidate()
        }
    }

    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 7.5f * resources.displayMetrics.scaledDensity
    }
    private val badgeRect = RectF()

    private var iconDrawable: android.graphics.drawable.Drawable? = null

    init {
        val typed = context.obtainStyledAttributes(attrs, R.styleable.QualityRadioButton)
        try {
            badgeText = typed.getString(R.styleable.QualityRadioButton_badgeText).orEmpty()
            badgeColor = typed.getColor(R.styleable.QualityRadioButton_badgeColor, Color.WHITE)
            badgeIcon = typed.getResourceId(R.styleable.QualityRadioButton_badgeIcon, 0)
            badgeFilled = typed.getBoolean(R.styleable.QualityRadioButton_badgeFilled, false)
        } finally {
            typed.recycle()
        }
        if (badgeIcon != 0) {
            iconDrawable = ContextCompat.getDrawable(context, badgeIcon)?.apply { setTint(badgeColor) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val label = text?.toString().orEmpty()
        if (label.isEmpty() && badgeText.isEmpty() && iconDrawable == null) return

        val density = resources.displayMetrics.density
        // The gap between the last letter of the label and the chip.
        val gap = 5f * density
        val naturalBadgeStart = compoundPaddingLeft + paint.measureText(label) + gap
        val x0 = badgeStartOverride ?: naturalBadgeStart
        val centerY = paddingTop + (height - paddingTop - paddingBottom) / 2f

        val icon = iconDrawable
        if (icon != null) {
            val size = 15f * density
            // The badge never leaves the button, even with a long label.
            val x = minOf(x0, (width - size - 2f * density).coerceAtLeast(compoundPaddingLeft.toFloat()))
            val top = centerY - size / 2f
            icon.setBounds(x.toInt(), top.toInt(), (x + size).toInt(), (top + size).toInt())
            icon.draw(canvas)
            return
        }
        if (badgeText.isEmpty()) return

        badgePaint.color = badgeColor
        val textWidth = badgePaint.measureText(badgeText)
        val padH = 5.5f * density
        val chipW = textWidth + padH * 2
        val chipH = 13f * density
        // The chip never leaves the button, even with a long label.
        val x = minOf(x0, (width - chipW - 2f * density).coerceAtLeast(compoundPaddingLeft.toFloat()))
        badgeRect.set(x, centerY - chipH / 2f, x + chipW, centerY + chipH / 2f)
        if (badgeFilled) {
            badgePaint.style = Paint.Style.FILL
            canvas.drawRoundRect(badgeRect, 3f * density, 3f * density, badgePaint)
            badgePaint.color = 0xFF0B1025.toInt()
        } else {
            badgePaint.style = Paint.Style.STROKE
            badgePaint.strokeWidth = 1.3f * density
            canvas.drawRoundRect(badgeRect, 3f * density, 3f * density, badgePaint)
            badgePaint.color = badgeColor
        }
        badgePaint.style = Paint.Style.FILL
        val fm = badgePaint.fontMetrics
        canvas.drawText(badgeText, badgeRect.centerX(), centerY - (fm.ascent + fm.descent) / 2f, badgePaint)
    }
}
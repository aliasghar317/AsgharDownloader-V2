package com.asghar.downloader.views

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** White label with restrained purple-left / blue-right soft glow. */
class DownloadsGlowTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatTextView(context, attrs) {
    private val glowRadius = DownloadsBgSpec.TITLE_GLOW_RADIUS_DP * resources.displayMetrics.density
    private val horizontalOffset = DownloadsBgSpec.TITLE_GLOW_OFFSET_DP * resources.displayMetrics.density
    var dualGlowEnabled: Boolean = false

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (!dualGlowEnabled) {
            super.onDraw(canvas)
            return
        }
        paint.setShadowLayer(glowRadius, -horizontalOffset, 0f, DownloadsBgSpec.TITLE_GLOW_PURPLE)
        super.onDraw(canvas)
        paint.setShadowLayer(glowRadius, horizontalOffset, 0f, DownloadsBgSpec.TITLE_GLOW_BLUE)
        super.onDraw(canvas)
        paint.clearShadowLayer()
        super.onDraw(canvas)
    }
}

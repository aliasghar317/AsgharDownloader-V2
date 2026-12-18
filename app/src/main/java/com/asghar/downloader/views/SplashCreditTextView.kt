package com.asghar.downloader.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** Gold gradient and a soft glow for the opening credit. */
class SplashCreditTextView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatTextView(context, attrs) {
    init {
        typeface = BrandTypefaces.bold(context)
        setShadowLayer(4f * resources.displayMetrics.density, 0f,
            1f * resources.displayMetrics.density, 0xB0704000.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (height > 0) paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(),
            intArrayOf(0xFFFFF6C2.toInt(), 0xFFFFD65A.toInt(), 0xFFC38215.toInt()),
            null, Shader.TileMode.CLAMP)
        super.onDraw(canvas)
        paint.shader = null
    }
}

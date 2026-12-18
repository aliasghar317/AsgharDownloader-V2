package com.asghar.downloader.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import com.asghar.downloader.R

/** Layered outline and metallic highlights give the letters an embossed gold finish. */
class SplashCreditTextView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatTextView(context, attrs) {
    init { typeface = BrandTypefaces.bold(context) }

    override fun onDraw(canvas: Canvas) {
        val originalColor = currentTextColor
        val density = resources.displayMetrics.density
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        if (id != R.id.startupOrnament) {
            paint.strokeWidth = 2.4f * density
            setTextColor(0xFF694007.toInt())
            super.onDraw(canvas)
        }
        paint.style = Paint.Style.FILL
        setTextColor(originalColor)
        if (height > 0) paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(),
            intArrayOf(0xFFFFF7C2.toInt(), 0xFFFFE985.toInt(), 0xFFD99121.toInt(), 0xFFFFD75A.toInt()),
            floatArrayOf(0f, .42f, .56f, 1f), Shader.TileMode.CLAMP)
        super.onDraw(canvas)
        paint.shader = null
    }
}

package com.asghar.downloader.utils

import android.util.TypedValue
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import java.util.WeakHashMap

/** Applies bounded settings to explicitly registered TextViews, never arbitrary views. */
internal class LiveTextStyler {
    private data class Original(
        val sizePx: Float,
        val autoType: Int,
        val autoMinPx: Int,
        val autoMaxPx: Int,
        val autoStepPx: Int,
        val translationX: Float,
        val translationY: Float,
        var sizeModified: Boolean = false
    )
    private val originals = WeakHashMap<TextView, Original>()

    fun apply(view: TextView, style: LiveTextStylePolicy.Style) {
        val noOverride = style.sizeSp == null && style.offsetXDp == 0f && style.offsetYDp == 0f
        if (noOverride && !originals.containsKey(view)) return
        val original = originals.getOrPut(view) {
            Original(view.textSize, TextViewCompat.getAutoSizeTextType(view),
                TextViewCompat.getAutoSizeMinTextSize(view), TextViewCompat.getAutoSizeMaxTextSize(view),
                TextViewCompat.getAutoSizeStepGranularity(view), view.translationX, view.translationY)
        }
        // Set absolute offsets rather than accumulating them on each refresh.
        val density = view.resources.displayMetrics.density
        view.translationX = original.translationX + style.offsetXDp * density
        view.translationY = original.translationY + style.offsetYDp * density
        if (style.sizeSp != null) {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(view, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.sizeSp)
            original.sizeModified = true
        } else if (original.sizeModified) {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(view, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, original.sizePx)
            if (original.autoType == TextViewCompat.AUTO_SIZE_TEXT_TYPE_UNIFORM &&
                original.autoMinPx > 0 && original.autoMaxPx > original.autoMinPx && original.autoStepPx > 0
            ) {
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(view, original.autoMinPx,
                    original.autoMaxPx, original.autoStepPx, TypedValue.COMPLEX_UNIT_PX)
            }
            original.sizeModified = false
        }
        if (noOverride) originals.remove(view)
    }
}

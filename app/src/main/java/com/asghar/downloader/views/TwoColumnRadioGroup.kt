package com.asghar.downloader.views

import android.content.Context
import android.util.AttributeSet
import android.widget.RadioGroup

/**
 * A [RadioGroup] that lays its children out in TWO columns instead of one.
 *
 * The reference design of the quality card puts the seven options side by
 * side: the first half of the options (4K Video, 1080p HD, 720p HD) in the
 * left column and the rest (480p, 360p, 240p, MP3 Audio) in the right one,
 * paired row by row. A plain RadioGroup can only stack its children in a
 * single line, and the quality selection code needs a real RadioGroup
 * (addView / check / setOnCheckedChangeListener), so the two-column look is
 * produced here by measuring and placing the children by hand.
 *
 * The number of children in the left column is half of the total (rounded
 * down), which is exactly the split of the reference for seven options:
 * three on the left and four on the right. When the settings file changes
 * the list of qualities, the split follows the new count automatically.
 */
class TwoColumnRadioGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : RadioGroup(context, attrs) {

    private var leftCount = 0

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val n = childCount
        if (n <= 1) {
            super.onMeasure(widthSpec, heightSpec)
            return
        }
        leftCount = n / 2
        val totalWidth = MeasureSpec.getSize(widthSpec)
        val columnWidth = totalWidth / 2
        val widthMode = MeasureSpec.getMode(widthSpec)
        val childWidthSpec = MeasureSpec.makeMeasureSpec(
            columnWidth,
            if (widthMode == MeasureSpec.EXACTLY) MeasureSpec.AT_MOST else widthMode
        )
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        val heights = IntArray(n)
        for (i in 0 until n) {
            val child = getChildAt(i)
            child.measure(childWidthSpec, childHeightSpec)
            heights[i] = child.measuredHeight
        }

        // Every row is as tall as its taller side.
        var height = paddingTop + paddingBottom
        var row = 0
        while (row < leftCount) {
            height += maxOf(heights[row], heights[leftCount + row])
            row++
        }
        setMeasuredDimension(totalWidth, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = childCount
        if (n <= 1) {
            super.onLayout(changed, l, t, r, b)
            return
        }
        if (leftCount == 0) leftCount = n / 2
        val columnWidth = (r - l - paddingLeft - paddingRight) / 2
        var y = paddingTop
        var row = 0
        while (row < leftCount) {
            val left = getChildAt(row)
            val right = getChildAt(leftCount + row)
            val rowHeight = maxOf(left.measuredHeight, right.measuredHeight)
            val leftTop = y + (rowHeight - left.measuredHeight) / 2
            val rightTop = y + (rowHeight - right.measuredHeight) / 2
            left.layout(paddingLeft, leftTop, paddingLeft + left.measuredWidth, leftTop + left.measuredHeight)
            right.layout(
                paddingLeft + columnWidth, rightTop,
                paddingLeft + columnWidth + right.measuredWidth, rightTop + right.measuredHeight
            )
            y += rowHeight
            row++
        }
    }
}
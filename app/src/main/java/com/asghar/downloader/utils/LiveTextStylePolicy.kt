package com.asghar.downloader.utils

/** Bounds for optional live text styling. Missing or invalid values keep the app's own layout. */
internal object LiveTextStylePolicy {
    const val MIN_SIZE_SP = 5f
    const val MAX_SIZE_SP = 32f
    const val MAX_OFFSET_DP = 16f

    data class Style(val sizeSp: Float?, val offsetXDp: Float, val offsetYDp: Float)

    fun resolve(sizeSp: Float?, offsetXDp: Float?, offsetYDp: Float?): Style = Style(
        sizeSp = sizeSp?.takeIf { it.isFinite() && it in MIN_SIZE_SP..MAX_SIZE_SP },
        offsetXDp = offsetXDp?.takeIf { it.isFinite() && it in -MAX_OFFSET_DP..MAX_OFFSET_DP } ?: 0f,
        offsetYDp = offsetYDp?.takeIf { it.isFinite() && it in -MAX_OFFSET_DP..MAX_OFFSET_DP } ?: 0f
    )
}

package com.asghar.downloader

/**
 * The places of the parts of the home screen inside the background image.
 *
 * The background of the home screen is one picture, and it already holds
 * the frames of everything that is on the screen: the app icon, the
 * crown, the field of the link, the DOWNLOAD pill, the card of the
 * qualities, the bar of the cookies and the three round buttons.
 *
 * What is written on top of it - the words, the numbers, the ring of the
 * chosen quality - is put on the screen by the app, and it has to land
 * exactly on the frames of the picture. The places of those frames are
 * written down here, once, as fractions of the size of the picture, so
 * that they are the same on every phone and can be changed in one place
 * if the picture is ever replaced.
 *
 * A fraction is a number between 0 and 1. x is counted from the left
 * edge, y from the top edge.
 */
object HomeBgSpec {

    /**
     * When this is true, a thin red frame is drawn around every place of
     * the screen, so that it can be seen where a word lands and where it
     * does not. It is off in the app that people use.
     */
    const val DEBUG_HOME_GUIDES = false

    /**
     * When this is true, the old settings button is shown where it was.
     * The picture of the background does not have a settings button in
     * it, so the button is hidden by default; its code stays as it was.
     */
    const val SHOW_SETTINGS_BUTTON = false

    /** The real size of the picture the places were measured on. */
    const val REF_IMAGE_WIDTH = 841f
    const val REF_IMAGE_HEIGHT = 1870f

    /**
     * The thin rim of plain colour that is left at the edges of the
     * screen, so that the picture does not bleed over them.
     *
     * It is a fraction of the width of the screen. Two dp on a screen of
     * three hundred and sixty dp is a little under one percent, and the
     * rim is a little wider than that, so that it can be seen.
     */
    const val PICTURE_RIM = 0.012f

    // ------------------------------------------------------------------
    // The places of the picture. Each one is a pair of ranges.
    // ------------------------------------------------------------------

    /** The tile of the app icon and the ring around it. */
    const val APP_ICON_L = 0.120f
    const val APP_ICON_R = 0.370f
    const val APP_ICON_T = 0.067f
    const val APP_ICON_B = 0.148f

    /** The golden crown in the top right corner. */
    const val CROWN_L = 0.779f
    const val CROWN_R = 0.886f
    const val CROWN_T = 0.052f
    const val CROWN_B = 0.092f

    /**
     * The name of the app, under the crown.
     *
     * The name was made larger and it stood over the tile of the app and
     * over the crown of the picture. It stands a little to the right of
     * where it stood, it is a little smaller than it was, and it sits a
     * little lower, so that it stands between the two and not over them.
     */
    const val TITLE_L = 0.392f
    const val TITLE_R = 0.868f
    const val TITLE_CENTER_Y = 0.126f
    const val TITLE_HEIGHT = 0.058f

    /**
     * The line under the name: the words and the two short lines.
     *
     * The three words sit in the middle of the picture now, and the line
     * is a little lower, so that the name above it has room to grow.
     */
    const val TAGLINE_Y = 0.176f
    /**
     * The two short lines beside the three words.
     *
     * The place of the words became wider, so the lines had to move
     * away from them, or they would stand behind the first and the last
     * word.
     */
    const val TAGLINE_LINE_L_L = 0.270f
    const val TAGLINE_LINE_L_R = 0.320f
    /**
     * The three words.
     *
     * The place was too narrow for the whole line, and the last word was
     * cut off at the end of it. It is wider now, so that "Premium" is
     * whole, and it still stands in the middle of the picture.
     */
    const val TAGLINE_TEXT_L = 0.330f
    const val TAGLINE_TEXT_R = 0.670f
    const val TAGLINE_LINE_R_L = 0.680f
    const val TAGLINE_LINE_R_R = 0.730f

    /** The field of the link and the place of the text in it. */
    const val LINK_L = 0.054f
    const val LINK_R = 0.948f
    const val LINK_T = 0.214f
    const val LINK_B = 0.290f
    const val LINK_TEXT_L = 0.190f
    const val LINK_TEXT_R = 0.825f
    const val LINK_TEXT_CENTER_Y = 0.251f
    /** The chain picture on the left of the field. */
    const val LINK_CHAIN_L = 0.090f
    const val LINK_CHAIN_R = 0.180f
    /** The round button that empties the field. */
    const val LINK_CLEAR_CENTER_X = 0.879f
    const val LINK_CLEAR_CENTER_Y = 0.250f
    const val LINK_CLEAR_RADIUS = 0.037f

    /** The DOWNLOAD pill and the place of the word on it. */
    const val DOWNLOAD_L = 0.048f
    const val DOWNLOAD_R = 0.954f
    const val DOWNLOAD_T = 0.310f
    const val DOWNLOAD_B = 0.373f
    const val DOWNLOAD_CENTER_Y = 0.3468f
    /**
     * The word on the pill and the arrow that stands in front of it.
     *
     * The arrow is drawn in the picture itself. The word used to stand
     * a little higher than the arrow and a little too close to it, so
     * that the top of the letter D touched the arrow. The word now
     * stands on the same line as the arrow, and it begins a little to
     * the right of it.
     */
    const val DOWNLOAD_ARROW_L = 0.268f
    const val DOWNLOAD_ARROW_R = 0.331f
    const val DOWNLOAD_TEXT_L = 0.350f
    const val DOWNLOAD_TEXT_R = 0.650f

    /** The card of the qualities and the tab on its corner. */
    const val QUALITY_L = 0.043f
    const val QUALITY_R = 0.958f
    const val QUALITY_T = 0.400f
    const val QUALITY_B = 0.615f
    const val QUALITY_TAB_L = 0.043f
    const val QUALITY_TAB_R = 0.434f
    const val QUALITY_TAB_T = 0.393f
    const val QUALITY_TAB_B = 0.434f
    /**
     * The words of the tab of the card.
     *
     * The place was too narrow for the whole line, and the last word
     * was cut off. It is wider now, so that "Quality" is whole.
     */
    const val QUALITY_TAB_TEXT_L = 0.140f
    const val QUALITY_TAB_TEXT_R = 0.410f
    const val QUALITY_TAB_TEXT_CENTER_Y = 0.4135f

    /**
     * The rings of the choices.
     *
     * The radius is the size of the rings of the picture, so that the
     * bright ring of the chosen one stands exactly on the ring of the
     * picture and not inside it.
     */
    const val RING_RADIUS = 0.0437f

    /**
     * The left column of the rings: the video qualities.
     *
     * The rings of the picture were measured in the picture itself: the
     * middle of the circle of the picture is at nine parts of a hundred
     * of its width. The place was a little to the right of that before,
     * and the bright ring of the chosen one stood away from the ring of
     * the picture.
     */
    const val RING_LEFT_X = 0.0892f
    const val RING_LEFT_Y_1 = 0.465f
    const val RING_LEFT_Y_2 = 0.505f
    const val RING_LEFT_Y_3 = 0.543f

    /** The middle column of the rings: the smaller qualities and the audio. */
    const val RING_MIDDLE_X = 0.480f
    const val RING_MIDDLE_Y_1 = 0.465f
    const val RING_MIDDLE_Y_2 = 0.503f
    const val RING_MIDDLE_Y_3 = 0.540f
    const val RING_MIDDLE_Y_4 = 0.578f

    /** The places that can be tapped to choose a quality. */
    const val QUALITY_ROW_LEFT_L = 0.060f
    const val QUALITY_ROW_LEFT_R = 0.390f
    const val QUALITY_ROW_MIDDLE_L = 0.440f
    const val QUALITY_ROW_MIDDLE_R = 0.760f
    const val QUALITY_ROW_HEIGHT = 0.039f

    /** The bar of the cookies and the date of the engine. */
    const val COOKIES_L = 0.039f
    const val COOKIES_R = 0.961f
    const val COOKIES_T = 0.636f
    const val COOKIES_B = 0.702f
    const val COOKIES_CENTER_Y = 0.669f
    /**
     * The words of the bar of the cookies.
     *
     * The place is a little wider now, because the words of the line
     * were running into the green circle of the picture, and the last
     * letter of the second line was hidden behind it.
     */
    const val COOKIES_TEXT_L = 0.170f
    const val COOKIES_TEXT_R = 0.420f
    const val COOKIES_LINE1_CENTER_Y = 0.659f
    const val COOKIES_LINE2_CENTER_Y = 0.678f
    const val COOKIES_CHECK_X = 0.434f
    const val COOKIES_DIVIDER_X = 0.495f
    /**
     * The date of the engine and the words under it.
     *
     * The place ends before the pill of the Update button of the
     * picture, so that the date is never cut off by it.
     */
    const val DATE_TEXT_L = 0.602f
    const val DATE_TEXT_R = 0.762f
    /** The pink pill of the Update button, which is in the picture. */
    const val UPDATE_L = 0.770f
    const val UPDATE_R = 0.933f
    const val UPDATE_T = 0.653f
    const val UPDATE_B = 0.688f
    /**
     * The word of the Update button.
     *
     * The picture of the refresh stands at the left of the pill, and
     * the word stands on its right, inside the pill. The word is
     * smaller than it was, so that it stays inside the pill, and it
     * stands a little higher, because it was sitting on the lower edge
     * of the pill.
     */
    const val UPDATE_TEXT_L = 0.842f
    const val UPDATE_TEXT_R = 0.928f
    /** The middle of the pill of the Update button. */
    const val UPDATE_CENTER_Y = 0.6705f
    /**
     * The middle of the word of the Update button.
     *
     * It is a little above the middle of the pill, because the word was
     * sitting on the lower edge of the pill.
     */
    const val UPDATE_TEXT_CENTER_Y = 0.6620f

    /** The three round buttons and the pills under them. */
    const val ORB_Y = 0.759f
    const val ORB_RADIUS = 0.086f
    const val ORB_1_X = 0.181f
    const val ORB_2_X = 0.502f
    const val ORB_3_X = 0.826f

    const val PILL_T = 0.798f
    const val PILL_B = 0.824f
    const val PILL_CENTER_Y = 0.811f
    const val PILL_1_L = 0.059f
    const val PILL_1_R = 0.297f
    const val PILL_2_L = 0.389f
    const val PILL_2_R = 0.615f
    const val PILL_3_L = 0.704f
    const val PILL_3_R = 0.939f

    /** The whole of a round button can be tapped, the pill included. */
    const val ORB_CLICK_T = 0.721f
    const val ORB_CLICK_B = 0.824f

    /** The line at the bottom of the screen and the star under it. */
    const val FOOTER_TEXT_L = 0.265f
    const val FOOTER_TEXT_R = 0.735f
    const val FOOTER_TEXT_CENTER_Y = 0.854f
    /** The star and the two short lines under the words. */
    const val STAR_CENTER_X = 0.500f
    const val STAR_CENTER_Y = 0.888f
    const val STAR_HEIGHT = 0.036f
    const val FOOTER_LINE_L_L = 0.300f
    const val FOOTER_LINE_L_R = 0.455f
    const val FOOTER_LINE_R_L = 0.545f
    const val FOOTER_LINE_R_R = 0.700f

    /**
     * The colour of the picture that is used to paint over the parts of
     * it that the app draws on itself. It is the colour of the picture
     * at the middle of the empty space above the field of the link.
     */
    const val BASE_COLOR: Int = -16711406

    /** The picture of the background lives here. */
    val BACKGROUND_RES: Int = R.drawable.bg_home

    // ------------------------------------------------------------------
    // The names of the qualities, in the order of the picture.
    // ------------------------------------------------------------------

    /** The quality of each ring, from the left column to the middle one. */
    val RING_QUALITIES = listOf(
        "4k", "1080p", "720p",
        "480p", "360p", "240p", "mp3"
    )

    /**
     * The places of the rings, in the order of [RING_QUALITIES].
     * The first three are in the left column and the rest in the middle.
     */
    fun ringX(index: Int): Float =
        if (index < 3) RING_LEFT_X else RING_MIDDLE_X

    fun ringY(index: Int): Float = when (index) {
        0 -> RING_LEFT_Y_1
        1 -> RING_LEFT_Y_2
        2 -> RING_LEFT_Y_3
        3 -> RING_MIDDLE_Y_1
        4 -> RING_MIDDLE_Y_2
        5 -> RING_MIDDLE_Y_3
        else -> RING_MIDDLE_Y_4
    }
}

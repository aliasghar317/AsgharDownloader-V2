package com.asghar.downloader.dialogs

/**
 * Geometric proportions, coordinates and behavioral constants for the
 * image-based welcome dialog.
 *
 * All coordinates are defined as fractions of the tight-cropped bounding box
 * of dialog_welcome_bg.png (1244 x 1043 px, aspect ~1.1927).
 */
object WelcomeDialogSpec {
    // Reference image dimensions (tight crop of dialog_welcome_bg.png)
    const val IMAGE_WIDTH = 1244f
    const val IMAGE_HEIGHT = 1043f
    val IMAGE_ASPECT = IMAGE_WIDTH / IMAGE_HEIGHT // ~1.192713f

    // Window sizing rules
    const val SCREEN_WIDTH_FRACTION = 0.88f
    const val MAX_DIALOG_WIDTH_DP = 440f
    const val VERTICAL_SHIFT_SCREEN_HEIGHT = -0.02f // shifted up by 2% of screen height
    const val DIM_AMOUNT = 0.6f

    // Dismissal & launch behaviors
    const val DISMISS_ON_BACK = true
    const val WELCOME_SHOW_EVERY_LAUNCH = true
    const val PREF_KEY_HAS_SHOWN_WELCOME = "has_shown_welcome_dialog"

    // Debug guides (draw thin red rectangles around zones when true)
    var DEBUG_DIALOG_GUIDES = false

    // 1. Title zone: "AsgharDownloader"
    const val TITLE_L = 0.370f
    const val TITLE_R = 0.910f
    const val TITLE_CENTER_Y = 0.327f
    const val TITLE_HEIGHT_FRAC = 0.090f

    // 2. Banner text zone: "Welcome"
    const val BANNER_CENTER_X = 0.500f
    const val BANNER_CENTER_Y = 0.473f
    const val BANNER_L = 0.330f
    const val BANNER_R = 0.670f
    const val BANNER_TEXT_SIZE_FRAC = 0.062f
    const val BANNER_MIN_TEXT_SIZE_FRAC = 0.048f

    // 3. Greeting line: "Welcome to Asghar Downloader"
    const val GREETING_CENTER_X = 0.515f
    const val GREETING_CENTER_Y = 0.591f
    const val GREETING_L = 0.166f
    const val GREETING_R = 0.857f
    const val GREETING_TEXT_SIZE_FRAC = 0.043f
    const val GREETING_MIN_TEXT_SIZE_FRAC = 0.034f

    // 4. Message paragraph: two lines in serif
    const val MESSAGE_L = 0.245f
    const val MESSAGE_R = 0.866f
    const val MESSAGE_LINE1_Y = 0.704f
    const val MESSAGE_LINE2_Y = 0.750f
    const val MESSAGE_TEXT_SIZE_FRAC = 0.036f
    const val MESSAGE_MIN_TEXT_SIZE_FRAC = 0.028f
    const val MESSAGE_LINE_SPACING = 1.05f

    // 5. Get Started pill button
    const val PILL_OUTER_L = 0.147f
    const val PILL_OUTER_R = 0.857f
    const val PILL_OUTER_T = 0.800f
    const val PILL_OUTER_B = 0.964f
    const val PILL_CENTER_X = 0.503f
    const val PILL_CENTER_Y = 0.882f
    const val BUTTON_TEXT_SIZE_FRAC = 0.048f
    const val BUTTON_MIN_TEXT_SIZE_FRAC = 0.038f
    const val BUTTON_ICON_SIZE_FRAC = 0.055f
    const val BUTTON_GAP_FRAC = 0.022f

    // 6. Dismiss X button (top right)
    const val X_CENTER_X = 0.915f
    const val X_CENTER_Y = 0.217f
    const val X_RADIUS_FRAC = 0.065f
}

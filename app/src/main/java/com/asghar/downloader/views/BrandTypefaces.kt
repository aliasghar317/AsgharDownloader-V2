package com.asghar.downloader.views

import android.content.Context
import android.graphics.Typeface

/**
 * The typeface of the name of the app.
 *
 * The name at the top of the home screen is drawn by [BrandTitleView] and
 * needs a clean geometric sans. The phone this app was screenshotted on
 * renders its whole system font - status bar included - in a serif face,
 * and asking for "sans-serif" by name only hands back whatever the device
 * calls its default, which on that phone is the serif one. The look of the
 * app therefore cannot depend on the device any more: the face ships
 * inside the app and is loaded from the assets.
 *
 * The file is the static Poppins Bold face from the Google Fonts
 * repository, released under the SIL Open Font License; the license text
 * travels with it as OFL-Poppins.txt. Nothing else is added to the
 * project: this is an asset, not a library.
 */
object BrandTypefaces {

    @Volatile private var bold: Typeface? = null

    fun bold(context: Context): Typeface =
        bold ?: load(context, "fonts/Poppins-Bold.ttf").also { bold = it }

    /**
     * Loads the face, and falls back to the system face if the asset is
     * ever missing, so the app never crashes over a font.
     */
    private fun load(context: Context, path: String): Typeface =
        try {
            Typeface.createFromAsset(context.assets, path)
        } catch (e: RuntimeException) {
            Typeface.SANS_SERIF
        }
}

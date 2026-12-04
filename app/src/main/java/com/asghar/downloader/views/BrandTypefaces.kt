package com.asghar.downloader.views

import android.content.Context
import android.graphics.Typeface

/**
 * The typefaces of the home screen.
 *
 * The reference design is set in a clean geometric sans. The phone the
 * screenshots were taken on renders its whole system font - status bar
 * included - in a serif face, and asking for "sans-serif" by name only
 * hands back whatever the device calls its default, which on that phone
 * is the serif one. The look of the app therefore cannot depend on the
 * device any more: the faces ship inside the app and are loaded from the
 * assets.
 *
 * The files are the static Poppins faces from the Google Fonts repository,
 * released under the SIL Open Font License; the license text travels with
 * them as OFL-Poppins.txt. Nothing else is added to the project: these
 * are assets, not libraries.
 */
object BrandTypefaces {

    @Volatile private var regular: Typeface? = null
    @Volatile private var semibold: Typeface? = null
    @Volatile private var bold: Typeface? = null
    @Volatile private var italic: Typeface? = null

    fun regular(context: Context): Typeface =
        regular ?: load(context, "fonts/Poppins-Regular.ttf").also { regular = it }

    fun semibold(context: Context): Typeface =
        semibold ?: load(context, "fonts/Poppins-SemiBold.ttf").also { semibold = it }

    fun bold(context: Context): Typeface =
        bold ?: load(context, "fonts/Poppins-Bold.ttf").also { bold = it }

    fun italic(context: Context): Typeface =
        italic ?: load(context, "fonts/Poppins-Italic.ttf").also { italic = it }

    /**
     * Loads one face, and falls back to the system faces if the asset is
     * ever missing, so the app never crashes over a font.
     */
    private fun load(context: Context, path: String): Typeface =
        try {
            Typeface.createFromAsset(context.assets, path)
        } catch (e: RuntimeException) {
            Typeface.SANS_SERIF
        }
}
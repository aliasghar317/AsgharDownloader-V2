package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes down what happened when the app goes down.
 *
 * Without this the crash is only in the log of the system, which cannot be
 * read on the phone itself. With it the last crash is written into a file in
 * the storage of the app, and the app shows it on the "App info" screen, so
 * that the exact place where it went down can be seen and fixed.
 */
object CrashReporter {

    private const val TAG = "CrashReporter"
    private const val LOG_FILE = "last_crash.txt"

    /**
     * Puts the handler in place. It has to be called before the first
     * activity is started, so the best place for it is the "Application"
     * class of the app.
     */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, error) }
            // The previous handler is called as well, so that the system
            // still closes the app the way it normally does.
            previous?.uncaughtException(thread, error)
        }
    }

    /** Writes the crash into the file of the app. */
    private fun write(context: Context, error: Throwable) {
        val text = buildString {
            append("Time: ")
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            append("\n\n")
            append(stackTraceOf(error))
        }
        runCatching {
            File(context.filesDir, LOG_FILE).writeText(text)
            Log.e(TAG, "The app went down:\n$text")
        }
    }

    /** The whole stack of the crash as text. */
    private fun stackTraceOf(error: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { error.printStackTrace(it) }
        return writer.toString()
    }

    /**
     * The last crash, or an empty text when the app did not go down.
     */
    fun lastCrash(context: Context): String {
        val file = File(context.filesDir, LOG_FILE)
        if (!file.exists()) return ""
        return runCatching { file.readText() }.getOrDefault("")
    }

    /** Forgets the last crash. */
    fun clear(context: Context) {
        runCatching { File(context.filesDir, LOG_FILE).delete() }
    }
}

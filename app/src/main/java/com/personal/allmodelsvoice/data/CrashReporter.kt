package com.personal.allmodelsvoice.data

import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Captures the last uncaught exception locally so real-device crashes can be
 * surfaced inside the app on the next launch instead of disappearing silently.
 */
object CrashReporter {
    private const val PREFS_NAME = "unscripted_diagnostics"
    private const val KEY_LAST_CRASH = "last_crash_summary"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val compact = sw.toString().lineSequence().take(12).joinToString("\n")
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_CRASH, compact)
                    .commit()
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun consumeLastCrash(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getString(KEY_LAST_CRASH, null)?.takeIf { it.isNotBlank() }
        if (value != null) {
            prefs.edit().remove(KEY_LAST_CRASH).apply()
        }
        return value
    }
}

package com.localmind.core

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date

/** Records crashes and explains why Android last stopped the app. */
object Diagnostics {

    private const val FILE = "crash.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            log(app, "Crash on thread ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
    }

    fun log(context: Context, title: String, error: Throwable) {
        try {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            val f = File(context.filesDir, FILE)
            if (f.exists() && f.length() > 20_000) f.delete()
            f.appendText("[${Date()}] $title\n${sw.toString().take(2500)}\n\n")
        } catch (t: Throwable) {
            // Logging must never fail the app.
        }
    }

    /** A short explanation of how the app last ended, if that was a problem. */
    fun lastProblem(context: Context, prefs: SharedPreferences): String? {
        try {
            val f = File(context.filesDir, FILE)
            if (f.exists()) {
                val text = f.readText()
                f.delete()
                if (text.isNotBlank()) {
                    return "The app hit an error last time:\n" + text.lines().take(5).joinToString("\n")
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val info = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return null
                if (info.timestamp <= prefs.getLong("lastExitTs", 0L)) return null
                prefs.edit().putLong("lastExitTs", info.timestamp).apply()
                return when (info.reason) {
                    ApplicationExitInfo.REASON_LOW_MEMORY ->
                        "Android closed LocalMind because the phone ran low on memory."
                    ApplicationExitInfo.REASON_CRASH_NATIVE ->
                        "The AI engine crashed (native crash), probably from memory pressure."
                    ApplicationExitInfo.REASON_CRASH -> "The app crashed."
                    ApplicationExitInfo.REASON_ANR -> "The app stopped responding."
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                        "Android closed LocalMind for using too many resources."
                    ApplicationExitInfo.REASON_SIGNALED ->
                        "The app was killed (${info.description ?: "signal " + info.status})."
                    else -> null
                }
            }
        } catch (t: Throwable) {
            // Diagnostics are best-effort.
        }
        return null
    }
}

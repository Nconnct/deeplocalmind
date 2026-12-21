package com.localmind.core

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records what the app was doing and explains why Android last stopped it.
 * The "steps" survive a crash, so the next start can show what happened just before it.
 */
object Diagnostics {

    private const val CRASH_FILE = "crash.txt"
    private const val STEPS_FILE = "steps.txt"
    @Volatile private var appContext: Context? = null

    fun install(app: Application) {
        appContext = app.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            log(app, "Crash on thread ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
    }

    /** Remembers one step ("loading model", "generating", ...) on disk. */
    fun step(message: String) {
        val ctx = appContext ?: return
        try {
            val f = File(ctx.filesDir, STEPS_FILE)
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val old = if (f.exists()) f.readLines() else emptyList()
            f.writeText((old.takeLast(59) + "$stamp $message").joinToString("\n"))
        } catch (t: Throwable) {
            // Never fail the app because of logging.
        }
    }

    /** Free memory and this app's memory use, for the step log. */
    fun memory(): String {
        fun kb(file: String, key: String): Long = try {
            File(file).useLines { lines ->
                lines.firstOrNull { it.startsWith(key) }?.filter { it.isDigit() }?.toLongOrNull() ?: 0L
            }
        } catch (e: Exception) {
            0L
        }
        val avail = kb("/proc/meminfo", "MemAvailable:") / 1024
        val rss = kb("/proc/self/status", "VmRSS:") / 1024
        return "free ${avail} MB, app ${rss} MB"
    }

    fun recentSteps(count: Int): String {
        val ctx = appContext ?: return ""
        return try {
            val f = File(ctx.filesDir, STEPS_FILE)
            if (f.exists()) f.readLines().takeLast(count).joinToString("\n") else ""
        } catch (e: Exception) {
            ""
        }
    }

    fun log(context: Context, title: String, error: Throwable) {
        try {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            val f = File(context.filesDir, CRASH_FILE)
            if (f.exists() && f.length() > 20_000) f.delete()
            f.appendText("[${Date()}] $title\n${sw.toString().take(2500)}\n\n")
        } catch (t: Throwable) {
            // Logging must never fail the app.
        }
    }

    /** A short explanation of how the app last ended, if that was a problem. */
    fun lastProblem(context: Context, prefs: SharedPreferences): String? {
        try {
            val f = File(context.filesDir, CRASH_FILE)
            if (f.exists()) {
                val text = f.readText()
                f.delete()
                if (text.isNotBlank()) {
                    return "The app hit an error:\n" + text.lines().take(6).joinToString("\n")
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val info = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return null
                if (info.timestamp <= prefs.getLong("lastExitTs", 0L)) return null
                prefs.edit().putLong("lastExitTs", info.timestamp).apply()
                val detail = info.description?.let { " ($it)" } ?: ""
                return when (info.reason) {
                    ApplicationExitInfo.REASON_LOW_MEMORY ->
                        "Android closed LocalMind because the phone ran low on memory$detail."
                    ApplicationExitInfo.REASON_CRASH_NATIVE ->
                        "The AI engine crashed (native crash)$detail."
                    ApplicationExitInfo.REASON_CRASH -> "The app crashed$detail."
                    ApplicationExitInfo.REASON_ANR -> "The app stopped responding$detail."
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                        "Android closed LocalMind for using too many resources$detail."
                    ApplicationExitInfo.REASON_SIGNALED ->
                        "The app was killed$detail (signal ${info.status})."
                    else -> null
                }
            }
        } catch (t: Throwable) {
            // Diagnostics are best-effort.
        }
        return null
    }
}

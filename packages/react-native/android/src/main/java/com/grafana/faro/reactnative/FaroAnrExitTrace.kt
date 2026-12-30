package com.grafana.faro.reactnative

import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Reads the main-thread stack of an ApplicationExitInfo `REASON_ANR` exit (Android 11+).
 *
 * [FaroCrashReporter] replays the exit as an `ANRKill` on the recovered-crash path, with the
 * session and metadata of the process that hung.
 */
internal object FaroAnrExitTrace {

    // The removed FaroAnrReporter stored the last ANR exit that it delivered here.
    private const val LEGACY_PREFS_NAME = "com.grafana.faro.anr_reporter"
    private const val LEGACY_KEY_LAST_PROCESSED_TIMESTAMP = "last_processed_anr_timestamp"

    // ART writes heap and GC details before the threads, so the main thread can start after line 200.
    private const val MAX_TRACE_LINES = 500

    /** Timestamp of the last ANR exit that an older SDK version delivered. 0 when there is none. */
    fun legacyDeliveredUntil(context: Context): Long {
        return context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(LEGACY_KEY_LAST_PROCESSED_TIMESTAMP, 0L)
    }

    /**
     * Returns the main-thread stack, or an empty string when Android recorded none. Returns null
     * when the stack is from crash teardown: then the main thread was not stuck.
     */
    fun mainThreadStack(exitInfo: ApplicationExitInfo): String? {
        val mainStack = AnrThreadDumpParser.extractMainThreadStack(readTrace(exitInfo))
        return if (AnrStackFilters.isCrashHandlerStack(mainStack)) null else mainStack
    }

    private fun readTrace(exitInfo: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ""
        }

        return try {
            val traceInputStream = exitInfo.traceInputStream ?: return ""
            BufferedReader(InputStreamReader(traceInputStream)).useLines { lines ->
                lines.take(MAX_TRACE_LINES).joinToString("\n")
            }.trim()
        } catch (_: Exception) {
            ""
        }
    }
}

/**
 * Reject watchdog snapshots taken while the process is tearing down after a crash.
 * Uses only Android framework and Faro SDK frame names.
 */
internal object AnrStackFilters {
    fun isCrashHandlerStack(stack: String): Boolean {
        val normalized = stack.lowercase()
        return normalized.contains("handleapplicationcrash") ||
            normalized.contains("killapplicationhandler") ||
            normalized.contains("farouncaughtexceptionhandler")
    }
}

package com.grafana.faro.reactnative

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONObject

/**
 * Android Crash Reporter using ApplicationExitInfo API (Android 11+).
 *
 * This class handles:
 * 1. Retrieving crash reports from previous sessions via ApplicationExitInfo
 * 2. Converting crash data to JSON format compatible with Faro
 *
 * ## Architecture
 * Android's ApplicationExitInfo API (API 30+) provides information about how
 * the app exited in previous sessions. This includes crashes, ANRs, and other
 * termination reasons.
 *
 * ## Supported Exit Reasons
 * - REASON_CRASH: Java/Kotlin exception crash
 * - REASON_CRASH_NATIVE: Native (NDK) crash
 * - REASON_ANR: The OS ended the app after an ANR, with the main-thread stack when Android recorded one
 * - REASON_LOW_MEMORY: Killed due to low memory (OS kill)
 * - REASON_EXCESSIVE_RESOURCE_USAGE: Killed due to excessive resource usage (OS kill)
 *
 * An OS kill is exported only when the app was in use: importance below IMPORTANCE_SERVICE.
 *
 * On every API level, the reports also hold the watchdog ANRs that an earlier process saved in
 * [FaroAnrCache] but did not deliver.
 *
 * ## Usage
 * This is called automatically by the CrashReportingInstrumentation in TypeScript.
 */
object FaroCrashReporter {

    private const val TAG = "FaroCrashReporter"
    private const val PREFS_NAME = "com.grafana.faro.crash_reporter"
    private const val KEY_LAST_PROCESSED_TIMESTAMP = "last_processed_timestamp"
    private const val WATCHDOG_ANR_SOURCE = "ANRTracker"

    private data class ExitGroupKey(
        val timestampMs: Long,
        val pid: Int,
        val processName: String,
    )

    private sealed interface ExportResult {
        data class Report(val json: String) : ExportResult
        data object Ignored : ExportResult
        data object Failed : ExportResult
    }

    /**
     * Persists a text tombstone backtrace for the next [REASON_CRASH_NATIVE] replay.
     *
     * Use when [ApplicationExitInfo.getTraceInputStream] is null (common on emulators)
     * and the app can capture a native backtrace immediately before a fatal native exit.
     */
    @JvmStatic
    fun cachePendingNativeCrashTrace(context: Context, trace: String) {
        FaroNativeCrashTrace.cachePendingNativeCrashTrace(context, trace)
    }

    /**
     * Gets crash reports from previous sessions as JSON strings.
     *
     * Returns a list of JSON strings, each representing a crash report.
     * The JSON format matches the iOS implementation for consistency.
     * Retrieval is non-destructive. Reports remain pending until JavaScript
     * acknowledges successful delivery or an intentional local filter.
     *
     * The reports also hold the watchdog ANRs that an earlier process saved but did not deliver.
     *
     * @param context Android context
     * @return List of crash report JSON strings, or null if there are none
     */
    @JvmOverloads
    @JvmStatic
    fun getCrashReports(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String>? {
        FaroUncaughtExceptionHandler.install(context)
        val crashReports = mutableListOf<String>()
        collectExitInfoReports(context, nowMs, crashReports)
        collectWatchdogAnrReports(context, nowMs, crashReports)
        return if (crashReports.isEmpty()) null else crashReports
    }

    private fun collectExitInfoReports(
        context: Context,
        nowMs: Long,
        crashReports: MutableList<String>,
    ) {
        // ApplicationExitInfo requires Android 11 (API 30)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return
        }

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return

        val exitInfoList = activityManager.getHistoricalProcessExitReasons(
            context.packageName,
            0, // pid 0 = all processes
            10 // max number of entries
        )

        if (exitInfoList.isEmpty()) {
            return
        }

        // Preserve the old watermark as a one-way migration boundary. New reports
        // use stable IDs and are acknowledged only after delivery.
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacyLastProcessedTimestamp = prefs.getLong(KEY_LAST_PROCESSED_TIMESTAMP, 0)
        val legacyAnrDeliveredUntil = FaroAnrExitTrace.legacyDeliveredUntil(context)

        val pendingTrace = FaroCrashTraceCache.peekPendingCrashTrace(context, nowMs)

        // Android can return multiple ApplicationExitInfo rows for one fatal exit
        // (e.g. REASON_CRASH plus a companion row with no trace). Collapse to one
        // report per process/timestamp and share the UncaughtExceptionHandler cache.
        val candidates = exitInfoList
            .filter {
                it.timestamp > legacyLastProcessedTimestamp &&
                    isReportedExitReason(it.reason) &&
                    !(it.reason == ApplicationExitInfo.REASON_ANR && it.timestamp <= legacyAnrDeliveredUntil)
            }
            .groupBy {
                ExitGroupKey(
                    timestampMs = it.timestamp,
                    pid = it.pid,
                    processName = it.processName.orEmpty(),
                )
            }
            // Android keeps old exits for days. Drop delivered ones before any trace is read, so a
            // normal launch does not reread every retained tombstone.
            .filterKeys { key ->
                !FaroCrashSessionStore.isReportAcknowledged(
                    context,
                    FaroCrashIds.reportId(
                        packageName = context.packageName,
                        timestampMs = key.timestampMs,
                        pid = key.pid,
                        processName = key.processName,
                    ),
                    nowMs,
                )
            }
            .mapValues { (_, exits) -> pickBestExitInfo(exits) }
            .entries
            .sortedBy { it.key.timestampMs }

        for ((_, exitInfo) in candidates) {
            val reportId = FaroCrashIds.reportId(
                packageName = context.packageName,
                timestampMs = exitInfo.timestamp,
                pid = exitInfo.pid,
                processName = exitInfo.processName.orEmpty(),
            )
            if (FaroCrashSessionStore.isReportAcknowledged(context, reportId, nowMs)) {
                continue
            }
            if (!isWithinReplayWindow(exitInfo.timestamp, nowMs)) {
                FaroCrashSessionStore.acknowledgeReports(
                    context = context,
                    reportIds = listOf(reportId),
                    nowMs = nowMs,
                )
                continue
            }

            val sessionContext = FaroCrashSessionStore.contextForPendingReport(context, reportId, nowMs)
                ?: FaroCrashSessionStore.findMatchingContext(
                    context = context,
                    crashTimestampMs = exitInfo.timestamp,
                    pid = exitInfo.pid,
                    processName = exitInfo.processName.orEmpty(),
                    nowMs = nowMs,
                )
            var usedPendingTrace = false

            val exportResult = exportExitInfoAsJSON(
                context = context,
                exitInfo = exitInfo,
                reportId = reportId,
                sessionContext = sessionContext,
                pendingTrace = pendingTrace,
            ) { consumed ->
                if (consumed) {
                    usedPendingTrace = true
                }
            }

            when (exportResult) {
                is ExportResult.Report -> {
                    FaroCrashSessionStore.rememberPendingReport(
                        context = context,
                        reportId = reportId,
                        crashTimestampMs = exitInfo.timestamp,
                        sessionContext = sessionContext,
                        usesPendingTrace = usedPendingTrace,
                        nowMs = nowMs,
                    )
                    crashReports.add(exportResult.json)
                }
                ExportResult.Ignored -> {
                    // Prevent intentionally filtered companion or ANR rows from
                    // being reconsidered on every subsequent app launch.
                    FaroCrashSessionStore.acknowledgeReports(
                        context = context,
                        reportIds = listOf(reportId),
                        nowMs = nowMs,
                    )
                }
                ExportResult.Failed -> Unit
            }
        }
    }

    /**
     * Replays the watchdog ANRs that an earlier process saved but did not deliver, with the session
     * of that process and the detection time. ANRInstrumentation sends those of the current process.
     */
    private fun collectWatchdogAnrReports(
        context: Context,
        nowMs: Long,
        crashReports: MutableList<String>,
    ) {
        val staleReportIds = mutableSetOf<String>()

        for (payload in FaroAnrCache.getPendingAnrs(context)) {
            val anr = try {
                JSONObject(payload)
            } catch (_: Exception) {
                continue
            }
            if (FaroAnrCache.isFromCurrentProcess(anr)) {
                continue
            }

            val reportId = watchdogAnrReportId(context, anr)
            val timestamp = anr.optLong("timestamp", 0L)
            if (FaroCrashSessionStore.isReportAcknowledged(context, reportId, nowMs) ||
                !isWithinReplayWindow(timestamp, nowMs)
            ) {
                staleReportIds.add(reportId)
                continue
            }

            val pid = anr.optInt("pid", 0)
            val processName = anr.optString("processName", "")
            val sessionContext = FaroCrashSessionStore.contextForPendingReport(context, reportId, nowMs)
                ?: FaroCrashSessionStore.findMatchingContext(
                    context = context,
                    crashTimestampMs = timestamp,
                    pid = pid,
                    processName = processName,
                    nowMs = nowMs,
                )

            val json = JSONObject()
            json.put("reportId", reportId)
            json.put("source", WATCHDOG_ANR_SOURCE)
            json.put("timestamp", timestamp)
            json.put("duration", anr.optLong("duration", 0L))
            json.put("processName", processName)
            json.put("pid", pid)
            anr.optString("stacktrace", "").trim().takeIf { it.isNotEmpty() }?.let { json.put("trace", it) }
            putSessionContext(json, sessionContext, timestamp)

            FaroCrashSessionStore.rememberPendingReport(
                context = context,
                reportId = reportId,
                crashTimestampMs = timestamp,
                sessionContext = sessionContext,
                usesPendingTrace = false,
                nowMs = nowMs,
            )
            crashReports.add(json.toString())
        }

        if (staleReportIds.isNotEmpty()) {
            FaroAnrCache.removeAnrs(context) { watchdogAnrReportId(context, it) in staleReportIds }
        }
    }

    private fun watchdogAnrReportId(context: Context, anr: JSONObject): String {
        return FaroCrashIds.watchdogAnrReportId(
            packageName = context.packageName,
            timestampMs = anr.optLong("timestamp", 0L),
            pid = anr.optInt("pid", 0),
            processName = anr.optString("processName", ""),
        )
    }

    @JvmStatic
    fun acknowledgeCrashReports(
        context: Context,
        reportIds: Collection<String>,
    ): Boolean {
        val result = FaroCrashSessionStore.acknowledgeReports(context, reportIds)
        if (!result.persisted) {
            return false
        }
        val acknowledgedIds = reportIds.toSet()
        FaroAnrCache.removeAnrs(context) { watchdogAnrReportId(context, it) in acknowledgedIds }
        if (result.clearPendingTrace) {
            FaroCrashTraceCache.clearPendingCrashTrace(context)
        }
        return true
    }

    internal fun isWithinReplayWindow(
        crashTimestampMs: Long,
        nowMs: Long,
    ): Boolean {
        if (crashTimestampMs <= 0L || crashTimestampMs > nowMs) {
            return false
        }
        return nowMs - crashTimestampMs <= FaroCrashSessionStore.MAX_CONTEXT_AGE_MS
    }

    /**
     * Prefer the row that already carries a trace stream; otherwise keep the first entry.
     */
    private fun pickBestExitInfo(exits: List<ApplicationExitInfo>): ApplicationExitInfo {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || exits.size == 1) {
            return exits.first()
        }

        return exits.maxByOrNull { exit ->
            var score = 0
            if (exit.reason == ApplicationExitInfo.REASON_CRASH) {
                score += 4
            } else if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                score += 3
            }
            val trace = readExitTrace(exit).text
            if (trace.isNotEmpty()) {
                score += 2
            }
            if (TombstoneBacktraceFormatter.looksLikeNativeBacktrace(trace)) {
                score += 3
            }
            if (hasExceptionHeader(trace)) {
                score += 2
            }
            val description = exit.description?.trim().orEmpty()
            if (description.isNotEmpty()) {
                score += 1
            }
            score
        } ?: exits.first()
    }

    /** Check if the exit reason is replayed on the next launch. */
    private fun isReportedExitReason(reason: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }

        return when (reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
            else -> false
        }
    }

    internal fun isOsKillReason(reason: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }

        return reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
            reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
    }

    /** Foreground, foreground service, visible or perceptible when the OS ended the process. */
    internal fun wasInUse(importance: Int): Boolean {
        return importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
    }

    /**
     * Convert ApplicationExitInfo to JSON string matching iOS format.
     */
    private fun exportExitInfoAsJSON(
        context: Context,
        exitInfo: ApplicationExitInfo,
        reportId: String,
        sessionContext: FaroCrashSessionStore.SessionContext?,
        pendingTrace: FaroCrashTraceCache.PendingTrace?,
        onPendingTraceUsed: (Boolean) -> Unit,
    ): ExportResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ExportResult.Failed
        }

        if (isOsKillReason(exitInfo.reason) && !wasInUse(exitInfo.importance)) {
            // A kill of a background process, such as a cached one, is the OS reclaiming resources.
            return ExportResult.Ignored
        }

        return try {
            val json = JSONObject()

            json.put("reportId", reportId)

            // Reason - maps to crash type
            json.put("reason", getReasonString(exitInfo.reason))

            // Timestamp - Unix timestamp in milliseconds
            json.put("timestamp", exitInfo.timestamp)

            // Status - exit status code
            json.put("status", exitInfo.status)

            // Description - human-readable description
            val rawDescription = exitInfo.description?.trim().orEmpty()
            val description = rawDescription.takeIf { it.isNotEmpty() && !isGenericDescription(it) }
                ?: getDefaultDescription(exitInfo.reason)
            json.put("description", description)

            // Process info
            json.put("processName", exitInfo.processName ?: "")
            json.put("pid", exitInfo.pid)

            // Importance (Android-specific)
            json.put("importance", exitInfo.importance)

            putSessionContext(json, sessionContext, exitInfo.timestamp)

            if (isOsKillReason(exitInfo.reason)) {
                // An OS kill has no trace, and it needs no description to be useful.
                return ExportResult.Report(json.toString())
            }

            if (exitInfo.reason == ApplicationExitInfo.REASON_ANR) {
                // Android can record an ANR kill without a trace, or without the main thread in it.
                // The ANR is still reported, without a stack.
                val mainStack = FaroAnrExitTrace.mainThreadStack(exitInfo) ?: return ExportResult.Ignored
                if (mainStack.isNotEmpty()) {
                    json.put("trace", mainStack)
                }
                FaroAnrCache.recordDetectionTimestamp(context, exitInfo.timestamp)
                return ExportResult.Report(json.toString())
            }

            if (isAnrTimeoutDescription(rawDescription)) {
                // A crash row that describes an ANR duplicates the REASON_ANR row.
                return ExportResult.Ignored
            }

            val parsedExitTrace = readExitTrace(exitInfo)
            val cachedTrace = cachedTraceForExit(context, exitInfo, pendingTrace)
            val trace = resolveCrashTrace(
                exitTrace = parsedExitTrace.text,
                cachedTrace = cachedTrace,
                isNativeCrash = exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE,
            )

            if (FaroAnrCache.hasNearbyAnrDetection(context, exitInfo.timestamp) &&
                trace.isEmpty() &&
                !hasMeaningfulDescription(exitInfo)
            ) {
                // Suppress empty generic crash rows that duplicate a nearby ANR report.
                // Real crashes with a trace still surface even when an ANR happened nearby.
                return ExportResult.Ignored
            }

            if (trace.isNotEmpty()) {
                if (parsedExitTrace.text.isEmpty() && cachedTrace.isNotEmpty()) {
                    onPendingTraceUsed(true)
                } else if (cachedTrace.isNotEmpty() && trace == cachedTrace) {
                    onPendingTraceUsed(true)
                }
                json.put("trace", trace)

                // The tombstone signal can be missing (skipped field, cached trace); the exit status
                // still names it for a native crash.
                val signal = parsedExitTrace.signal.trim().ifEmpty {
                    signalFromExitStatus(
                        isNativeCrash = exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE,
                        status = exitInfo.status,
                    ).orEmpty()
                }
                if (signal.isNotEmpty()) {
                    json.put("signal", signal)
                }

                if (TombstoneBacktraceFormatter.looksLikeNativeBacktrace(trace)) {
                    val preview = trace.lineSequence().firstOrNull { it.contains("#00 pc") }?.trim().orEmpty()
                    Log.i(
                        TAG,
                        "[Faro crash native] Exporting crash report with tombstone trace (${trace.lineSequence().count()} lines) preview=$preview",
                    )
                }
            } else {
                val fallbackSignal = signalFromExitStatus(
                    isNativeCrash = exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE,
                    status = exitInfo.status,
                )
                if (fallbackSignal != null) {
                    // No usable tombstone, but the exit status still names the fatal signal.
                    json.put("signal", fallbackSignal)
                    Log.w(
                        TAG,
                        "[Faro crash native] Reporting CRASH_NATIVE without tombstone trace (signal=$fallbackSignal)",
                    )
                } else if (!hasMeaningfulDescription(exitInfo)) {
                    // Skip duplicate/no-signal rows that would surface as generic "crash" in the UI.
                    return ExportResult.Ignored
                }
            }

            ExportResult.Report(json.toString())
        } catch (_: Exception) {
            ExportResult.Failed
        }
    }

    private fun putSessionContext(
        json: JSONObject,
        sessionContext: FaroCrashSessionStore.SessionContext?,
        crashTimestampMs: Long,
    ) {
        if (sessionContext == null) {
            return
        }
        json.put("sessionId", sessionContext.sessionId)
        sessionContext.isSampled?.let { json.put("isSampled", it) }
        sessionContext.appVersion?.let { json.put("appVersion", it) }
        sessionContext.appRelease?.let { json.put("appRelease", it) }
        sessionContext.appBundleId?.let { json.put("appBundleId", it) }
        putSavedMetadata(json, sessionContext, crashTimestampMs)
    }

    /**
     * Adds the metadata that the crashed process saved. A value that was not saved stays out, so the
     * JavaScript layer never substitutes the relaunch value for it.
     */
    private fun putSavedMetadata(
        json: JSONObject,
        sessionContext: FaroCrashSessionStore.SessionContext,
        crashTimestampMs: Long,
    ) {
        sessionContext.metaJson?.let { json.put("meta", JSONObject(it)) }
        sessionContext.dynamicStateForCrashAt(crashTimestampMs)?.let { json.put("dynamicDeviceState", JSONObject(it)) }
    }

    private fun cachedTraceForExit(
        context: Context,
        exitInfo: ApplicationExitInfo,
        pendingTrace: FaroCrashTraceCache.PendingTrace?,
    ): String {
        val cached = FaroCrashTraceCache.traceForExitTimestamp(context, pendingTrace, exitInfo.timestamp)
        if (cached.isEmpty()) {
            return ""
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        ) {
            cached.takeIf { TombstoneBacktraceFormatter.looksLikeNativeBacktrace(it) }.orEmpty()
        } else {
            cached
        }
    }

    /**
     * ApplicationExitInfo traces on emulators often contain only "at …" frame lines.
     * UncaughtExceptionHandler cache includes the exception class + message header
     * required for plugin titles (e.g. java.lang.NullPointerException).
     */
    private fun resolveCrashTrace(
        exitTrace: String,
        cachedTrace: String,
        isNativeCrash: Boolean,
    ): String {
        val exit = exitTrace.trim()
        val cached = cachedTrace.trim()

        if (isNativeCrash) {
            if (TombstoneBacktraceFormatter.looksLikeNativeBacktrace(exit)) {
                return exit
            }
            if (TombstoneBacktraceFormatter.looksLikeNativeBacktrace(cached)) {
                return cached
            }
            return exit.ifEmpty { cached }
        }

        if (exit.isEmpty()) {
            return cached
        }
        if (cached.isEmpty()) {
            return exit
        }

        val exitHasHeader = hasExceptionHeader(exit)
        val cachedHasHeader = hasExceptionHeader(cached)

        return when {
            cachedHasHeader && !exitHasHeader -> cached
            exitHasHeader && !cachedHasHeader -> exit
            cached.length > exit.length -> cached
            else -> exit
        }
    }

    private val signalNames = mapOf(
        1 to "SIGHUP",
        2 to "SIGINT",
        3 to "SIGQUIT",
        4 to "SIGILL",
        5 to "SIGTRAP",
        6 to "SIGABRT",
        7 to "SIGBUS",
        8 to "SIGFPE",
        9 to "SIGKILL",
        10 to "SIGUSR1",
        11 to "SIGSEGV",
        12 to "SIGUSR2",
        13 to "SIGPIPE",
        14 to "SIGALRM",
        15 to "SIGTERM",
        16 to "SIGSTKFLT",
        31 to "SIGSYS",
    )

    /**
     * Signal label for a native crash from its exit status, in the tombstone format
     * (`SIGSEGV (11)`). For REASON_CRASH_NATIVE, [ApplicationExitInfo.getStatus] is the signal
     * number. Returns null when the exit is not a native crash or carries no signal.
     */
    internal fun signalFromExitStatus(isNativeCrash: Boolean, status: Int): String? {
        if (!isNativeCrash || status !in 1..64) {
            return null
        }
        return "${signalNames[status] ?: "SIG$status"} ($status)"
    }

    private fun readExitTrace(exitInfo: ApplicationExitInfo): ApplicationExitTraceReader.ParsedExitTrace {
        return ApplicationExitTraceReader.read(exitInfo)
    }

    private fun isAnrTimeoutDescription(description: String): Boolean {
        val normalized = description.trim().lowercase()
        if (normalized.isEmpty()) {
            return false
        }
        return normalized.contains("input dispatching timed out") ||
            normalized.contains("not responding") ||
            normalized.contains("application not responding")
    }

    private fun hasExceptionHeader(trace: String): Boolean {
        return trace.lineSequence().any { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() &&
                !trimmed.startsWith("at ") &&
                !trimmed.startsWith("#") &&
                trimmed.contains('.') &&
                !trimmed.startsWith("Caused by:")
        }
    }

    private fun isGenericDescription(description: String): Boolean {
        val normalized = description.trim().lowercase()
        return normalized in setOf(
            "crash",
            "native crash",
            "application crash",
            "application crash (java/kotlin)",
            "application crash (native)",
        )
    }

    private fun hasMeaningfulDescription(exitInfo: ApplicationExitInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }

        val description = exitInfo.description?.trim().orEmpty()
        if (description.isEmpty()) {
            return false
        }

        return !isGenericDescription(description)
    }

    /**
     * Get human-readable reason string from exit reason code.
     */
    private fun getReasonString(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "UNKNOWN"
        }

        return when (reason) {
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            else -> "UNKNOWN"
        }
    }

    /**
     * Get default description for exit reason.
     */
    private fun getDefaultDescription(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Application crash"
        }

        return when (reason) {
            ApplicationExitInfo.REASON_CRASH -> "Application crash (Java/Kotlin)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Application crash (Native)"
            ApplicationExitInfo.REASON_ANR -> "Application Not Responding"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Application terminated due to low memory"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Application terminated due to excessive resource usage"
            else -> "Application crash"
        }
    }
}

package com.grafana.faro.reactnative

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.InputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/** Native crash export through [FaroCrashReporter.getCrashReports] with Robolectric exit infos. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class FaroCrashReporterExitInfoTest {

    private lateinit var context: Context
    private val nowMs = System.currentTimeMillis()
    private val crashTimestampMs = nowMs - 60_000L
    private val pid = 4321

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun reportsANativeCrashWhoseTombstoneIsLargerThan512KiB() {
        val tombstone = TombstoneFixtures.largeTombstone().toByteArray()
        assertTrue(tombstone.size > 512 * 1024)
        addNativeExit(status = 11, trace = ByteArrayInputStream(tombstone))

        val report = singleReport()

        assertEquals("CRASH_NATIVE", report.getString("reason"))
        assertEquals("SIGSEGV (11)", report.getString("signal"))
        assertTrue(report.getString("trace").contains("#00 pc 0000000000001234  /data/app/lib/arm64-v8a/libcrash.so"))
    }

    @Test
    fun takesTheSignalFromTheExitStatusWhenTheTombstoneHasNone() {
        val tombstone = TombstoneFixtures.largeTombstone().toBuilder().clearSignalInfo().build().toByteArray()
        addNativeExit(status = 11, trace = ByteArrayInputStream(tombstone))

        val report = singleReport()

        assertEquals("SIGSEGV (11)", report.getString("signal"))
        assertTrue(report.getString("trace").contains("libcrash.so"))
    }

    @Test
    fun reportsATraceLessNativeCrashWithTheSignalFromTheExitStatus() {
        addNativeExit(status = 11, trace = null)

        val report = singleReport()

        assertEquals("CRASH_NATIVE", report.getString("reason"))
        assertEquals("SIGSEGV (11)", report.getString("signal"))
        assertFalse(report.has("trace"))
    }

    @Test
    fun reportsTheSignalWhenReadingTheTraceRunsOutOfMemory() {
        val throwing = object : InputStream() {
            override fun read(): Int = throw OutOfMemoryError("test")
        }
        addNativeExit(status = 11, trace = throwing)

        val report = singleReport()

        assertEquals("SIGSEGV (11)", report.getString("signal"))
        assertFalse(report.has("trace"))
    }

    @Test
    fun skipsATraceLessNativeCrashWithoutASignal() {
        addNativeExit(status = 0, trace = null)

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
    }

    @Test
    fun doesNotReadTheTraceOfAnAlreadyDeliveredCrash() {
        // Two rows for one crash, as Android sometimes records: picking between them reads traces.
        val trace = CountingInputStream(ByteArrayInputStream(TombstoneFixtures.largeTombstone().toByteArray()))
        val companionTrace = CountingInputStream(ByteArrayInputStream(TombstoneFixtures.largeTombstone().toByteArray()))
        addNativeExit(status = 11, trace = trace)
        addNativeExit(status = 11, trace = companionTrace)
        val reportId = FaroCrashIds.reportId(
            packageName = context.packageName,
            timestampMs = crashTimestampMs,
            pid = pid,
            processName = context.packageName,
        )
        FaroCrashSessionStore.acknowledgeReports(context, listOf(reportId), nowMs)

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
        assertEquals(0L, trace.bytesRead + companionTrace.bytesRead)
    }

    @Test
    fun reportsALowMemoryKillOfAnAppInUseWithoutATraceOrDescription() {
        addOsKillExit(
            reason = ApplicationExitInfo.REASON_LOW_MEMORY,
            importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
        )

        val report = singleReport()

        assertEquals("LOW_MEMORY", report.getString("reason"))
        assertEquals(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, report.getInt("importance"))
        assertFalse(report.has("trace"))
    }

    @Test
    fun reportsAnExcessiveResourceUsageKillOfAPerceptibleApp() {
        addOsKillExit(
            reason = ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
        )

        assertEquals("EXCESSIVE_RESOURCE_USAGE", singleReport().getString("reason"))
    }

    @Test
    fun skipsAndAcknowledgesAnOsKillOfAnAppThatWasNotInUse() {
        for (reason in listOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)) {
            for (importance in listOf(
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE,
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            )) {
                val timestamp = crashTimestampMs - reason * 1_000L - importance
                // A description would make the exit reportable if importance were not checked.
                addOsKillExit(reason = reason, importance = importance, timestamp = timestamp, description = "low memory")
            }
        }

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
        val reportId = FaroCrashIds.reportId(
            packageName = context.packageName,
            timestampMs = crashTimestampMs - ApplicationExitInfo.REASON_LOW_MEMORY * 1_000L -
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            pid = pid,
            processName = context.packageName,
        )
        assertTrue(FaroCrashSessionStore.isReportAcknowledged(context, reportId, nowMs))
    }

    @Test
    fun reportsAnAnrExitWithoutATrace() {
        addAnrExit(trace = null)

        val report = singleReport()

        assertEquals("ANR", report.getString("reason"))
        assertEquals(crashTimestampMs, report.getLong("timestamp"))
        assertFalse(report.has("trace"))
    }

    @Test
    fun reportsAnAnrExitWhoseTraceHasNoStackFrames() {
        addAnrExit(trace = "----- pid 4321 at 2026-12-18 10:00:00 -----\nCmd line: com.example")

        assertFalse(singleReport().has("trace"))
    }

    @Test
    fun reportsTheMainThreadStackOfAnAnrExit() {
        addAnrExit(
            trace = """
                "main" prio=5 tid=1 Blocked
                  at com.example.MainActivity.block(MainActivity.kt:42)
                "ReferenceQueueDaemon" prio=5 tid=6 Waiting
                  at java.lang.Object.wait(Native method)
            """.trimIndent(),
            description = "Input dispatching timed out",
        )

        val report = singleReport()
        val stack = report.getString("trace")

        assertTrue(stack.contains("com.example.MainActivity.block(MainActivity.kt:42)"))
        assertFalse(stack.contains("ReferenceQueueDaemon"))
        assertEquals("Input dispatching timed out", report.getString("description"))
    }

    @Test
    fun reportsAnAnrExitWithTheSessionOfTheProcessThatHung() {
        FaroCrashSessionStore.recordSessionContext(
            context = context,
            sessionId = "hung-session",
            activatedAtMs = crashTimestampMs - 1_000L,
            isSampled = true,
            appVersion = "1.2.3",
            appRelease = null,
            appBundleId = null,
            nowMs = crashTimestampMs - 1_000L,
            pid = pid,
            processName = context.packageName,
        )
        addAnrExit(trace = null)

        val report = singleReport()

        assertEquals("hung-session", report.getString("sessionId"))
        assertEquals("1.2.3", report.getString("appVersion"))
        assertTrue(report.getString("reportId").isNotEmpty())
    }

    @Test
    fun skipsAndAcknowledgesAnAnrExitWhoseMainThreadIsInTheCrashHandler() {
        addAnrExit(
            trace = """
                "main" prio=5 tid=1 Blocked
                  at com.grafana.faro.reactnative.FaroUncaughtExceptionHandler.uncaughtException(FaroUncaughtExceptionHandler.kt:10)
            """.trimIndent(),
        )

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
        assertTrue(FaroCrashSessionStore.isReportAcknowledged(context, reportId(crashTimestampMs), nowMs))
    }

    @Test
    fun skipsAnAnrExitThatAnOlderVersionAlreadyDelivered() {
        context.getSharedPreferences("com.grafana.faro.anr_reporter", Context.MODE_PRIVATE)
            .edit()
            .putLong("last_processed_anr_timestamp", crashTimestampMs)
            .commit()
        addAnrExit(trace = null)
        addAnrExit(trace = null, timestamp = crashTimestampMs + 1_000L)

        assertEquals(crashTimestampMs + 1_000L, singleReport().getLong("timestamp"))
    }

    private fun addAnrExit(
        trace: String?,
        timestamp: Long = crashTimestampMs,
        description: String? = null,
    ) {
        val builder = ApplicationExitInfoBuilder.newBuilder()
            .setReason(ApplicationExitInfo.REASON_ANR)
            .setTimestamp(timestamp)
            .setPid(pid)
            .setProcessName(context.packageName)
        if (trace != null) {
            builder.setTraceInputStream(ByteArrayInputStream(trace.toByteArray()))
        }
        if (description != null) {
            builder.setDescription(description)
        }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(activityManager).addApplicationExitInfo(builder.build())
    }

    private fun reportId(timestampMs: Long): String = FaroCrashIds.reportId(
        packageName = context.packageName,
        timestampMs = timestampMs,
        pid = pid,
        processName = context.packageName,
    )

    private fun addOsKillExit(
        reason: Int,
        importance: Int,
        timestamp: Long = crashTimestampMs,
        description: String? = null,
    ) {
        val builder = ApplicationExitInfoBuilder.newBuilder()
            .setReason(reason)
            .setImportance(importance)
            .setTimestamp(timestamp)
            .setPid(pid)
            .setProcessName(context.packageName)
        if (description != null) {
            builder.setDescription(description)
        }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(activityManager).addApplicationExitInfo(builder.build())
    }

    private fun addNativeExit(status: Int, trace: InputStream?) {
        val builder = ApplicationExitInfoBuilder.newBuilder()
            .setReason(ApplicationExitInfo.REASON_CRASH_NATIVE)
            .setStatus(status)
            .setTimestamp(crashTimestampMs)
            .setPid(pid)
            .setProcessName(context.packageName)
        if (trace != null) {
            builder.setTraceInputStream(trace)
        }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(activityManager).addApplicationExitInfo(builder.build())
    }

    private fun singleReport(): JSONObject {
        val reports = FaroCrashReporter.getCrashReports(context, nowMs)
        assertNotNull(reports)
        assertEquals(1, reports!!.size)
        return JSONObject(reports.first())
    }

    private class CountingInputStream(input: InputStream) : java.io.FilterInputStream(input) {
        var bytesRead = 0L

        override fun read(): Int = super.read().also { if (it >= 0) bytesRead++ }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) bytesRead += it }
    }
}

package com.grafana.faro.reactnative

import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.annotation.Config

/** Replay of watchdog ANRs that an earlier process saved in [FaroAnrCache] but did not deliver. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class FaroCrashReporterWatchdogAnrTest {

    private lateinit var context: Context
    private val nowMs = System.currentTimeMillis()
    private val detectedAtMs = nowMs - 60_000L
    private val earlierPid = Process.myPid() + 1
    private val stack = "    at com.example.MainActivity.block(MainActivity.kt:42)\n"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun reportsAWatchdogAnrOfAnEarlierProcessWithThatProcessSession() {
        recordEarlierSession()
        saveAnr(pid = earlierPid)

        val report = singleReport()

        assertEquals("ANRTracker", report.getString("source"))
        assertEquals(detectedAtMs, report.getLong("timestamp"))
        assertEquals(5000L, report.getLong("duration"))
        assertEquals(earlierPid, report.getInt("pid"))
        assertEquals(stack.trim(), report.getString("trace"))
        assertEquals("earlier-session", report.getString("sessionId"))
        assertEquals("1.2.3", report.getString("appVersion"))
        assertFalse(report.has("reason"))
    }

    @Test
    fun leavesTheWatchdogAnrsOfTheCurrentProcessToAnrInstrumentation() {
        saveAnr(pid = Process.myPid(), processStartMs = FaroCrashSessionStore.currentProcessStartMs)

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
        assertEquals(1, FaroAnrCache.getCurrentProcessAnrs(context).size)
    }

    @Test
    fun treatsAReusedPidWithAnotherStartTimeAsAnEarlierProcess() {
        saveAnr(pid = Process.myPid(), processStartMs = FaroCrashSessionStore.currentProcessStartMs - 1)

        assertEquals(Process.myPid(), singleReport().getInt("pid"))
        assertTrue(FaroAnrCache.getCurrentProcessAnrs(context).isEmpty())
    }

    @Test
    fun reportsAWatchdogAnrSavedByAnOlderVersionWithoutASession() {
        FaroAnrCache.savePendingAnr(
            context,
            JSONObject()
                .put("type", "ANR")
                .put("timestamp", detectedAtMs)
                .put("stacktrace", stack)
                .put("duration", 5000)
                .toString(),
        )

        val report = singleReport()

        assertFalse(report.has("sessionId"))
        assertTrue(FaroAnrCache.getCurrentProcessAnrs(context).isEmpty())
    }

    @Test
    fun removesTheWatchdogAnrFromTheCacheWhenItIsAcknowledged() {
        saveAnr(pid = earlierPid)
        val reportId = singleReport().getString("reportId")

        assertTrue(FaroCrashReporter.acknowledgeCrashReports(context, listOf(reportId)))

        assertTrue(FaroAnrCache.getPendingAnrs(context).isEmpty())
        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
    }

    @Test
    fun removesAWatchdogAnrOlderThanTheReplayWindowWithoutReportingIt() {
        saveAnr(pid = earlierPid, timestamp = nowMs - FaroCrashSessionStore.MAX_CONTEXT_AGE_MS - 1)

        assertNull(FaroCrashReporter.getCrashReports(context, nowMs))
        assertTrue(FaroAnrCache.getPendingAnrs(context).isEmpty())
    }

    private fun recordEarlierSession() {
        assertTrue(
            FaroCrashSessionStore.recordSessionContext(
                context = context,
                sessionId = "earlier-session",
                activatedAtMs = detectedAtMs - 1_000L,
                isSampled = true,
                appVersion = "1.2.3",
                appRelease = null,
                appBundleId = null,
                nowMs = detectedAtMs - 1_000L,
                pid = earlierPid,
                processName = context.packageName,
                processStartMs = detectedAtMs - 2_000L,
            ),
        )
    }

    private fun saveAnr(
        pid: Int,
        processStartMs: Long = detectedAtMs - 2_000L,
        timestamp: Long = detectedAtMs,
    ) {
        FaroAnrCache.savePendingAnr(
            context,
            JSONObject()
                .put("type", "ANR")
                .put("timestamp", timestamp)
                .put("stacktrace", stack)
                .put("duration", 5000)
                .put("source", "ANRTracker")
                .put("pid", pid)
                .put("processStartMs", processStartMs)
                .put("processName", context.packageName)
                .toString(),
        )
    }

    private fun singleReport(): JSONObject {
        val reports = FaroCrashReporter.getCrashReports(context, nowMs)
        assertNotNull(reports)
        assertEquals(1, reports!!.size)
        return JSONObject(reports.first())
    }
}

/** Saved watchdog ANRs are replayed before Android 11 too, where ApplicationExitInfo is missing. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [29])
class FaroCrashReporterWatchdogAnrBelowApi30Test {

    @Test
    fun reportsAWatchdogAnrOfAnEarlierProcess() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FaroAnrCache.savePendingAnr(
            context,
            JSONObject()
                .put("type", "ANR")
                .put("timestamp", System.currentTimeMillis() - 60_000L)
                .put("stacktrace", "    at com.example.MainActivity.block(MainActivity.kt:42)\n")
                .put("pid", Process.myPid() + 1)
                .toString(),
        )

        val reports = FaroCrashReporter.getCrashReports(context)

        assertEquals(1, reports?.size)
    }
}

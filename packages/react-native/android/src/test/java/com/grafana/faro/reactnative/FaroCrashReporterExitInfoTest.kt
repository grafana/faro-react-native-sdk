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

package com.grafana.faro.reactnative

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import com.facebook.react.bridge.ReactApplicationContext
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.FrameMetricsBuilder
import org.robolectric.util.ReflectionHelpers

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidFrameVisitsTest {
    private fun context(): ReactApplicationContext {
        // RN 0.74 has a concrete application context. Newer versions use BridgeReactContext.
        val base = ReactApplicationContext::class.java
        val type = if (Modifier.isAbstract(base.modifiers)) {
            Class.forName("com.facebook.react.bridge.BridgeReactContext").asSubclass(base)
        } else {
            base
        }
        return type.getConstructor(Context::class.java).newInstance(RuntimeEnvironment.getApplication())
    }

    private fun hardwareActivity() = Robolectric.buildActivity(Activity::class.java).setup().also {
        // Robolectric can deliver synthetic FrameMetrics, but its decor defaults to software rendering.
        val attachInfo = ReflectionHelpers.getField<Any>(it.get().window.decorView, "mAttachInfo")
        ReflectionHelpers.setField(attachInfo, "mHardwareAccelerated", true)
    }

    private fun withSurface(test: (ReactApplicationContext, ActivityController<Activity>) -> Unit) {
        val context = context()
        val activity = hardwareActivity()
        try {
            context.onHostResume(activity.get())
            assertTrue(AndroidFrameVisits.start(context, "owner"))
            shadowOf(Looper.getMainLooper()).idle()
            activity.windowFocusChanged(true)
            reportFrame(activity.get())
            test(context, activity)
        } finally {
            AndroidFrameVisits.stop(context)
            shadowOf(Looper.getMainLooper()).idle()
            activity.pause().stop().destroy()
        }
    }

    private fun visitWithFrame(context: ReactApplicationContext, activity: Activity, visit: String): FrameMetrics {
        assertTrue(AndroidFrameVisits.visit(context, "owner", visit))
        return reportFrame(activity)
    }

    private fun reportFrame(activity: Activity): FrameMetrics {
        val start = System.nanoTime()
        SystemClock.sleep(1)
        val frame = FrameMetricsBuilder()
            .setMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP, start)
            .setMetric(FrameMetrics.VSYNC_TIMESTAMP, start)
            .setMetric(FrameMetrics.ANIMATION_DURATION, 1)
            .build()
        shadowOf(activity.window).reportOnFrameMetricsAvailable(frame)
        return frame
    }

    @Test fun staleRuntimeAndProducerCannotChangeOrStopTheReplacement() {
        val a = context()
        val b = context()
        try {
            assertTrue(AndroidFrameVisits.start(a, "old"))
            assertTrue(AndroidFrameVisits.start(a, "new"))
            assertFalse(AndroidFrameVisits.visit(a, "old", "stale-visit"))
            assertFalse(AndroidFrameVisits.stop(a, "old"))
            assertTrue(AndroidFrameVisits.start(b, "new"))
            assertFalse(AndroidFrameVisits.stop(a))
            assertFalse(AndroidFrameVisits.visit(a, "new", "stale-runtime"))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(AndroidFrameVisits.visit(b, "new", "active"))
            assertTrue(AndroidFrameVisits.drain(b, "new").isEmpty())
            assertTrue(AndroidFrameVisits.stop(b, "new"))
            assertFalse(AndroidFrameVisits.visit(b, "new", "after-stop"))
        } finally {
            AndroidFrameVisits.stop(b)
            AndroidFrameVisits.stop(a)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test @Config(sdk = [24, 25])
    fun apiWithoutIntendedVsyncCannotReportCoverage() {
        val context = context()
        assertFalse(AndroidFrameVisits.start(context, "owner"))
        assertFalse(AndroidFrameVisits.visit(context, "owner", "visit"))
        assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
    }

    @Test @Config(sdk = [35])
    fun focusCallbackRetainedByAnOldWindowCannotDiscardAReplacementWindow() = withSurface { context, a ->
        val b = hardwareActivity()
        try {
            val source = ReflectionHelpers.getStaticField<Any>(AndroidFrameVisits::class.java, "source")
            fun focus() = ReflectionHelpers.getField<ViewTreeObserver.OnWindowFocusChangeListener>(source, "focusListener")
            val stale = focus()
            visitWithFrame(context, a.get(), "Catalog")
            visitWithFrame(context, a.get(), "first tail")
            context.onHostPause()
            context.onHostResume(b.get())
            b.windowFocusChanged(true)
            assertNotSame(stale, focus())
            reportFrame(b.get())
            visitWithFrame(context, b.get(), "Details")
            stale.onWindowFocusChanged(false)
            visitWithFrame(context, b.get(), "second tail")
            b.windowFocusChanged(false)
            assertEquals(listOf("Catalog", "Details"), AndroidFrameVisits.drain(context, "owner").map { it.visitId })
            assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
        } finally {
            b.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [35])
    fun visitRequestedBeforeListenerAttachmentCannotClaimFullCoverage() = withSurface { context, activity ->
        AndroidFrameVisits.stop(context, "owner")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(AndroidFrameVisits.start(context, "owner"))
        assertTrue(AndroidFrameVisits.visit(context, "owner", "Landing"))
        // A busy first draw delays registration. Android need not replay it to a new listener.
        SystemClock.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        visitWithFrame(context, activity.get(), "Landing")
        visitWithFrame(context, activity.get(), "Catalog")
        visitWithFrame(context, activity.get(), "Details")

        val report = AndroidFrameVisits.drain(context, "owner").single()
        assertEquals("Catalog", report.visitId)
        assertEquals(1, report.total)
        assertEquals(0, report.slow.count)
        assertEquals(0, report.frozen.count)
    }

    @Test @Config(sdk = [35])
    fun focusLossKeepsOnlyReportsVerifiedBeforeTheListenerWasRemoved() = withSurface { context, activity ->
        visitWithFrame(context, activity.get(), "Catalog")
        visitWithFrame(context, activity.get(), "Details")
        assertTrue(AndroidFrameVisits.visit(context, "owner", "Cart"))
        activity.windowFocusChanged(false)
        // Details is closed, but no UI frame from Cart had confirmed it before focus was lost.
        visitWithFrame(context, activity.get(), "Cart")
        assertEquals(listOf("Catalog"), AndroidFrameVisits.drain(context, "owner").map { it.visitId })
        assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
    }

    @Test @Config(sdk = [35])
    fun lateFrameOnReplacementListenerRetractsOverlappingVisit() = withSurface { context, activity ->
        val late = queueVisitsBeforeFocusLoss(context, activity)
        activity.windowFocusChanged(true)
        shadowOf(activity.get().window).reportOnFrameMetricsAvailable(late)

        assertEquals(listOf("earlier"), AndroidFrameVisits.drain(context, "owner").map { it.visitId })
    }

    @Test @Config(sdk = [35])
    fun callbackQueuedBeforeFocusLossCannotEraseANewerVisit() = withSurface { context, activity ->
        val source = ReflectionHelpers.getStaticField<Any>(AndroidFrameVisits::class.java, "source")
        val old = ReflectionHelpers.getField<Window.OnFrameMetricsAvailableListener>(source, "listener")
        val late = queueVisitsBeforeFocusLoss(context, activity)
        activity.windowFocusChanged(true)
        reportFrame(activity.get())
        visitWithFrame(context, activity.get(), "newer")
        visitWithFrame(context, activity.get(), "new tail")
        activity.windowFocusChanged(false)
        old.onFrameMetricsAvailable(activity.get().window, late, 0)

        assertEquals(listOf("earlier", "newer"), AndroidFrameVisits.drain(context, "owner").map { it.visitId })
        assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
    }

    private fun queueVisitsBeforeFocusLoss(
        context: ReactApplicationContext,
        activity: ActivityController<Activity>,
    ): FrameMetrics {
        visitWithFrame(context, activity.get(), "earlier")
        visitWithFrame(context, activity.get(), "affected")
        // This slow frame belongs to "affected", but its callback arrives after focus loss.
        val start = System.nanoTime()
        // Robolectric's SystemClock.sleep does not advance System.nanoTime().
        Thread.sleep(20)
        val late = FrameMetricsBuilder()
            .setMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP, start)
            .setMetric(FrameMetrics.VSYNC_TIMESTAMP, start)
            .setMetric(FrameMetrics.ANIMATION_DURATION, 18_000_000)
            .build()
        assertEquals(18_000_000L, late.getMetric(FrameMetrics.TOTAL_DURATION))
        assertEquals(start, late.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP))
        assertTrue(System.nanoTime() - start >= late.getMetric(FrameMetrics.TOTAL_DURATION))
        visitWithFrame(context, activity.get(), "tail")
        activity.windowFocusChanged(false)
        return late
    }

    @Test @Config(sdk = [35])
    fun activeAndDetachedRegistrationsShareOneBoundInCaptureOrder() = withSurface { context, activity ->
        repeat(2) { registration ->
            repeat(40) { visitWithFrame(context, activity.get(), "visit${registration * 40 + it}") }
            visitWithFrame(context, activity.get(), "tail")
            if (registration == 0) {
                activity.windowFocusChanged(false)
                activity.windowFocusChanged(true)
                reportFrame(activity.get())
            }
        }
        assertEquals((16 until 80).map { "visit$it" }, AndroidFrameVisits.drain(context, "owner").map { it.visitId })
        activity.windowFocusChanged(false)
        assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
    }

    @Test @Config(sdk = [35])
    fun duplicateCallbackKeepsVerifiedReportsAcrossReregistration() = withSurface { context, activity ->
        visitWithFrame(context, activity.get(), "verified")
        visitWithFrame(context, activity.get(), "tail")
        activity.windowFocusChanged(false)
        activity.windowFocusChanged(true)
        reportFrame(activity.get())
        visitWithFrame(context, activity.get(), "before duplicate")
        val duplicate = visitWithFrame(context, activity.get(), "unfinished tail")
        shadowOf(activity.get().window).reportOnFrameMetricsAvailable(duplicate)
        assertTrue(AndroidFrameVisits.visit(context, "owner", "during restart"))
        shadowOf(Looper.getMainLooper()).idle()
        // This visit began on the failed stream. Only the next visit is fully observed.
        visitWithFrame(context, activity.get(), "during restart")
        visitWithFrame(context, activity.get(), "recovered")
        visitWithFrame(context, activity.get(), "next")
        assertEquals(listOf("verified", "before duplicate", "recovered"), AndroidFrameVisits.drain(context, "owner").map { it.visitId })
        assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
    }

    @Test @Config(sdk = [35])
    fun retainedReportsDoNotSurviveStopOrProducerReplacement() = withSurface { context, activity ->
        for (stop in listOf(true, false)) {
            activity.windowFocusChanged(true)
            visitWithFrame(context, activity.get(), "private")
            visitWithFrame(context, activity.get(), "tail")
            activity.windowFocusChanged(false)
            if (stop) assertTrue(AndroidFrameVisits.stop(context, "owner"))
            val next = if (stop) "owner" else "replacement"
            assertTrue(AndroidFrameVisits.start(context, next))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
            assertTrue(AndroidFrameVisits.drain(context, next).isEmpty())
        }
    }
}

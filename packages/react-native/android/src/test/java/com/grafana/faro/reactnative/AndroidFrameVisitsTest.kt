package com.grafana.faro.reactnative

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.ViewTreeObserver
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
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
    fun focusCallbackRetainedByAnOldWindowCannotDiscardAReplacementWindow() {
        val context = context()
        val a = Robolectric.buildActivity(Activity::class.java).setup()
        val b = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            context.onHostResume(a.get())
            AndroidFrameVisits.start(context, "owner")
            shadowOf(Looper.getMainLooper()).idle()
            val source = ReflectionHelpers.getStaticField<Any>(AndroidFrameVisits::class.java, "source")
            fun focus() = ReflectionHelpers.getField<ViewTreeObserver.OnWindowFocusChangeListener>(source, "focusListener")
            val stale = focus()
            context.onHostPause()
            context.onHostResume(b.get())
            val current = focus()
            assertNotSame(stale, current)
            // Robolectric has no hardware renderer. Insert a completed window at its listener seam.
            fun pending() = FrameVisitWindows().apply {
                visit("captured", 0, 0)
                frame(1, 2, 0, true, 3, 0)
                visit("next", 10, 0)
                frame(11, 2, 0, true, 13, 0)
            }
            ReflectionHelpers.setField(source, "windows", pending())
            stale.onWindowFocusChanged(false)
            assertEquals("captured", AndroidFrameVisits.drain(context, "owner").single().visitId)
            ReflectionHelpers.setField(source, "windows", pending())
            current.onWindowFocusChanged(false)
            assertTrue(AndroidFrameVisits.drain(context, "owner").isEmpty())
        } finally {
            AndroidFrameVisits.stop(context)
            shadowOf(Looper.getMainLooper()).idle()
            a.pause().stop().destroy()
            b.pause().stop().destroy()
        }
    }
}

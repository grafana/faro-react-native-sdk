package com.grafana.faro.reactnative

import android.app.Activity
import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Registration from the native module, as when the provider is removed from the manifest. */
@RunWith(RobolectricTestRunner::class)
// Activity controllers need SDK 35 here, as in AndroidFrameVisitsTest.
@Config(manifest = Config.NONE, sdk = [35])
class FaroAppLifecycleTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val states = mutableListOf<String>()

    @Before
    fun setUp() {
        // Robolectric reports this process with foreground importance, as when an activity is started.
        FaroAppLifecycle.resetForTest()
    }

    @After
    fun tearDown() {
        FaroAppLifecycle.resetForTest()
    }

    private fun registerWithoutCurrentActivity() {
        FaroAppLifecycle.register(app, currentActivity = null)
        FaroAppLifecycle.attach(this) { states += it.state }
    }

    @Test
    fun lateRegistration_closingAnActivityOverTheMissedOneIsNotBackground() {
        val main = Robolectric.buildActivity(Activity::class.java).setup()
        registerWithoutCurrentActivity()

        // A translucent or dialog activity opens over the first one, which pauses but stays started.
        main.pause()
        val dialog = Robolectric.buildActivity(Activity::class.java).setup()
        // It closes, and the first one resumes.
        dialog.pause()
        main.resume()
        dialog.stop().destroy()

        assertEquals(listOf("foreground"), states)

        main.pause().stop()

        assertEquals(listOf("foreground", "background"), states)
    }

    @Test
    fun lateRegistration_closingAnActivityThatWasAlreadyOpenIsNotBackground() {
        val main = Robolectric.buildActivity(Activity::class.java).setup()
        main.pause()
        val dialog = Robolectric.buildActivity(Activity::class.java).setup()
        // Both are started when the module registers.
        registerWithoutCurrentActivity()

        dialog.pause()
        main.resume()
        dialog.stop().destroy()

        assertEquals(listOf("foreground"), states)

        main.pause().stop()

        assertEquals(listOf("foreground", "background"), states)
    }

    @Test
    fun lateRegistration_anOpaqueActivityOverTheMissedOneIsNotAChange() {
        val main = Robolectric.buildActivity(Activity::class.java).setup()
        registerWithoutCurrentActivity()

        main.pause()
        val detail = Robolectric.buildActivity(Activity::class.java).setup()
        main.stop()
        detail.pause()
        main.restart().start().resume()
        detail.stop().destroy()

        assertEquals(listOf("foreground"), states)

        main.pause().stop()

        assertEquals(listOf("foreground", "background"), states)
    }
}

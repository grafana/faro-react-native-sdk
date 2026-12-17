package com.grafana.faro.reactnative

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLifecycleTrackerTest {
    private val emitted = mutableListOf<AppLifecycleChange>()
    private var now = 1_000.0
    private val tracker = AppLifecycleTracker(clock = { now }, emit = { emitted += it })

    private fun states() = emitted.map { it.state }

    @Test
    fun coldStart_startsCreatedThenForeground() {
        tracker.start(atProcessStart = true)
        now = 1_250.0
        tracker.onActivityStarted("main")

        assertEquals(listOf("created", "foreground"), states())
        assertEquals(listOf(1_000.0, 1_250.0), emitted.map { it.timestampMs })
    }

    @Test
    fun homeAndBack_sendsBackgroundThenForeground() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStarted("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)
        tracker.onActivityStarted("main")

        assertEquals(listOf("created", "foreground", "background", "foreground"), states())
    }

    @Test
    fun rotation_isNotAChange() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStarted("old")
        tracker.onActivityStopped("old", isChangingConfigurations = true)
        tracker.onActivityStarted("new")

        assertEquals(listOf("created", "foreground"), states())
        assertEquals("foreground", tracker.currentState)
    }

    @Test
    fun rotation_thenHome_sendsBackground() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStarted("old")
        tracker.onActivityStopped("old", isChangingConfigurations = true)
        tracker.onActivityStarted("new")
        tracker.onActivityStopped("new", isChangingConfigurations = false)

        assertEquals(listOf("created", "foreground", "background"), states())
    }

    @Test
    fun lateStartThatCannotTell_sendsNoStartingState() {
        tracker.start(visibleNow = false, hadActivity = false)

        assertEquals(emptyList<String>(), states())
    }

    @Test
    fun lateStartThatCannotTell_firstChangeBecomesTheStartingState() {
        tracker.start(visibleNow = false, hadActivity = false)
        tracker.onActivityStarted("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
        assertEquals(listOf(true, false), emitted.map { it.isStartingState })
    }

    @Test
    fun lateStartThatCannotTell_aStopOfAnUnseenActivityIsBackground() {
        tracker.start(visibleNow = false, hadActivity = false)
        tracker.onActivityStopped("unseen", isChangingConfigurations = false)

        assertEquals(listOf("background"), states())
        assertEquals(true, emitted.single().isStartingState)
    }

    @Test
    fun movingBetweenOwnActivities_isNotAChange() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStarted("list")
        tracker.onActivityStarted("detail")
        tracker.onActivityStopped("list", isChangingConfigurations = false)
        tracker.onActivityStopped("detail", isChangingConfigurations = false)

        assertEquals(listOf("created", "foreground", "background"), states())
    }

    @Test
    fun lateStartWhileVisible_derivesForegroundAndCountsTheMissedActivity() {
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = true)
        tracker.onActivityStopped("main", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun lateStartWhileVisible_thenTheMissedActivityStartsAndStops() {
        // Registered after the process became visible but before its first activity started.
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = false)
        tracker.onActivityStarted("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)
        tracker.onActivityStarted("main")

        assertEquals(listOf("foreground", "background", "foreground"), states())
    }

    @Test
    fun lateStartWhileVisible_thenAnotherActivityCoversTheMissedOne() {
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = true)
        tracker.onActivityStarted("detail")
        tracker.onActivityStopped("main", isChangingConfigurations = false)
        tracker.onActivityStopped("detail", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun lateStartWhileVisible_theMissedActivityIsCountedUntilItStops() {
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = false)
        // A translucent activity opens over the missed one, which pauses but doesn't stop, then closes.
        tracker.onActivityPausedOrResumed("main")
        tracker.onActivityStarted("dialog")
        tracker.onActivityPausedOrResumed("dialog")
        tracker.onActivityPausedOrResumed("dialog")
        tracker.onActivityPausedOrResumed("main")
        tracker.onActivityStopped("dialog", isChangingConfigurations = false)

        assertEquals(listOf("foreground"), states())

        tracker.onActivityPausedOrResumed("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun lateStartWhileVisible_theMissedActivityRotatesThenLeaves() {
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = false)
        tracker.onActivityPausedOrResumed("old")
        tracker.onActivityStopped("old", isChangingConfigurations = true)
        tracker.onActivityStarted("new")
        tracker.onActivityPausedOrResumed("new")
        tracker.onActivityStopped("new", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun lateStartWhileVisible_twoMissedActivitiesAreBothCountedOnceTheyShowUp() {
        // Registered while a translucent activity was already open over the main one: both are
        // started, and the late start counts one.
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = false)
        tracker.onActivityPausedOrResumed("dialog")
        tracker.onActivityPausedOrResumed("main")
        tracker.onActivityStopped("dialog", isChangingConfigurations = false)

        assertEquals(listOf("foreground"), states())

        tracker.onActivityPausedOrResumed("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun takingTheReferenceOfAnUnseenActivitySendsNothing() {
        tracker.start(visibleNow = true, startedActivity = null, hadActivity = false)
        tracker.onActivityPausedOrResumed("dialog")
        tracker.onActivityPausedOrResumed("main")

        assertEquals(listOf("foreground"), states())
        assertEquals("foreground", tracker.currentState)
    }

    @Test
    fun lateStartWithKnownActivity_tracksIt() {
        tracker.start(visibleNow = true, startedActivity = "main", hadActivity = true)
        tracker.onActivityStarted("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)

        assertEquals(listOf("foreground", "background"), states())
    }

    @Test
    fun lateStartAfterLeaving_derivesBackground() {
        tracker.start(visibleNow = false, hadActivity = true)

        assertEquals(listOf("background"), states())
    }

    @Test
    fun serviceOnlyProcess_staysCreated() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStopped("unknown", isChangingConfigurations = false)

        assertEquals(listOf("created"), states())
    }

    @Test
    fun startIsOnlyEmittedOnce() {
        tracker.start(atProcessStart = true)
        tracker.start(visibleNow = true)

        assertEquals(listOf("created"), states())
    }

    @Test
    fun onlyTheFirstStateIsMarkedAsTheStartingState() {
        tracker.start(visibleNow = true)
        tracker.onActivityStopped("main", isChangingConfigurations = false)
        tracker.onActivityStarted("main")

        assertEquals(listOf("foreground", "background", "foreground"), states())
        assertEquals(listOf(true, false, false), emitted.map { it.isStartingState })
    }

    @Test
    fun changesInTheSameMillisecondAreOneMillisecondApart() {
        tracker.start(atProcessStart = true)
        tracker.onActivityStarted("main")
        tracker.onActivityStopped("main", isChangingConfigurations = false)
        now = 1_001.5
        tracker.onActivityStarted("main")

        assertEquals(listOf(1_000.0, 1_001.0, 1_002.0, 1_003.0), emitted.map { it.timestampMs })
    }
}

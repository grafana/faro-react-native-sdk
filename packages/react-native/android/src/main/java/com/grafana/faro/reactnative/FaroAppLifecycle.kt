package com.grafana.faro.reactnative

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import java.util.Collections
import java.util.WeakHashMap

/**
 * One `android.app.state` change and the wall-clock time it was observed, in milliseconds.
 * [isStartingState] marks the process's first state, which is never a return to the foreground.
 */
internal data class AppLifecycleChange(val state: String, val timestampMs: Double, val isStartingState: Boolean = false)

/**
 * Tracks process visibility for the `device.app.lifecycle` event: `created` until an activity of
 * this process has been visible, `foreground` while at least one activity is started, and
 * `background` once the last one stopped.
 *
 * It counts started activities, so a permission dialog or a translucent activity on top (which only
 * pause the activity) is not a change. A stop whose activity is changing configurations (rotation)
 * is not counted, because the new instance starts right after it. A tracker started late counts one
 * started activity it has no reference to, and counts each activity started before it by reference
 * once that activity pauses or resumes.
 *
 * Emits the starting state once, then each change. A value that repeats the last one emitted in
 * this process sends nothing. Each change is at least 1 ms after the previous one, so changes in the
 * same millisecond keep their order. Not thread-safe: [FaroAppLifecycle] calls it on the main thread only.
 */
internal class AppLifecycleTracker(
    private val clock: () -> Double = { System.currentTimeMillis().toDouble() },
    private val emit: (AppLifecycleChange) -> Unit,
) {
    // Weak keys: an activity that never reports its stop (process teardown) is not leaked.
    private val started: MutableSet<Any> = Collections.newSetFromMap(WeakHashMap())

    // Activities that were already started when the tracker started late, so their start was missed.
    private var untrackedStarted = 0
    private var hasBeenVisible = false
    private var lastState: String? = null
    private var lastTimestampMs: Double? = null
    private var isStarted = false
    private var startedAtProcessStart = false

    val currentState: String
        get() = when {
            started.size + untrackedStarted > 0 -> STATE_FOREGROUND
            hasBeenVisible -> STATE_BACKGROUND
            else -> STATE_CREATED
        }

    /**
     * Emits the starting state. Only a tracker started [atProcessStart], before any activity could
     * exist, emits `created`. A later one has missed earlier starts, so the caller passes what it can
     * read now: whether the process is visible, the activity it knows is started, and whether an
     * activity of this process was shown before. When none of that tells `created` from
     * `background`, it emits nothing, and the first change becomes the starting state.
     */
    fun start(
        atProcessStart: Boolean = false,
        visibleNow: Boolean = false,
        startedActivity: Any? = null,
        hadActivity: Boolean = false,
    ) {
        if (isStarted) return
        isStarted = true
        startedAtProcessStart = atProcessStart
        if (visibleNow) {
            hasBeenVisible = true
            if (startedActivity != null) started.add(startedActivity) else untrackedStarted = 1
        } else if (hadActivity) {
            hasBeenVisible = true
        } else if (!atProcessStart) {
            return
        }
        record(currentState)
    }

    fun onActivityStarted(activity: Any) {
        // The process can report itself visible just before its first activity starts, or while no
        // activity of it is started, so this start may be the missed one. A missed activity that this
        // one opens over paused first, so it is already counted by reference (see onActivityPausedOrResumed).
        untrackedStarted = 0
        started.add(activity)
        hasBeenVisible = true
        if (isStarted) record(currentState)
    }

    /**
     * Only a started activity pauses or resumes, so one this tracker didn't see start was started
     * before it: it is counted by reference from now on, until it stops, and takes the place of the
     * activity counted without a reference while there is one. Nothing is sent: it was started all along.
     */
    fun onActivityPausedOrResumed(activity: Any) {
        if (started.add(activity) && untrackedStarted > 0) untrackedStarted -= 1
    }

    fun onActivityStopped(activity: Any, isChangingConfigurations: Boolean) {
        val seen = started.remove(activity)
        if (!seen && untrackedStarted > 0) {
            untrackedStarted -= 1
        }
        // A stopped activity had started. One this tracker never saw start can only be real if the
        // tracker started late; from process start it would have seen it.
        if (seen || !startedAtProcessStart) hasBeenVisible = true
        // The count still drops, so the next real stop reaches zero. The replacement starts right
        // after a configuration change and repeats `foreground`, which sends nothing.
        if (isChangingConfigurations) return
        if (isStarted) record(currentState)
    }

    private fun record(state: String) {
        if (state == lastState) return
        val isStartingState = lastState == null
        lastState = state
        emit(AppLifecycleChange(state, nextTimestamp(), isStartingState))
    }

    /** Now, or 1 ms after the previous change if that is later. */
    private fun nextTimestamp(): Double {
        val now = clock()
        val previous = lastTimestampMs
        val timestamp = if (previous != null && now < previous + 1) previous + 1 else now
        lastTimestampMs = timestamp
        return timestamp
    }

    companion object {
        const val STATE_CREATED = "created"
        const val STATE_FOREGROUND = "foreground"
        const val STATE_BACKGROUND = "background"
    }
}

/**
 * Process-wide `android.app.state` observer. [FaroAppLifecycleProvider] registers it before
 * `Application.onCreate`, so the starting state is `created` and the first `foreground` is observed.
 * When that provider is removed from the manifest, the native module registers it instead, after
 * the first activity started, and the starting state is derived from what is visible now. If that
 * can't tell `created` from `background`, there is no starting state until the first change.
 *
 * Changes are kept until JavaScript attaches a sink, then delivered in order with the time they were
 * observed. Everything runs on the main thread, where activity callbacks arrive.
 */
internal object FaroAppLifecycle : Application.ActivityLifecycleCallbacks {
    const val EVENT_NAME = "onAppLifecycleChanged"

    @VisibleForTesting
    internal const val MAX_PENDING = 32

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val pending = ArrayDeque<AppLifecycleChange>()
    private var sinkOwner: Any? = null
    private var sink: ((AppLifecycleChange) -> Unit)? = null
    private var application: Application? = null
    private var tracker = AppLifecycleTracker(emit = ::deliver)

    /**
     * Registers the activity callbacks. Calling it again does nothing. [beforeAnyActivity] is true
     * only when called before any activity can exist (the provider): the state is then `created`.
     * Otherwise the starting state is derived from what is visible now. The process importance
     * cannot be used before the first activity: it is already foreground while the activity starts.
     */
    fun register(app: Application, currentActivity: Activity? = null, beforeAnyActivity: Boolean = false) {
        runOnMain {
            if (application != null) return@runOnMain
            application = app
            app.registerActivityLifecycleCallbacks(this)
            if (beforeAnyActivity) {
                tracker.start(atProcessStart = true)
                return@runOnMain
            }
            val visibleNow = isProcessVisible()
            tracker.start(
                visibleNow = visibleNow,
                startedActivity = currentActivity?.takeIf { visibleNow && !it.isFinishing },
                hadActivity = currentActivity != null,
            )
        }
    }

    /** Delivers the kept changes to [onChange], then each new one, until [detach] by the same owner. */
    fun attach(owner: Any, onChange: (AppLifecycleChange) -> Unit) {
        runOnMain {
            sinkOwner = owner
            sink = onChange
            while (pending.isNotEmpty()) onChange(pending.removeFirst())
        }
    }

    fun detach(owner: Any) {
        runOnMain {
            if (sinkOwner === owner) {
                sinkOwner = null
                sink = null
            }
        }
    }

    private fun deliver(change: AppLifecycleChange) {
        val current = sink
        if (current != null) {
            current(change)
            return
        }
        if (pending.size >= MAX_PENDING) pending.removeFirst()
        pending.addLast(change)
    }

    /** Visible means an activity is started: foreground or visible importance, not a foreground service. */
    private fun isProcessVisible(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        return try {
            ActivityManager.getMyMemoryState(info)
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        } catch (_: Exception) {
            false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    @VisibleForTesting
    internal fun resetForTest() {
        application?.unregisterActivityLifecycleCallbacks(this)
        application = null
        pending.clear()
        sinkOwner = null
        sink = null
        tracker = AppLifecycleTracker(emit = ::deliver)
    }

    override fun onActivityStarted(activity: Activity) = tracker.onActivityStarted(activity)

    override fun onActivityStopped(activity: Activity) =
        tracker.onActivityStopped(activity, activity.isChangingConfigurations)

    override fun onActivityResumed(activity: Activity) = tracker.onActivityPausedOrResumed(activity)

    override fun onActivityPaused(activity: Activity) = tracker.onActivityPausedOrResumed(activity)

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

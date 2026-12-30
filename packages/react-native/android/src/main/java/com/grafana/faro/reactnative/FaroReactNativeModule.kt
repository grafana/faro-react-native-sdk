package com.grafana.faro.reactnative

import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import com.facebook.react.bridge.WritableNativeMap
import com.facebook.react.modules.core.DeviceEventManagerModule

/**
 * Faro React Native native module for performance monitoring
 *
 * Provides methods for monitoring:
 * - App startup time
 * - Memory usage (VmRSS)
 * - CPU usage (via ProcessUsage helper)
 *
 * Uses Android OS APIs to get accurate metrics without requiring
 * manual initialization or timestamp capture.
 *
 * Implementation ported from Faro Flutter SDK:
 * https://github.com/grafana/faro-flutter-sdk/blob/main/android/src/main/java/com/grafana/faro/FaroPlugin.java
 *
 * TODO: Currently not tested in demo app due to Yarn workspace gradle path resolution issues.
 * See demo-react-native/android/settings.gradle for details. This code is complete and ready
 * to work in standalone React Native projects or once workspace gradle config is fixed.
 */
class FaroReactNativeModule(reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    companion object {
        const val NAME = "FaroReactNativeModule"
    }

    private var anrTracker: ANRTracker? = null
    private val sessionPersistenceOwner = Any()
    private val dynamicDeviceStateOwner = Any()
    private val appLifecycleOwner = Any()

    override fun getName(): String = NAME

    /** Stable process name used to isolate persisted session chains. */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun getSessionProcessIdentifier(): String? {
        return FaroSessionProcess.identifier()
    }

    /** Whether this module is running in the application's declared main process. */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun isMainSessionProcess(): Boolean? {
        return FaroSessionProcess.isMainProcess(reactApplicationContext.applicationContext)
    }

    /** Allows only one React Native runtime in this process to write session state. */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun claimSessionPersistence(): Boolean {
        return FaroSessionProcess.claimPersistence(sessionPersistenceOwner)
    }

    /** Releases session persistence when this React Native runtime is torn down. */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun releaseSessionPersistence(): Boolean {
        return FaroSessionProcess.releasePersistence(sessionPersistenceOwner)
    }

    /**
     * Starts delivering `android.app.state` changes as `onAppLifecycleChanged` events, each with
     * `state`, the `timestamp` it was observed (epoch milliseconds) and `isStartingState`, true for
     * the process's first state. Changes observed before this
     * call, including the starting state, are delivered first. JavaScript subscribes before calling.
     */
    @ReactMethod
    fun startAppLifecycle() {
        (reactApplicationContext.applicationContext as? android.app.Application)?.let {
            FaroAppLifecycle.register(it, reactApplicationContext.currentActivity)
        }
        FaroAppLifecycle.attach(appLifecycleOwner) { change ->
            val payload = Arguments.createMap().apply {
                putString("state", change.state)
                putDouble("timestamp", change.timestampMs)
                putBoolean("isStartingState", change.isStartingState)
            }
            sendEvent(FaroAppLifecycle.EVENT_NAME, payload)
        }
    }

    @ReactMethod
    fun stopAppLifecycle() {
        FaroAppLifecycle.detach(appLifecycleOwner)
    }

    override fun invalidate() {
        FaroAppLifecycle.detach(appLifecycleOwner)
        AndroidFrameVisits.stop(reactApplicationContext)
        performanceExecutor.shutdown()
        FaroSessionProcess.releasePersistence(sessionPersistenceOwner)
        FaroDynamicDeviceState.detach(dynamicDeviceStateOwner)
        super.invalidate()
    }

    @ReactMethod(isBlockingSynchronousMethod = true)
    fun startFrameVisits(owner: String): Boolean = AndroidFrameVisits.start(reactApplicationContext, owner)

    @ReactMethod(isBlockingSynchronousMethod = true)
    fun setFrameVisit(owner: String, visitId: String?): Boolean =
        AndroidFrameVisits.visit(reactApplicationContext, owner, visitId)

    @ReactMethod(isBlockingSynchronousMethod = true)
    fun stopFrameVisits(owner: String): Boolean = AndroidFrameVisits.stop(reactApplicationContext, owner)

    @ReactMethod
    fun getFrameVisitReports(owner: String, promise: Promise) {
        val result = Arguments.createArray()
        for (report in AndroidFrameVisits.drain(reactApplicationContext, owner)) {
            result.pushMap(Arguments.createMap().apply {
                putString("visitId", report.visitId)
                putString("windowId", report.id)
                putDouble("endMs", report.endMs.toDouble())
                putDouble("periodNs", report.periodNs.toDouble())
                putInt("totalFrames", report.total)
                putInt("slowCount", report.slow.count)
                putDouble("slowDelayNs", report.slow.delay.toDouble())
                putDouble("slowMaxNs", report.slow.maximum.toDouble())
                putInt("frozenCount", report.frozen.count)
                putDouble("frozenDelayNs", report.frozen.delay.toDouble())
                putDouble("frozenMaxNs", report.frozen.maximum.toDouble())
            })
        }
        promise.resolve(result)
    }

    /**
     * Gets app startup duration in milliseconds using Android OS APIs
     *
     * Uses Process.getStartElapsedRealtime() which returns when the process
     * started, so no manual initialization is needed in MainActivity.
     *
     * Returns duration from process start to current time in milliseconds.
     * Returns 0 if Android version < N (API 24).
     *
     * @return Duration in milliseconds, or 0 if unsupported Android version
     */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun getAppStartDuration(): Double {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val duration = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
            return duration.toDouble()
        }
        return 0.0
    }

    private val performanceExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "FaroPerformance").apply { isDaemon = true }
    }

    /** CPU and memory reads run off the UI and JS threads; times are milliseconds, memory bytes. */
    @ReactMethod
    fun getPerformanceSnapshot(cpu: Boolean, memory: Boolean, promise: Promise) {
        try {
            performanceExecutor.execute {
                try {
                    val cpuTime = if (cpu) runCatching { ProcessUsage.readCpuTimeMs() }.getOrNull() else null
                    val elapsed = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
                    val timestamp = System.currentTimeMillis().toDouble()
                    val bytes = if (memory) runCatching { ProcessUsage.readMemoryBytes() }.getOrNull() else null
                    val snapshot = WritableNativeMap().apply {
                        if (cpuTime == null) putNull("cpuTimeMs") else putDouble("cpuTimeMs", cpuTime)
                        putDouble("elapsedMs", elapsed)
                        putDouble("timestampMs", timestamp)
                        putInt("logicalCount", Runtime.getRuntime().availableProcessors())
                        if (bytes == null) putNull("memoryBytes") else putDouble("memoryBytes", bytes)
                    }
                    promise.resolve(snapshot)
                } catch (error: Exception) {
                    promise.reject("performance_read", error)
                }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            promise.reject("performance_unavailable", error)
        }
    }

    /**
     * Whether the device is connected to power (AC, USB, wireless or dock).
     *
     * Resolves true while plugged in even when charging is paused, or null when unknown.
     */
    @ReactMethod
    fun isConnectedToPower(promise: Promise) {
        promise.resolve(FaroPowerSource.isConnected(reactApplicationContext))
    }

    /**
     * Starts the listeners of the enabled groups. A group that is off registers nothing. It runs
     * synchronously so the first read already sees the seeded values. A synchronous method must
     * return a value, so it returns true.
     */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun startDynamicDeviceState(battery: Boolean, thermal: Boolean, network: Boolean): Boolean {
        FaroDynamicDeviceState.start(dynamicDeviceStateOwner, reactApplicationContext, battery, thermal, network)
        return true
    }

    /**
     * Battery, thermal and network values that change while the app runs.
     *
     * Returns cached values. System listeners keep them current, and a background thread polls the
     * connection subtype and the carrier. Omits every value that cannot be read, and every group
     * that was not started.
     */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun getDynamicDeviceState(): WritableMap {
        return Arguments.makeNativeMap(FaroDynamicDeviceState.current(reactApplicationContext))
    }

    /**
     * Start frame monitoring with configuration
     *
     * @param config Configuration map with targetFps, frozenFrameThresholdMs, normalizedRefreshRate
     */
    @ReactMethod
    fun startFrameMonitoring(config: ReadableMap) {
        val targetFps = if (config.hasKey("targetFps")) config.getDouble("targetFps") else FrameMonitor.DEFAULT_TARGET_FPS
        val frozenFrameThresholdMs = if (config.hasKey("frozenFrameThresholdMs")) config.getDouble("frozenFrameThresholdMs") else FrameMonitor.DEFAULT_FROZEN_FRAME_THRESHOLD_MS
        val normalizedRefreshRate = if (config.hasKey("normalizedRefreshRate")) config.getDouble("normalizedRefreshRate") else FrameMonitor.DEFAULT_NORMALIZED_REFRESH_RATE

        FrameMonitor.configure(
            targetFps = targetFps,
            frozenFrameThresholdMs = frozenFrameThresholdMs,
            normalizedRefreshRate = normalizedRefreshRate
        )

        FrameMonitor.start()
    }

    /**
     * Stop frame monitoring
     */
    @ReactMethod
    fun stopFrameMonitoring() {
        FrameMonitor.stop()
    }

    /**
     * Get frame metrics (slow frame events, frozen frames)
     * Note: slowFrames contains the count of slow frame EVENTS (not individual frames)
     *
     * @param promise Promise to resolve with the metrics map
     */
    @ReactMethod
    fun getFrameMetrics(promise: Promise) {
        FrameMonitor.getFrameMetrics { snapshot ->
            val metrics = WritableNativeMap().apply {
                putInt("slowFrames", snapshot.slowFrames)
                putInt("frozenFrames", snapshot.frozenFrames)
                putDouble("frozenDurationMs", snapshot.frozenDurationMs)
            }
            promise.resolve(metrics)
        }
    }

    /**
     * Start ANR (Application Not Responding) tracking
     *
     * @param config Configuration map with timeout (default 5000ms)
     */
    @ReactMethod
    fun startANRTracking(config: ReadableMap) {
        // Stop existing tracker if running
        anrTracker?.stopTracking()
        
        // Configure timeout
        val timeout = if (config.hasKey("timeout")) config.getDouble("timeout").toLong() else 5000L
        ANRTracker.timeout = timeout
        ANRTracker.applicationContext = reactApplicationContext.applicationContext

        ANRTracker.onAnrDetected = { payload ->
            // Emit from the ANR tracker thread. runOnUiQueueThread would defer until the
            // main looper runs — but during a debug ANR the UI thread is blocked, so the
            // event would not reach JS until the freeze ends (and may be lost on app kill).
            sendEvent("onANRDetected", payload)
        }
        
        // Start new tracker
        anrTracker = ANRTracker()
        anrTracker?.start()
    }

    /**
     * Stop ANR tracking
     */
    @ReactMethod
    fun stopANRTracking() {
        ANRTracker.onAnrDetected = null
        ANRTracker.applicationContext = null
        anrTracker?.stopTracking()
        anrTracker = null
    }

    /**
     * Returns unsent ANRs persisted on disk (peek; does not clear).
     */
    @ReactMethod
    fun getPendingANRs(promise: Promise) {
        promise.resolve(pendingAnrsWritableArray())
    }

    /**
     * Removes ANRs from the pending cache after JS has reported them.
     */
    @ReactMethod
    fun acknowledgeANRs(timestamps: ReadableArray, promise: Promise) {
        val ackTimestamps = mutableListOf<Long>()
        for (i in 0 until timestamps.size()) {
            ackTimestamps.add(timestamps.getDouble(i).toLong())
        }
        FaroAnrCache.acknowledgeAnrs(reactApplicationContext, ackTimestamps)
        ANRTracker.acknowledgeInMemory(ackTimestamps)
        promise.resolve(null)
    }

    /**
     * Get ANR status (list of detected ANRs)
     *
     * @param promise Promise to resolve with the ANR list
     */
    @ReactMethod
    fun getANRStatus(promise: Promise) {
        promise.resolve(pendingAnrsWritableArray())
    }

    private fun pendingAnrsWritableArray(): com.facebook.react.bridge.WritableArray? {
        val diskPending = FaroAnrCache.getPendingAnrs(reactApplicationContext)
        val memoryPending = ANRTracker.getANRStatus().orEmpty()
        val merged = mergePendingAnrs(diskPending, memoryPending)

        if (merged.isEmpty()) {
            return null
        }

        val writableArray = Arguments.createArray()
        for (anr in merged) {
            writableArray.pushString(anr)
        }
        return writableArray
    }

    private fun mergePendingAnrs(diskPending: List<String>, memoryPending: List<String>): List<String> {
        val merged = ArrayList<String>(diskPending.size + memoryPending.size)
        val seenTimestamps = mutableSetOf<Long>()

        for (payload in diskPending + memoryPending) {
            val timestamp = try {
                org.json.JSONObject(payload).optLong("timestamp", 0L)
            } catch (_: Exception) {
                0L
            }
            if (timestamp == 0L || timestamp in seenTimestamps) {
                continue
            }
            seenTimestamps.add(timestamp)
            merged.add(payload)
        }

        return merged
    }

    /**
     * Historical ANRs from ApplicationExitInfo (Android 11+), Sentry AnrV2 style.
     * Separate from [getCrashReport] so ANRs are not replayed as generic crashes.
     */
    @ReactMethod
    fun getHistoricalAnrReports(promise: Promise) {
        val anrReports = FaroAnrReporter.getAnrReports(reactApplicationContext)

        if (anrReports != null) {
            val writableArray = Arguments.createArray()
            for (report in anrReports) {
                writableArray.pushString(report)
            }
            promise.resolve(writableArray)
        } else {
            promise.resolve(null)
        }
    }

    /**
     * Get crash reports from previous app sessions
     *
     * Uses Android's ApplicationExitInfo API (Android 11+) to retrieve
     * crash information from previous sessions (ANRs excluded).
     *
     * @param promise Promise to resolve with the crash reports list
     */
    @ReactMethod
    fun getCrashReport(promise: Promise) {
        resolveCrashReports(promise, acknowledgeImmediately = true)
    }

    /**
     * Returns recovered crashes without marking them as processed. JavaScript
     * must acknowledge each report after it has been handled.
     */
    @ReactMethod
    fun getPendingCrashReports(promise: Promise) {
        resolveCrashReports(promise, acknowledgeImmediately = false)
    }

    private fun resolveCrashReports(
        promise: Promise,
        acknowledgeImmediately: Boolean,
    ) {
        val crashReports = FaroCrashReporter.getCrashReports(reactApplicationContext)

        if (crashReports != null) {
            if (acknowledgeImmediately) {
                // Preserve eager acknowledgement for older JavaScript bundles
                // that use the legacy bridge and cannot acknowledge per report.
                val reportIds = crashReports.mapNotNull { report ->
                    try {
                        org.json.JSONObject(report).optString("reportId").trim().takeIf(String::isNotEmpty)
                    } catch (_: Exception) {
                        null
                    }
                }
                FaroCrashReporter.acknowledgeCrashReports(reactApplicationContext, reportIds)
            }

            val writableArray = Arguments.createArray()
            for (report in crashReports) {
                writableArray.pushString(report)
            }
            promise.resolve(writableArray)
        } else {
            promise.resolve(null)
        }
    }

    /**
     * Persists the active Faro session independently of optional sticky-session storage.
     * The synchronous write makes the context available even if the process crashes
     * immediately after JavaScript observes a session change.
     */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun recordCrashSessionContext(sessionContext: ReadableMap): Boolean {
        return try {
            val sessionId = sessionContext.getOptionalString("sessionId") ?: return false
            val activatedAtMs = if (sessionContext.hasKey("activatedAt") && !sessionContext.isNull("activatedAt")) {
                sessionContext.getDouble("activatedAt").toLong()
            } else {
                System.currentTimeMillis()
            }
            val isSampled = if (sessionContext.hasKey("isSampled") && !sessionContext.isNull("isSampled")) {
                sessionContext.getBoolean("isSampled")
            } else {
                null
            }

            FaroUncaughtExceptionHandler.install(reactApplicationContext)
            FaroCrashSessionStore.recordSessionContext(
                context = reactApplicationContext,
                sessionId = sessionId,
                activatedAtMs = activatedAtMs,
                isSampled = isSampled,
                appVersion = sessionContext.getOptionalString("appVersion"),
                appRelease = sessionContext.getOptionalString("appRelease"),
                appBundleId = sessionContext.getOptionalString("appBundleId"),
                metaJson = sessionContext.getOptionalString("meta"),
            )
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Acknowledges only reports that JavaScript has finished handling.
     */
    @ReactMethod
    fun acknowledgeCrashReports(reportIds: ReadableArray, promise: Promise) {
        val ids = mutableListOf<String>()
        for (index in 0 until reportIds.size()) {
            if (!reportIds.isNull(index)) {
                reportIds.getString(index)?.trim()?.takeIf(String::isNotEmpty)?.let(ids::add)
            }
        }
        if (FaroCrashReporter.acknowledgeCrashReports(reactApplicationContext, ids)) {
            promise.resolve(null)
        } else {
            promise.reject("E_CRASH_ACK_FAILED", "Failed to persist recovered crash acknowledgement")
        }
    }

    /**
     * Required for NativeEventEmitter on modern React Native versions.
     */
    @ReactMethod
    fun addListener(eventName: String) {
        // Keep: required for RN event subscription bookkeeping.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Keep: required for RN event subscription bookkeeping.
    }

    /**
     * Send an event to JavaScript
     */
    private fun sendEvent(eventName: String, data: Any) {
        try {
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(eventName, data)
        } catch (_: Exception) {
            // Ignore errors when sending events
        }
    }

    private fun ReadableMap.getOptionalString(key: String): String? {
        if (!hasKey(key) || isNull(key)) {
            return null
        }
        return getString(key)?.trim()?.takeIf(String::isNotEmpty)
    }
}

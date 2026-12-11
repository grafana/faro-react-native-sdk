package com.grafana.faro.reactnative

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.annotation.RequiresApi
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.common.LifecycleState
import java.util.ArrayDeque

/** Only the current RN runtime and instrumentation may change or drain the listener. */
internal object AndroidFrameVisits {
    private var source: Surface? = null

    @Synchronized
    fun start(context: ReactApplicationContext, owner: String): Boolean {
        if (Build.VERSION.SDK_INT < 26 || owner.isBlank()) return false
        if (find(context, owner) == null) {
            source?.close()
            source = Surface(context, owner).also { it.start() }
        }
        return true
    }

    @RequiresApi(26)
    private fun find(context: ReactApplicationContext, owner: String) =
        source?.takeIf { it.context === context && it.owner == owner }

    @Synchronized
    fun visit(context: ReactApplicationContext, owner: String, visit: String?): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val current = find(context, owner) ?: return false
        current.visit(visit)
        return true
    }

    @Synchronized
    fun drain(context: ReactApplicationContext, owner: String): List<FrameVisitReport> =
        if (Build.VERSION.SDK_INT >= 26) find(context, owner)?.drain().orEmpty() else emptyList()

    @Synchronized
    fun stop(context: ReactApplicationContext, owner: String? = null): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val current = source ?: return false
        if (current.context !== context || (owner != null && current.owner != owner)) return false
        source = null
        current.close()
        return true
    }

    @RequiresApi(26)
    private class Surface(val context: ReactApplicationContext, val owner: String) :
        LifecycleEventListener, View.OnAttachStateChangeListener {
        private val main = Handler(Looper.getMainLooper())
        // Window hookup/removal runs on the UI thread. Capture and JS boundaries share this lock.
        @Volatile private var closed = false
        private var window: Window? = null
        private var focusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null
        private var thread: HandlerThread? = null
        private var listener: Window.OnFrameMetricsAvailableListener? = null
        private var requestedVisit: String? = null
        private var windows: FrameVisitWindows? = null
        private val retainedReports = ArrayDeque<FrameVisitReport>()

        fun start() {
            main.post {
                if (!closed) {
                    context.addLifecycleEventListener(this)
                    if (context.lifecycleState == LifecycleState.RESUMED) onHostResume()
                }
            }
        }

        @Synchronized
        fun visit(id: String?) {
            requestedVisit = id
            val current = windows ?: return
            if (id != null && current.failed) {
                // A malformed or reordered stream cannot prove its next visit. Register afresh.
                main.post {
                    if (synchronized(this) { !closed && windows === current }) {
                        detachFrames()
                        updateFocus(window?.decorView?.hasWindowFocus() == true)
                    }
                }
            } else {
                current.visit(id, System.nanoTime(), System.currentTimeMillis())
            }
        }

        @Synchronized
        fun drain(): List<FrameVisitReport> {
            collectVerified()
            return retainedReports.toList().also { retainedReports.clear() }
        }

        private fun collectVerified() {
            windows?.let { retainedReports.addAll(it.drain()) }
        }

        fun close() {
            synchronized(this) {
                closed = true
                windows = null
                retainedReports.clear()
                requestedVisit = null
            }
            main.post {
                context.removeLifecycleEventListener(this)
                removeWindow()
                thread?.quitSafely()
                thread = null
            }
        }

        override fun onHostResume() {
            if (closed) return
            val next = context.currentActivity?.window
            if (next !== window) {
                removeWindow()
                window = next
                next?.decorView?.let { decor ->
                    decor.addOnAttachStateChangeListener(this)
                    if (decor.isAttachedToWindow) onViewAttachedToWindow(decor)
                }
            }
        }

        override fun onHostPause() = removeWindow()
        override fun onHostDestroy() = removeWindow()

        private fun removeWindow() {
            val decor = window?.decorView ?: return
            onViewDetachedFromWindow(decor)
            decor.removeOnAttachStateChangeListener(this)
            window = null
        }

        override fun onViewAttachedToWindow(v: View) {
            if (closed || window?.decorView !== v || focusListener != null) return
            val focus = object : ViewTreeObserver.OnWindowFocusChangeListener {
                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    if (focusListener === this && window?.decorView === v) updateFocus(hasFocus)
                }
            }
            focusListener = focus
            v.viewTreeObserver.addOnWindowFocusChangeListener(focus)
            updateFocus(v.hasWindowFocus())
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (window?.decorView !== v) return
            val previous = focusListener
            focusListener = null
            if (previous != null && v.viewTreeObserver.isAlive) {
                v.viewTreeObserver.removeOnWindowFocusChangeListener(previous)
            }
            detachFrames()
        }

        private fun updateFocus(hasFocus: Boolean) {
            val observed = window ?: return
            if (closed || !hasFocus) {
                detachFrames()
                return
            }
            if (listener != null || !observed.decorView.isHardwareAccelerated) return
            val stream = FrameVisitWindows(retainedReports)
            val callback = Window.OnFrameMetricsAvailableListener { reportedWindow, frame, lost ->
                synchronized(this) {
                    if (closed || windows !== stream || reportedWindow !== observed) return@OnFrameMetricsAvailableListener
                    // Render-only frames have no UI input, animation or layout stage. DRAW_DURATION
                    // includes time until RenderThread sync and cannot identify a UI submission.
                    val ui = frame.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) > 0 ||
                        frame.getMetric(FrameMetrics.ANIMATION_DURATION) > 0 ||
                        frame.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) > 0
                    stream.frame(
                        frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                        frame.getMetric(FrameMetrics.TOTAL_DURATION), lost, ui,
                        System.nanoTime(), System.currentTimeMillis(),
                    )
                }
            }
            try {
                val worker = thread ?: HandlerThread("Faro frame visits").also {
                    it.start()
                    thread = it
                }
                synchronized(this) {
                    if (closed) return
                    observed.addOnFrameMetricsAvailableListener(callback, Handler(worker.looper))
                    listener = callback
                    // Only count the interval after Android accepted this exact registration.
                    stream.visit(requestedVisit, System.nanoTime(), System.currentTimeMillis())
                    windows = stream
                }
            } catch (_: RuntimeException) {
                // A disappearing or software-rendered window has no eligible source.
                detachFrames()
            }
        }

        private fun detachFrames() {
            synchronized(this) {
                collectVerified()
                windows = null
            }
            val previous = listener ?: return
            listener = null
            try {
                window?.removeOnFrameMetricsAvailableListener(previous)
            } catch (_: RuntimeException) {
                // The renderer may already have removed this registration.
            }
        }
    }
}

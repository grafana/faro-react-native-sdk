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
        private var listener: FrameListener? = null
        private var requestedVisit: String? = null
        private val windows = FrameVisitWindows()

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
            val current = listener ?: return
            if (id != null && windows.failed) {
                // A malformed or reordered stream cannot prove its next visit. Register afresh.
                main.post {
                    if (synchronized(this) { !closed && listener === current }) {
                        detachFrames()
                        updateFocus(window?.decorView?.hasWindowFocus() == true)
                    }
                }
            } else {
                windows.visit(id, System.nanoTime(), System.currentTimeMillis())
            }
        }

        @Synchronized
        fun drain(): List<FrameVisitReport> = windows.drain()

        fun close() {
            synchronized(this) {
                closed = true
                windows.detach()
                windows.drain()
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

        private inner class FrameListener(val observed: Window) : Window.OnFrameMetricsAvailableListener {
            var detachedThrough = -1L

            override fun onFrameMetricsAvailable(reportedWindow: Window, frame: FrameMetrics, lost: Int) {
                synchronized(this@Surface) {
                    if (closed || reportedWindow !== observed) return
                    // Render-only frames have no UI input, animation or layout stage. DRAW_DURATION
                    // includes time until RenderThread sync and cannot identify a UI submission.
                    val ui = frame.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) > 0 ||
                        frame.getMetric(FrameMetrics.ANIMATION_DURATION) > 0 ||
                        frame.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) > 0
                    windows.frame(
                        frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                        frame.getMetric(FrameMetrics.TOTAL_DURATION), lost, ui,
                        System.nanoTime(), System.currentTimeMillis(),
                        if (listener === this) null else detachedThrough,
                    )
                }
            }
        }

        private fun updateFocus(hasFocus: Boolean) {
            val observed = window ?: return
            if (closed || !hasFocus) {
                detachFrames()
                return
            }
            if (listener != null || !observed.decorView.isHardwareAccelerated) return
            val callback = FrameListener(observed)
            try {
                val worker = thread ?: HandlerThread("Faro frame visits").also {
                    it.start()
                    thread = it
                }
                synchronized(this) {
                    if (closed) return
                    observed.addOnFrameMetricsAvailableListener(callback, Handler(worker.looper))
                    listener = callback
                    windows.attach(requestedVisit, System.nanoTime(), System.currentTimeMillis())
                }
            } catch (_: RuntimeException) {
                // A disappearing or software-rendered window has no eligible source.
                detachFrames()
            }
        }

        private fun detachFrames() {
            val previous = synchronized(this) {
                val current = listener ?: return
                current.detachedThrough = windows.detach()
                listener = null
                current
            }
            try {
                previous.observed.removeOnFrameMetricsAvailableListener(previous)
            } catch (_: RuntimeException) {
                // The renderer may already have removed this registration.
            }
        }
    }
}

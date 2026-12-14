package com.grafana.faro.reactnative

import java.util.ArrayDeque
import java.util.UUID

private const val PERIOD_NS = 30_000_000_000L
private const val SLOW_NS = 16_000_000L
private const val FROZEN_NS = 700_000_000L
private const val MAX_WINDOWS = 64

internal class FrameRange {
    var count = 0
        private set
    var delay = 0L
        private set
    var maximum = 0L
        private set

    fun add(duration: Long): Boolean {
        val excess = duration - SLOW_NS
        if (delay > Long.MAX_VALUE - excess || count == Int.MAX_VALUE) return false
        count++
        delay += excess
        maximum = maxOf(maximum, duration)
        return true
    }
}

internal data class FrameVisitReport(
    val visitId: String, val endMs: Long, val periodNs: Long, val total: Int,
    val slow: FrameRange, val frozen: FrameRange, val ownershipEndNs: Long,
) {
    val id: String = UUID.randomUUID().toString()
}

/** One producer's frame history. All calls are serialized by its owner. */
internal class FrameVisitWindows {
    private class Window(val visit: String, val visitStart: Long, val start: Long) {
        var end = Long.MAX_VALUE
        var endMs = 0L
        var confirmAfter = 0L
        var reliable = true
        var total = 0
        val slow = FrameRange()
        val frozen = FrameRange()
    }

    // The JS route changes between two synchronous native calls. A frame that could belong to
    // either side changes its denominator even when it is fast.
    private class Cut(val start: Long, val before: Window) {
        var end = Long.MAX_VALUE
        var after: Window? = null
        var afterUncertain = false
    }

    private val windows = ArrayDeque<Window>()
    private val cuts = ArrayDeque<Cut>()
    private val reports = ArrayDeque<FrameVisitReport>()
    private var active: Window? = null
    private var lastStart = -1L
    private var lastEnd = -1L
    private var lastUiStart = -1L
    private var awaitingUiSince: Long? = null
    var failed = false
        private set

    fun attach(ongoingVisit: String?, now: Long, wallMs: Long) {
        // Android need not replay a draw already in flight at registration.
        awaitingUiSince = now
        visit(ongoingVisit, now, wallMs)
    }

    // Keep the ordered prefix and its undrained reports across focus changes.
    fun detach(): Long {
        windows.clear()
        cuts.clear()
        active = null
        failed = false
        return reports.peekLast()?.ownershipEndNs ?: -1L
    }

    private fun retractAfter(safeThrough: Long, through: Long = Long.MAX_VALUE) {
        if (reports.isEmpty() || reports.last.ownershipEndNs <= safeThrough) return
        val pending = reports.descendingIterator()
        while (pending.hasNext()) {
            val end = pending.next().ownershipEndNs
            if (end <= safeThrough) break
            if (end <= through) pending.remove()
        }
    }

    fun visit(id: String?, now: Long, wallMs: Long) {
        if (failed || active?.visit == id) return
        advance(now, wallMs)
        val previous = active
        previous?.let {
            it.end = now
            it.endMs = wallMs
        }
        active = null
        if (id == null && previous != null) {
            previous.confirmAfter = Long.MAX_VALUE
            if (cuts.size == MAX_WINDOWS) {
                val discarded = cuts.removeFirst()
                discarded.before.reliable = false
                discarded.after?.reliable = false
            }
            cuts.addLast(Cut(now, previous))
        } else if (id != null) {
            open(id, now, now)
            cuts.peekLast()?.takeIf { it.end == Long.MAX_VALUE }?.let { cut ->
                cut.end = now
                cut.before.confirmAfter = now
                cut.after = active
                if (cut.afterUncertain) active?.reliable = false
            }
        }
    }

    private fun open(visit: String, visitStart: Long, start: Long) {
        // A stalled JS client or a renderer that never proves delivery cannot grow the queue.
        if (windows.size == MAX_WINDOWS) windows.removeFirst()
        active = Window(visit, visitStart, start).also(windows::addLast)
    }

    private fun advance(at: Long, wallMs: Long) {
        val w = active ?: return
        val elapsed = at - w.start
        if (elapsed < PERIOD_NS) return
        w.end = w.start + PERIOD_NS
        w.endMs = wallMs - (at - w.end) / 1_000_000L
        // No frame ended in any entirely skipped period. Do not allocate empty windows.
        open(w.visit, w.visitStart, at - elapsed % PERIOD_NS)
    }

    fun frame(
        start: Long, duration: Long, dropped: Int, hasUiWork: Boolean, now: Long, wallMs: Long,
        detachedThrough: Long? = null,
    ) {
        if ((failed || detachedThrough != null) && reports.isEmpty()) return
        val end = start + duration
        val validTiming = start >= 0 && duration > 0 && end >= start && end <= now
        // Unknown loss has no lower bound. A callback queued at detach can only
        // retract reports that existed then, never affect a newer listener.
        val safeThrough = if (validTiming && dropped == 0) start else -1L
        if (detachedThrough != null) return retractAfter(safeThrough, detachedThrough)
        if (failed || !validTiming || dropped < 0 ||
            end < lastEnd || (end == lastEnd && start <= lastStart) ||
            (hasUiWork && start <= lastUiStart)
        ) {
            failed = true
            windows.clear()
            cuts.clear()
            retractAfter(safeThrough)
            active = null
            return
        }
        lastStart = start
        lastEnd = end
        advance(end, wallMs - (now - end) / 1_000_000L)

        if (dropped > 0) {
            // An overlapping UI frame could have started before a more recent render-only frame.
            for (w in windows) if (w.end > lastUiStart && w.start <= end) w.reliable = false
        }
        val target = windows.lastOrNull { end >= it.start && end < it.end }
        if (target != null && start >= target.visitStart) {
            if (target.total == Int.MAX_VALUE) target.reliable = false
            else if (target.reliable) {
                target.total++
                target.reliable = when {
                    duration > FROZEN_NS -> target.frozen.add(duration)
                    duration > SLOW_NS -> target.slow.add(duration)
                    else -> true
                }
            }
        } else if (duration > SLOW_NS) {
            // A render-only frame can finish in order but start before a confirmed cut.
            retractAfter(start)
            for (w in windows) if (start < w.end && end > w.start) w.reliable = false
        }
        for (cut in cuts) {
            if (start < cut.end && end >= cut.start) {
                if (end < cut.end || duration > SLOW_NS) cut.before.reliable = false
                if (end > cut.start && (start >= cut.start || duration > SLOW_NS)) {
                    cut.afterUncertain = true
                    cut.after?.reliable = false
                }
            }
        }
        if (hasUiWork) {
            // A route can change before the first UI sample arrives. Skip every
            // period that began before this listener saw a complete UI frame.
            awaitingUiSince?.let { registered ->
                for (w in windows) if (w.start < end) w.reliable = false
                if (start >= registered) awaitingUiSince = null
            }
            // A RenderThread-only frame may overtake a stalled UI frame that started on the old
            // route. A later UI frame proves both the old UI submission and renderer advanced.
            lastUiStart = start
            while (cuts.isNotEmpty() && cuts.first.end <= start) cuts.removeFirst()
            while (windows.isNotEmpty() && windows.first.end <= start && windows.first.confirmAfter <= start) {
                val w = windows.removeFirst()
                if (w.reliable && w.total > 0) {
                    if (reports.size == MAX_WINDOWS) reports.removeFirst()
                    reports.addLast(FrameVisitReport(
                        w.visit, w.endMs, w.end - w.start, w.total, w.slow, w.frozen, maxOf(w.end, w.confirmAfter),
                    ))
                }
            }
        }
    }

    fun drain(): List<FrameVisitReport> = reports.toList().also { reports.clear() }
}

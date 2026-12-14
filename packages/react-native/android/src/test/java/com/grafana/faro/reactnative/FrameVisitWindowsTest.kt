package com.grafana.faro.reactnative

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameVisitWindowsTest {
    private val ms = 1_000_000L
    private val period = 30_000 * ms
    private val epoch = 1_790_000_000_000L
    private val stream = FrameVisitWindows()

    private fun visit(id: String?, at: Long) = stream.visit(id, at, epoch + at / ms)

    private fun frame(at: Long, duration: Long = ms, ui: Boolean = true, lost: Int = 0) {
        val now = at + duration
        stream.frame(at, duration, lost, ui, now, epoch + now / ms)
    }

    @Test fun lateAttachmentDiscardsOnlyTheUnverifiedFirstPeriod() {
        stream.attach("Landing", 0, epoch)
        frame(ms)
        frame(period + ms, 18 * ms)
        frame(2 * period + ms)
        val report = stream.drain().single()
        assertEquals("Landing", report.visitId)
        assertEquals(1, report.total)
        assertEquals(1, report.slow.count)
        assertEquals(epoch + 60_000, report.endMs)
        assertEquals(period, report.periodNs)
    }

    @Test fun visitChangeBeforeFirstUiSampleCannotClearTheBlindInterval() {
        // A draw that began before registration can be absent from this stream.
        // A render-only callback can't prove that the UI submission completed.
        stream.attach("Landing", 0, epoch)
        frame(ms, ui = false)
        visit("Details", 3 * ms)
        frame(10 * ms)
        visit("Catalog", 20 * ms)
        frame(21 * ms)
        visit("Next", 30 * ms)
        frame(31 * ms)
        assertEquals(listOf("Catalog"), stream.drain().map { it.visitId })
    }

    @Test fun visitStartedAfterAttachmentButBeforeFirstUiFrameIsNotVerified() {
        stream.attach(null, 5 * ms, epoch)
        frame(ms, 5 * ms) // Draw already in progress at attachment.
        visit("Landing", 7 * ms)
        frame(8 * ms)
        visit("Catalog", 20 * ms)
        frame(21 * ms)
        visit("Next", 30 * ms)
        frame(31 * ms)
        assertEquals(listOf("Catalog"), stream.drain().map { it.visitId })
    }

    @Test fun uiFrameDeliveredLateDoesNotInvalidateAVisitStartedAfterItsEnd() {
        stream.attach(null, 0, epoch)
        visit("Landing", 5 * ms)
        stream.frame(ms, ms, 0, true, 6 * ms, epoch + 6)
        frame(7 * ms, 104 * ms)
        visit("Catalog", 150 * ms)
        frame(155 * ms)
        val report = stream.drain().single()
        assertEquals("Landing", report.visitId)
        assertEquals(1, report.total)
        assertEquals(1, report.slow.count)
        assertEquals(104 * ms, report.slow.maximum)
    }

    @Test fun delayedReportsKeepDistinctVisitIdsAndEndTimes() {
        visit("catalog1", 0)
        frame(ms)
        visit(null, 20 * ms)
        visit("details", 21 * ms)
        frame(30 * ms)
        visit(null, 40 * ms)
        visit("catalog2", 41 * ms)
        frame(45 * ms)
        visit("leave", 50 * ms)
        frame(55 * ms)
        val reports = stream.drain()
        assertEquals(listOf("catalog1", "details", "catalog2"), reports.map { it.visitId })
        assertEquals(listOf(20L, 40L, 50L).map { epoch + it }, reports.map { it.endMs })
        assertEquals(listOf(20L, 19L, 9L).map { it * ms }, reports.map { it.periodNs })
        assertTrue(reports.all { it.total == 1 && it.slow.count == 0 && it.frozen.count == 0 })
        assertEquals(3, reports.map { it.id }.toSet().size)
        assertTrue(stream.drain().isEmpty())
    }

    @Test fun renderOnlyFrameCannotProveThatASlowUiFrameDidNotCrossTheSwitch() {
        visit("catalog", 0)
        frame(ms)
        visit(null, 40 * ms)
        visit("details", 42 * ms)
        frame(44 * ms, ui = false)
        assertTrue(stream.drain().isEmpty())
        frame(25 * ms, 30 * ms)
        frame(60 * ms)
        visit("catalog-return", 70 * ms)
        frame(75 * ms)
        visit("leave", 90 * ms)
        frame(100 * ms)
        val healthy = stream.drain().single()
        assertEquals("catalog-return", healthy.visitId)
        assertEquals(1, healthy.total)
        assertEquals(0, healthy.slow.count)
    }

    @Test fun anExactBoundaryIsNextPeriodAndThresholdsUseNanoseconds() {
        visit("details", 0)
        var start = ms
        for (duration in listOf(16 * ms, 16 * ms + 1, 700 * ms, 700 * ms + 1)) {
            frame(start, duration)
            start += duration + 1
        }
        frame(period - 20 * ms, 20 * ms)
        frame(period + ms)
        val first = stream.drain().single()
        assertEquals(4, first.total)
        assertEquals(2, first.slow.count)
        assertEquals(684 * ms + 1, first.slow.delay)
        assertEquals(700 * ms, first.slow.maximum)
        assertEquals(1, first.frozen.count)
        assertEquals(684 * ms + 1, first.frozen.delay)
        assertEquals(700 * ms + 1, first.frozen.maximum)
        assertEquals(period, first.periodNs)
        assertEquals(epoch + 30_000, first.endMs)
        visit("leave", period + 20 * ms)
        frame(period + 21 * ms)
        val second = stream.drain().single()
        assertEquals(2, second.total)
        assertEquals(1, second.slow.count)
        assertNotEquals(first.id, second.id)
    }

    @Test fun callbackLossInvalidatesAllPotentialOwnersBeforeClosingAndRecovers() {
        visit("A", 0)
        frame(ms)
        visit("B", 10 * ms)
        frame(12 * ms, ui = false)
        visit("C", 20 * ms)
        frame(22 * ms, lost = 2)
        visit("D", 30 * ms)
        frame(32 * ms)
        visit("leave", 40 * ms)
        frame(42 * ms)
        assertEquals(listOf("D"), stream.drain().map { it.visitId })
    }

    @Test fun backgroundOrTeardownWithoutAQualifiedCloserHasNoReport() {
        visit("screen", 0)
        frame(ms, 800 * ms)
        visit(null, 1_000 * ms)
        assertTrue(stream.drain().isEmpty())
        val newRegistration = FrameVisitWindows()
        newRegistration.visit("screen", 5_000 * ms, epoch + 5_000)
        // A callback from a frame that started asleep crosses the start of the new registration.
        newRegistration.frame(4_990 * ms, 30 * ms, 0, true, 5_020 * ms, epoch + 5_020)
        newRegistration.visit("next", 5_050 * ms, epoch + 5_050)
        newRegistration.frame(5_051 * ms, ms, 0, true, 5_052 * ms, epoch + 5_052)
        assertTrue(newRegistration.drain().isEmpty())
    }

    @Test fun shortCrossingIsExcludedButHealthyFramesRemainAvailable() {
        visit("A", 0)
        frame(ms)
        visit("B", 50 * ms)
        frame(49 * ms, 4 * ms)
        frame(55 * ms)
        visit("leave", 60 * ms)
        frame(61 * ms)
        assertEquals(listOf(1, 1), stream.drain().map { it.total })
    }

    @Test fun duplicateOrUnorderedFrameCannotCreateAnotherZero() {
        visit("A", 0)
        frame(ms)
        frame(ms)
        visit(null, 50 * ms)
        frame(52 * ms)
        assertTrue(stream.drain().isEmpty())
    }

    @Test fun lateFrameKeepsOnlyReportsConfirmedBeforeItStarted() {
        visit("earlier", 0)
        frame(ms, 18 * ms)
        visit("affected", 30 * ms)
        frame(35 * ms)
        visit("unfinished", 60 * ms)
        frame(65 * ms)
        // "affected" was queued as a healthy visit, but this late slow frame belongs to it.
        stream.frame(40 * ms, 18 * ms, 0, true, 80 * ms, epoch + 80)
        frame(90 * ms)
        val report = stream.drain().single()
        assertEquals("earlier", report.visitId)
        assertEquals(1, report.slow.count)
        assertTrue(stream.failed)
        assertTrue(stream.drain().isEmpty())
    }

    @Test fun unboundedTimingOrLossCannotProveQueuedReports() {
        for ((duration, dropped) in listOf(0L to 0, ms to 1)) {
            val t = FrameVisitWindows()
            t.visit("queued", 0, epoch)
            t.frame(ms, ms, 0, true, 2 * ms, epoch + 2)
            t.visit("tail", 10 * ms, epoch + 10)
            t.frame(15 * ms, ms, 0, true, 16 * ms, epoch + 16)
            t.frame(15 * ms, duration, dropped, true, 20 * ms, epoch + 20)
            assertTrue(t.failed)
            assertTrue(t.drain().isEmpty())
        }
    }

    @Test fun lateFrameAfterTheScreenSwitchDoesNotInvalidateThePreviousVisit() {
        for (lateStart in listOf(35L, 40L)) {
            val t = FrameVisitWindows()
            t.visit("outgoing", 0, epoch)
            t.frame(ms, 18 * ms, 0, true, 19 * ms, epoch + 19)
            t.visit(null, 30 * ms, epoch + 30)
            t.visit("next", 40 * ms, epoch + 40)
            t.frame(70 * ms, ms, 0, true, 71 * ms, epoch + 71)
            t.frame(lateStart * ms, 18 * ms, 0, true, 80 * ms, epoch + 80)
            assertTrue(t.failed)
            val expected = if (lateStart == 40L) listOf("outgoing") else emptyList()
            assertEquals(expected, t.drain().map { it.visitId })
        }
    }

    @Test fun aSecondLateCallbackCanInvalidateAnUndrainedReport() {
        visit("first", 0)
        frame(ms)
        visit("next", 30 * ms)
        frame(35 * ms)
        visit("tail", 60 * ms)
        frame(65 * ms)
        stream.frame(40 * ms, 18 * ms, 0, true, 80 * ms, epoch + 80)
        assertTrue(stream.failed)
        // The second late callback belongs to "first", which would otherwise report zero.
        stream.frame(5 * ms, 18 * ms, 0, true, 81 * ms, epoch + 81)
        assertTrue(stream.drain().isEmpty())
    }

    @Test fun anotherLateCallbackCanRetractAnOlderVisitAfterReattachmentFails() {
        visit("earlier", 0)
        frame(ms)
        visit("affected", 30 * ms)
        frame(35 * ms)
        visit("tail", 60 * ms)
        frame(65 * ms)
        stream.detach()
        stream.attach("tail", 70 * ms, epoch + 70)

        stream.frame(40 * ms, 18 * ms, 0, true, 80 * ms, epoch + 80)
        assertTrue(stream.failed)
        stream.frame(5 * ms, 18 * ms, 0, true, 81 * ms, epoch + 81)
        assertTrue(stream.drain().isEmpty())
    }

    @Test fun renderOnlyFrameFinishingAfterReattachmentCanCrossARetainedVisit() {
        visit("earlier", 0)
        frame(ms)
        visit("affected", 30 * ms)
        frame(35 * ms)
        visit("tail", 60 * ms)
        frame(61 * ms)
        stream.detach()
        stream.attach("tail", 70 * ms, epoch + 70)

        // The completion is in order, but the slow frame started on "affected".
        frame(40 * ms, 38 * ms, ui = false)
        frame(81 * ms)
        visit("recovered", 90 * ms)
        frame(91 * ms)
        visit("next", 100 * ms)
        frame(101 * ms)
        assertEquals(listOf("earlier", "recovered"), stream.drain().map { it.visitId })
    }

    @Test fun unboundedLossFromOldListenerCannotInvalidateItsReplacement() {
        visit("first", 0)
        frame(ms)
        visit("second", 10 * ms)
        frame(11 * ms)
        visit("tail", 20 * ms)
        frame(21 * ms)
        val through = stream.detach()
        stream.attach("tail", 30 * ms, epoch + 30)
        frame(31 * ms)
        visit("current", 40 * ms)
        frame(41 * ms)

        stream.frame(21 * ms, ms, 1, true, 45 * ms, epoch + 45, detachedThrough = through)
        visit("next", 50 * ms)
        frame(51 * ms)
        assertEquals(listOf("current"), stream.drain().map { it.visitId })
    }

    @Test fun rendererAndConsumerBacklogsStayBoundedWithoutMergingVisits() {
        repeat(160) { n ->
            visit("visit$n", n * 10 * ms)
            frame(n * 10 * ms + ms, ui = false)
        }
        visit("leave", 1_600 * ms)
        frame(1_610 * ms)
        // One of the bounded pending slots belongs to the still-open visit after the switch.
        assertEquals((97 until 160).map { "visit$it" }, stream.drain().map { it.visitId })
        repeat(160) { n ->
            val at = (1_700 + n * 10) * ms
            visit("more$n", at)
            frame(at + ms)
        }
        visit("end", 3_300 * ms)
        frame(3_310 * ms)
        assertEquals((96 until 160).map { "more$it" }, stream.drain().map { it.visitId })
    }

    @Test fun aFastFrameEntirelyInsideTheRouteChangeMakesBothDenominatorsUnknown() {
        for (deliveredDuringSwitch in listOf(true, false)) {
            val t = FrameVisitWindows()
            t.visit("A", 0, epoch)
            t.frame(ms, ms, 0, true, 2 * ms, epoch + 2)
            t.visit(null, 40 * ms, epoch + 40)
            if (!deliveredDuringSwitch) t.visit("B", 45 * ms, epoch + 45)
            t.frame(41 * ms, ms, 0, true, 47 * ms, epoch + 47)
            if (deliveredDuringSwitch) t.visit("B", 48 * ms, epoch + 48)
            t.frame(50 * ms, ms, 0, true, 51 * ms, epoch + 51)
            t.visit("C", 60 * ms, epoch + 60)
            t.frame(70 * ms, ms, 0, true, 71 * ms, epoch + 71)
            assertTrue(t.drain().isEmpty())
        }
    }

    @Test fun slowFrameEndingExactlyAtTheOwnershipCutInvalidatesOnlyTheOutgoingVisit() {
        visit("A", 0)
        frame(ms)
        visit(null, 40 * ms)
        visit("B", 40 * ms)
        frame(20 * ms, 20 * ms)
        frame(55 * ms)
        visit("end", 60 * ms)
        frame(65 * ms)
        val b = stream.drain().single()
        assertEquals("B", b.visitId)
        assertEquals(1, b.total)
        assertEquals(0, b.slow.count)
        assertEquals(0, b.frozen.count)
    }
}

package com.energy.ledger.data

import androidx.compose.ui.geometry.Rect
import com.energy.ledger.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class GuideSessionTest {
    private var saved = 0
    private var checks = 0
    private fun session(show: Boolean = true) = GuideSession(CoroutineScope(Dispatchers.Unconfined),
        claim = { checks++; if (show) GuideLaunch.FIRST else GuideLaunch.SILENT },
        persist = { saved++ }, onError = { fail(it) })

    @Test fun startsOnceKeepsItsStepAndDoesNotPersistUntilTheLastTap() {
        val guide = session()
        guide.start()
        guide.previous()
        GuideTargetId.entries.forEachIndexed { i, target ->
            guide.start()
            val shown = GuidePhase.Showing(target, replayMode = false)
            assertEquals(shown, guide.phase.value)
            if (i > 0) {
                guide.previous()
                assertEquals(shown.copy(target = GuideTargetId.entries[i - 1]), guide.phase.value)
                guide.next()
            }
            assertEquals(0, saved)
            guide.next()
        }
        guide.next()
        guide.skip()
        assertEquals(1, checks)
        assertEquals(1, saved)
        assertEquals(GuidePhase.Permissions, guide.phase.value)
        guide.permissionsHandled()
        guide.start()
        assertEquals(GuidePhase.Ready, guide.phase.value)
    }

    @Test fun skipAtEveryStepAndBackFromOneEachCloseOnce() {
        for (index in GuideTargetId.entries.indices) {
            val guide = session()
            guide.start()
            repeat(index) { guide.next() }
            guide.skip()
            guide.skip()
            assertEquals(index + 1, saved)
            assertEquals(GuidePhase.Permissions, guide.phase.value)
        }
        val guide = session()
        guide.start()
        guide.next()
        guide.back()
        assertEquals(GuidePhase.Showing(GuideTargetId.ENERGY, false), guide.phase.value)
        guide.back()
        assertEquals(GuidePhase.Permissions, guide.phase.value)
        assertEquals(GuideTargetId.entries.size + 1, saved)
    }

    @Test fun permissionsWaitForCompletionAndReplayNeverCommitsOrRequestsThem() = runBlocking {
        for (seen in listOf(true, false)) {
            val disk = CompletableDeferred<Unit>()
            val guide = GuideSession(CoroutineScope(coroutineContext + Dispatchers.Unconfined),
                { if (seen) GuideLaunch.SILENT else GuideLaunch.FIRST },
                { disk.await(); saved++ }, { fail(it) })
            guide.start()
            if (!seen) {
                guide.skip()
                assertEquals(GuidePhase.Waiting, guide.phase.value)
                guide.start()
                assertEquals(0, saved)
                disk.complete(Unit)
            }
            assertEquals(GuidePhase.Permissions, guide.phase.value)
            guide.permissionsHandled()
            val prior = saved
            repeat(2) { trial ->
                guide.replay()
                assertEquals(GuidePhase.Showing(GuideTargetId.ENERGY, true), guide.phase.value)
                if (trial == 0) repeat(GuideTargetId.entries.size) { guide.next() } else guide.skip()
                assertEquals(GuidePhase.Ready, guide.phase.value)
                assertEquals(prior, saved)
            }
        }
    }

    private val safe = Rect(0f, 24f, 360f, 756f)
    private fun place(target: Rect?, area: Rect = safe) = guidePlacement(area, target, 680f, 7f, 16f, 164f)

    @Test fun missingEmptyNonFiniteClippedOrOversizedTargetsSafelyCenter() {
        for (bad in listOf(null, Rect.Zero, Rect(1f, 2f, 1f, 10f), Rect(Float.NaN, 1f, 10f, 30f),
            Rect(10f, -12f, 340f, 10f), Rect(10f, 650f, 340f, 711f), Rect(10f, 32f, 340f, 670f))) {
            assertEquals(GuidePlacement(), place(bad))
        }
        assertEquals(GuidePlacement(), place(Rect(20f, 60f, 300f, 160f), Rect(0f, 40f, 320f, 230f)))
    }

    @Test fun cutoutUsesSevenPixelsAtUnitDensityAndTheCardAlwaysAvoidsIt() {
        val upper = Rect(14f, 60f, 346f, 185f)
        assertEquals(GuidePlacement(GuideSide.BELOW, Rect(7f, 53f, 353f, 192f)), place(upper))
        val lower = Rect(18f, 550f, 340f, 650f)
        assertEquals(GuidePlacement(GuideSide.ABOVE, lower.inflate(7f)), place(lower))
    }

    @Test fun scrollsInBothDirectionsKeepsTheDockClearAndSettles() {
        fun delta(r: Rect) = guideScrollDelta(safe, r, 680f, 7f, 16f, 164f)
        for (y in listOf(-200f, 75f, 782f, 1300f)) {
            val original = Rect(14f, y, 346f, y + 82f)
            val shift = delta(original)
            val scrolled = original.translate(0f, -shift.toFloat())
            assertEquals(0, delta(scrolled))
            assertNotNull(place(scrolled).hole)
            assertTrue(scrolled.top >= 31f && scrolled.bottom <= 673f)
        }
        assertEquals(0, delta(Rect(0f, 0f, 100f, 900f)))
    }
}

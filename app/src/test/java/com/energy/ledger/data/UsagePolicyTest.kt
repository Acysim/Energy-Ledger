package com.energy.ledger.data

import com.energy.ledger.domain.*
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class UsagePolicyTest {
    private val activities = Seed.activities(0)
    private val rule = Seed.rules(activities).single { it.packageName == "tv.danmaku.bili" }
    private val activity = activities.single { it.id == rule.mappedActivityId }
    private val date = LocalDate.of(2026, 12, 22)
    private val start = date.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val events = listOf(Signal(start, SignalKind.RESUME, rule.packageName))

    private fun span(minutes: Int): Span {
        val end = start + minutes * MINUTE_MS
        return ScreenEngine.sessions(events + Signal(end, SignalKind.PAUSE, rule.packageName), end).single()
    }

    private fun imported(span: Span = span(60)): EnergyLog {
        val effect = ScreenEngine.effect(span, rule.defaultPolarity, rule.defaultRatePerHour,
            rule.overtimeDecayMin, rule.lateNightFlipDrain, ZoneOffset.UTC)
        return EnergyLog(
            logicalDate = date.toString(), activityId = activity.id, activityNameSnapshot = activity.name,
            startedAt = span.start, endedAt = span.end, durationMin = span.minutes,
            source = "auto_screen_time", packageName = span.pkg, externalRefKey = SyncPolicy.key(span),
            polarity = effect.polarity, feedbackTier = rule.defaultFeedbackTier,
            usedRatePerHour = effect.points * 60 / span.minutes
        )
    }

    @Test fun confirmedEndMayShortenOldOvercountButNotEditedOrDeletedRows() {
        val wrong = imported(span(40))
        val correct = span(8)
        assertTrue(SyncPolicy.acceptsScreen(wrong, correct))
        assertFalse(SyncPolicy.acceptsScreen(wrong.copy(isUserOverridden = true), correct))
        assertFalse(SyncPolicy.acceptsScreen(wrong.copy(isDeleted = true), correct))
        assertFalse(SyncPolicy.acceptsScreen(imported(correct), correct))
    }

    @Test fun shortConfirmedExitRetractsOnlyUnmodifiedSameDayAutomaticOvercount() {
        val old = imported(span(40))
        val now = start + 45 * MINUTE_MS
        fun retract(row: EnergyLog, actual: Span) =
            SyncPolicy.correction(row, actual, date.toString(), rule, now)
        for (actual in listOf(span(2), Span(rule.packageName, start, start + 55_000L, 0))) {
            val fixed = requireNotNull(retract(old, actual))
            assertTrue(fixed.isDeleted)
            assertNull(fixed.externalRefKey)
            assertNull(retract(fixed, actual))
            assertNull(retract(old.copy(isUserOverridden = true), actual))
            assertNull(retract(old.copy(isDeleted = true), actual))
            assertNull(retract(old.copy(logicalDate = date.minusDays(1).toString()), actual))
            assertNull(retract(old, actual.copy(start = start + 1)))
        }
        assertNull(retract(old, span(3)))
    }

    @Test fun sleepEndPolicyIsIdempotentAndOnlyAllowsExtensions() {
        val first = span(60)
        val extended = span(75)
        val key = SyncPolicy.key(first)
        assertEquals(key, SyncPolicy.key(extended))
        assertNotEquals(key, SyncPolicy.key(first.copy(pkg = "music")))
        assertNotEquals(key, SyncPolicy.key(first.copy(start = start + 1)))
        assertTrue(SyncPolicy.accepts(null, first.end))
        val row = imported(first)
        assertEquals(key, row.externalRefKey)
        assertFalse(SyncPolicy.accepts(row, first.end))
        assertFalse(SyncPolicy.accepts(row, span(59).end))
        assertTrue(SyncPolicy.accepts(row, extended.end))
        val longer = imported(extended)
        assertFalse(SyncPolicy.accepts(longer, extended.end))
        assertFalse(SyncPolicy.accepts(longer, first.end))
    }

    @Test fun editedAndDeletedRowsRejectLaterExtensionsEvenWhenTheirDurationWasShortened() {
        val original = imported()
        val edited = original.copy(isUserOverridden = true, durationMin = 30, endedAt = start + 30 * MINUTE_MS)
        val deleted = original.copy(isDeleted = true, deletedAt = original.endedAt)
        for (locked in listOf(edited, deleted, deleted.copy(isUserOverridden = true))) {
            assertEquals(SyncPolicy.key(span(60)), locked.externalRefKey)
            assertFalse(SyncPolicy.accepts(locked, span(60).end))
            assertFalse(SyncPolicy.accepts(locked, span(150).end))
        }
    }

    @Test fun veryTiringOverrideChangesFollowingAmplifierTrainsDrainAndStaysLockedAfterDeletion() {
        val original = imported()
        val drain = Seed.models(activity, 0).single { it.polarity == "drain" }
        val changed = original.copy(polarity = "drain", feedbackTier = 3,
            isUserOverridden = true, usedRatePerHour = drain.learnedRatePerHour)
        val edited = changed.entry(activity)
        val prior = edited.copy(id = "prior", startedAt = start - 180 * MINUTE_MS, durationMin = 180)
        val later = edited.copy(id = "later", startedAt = original.endedAt)
        fun replay(row: EnergyLog) = EnergyEngine.replay(listOf(later, row.entry(activity), prior))

        assertEquals("restore", original.polarity)
        assertEquals(40.0, replay(original).predictedEndEnergy, 1e-8)
        val result = replay(changed)
        val line = result.lines.single { it.id == changed.id }
        assertEquals(46.0, line.energyBefore, 1e-8)
        assertEquals(28.0, line.energyAfter, 1e-8)
        assertEquals(-20.7, result.lines.last().deltaEnergy, 1e-8)
        assertEquals(7.3, result.predictedEndEnergy, 1e-8)

        val learned = EnergyEngine.learn(drain.learnedRatePerHour, drain.priorRatePerHour, drain.rateMin,
            drain.rateMax, drain.sampleCount, drain.emaAbsError, edited, line.energyBefore)
        assertEquals(1, learned.sampleCount)
        assertEquals(22.2, learned.rate, 1e-8)
        assertFalse(SyncPolicy.accepts(changed, span(90).end))
        assertEquals(result, replay(changed))

        val deleted = changed.copy(isDeleted = true, deletedAt = changed.endedAt)
        assertEquals(original.externalRefKey, deleted.externalRefKey)
        assertFalse(SyncPolicy.accepts(deleted, span(90).end))
        assertEquals(EnergyEngine.replay(listOf(prior, later)), replay(deleted))
    }

    @Test fun screenRatesAreAlreadyAdjustedAndZeroCreditIsSafeToReplay() {
        val work = activities.single { it.code == "work" }
        val screen = imported(span(150)).copy(activityId = work.id)
        assertEquals("convex_fatigue", work.durationCurveType)
        val entry = screen.entry(work)
        assertEquals("linear", entry.curve)
        val spent = entry.copy(id = "prior", startedAt = start - 60 * MINUTE_MS,
            durationMin = 60, polarity = "drain", rate = 18.0)
        assertEquals(97.0, EnergyEngine.replay(listOf(spent, entry)).predictedEndEnergy, 1e-8)
        val neutral = screen.copy(usedRatePerHour = 0.0).entry(work)
        assertEquals(82.0, EnergyEngine.replay(listOf(spent, neutral)).predictedEndEnergy, 1e-8)
    }

    @Test fun perAppThresholdAppliesAfterMergingAndBothSwitchesAreRespected() {
        val fragments = events + Signal(start + 2 * MINUTE_MS, SignalKind.PAUSE, rule.packageName) +
            Signal(start + 5 * MINUTE_MS, SignalKind.RESUME, rule.packageName) +
            Signal(start + 8 * MINUTE_MS, SignalKind.PAUSE, rule.packageName)
        val merged = ScreenEngine.sessions(fragments, start + 8 * MINUTE_MS).single()
        assertFalse(SyncPolicy.accepts(rule, span(2)))
        assertTrue(SyncPolicy.accepts(rule, span(3)))
        assertTrue(SyncPolicy.accepts(rule, merged))
        assertFalse(SyncPolicy.accepts(rule.copy(minThresholdMin = 6), merged))
        assertTrue(SyncPolicy.accepts(rule.copy(minThresholdMin = 4), span(4)))
        assertFalse(SyncPolicy.accepts(rule.copy(isIgnored = true), merged))
        assertFalse(SyncPolicy.accepts(rule.copy(autoImportEnabled = false), merged))
    }

    @Test fun inferredSleepTierUsesNetMinutesAtBothBoundariesWhileNapsStayNeutral() {
        fun tier(minutes: Int, nap: Boolean = false) = SyncPolicy.tier(
            Rest(start, start + (minutes + 8) * MINUTE_MS, minutes, 1, 8, 0.9, nap)
        )
        assertEquals(1, tier(329))
        assertEquals(2, tier(330))
        assertEquals(2, tier(431))
        assertEquals(3, tier(432))
        assertEquals(2, tier(20, nap = true))
        assertEquals(2, tier(120, nap = true))
    }
}

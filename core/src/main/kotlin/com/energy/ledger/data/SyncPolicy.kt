package com.energy.ledger.data

import com.energy.ledger.domain.*

object SyncPolicy {
    // Start is independent of the current cutoff, timezone and the next poll's end time.
    fun key(span: Span) = "screen:${span.pkg}:${span.start}"
    fun accepts(previous: EnergyLog?, end: Long): Boolean = previous == null ||
        (!previous.isUserOverridden && !previous.isDeleted && end > previous.endedAt)

    // A late close event can correct a longer provisional session imported by older releases.
    fun acceptsScreen(previous: EnergyLog?, span: Span): Boolean = previous == null ||
        (!previous.isDeleted && !previous.isUserOverridden &&
            (previous.endedAt != span.end || previous.durationMin != span.minutes))

    /** Withdraw a disproven automatic charge. Free the key so later real usage can qualify.
     * A missing event or a changed threshold alone cannot withdraw an existing row. */
    fun correction(previous: EnergyLog?, span: Span, date: String, rule: AppEnergyRule, now: Long): EnergyLog? {
        if (previous == null || previous.source != "auto_screen_time" || previous.logicalDate != date ||
            previous.externalRefKey != key(span) || previous.startedAt != span.start ||
            previous.isDeleted || previous.isUserOverridden || previous.endedAt <= span.end ||
            span.end <= span.start || span.minutes >= rule.minThresholdMin || span.minutes >= previous.durationMin ||
            rule.isIgnored || !rule.autoImportEnabled) return null
        return previous.copy(isDeleted = true, deletedAt = now, updatedAt = now, externalRefKey = null)
    }

    fun accepts(rule: AppEnergyRule, span: Span) = rule.autoImportEnabled && !rule.isIgnored &&
        span.minutes >= rule.minThresholdMin.coerceAtLeast(1)

    fun tier(rest: Rest) = when {
        rest.nap -> 2
        rest.minutes < 330 -> 1
        rest.minutes < 432 -> 2
        else -> 3
    }
}

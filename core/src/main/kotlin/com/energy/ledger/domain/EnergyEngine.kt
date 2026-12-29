package com.energy.ledger.domain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow

/** Snapshot at the time of recording. Replay must never consult a live, newly learned rate. */
data class Entry(
    val id: String,
    val startedAt: Long,
    val durationMin: Int,
    val polarity: String,
    val feedbackTier: Int,
    val curve: String,
    val rate: Double,
    val mentalWeight: Double,
    val physicalWeight: Double,
    val emotionalWeight: Double,
    val isDeleted: Boolean = false,
    val createdAt: Long = startedAt
) {
    init {
        require(durationMin > 0 && feedbackTier in 1..3)
        require(polarity == "drain" || polarity == "restore")
        require(rate.isFinite() && rate >= 0.0)
        require(mentalWeight >= 0 && physicalWeight >= 0 && emotionalWeight >= 0)
        require(abs(mentalWeight + physicalWeight + emotionalWeight - 1.0) < 1e-6)
    }
}

data class Line(
    val id: String,
    val energyBefore: Double,
    val energyAfter: Double,
    val deltaEnergy: Double,
    val mentalDelta: Double,
    val physicalDelta: Double,
    val emotionalDelta: Double
)

data class Replay(
    val maxEnergy: Double,
    val sleepDebtPenalty: Double,
    val sleepQualityBonus: Double,
    val sleepDurationMin: Int?,
    val sleepFeedbackTier: Int?,
    val totalDrain: Double,
    val totalRestore: Double,
    val predictedEndEnergy: Double,
    val lines: List<Line>
)

data class Learning(
    val rate: Double,
    val sampleCount: Int,
    val emaAbsError: Double,
    val confidence: String,
    val residual: Double,
    val alpha: Double
)

object EnergyEngine {
    fun logicalDate(time: LocalDateTime, cutoff: Int = 240): LocalDate {
        require(cutoff in 0..480)
        return time.minusMinutes(cutoff.toLong()).toLocalDate()
    }

    fun logicalDate(start: LocalDateTime, end: LocalDateTime, isSleep: Boolean, cutoff: Int = 240) =
        logicalDate(if (isSleep) end else start, cutoff)

    fun crossesCutoff(start: LocalDateTime, end: LocalDateTime, cutoff: Int = 240) =
        logicalDate(start, cutoff) != logicalDate(end, cutoff)

    fun stage(onboarding: LocalDate, today: LocalDate, activeDays: Int): String {
        val age = ChronoUnit.DAYS.between(onboarding, today) + 1
        val samples = minOf(age, activeDays.toLong())
        return when {
            samples < 8 -> "cold_start"
            samples < 30 -> "calibrating"
            else -> "mature"
        }
    }

    fun calibrate(scale: Double, status: String): Double {
        val step = when (status) {
            "higher_than_felt" -> 0.03
            "lower_than_felt" -> -0.03
            else -> 0.0
        }
        return (scale + step).coerceIn(0.70, 1.35)
    }

    fun durationFactor(durationMin: Int, curve: String): Double {
        require(durationMin > 0)
        val hours = durationMin / 60.0
        return when (curve) {
            "linear" -> hours
            "convex_fatigue" -> hours + 0.12 * (hours - 1.5).coerceAtLeast(0.0).pow(1.5)
            "inverted_u_recovery" -> when {
                durationMin < 20 -> smooth(durationMin / 20.0)
                durationMin <= 35 -> 1.0
                durationMin < 60 -> 1.0 - 0.35 * smooth((durationMin - 35) / 25.0)
                else -> 0.65
            }
            "sleep_cap" -> (hours / 7.5).coerceAtMost(1.0)
            else -> error("Unknown duration curve: $curve")
        }
    }

    private fun smooth(t: Double) = t * t * (3 - 2 * t)

    fun amplifier(energyBefore: Double, polarity: String) = when {
        polarity != "drain" -> 1.0
        energyBefore < 20.0 -> 1.28
        energyBefore < 35.0 -> 1.15
        else -> 1.0
    }

    fun confidence(sampleCount: Int, emaAbsError: Double, prior: Double) = when {
        sampleCount < 3 -> "low"
        sampleCount >= 10 && emaAbsError <= prior * 0.25 -> "high"
        else -> "medium"
    }

    fun learn(
        rate: Double,
        prior: Double,
        minRate: Double,
        maxRate: Double,
        sampleCount: Int,
        emaAbsError: Double,
        entry: Entry,
        energyBefore: Double
    ): Learning {
        val anchor = if (entry.polarity == "drain") {
            when (entry.feedbackTier) { 1 -> 9.0; 2 -> 18.0; else -> 32.0 }
        } else {
            when (entry.feedbackTier) { 1 -> 7.5; 2 -> 17.0; else -> 29.0 }
        }
        val alpha = if (sampleCount < 3) 0.30 else 0.18
        val target = anchor / (durationFactor(entry.durationMin, entry.curve) *
            amplifier(energyBefore, entry.polarity))
        val residual = target - rate
        val updated = (rate + alpha * residual).coerceIn(minRate, maxRate)
        val error = emaAbsError + alpha * (abs(residual) - emaAbsError)
        return Learning(updated, sampleCount + 1, error,
            confidence(sampleCount + 1, error, prior), residual, alpha)
    }

    // Below 6.5 h, each missing half-hour costs eight points. Otherwise the
    // deficit tapers to zero at 7.5 h. Poor quality costs five extra points.
    private fun sleepPenalty(sleep: Entry): Double {
        val debt = if (sleep.durationMin < 390) {
            8.0 * ceil((390 - sleep.durationMin) / 30.0)
        } else {
            30.0 * (1.0 - durationFactor(sleep.durationMin, sleep.curve))
        }
        return debt + if (sleep.feedbackTier == 1) 5.0 else 0.0
    }

    /** Shared by replay and the read-only "what if" controls. */
    fun afterActivity(before: Double, cap: Double, polarity: String, minutes: Int,
                      curve: String, rate: Double, scale: Double): Double {
        val change = when {
            curve == "sleep_cap" -> 0.0
            polarity == "drain" -> -scale * rate * durationFactor(minutes, curve) * amplifier(before, polarity)
            else -> rate * durationFactor(minutes, curve)
        }
        return (before + change).coerceIn(0.0, cap)
    }

    /** Rebuild one logical day. The longest main sleep sets the cap exactly once. */
    fun replay(
        entries: List<Entry>,
        scale: Double = 1.0,
        baseMax: Double = 100.0,
        minMax: Double = 60.0
    ): Replay {
        val ordered = entries.filterNot { it.isDeleted }
            .sortedWith(compareBy(Entry::startedAt, Entry::createdAt, Entry::id))
        val sleep = ordered.filter { it.curve == "sleep_cap" }.maxByOrNull { it.durationMin }
        val penalty = sleep?.let(::sleepPenalty) ?: 0.0
        val bonus = if (sleep?.feedbackTier == 3 && sleep.durationMin in 420..510) 5.0 else 0.0
        val cap = (baseMax - penalty + bonus).coerceIn(minMax, baseMax)
        var energy = cap
        var drain = 0.0
        var restore = 0.0
        val lines = ordered.map { entry ->
            val before = energy
            energy = afterActivity(before, cap, entry.polarity, entry.durationMin, entry.curve, entry.rate, scale)
            // Count only usable energy, so the three channels and day totals reconcile.
            val delta = energy - before
            if (delta < 0) drain -= delta else restore += delta
            Line(entry.id, before, energy, delta, delta * entry.mentalWeight,
                delta * entry.physicalWeight, delta * entry.emotionalWeight)
        }
        return Replay(cap, penalty, bonus, sleep?.durationMin, sleep?.feedbackTier,
            drain, restore, energy, lines)
    }
}

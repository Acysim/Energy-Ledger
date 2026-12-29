package com.energy.ledger.domain

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

enum class SignalKind { RESUME, PAUSE, ON, OFF, UNLOCK, POWER_ON, POWER_OFF, ALARM, MOTION, INTERACTION, STOP, LOCK, SHUTDOWN }

/** Timestamps use epoch milliseconds, independent of the local day boundary. */
data class Signal(val at: Long, val kind: SignalKind, val pkg: String = "")
data class Span(val pkg: String, val start: Long, val end: Long, val minutes: Int)
data class Effect(val polarity: String, val points: Double)

const val MINUTE_MS = 60_000L

object ScreenEngine {
    private val ignored = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.keyguard",
        "com.android.launcher", "com.android.launcher3", "com.google.android.apps.nexuslauncher",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.energy.ledger", "com.energy.ledger.verification"
    )

    private class Run(val pkg: String, val start: Long, var end: Long, var used: Long)

    /** Preserve millisecond boundaries, even for visits shorter than a minute. */
    fun closedIntervals(events: List<Signal>, now: Long, excluded: Set<String> = emptySet(),
                        onOpen: ((String, Long) -> Unit)? = null): List<Span> {
        val closed = mutableListOf<Span>()
        var foreground: Signal? = null
        var dark = false
        fun finish(end: Long) {
            val start = foreground ?: return
            foreground = null
            if (end <= start.at) return
            closed += Span(start.pkg, start.at, end, ((end - start.at) / MINUTE_MS).toInt())
        }
        for (event in events.sortedBy { it.at }) {
            if (event.at > now) break
            when (event.kind) {
                SignalKind.RESUME -> {
                    if (foreground?.pkg == event.pkg) continue
                    finish(event.at)
                    if (!dark) foreground = event
                }
                // A late STOP from the previous package must not end its successor.
                SignalKind.PAUSE, SignalKind.STOP ->
                    if (event.pkg.isBlank() || foreground?.pkg == event.pkg) finish(event.at)
                SignalKind.OFF, SignalKind.LOCK, SignalKind.SHUTDOWN -> {
                    finish(event.at)
                    dark = true
                }
                SignalKind.ON, SignalKind.UNLOCK -> dark = false
                else -> Unit
            }
        }
        // The query end is not evidence of use. An open tail can close on the next poll.
        foreground?.takeIf { it.pkg.isNotBlank() && it.pkg !in excluded && it.pkg !in ignored }
            ?.let { onOpen?.invoke(it.pkg, it.at) }
        return closed.filterNot { it.pkg.isBlank() || it.pkg in ignored || it.pkg in excluded }
    }

    fun sessions(events: List<Signal>, now: Long, excluded: Set<String> = emptySet()): List<Span> =
        mergeIntervals(closedIntervals(events, now, excluded))

    /** Merge chronological visits per package. Gaps affect grouping but never count as usage. */
    fun mergeIntervals(intervals: List<Span>, includeSubMinute: Boolean = false): List<Span> {
        val runs = mutableListOf<Run>()
        val latest = mutableMapOf<String, Run>()
        for (visit in intervals) {
            val previous = latest[visit.pkg]
            val duration = visit.end - visit.start
            if (previous != null && visit.start - previous.end <= 3 * MINUTE_MS) {
                previous.end = visit.end
                previous.used += duration
            } else {
                val run = Run(visit.pkg, visit.start, visit.end, duration)
                runs += run
                latest[visit.pkg] = run
            }
        }
        return runs.mapNotNull {
            val minutes = (it.used / MINUTE_MS).toInt()
            if (minutes > 0 || includeSubMinute) Span(it.pkg, it.start, it.end, minutes) else null
        }
    }

    fun effect(
        span: Span, polarity: String, hourly: Double, decay: Int = 90, flip: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault()
    ): Effect {
        require(polarity == "drain" || polarity == "restore")
        require(hourly.isFinite() && hourly >= 0 && span.minutes >= 0 && span.end > span.start)
        if (polarity == "drain") return Effect(polarity, hourly * span.minutes / 60)

        val cap = decay.takeIf { it > 0 } ?: 90
        fun credit(elapsed: Double): Double {
            val t = elapsed.coerceAtMost(cap.toDouble())
            return t.coerceAtMost(60.0) + (t - 60.0).coerceAtLeast(0.0) / 2
        }

        // Split on local midnight and 04:00, including clock changes. Distribute active
        // minutes proportionally across a merged span, never credit the intervening gaps.
        var cursor = span.start
        var elapsed = 0.0
        var weighted = 0.0
        while (cursor < span.end) {
            val local = Instant.ofEpochMilli(cursor).atZone(zone)
            val night = local.hour < 4
            val date = local.toLocalDate()
            val boundary = if (night) date.atTime(4, 0).atZone(zone)
                else date.plusDays(1).atStartOfDay(zone)
            cursor = boundary.toInstant().toEpochMilli().coerceAtMost(span.end)
            val until = span.minutes.toDouble() * (cursor - span.start) / (span.end - span.start)
            // An overnight minute earns nothing. Optional light drain costs half the app rate.
            if (night) {
                if (flip) weighted -= (until - elapsed) / 2
            } else weighted += credit(until) - credit(elapsed)
            elapsed = until
        }
        return Effect(if (weighted < 0) "drain" else "restore", abs(weighted) * hourly / 60)
    }
}

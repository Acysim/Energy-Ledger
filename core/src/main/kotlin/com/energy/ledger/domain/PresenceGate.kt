package com.energy.ledger.domain

/** Resolve overlapping evidence before ScreenEngine groups visits or rounds down partial minutes. */
object PresenceGate {
    private fun span(pkg: String, a: Long, b: Long) = Span(pkg, a, b, ((b - a) / MINUTE_MS).toInt())

    fun intervals(foreground: List<Span>, history: PresenceHistory): List<Span> {
        if (history.pages.isEmpty() && history.media.isEmpty()) return foreground
        val pages = history.pages.groupBy { it.browser }.mapValues { (_, group) -> group.sortedBy { it.at } }
        val inputs = buildList {
            for (visit in foreground) {
                if (visit.pkg in history.games || visit.pkg in PresenceKeys.games || visit.pkg.startsWith("game:")) {
                    add(ActivityPresence(PresenceKind.GAME, visit))
                    continue
                }
                var key = visit.pkg
                var start = visit.start
                fun emit(end: Long) {
                    if (end > start) add(ActivityPresence(if (key.startsWith("web:")) PresenceKind.FOREGROUND_WEB
                        else PresenceKind.FOREGROUND_APP, span(key, start, end)))
                }
                // Never carry a previous browser session's site across a pause, lock or app switch.
                val events = pages[visit.pkg]
                if (events != null) {
                    var first = events.binarySearchBy(visit.start) { it.at }
                    if (first < 0) first = -first - 1
                    for (i in first until events.size) {
                        val mark = events[i]
                        if (mark.at >= visit.end) break
                        val next = mark.key?.takeIf { it.startsWith("web:") } ?: visit.pkg
                        if (next == key) continue
                        val boundary = if (i == first && mark.at - visit.start < 2000) visit.start else mark.at
                        emit(boundary)
                        key = next
                        start = boundary
                    }
                }
                emit(visit.end)
            }
            for (music in history.media) if (music.pkg.startsWith("media:"))
                add(ActivityPresence(PresenceKind.BACKGROUND_MEDIA, music))
        }
        return resolve(inputs, history.exclusive)
    }

    /** Sweep half-open intervals. A paused player disappears at the event time, without a grace period. */
    fun resolve(observations: List<ActivityPresence>, exclusive: Boolean = true): List<Span> {
        val byTime = sortedMapOf<Long, MutableList<Pair<ActivityPresence, Boolean>>>()
        observations.distinct().filter { it.span.end > it.span.start }.forEach {
            byTime.getOrPut(it.span.start) { mutableListOf() } += it to true
            byTime.getOrPut(it.span.end) { mutableListOf() } += it to false
        }
        val rank = compareBy<ActivityPresence>({ it.kind.ordinal }, { it.span.start }, { it.span.pkg }, { it.span.end })
        val active = mutableSetOf<ActivityPresence>()
        val output = mutableListOf<Span>()
        val lastByKey = mutableMapOf<String, Int>()
        var previous: Long? = null
        for ((at, events) in byTime) {
            val start = previous
            if (start != null && active.isNotEmpty()) {
                val winner = active.maxWith(rank)
                fun append(key: String) {
                    val index = lastByKey[key]
                    if (index != null && output[index].end == start)
                        output[index] = span(key, output[index].start, at)
                    else {
                        lastByKey[key] = output.size
                        output.add(span(key, start, at))
                    }
                }
                append(winner.span.pkg)
                if (!exclusive && winner.kind != PresenceKind.BACKGROUND_MEDIA) {
                    val player = active.filter { it.kind == PresenceKind.BACKGROUND_MEDIA }.maxWithOrNull(rank)
                    if (player != null && player.span.pkg.removePrefix("media:") != winner.span.pkg)
                        append(player.span.pkg)
                }
            }
            for ((value, begin) in events) if (begin) active.add(value) else active.remove(value)
            previous = at
        }
        return output
    }
}

/** No song, artist or notification metadata. Only a playing package and a transition time. */
class PlaybackTimeline : PresenceSource {
    private var source: String? = null
    private var since = 0L
    fun change(key: String?, at: Long): Span? {
        require(key == null || key.startsWith("media:"))
        if (key == source && since <= at) return null
        val prior = current(at)
        since = at
        source = key
        return prior
    }
    private fun current(end: Long) = source?.takeIf { end > since }?.let {
        Span(it, since, end, ((end - since) / MINUTE_MS).toInt())
    }
    override fun read(from: Long, until: Long): List<ActivityPresence> {
        val row = current(until) ?: return emptyList()
        val start = maxOf(from, row.start)
        if (start >= until) return emptyList()
        return listOf(ActivityPresence(PresenceKind.BACKGROUND_MEDIA,
            row.copy(start = start, minutes = ((until - start) / MINUTE_MS).toInt())))
    }
}

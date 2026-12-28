package com.energy.ledger.data

import java.time.LocalDate

internal enum class LogWindow(val days: Int?, val title: String) {
    WEEK(7, "近 7 天"), MONTH(30, "近 30 天"), ALL(null, "全部日期")
}

internal enum class LogChange(val title: String) {
    ALL("全部"), DRAIN("消耗"), RESTORE("恢复"), FLAT("无变动");

    fun includes(delta: Double) = when (this) {
        ALL -> true
        DRAIN -> delta < 0
        RESTORE -> delta > 0
        FLAT -> delta == 0.0
    }
}

internal fun EnergyLog.sourceTitle(): String = when (source) {
    "quick_tap" -> if (note == REST_NOTE) "回血计时" else "快捷记账"
    "manual_form" -> "手动补录"
    "nl_batch" -> "一句话补录"
    "auto_screen_time" -> "屏幕时间"
    "auto_sleep" -> "睡眠估算"
    HEALTH_SLEEP -> "系统健康 · 睡眠"
    HEALTH_EXERCISE -> "系统健康 · 运动"
    else -> source
}

internal data class LogMatches(
    val rows: List<EnergyLog>,
    val minutes: Long,
    val drain: Double,
    val restore: Double,
) {
    // The screen already has a vertical scroll container. Render only a single bounded page.
    val pages get() = if (rows.isEmpty()) 0 else 1 + (rows.size - 1) / PAGE_SIZE

    fun page(index: Int): List<EnergyLog> {
        if (index !in 0 until pages) return emptyList()
        val start = index * PAGE_SIZE
        return rows.subList(start, minOf(start + PAGE_SIZE, rows.size))
    }

    private companion object { const val PAGE_SIZE = 12 }
}

private val byDate = compareByDescending<EnergyLog> { it.logicalDate }
    .thenByDescending { it.startedAt }.thenByDescending { it.createdAt }.thenByDescending { it.id }
private val shortDate = Regex("""(?:(\d{4})[-./年])?(\d{1,2})[-./月](\d{1,2})日?""")
private val whitespace = Regex("""[\s　]+""")

private fun dateKey(term: String): String? {
    val (year, month, day) = shortDate.matchEntire(term)?.destructured ?: return null
    return year + "-" + month.padStart(2, '0') + "-" + day.padStart(2, '0')
}

/** The stored date already includes the user's cutoff and the special wake-date rule for sleep. */
internal fun searchLogs(
    logs: List<EnergyLog>,
    today: LocalDate,
    now: Long,
    query: String = "",
    window: LogWindow = LogWindow.ALL,
    change: LogChange = LogChange.ALL,
    appLabels: Map<String, String> = emptyMap(),
    activityNames: Map<String, String> = emptyMap(),
): LogMatches {
    val start = window.days?.let { today.minusDays(it - 1L).toString() }
    val end = today.toString()
    val terms = query.trim().split(whitespace).filter { it.isNotEmpty() }.map { it to dateKey(it) }
    val hits = ArrayList<EnergyLog>()
    var minutes = 0L
    var drain = 0.0
    var restore = 0.0
    for (row in logs) {
        if (row.isDeleted || row.startedAt > now || row.logicalDate > end ||
            (start != null && row.logicalDate < start) || !change.includes(row.deltaEnergy)) continue
        if (terms.isNotEmpty()) {
            val app = row.packageName?.let { appLabels[it] }
            val activity = activityNames[row.activityId]
            val source = row.sourceTitle()
            if (!terms.all { (word, date) ->
                row.logicalDate.contains(word) || (date != null && row.logicalDate.endsWith(date)) ||
                    row.activityNameSnapshot.contains(word, true) || activity?.contains(word, true) == true ||
                    row.note.contains(word, true) || source.contains(word, true) || row.source.contains(word, true) ||
                    app?.contains(word, true) == true || row.packageName?.contains(word, true) == true
            }) continue
        }
        hits += row
        minutes += row.durationMin
        if (row.deltaEnergy < 0) drain -= row.deltaEnergy else restore += row.deltaEnergy
    }
    hits.sortWith(byDate)
    return LogMatches(hits, minutes, drain, restore)
}

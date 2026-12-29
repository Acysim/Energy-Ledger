package com.energy.ledger.data
import com.energy.ledger.domain.EnergyEngine
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import kotlin.math.sqrt
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val MEDICAL_NOTE = "本报告仅基于个人历史行为记录做趋势估算，不代表医学意义上的生理能量测量或健康诊断。"

@Serializable
data class Breakdown(
    @SerialName("top_drains") val drains: List<String>,
    @SerialName("recovery_balance") val balance: String
)

@Serializable
data class Narrative(
    @SerialName("summary_headline") val headline: String,
    @SerialName("energy_breakdown") val breakdown: Breakdown,
    @SerialName("pattern_alert") val alert: String,
    @SerialName("tomorrow_suggestion") val suggestions: List<String>,
    @SerialName("uncertainty_note") val uncertainty: String,
    val disclaimer: String
)

@Serializable
data class DayMetrics(val date: String, val drain: Double, val restore: Double, val end: Double, val sleep: Int?)

@Serializable
data class Metrics(
    val type: String, val start: String, val end: String, val stage: String, val activeDays: Int,
    val samples: Int, val top: List<String>, val days: List<DayMetrics>,
    val facts: DailyFacts? = null
) {
    val json get() = Json.encodeToString(this)
    val hash get() = digest(json)
    fun reportHash(person: CompanionProfile): String = if (type == "daily")
        digest("$DAILY_PROMPT\n$json\n${Json.encodeToString(person)}") else hash

    private fun digest(source: String) = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

// Null default fields are omitted by Json, preserving the exact input bytes of v2 caches.
fun Metrics.cachedReport(reports: List<AiReport>, person: CompanionProfile): AiReport? {
    val hash = reportHash(person)
    val version = if (type == "daily") DAILY_PROMPT else LEGACY_PROMPT
    reports.firstOrNull { it.promptVersion == version && it.inputHash == hash && it.metricsSnapshotJson == json }
        ?.let { return it }
    if (type != "daily") return null
    val legacy = copy(facts = null)
    val legacyHash = legacy.hash
    return reports.firstOrNull { it.promptVersion == LEGACY_PROMPT && it.inputHash == legacyHash &&
        it.metricsSnapshotJson == legacy.json }
}

fun AiReport.dailyBody() = if (promptVersion == DAILY_PROMPT)
    runCatching { Json.decodeFromString<DailyReport>(reportJson) }.getOrNull() else null

fun AiReport.legacyBody() = if (promptVersion == LEGACY_PROMPT)
    runCatching { Json.decodeFromString<Narrative>(reportJson) }.getOrNull() else null

fun metrics(type: String, today: LocalDate, profile: Profile, days: List<DailyState>, logs: List<EnergyLog>,
            activeCount: Int? = null, allowEarlyWeek: Boolean = false, sleepIds: Set<String> = emptySet()): Metrics {
    val start = today.minusDays(when(type) { "daily" -> 0L; "weekly" -> 6L; "monthly" -> 29L; else -> error("未知周期") })
    val valid = logs.filter { !it.isDeleted && it.logicalDate <= today.toString() }
    // Keep daily archive hashes stable. Period comparisons need an observation beyond wake-up.
    val observed = if (type == "daily") null else observedDates(valid, today, sleepIds)
    val count = activeCount ?: observed?.size ?: valid.map { it.logicalDate }.distinct().size
    val stage = EnergyEngine.stage(LocalDate.parse(profile.onboardingStartDate), today, count)
    require(type == "daily" || type == "weekly" && (allowEarlyWeek || stage != "cold_start") || stage == "mature") { "有效天数不足" }
    val rows = valid.filter { it.logicalDate >= start.toString() && (observed == null || it.logicalDate in observed) }
    val active = rows.map { it.logicalDate }.toSet()
    val daily = days.filter { it.logicalDate in active }.sortedBy { it.logicalDate }.map {
        DayMetrics(it.logicalDate, it.totalDrain, it.totalRestore, it.predictedEndEnergy, it.sleepDurationMin)
    }
    val drain = rows.filter { it.deltaEnergy < 0 }.groupBy {
        if (it.packageName != null) "屏幕使用" else it.activityNameSnapshot
    }
        .mapValues { (_, group) -> group.sortedBy { it.id }.sumOf { -it.deltaEnergy } }
    val total = drain.toSortedMap().values.sum()
    val top = drain.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(3).map { (name, cost) -> "$name  ${(100 * cost / total).roundToInt()}%" }
    val facts = if (type == "daily") dailyFacts(rows, drain, count, stage) else null
    return Metrics(type, start.toString(), today.toString(), stage, count, rows.size, top, daily, facts)
}

fun compact(x: Double) = String.format(Locale.ROOT, "%.1f", x).removeSuffix(".0")

private fun sleepLink(days: List<DayMetrics>): String {
    // A main sleep is stored on its wake-up date, paired with that day's end balance.
    val paired = days.filter { it.sleep != null }
    if (paired.size < 3) return "仅有 ${paired.size} 组睡眠与次日记录，暂不判断关联。"
    val xs = paired.map { it.sleep!!.toDouble() }
    val ys = paired.map { it.end }
    val mx = xs.average()
    val my = ys.average()
    val dx = xs.map { it - mx }
    val dy = ys.map { it - my }
    val denom = sqrt(dx.sumOf { it * it } * dy.sumOf { it * it })
    if (denom < 1e-8) return "睡眠或次日结余变化太小，暂无法估算关联。"
    val corr = dx.indices.sumOf { dx[it] * dy[it] } / denom
    return "共 ${xs.size} 组睡眠时长与次日结余配对，相关系数 ${compact(corr)}，关联不代表因果。"
}

private fun loadInterval(days: List<DayMetrics>): String {
    if (days.size < 3) return "近期记录太少，明天先安排一项重点任务。"
    val avg = days.map { it.drain }.average()
    val se = sqrt(days.sumOf { (it.drain - avg) * (it.drain - avg) } / (days.size - 1) / days.size)
    val low = compact((avg - 1.96 * se).coerceAtLeast(0.0))
    val high = compact(avg + 1.96 * se)
    return "近期平均日消耗的近似 95% 置信区间为 $low–$high。明天可从下限安排任务，按体感增减。"
}

fun localNarrative(m: Metrics): Narrative {
    val count = m.days.size
    val month = m.type == "monthly"
    val stage = when(m.stage) { "mature" -> "模型成熟期"; "calibrating" -> "模型校准期"; else -> "样本收集期" }
    val period = when(m.type) { "weekly" -> "近 7 天"; "monthly" -> "近 30 天"; else -> "今日" }
    val sumDrain = m.days.sumOf { it.drain }
    val sumRestore = m.days.sumOf { it.restore }
    val title = if (m.type == "daily") "今日结余 ${compact(m.days.lastOrNull()?.end ?: 100.0)}"
        else "$period · 日均结余 ${compact(if (count == 0) 0.0 else m.days.map { it.end }.average())}"
    val balance = "消耗 ${compact(sumDrain)}，恢复 ${compact(sumRestore)}。"
    val alert = "$period 共 $count 天、${m.samples} 笔记录。" + when {
        month -> sleepLink(m.days)
        m.stage == "cold_start" -> if (m.type == "weekly") "仅汇总已有记录，不推断长期规律。" else "仅汇总今日收支，暂不判断长期规律。"
        count > 1 -> "有 ${m.days.count { it.end < 35 }} 天结余低于 35。"
        else -> "单日记录只反映当天节奏。"
    }
    val suggestion = when {
        month -> loadInterval(m.days)
        m.stage == "cold_start" -> "明天继续记录活动时长和体感。"
        sumDrain > sumRestore -> "明天在消耗较多的活动后留一段休息时间。"
        else -> "明天也记下休息后的体感，帮助校准恢复效果。"
    }
    val spread = when(m.stage) { "mature" -> 5.0; "calibrating" -> 8.0; else -> 12.0 }
    val average = if (count == 0) 0.0 else m.days.map { it.end }.average()
    val band = "${compact((average - spread).coerceAtLeast(0.0))}–${compact((average + spread).coerceAtMost(100.0))}"
    return Narrative(title, Breakdown(m.top, balance), alert, listOf(suggestion),
        "$stage · 共 ${m.activeDays} 个有效记录日。日均结余的阶段参考区间为 $band，实际体感可能波动。", MEDICAL_NOTE)
}

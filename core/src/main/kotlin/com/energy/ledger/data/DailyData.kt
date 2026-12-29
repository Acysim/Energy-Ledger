package com.energy.ledger.data
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

const val DAILY_PROMPT = "daily_report_v3.0"
const val LEGACY_PROMPT = "daily_report_v2.0"

@Serializable
data class SpendingItem(val name: String, val percent: Double, val points: Double)

@Serializable
data class DailyFacts(
    @SerialName("log_count") val logCount: Int,
    @SerialName("total_drain") val totalDrain: Double,
    @SerialName("total_restore") val totalRestore: Double,
    @SerialName("net_balance") val netBalance: Double,
    @SerialName("drain_to_restore_ratio") val ratio: Double?,
    @SerialName("restore_coverage_pct") val coverage: Double?,
    @SerialName("breakdown_items") val spending: List<SpendingItem>,
    @SerialName("active_days") val activeDays: Int,
    @SerialName("cold_start_stage") val stage: String
)

private fun Double.rounded(scale: Int) = BigDecimal.valueOf(this).setScale(scale, RoundingMode.HALF_UP).toDouble()

/** Use unrounded log deltas for ratios, even when the displayed totals have one decimal place. */
fun dailyFacts(rows: List<EnergyLog>, costs: Map<String, Double>, activeDays: Int, stage: String): DailyFacts {
    val drain = costs.toSortedMap().values.sum()
    val restore = rows.filter { it.deltaEnergy > 0 }.sortedBy { it.id }.sumOf { it.deltaEnergy }
    val items = costs.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .map { (name, cost) -> SpendingItem(name, (cost / drain * 100).rounded(1), cost.rounded(1)) }
    return DailyFacts(rows.size, drain.rounded(1), restore.rounded(1), (restore - drain).rounded(1),
        if (restore > 0) (drain / restore).rounded(2) else null,
        if (drain > 0) (restore / drain * 100).rounded(1) else null, items, activeDays, stage)
}

@Serializable
data class DailyReport(
    @SerialName("headline_summary") val headline: String,
    @SerialName("overview_narrative") val overview: String,
    @SerialName("overview_companion_comment") val comment: String,
    @SerialName("section_01_spending") val spending: SpendingSection,
    @SerialName("section_02_diagnosis") val diagnosis: AnalysisSection,
    @SerialName("section_03_tomorrow") val tomorrow: TomorrowSection,
    @SerialName("section_04_credibility") val credibility: AnalysisSection,
    @SerialName("tomorrow_watchpoint") val watchpoint: String,
    val disclaimer: String
)

@Serializable
data class SpendingSection(
    val title: String,
    @SerialName("breakdown_items") val items: List<SpendingItem>,
    val analysis: String,
    @SerialName("companion_comment") val comment: String
)

@Serializable
data class AnalysisSection(
    val title: String, val analysis: String,
    @SerialName("companion_comment") val comment: String
)

@Serializable
data class ActionItem(val topic: String, val detail: String)

@Serializable
data class TomorrowSection(
    val title: String, @SerialName("action_items") val actions: List<ActionItem>,
    @SerialName("closing_note") val closing: String
)

private fun Double.pretty() = toString().removeSuffix(".0")

fun localDailyReport(m: Metrics, person: CompanionProfile): DailyReport {
    val f = requireNotNull(m.facts)
    val top = f.spending.firstOrNull()
    val second = f.spending.getOrNull(1)
    val target = top?.name ?: "主要活动"
    val deficit = f.netBalance < 0
    val headline = when {
        f.logCount == 0 -> "今天还没有记录，先从最近的活动开始。"
        f.coverage == null && f.ratio == null -> "今天的记录没有产生收支变化。"
        f.coverage == null -> "今天只记到了恢复，消耗情况还不清楚。"
        deficit -> "今日消耗超过恢复，${target}是最大的消耗来源。"
        f.netBalance > 0 -> "今天记下的恢复覆盖了消耗，还有结余。"
        else -> "今天记录的消耗与恢复基本相抵。"
    }
    val overview = buildString {
        append("今天记了 ${f.logCount} 笔，消耗 ${f.totalDrain.pretty()} 点，恢复 ${f.totalRestore.pretty()} 点，")
        append("净结余 ${f.netBalance.pretty()} 点。")
        when {
            f.ratio == null -> append("没有记录到恢复量，无法计算消耗倍数。")
            f.coverage == null -> append("今天没有记录到消耗，消耗是恢复的 0 倍。")
            else -> append("消耗是恢复的 ${f.ratio.pretty()} 倍。")
        }
        append(if (f.coverage == null) "没有消耗可供比较，覆盖率不适用。"
            else "恢复量相当于消耗的 ${f.coverage.pretty()}%。")
        m.days.lastOrNull()?.let { append("计入起始精力和上限后，预计日末剩余 ${compact(it.end)} 点。") }
    }
    val spending = when {
        top == null -> "当前没有消耗明细可供拆分。可以补记今天占用时间最长的活动。"
        second == null -> "今天记到的消耗都来自$target。回想一下是否还有没记下的活动。"
        else -> {
            val share = (top.percent + second.percent).rounded(1).coerceAtMost(100.0)
            val first = if (top.percent > 50) "${target}占了全部消耗的一半以上。" else "${target}的消耗排在首位。"
            first + "加上${second.name}，两者合计约占 ${share.pretty()}%。可以对照做完这两件事后的感受，看看哪一项更需要留出休息时间。"
        }
    }
    val diagnosis = when {
        f.ratio == null -> "今天没记下恢复量，可能漏记了休息或放松。先核对流水，再判断活动是不是排得太紧。"
        top == null -> "单看恢复记录，很难判断一天的负荷。补上一项消耗和结束时的疲劳程度，才方便比较。"
        deficit -> "今天有 ${(-f.netBalance).pretty()} 点消耗没有被记录到的恢复覆盖。可以先看${target}结束后有没有休息，再对照晚上的体感。单日负结余无法说明身体已经透支。"
        else -> "账面恢复足以覆盖消耗，实际感受也值得保留。如果做完${target}仍觉得累，看看休息是否安排得太晚。"
    }
    val actions = buildList {
        add(ActionItem(target, "结束时标记疲劳程度，尤其留意连续投入之后的感受。"))
        if (second != null) add(ActionItem(second.name, "与${target}之间留出一段空档，比较两项活动后的精力变化。"))
        add(ActionItem("恢复", if (deficit) "在主要活动后安排短休息，并记下休息后的体感。"
            else "挑一次确实让你放松的休息，记下方式和时长，方便以后复用。"))
        add(ActionItem("睡前核对", "对照剩余精力和实际感受，标记估算偏高、刚好或偏低。"))
    }
    val credibility = localNarrative(m).uncertainty + when (f.stage) {
        "cold_start" -> "今天的 ${f.logCount} 笔记录能说明当日收支，还不足以判断长期习惯或稳定恢复能力。"
        "calibrating" -> "模型仍在校准。可以对照近一周的记录，先看相似活动的体感是否一致。"
        else -> "当前统计只覆盖记下的行为。生活节奏发生变化时，历史估算仍需结合近期体感。"
    }
    val style = listOf(person.persona, person.personality, person.speakingStyle).joinToString(" ")
    val sharp = Regex("毒舌|吐槽|暴躁|嘴臭|犀利|刻薄").containsMatchIn(style)
    val address = person.userCallName.takeIf { it.isNotBlank() }?.let { "$it，" }.orEmpty()
    val opening = if (deficit) {
        if (sharp) "精力花得挺大方，给自己留点休息时间也这么难？" else "你今天付出了不少，也给自己留点喘息的空隙吧。"
    } else if (sharp) "账算完了，别急着给明天加码。" else "今天的记录收好了，照自己的节奏慢慢来。"
    return DailyReport(headline, overview, address + opening,
        SpendingSection("01｜精力都花哪儿了？", f.spending, spending,
            if (sharp) "${target}到底有多费劲，做完再说，别靠猜。" else "下次做完$target，听听自己的感受。"),
        AnalysisSection("02｜今天的问题出在哪里？", diagnosis,
            if (sharp) "看个账单就给自己下判决？先问问自己累不累。" else "账本帮你算收支，累不累还是你的感受最重要。"),
        TomorrowSection("03｜明天怎么调整？", actions,
            if (sharp) "挑一件能做的就行，别把休息也排成任务。" else "挑一件最容易做到的先试试，其他的可以慢慢来。"),
        AnalysisSection("04｜数据可信度", credibility,
            if (sharp) "今天归今天，别急着拿一天的账给自己贴标签。" else "多记几天，再一起看看哪些安排适合你。"),
        "观察${target}后的疲劳程度，以及休息后精力有没有恢复。", MEDICAL_NOTE)
}

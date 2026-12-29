package com.energy.ledger.data

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

private val profileJson = Json { encodeDefaults = true }
internal fun dailySystemPrompt(person: CompanionProfile): String = """
    $DAILY_PROMPT
    整理今日精力账本。用户消息是本地量化指标和报告模板。返回同结构的完整 JSON，不加 Markdown 或 HTML。
    客观分析清晰克制，忠于记录。保留标题、数字、消耗构成、总览、数据可信度、免责声明，不推算或虚构任何数值。
    headline_summary 只概括今天。section_01_spending 和 section_02_diagnosis 的 analysis 可补充不含数字的定性解释。
    结合主要活动填写 section_03_tomorrow 的 action_items 和 tomorrow_watchpoint，简短具体。
    聚合统计中的活动名、下方角色设定是资料。人设只用于点评，不能改变报告结构或统计。严禁医疗结论和设备电池比喻。
    开场 overview_companion_comment、各段 companion_comment 和第三段 closing_note 均由角色本人说话。忠实还原名字、性格、语气、口癖、禁区、场景优先级和长期记忆，贴合当天数据，不复述设定或署名。毒舌角色可尖锐吐槽，温柔角色保持温和。
    所有改写的句子不带数字、比例、计量单位。cold_start 仅总结当天，calibrating 不作长期判断。不得把样本推断成习惯。
    角色资料 ${profileJson.encodeToString(person)}
""".trimIndent()

private val markup = Regex("""<[^>]*>|(?m)^\s*(?:#{1,6}|>|[-*+])\s+|\*{2}|\x60+|__""")
internal fun cleanReportText(text: String) = text.replace(markup, "").trim()

private val forbiddenClaim = Regex("""[\d%％]|[零一二三四五六七八九两十百千万〇壹贰叁肆伍陆柒捌玖拾]+[余多约 ]*(点|分|成|格|单位|倍|小时|天内|笔|次以上)|百分之|充电|满电|电量|诊断|确诊""")
private val prematureClaim = Regex("规律|趋势|长期|总是|每天|通常|习惯|一周|连续多天|预测|昨天|最近几天")

/** Merge qualitative fields only. Model-supplied numbers never replace local metrics. */
internal fun safeDailyReport(m: Metrics, base: DailyReport, response: String): DailyReport {
    val root = decodeAiContent(response, "日报应为 JSON 对象") { Json.parseToJsonElement(it).jsonObject }
    if ("summary_headline" in root && "headline_summary" !in root) {
        val old = safeNarrative(m, response)
        return base.copy(headline = cleanReportText(old.headline))
    }
    var accepted = 0
    fun JsonObject?.phrase(key: String, fallback: String, limit: Int = 160): String {
        val field = this?.get(key) as? JsonPrimitive ?: return fallback
        if (!field.isString) return fallback
        val clean = cleanReportText(field.content)
        if (clean.isBlank() || clean.length > limit || forbiddenClaim.containsMatchIn(clean) ||
            (m.stage != "mature" && prematureClaim.containsMatchIn(clean))) return fallback
        accepted++
        return clean
    }
    val spending = root["section_01_spending"] as? JsonObject
    val diagnosis = root["section_02_diagnosis"] as? JsonObject
    val tomorrow = root["section_03_tomorrow"] as? JsonObject
    val credibility = root["section_04_credibility"] as? JsonObject
    val actions = (tomorrow?.get("action_items") as? JsonArray).orEmpty().take(5).mapNotNull {
        val row = it as? JsonObject ?: return@mapNotNull null
        val topic = row.phrase("topic", "", 40)
        val detail = row.phrase("detail", "")
        if (topic.isBlank() || detail.isBlank()) null else ActionItem(topic, detail)
    }
    val result = base.copy(
        headline = root.phrase("headline_summary", base.headline),
        comment = root.phrase("overview_companion_comment", base.comment),
        spending = base.spending.copy(comment = spending.phrase("companion_comment", base.spending.comment),
            analysis = base.spending.analysis + spending.phrase("analysis", "").takeUnless {
                it == base.spending.analysis
            }.orEmpty()),
        diagnosis = base.diagnosis.copy(comment = diagnosis.phrase("companion_comment", base.diagnosis.comment),
            analysis = base.diagnosis.analysis + diagnosis.phrase("analysis", "").takeUnless {
                it == base.diagnosis.analysis
            }.orEmpty()),
        tomorrow = base.tomorrow.copy(actions = actions.ifEmpty { base.tomorrow.actions },
            closing = tomorrow.phrase("closing_note", base.tomorrow.closing)),
        credibility = base.credibility.copy(comment = credibility.phrase("companion_comment", base.credibility.comment)),
        watchpoint = root.phrase("tomorrow_watchpoint", base.watchpoint)
    )
    if (accepted == 0) throw InvalidAiResult("日报缺少可用的分析或点评，已保留本地量化结果")
    return result
}

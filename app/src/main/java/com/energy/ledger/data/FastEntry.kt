package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

data class FastEntry(val drafts: List<Draft>, val batch: ParseBatch?)

/** RemoteInput must never commit half a sentence, unknown activities or silently truncated batches. */
internal fun parseReply(raw: String, catalog: List<Activity>, now: LocalDateTime, cutoff: Int): FastEntry {
    val text = raw.trim()
    require(text.length in 1..500) { "请输入 1 至 500 字的活动和时长" }
    require(text.split(Regex("""[，,。；;、！!\n]+|然后|接着|之后|再去""")).count { it.isNotBlank() } <= 12) {
        "一次最多补 12 项，请分开发送"
    }
    val items = Parser.local(text, catalog, now, cutoff)
    require(items.isNotEmpty()) { "请说明活动和时长" }
    val byCode = catalog.filterNot { it.isArchived }.associateBy { it.code }
    val drafts = items.map { item ->
        val a = requireNotNull(byCode[item.code]) { "没认出活动，试试「写代码 1h」" }
        require(item.confidence >= .8) { "请写清时长，例如「学习 30 分钟」" }
        item.toDraft(a)
    }
    return FastEntry(drafts, ParseBatch(logicalDate = EnergyEngine.logicalDate(now, cutoff).toString(),
        rawInput = text, parsedItemsJson = Json.encodeToString(items), modelName = "local_rule"))
}

internal fun quickAway(code: String, catalog: List<Activity>, away: AwaySpan): FastEntry {
    require(code == "study" || code == "nap")
    val a = requireNotNull(catalog.find { it.code == code && !it.isArchived }) { "活动已归档，请换一句补录" }
    require(away.minutes in 1..1440)
    return FastEntry(listOf(Draft(a.id, a.defaultPolarity, 2, away.minutes,
        away.start.localTime(), note = "离屏回归", source = "quick_tap")), null)
}

internal fun entryText(rows: List<EnergyLog>, day: DailyState): String {
    val first = rows.first()
    val minutes = rows.sumOf { it.durationMin }
    val duration = if (minutes % 60 == 0) "${minutes / 60}h" else "${minutes}分"
    val label = if (rows.size == 1) first.activityNameSnapshot.take(18) else "${rows.size} 笔"
    val delta = rows.sumOf { it.deltaEnergy }.roundToInt()
    return "已入账：$label $duration，精力 ${if (delta > 0) "+" else ""}$delta，当前 " +
        "${day.predictedEndEnergy.roundToInt()}/${day.maxEnergy.roundToInt()}"
}

/** The receipt and the transaction commit together, including when a broadcast is re-delivered. */
internal suspend fun Ledger.fastPost(token: String, now: Long = System.currentTimeMillis(),
                                    resolve: suspend (List<Activity>, Int) -> FastEntry): String = db.withTransaction {
    val journal = db.journal()
    journal.receipt(token)?.let { return@withTransaction it }
    val cutoff = requireNotNull(dao.profile()).dayCutoffMinutes
    val entry = resolve(dao.activities(), cutoff)
    require(entry.drafts.isNotEmpty())
    val ids = write(entry.drafts, batch = entry.batch)
    val date = EnergyEngine.logicalDate(now.localTime(), cutoff).toString()
    val text = entryText(ids.map { requireNotNull(dao.log(it)) }, dao.day(date) ?: DailyState(date))
    journal.expire(now - 7L * 86_400_000)
    journal.remember(ActionReceipt(token, text, now))
    text
}

internal suspend fun Ledger.reply(token: String, input: String, now: Long = System.currentTimeMillis()) =
    fastPost(token, now) { catalog, cutoff -> parseReply(input, catalog, now.localTime(), cutoff) }

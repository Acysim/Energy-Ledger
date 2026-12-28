package com.energy.ledger.data

import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind
import java.time.*
import kotlinx.serialization.Serializable

@Serializable
enum class Scene(val label: String, val id: Int) {
    MORNING("早安精力播报", 201),
    RETURN("离屏回归", 202),
    GAP("空白断档", 203),
    SCREEN("刷机扣血预警", 204),
    LOW("低精力 · 30%", 205),
    CRITICAL("残血 · 15%", 206),
    NIGHT("深夜催睡", 207),
    DAILY("每日总结出炉", 208),
    WEEKLY("周日 21:00 精力周报", 209),
    HEALTH("身体状态与运动确认", 211),
    CAPSULE("常驻精力胶囊", 210);

    val channel get() = "ledger_" + name.lowercase()
}

@Serializable
data class ReminderPrefs(
    val autoSummary: Boolean = true,
    val summaryAt: Int = 23 * 60,
    val enabled: Set<Scene> = Scene.entries.filterNot { it == Scene.CAPSULE }.toSet(),
    val onUnlock: Boolean = true,
    val morning: Int = 8 * 60,
    val awayMinutes: Int = 45,
    val gapHours: Int = 4,
    val screenMinutes: Int = 45,
    val bedtime: Int = 23 * 60 + 30,
    val quiet: Boolean = true,
    val quietStart: Int = 23 * 60 + 15,
    val quietEnd: Int = 7 * 60,
    val nightThrough: Boolean = true,
    val cooldown: Int = 60,
    val dailyLimit: Int = 8,
    val protect: Boolean = true,
    val gentle: Boolean = false,
    val noRoast: Boolean = false,
    val clipboard: Boolean = true
) {
    fun validate() {
        require(listOf(summaryAt, morning, bedtime, quietStart, quietEnd).all { it in 0..1439 })
        require(!quiet || quietStart != quietEnd) { "免打扰开始和结束时间不能相同" }
        require(awayMinutes in 10..360 && gapHours in 1..12 && screenMinutes in 5..240)
        require(cooldown in 5..360 && dailyLimit in 1..30)
    }
}

internal fun LocalDateTime.minuteOfDay() = hour * 60 + minute
internal fun LocalDate.atMinute(m: Int) = atStartOfDay().plusMinutes(m.toLong())
internal fun LocalDateTime.epoch(zone: ZoneId = ZoneId.systemDefault()) = atZone(zone).toInstant().toEpochMilli()

internal fun inWindow(m: Int, start: Int, end: Int) = when {
    start == end -> false
    start < end -> m in start until end
    else -> m >= start || m < end
}

internal fun onLogicalDay(day: LocalDate, minute: Int, cutoff: Int) =
    (if (minute < cutoff) day.plusDays(1) else day).atMinute(minute)

internal fun nextClock(now: LocalDateTime, minute: Int): LocalDateTime {
    val at = now.toLocalDate().atMinute(minute)
    return if (at > now) at else at.plusDays(1)
}

internal fun bedtimeActive(now: LocalDateTime, prefs: ReminderPrefs): Boolean {
    val start = prefs.bedtime
    val end = if (start < 6 * 60 || start >= 18 * 60) 6 * 60 else (start + 240) % 1440
    return inWindow(now.minuteOfDay(), start, end)
}

internal fun nextMorning(now: LocalDateTime, p: ReminderPrefs): LocalDateTime {
    val wake = if (p.quiet && p.quietEnd in 240..720) p.quietEnd else p.morning.coerceIn(240, 720)
    return nextClock(now, wake)
}

data class NoticeHistory(val lastAt: Long = 0, val event: String? = null, val count: Int = 0, val mutedUntil: Long = 0)

/** System notification access and channel importance are checked separately, before accounting. */
fun canNotify(scene: Scene, p: ReminderPrefs, h: NoticeHistory, event: String, now: Long,
              zone: ZoneId = ZoneId.systemDefault()): Boolean {
    if (scene !in p.enabled) return false
    if (scene == Scene.CAPSULE) return true // silent, in-place UI, never a heads-up alert
    if (now < h.mutedUntil || h.count >= p.dailyLimit || h.event == event) return false
    if (h.lastAt > 0 && now - h.lastAt in 0 until p.cooldown * 60_000L) return false
    val minute = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime().minuteOfDay()
    return !p.quiet || !inWindow(minute, p.quietStart, p.quietEnd) || (scene == Scene.NIGHT && p.nightThrough)
}

internal fun screenDeadline(start: Long, rule: AppEnergyRule, p: ReminderPrefs): Long? {
    if (Scene.SCREEN !in p.enabled || rule.isIgnored || !rule.autoImportEnabled) return null
    val entertainment = rule.categoryTag in setOf("video", "social", "game")
    val intensive = rule.defaultPolarity == "drain" && rule.defaultRatePerHour >= 18
    return if (entertainment || intensive) start + p.screenMinutes * 60_000L else null
}

internal fun activeScreenSession(events: List<Signal>, now: Long): Signal? {
    var current: Signal? = null
    var dark = false
    for (event in events.sortedBy { it.at }) {
        if (event.at > now) break
        when (event.kind) {
            SignalKind.RESUME -> if (!dark && current?.pkg != event.pkg) current = event
            SignalKind.STOP, SignalKind.PAUSE -> if (event.pkg.isBlank() || current?.pkg == event.pkg) current = null
            SignalKind.LOCK, SignalKind.OFF, SignalKind.SHUTDOWN -> { dark = true; current = null }
            SignalKind.ON, SignalKind.UNLOCK -> dark = false
            else -> Unit
        }
    }
    return current
}

internal data class AwaySpan(val start: Long, val end: Long) {
    val minutes get() = ((end - start) / 60_000L).toInt()
}

internal fun recentUnlock(events: List<Signal>, now: Long): AwaySpan? {
    var off: Long? = null
    var last: AwaySpan? = null
    for (event in events.sortedBy { it.at }) {
        if (event.at > now) break
        when (event.kind) {
            SignalKind.LOCK, SignalKind.OFF -> if (off == null) off = event.at
            SignalKind.SHUTDOWN -> { off = null; last = null }
            SignalKind.UNLOCK -> {
                last = AwaySpan(off ?: event.at, event.at)
                off = null
            }
            else -> Unit
        }
    }
    return last?.takeIf { now - it.end in 0..(16 * 60_000L) }
}

internal fun lowScene(ratio: Double) = when {
    ratio < .15 -> Scene.CRITICAL
    ratio < .30 -> Scene.LOW
    else -> null
}

internal fun CompanionProfile.voice(prefs: ReminderPrefs, ratio: Double, scene: Scene): String {
    val style = "$personality $speakingStyle $persona $warmMessageRules"
    val kind = when {
        prefs.noRoast -> "plain"
        prefs.gentle || prefs.protect && ratio < .30 -> "gentle"
        Regex("毒舌|暴躁|犀利|刻薄|嘴硬").containsMatchIn(style) -> "sharp"
        Regex("分析|数据|理性").containsMatchIn(style) -> "data"
        Regex("严厉|监工|自律|督导").containsMatchIn(style) -> "coach"
        Regex("同事|下班搭子|工位").containsMatchIn(style) -> "colleague"
        else -> "gentle"
    }
    val call = if (kind == "plain" || prefs.gentle || prefs.protect && ratio < .30) ""
        else userCallName.trim().take(12).takeIf { it.isNotEmpty() }?.plus("，").orEmpty()
    val lines = when (scene) {
        Scene.MORNING -> listOf("新的一天，慢慢启动。", "醒啦？先别给今天塞满任务。", "晨间数据已更新。", "先定今天最重要的一件事。", "早，先给自己留个空档。")
        Scene.RETURN -> listOf("刚才那段时间，想记下来吗？", "失踪的这段时间，交代一下？", "检测到一段离屏时间。", "趁记得，把刚才的事记下。", "刚才不在工位，要记一笔吗？")
        Scene.GAP -> listOf("有一段留白，想起来再补就好。", "账本快长草啦，补一笔？", "记录间隔已超过设定值。", "现在回想一下上一项任务。", "今天忙到忘打卡啦？")
        Scene.SCREEN -> listOf("让眼睛也休息一会儿吧。", "再划一下，下一条就能下班了？", "连续使用时长已达阈值。", "这一轮结束，先放下手机。", "到站啦，给拇指下个班。")
        Scene.LOW, Scene.CRITICAL -> listOf("辛苦啦，停一会儿也很好。", "别把自己当永动机，先歇会儿。", "建议切换到低负荷任务。", "暂停高强度任务，先休息。", "留点电，准时收工。")
        Scene.NIGHT -> listOf("今天到这里就好，晚安。", "明天的你已经在抗议了，快睡！", "已过设定就寝时间。", "收尾，放下手机，准时休息。", "工位已经下班，咱也该睡啦。")
        Scene.DAILY -> listOf("今天的努力，都替你收好啦。", "账算完了，来认领你的精力大户。", "四段复盘已入档。", "今天收工，看看明天怎么安排。", "收工小票打好啦。")
        Scene.WEEKLY -> listOf("一周辛苦了，一起看看吧。", "这一周谁最费劲？榜单见。", "近七日数据已汇总。", "周复盘时间到了。", "这周的辛苦，值得签收。")
        Scene.HEALTH -> listOf("来看看最近的节奏吧。", "别光顾着赶进度呀。", "身体记录已更新。", "给休息也排个时间。", "抽空看看自己的状态吧。")
        Scene.CAPSULE -> when {
            ratio < .30 -> listOf("先缓一缓吧", "回血，别硬扛", "低负荷优先", "暂停十分钟", "先给自己放个假")
            ratio < .65 -> listOf("给自己留点余量", "悠着点花", "节奏平稳", "做完这件就休息", "给下班留点电")
            else -> listOf("今天从容一点", "趁现在，开工啦", "适合专注", "先做头号任务", "先捡要紧的做")
        }
    }
    return call + when (kind) {
        "sharp" -> lines[1]
        "data" -> lines[2]
        "coach" -> lines[3]
        "colleague" -> lines[4]
        "plain" -> if (scene == Scene.CAPSULE) lines[2] else scene.label
        else -> lines[0]
    }
}

internal fun pendingDays(lastClosed: LocalDate?, today: LocalDate, start: LocalDate): List<LocalDate> {
    val first = maxOf(start, lastClosed?.plusDays(1) ?: today.minusDays(1))
    if (first >= today) return emptyList()
    return generateSequence(first) { it.plusDays(1) }.takeWhile { it < today }.take(14).toList()
}

internal fun summaryDue(now: LocalDateTime, cutoff: Int, at: Int): Boolean =
    now >= onLogicalDay(EnergyEngine.logicalDate(now, cutoff), at, cutoff)

internal data class BodyNotice(val kind: String, val event: String, val facts: String, val token: String? = null)

/** A single quiet channel for three useful events. Steps never trigger a standalone alert. */
internal fun bodyNotice(week: BodyWeek, granted: Set<Metric>, workout: HealthReceipt?, date: String,
                        now: Long, lastOpened: Long): BodyNotice? {
    val fresh = week.rows.count { it.source == HEALTH_CONNECT && it.changedAt > lastOpened }
    if (lastOpened > 0 && now - lastOpened >= 3 * 86_400_000L && fresh >= 2)
        return BodyNotice("recap", "recap/$lastOpened", "新同步了 $fresh 天的身体记录，点开看看精力的变化。")
    if (workout != null && Metric.EXERCISE in granted && workout.state == "suggested" &&
        now - workout.end in 0..7_200_000L && workout.exercise().minutes >= 20) {
        val token = workout.token()
        return BodyNotice("sport", "sport/$token",
            "刚刚${workout.type} ${workout.exercise().minutes} 分钟，要记到账本里吗？", token)
    }
    val message = when {
        Metric.RESTING in granted && week.elevated -> "今天静息心率比平时稍高，给自己留点休息时间。"
        Metric.SLEEP in granted && week.shortNights -> "连续两晚没睡够自己的目标，今天可以慢一点。"
        else -> return null
    }
    return BodyNotice("rest", "rest/$date", message)
}

package com.energy.ledger.data

import kotlinx.serialization.Serializable

@kotlinx.serialization.Serializable
data class CollectionPrefs(
    val screen: Boolean = false, val sleep: Boolean = false,
    val naps: Boolean = false, val custom: Boolean = false,
    val start: Int = 1200, val end: Int = 840, val buffer: Int = 0
)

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

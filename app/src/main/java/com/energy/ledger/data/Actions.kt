package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalDateTime

suspend fun Ledger.clear() = db.withTransaction {
    dao.clearAll()
    Seed.insert(dao, EnergyEngine.logicalDate(LocalDateTime.now()).toString())
}

suspend fun Ledger.demo(today: LocalDate) = db.withTransaction {
    val rows = dao.activities().associateBy { if (it.code == "main_sleep") "sleep" else it.code }
    val tag = "演示记录"
    require(dao.logs().none { !it.isDeleted && it.note == tag }) { "已有演示记录" }
    val drafts = buildList {
        for (i in 2 downTo 0) {
            val date = today.minusDays(i.toLong())
            fun record(code: String, hour: Int, minute: Int, duration: Int, tier: Int) {
                val a = rows.getValue(code)
                if (a.isArchived) return
                add(Draft(a.id, a.defaultPolarity, tier, duration, date.atTime(hour, minute), tag))
            }
            if (i == 1) record("game", 1, 15, 35, 2)
            record("sleep", if (i == 1) 2 else 0, 0, if (i == 1) 330 else 435, if (i == 1) 1 else 3)
            record("study", 9, 0, 90, 2 + i % 2)
            record("meal", 12, 0, 30, 2)
            record("nap", 13, 5, 25, 2)
            record("work", 14, 30, 120 - i * 15, 3)
            record("walk", 17, 15, 30, 2)
            record("read", 20, 10, 50, 1)
        }
    }
    write(drafts)
}

/** Use the live importer with separate keys. No access to system usage records is needed. */
suspend fun Ledger.simulateUsage(today: LocalDate, sleep: Boolean): Int {
    fun at(h: Int, m: Int = 0) = today.atTime(h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val events = if (sleep) listOf(
        Signal(at(0, 20), OFF), Signal(at(3, 10), UNLOCK), Signal(at(3, 18), OFF),
        Signal(at(7, 50), POWER_OFF), Signal(at(7, 50), UNLOCK)
    ) else listOf(
        Signal(at(9), RESUME, "com.tencent.mm"), Signal(at(10, 20), PAUSE, "com.tencent.mm"),
        Signal(at(12), RESUME, "tv.danmaku.bili"), Signal(at(13), PAUSE, "tv.danmaku.bili"),
        Signal(at(17), RESUME, "com.ss.android.ugc.aweme"), Signal(at(17, 35), OFF)
    )
    return importUsage(events, CollectionPrefs(screen = !sleep, sleep = sleep, custom = true),
        at(18), emptyMap(), simulation = true)
}

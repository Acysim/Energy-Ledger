package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LanResult(val cursor: String, val sent: Int, val received: Int)

/** Network I/O must never hold a Room transaction. Recheck the snapshot before applying the reply. */
suspend fun Ledger.exchangeLan(cursor: String?, send: (String) -> String): LanResult = withContext(Dispatchers.IO) {
    val before = Backup.capture(db)
    val result = SyncEngine.exchange(before, cursor, send)
    val after = result.book
    db.withTransaction {
        check(Backup.capture(db) == before) { "同步期间账本有新记录，已保留，请再同步一次" }
        // Catalog/profile and health settings are authored on Android. Never replace local-only tables.
        check(before.profiles == after.profiles && before.companions == after.companions &&
            before.cards == after.cards && before.health == after.health &&
            before.healthReceipts == after.healthReceipts) { "同步结果试图改动手机专属数据，已取消写入" }
        fun <T> List<T>.changed(old: List<T>) = filterNot(old.toHashSet()::contains)
        dao.putActivities(after.activities.changed(before.activities))
        dao.putModels(after.models.changed(before.models))
        dao.putDays(after.days.changed(before.days))
        dao.putBatches(after.batches.changed(before.batches))
        val changed = after.logs.changed(before.logs)
        // Release the old automatic key before assigning it to an edited successor.
        dao.putLogs(changed.sortedBy { it.externalRefKey != null })
        dao.putEvents(after.events.changed(before.events))
        dao.putReports(after.reports.changed(before.reports))
        dao.putRules(after.rules.changed(before.rules))
        dao.putSessions(after.sessions.changed(before.sessions))
        for (archive in after.archives.changed(before.archives)) db.journal().put(archive)
        db.journal().award(after.badges.changed(before.badges))
    }
    LanResult(result.cursor, result.sent, result.received)
}

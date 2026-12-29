package com.energy.ledger.data

import androidx.room.withTransaction

/** One consistent view of all tables. No device preferences or API credentials. */
suspend fun Backup.Companion.capture(db: LedgerDatabase) = db.withTransaction {
    with(db.dao()) {
        Backup(7, listOf(requireNotNull(profile())), activities(), models(), days(),
            batches(), logs(), events(), reports(), rules(), sessions(), listOf(requireNotNull(companionProfile())),
            archives = db.journal().archives(), cards = db.journal().cards(), badges = db.journal().badges(),
            health = db.health().snapshots().map { it.copy(lastCounter = null, counterBoot = null) },
            healthReceipts = db.health().receipts())
    }
}

/** Check emptiness inside the transaction so a new entry can never be erased by a stale offer. */
suspend fun Backup.restoreAndReplay(ledger: Ledger, onlyEmpty: Boolean) = ledger.db.withTransaction {
    require(!onlyEmpty || !ledger.dao.hasLedgerEntries()) { "已有新流水，已取消自动恢复" }
    restore(ledger.db)
    val byId = activities.associateBy { it.id }
    val rebuild = mutableSetOf<Pair<String, String>>()
    days.sortedBy { it.logicalDate }.forEach {
        ledger.replay(it.logicalDate, profiles.single(), byId, rebuild)
    }
    for ((id, polarity) in rebuild) {
        val activity = byId.getValue(id)
        if (activity.durationCurveType != "sleep_cap") {
            val model = requireNotNull(ledger.dao.model(id, polarity))
            ledger.dao.putModels(listOf(ledger.refit(model, activity, System.currentTimeMillis())))
        }
    }
}

suspend fun Backup.restore(db: LedgerDatabase) {
    validate()
    db.withTransaction {
        with(db.dao()) {
            clearAll()
            putProfile(profiles.single())
            putCompanion(companions.single())
            putActivities(activities)
            putModels(models)
            putDays(days)
            putBatches(batches)
            putLogs(logs)
            putEvents(events)
            putReports(reports)
            putRules(rules)
            putSessions(sessions)
            for (row in archives) db.journal().put(row)
            for (card in cards) db.journal().saveCard(card)
            db.journal().award(badges)
            for (value in health) db.health().put(value.copy(lastCounter = null, counterBoot = null))
            for (value in healthReceipts) db.health().record(value)
            Ledger(db).indexLegacyReports()
        }
    }
}

package com.energy.ledger.data

import androidx.room.withTransaction

suspend fun Seed.ensure(db: LedgerDatabase, logicalDate: String) = db.withTransaction {
    val dao = db.dao()
    if (dao.profile() == null) insert(dao, logicalDate)
    else {
        // Early v3 builds shipped fewer rules. Preserve any customized or ignored mappings.
        val existing = dao.rules().mapTo(hashSetOf()) { it.packageName }
        val missing = rules(dao.activities()).filter { it.packageName !in existing }
        if (missing.isNotEmpty()) dao.putRules(missing)
    }
}

/** Called inside the transaction that creates or resets the ledger. */
suspend fun Seed.insert(dao: LedgerDao, logicalDate: String) {
    val now = System.currentTimeMillis()
    val rows = activities(now)
    dao.putProfile(Profile(onboardingStartDate = logicalDate, updatedAt = now))
    dao.putCompanion(CompanionProfile())
    dao.putActivities(rows)
    dao.putModels(rows.flatMap { models(it, now) })
    dao.putRules(rules(rows))
}

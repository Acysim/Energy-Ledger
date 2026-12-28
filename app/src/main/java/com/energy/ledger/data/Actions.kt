package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDateTime

suspend fun Ledger.clear() = db.withTransaction {
    dao.clearAll()
    Seed.insert(dao, EnergyEngine.logicalDate(LocalDateTime.now()).toString())
}

package com.energy.ledger.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) = migrateHealth { db.execSQL(it) }
}

/** Append-only migration. No rebuild or backfill of user, journal, timer or ledger tables. */
internal fun migrateHealth(execute: (String) -> Unit) {
    execute("""CREATE TABLE health_snapshots (
        logical_date TEXT NOT NULL PRIMARY KEY, source TEXT NOT NULL, synced_at INTEGER NOT NULL,
        changed_at INTEGER NOT NULL, sleep_start INTEGER, sleep_end INTEGER, sleep_min INTEGER,
        deep_min INTEGER, light_min INTEGER, rem_min INTEGER, awake_min INTEGER,
        steps INTEGER, step_source TEXT, exercise_json TEXT, heart_bpm INTEGER, resting_bpm INTEGER,
        hrv_ms REAL, last_counter INTEGER, counter_boot INTEGER)""")
    execute("""CREATE TABLE health_sync_receipts (
        record_id TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL,
        logical_date TEXT NOT NULL, type TEXT NOT NULL, state TEXT NOT NULL, seen_at INTEGER NOT NULL,
        log_id TEXT, PRIMARY KEY (record_id, started_at, ended_at))""")
    execute("CREATE INDEX index_health_sync_receipts_logical_date_state ON health_sync_receipts(logical_date, state)")
    execute("CREATE INDEX index_health_sync_receipts_started_at_ended_at ON health_sync_receipts(started_at, ended_at)")
}

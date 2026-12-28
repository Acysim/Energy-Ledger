package com.energy.ledger.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        migrateJournal { db.execSQL(it) }
    }
}

/** Only additive DDL. Legacy report formats are decoded after Room opens, never in SQLite. */
internal fun migrateJournal(execute: (String) -> Unit) {
    execute("""CREATE TABLE daily_archives (
        logical_date TEXT NOT NULL PRIMARY KEY, report_id TEXT NOT NULL, body_json TEXT NOT NULL,
        method TEXT NOT NULL, model TEXT NOT NULL, persona_json TEXT, snapshot_json TEXT NOT NULL,
        data_hash TEXT NOT NULL, created_at INTEGER NOT NULL, sealed_at INTEGER, origin TEXT NOT NULL)""")
    execute("""CREATE TABLE persona_cards (
        id TEXT NOT NULL PRIMARY KEY, profile_json TEXT NOT NULL, saved_at INTEGER NOT NULL)""")
    execute("""CREATE TABLE badge_unlocks (code TEXT NOT NULL PRIMARY KEY, unlocked_at INTEGER NOT NULL)""")
    execute("""CREATE TABLE rest_session (slot INTEGER NOT NULL PRIMARY KEY, token TEXT NOT NULL,
        started_at INTEGER NOT NULL, minutes INTEGER NOT NULL, sound TEXT NOT NULL)""")
    execute("""CREATE TABLE action_receipts (token TEXT NOT NULL PRIMARY KEY, result TEXT NOT NULL,
        posted_at INTEGER NOT NULL)""")
}

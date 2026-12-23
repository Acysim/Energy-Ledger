package com.energy.ledger.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** The cache is local to this installation. The exported ledger format remains at version 5. */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        migrateScreenCache { sql -> db.execSQL(sql) }
    }
}

internal fun migrateScreenCache(execute: (String) -> Unit) {
    // SQLite requires rebuilding the table to change a column default. No FKs target these rules.
    execute("""
        CREATE TABLE app_energy_rules_v6 (
            package_name TEXT NOT NULL PRIMARY KEY,
            app_label TEXT NOT NULL,
            category_tag TEXT NOT NULL,
            mapped_activity_id TEXT NOT NULL,
            default_polarity TEXT NOT NULL CHECK (default_polarity IN ('drain','restore')),
            default_rate_per_hour REAL NOT NULL CHECK (default_rate_per_hour >= 0),
            default_feedback_tier INTEGER NOT NULL DEFAULT 2 CHECK (default_feedback_tier IN (1,2,3)),
            overtime_decay_min INTEGER NOT NULL DEFAULT 90,
            late_night_flip_drain INTEGER NOT NULL DEFAULT 1 CHECK (late_night_flip_drain IN (0,1)),
            min_threshold_min INTEGER NOT NULL DEFAULT 3,
            auto_import_enabled INTEGER NOT NULL DEFAULT 1 CHECK (auto_import_enabled IN (0,1)),
            is_ignored INTEGER NOT NULL DEFAULT 0 CHECK (is_ignored IN (0,1)),
            updated_at TEXT NOT NULL,
            FOREIGN KEY(mapped_activity_id) REFERENCES activities(id) ON DELETE RESTRICT
        )
    """)
    execute("""
        INSERT INTO app_energy_rules_v6 SELECT package_name, app_label, category_tag, mapped_activity_id,
            default_polarity, default_rate_per_hour, default_feedback_tier, overtime_decay_min, late_night_flip_drain,
            CASE WHEN min_threshold_min = 5 THEN 3 ELSE min_threshold_min END,
            auto_import_enabled, is_ignored, updated_at FROM app_energy_rules
    """)
    execute("DROP TABLE app_energy_rules")
    execute("ALTER TABLE app_energy_rules_v6 RENAME TO app_energy_rules")
    execute("CREATE INDEX index_app_energy_rules_mapped_activity_id ON app_energy_rules(mapped_activity_id)")
    execute("""
        CREATE TABLE screen_visits (
            logical_date TEXT NOT NULL, package_name TEXT NOT NULL, started_at INTEGER NOT NULL,
            ended_at INTEGER NOT NULL, ref_key TEXT NOT NULL,
            PRIMARY KEY(logical_date, package_name, started_at)
        )
    """)
    execute("CREATE INDEX index_screen_visits_started_at ON screen_visits(started_at)")
}

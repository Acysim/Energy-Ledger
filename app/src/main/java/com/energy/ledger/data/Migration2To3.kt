package com.energy.ledger.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room wraps this migration in a transaction. No destructive fallback is permitted. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // SQLite cannot ALTER a column default. No other tables reference user_profile.
        db.execSQL("""
            CREATE TABLE user_profile_v3 (
                id TEXT NOT NULL PRIMARY KEY, display_name TEXT NOT NULL,
                day_cutoff_minutes INTEGER NOT NULL DEFAULT 240,
                base_max_energy REAL NOT NULL DEFAULT 100.0,
                min_max_energy REAL NOT NULL DEFAULT 60.0,
                global_drain_scale REAL NOT NULL DEFAULT 1.0,
                default_ema_alpha REAL NOT NULL DEFAULT 0.20,
                onboarding_start_date TEXT NOT NULL,
                schema_version INTEGER NOT NULL DEFAULT 3, updated_at INTEGER NOT NULL
            )
        """)
        db.execSQL("""
            INSERT INTO user_profile_v3 SELECT id, display_name, day_cutoff_minutes, base_max_energy,
                min_max_energy, global_drain_scale, default_ema_alpha, onboarding_start_date, 3, updated_at
            FROM user_profile
        """)
        db.execSQL("DROP TABLE user_profile")
        db.execSQL("ALTER TABLE user_profile_v3 RENAME TO user_profile")

        db.execSQL("ALTER TABLE energy_logs ADD COLUMN external_ref_key TEXT")
        db.execSQL("ALTER TABLE energy_logs ADD COLUMN is_user_overridden INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE energy_logs ADD COLUMN package_name TEXT")
        db.execSQL("CREATE UNIQUE INDEX index_energy_logs_external_ref_key ON energy_logs(external_ref_key)")
        db.execSQL("""
            CREATE TABLE app_energy_rules (
                package_name TEXT NOT NULL PRIMARY KEY,
                app_label TEXT NOT NULL,
                category_tag TEXT NOT NULL,
                mapped_activity_id TEXT NOT NULL,
                default_polarity TEXT NOT NULL CHECK (default_polarity IN ('drain','restore')),
                default_rate_per_hour REAL NOT NULL CHECK (default_rate_per_hour >= 0),
                default_feedback_tier INTEGER NOT NULL DEFAULT 2 CHECK (default_feedback_tier IN (1,2,3)),
                overtime_decay_min INTEGER NOT NULL DEFAULT 90,
                late_night_flip_drain INTEGER NOT NULL DEFAULT 1 CHECK (late_night_flip_drain IN (0,1)),
                min_threshold_min INTEGER NOT NULL DEFAULT 5,
                auto_import_enabled INTEGER NOT NULL DEFAULT 1 CHECK (auto_import_enabled IN (0,1)),
                is_ignored INTEGER NOT NULL DEFAULT 0 CHECK (is_ignored IN (0,1)),
                updated_at TEXT NOT NULL,
                FOREIGN KEY(mapped_activity_id) REFERENCES activities(id) ON DELETE RESTRICT
            )
        """)
        db.execSQL("CREATE INDEX index_app_energy_rules_mapped_activity_id ON app_energy_rules(mapped_activity_id)")
        db.execSQL("""
            CREATE TABLE auto_sleep_sessions (
                id TEXT NOT NULL PRIMARY KEY, logical_date TEXT NOT NULL,
                sleep_type TEXT NOT NULL CHECK (sleep_type IN ('main_sleep','nap')),
                inferred_bedtime TEXT NOT NULL, inferred_waketime TEXT NOT NULL,
                raw_span_min INTEGER NOT NULL,
                mid_night_wake_count INTEGER NOT NULL DEFAULT 0,
                mid_night_screen_min INTEGER NOT NULL DEFAULT 0,
                effective_sleep_min INTEGER NOT NULL, signals_json TEXT NOT NULL,
                confidence_score REAL NOT NULL CHECK (confidence_score BETWEEN 0.0 AND 1.0),
                status TEXT NOT NULL DEFAULT 'auto_imported'
                    CHECK (status IN ('auto_imported','user_confirmed','user_edited','discarded')),
                linked_log_id TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
                FOREIGN KEY(logical_date) REFERENCES daily_states(logical_date) ON DELETE RESTRICT,
                FOREIGN KEY(linked_log_id) REFERENCES energy_logs(id) ON DELETE SET NULL
            )
        """)
        db.execSQL("CREATE INDEX index_auto_sleep_sessions_logical_date ON auto_sleep_sessions(logical_date)")
        db.execSQL("CREATE INDEX index_auto_sleep_sessions_linked_log_id ON auto_sleep_sessions(linked_log_id)")
        val ids = mutableMapOf<String, String>()
        db.query("SELECT code, id FROM activities WHERE is_archived = 0").use { rows ->
            while (rows.moveToNext()) ids[rows.getString(0)] = rows.getString(1)
        }
        for (rule in Seed.rulesForIds(ids)) {
            db.execSQL("""
                INSERT INTO app_energy_rules(package_name, app_label, category_tag, mapped_activity_id,
                    default_polarity, default_rate_per_hour, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)
            """, arrayOf<Any>(rule.packageName, rule.appLabel, rule.categoryTag, rule.mappedActivityId,
                rule.defaultPolarity, rule.defaultRatePerHour, rule.updatedAt))
        }
    }
}

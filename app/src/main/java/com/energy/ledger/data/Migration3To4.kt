package com.energy.ledger.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room wraps this migration in a transaction. No destructive fallback is permitted. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // SQLite cannot ALTER a column default. No other tables reference user_profile.
        db.execSQL("""
            CREATE TABLE user_profile_v4 (
                id TEXT NOT NULL PRIMARY KEY, display_name TEXT NOT NULL,
                day_cutoff_minutes INTEGER NOT NULL DEFAULT 240,
                base_max_energy REAL NOT NULL DEFAULT 100.0,
                min_max_energy REAL NOT NULL DEFAULT 60.0,
                global_drain_scale REAL NOT NULL DEFAULT 1.0,
                default_ema_alpha REAL NOT NULL DEFAULT 0.20,
                onboarding_start_date TEXT NOT NULL,
                schema_version INTEGER NOT NULL DEFAULT 4, updated_at INTEGER NOT NULL
            )
        """)
        db.execSQL("""
            INSERT INTO user_profile_v4 SELECT id, display_name, day_cutoff_minutes, base_max_energy,
                min_max_energy, global_drain_scale, default_ema_alpha, onboarding_start_date, 4, updated_at
            FROM user_profile
        """)
        db.execSQL("DROP TABLE user_profile")
        db.execSQL("ALTER TABLE user_profile_v4 RENAME TO user_profile")

        db.execSQL("""
            CREATE TABLE companion_profile (
                id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, persona TEXT NOT NULL,
                personality TEXT NOT NULL, speaking_style TEXT NOT NULL, user_call_name TEXT NOT NULL,
                memory TEXT NOT NULL, warm_message_rules TEXT NOT NULL, custom_fallback_lines TEXT NOT NULL
            )
        """)
        val profile = CompanionProfile()
        db.execSQL("""
            INSERT INTO companion_profile (
                id, name, persona, personality, speaking_style, user_call_name,
                memory, warm_message_rules, custom_fallback_lines
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """, arrayOf<Any>(
            profile.id, profile.name, profile.persona, profile.personality, profile.speakingStyle,
            profile.userCallName, profile.memory, profile.warmMessageRules,
            LineListConverter().encode(profile.customFallbackLines)
        ))
    }
}

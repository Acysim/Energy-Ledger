package com.energy.ledger.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Database(
    entities = [
        Profile::class, Activity::class, ActivityModel::class, DailyState::class,
        ParseBatch::class, EnergyLog::class, CalibrationEvent::class, AiReport::class,
        AppEnergyRule::class, AutoSleepSession::class, CompanionProfile::class, ScreenVisit::class,
        DailyArchive::class, PersonaCard::class, BadgeUnlock::class, RestSession::class, ActionReceipt::class,
        HealthSnapshot::class, HealthReceipt::class,
    ],
    version = 8,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun dao(): LedgerDao
    abstract fun activityDao(): ActivityDao
    abstract fun journal(): JournalDao
    abstract fun health(): HealthDao

    companion object {
        @Volatile private var instance: LedgerDatabase? = null

        fun open(context: Context): LedgerDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, LedgerDatabase::class.java, "energy_ledger.db"
            ).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build().also { instance = it }
        }
    }
}

@Dao
abstract class LedgerDao {
    @Query("SELECT * FROM user_profile LIMIT 1")
    abstract suspend fun profile(): Profile?

    @Query("SELECT * FROM user_profile LIMIT 1")
    abstract fun observeProfile(): Flow<Profile?>

    @Upsert abstract suspend fun putProfile(profile: Profile)

    @Query("SELECT * FROM companion_profile WHERE id = 1")
    abstract suspend fun companionProfile(): CompanionProfile?

    @Query("SELECT * FROM companion_profile WHERE id = 1")
    abstract fun observeCompanion(): Flow<CompanionProfile?>

    @Upsert abstract suspend fun putCompanion(profile: CompanionProfile)

    @Query("SELECT * FROM activities ORDER BY sort_order, code")
    abstract suspend fun activities(): List<Activity>

    @Query("SELECT * FROM activities WHERE id = :id")
    abstract suspend fun activity(id: String): Activity?

    @Query("SELECT * FROM activities WHERE is_archived = 0 ORDER BY sort_order, code")
    abstract fun observeActivities(): Flow<List<Activity>>

    @Upsert abstract suspend fun putActivities(rows: List<Activity>)

    @Query("SELECT * FROM activity_models ORDER BY activity_id, polarity")
    abstract suspend fun models(): List<ActivityModel>

    @Query("SELECT * FROM activity_models WHERE activity_id = :id AND polarity = :polarity")
    abstract suspend fun model(id: String, polarity: String): ActivityModel?

    @Query("SELECT * FROM activity_models ORDER BY activity_id, polarity")
    abstract fun observeModels(): Flow<List<ActivityModel>>

    @Upsert abstract suspend fun putModels(rows: List<ActivityModel>)

    @Query("SELECT * FROM daily_states ORDER BY logical_date")
    abstract suspend fun days(): List<DailyState>

    @Query("SELECT * FROM daily_states WHERE logical_date BETWEEN :start AND :end ORDER BY logical_date")
    abstract suspend fun daysBetween(start: String, end: String): List<DailyState>

    @Query("SELECT * FROM daily_states WHERE logical_date = :date")
    abstract suspend fun day(date: String): DailyState?

    @Query("SELECT * FROM daily_states ORDER BY logical_date")
    abstract fun observeDays(): Flow<List<DailyState>>

    @Query("SELECT * FROM daily_states WHERE logical_date = :date")
    abstract fun observeDay(date: String): Flow<DailyState?>

    @Upsert abstract suspend fun putDays(rows: List<DailyState>)

    @Query("SELECT * FROM ai_parse_batches ORDER BY created_at, id")
    abstract suspend fun batches(): List<ParseBatch>

    @Upsert abstract suspend fun putBatches(rows: List<ParseBatch>)

    @Query("SELECT EXISTS(SELECT 1 FROM energy_logs LIMIT 1)")
    abstract suspend fun hasLedgerEntries(): Boolean

    // Export includes soft deletions. UI and calibration queries always exclude them.
    @Query("SELECT * FROM energy_logs ORDER BY started_at, created_at, id")
    abstract suspend fun logs(): List<EnergyLog>

    @Query("SELECT * FROM energy_logs WHERE id = :id")
    abstract suspend fun log(id: String): EnergyLog?

    @Query("""SELECT started_at FROM energy_logs WHERE activity_id = :id AND is_deleted = 0
        AND logical_date BETWEEN :since AND :through ORDER BY started_at DESC LIMIT 14""")
    abstract suspend fun recentBedtimes(id: String, since: String, through: String): List<Long>

    @Query("SELECT * FROM energy_logs WHERE external_ref_key = :key LIMIT 1")
    abstract suspend fun imported(key: String): EnergyLog?

    @Query("SELECT * FROM energy_logs WHERE external_ref_key IN (:keys)")
    abstract suspend fun importedScreens(keys: List<String>): List<EnergyLog>

    @Query("""SELECT * FROM energy_logs WHERE logical_date=:date AND source='auto_screen_time'
        AND external_ref_key IS NOT NULL AND package_name NOT LIKE 'win:%' AND package_name NOT LIKE 'media:win:%'""")
    abstract suspend fun localScreenHistory(date: String): List<EnergyLog>

    @Query("SELECT * FROM app_energy_rules ORDER BY app_label, package_name")
    abstract fun observeRules(): Flow<List<AppEnergyRule>>

    @Query("SELECT * FROM auto_sleep_sessions WHERE status = 'auto_imported' ORDER BY inferred_waketime DESC")
    abstract fun pendingSleep(): Flow<List<AutoSleepSession>>

    @Query("SELECT * FROM auto_sleep_sessions WHERE logical_date = :date AND status != 'discarded' ORDER BY inferred_waketime DESC")
    abstract fun observeSleepSessions(date: String): Flow<List<AutoSleepSession>>

    @Query("SELECT * FROM auto_sleep_sessions WHERE linked_log_id = :logId LIMIT 1")
    abstract suspend fun linkedSession(logId: String): AutoSleepSession?

    @Query("SELECT * FROM app_energy_rules WHERE package_name = :pkg LIMIT 1")
    abstract suspend fun rule(pkg: String): AppEnergyRule?

    @Query("""
        SELECT * FROM energy_logs WHERE logical_date = :date AND is_deleted = 0
        ORDER BY started_at, created_at, id
    """)
    abstract suspend fun logsForDay(date: String): List<EnergyLog>

    @Query("""
        SELECT * FROM energy_logs WHERE is_deleted = 0
        ORDER BY started_at DESC, created_at DESC, id DESC
    """)
    abstract fun observeLogs(): Flow<List<EnergyLog>>

    // The plot follows the reporting cutoff. The strip includes activity before that cutoff, too.
    @Query("""SELECT * FROM energy_logs WHERE is_deleted = 0
        AND (logical_date = :date OR (started_at < :until AND ended_at > :since))
        ORDER BY started_at DESC, created_at DESC, id DESC""")
    abstract fun observeDashboard(date: String, since: Long, until: Long): Flow<List<EnergyLog>>

    @Query("""SELECT v.* FROM screen_visits AS v
        LEFT JOIN energy_logs AS l ON l.external_ref_key = v.ref_key
        LEFT JOIN app_energy_rules AS r ON r.package_name = v.package_name
        WHERE (v.logical_date = :date OR (v.started_at < :until AND v.ended_at > :since))
        AND COALESCE(l.is_deleted,0) = 0 AND COALESCE(l.is_user_overridden,0) = 0
        AND COALESCE(r.is_ignored,0) = 0
        ORDER BY v.started_at, v.package_name""")
    abstract fun observeVisits(date: String, since: Long, until: Long): Flow<List<ScreenVisit>>

    @Query("""SELECT v.* FROM screen_visits v LEFT JOIN energy_logs l ON l.external_ref_key=v.ref_key
        LEFT JOIN app_energy_rules r ON r.package_name=v.package_name
        WHERE v.logical_date=:date AND coalesce(l.is_deleted,0)=0 AND coalesce(l.is_user_overridden,0)=0
        AND coalesce(r.is_ignored,0)=0 ORDER BY v.started_at""")
    abstract suspend fun visibleVisits(date: String): List<ScreenVisit>

    @Query("SELECT * FROM screen_visits WHERE logical_date = :date ORDER BY started_at, package_name")
    abstract suspend fun visitsForDay(date: String): List<ScreenVisit>

    @Query("DELETE FROM screen_visits WHERE logical_date = :date OR logical_date < :oldest")
    protected abstract suspend fun deleteVisits(date: String, oldest: String)

    @Upsert protected abstract suspend fun putVisits(rows: List<ScreenVisit>)

    // Called inside the enclosing usage import transaction.
    suspend fun replaceVisits(date: String, rows: List<ScreenVisit>) {
        require(rows.all { it.logicalDate == date && it.endedAt > it.startedAt })
        deleteVisits(date, java.time.LocalDate.parse(date).minusDays(29).toString())
        if (rows.isNotEmpty()) putVisits(rows)
    }

    @Query("""
        SELECT * FROM energy_logs WHERE logical_date = :date AND is_deleted = 0
        ORDER BY started_at DESC, created_at DESC, id DESC
    """)
    abstract fun observeLogsForDay(date: String): Flow<List<EnergyLog>>

    @Query("SELECT COUNT(DISTINCT logical_date) FROM energy_logs WHERE logical_date <= :through AND is_deleted = 0")
    abstract suspend fun activeDays(through: String): Int

    @Query("""
        SELECT * FROM energy_logs WHERE activity_id = :id AND polarity = :polarity
        AND is_deleted = 0 AND created_at > :since
        AND (source NOT IN ('auto_screen_time','auto_sleep','auto_health_sleep','auto_health_exercise') OR is_user_overridden = 1)
        ORDER BY created_at, id
    """)
    abstract suspend fun modelLogs(id: String, polarity: String, since: Long): List<EnergyLog>

    @Upsert abstract suspend fun putLogs(rows: List<EnergyLog>)

    @Query("SELECT * FROM model_calibration_events ORDER BY created_at, id")
    abstract suspend fun events(): List<CalibrationEvent>

    @Query("SELECT * FROM model_calibration_events ORDER BY created_at DESC, id DESC")
    abstract fun observeEvents(): Flow<List<CalibrationEvent>>

    @Query("""
        SELECT new_value FROM model_calibration_events
        WHERE trigger_type = 'bedtime_calibration' AND logical_date < :date
        ORDER BY logical_date DESC, created_at DESC, id DESC LIMIT 1
    """)
    abstract suspend fun scaleBefore(date: String): Double?

    @Query("""
        SELECT MAX(created_at) FROM model_calibration_events WHERE trigger_type = 'manual_reset'
        AND activity_id = :id AND polarity = :polarity
    """)
    abstract suspend fun lastReset(id: String, polarity: String): Long?

    @Upsert abstract suspend fun putEvents(rows: List<CalibrationEvent>)

    @Query("SELECT * FROM ai_reports ORDER BY created_at, id")
    abstract suspend fun reports(): List<AiReport>

    @Query("""SELECT * FROM ai_reports WHERE is_latest = 1 AND report_type = :type AND period_end = :date
        ORDER BY created_at DESC, id DESC""")
    abstract fun periodReports(type: String, date: String): Flow<List<AiReport>>

    @Query("SELECT * FROM ai_reports WHERE id = :id")
    abstract suspend fun reportById(id: String): AiReport?

    @Query("SELECT * FROM ai_reports WHERE input_hash = :hash ORDER BY created_at DESC, rowid DESC LIMIT 1")
    abstract suspend fun reportForHash(hash: String): AiReport?

    @Query("""
        UPDATE ai_reports SET is_latest = 0
        WHERE report_type = :type AND period_start = :start AND period_end = :end
    """)
    abstract suspend fun clearLatest(type: String, start: String, end: String)

    @Upsert abstract suspend fun putReports(rows: List<AiReport>)

    @Query("SELECT * FROM app_energy_rules ORDER BY package_name")
    abstract suspend fun rules(): List<AppEnergyRule>

    @Upsert abstract suspend fun putRules(rows: List<AppEnergyRule>)

    @Query("SELECT * FROM auto_sleep_sessions ORDER BY logical_date, id")
    abstract suspend fun sessions(): List<AutoSleepSession>

    @Upsert abstract suspend fun putSessions(rows: List<AutoSleepSession>)

    @Query("DELETE FROM health_snapshots") protected abstract suspend fun clearHealth()
    @Query("DELETE FROM health_sync_receipts") protected abstract suspend fun clearHealthReceipts()
    @Query("DELETE FROM daily_archives") protected abstract suspend fun clearArchives()
    @Query("DELETE FROM persona_cards") protected abstract suspend fun clearCards()
    @Query("DELETE FROM badge_unlocks") protected abstract suspend fun clearBadges()
    @Query("DELETE FROM rest_session") protected abstract suspend fun clearRest()
    @Query("DELETE FROM action_receipts") protected abstract suspend fun clearReceipts()
    @Query("DELETE FROM screen_visits") protected abstract suspend fun clearVisits()
    @Query("DELETE FROM app_energy_rules") protected abstract suspend fun clearRules()
    @Query("DELETE FROM auto_sleep_sessions") protected abstract suspend fun clearSessions()
    @Query("DELETE FROM model_calibration_events") protected abstract suspend fun clearEvents()
    @Query("DELETE FROM energy_logs") protected abstract suspend fun clearLogs()
    @Query("DELETE FROM ai_parse_batches") protected abstract suspend fun clearBatches()
    @Query("DELETE FROM daily_states") protected abstract suspend fun clearDays()
    @Query("DELETE FROM activity_models") protected abstract suspend fun clearModels()
    @Query("DELETE FROM activities") protected abstract suspend fun clearActivities()
    @Query("DELETE FROM ai_reports") protected abstract suspend fun clearReports()
    @Query("DELETE FROM companion_profile") protected abstract suspend fun clearCompanion()
    @Query("DELETE FROM user_profile") protected abstract suspend fun clearProfiles()

    @Transaction
    open suspend fun clearAll() {
        clearHealthReceipts()
        clearHealth()
        clearArchives()
        clearCards()
        clearBadges()
        clearRest()
        clearReceipts()
        clearVisits()
        clearRules()
        clearSessions()
        clearEvents()
        clearLogs()
        clearBatches()
        clearDays()
        clearModels()
        clearActivities()
        clearReports()
        clearProfiles()
        clearCompanion()
    }
}

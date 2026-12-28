package com.energy.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private fun uuid() = UUID.randomUUID().toString()

@Serializable
@Entity(tableName = "user_profile")
data class Profile(
    @PrimaryKey val id: String = uuid(),
    @SerialName("display_name") @ColumnInfo(name = "display_name") val displayName: String = "我",
    @SerialName("day_cutoff_minutes") @ColumnInfo(name = "day_cutoff_minutes", defaultValue = "240")
    val dayCutoffMinutes: Int = 240,
    @SerialName("base_max_energy") @ColumnInfo(name = "base_max_energy", defaultValue = "100.0")
    val baseMaxEnergy: Double = 100.0,
    @SerialName("min_max_energy") @ColumnInfo(name = "min_max_energy", defaultValue = "60.0")
    val minMaxEnergy: Double = 60.0,
    @SerialName("global_drain_scale") @ColumnInfo(name = "global_drain_scale", defaultValue = "1.0")
    val globalDrainScale: Double = 1.0,
    @SerialName("default_ema_alpha") @ColumnInfo(name = "default_ema_alpha", defaultValue = "0.20")
    val defaultEmaAlpha: Double = 0.20,
    @SerialName("onboarding_start_date") @ColumnInfo(name = "onboarding_start_date")
    val onboardingStartDate: String,
    @SerialName("schema_version") @ColumnInfo(name = "schema_version", defaultValue = "5")
    val schemaVersion: Int = 5,
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
) {
    init {
        require(dayCutoffMinutes in 0..480 && globalDrainScale in 0.70..1.35)
        require(minMaxEnergy > 0 && minMaxEnergy <= baseMaxEnergy)
    }
}

@Serializable
@Entity(
    tableName = "activities",
    indices = [
        Index(value = ["code"], unique = true),
        Index("is_archived", "is_pinned_quick", "sort_order"),
    ]
)
data class Activity(
    @PrimaryKey val id: String = uuid(),
    val code: String = "custom_$id",
    val name: String,
    val category: String = "custom",
    @SerialName("default_polarity") @ColumnInfo(name = "default_polarity") val defaultPolarity: String = "drain",
    @SerialName("is_dual_attribute") @ColumnInfo(name = "is_dual_attribute") val isDualAttribute: Boolean = false,
    @SerialName("default_duration_min") @ColumnInfo(name = "default_duration_min") val defaultDurationMin: Int = 60,
    @SerialName("duration_curve_type") @ColumnInfo(name = "duration_curve_type") val durationCurveType: String = "linear",
    @SerialName("mental_weight") @ColumnInfo(name = "mental_weight") val mentalWeight: Double = 0.4,
    @SerialName("physical_weight") @ColumnInfo(name = "physical_weight") val physicalWeight: Double = 0.3,
    @SerialName("emotional_weight") @ColumnInfo(name = "emotional_weight") val emotionalWeight: Double = 0.3,
    @SerialName("is_pinned_quick") @ColumnInfo(name = "is_pinned_quick") val isPinnedQuick: Boolean = false,
    @SerialName("is_builtin") @ColumnInfo(name = "is_builtin") val isBuiltin: Boolean = false,
    @SerialName("sort_order") @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @SerialName("is_archived") @ColumnInfo(name = "is_archived") val isArchived: Boolean = false,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: Long = createdAt,
) {
    init {
        require(name.isNotBlank() && code.isNotBlank() && defaultDurationMin > 0)
        require(defaultPolarity == "drain" || defaultPolarity == "restore")
        require(mentalWeight >= 0 && physicalWeight >= 0 && emotionalWeight >= 0)
        require(abs(mentalWeight + physicalWeight + emotionalWeight - 1.0) < 1e-6)
    }
}

@Serializable
@Entity(
    tableName = "activity_models",
    primaryKeys = ["activity_id", "polarity"],
    foreignKeys = [
        ForeignKey(
            entity = Activity::class, parentColumns = ["id"], childColumns = ["activity_id"],
            onDelete = ForeignKey.CASCADE, deferred = true
        )
    ]
)
data class ActivityModel(
    @SerialName("activity_id") @ColumnInfo(name = "activity_id") val activityId: String,
    val polarity: String,
    @SerialName("prior_rate_per_hour") @ColumnInfo(name = "prior_rate_per_hour") val priorRatePerHour: Double,
    @SerialName("learned_rate_per_hour") @ColumnInfo(name = "learned_rate_per_hour")
    val learnedRatePerHour: Double = priorRatePerHour,
    @SerialName("rate_min") @ColumnInfo(name = "rate_min") val rateMin: Double,
    @SerialName("rate_max") @ColumnInfo(name = "rate_max") val rateMax: Double,
    @SerialName("ema_alpha") @ColumnInfo(name = "ema_alpha") val emaAlpha: Double = 0.30,
    @SerialName("ema_abs_error") @ColumnInfo(name = "ema_abs_error") val emaAbsError: Double = 0.0,
    @SerialName("sample_count") @ColumnInfo(name = "sample_count") val sampleCount: Int = 0,
    @SerialName("confidence_level") @ColumnInfo(name = "confidence_level") val confidenceLevel: String = "low",
    @SerialName("last_calibrated_at") @ColumnInfo(name = "last_calibrated_at") val lastCalibratedAt: Long? = null,
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
) {
    init {
        require(polarity == "drain" || polarity == "restore")
        require(rateMin > 0 && priorRatePerHour in rateMin..rateMax && learnedRatePerHour in rateMin..rateMax)
        require(sampleCount >= 0 && emaAbsError >= 0 && emaAlpha in 0.0..1.0)
    }
}

@Serializable
@Entity(tableName = "daily_states")
data class DailyState(
    @PrimaryKey @SerialName("logical_date") @ColumnInfo(name = "logical_date") val logicalDate: String,
    @SerialName("max_energy") @ColumnInfo(name = "max_energy") val maxEnergy: Double = 100.0,
    @SerialName("sleep_debt_penalty") @ColumnInfo(name = "sleep_debt_penalty") val sleepDebtPenalty: Double = 0.0,
    @SerialName("sleep_quality_bonus") @ColumnInfo(name = "sleep_quality_bonus") val sleepQualityBonus: Double = 0.0,
    @SerialName("sleep_duration_min") @ColumnInfo(name = "sleep_duration_min") val sleepDurationMin: Int? = null,
    @SerialName("sleep_feedback_tier") @ColumnInfo(name = "sleep_feedback_tier") val sleepFeedbackTier: Int? = null,
    @SerialName("total_drain") @ColumnInfo(name = "total_drain") val totalDrain: Double = 0.0,
    @SerialName("total_restore") @ColumnInfo(name = "total_restore") val totalRestore: Double = 0.0,
    @SerialName("predicted_end_energy") @ColumnInfo(name = "predicted_end_energy") val predictedEndEnergy: Double = maxEnergy,
    @SerialName("calibration_status") @ColumnInfo(name = "calibration_status") val calibrationStatus: String = "pending",
    @SerialName("calibration_note") @ColumnInfo(name = "calibration_note") val calibrationNote: String? = null,
    @SerialName("calibrated_at") @ColumnInfo(name = "calibrated_at") val calibratedAt: Long? = null,
    @SerialName("unlock_stage") @ColumnInfo(name = "unlock_stage") val unlockStage: String = "cold_start",
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
)

// Drafts may be parsed before any log (and therefore before any daily state) exists.
@Serializable
@Entity(tableName = "ai_parse_batches", indices = [Index("logical_date", "status")])
data class ParseBatch(
    @PrimaryKey val id: String = uuid(),
    @SerialName("logical_date") @ColumnInfo(name = "logical_date") val logicalDate: String,
    @SerialName("raw_input") @ColumnInfo(name = "raw_input") val rawInput: String,
    @SerialName("parsed_items_json") @ColumnInfo(name = "parsed_items_json") val parsedItemsJson: String,
    @SerialName("model_name") @ColumnInfo(name = "model_name") val modelName: String,
    @SerialName("prompt_version") @ColumnInfo(name = "prompt_version") val promptVersion: String = "nl_parse_v2.0",
    val status: String = "pending",
    @SerialName("token_usage_json") @ColumnInfo(name = "token_usage_json") val tokenUsageJson: String? = null,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @SerialName("confirmed_at") @ColumnInfo(name = "confirmed_at") val confirmedAt: Long? = null,
)

@Serializable
@Entity(
    tableName = "energy_logs",
    foreignKeys = [
        ForeignKey(
            entity = DailyState::class, parentColumns = ["logical_date"], childColumns = ["logical_date"],
            deferred = true
        ),
        ForeignKey(
            entity = ActivityModel::class, parentColumns = ["activity_id", "polarity"],
            childColumns = ["activity_id", "polarity"], deferred = true
        ),
        ForeignKey(
            entity = ParseBatch::class, parentColumns = ["id"], childColumns = ["batch_id"],
            deferred = true
        ),
    ],
    indices = [
        Index("logical_date", "is_deleted", "started_at", "created_at", "id"),
        Index("activity_id", "polarity", "is_deleted", "created_at", "id"), Index("batch_id"),
        Index(value = ["external_ref_key"], unique = true),
    ]
)
data class EnergyLog(
    @PrimaryKey val id: String = uuid(),
    @SerialName("logical_date") @ColumnInfo(name = "logical_date") val logicalDate: String,
    @SerialName("activity_id") @ColumnInfo(name = "activity_id") val activityId: String,
    @SerialName("activity_name_snapshot") @ColumnInfo(name = "activity_name_snapshot") val activityNameSnapshot: String,
    val polarity: String,
    @SerialName("feedback_tier") @ColumnInfo(name = "feedback_tier") val feedbackTier: Int,
    @SerialName("started_at") @ColumnInfo(name = "started_at") val startedAt: Long,
    @SerialName("ended_at") @ColumnInfo(name = "ended_at") val endedAt: Long,
    @SerialName("duration_min") @ColumnInfo(name = "duration_min") val durationMin: Int,
    val source: String = "manual_form",
    @SerialName("batch_id") @ColumnInfo(name = "batch_id") val batchId: String? = null,
    @SerialName("crosses_day_cutoff") @ColumnInfo(name = "crosses_day_cutoff") val crossesDayCutoff: Boolean = false,
    @SerialName("energy_before") @ColumnInfo(name = "energy_before") val energyBefore: Double = 0.0,
    @SerialName("energy_after") @ColumnInfo(name = "energy_after") val energyAfter: Double = 0.0,
    @SerialName("delta_energy") @ColumnInfo(name = "delta_energy") val deltaEnergy: Double = 0.0,
    @SerialName("mental_delta") @ColumnInfo(name = "mental_delta") val mentalDelta: Double = 0.0,
    @SerialName("physical_delta") @ColumnInfo(name = "physical_delta") val physicalDelta: Double = 0.0,
    @SerialName("emotional_delta") @ColumnInfo(name = "emotional_delta") val emotionalDelta: Double = 0.0,
    @SerialName("used_rate_per_hour") @ColumnInfo(name = "used_rate_per_hour") val usedRatePerHour: Double = 0.0,
    @SerialName("model_confidence_snapshot") @ColumnInfo(name = "model_confidence_snapshot")
    val modelConfidenceSnapshot: String = "low",
    val note: String = "",
    @SerialName("is_deleted") @ColumnInfo(name = "is_deleted", defaultValue = "0") val isDeleted: Boolean = false,
    @SerialName("deleted_at") @ColumnInfo(name = "deleted_at") val deletedAt: Long? = null,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: Long = createdAt,
    @SerialName("external_ref_key") @ColumnInfo(name = "external_ref_key") val externalRefKey: String? = null,
    @SerialName("is_user_overridden") @ColumnInfo(name = "is_user_overridden", defaultValue = "0")
    val isUserOverridden: Boolean = false,
    @SerialName("package_name") @ColumnInfo(name = "package_name") val packageName: String? = null,
) {
    init {
        require(feedbackTier in 1..3 && durationMin > 0 && endedAt > startedAt)
        require(source == "quick_tap" || source == "manual_form" || source == "nl_batch" ||
            source == "auto_screen_time" || source == "auto_sleep" ||
            source == HEALTH_SLEEP || source == HEALTH_EXERCISE)
    }
}

@Serializable
@Entity(
    tableName = "model_calibration_events",
    foreignKeys = [
        ForeignKey(
            entity = EnergyLog::class, parentColumns = ["id"], childColumns = ["log_id"],
            deferred = true
        ),
        ForeignKey(
            entity = ActivityModel::class, parentColumns = ["activity_id", "polarity"],
            childColumns = ["activity_id", "polarity"], deferred = true
        ),
    ],
    indices = [
        Index("log_id"), Index("activity_id", "polarity", "created_at"),
        Index("logical_date", "trigger_type"), Index("created_at"),
    ]
)
data class CalibrationEvent(
    @PrimaryKey val id: String = uuid(),
    @SerialName("trigger_type") @ColumnInfo(name = "trigger_type") val triggerType: String,
    @SerialName("logical_date") @ColumnInfo(name = "logical_date") val logicalDate: String,
    @SerialName("log_id") @ColumnInfo(name = "log_id") val logId: String? = null,
    @SerialName("activity_id") @ColumnInfo(name = "activity_id") val activityId: String? = null,
    val polarity: String? = null,
    @SerialName("old_value") @ColumnInfo(name = "old_value") val oldValue: Double = 0.0,
    @SerialName("new_value") @ColumnInfo(name = "new_value") val newValue: Double = 0.0,
    val residual: Double = 0.0,
    @SerialName("alpha_used") @ColumnInfo(name = "alpha_used") val alphaUsed: Double = 0.0,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "ai_reports",
    indices = [
        Index("report_type", "period_start", "period_end", "is_latest"),
        Index("input_hash"),
    ]
)
data class AiReport(
    @PrimaryKey val id: String = uuid(),
    @SerialName("report_type") @ColumnInfo(name = "report_type") val reportType: String,
    @SerialName("period_start") @ColumnInfo(name = "period_start") val periodStart: String,
    @SerialName("period_end") @ColumnInfo(name = "period_end") val periodEnd: String,
    @SerialName("input_hash") @ColumnInfo(name = "input_hash") val inputHash: String,
    @SerialName("metrics_snapshot_json") @ColumnInfo(name = "metrics_snapshot_json") val metricsSnapshotJson: String,
    @SerialName("report_json") @ColumnInfo(name = "report_json") val reportJson: String,
    @SerialName("model_name") @ColumnInfo(name = "model_name") val modelName: String,
    @SerialName("prompt_version") @ColumnInfo(name = "prompt_version") val promptVersion: String = "daily_report_v2.0",
    @SerialName("confidence_note") @ColumnInfo(name = "confidence_note") val confidenceNote: String,
    @SerialName("disclaimer_shown") @ColumnInfo(name = "disclaimer_shown") val disclaimerShown: Boolean = true,
    @SerialName("generation_status") @ColumnInfo(name = "generation_status") val generationStatus: String,
    @SerialName("is_latest") @ColumnInfo(name = "is_latest") val isLatest: Boolean = true,
    @SerialName("token_usage_json") @ColumnInfo(name = "token_usage_json") val tokenUsageJson: String? = null,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "app_energy_rules",
    foreignKeys = [
        ForeignKey(
            entity = Activity::class, parentColumns = ["id"], childColumns = ["mapped_activity_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [Index("mapped_activity_id")]
)
data class AppEnergyRule(
    @PrimaryKey @SerialName("package_name") @ColumnInfo(name = "package_name") val packageName: String,
    @SerialName("app_label") @ColumnInfo(name = "app_label") val appLabel: String,
    @SerialName("category_tag") @ColumnInfo(name = "category_tag") val categoryTag: String,
    @SerialName("mapped_activity_id") @ColumnInfo(name = "mapped_activity_id") val mappedActivityId: String,
    @SerialName("default_polarity") @ColumnInfo(name = "default_polarity") val defaultPolarity: String,
    @SerialName("default_rate_per_hour") @ColumnInfo(name = "default_rate_per_hour") val defaultRatePerHour: Double,
    @SerialName("default_feedback_tier") @ColumnInfo(name = "default_feedback_tier", defaultValue = "2")
    val defaultFeedbackTier: Int = 2,
    @SerialName("overtime_decay_min") @ColumnInfo(name = "overtime_decay_min", defaultValue = "90")
    val overtimeDecayMin: Int = 90,
    @SerialName("late_night_flip_drain") @ColumnInfo(name = "late_night_flip_drain", defaultValue = "1")
    val lateNightFlipDrain: Boolean = true,
    @SerialName("min_threshold_min") @ColumnInfo(name = "min_threshold_min", defaultValue = "3")
    val minThresholdMin: Int = 3,
    @SerialName("auto_import_enabled") @ColumnInfo(name = "auto_import_enabled", defaultValue = "1")
    val autoImportEnabled: Boolean = true,
    @SerialName("is_ignored") @ColumnInfo(name = "is_ignored", defaultValue = "0") val isIgnored: Boolean = false,
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: String = Instant.now().toString(),
) {
    init {
        require(packageName.isNotBlank() && appLabel.isNotBlank() && mappedActivityId.isNotBlank())
        require(defaultPolarity == "drain" || defaultPolarity == "restore")
        require(defaultRatePerHour.isFinite() && defaultRatePerHour >= 0.0 && defaultFeedbackTier in 1..3)
        require(overtimeDecayMin >= 0 && minThresholdMin >= 0)
    }
}

/** Local display cache only. Each closed visit retains its exact boundaries and merged ledger key. */
@Entity(tableName = "screen_visits", primaryKeys = ["logical_date", "package_name", "started_at"],
    indices = [Index("started_at")])
data class ScreenVisit(
    @ColumnInfo(name = "logical_date") val logicalDate: String,
    @ColumnInfo(name = "package_name") val packageName: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long,
    @ColumnInfo(name = "ref_key") val refKey: String,
)

@Serializable
@Entity(
    tableName = "auto_sleep_sessions",
    foreignKeys = [
        ForeignKey(
            entity = DailyState::class, parentColumns = ["logical_date"], childColumns = ["logical_date"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = EnergyLog::class, parentColumns = ["id"], childColumns = ["linked_log_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("logical_date"), Index("linked_log_id")]
)
data class AutoSleepSession(
    @PrimaryKey val id: String = uuid(),
    @SerialName("logical_date") @ColumnInfo(name = "logical_date") val logicalDate: String,
    @SerialName("sleep_type") @ColumnInfo(name = "sleep_type") val sleepType: String,
    @SerialName("inferred_bedtime") @ColumnInfo(name = "inferred_bedtime") val inferredBedtime: String,
    @SerialName("inferred_waketime") @ColumnInfo(name = "inferred_waketime") val inferredWaketime: String,
    @SerialName("raw_span_min") @ColumnInfo(name = "raw_span_min") val rawSpanMin: Int,
    @SerialName("mid_night_wake_count") @ColumnInfo(name = "mid_night_wake_count", defaultValue = "0")
    val midNightWakeCount: Int = 0,
    @SerialName("mid_night_screen_min") @ColumnInfo(name = "mid_night_screen_min", defaultValue = "0")
    val midNightScreenMin: Int = 0,
    @SerialName("effective_sleep_min") @ColumnInfo(name = "effective_sleep_min") val effectiveSleepMin: Int,
    @SerialName("signals_json") @ColumnInfo(name = "signals_json") val signalsJson: String,
    @SerialName("confidence_score") @ColumnInfo(name = "confidence_score") val confidenceScore: Double,
    @ColumnInfo(defaultValue = "'auto_imported'") val status: String = "auto_imported",
    @SerialName("linked_log_id") @ColumnInfo(name = "linked_log_id") val linkedLogId: String? = null,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: String = Instant.now().toString(),
    @SerialName("updated_at") @ColumnInfo(name = "updated_at") val updatedAt: String = createdAt,
) {
    init {
        require(sleepType == "main_sleep" || sleepType == "nap")
        require(status in setOf("auto_imported", "user_confirmed", "user_edited", "discarded"))
        require(confidenceScore in 0.0..1.0 && effectiveSleepMin in 0..rawSpanMin)
        require(midNightWakeCount >= 0 && midNightScreenMin in 0..rawSpanMin)
    }
}

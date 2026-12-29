package com.energy.ledger.data
import androidx.room.*
import kotlinx.serialization.Serializable

/** A durable edition. The generation cache in ai_reports is deliberately kept independent. */
@Serializable
@Entity(tableName = "daily_archives")
data class DailyArchive(
    @PrimaryKey @ColumnInfo(name = "logical_date") val date: String,
    @ColumnInfo(name = "report_id") val reportId: String,
    @ColumnInfo(name = "body_json") val bodyJson: String,
    val method: String,
    val model: String,
    @ColumnInfo(name = "persona_json") val personaJson: String?,
    @ColumnInfo(name = "snapshot_json") val snapshotJson: String,
    @ColumnInfo(name = "data_hash") val dataHash: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "sealed_at") val sealedAt: Long? = null,
    val origin: String = "manual"
)

@Serializable
@Entity(tableName = "persona_cards")
data class PersonaCard(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "profile_json") val profileJson: String,
    @ColumnInfo(name = "saved_at") val savedAt: Long
)

@Serializable
@Entity(tableName = "badge_unlocks")
data class BadgeUnlock(@PrimaryKey val code: String, @ColumnInfo(name = "unlocked_at") val unlockedAt: Long)

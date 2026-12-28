package com.energy.ledger.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow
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

/** Single slot, consumed in the same transaction as the recovery log. */
@Entity(tableName = "rest_session")
data class RestSession(
    @PrimaryKey val slot: Int = 1,
    val token: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    val minutes: Int,
    val sound: String
) {
    @get:Ignore val endsAt: Long get() = startedAt + minutes * 60_000L
}

@Entity(tableName = "action_receipts")
data class ActionReceipt(@PrimaryKey val token: String, val result: String, @ColumnInfo(name = "posted_at") val postedAt: Long)

@Dao
interface JournalDao {
    @Query("""SELECT EXISTS(SELECT 1 FROM energy_logs WHERE is_deleted=0 AND started_at < :end
        AND ended_at > :start LIMIT 1)""")
    suspend fun occupied(start: Long, end: Long): Boolean

    @Query("SELECT * FROM daily_archives ORDER BY logical_date DESC")
    suspend fun archives(): List<DailyArchive>
    @Query("SELECT * FROM daily_archives WHERE logical_date = :date")
    suspend fun archive(date: String): DailyArchive?
    @Query("SELECT * FROM daily_archives WHERE logical_date = :date")
    fun watch(date: String): Flow<DailyArchive?>
    @Query("SELECT logical_date FROM daily_archives")
    suspend fun savedDates(): List<String>
    @Query("SELECT * FROM energy_logs WHERE is_deleted=0 AND logical_date <= :today ORDER BY started_at")
    suspend fun history(today: String): List<EnergyLog>
    @Query("SELECT * FROM daily_archives WHERE logical_date BETWEEN :start AND :end ORDER BY logical_date")
    fun month(start: String, end: String): Flow<List<DailyArchive>>
    @Query("""SELECT * FROM daily_archives WHERE instr(lower(body_json), lower(:query)) > 0
        OR instr(logical_date, :query) > 0 OR instr(lower(model),lower(:query)) > 0
        ORDER BY logical_date DESC LIMIT :limit""")
    fun search(query: String, limit: Int): Flow<List<DailyArchive>>
    @Query("""SELECT r.* FROM ai_reports r LEFT JOIN daily_archives a ON r.period_start = a.logical_date
        WHERE r.report_type = 'daily' AND r.is_latest = 1 AND a.logical_date IS NULL
        ORDER BY r.created_at DESC, r.id DESC""")
    suspend fun previousEditions(): List<AiReport>
    @Upsert suspend fun put(archive: DailyArchive)
    @Query("SELECT * FROM persona_cards ORDER BY saved_at DESC, id")
    fun watchCards(): Flow<List<PersonaCard>>
    @Query("SELECT * FROM persona_cards ORDER BY saved_at DESC, id")
    suspend fun cards(): List<PersonaCard>
    @Upsert suspend fun saveCard(card: PersonaCard)
    @Query("DELETE FROM persona_cards WHERE id = :id") suspend fun removeCard(id: String)
    @Query("SELECT * FROM badge_unlocks ORDER BY unlocked_at, code")
    fun watchBadges(): Flow<List<BadgeUnlock>>
    @Query("SELECT * FROM badge_unlocks ORDER BY unlocked_at, code")
    suspend fun badges(): List<BadgeUnlock>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun award(badges: List<BadgeUnlock>)
    @Query("SELECT * FROM rest_session WHERE slot = 1") fun watchRest(): Flow<RestSession?>
    @Query("SELECT * FROM rest_session WHERE slot = 1") suspend fun rest(): RestSession?
    @Insert suspend fun start(session: RestSession)
    @Query("UPDATE rest_session SET sound = 'off' WHERE token = :token AND sound != 'off'")
    suspend fun mute(token: String): Int
    @Query("DELETE FROM rest_session WHERE token = :token") suspend fun stop(token: String): Int
    @Query("SELECT result FROM action_receipts WHERE token = :token") suspend fun receipt(token: String): String?
    @Insert suspend fun remember(receipt: ActionReceipt)
    @Query("DELETE FROM action_receipts WHERE posted_at < :before") suspend fun expire(before: Long)
}

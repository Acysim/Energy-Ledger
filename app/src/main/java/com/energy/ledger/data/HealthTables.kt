package com.energy.ledger.data

import androidx.room.*
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val HEALTH_SLEEP = "auto_health_sleep"
internal const val HEALTH_EXERCISE = "auto_health_exercise"
internal const val HEALTH_CONNECT = "connect"
internal const val HARDWARE = "counter"
internal const val DEMO_HEALTH = "demo"

/** Persist daily aggregates, never raw heartbeat samples, routes or a device/account identifier. */
@Serializable
@Entity(tableName = "health_snapshots")
data class HealthSnapshot(
    @PrimaryKey @ColumnInfo(name = "logical_date") val date: String,
    val source: String,
    @ColumnInfo(name = "synced_at") val syncedAt: Long,
    @ColumnInfo(name = "changed_at") val changedAt: Long = syncedAt,
    @ColumnInfo(name = "sleep_start") val sleepStart: Long? = null,
    @ColumnInfo(name = "sleep_end") val sleepEnd: Long? = null,
    @ColumnInfo(name = "sleep_min") val sleepMin: Int? = null,
    @ColumnInfo(name = "deep_min") val deepMin: Int? = null,
    @ColumnInfo(name = "light_min") val lightMin: Int? = null,
    @ColumnInfo(name = "rem_min") val remMin: Int? = null,
    @ColumnInfo(name = "awake_min") val awakeMin: Int? = null,
    val steps: Long? = null,
    @ColumnInfo(name = "step_source") val stepSource: String? = null,
    @ColumnInfo(name = "exercise_json") val exerciseJson: String? = null,
    @ColumnInfo(name = "heart_bpm") val heartBpm: Int? = null,
    @ColumnInfo(name = "resting_bpm") val restingBpm: Int? = null,
    @ColumnInfo(name = "hrv_ms") val hrvMs: Double? = null,
    @ColumnInfo(name = "last_counter") val lastCounter: Long? = null,
    @ColumnInfo(name = "counter_boot") val counterBoot: Long? = null,
) {
    fun workouts() = exerciseJson?.let { Json.decodeFromString<List<Workout>>(it) }.orEmpty()
    fun hasData() = sleepMin != null || steps != null || heartBpm != null ||
        restingBpm != null || hrvMs != null || exerciseJson != null

    internal fun validate() {
        require(LocalDate.parse(date).toString() == date && source in setOf(HEALTH_CONNECT, HARDWARE, DEMO_HEALTH))
        require((sleepStart == null) == (sleepEnd == null) && (sleepEnd == null) == (sleepMin == null))
        if (sleepMin != null) {
            val length = requireNotNull(sleepEnd) - requireNotNull(sleepStart)
            require(sleepMin in 1..1440 && length in sleepMin * 60000L..86400000L)
        }
        val stages = listOfNotNull(deepMin, lightMin, remMin, awakeMin)
        require(stages.all { it in 0..1440 } && stages.sum() <= 1440 && (sleepMin != null || stages.isEmpty()))
        require((steps == null) == (stepSource == null) && (steps == null || steps in 0..10_000_000L))
        require(stepSource == null || stepSource in setOf(HEALTH_CONNECT, HARDWARE, DEMO_HEALTH))
        require(listOfNotNull(heartBpm, restingBpm).all { it in 1..300 })
        require(hrvMs == null || hrvMs in 0.0..5000.0)
        workouts().forEach { it.validate() }
    }
}

@Serializable
data class Workout(val id: String, val start: Long, val end: Long, val type: String) {
    val minutes get() = ((end - start) / 60000).toInt()
    fun validate() {
        require(id.length in 1..512 && end > start && end - start in 60_000..86_400_000L)
        require(type in setOf("步行", "跑步", "骑行", "力量", "游泳", "瑜伽", "运动"))
    }
}

/** Independent of the ledger row. A deleted or rescheduled entry must never be recreated. */
@Serializable
@Entity(tableName = "health_sync_receipts", primaryKeys = ["record_id", "started_at", "ended_at"],
    indices = [Index(value = ["logical_date", "state"]), Index(value = ["started_at", "ended_at"])])
data class HealthReceipt(
    @ColumnInfo(name = "record_id") val recordId: String,
    @ColumnInfo(name = "started_at") val start: Long,
    @ColumnInfo(name = "ended_at") val end: Long,
    @ColumnInfo(name = "logical_date") val date: String,
    val type: String,
    val state: String,
    @ColumnInfo(name = "seen_at") val seenAt: Long,
    @ColumnInfo(name = "log_id") val logId: String? = null,
) {
    fun token() = fingerprint("$recordId/$start/$end")
    fun exercise() = Workout(recordId, start, end, type)
    fun validate() {
        require(LocalDate.parse(date).toString() == date)
        require(recordId.length in 1..512 && end > start && end - start in 60_000..86_400_000L)
        if (type != "主睡眠") exercise().validate()
        require(state in setOf("booked", "ignored", "occupied", "suggested", "reference", "withdrawn"))
        require(state != "suggested" || type != "主睡眠")
        require((state == "booked") == (logId != null))
    }
}

@Dao
interface HealthDao {
    @Query("SELECT * FROM health_snapshots ORDER BY logical_date")
    suspend fun snapshots(): List<HealthSnapshot>
    @Query("SELECT * FROM health_snapshots WHERE logical_date BETWEEN :from AND :toDate ORDER BY logical_date")
    suspend fun range(from: String, toDate: String): List<HealthSnapshot>
    @Query("SELECT * FROM health_snapshots WHERE logical_date BETWEEN :from AND :toDate ORDER BY logical_date")
    fun observe(from: String, toDate: String): Flow<List<HealthSnapshot>>
    @Upsert suspend fun put(snapshot: HealthSnapshot)
    @Query("DELETE FROM health_snapshots WHERE logical_date=:date")
    suspend fun remove(date: String)
    @Query("SELECT * FROM health_sync_receipts ORDER BY started_at, ended_at, record_id")
    suspend fun receipts(): List<HealthReceipt>
    @Query("""SELECT * FROM health_sync_receipts WHERE state='suggested' AND logical_date BETWEEN :from AND :toDate
        ORDER BY ended_at DESC""")
    fun suggestions(from: String, toDate: String): Flow<List<HealthReceipt>>
    @Query("SELECT * FROM health_sync_receipts WHERE logical_date BETWEEN :from AND :toDate ORDER BY ended_at DESC")
    suspend fun during(from: String, toDate: String): List<HealthReceipt>
    @Query("""SELECT * FROM health_sync_receipts WHERE record_id=:id OR (started_at=:start AND ended_at=:end)
        ORDER BY seen_at DESC""")
    suspend fun matching(id: String, start: Long, end: Long): List<HealthReceipt>
    @Upsert suspend fun record(receipt: HealthReceipt)

    @Query("""SELECT * FROM energy_logs WHERE activity_id=:activityId AND logical_date=:date
        ORDER BY is_deleted ASC, created_at DESC""")
    suspend fun sleeps(date: String, activityId: String): List<EnergyLog>
    @Query("""SELECT EXISTS(SELECT 1 FROM energy_logs WHERE started_at < :end AND ended_at > :start
        AND (is_deleted=0 OR is_user_overridden=1 OR activity_id=:activityId))""")
    suspend fun occupied(start: Long, end: Long, activityId: String): Boolean
}

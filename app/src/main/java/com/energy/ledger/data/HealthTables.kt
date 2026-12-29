package com.energy.ledger.data

import androidx.room.*
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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

    @Query("""SELECT EXISTS(SELECT 1 FROM energy_logs WHERE id != :exceptId AND started_at < :end AND ended_at > :start
        AND (is_deleted=0 OR is_user_overridden=1 OR activity_id=:activityId))""")
    suspend fun occupiedExcept(start: Long, end: Long, activityId: String, exceptId: String): Boolean
}

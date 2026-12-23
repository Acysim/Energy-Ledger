package com.energy.ledger.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.withTransaction
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Dao
interface ActivityDao {
    @Query("SELECT * FROM activities ORDER BY sort_order, code")
    fun observeAll(): Flow<List<Activity>>

    // Deleted logs still own a foreign key and are needed for backup and audit.
    @Query("SELECT COUNT(*) FROM energy_logs WHERE activity_id = :id")
    suspend fun historyCount(id: String): Int

    @Query("SELECT COUNT(*) FROM app_energy_rules WHERE mapped_activity_id = :id")
    suspend fun ruleCount(id: String): Int

    @Query("UPDATE energy_logs SET activity_name_snapshot = :name, updated_at = :now WHERE activity_id = :id")
    suspend fun renameHistory(id: String, name: String, now: Long)

    @Query("UPDATE app_energy_rules SET mapped_activity_id = :fallbackId, updated_at = :now WHERE mapped_activity_id = :id")
    suspend fun rebind(id: String, fallbackId: String, now: String): Int

    // A model can have a manual reset before its first use. Preserve that event without a dangling FK.
    @Query("UPDATE model_calibration_events SET activity_id = NULL, polarity = NULL WHERE activity_id = :id")
    suspend fun detachModelEvents(id: String)

    @Query("""DELETE FROM activities WHERE id = :id AND is_builtin = 0 AND is_archived = 0
        AND code NOT IN ('sleep','main_sleep','nap')
        AND NOT EXISTS (SELECT 1 FROM energy_logs WHERE activity_id = :id)
        AND NOT EXISTS (SELECT 1 FROM app_energy_rules WHERE mapped_activity_id = :id)""")
    suspend fun deleteUnreferenced(id: String): Int
}

val Ledger.catalog get() = db.activityDao()
val Activity.protectedSleep get() = code == "sleep" || code == "main_sleep" || code == "nap"

internal enum class Removal { DELETE, ARCHIVE, REBIND_AND_ARCHIVE }

internal object ActivityPolicy {
    fun removal(a: Activity, history: Int, rules: Int): Removal {
        require(!a.protectedSleep) { "主睡眠和午休不能删除或归档" }
        require(!a.isArchived) { "活动已归档" }
        return when {
            rules > 0 -> Removal.REBIND_AND_ARCHIVE
            a.isBuiltin || history > 0 -> Removal.ARCHIVE
            else -> Removal.DELETE
        }
    }

    fun prepare(input: Activity, all: List<Activity>, now: Long): Activity {
        val old = all.firstOrNull { it.id == input.id }
        val name = input.name.trim()
        require(!input.isArchived && old?.isArchived != true) { "请先恢复归档活动" }
        require(input.defaultDurationMin in 1..1440) { "时长须为 1 至 1440 分钟" }
        require(all.none { it.id != input.id && it.name.equals(name, ignoreCase = true) }) { "已存在同名活动，请检查已归档列表" }
        require(!input.isPinnedQuick || all.count { it.id != input.id && it.isPinnedQuick && !it.isArchived } < 6) {
            "已置顶 6 项，请先取消一项"
        }
        if (old == null) {
            require(!input.isBuiltin && input.code == "custom_${input.id}" && input.durationCurveType == "linear") {
                "无法保存，活动已变更"
            }
            return input.copy(name = name, sortOrder = (all.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                createdAt = now, updatedAt = now)
        }
        require(old.code == input.code && old.isBuiltin == input.isBuiltin && old.updatedAt == input.updatedAt) {
            "活动已变更，请重新打开"
        }
        // Only copy editable fields. Never replace rate snapshots, weights or a built-in semantic key.
        val renamed = old.copy(name = name, isPinnedQuick = input.isPinnedQuick, updatedAt = now)
        if (old.protectedSleep) {
            require(input.copy(name = old.name, isPinnedQuick = old.isPinnedQuick) == old) {
                "主睡眠和午休仅可改名或调整快捷入口显隐"
            }
            return renamed
        }
        return renamed.copy(category = input.category.trim().ifBlank { old.category },
            defaultDurationMin = input.defaultDurationMin, defaultPolarity = input.defaultPolarity,
            isDualAttribute = input.isDualAttribute)
    }

    fun fallback(all: List<Activity>, excluding: String): Activity {
        val available = all.filter { it.id != excluding && !it.isArchived && it.isDualAttribute && it.isBuiltin }
        available.firstOrNull { it.code == "game" }?.let { return it }
        available.firstOrNull { it.code.startsWith("other_phone") }?.let { return it }
        // Even game / the previous fallback may itself be archived. Do not silently restore either.
        fun unique(base: String, taken: Set<String>) = generateSequence(1) { it + 1 }
            .map { if (it == 1) base else "$base$it" }.first { it !in taken }
        return Activity(name = unique("其他手机使用", all.map { it.name }.toSet()),
            code = unique("other_phone", all.map { it.code }.toSet()), isBuiltin = true,
            isDualAttribute = true, category = "dual", defaultDurationMin = 30,
            sortOrder = (all.maxOfOrNull { it.sortOrder } ?: -1) + 1)
    }
}

suspend fun Ledger.saveActivity(activity: Activity, syncHistory: Boolean = false) = db.withTransaction {
    val now = System.currentTimeMillis()
    val row = ActivityPolicy.prepare(activity, dao.activities(), now)
    dao.putActivities(listOf(row))
    // Retain learned and historical tracks, including any no longer offered for new entries.
    val missing = Seed.models(row, now).filter { dao.model(row.id, it.polarity) == null }
    if (missing.isNotEmpty()) dao.putModels(missing)
    if (syncHistory) catalog.renameHistory(row.id, row.name, now)
}

/** The confirmation is for the exact references the user saw. Recheck under the write lock. */
suspend fun Ledger.removeActivity(id: String, expectedRules: Int? = null, expectedHistory: Int? = null): Boolean =
    db.withTransaction {
        val a = requireNotNull(dao.activity(id)) { "活动已不存在" }
        val rules = catalog.ruleCount(id)
        val history = catalog.historyCount(id)
        require((expectedRules == null || rules == expectedRules) && (expectedHistory == null || history == expectedHistory)) {
            "流水或规则已变化，请重新确认"
        }
        val action = ActivityPolicy.removal(a, history, rules)
        if (action == Removal.DELETE) {
            catalog.detachModelEvents(id)
            check(catalog.deleteUnreferenced(id) == 1)
            return@withTransaction true
        }
        if (action == Removal.REBIND_AND_ARCHIVE) {
            val fallback = ActivityPolicy.fallback(dao.activities(), id)
            if (dao.activity(fallback.id) == null) {
                dao.putActivities(listOf(fallback))
                dao.putModels(Seed.models(fallback))
            }
            check(catalog.rebind(id, fallback.id, Instant.now().toString()) == rules)
        }
        dao.putActivities(listOf(a.copy(isArchived = true, isPinnedQuick = false, updatedAt = System.currentTimeMillis())))
        false
    }

suspend fun Ledger.restoreActivity(id: String) = db.withTransaction {
    val row = requireNotNull(dao.activity(id)) { "活动已不存在" }
    require(row.isArchived) { "活动已恢复" }
    dao.putActivities(listOf(row.copy(isArchived = false, isPinnedQuick = false, updatedAt = System.currentTimeMillis())))
}

suspend fun Ledger.moveActivity(id: String, direction: Int) = db.withTransaction {
    require(direction == -1 || direction == 1)
    val rows = dao.activities().filter { it.isPinnedQuick && !it.isArchived }
    val i = rows.indexOfFirst { it.id == id }
    val j = i + direction
    require(i in rows.indices && j in rows.indices) { "无法继续移动" }
    val a = rows[i]
    require(!a.protectedSleep) { "睡眠预设不支持手动排序" }
    val b = rows[j]
    val now = System.currentTimeMillis()
    dao.putActivities(listOf(a.copy(sortOrder = b.sortOrder, updatedAt = now),
        b.copy(sortOrder = a.sortOrder, updatedAt = now)))
}

suspend fun Ledger.resetNames() = db.withTransaction {
    val defaults = Seed.activities().associate { it.code to it.name } + ("main_sleep" to "主睡眠")
    val now = System.currentTimeMillis()
    val rows = dao.activities().map { a ->
        defaults[a.code]?.let { a.copy(name = it, updatedAt = now) } ?: a
    }
    require(rows.distinctBy { it.name.lowercase() }.size == rows.size) { "自定义活动占用了预设名称，请先改名" }
    dao.putActivities(rows.filter { it.code in defaults })
}

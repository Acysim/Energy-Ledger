package com.energy.ledger.sync

import com.energy.ledger.data.*
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

private const val LOG = "energy_logs"
private const val RULE = "app_energy_rules"
private const val MODEL = "activity_models"
private const val HEALTH = "health_snapshots"
private const val SEP = "/"
private val phoneOnlyWrites = setOf("user_profile", "companion_profile", "persona_cards", HEALTH, "health_sync_receipts")
private val wire = Json { encodeDefaults = true }
private typealias Rows = Map<String, JsonObject>

@Serializable
private data class Watermark(val id: String, val hashes: Map<String, String>)

@Serializable
private data class Packet(
    val version: Int = 1,
    val base: String? = null,
    val next: String? = null,
    val reset: Boolean = false,
    val changes: Rows = emptyMap(),
    val removed: Set<String> = emptySet()
)

data class SyncCommit(val book: Backup, val cursor: String, val sent: Int, val received: Int)
data class SyncResponse(val response: String, val commit: SyncCommit?)

private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

private fun rowKey(table: String, row: JsonObject): String {
    val id = when (table) {
        "user_profile", "companion_profile" -> "singleton"
        MODEL -> row.text("activity_id") + "/" + row.text("polarity")
        "daily_states" -> row.text("logical_date")
        RULE -> row.text("package_name")
        "daily_archives", HEALTH -> row.text("date")
        "badge_unlocks" -> row.text("code")
        "health_sync_receipts" -> wire.decodeFromJsonElement<HealthReceipt>(row).token()
        "activities", "ai_parse_batches", LOG, "model_calibration_events", "ai_reports",
        "auto_sleep_sessions", "persona_cards" -> row.text("id")
        else -> error("未知同步表")
    }
    return "$table/$id"
}

fun Backup.portableBook() = copy(schemaVersion = 7, preferences = null,
    health = health.map { it.copy(lastCounter = null, counterBoot = null) })

private val tables by lazy {
    wire.encodeToJsonElement(newDesktopBook()).jsonObject.filterValues { it is JsonArray }.keys
}

private fun Backup.rows(): Rows = buildMap {
    val json = wire.encodeToJsonElement(portableBook()).jsonObject
    for (table in tables) for (element in json.getValue(table).jsonArray) {
        val row = if (table == HEALTH) JsonObject(element.jsonObject - "lastCounter" - "counterBoot") else element.jsonObject
        require(put(rowKey(table, row), row) == null) { "存在重复同步主键" }
    }
}

private fun Rows.book(): Backup {
    val grouped = entries.groupBy({ it.key.substringBefore(SEP) }, { it.value })
    val data = buildJsonObject {
        put("schema_version", 7)
        tables.forEach { name ->
            val rows = grouped[name].orEmpty()
            put(name, JsonArray(if (name != HEALTH) rows else rows.map {
                JsonObject(it + mapOf("lastCounter" to JsonNull, "counterBoot" to JsonNull))
            }))
        }
    }
    return wire.decodeFromJsonElement<Backup>(data)
}

private fun Rows.hashes() = mapValues { fingerprint(it.value.toString()) }
private fun Watermark.save() = wire.encodeToString(this)
private fun String?.checkpoint() = this?.let { runCatching { wire.decodeFromString<Watermark>(it) }.getOrNull() }
private fun Packet.checked(): Packet {
    require(version == 1 && changes.keys.none { it in removed })
    for ((key, row) in changes) {
        val table = key.substringBefore(SEP)
        require(table in tables && rowKey(table, row) == key)
        require(table != HEALTH || ("lastCounter" !in row && "counterBoot" !in row))
    }
    return this
}

private fun Rows.countLogs() = keys.count { it.startsWith("$LOG/") }

/** The phone initiates. No peer commits an acknowledged cursor without the matching data. */
object SyncEngine {
    fun exchange(local: Backup, cursor: String?, send: (String) -> String): SyncCommit {
        val rows = local.rows()
        val hashes = rows.hashes()
        var base = cursor.checkpoint()
        repeat(2) {
            val previous = base?.hashes.orEmpty()
            val changes = rows.filterKeys { hashes[it] != previous[it] }
            val request = Packet(base = base?.id, changes = changes, removed = previous.keys - rows.keys)
            val reply = wire.decodeFromString<Packet>(send(wire.encodeToString(request))).checked()
            require(reply.base == base?.id)
            if (reply.reset) {
                require(base != null)
                base = null
            } else {
                require(reply.next != null && reply.removed.isEmpty())
                require(reply.changes.keys.none { it.substringBefore(SEP) in phoneOnlyWrites })
                val after = rows + reply.changes
                val result = after.book().also { it.validate() }
                val mark = Watermark(reply.next, after.hashes())
                return SyncCommit(result, mark.save(), changes.countLogs(), reply.changes.countLogs())
            }
        }
        error("同步进度已失效，请重试")
    }

    fun receive(local: Backup, cursor: String?, input: String): SyncResponse {
        val packet = wire.decodeFromString<Packet>(input).checked()
        require(!packet.reset && packet.next == null)
        val prior = cursor.checkpoint()
        if (packet.base != null && packet.base != prior?.id)
            return SyncResponse(wire.encodeToString(Packet(base = packet.base, reset = true)), null)
        val baseline = if (packet.base == null) emptyMap() else requireNotNull(prior).hashes
        val pc = local.portableBook()
        val old = pc.rows()
        // A desktop restore or damaged local copy must never become the source of phone-owned rows.
        // Request one fresh phone snapshot if any unchanged authoritative row has drifted.
        if (packet.base != null && (old.keys + baseline.keys).any { key ->
                key.substringBefore(SEP) in phoneOnlyWrites && key !in packet.changes && key !in packet.removed &&
                    old[key]?.let { fingerprint(it.toString()) } != baseline[key]
            }) return SyncResponse(wire.encodeToString(Packet(base = packet.base, reset = true)), null)
        val known = (baseline - packet.removed) + packet.changes.hashes()
        val merged = SyncMerge.combine(pc, old, packet.changes, packet.removed, baseline).also { it.validate() }
        val final = merged.rows()
        require(final.keys.containsAll(known.keys)) { "合并后缺少手机记录" }
        val mark = Watermark(UUID.randomUUID().toString(), final.hashes())
        val delta = final.filterKeys { mark.hashes[it] != known[it] }
        val response = Packet(base = packet.base, next = mark.id, changes = delta)
        return SyncResponse(wire.encodeToString(response), SyncCommit(merged, mark.save(),
            delta.countLogs(), packet.changes.countLogs()))
    }
}

object SyncMerge {
    // A soft deletion always wins. A correction then takes precedence over extension of a provisional span.
    // For equal edit timestamps the phone wins, even for a shorter corrected screen interval.
    // End times and randomly assigned UUIDs are not evidence of a more recent edit.
    private val rank = compareBy<EnergyLog>({ it.isDeleted }, { it.isUserOverridden }, { it.updatedAt })
    private fun editTime(row: JsonObject) = runCatching { Instant.parse(row.text("updated_at")) }.getOrNull()
        ?: Instant.MIN

    internal fun combine(pc: Backup, existing: Rows, incoming: Rows, removed: Set<String>,
                         baseline: Map<String, String>): Backup {
        val initial = baseline.isEmpty()
        if (initial) require("user_profile/singleton" in incoming && "companion_profile/singleton" in incoming)
        val rows = existing.toMutableMap()
        if (initial) {
            rows.keys.removeAll { it.substringBefore(SEP) in phoneOnlyWrites }
            // Legacy v7 backups can have different UUIDs for the same built-in catalog.
            remapCatalog(pc, rows, incoming)
        }
        for (key in removed) {
            require(key in baseline && !key.startsWith("$LOG/")) { "流水删除必须使用删除标记" }
            rows.remove(key)
        }
        for ((key, value) in incoming) {
            val previous = rows[key]
            val both = previous != null && baseline[key] != fingerprint(previous.toString())
            rows[key] = when {
                previous == null || !both -> value
                key.startsWith("$LOG/") -> {
                    val a = wire.decodeFromJsonElement<EnergyLog>(previous)
                    val b = wire.decodeFromJsonElement<EnergyLog>(value)
                    if (rank.compare(a, b) > 0) previous else value
                }
                key.startsWith("$RULE/") && editTime(previous) > editTime(value) -> previous
                else -> value
            }
        }
        val book = rows.book()
        val active = book.activities.filterNot { it.isArchived }.map { it.id }.toSet()
        val safeRules = book.rules.map { rule ->
            if (rule.mappedActivityId in active) rule else {
                val fallback = book.activities.first { !it.isArchived && it.durationCurveType != "sleep_cap" }
                rule.copy(mappedActivityId = fallback.id, isIgnored = true, autoImportEnabled = false)
            }
        }
        val logs = book.logs.toMutableList()
        // The original row and its locked successor can coexist after a concurrent edit on another device.
        val refs = logs.indices.filter { logs[it].externalRefKey != null }.groupBy { logs[it].externalRefKey }
        for (indices in refs.values.filter { it.size > 1 }) {
            val winner = indices.maxWith { a, b ->
                rank.compare(logs[a], logs[b]).takeIf { it != 0 } ?:
                    ("$LOG/${logs[a].id}" in incoming).compareTo("$LOG/${logs[b].id}" in incoming)
            }
            for (i in indices) if (i != winner) {
                val old = logs[i]
                logs[i] = old.copy(isDeleted = true, deletedAt = old.deletedAt ?: logs[winner].updatedAt,
                    externalRefKey = null)
            }
        }
        return book.copy(logs = logs, rules = safeRules).replayed()
    }

    private fun remapCatalog(pc: Backup, rows: MutableMap<String, JsonObject>, incoming: Rows) {
        fun canonical(code: String) = if (code == "main_sleep") "sleep" else code
        val phone = incoming.filterKeys { it.startsWith("activities/") }.values.associateBy { canonical(it.text("code")) }
        val aliases = pc.activities.mapNotNull { a ->
            val id = phone[canonical(a.code)]?.text("id")
            if (id == null || id == a.id) null else a.id to id
        }.toMap()
        for (a in pc.activities) {
            val key = "activities/${a.id}"
            if (a.id in aliases) rows.remove(key)
            else if (key !in incoming && a.isPinnedQuick)
                rows[key] = wire.encodeToJsonElement(a.copy(isPinnedQuick = false)).jsonObject
        }
        if (aliases.isEmpty()) return
        for ((key, row) in rows.toMap()) {
            val table = key.substringBefore(SEP)
            val field = when (table) {
                RULE -> "mapped_activity_id"
                MODEL, LOG, "model_calibration_events" -> "activity_id"
                else -> continue
            }
            val id = aliases[row.text(field)] ?: continue
            val next = JsonObject(row + (field to JsonPrimitive(id)))
            rows.remove(key)
            rows[rowKey(table, next)] = next
        }
    }
}

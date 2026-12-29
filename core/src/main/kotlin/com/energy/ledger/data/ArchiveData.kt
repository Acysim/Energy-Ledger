package com.energy.ledger.data
import com.energy.ledger.domain.EnergyEngine
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class TrendPoint(val minute: Int, val energy: Double)

@Serializable
data class EnergySnapshot(
    val sleep: Int?, val inferred: Boolean, val max: Double, val low: Double, val end: Double,
    val count: Int, val screenMinutes: Int, val screenDrain: Double, val curve: List<TrendPoint>,
    val cutoff: Int, val drain: Double, val restore: Double
)

fun fingerprint(value: String): String {
    val hex = "0123456789abcdef"
    return buildString {
        for (byte in MessageDigest.getInstance("SHA-256").digest(value.toByteArray())) {
            append(hex[(byte.toInt() and 255) shr 4])
            append(hex[byte.toInt() and 15])
        }
    }
}

/** Excludes mutable bookkeeping timestamps, persona and other days' sample counts. */
fun dayHash(date: String, rows: List<EnergyLog>): String {
    val ordered = rows.filter { !it.isDeleted && it.logicalDate == date }.sortedBy { it.id }
    // EnergyLog.createdAt defaults to the wall clock. Omitting defaults can make a new row
    // disappear from the serialized fields only during the millisecond in which it was written.
    return fingerprint(date + ordered.joinToString("\n") { archiveJson.encodeToString(it.copy(updatedAt = 0)) })
}

val archiveJson = Json { encodeDefaults = true }
fun DailyArchive.snapshot(): EnergySnapshot = Json.decodeFromString(snapshotJson)
fun DailyArchive.character(): CompanionProfile? = personaJson?.let { Json.decodeFromString(it) }
fun DailyArchive.body() = runCatching { Json.decodeFromString<DailyReport>(bodyJson) }.getOrNull()
fun DailyArchive.narrative() = runCatching { Json.decodeFromString<Narrative>(bodyJson) }.getOrNull()
fun DailyArchive.title() = body()?.headline ?: narrative()?.headline ?: "每日复盘"

fun DailyArchive.validate() {
    require(LocalDate.parse(date).toString() == date && method in setOf("ai", "offline"))
    require(body() != null || narrative() != null)
    character()?.validate()
    require(dataHash == "legacy" || dataHash.matches(Regex("[0-9a-f]{64}")))
    with(snapshot()) {
        require(max > 0 && low in 0.0..max && end in 0.0..max && count >= 0)
        require(screenMinutes >= 0 && screenDrain >= 0.0 && cutoff in 0..480)
        require(curve.isNotEmpty() && curve.all { it.minute in 0..1440 && it.energy in 0.0..max })
    }
}

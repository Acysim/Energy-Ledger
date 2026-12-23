package com.energy.ledger.data

data class ScreenSummary(
    val packageName: String,
    val minutes: Int,
    val visits: Int,
    val netEnergy: Double
)

/** Visits carry real foreground time. Use the posted duration only for unrepresented or edited rows. */
fun screenSummaries(logs: List<EnergyLog>, logicalDate: String,
                    visits: List<ScreenVisit> = emptyList()): List<ScreenSummary> {
    val posted = logs.filter { it.logicalDate == logicalDate && it.source == "auto_screen_time" &&
        !it.isDeleted && !it.packageName.isNullOrBlank() }.groupBy { requireNotNull(it.packageName) }
    val raw = visits.filter { it.logicalDate == logicalDate }.groupBy { it.packageName }
    return (posted.keys + raw.keys).mapNotNull { pkg ->
        val rows = posted[pkg].orEmpty()
        val parts = raw[pkg].orEmpty()
        val covered = parts.mapTo(hashSetOf()) { it.refKey }
        val extra = rows.filterNot { it.externalRefKey in covered }
        val minutes = (parts.sumOf { it.endedAt - it.startedAt } / 60_000L).toInt() + extra.sumOf { it.durationMin }
        if (minutes < 1) null else ScreenSummary(pkg, minutes, parts.size + extra.size, rows.sumOf { it.deltaEnergy })
    }.sortedWith(compareByDescending<ScreenSummary> { it.minutes }.thenBy { it.packageName })
}

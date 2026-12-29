package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.*
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class AppInfo(val label: String, val category: String)

internal suspend fun Ledger.ensureTrack(a: Activity, polarity: String): ActivityModel =
    dao.model(a.id, polarity) ?: Seed.models(a.copy(isDualAttribute = true))
        .single { it.polarity == polarity }.also { dao.putModels(listOf(it)) }

suspend fun Ledger.updateRule(rule: AppEnergyRule, createFallback: Boolean = false) = db.withTransaction {
    // A suggested "other phone use" activity is virtual until the user actually saves.
    // Recheck the catalog in the transaction in case a sync already created it.
    val a = if (createFallback) {
        val all = dao.activities()
        val other = AppRuleDefaults(all).other
        if (all.none { it.id == other.id }) insertOther(other)
        other
    } else requireNotNull(dao.activity(rule.mappedActivityId)) { "映射活动已删除" }
    require(!a.isArchived && !a.protectedSleep) { "请重新选择一个可用的非睡眠活动" }
    require(rule.defaultRatePerHour in 0.0..100.0 && rule.minThresholdMin in 1..1440 &&
        rule.overtimeDecayMin in 1..1440) { "请检查时长和每小时点数" }
    ensureTrack(a, rule.defaultPolarity)
    dao.putRules(listOf(rule.copy(mappedActivityId = a.id, updatedAt = Instant.now().toString())))
}

private suspend fun Ledger.insertOther(other: Activity) {
    dao.putActivities(listOf(other))
    dao.putModels(Seed.models(other))
}

suspend fun Ledger.ignoreScreen(log: EnergyLog, future: Boolean) = db.withTransaction {
    require(log.source == "auto_screen_time")
    if (future) {
        val rule = requireNotNull(dao.rule(requireNotNull(log.packageName))) { "未找到此 App 的规则" }
        dao.putRules(listOf(rule.copy(isIgnored = true, updatedAt = Instant.now().toString())))
    }
    delete(log.id)
}

suspend fun Ledger.confirmSleep(log: EnergyLog) = db.withTransaction {
    val session = requireNotNull(dao.linkedSession(log.id)) { "该睡眠记录已变更" }
    require(session.status == "auto_imported" && dao.log(log.id) == log) { "请核对最新记录" }
    dao.putSessions(listOf(session.copy(status = "user_confirmed", updatedAt = Instant.now().toString())))
}

/** Both the picker and automatic imports preview the same defaults without writing to Room. */
internal class AppRuleDefaults(private val activities: Collection<Activity>) {
    private val active = activities.filterNot { it.isArchived || it.protectedSleep }.associateBy { it.code }
    val other by lazy { ActivityPolicy.fallback(activities.toList(), active["game"]?.id.orEmpty()) }

    fun suggest(pkg: String, info: AppInfo?): AppEnergyRule {
        val preset = PresenceKeys.preset(pkg)
        val tag = when {
            pkg in PresenceKeys.games || pkg.startsWith("game:") -> "game"
            preset != null -> preset.tag
            else -> info?.category ?: "other"
        }
        val (code, rate) = when (tag) {
            "game" -> "game" to 18.0
            "video", "audio" -> "game" to 12.0
            "social" -> "social" to 15.0
            "work", "study" -> tag to 16.0
            else -> "other_phone" to 9.0
        }
        val a = active[code] ?: other
        val polarity = if (tag == "video" || tag == "audio") "restore" else "drain"
        return AppEnergyRule(pkg, preset?.title ?: info?.label?.takeIf { it.isNotBlank() } ?: pkg, tag, a.id, polarity, rate)
    }
}

private fun EnergyLog.replacing(old: EnergyLog?) = if (old == null) this else
    copy(id = old.id, createdAt = old.createdAt, logicalDate = old.logicalDate)

private fun Rest.evidence(events: List<Signal>): String {
    val signals = events.asSequence().filter { it.at in (start - 60 * MINUTE_MS)..(end + 5 * MINUTE_MS) }
        .map { it.kind }.filterNot { it == SignalKind.RESUME || it == SignalKind.PAUSE }
        .map { it.name.lowercase() }.distinct().toList() + "bed_at=$bedAt"
    return Json.encodeToString(signals)
}

/** v5 keeps the actual pre-buffer boundary alongside the signal names, without storing package names. */
fun AutoSleepSession.bedAtMillis(): Long {
    val onset = LocalDateTime.parse(inferredBedtime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    if (status == "user_edited") return onset
    return runCatching { Json.decodeFromString<List<String>>(signalsJson)
        .firstOrNull { it.startsWith("bed_at=") }?.substringAfter('=')?.toLongOrNull() }.getOrNull()
        ?.takeIf { it in (onset - 60 * MINUTE_MS)..onset } ?: onset
}

internal suspend fun ensureDailyStateExists(
    dates: Collection<String>, exists: suspend (String) -> Boolean, insert: suspend (List<DailyState>) -> Unit
) {
    val missing = dates.distinct().filterNot { exists(it) }.map { DailyState(it) }
    if (missing.isNotEmpty()) insert(missing)
}

internal fun safeRest(rest: Rest): Rest? {
    if (rest.end <= rest.start || rest.end - rest.start !in MINUTE_MS..1440 * MINUTE_MS) return null
    val span = ((rest.end - rest.start) / MINUTE_MS).toInt()
    val effective = rest.minutes.coerceIn(1, span)
    return rest.copy(minutes = effective, awakeMinutes = rest.awakeMinutes.coerceIn(0, span - effective),
        wakes = rest.wakes.coerceAtLeast(0),
        confidence = if (rest.confidence.isFinite()) rest.confidence.coerceIn(0.0, 1.0) else 0.0)
}

internal data class UsagePlan(val spans: List<Span>, val rests: List<Rest>, val dates: Set<String>,
                             val visits: List<ScreenVisit>,
                             val evidence: PresenceHistory = PresenceHistory())

/** Resolve logical days once, before touching rules or writing any child rows. */
internal fun planUsage(events: List<Signal>, prefs: CollectionPrefs, now: Long, cutoff: Int,
                      excluded: Set<String>, sleepEvents: List<Signal> = events,
                      presence: PresenceHistory = PresenceHistory()): UsagePlan {
    fun date(at: Long) = EnergyEngine.logicalDate(at.localTime(), cutoff)
    val today = date(now)
    var until = now
    val foreground = if (!prefs.screen) emptyList() else atStage("屏幕时段合并") {
        ScreenEngine.closedIntervals(events, now, excluded) { _, start ->
            // Do not charge music during an unresolved foreground tail. A later poll closes it.
            if (presence.exclusive) until = start
        }.filter { date(it.start) == today }
    }
    val evidence = if (!prefs.screen) PresenceHistory() else presence.copy(media = presence.media.mapNotNull {
        val end = minOf(it.end, until)
        if (it.start >= end || date(it.start) != today) null else it.copy(end = end)
    })
    val intervals = PresenceGate.intervals(foreground, evidence)
    // Short intervals are also evidence that a legacy open-tail booking ended early.
    val spans = ScreenEngine.mergeIntervals(intervals, includeSubMinute = true).filter { it.minutes in 0..1440 }
    val visits = displayVisits(today.toString(), intervals)
    val rests = if (!prefs.sleep) emptyList() else atStage("睡眠推断") {
        SleepEngine.infer(sleepEvents, now, if (prefs.custom) prefs.start else 1200,
            if (prefs.custom) prefs.end else 840, prefs.buffer, prefs.naps)
            .mapNotNull(::safeRest).filter { date(it.end) == today }.sortedByDescending { it.minutes }
    }
    return UsagePlan(spans, rests, (spans.filter { it.minutes > 0 }.map { date(it.start).toString() } +
        rests.map { date(it.end).toString() }).toSet(), visits, evidence)
}

internal fun EnergyLog.locksPresence(span: Span): Boolean {
    if (source != "auto_screen_time" || !isDeleted && !isUserOverridden) return false
    val pkg = packageName ?: return false
    val originalStart = externalRefKey?.substringAfterLast(':')?.toLongOrNull() ?: startedAt
    if (span.start == originalStart && pkg == span.pkg) return true
    if (span.end <= originalStart || span.start >= endedAt) return false
    return when {
        pkg.startsWith("media:") -> span.pkg == pkg
        pkg in PresenceKeys.browsers -> span.pkg.startsWith("web:") || span.pkg == pkg
        pkg.startsWith("web:") -> span.pkg.startsWith("web:") || span.pkg in PresenceKeys.browsers
        else -> false
    }
}

private fun UsagePlan.supersedes(old: EnergyLog): Boolean {
    val pkg = old.packageName ?: return false
    val newAtStart = spans.firstOrNull { it.start <= old.startedAt && it.end > old.startedAt &&
        !it.pkg.startsWith("media:") } ?: return false
    if (pkg in PresenceKeys.browsers && newAtStart.pkg.startsWith("web:"))
        return evidence.pages.any { it.browser == pkg && it.key == newAtStart.pkg && it.at in old.startedAt until old.endedAt }
    return pkg.startsWith("media:") && evidence.exclusive &&
        evidence.media.any { it.pkg == pkg && old.startedAt in it.start until it.end }
}

internal fun safeMapping(rule: AppEnergyRule, activities: Map<String, Activity>, defaults: AppRuleDefaults): AppEnergyRule {
    val mapped = activities[rule.mappedActivityId]
    return if (mapped == null || mapped.isArchived || mapped.protectedSleep)
        rule.copy(mappedActivityId = defaults.other.id) else rule
}

/** Polls and edits serialize in Room. Never train on an unreviewed automatic estimate. */
suspend fun Ledger.importUsage(
    events: List<Signal>, prefs: CollectionPrefs, now: Long, apps: Map<String, AppInfo>,
    excluded: Set<String> = emptySet(), presence: PresenceHistory = PresenceHistory()
): Int = atStage("数据库事务写入") {
    db.withTransaction {
        val cutoff = dao.profile()?.dayCutoffMinutes ?: 240
        val plan = planUsage(events, prefs, now, cutoff, excluded, presence = presence)
        importInsideTransaction(events, prefs, now, apps, plan, cutoff)
    }
}

internal suspend fun Ledger.postUsage(plan: UsagePlan, sleepEvents: List<Signal>, prefs: CollectionPrefs,
                                      now: Long, apps: Map<String, AppInfo>, cutoff: Int): Int =
    atStage("数据库事务写入") {
        db.withTransaction { importInsideTransaction(sleepEvents, prefs, now, apps, plan, cutoff) }
    }

private suspend fun Ledger.importInsideTransaction(
    events: List<Signal>, prefs: CollectionPrefs, now: Long, apps: Map<String, AppInfo>,
    plan: UsagePlan, cutoff: Int
): Int {
    if (dao.profile() == null) Seed.insert(dao, EnergyEngine.logicalDate(now.localTime()).toString())
    val profile = requireNotNull(dao.profile())
    check(cutoff == profile.dayCutoffMinutes) { "日切发生变化，请刷新" }
    fun date(at: Long) = EnergyEngine.logicalDate(at.localTime(), cutoff)
    ensureDailyStateExists(plan.dates, { dao.day(it) != null }, dao::putDays)
    val activities = dao.activities().associateBy { it.id }.toMutableMap()
    val changed = mutableListOf<EnergyLog>()
    val sessions = mutableListOf<AutoSleepSession>()
    if (prefs.screen) {
        val rules = dao.rules().associateBy { it.packageName }.toMutableMap()
        val defaults = AppRuleDefaults(activities.values)
        val pendingRules = mutableListOf<AppEnergyRule>()
        for (pkg in plan.visits.map { it.packageName }.distinct()) {
            val stored = rules[pkg]
            val rule = safeMapping(stored ?: defaults.suggest(pkg, apps[pkg]), activities, defaults)
            if (rule.mappedActivityId !in activities) {
                val fallback = defaults.other
                insertOther(fallback)
                activities[fallback.id] = fallback
            }
            if (stored != rule) {
                pendingRules += rule
                rules[pkg] = rule
            }
        }
        if (pendingRules.isNotEmpty()) dao.putRules(pendingRules)
        val today = date(now).toString()
        if (plan.spans.isNotEmpty()) {
            val visible = plan.visits.filter { rules[it.packageName]?.isIgnored != true }
            if (dao.visitsForDay(today) != visible) dao.replaceVisits(today, visible)
        }
        val keys = plan.spans.mapTo(hashSetOf(), SyncPolicy::key)
        val imported = keys.chunked(800).flatMap { dao.importedScreens(it) }.associateBy { it.externalRefKey }
        val prior = if (plan.evidence.pages.isEmpty() && plan.evidence.media.isEmpty()) emptyList()
            else dao.localScreenHistory(today)
        val locks = prior.filter { it.isDeleted || it.isUserOverridden }
        for (log in prior) {
            if (log.isDeleted || log.isUserOverridden || log.externalRefKey in keys) continue
            if (plan.supersedes(log)) {
                // Only positive evidence of reclassification can withdraw an estimate. A missing
                // usage page, changed threshold, user correction or deletion is never sufficient.
                changed += log.copy(isDeleted = true, updatedAt = now, deletedAt = now, externalRefKey = null)
            }
        }
        val tracks = mutableMapOf<Pair<String, String>, ActivityModel>()
        for (span in plan.spans) {
            val day = date(span.start)
            val rule = rules[span.pkg] ?: continue
            val key = SyncPolicy.key(span)
            val old = imported[key]
            if (locks.any { it.locksPresence(span) }) continue
            if (!SyncPolicy.accepts(rule, span)) {
                SyncPolicy.correction(old, span, today, rule, now)?.let { changed += it }
                continue
            }
            if (!SyncPolicy.acceptsScreen(old, span)) continue
            val a = activities.getValue(rule.mappedActivityId)
            if (a.isArchived || a.protectedSleep) continue
            val effect = ScreenEngine.effect(span, rule.defaultPolarity, rule.defaultRatePerHour,
                rule.overtimeDecayMin, rule.lateNightFlipDrain)
            val model = tracks.getOrPut(a.id to effect.polarity) { ensureTrack(a, effect.polarity) }
            changed += EnergyLog(logicalDate = day.toString(), activityId = a.id, activityNameSnapshot = a.name,
                polarity = effect.polarity, feedbackTier = rule.defaultFeedbackTier,
                startedAt = span.start, endedAt = span.end, durationMin = span.minutes,
                source = "auto_screen_time", packageName = span.pkg, externalRefKey = key,
                crossesDayCutoff = day != date(span.end), usedRatePerHour = effect.points * 60 / span.minutes,
                modelConfidenceSnapshot = model.confidenceLevel
            ).replacing(old)
        }
    }
    if (prefs.sleep) {
        val main = activities.values.single { it.code in setOf("sleep", "main_sleep") }
        val nap = activities.values.single { it.code == "nap" }
        for (rest in plan.rests) {
            val day = date(rest.end)
            val a = if (rest.nap) nap else main
            if (!rest.nap && db.health().sleeps(day.toString(), a.id).any { it.source == HEALTH_SLEEP }) continue
            val key = "sleep:$day:" + if (rest.nap) "nap:${rest.start}" else "main"
            val old = dao.imported(key)
            if (!SyncPolicy.accepts(old, rest.end) || changed.any { it.externalRefKey == key }) continue
            val previous = old?.let { dao.linkedSession(it.id) }
            if (previous != null && previous.status != "auto_imported") continue
            if (dao.logsForDay(day.toString()).any { it.activityId == a.id && it.id != old?.id &&
                    (!rest.nap || (it.startedAt < rest.end && it.endedAt > rest.start)) }) continue
            val model = ensureTrack(a, "restore")
            val log = EnergyLog(logicalDate = day.toString(), activityId = a.id, activityNameSnapshot = a.name,
                polarity = "restore", feedbackTier = SyncPolicy.tier(rest), startedAt = rest.start,
                endedAt = rest.end, durationMin = rest.minutes, source = "auto_sleep", externalRefKey = key,
                crossesDayCutoff = date(rest.start) != day, usedRatePerHour = model.learnedRatePerHour,
                modelConfidenceSnapshot = model.confidenceLevel
            ).replacing(old)
            changed += log
            val session = AutoSleepSession(logicalDate = log.logicalDate, sleepType = if (rest.nap) "nap" else "main_sleep",
                inferredBedtime = rest.start.localTime().toString(), inferredWaketime = rest.end.localTime().toString(),
                rawSpanMin = ((rest.end - rest.start) / MINUTE_MS).toInt(), midNightWakeCount = rest.wakes,
                midNightScreenMin = rest.awakeMinutes, effectiveSleepMin = rest.minutes,
                signalsJson = rest.evidence(events), confidenceScore = rest.confidence, linkedLogId = log.id)
            sessions += if (previous == null) session else session.copy(id = previous.id, createdAt = previous.createdAt)
        }
    }
    if (changed.isEmpty()) return 0
    dao.putLogs(changed)
    val rebuild = mutableSetOf<Pair<String, String>>()
    for (day in changed.map { it.logicalDate }.distinct().sorted()) replay(day, profile, activities, rebuild)
    // Both the ledger day and the linked log now exist for the non-deferred session FKs.
    if (sessions.isNotEmpty()) dao.putSessions(sessions)
    for ((id, polarity) in rebuild) {
        val model = requireNotNull(dao.model(id, polarity))
        dao.putModels(listOf(refit(model, activities.getValue(id), System.currentTimeMillis())))
    }
    return changed.size
}

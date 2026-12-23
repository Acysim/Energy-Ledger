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

internal object SyncPolicy {
    // Start is independent of the current cutoff, timezone and the next poll's end time.
    fun key(span: Span) = "screen:${span.pkg}:${span.start}"
    fun accepts(previous: EnergyLog?, end: Long): Boolean = previous == null ||
        (!previous.isUserOverridden && !previous.isDeleted && end > previous.endedAt)

    // A late close event can correct a longer provisional session imported by older releases.
    fun acceptsScreen(previous: EnergyLog?, span: Span): Boolean = previous == null ||
        (!previous.isDeleted && !previous.isUserOverridden &&
            (previous.endedAt != span.end || previous.durationMin != span.minutes))

    /** Withdraw a disproven automatic charge. Free the key so later real usage can qualify.
     * A missing event or a changed threshold alone cannot withdraw an existing row. */
    fun correction(previous: EnergyLog?, span: Span, date: String, rule: AppEnergyRule, now: Long): EnergyLog? {
        if (previous == null || previous.source != "auto_screen_time" || previous.logicalDate != date ||
            previous.externalRefKey != key(span) || previous.startedAt != span.start ||
            previous.isDeleted || previous.isUserOverridden || previous.endedAt <= span.end ||
            span.end <= span.start || span.minutes >= rule.minThresholdMin || span.minutes >= previous.durationMin ||
            rule.isIgnored || !rule.autoImportEnabled) return null
        return previous.copy(isDeleted = true, deletedAt = now, updatedAt = now, externalRefKey = null)
    }

    fun accepts(rule: AppEnergyRule, span: Span) = rule.autoImportEnabled && !rule.isIgnored &&
        span.minutes >= rule.minThresholdMin.coerceAtLeast(1)

    fun tier(rest: Rest) = when {
        rest.nap -> 2
        rest.minutes < 330 -> 1
        rest.minutes < 432 -> 2
        else -> 3
    }
}

/** Both the picker and automatic imports preview the same defaults without writing to Room. */
internal class AppRuleDefaults(private val activities: Collection<Activity>) {
    private val active = activities.filterNot { it.isArchived || it.protectedSleep }.associateBy { it.code }
    val other by lazy { ActivityPolicy.fallback(activities.toList(), active["game"]?.id.orEmpty()) }

    fun suggest(pkg: String, info: AppInfo?): AppEnergyRule {
        val tag = info?.category ?: "other"
        val (code, rate) = when (tag) {
            "game" -> "game" to 18.0
            "video", "audio" -> "game" to 12.0
            "social" -> "social" to 15.0
            "work", "study" -> tag to 16.0
            else -> "other_phone" to 9.0
        }
        val a = active[code] ?: other
        val polarity = if (tag == "video" || tag == "audio") "restore" else "drain"
        return AppEnergyRule(pkg, info?.label?.takeIf { it.isNotBlank() } ?: pkg, tag, a.id, polarity, rate)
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
                             val visits: List<ScreenVisit>)

/** Resolve logical days once, before touching rules or writing any child rows. */
internal fun planUsage(events: List<Signal>, prefs: CollectionPrefs, now: Long, cutoff: Int,
                      excluded: Set<String>, sleepEvents: List<Signal> = events): UsagePlan {
    fun date(at: Long) = EnergyEngine.logicalDate(at.localTime(), cutoff)
    val today = date(now)
    val intervals = if (!prefs.screen) emptyList() else atStage("屏幕时段合并") {
        ScreenEngine.closedIntervals(events, now, excluded).filter { date(it.start) == today }
    }
    // Short intervals are also evidence that a legacy open-tail booking ended early.
    val spans = ScreenEngine.mergeIntervals(intervals, includeSubMinute = true).filter { it.minutes in 0..1440 }
    val visits = displayVisits(today.toString(), intervals)
    val rests = if (!prefs.sleep) emptyList() else atStage("睡眠推断") {
        SleepEngine.infer(sleepEvents, now, if (prefs.custom) prefs.start else 1200,
            if (prefs.custom) prefs.end else 840, prefs.buffer, prefs.naps)
            .mapNotNull(::safeRest).filter { date(it.end) == today }.sortedByDescending { it.minutes }
    }
    return UsagePlan(spans, rests, (spans.filter { it.minutes > 0 }.map { date(it.start).toString() } +
        rests.map { date(it.end).toString() }).toSet(), visits)
}

internal fun safeMapping(rule: AppEnergyRule, activities: Map<String, Activity>, defaults: AppRuleDefaults): AppEnergyRule {
    val mapped = activities[rule.mappedActivityId]
    return if (mapped == null || mapped.isArchived || mapped.protectedSleep)
        rule.copy(mappedActivityId = defaults.other.id) else rule
}

/** Polls and edits serialize in Room. Never train on an unreviewed automatic estimate. */
suspend fun Ledger.importUsage(
    events: List<Signal>, prefs: CollectionPrefs, now: Long, apps: Map<String, AppInfo>,
    excluded: Set<String> = emptySet(), simulation: Boolean = false
): Int = atStage("数据库事务写入") {
    db.withTransaction {
        val cutoff = dao.profile()?.dayCutoffMinutes ?: 240
        val plan = planUsage(events, prefs, now, cutoff, excluded)
        importInsideTransaction(events, prefs, now, apps, plan, simulation, cutoff)
    }
}

internal suspend fun Ledger.postUsage(plan: UsagePlan, sleepEvents: List<Signal>, prefs: CollectionPrefs,
                                      now: Long, apps: Map<String, AppInfo>, cutoff: Int): Int =
    atStage("数据库事务写入") {
        db.withTransaction { importInsideTransaction(sleepEvents, prefs, now, apps, plan, false, cutoff) }
    }

private suspend fun Ledger.importInsideTransaction(
    events: List<Signal>, prefs: CollectionPrefs, now: Long, apps: Map<String, AppInfo>,
    plan: UsagePlan, simulation: Boolean, cutoff: Int
): Int {
    if (dao.profile() == null) Seed.insert(dao, EnergyEngine.logicalDate(now.localTime()).toString())
    val profile = requireNotNull(dao.profile())
    check(cutoff == profile.dayCutoffMinutes) { "日切发生变化，请刷新" }
    fun date(at: Long) = EnergyEngine.logicalDate(at.localTime(), cutoff)
    ensureDailyStateExists(plan.dates, { dao.day(it) != null }, dao::putDays)
    val activities = dao.activities().associateBy { it.id }.toMutableMap()
    val prefix = if (simulation) "demo:" else ""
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
        if (!simulation && plan.spans.isNotEmpty()) {
            val visible = plan.visits.filter { rules[it.packageName]?.isIgnored != true }
            if (dao.visitsForDay(today) != visible) dao.replaceVisits(today, visible)
        }
        val imported = plan.spans.map { prefix + SyncPolicy.key(it) }.chunked(800)
            .flatMap { dao.importedScreens(it) }.associateBy { it.externalRefKey }
        val tracks = mutableMapOf<Pair<String, String>, ActivityModel>()
        for (span in plan.spans) {
            val day = date(span.start)
            val rule = rules[span.pkg] ?: continue
            val key = prefix + SyncPolicy.key(span)
            val old = imported[key]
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
                modelConfidenceSnapshot = model.confidenceLevel, note = if (simulation) "模拟屏幕记录" else ""
            ).replacing(old)
        }
    }
    if (prefs.sleep) {
        val main = activities.values.single { it.code in setOf("sleep", "main_sleep") }
        val nap = activities.values.single { it.code == "nap" }
        for (rest in plan.rests) {
            val day = date(rest.end)
            val a = if (rest.nap) nap else main
            val key = prefix + "sleep:$day:" + if (rest.nap) "nap:${rest.start}" else "main"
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
                modelConfidenceSnapshot = model.confidenceLevel, note = if (simulation) "模拟睡眠记录" else ""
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

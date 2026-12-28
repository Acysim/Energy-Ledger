@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.energy.ledger.data

import androidx.room.withTransaction
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.abs
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

// Entity constructors have defaults for new records. Restoring a partial record must
// never silently generate a new UUID, timestamp, weight or energy snapshot.
private abstract class FullRow<T : Any>(
    private val serializer: KSerializer<T>,
) : KSerializer<T> by serializer {
    private val columns = serializer.descriptor.elementNames.toSet()

    override fun deserialize(decoder: Decoder): T {
        val source = decoder as JsonDecoder
        val row = source.decodeJsonElement().jsonObject
        require(row.keys == columns)
        return source.json.decodeFromJsonElement(serializer, row)
    }
}

private object FullCompanion : FullRow<CompanionProfile>(CompanionProfile.serializer())
private object FullProfile : FullRow<Profile>(Profile.serializer())
private object FullActivity : FullRow<Activity>(Activity.serializer())
private object FullModel : FullRow<ActivityModel>(ActivityModel.serializer())
private object FullDay : FullRow<DailyState>(DailyState.serializer())
private object FullBatch : FullRow<ParseBatch>(ParseBatch.serializer())
private object FullLog : FullRow<EnergyLog>(EnergyLog.serializer())
private object FullEvent : FullRow<CalibrationEvent>(CalibrationEvent.serializer())
private object FullReport : FullRow<AiReport>(AiReport.serializer())
private object FullRule : FullRow<AppEnergyRule>(AppEnergyRule.serializer())
private object FullSession : FullRow<AutoSleepSession>(AutoSleepSession.serializer())
private object FullHealth : FullRow<HealthSnapshot>(HealthSnapshot.serializer())
private object FullHealthReceipt : FullRow<HealthReceipt>(HealthReceipt.serializer())

@Serializable
data class Backup(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("user_profile") val profiles: List<@Serializable(with = FullProfile::class) Profile>,
    val activities: List<@Serializable(with = FullActivity::class) Activity>,
    @SerialName("activity_models") val models: List<@Serializable(with = FullModel::class) ActivityModel>,
    @SerialName("daily_states") val days: List<@Serializable(with = FullDay::class) DailyState>,
    @SerialName("ai_parse_batches") val batches: List<@Serializable(with = FullBatch::class) ParseBatch>,
    @SerialName("energy_logs") val logs: List<@Serializable(with = FullLog::class) EnergyLog>,
    @SerialName("model_calibration_events") val events: List<@Serializable(with = FullEvent::class) CalibrationEvent>,
    @SerialName("ai_reports") val reports: List<@Serializable(with = FullReport::class) AiReport>,
    @SerialName("app_energy_rules") val rules: List<@Serializable(with = FullRule::class) AppEnergyRule>,
    @SerialName("auto_sleep_sessions") val sessions: List<@Serializable(with = FullSession::class) AutoSleepSession>,
    @SerialName("companion_profile")
    val companions: List<@Serializable(with = FullCompanion::class) CompanionProfile> = listOf(CompanionProfile()),
    @SerialName("device_preferences") val preferences: BackupPreferences? = null,
    @SerialName("daily_archives") val archives: List<DailyArchive> = emptyList(),
    @SerialName("persona_cards") val cards: List<PersonaCard> = emptyList(),
    @SerialName("badge_unlocks") val badges: List<BadgeUnlock> = emptyList(),
    @SerialName("health_snapshots") val health: List<@Serializable(with = FullHealth::class) HealthSnapshot> = emptyList(),
    @SerialName("health_sync_receipts") val healthReceipts: List<@Serializable(with = FullHealthReceipt::class) HealthReceipt> = emptyList(),
) {
    companion object {
        private val json = Json { encodeDefaults = true }
        private val dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** One consistent view of all tables. No device preferences or API credentials. */
        suspend fun capture(db: LedgerDatabase) = db.withTransaction {
            with(db.dao()) {
                Backup(7, listOf(requireNotNull(profile())), activities(), models(), days(),
                    batches(), logs(), events(), reports(), rules(), sessions(), listOf(requireNotNull(companionProfile())),
                    archives = db.journal().archives(), cards = db.journal().cards(), badges = db.journal().badges(),
                    health = db.health().snapshots().map { it.copy(lastCounter = null, counterBoot = null) },
                    healthReceipts = db.health().receipts())
            }
        }

        fun read(input: InputStream): Backup {
            val data = try {
                val file = json.decodeFromStream<JsonObject>(input)
                val version = file.getValue("schema_version")
                require(("companion_profile" in file) == (version in (4..7).map { JsonPrimitive(it) }))
                if (version == JsonPrimitive(7)) require(file.keys.containsAll(
                    listOf("health_snapshots", "health_sync_receipts")))
                if (version == JsonPrimitive(6) || version == JsonPrimitive(7)) require(file.keys.containsAll(
                    listOf("daily_archives", "persona_cards", "badge_unlocks")))
                val decoded = when (version) {
                    JsonPrimitive(7), JsonPrimitive(6), JsonPrimitive(5), JsonPrimitive(3) -> json.decodeFromJsonElement<Backup>(file)
                    JsonPrimitive(4) -> {
                        val old = file.getValue("companion_profile").jsonArray.single().jsonObject
                        require("raw_prompt_backup" !in old)
                        val person = JsonObject(old + ("raw_prompt_backup" to JsonPrimitive("")))
                        json.decodeFromJsonElement<Backup>(JsonObject(file +
                            ("companion_profile" to JsonArray(listOf(person)))))
                    }
                    JsonPrimitive(2) -> upgradeV2(file)
                    else -> throw IllegalArgumentException("未知备份版本")
                }
                if (decoded.schemaVersion in 3..4) {
                    val profile = decoded.profiles.single()
                    require(profile.schemaVersion == decoded.schemaVersion)
                    decoded.copy(schemaVersion = 5, profiles = listOf(profile.copy(schemaVersion = 5)))
                } else decoded
            } catch (e: RuntimeException) {
                throw IllegalArgumentException("备份格式有误或缺少字段，原账本已保留", e)
            }
            data.validate()
            return data
        }

        /** Mirror the database migration. Only fields introduced in v3 may be missing. */
        private fun upgradeV2(file: JsonObject): Backup {
            require("app_energy_rules" !in file && "auto_sleep_sessions" !in file)
            val newColumns = mapOf(
                "external_ref_key" to JsonNull, "is_user_overridden" to JsonPrimitive(false),
                "package_name" to JsonNull
            )
            val logs = file.getValue("energy_logs").jsonArray.map {
                val row = it.jsonObject
                require(newColumns.keys.none(row::containsKey))
                JsonObject(row + newColumns)
            }
            val expanded = JsonObject(file + mapOf(
                "energy_logs" to JsonArray(logs), "app_energy_rules" to JsonArray(emptyList()),
                "auto_sleep_sessions" to JsonArray(emptyList())
            ))
            val old = json.decodeFromJsonElement<Backup>(expanded)
            val profile = old.profiles.single()
            require(profile.schemaVersion == 2)
            return old.copy(schemaVersion = 3, profiles = listOf(profile.copy(schemaVersion = 3)),
                rules = Seed.rules(old.activities))
        }

        /** Quote all free text, including embedded newlines. Keep signed numbers numeric. */
        private fun quote(value: String): String {
            val prefix = if (value.trimStart().firstOrNull()?.let { it in "=+-@" } == true) "'" else ""
            return "\"" + prefix + value.replace("\"", "\"\"") + "\""
        }

        fun writeCsv(logs: List<EnergyLog>, output: OutputStream) {
            val writer = output.bufferedWriter(Charsets.UTF_8)
            writer.write("\uFEFF逻辑日,活动,类型,反馈档位,开始时间,结束时间,时长（分钟）,跨日切,记录前精力," +
                "记录后精力,精力变动,脑力变动,体力变动,情绪变动,使用速率,模型可信度,来源,备注,流水ID,活动ID,批次ID,包名,外部关联键,用户已修正\r\n")
            for (row in logs) {
                if (row.isDeleted) continue
                with(row) {
                    writer.write(listOf(
                        logicalDate, quote(activityNameSnapshot), if (polarity == "drain") "消耗" else "恢复",
                        feedbackTier, startedAt.localTime().format(dateTime), endedAt.localTime().format(dateTime),
                        durationMin, if (crossesDayCutoff) "是" else "否", energyBefore, energyAfter, deltaEnergy,
                        mentalDelta, physicalDelta, emotionalDelta, usedRatePerHour,
                        quote(modelConfidenceSnapshot), quote(source), quote(note), quote(id), quote(activityId), quote(batchId.orEmpty()),
                        quote(packageName.orEmpty()), quote(externalRefKey.orEmpty()), if (isUserOverridden) "是" else "否"
                    ).joinToString(","))
                    writer.write("\r\n")
                }
            }
            writer.flush()
        }
    }

    fun write(output: OutputStream) = json.encodeToStream(this, output)

    /** Check emptiness inside the transaction so a new entry can never be erased by a stale offer. */
    suspend fun restoreAndReplay(ledger: Ledger, onlyEmpty: Boolean) = ledger.db.withTransaction {
        require(!onlyEmpty || !ledger.dao.hasLedgerEntries()) { "已有新流水，已取消自动恢复" }
        restore(ledger.db)
        val byId = activities.associateBy { it.id }
        val rebuild = mutableSetOf<Pair<String, String>>()
        days.sortedBy { it.logicalDate }.forEach {
            ledger.replay(it.logicalDate, profiles.single(), byId, rebuild)
        }
        for ((id, polarity) in rebuild) {
            val activity = byId.getValue(id)
            if (activity.durationCurveType != "sleep_cap") {
                val model = requireNotNull(ledger.dao.model(id, polarity))
                ledger.dao.putModels(listOf(ledger.refit(model, activity, System.currentTimeMillis())))
            }
        }
    }

    suspend fun restore(db: LedgerDatabase) {
        validate()
        db.withTransaction {
            with(db.dao()) {
                clearAll()
                putProfile(profiles.single())
                putCompanion(companions.single())
                putActivities(activities)
                putModels(models)
                putDays(days)
                putBatches(batches)
                putLogs(logs)
                putEvents(events)
                putReports(reports)
                putRules(rules)
                putSessions(sessions)
                for (row in archives) db.journal().put(row)
                for (card in cards) db.journal().saveCard(card)
                db.journal().award(badges)
                for (value in health) db.health().put(value.copy(lastCounter = null, counterBoot = null))
                for (value in healthReceipts) db.health().record(value)
                Ledger(db).indexLegacyReports()
            }
        }
    }

    private fun validate() {
        // The portable envelope now includes journal tables. user_profile itself is still v5.
        require(schemaVersion in 5..7 && profiles.singleOrNull()?.schemaVersion == 5) {
            "备份须包含单个用户，且账本版本与用户版本一致"
        }
        try {
            validateTables()
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("备份内容或关联记录有误，原账本已保留", e)
        }
    }

    private fun validateTables() {
        fun <T> ids(rows: List<T>, key: (T) -> String): Set<String> =
            rows.mapTo(hashSetOf(), key).also { keys ->
                require(keys.size == rows.size)
                keys.forEach { require(UUID.fromString(it).toString().equals(it, ignoreCase = true)) }
            }
        preferences?.validate()
        require(archives.distinctBy { it.date }.size == archives.size)
        val byReport = reports.associateBy { it.id }
        for (archive in archives) {
            archive.validate()
            val original = byReport.getValue(archive.reportId)
            require(original.reportType == "daily" && original.periodEnd == archive.date &&
                original.reportJson == archive.bodyJson)
        }
        require(cards.distinctBy { it.id }.size == cards.size)
        for (card in cards) {
            require(card.id == fingerprint(card.profileJson))
            json.decodeFromString<CompanionProfile>(card.profileJson).validate()
        }
        require(badges.distinctBy { it.code }.size == badges.size && badges.all { it.code.length in 1..64 })
        companions.single().validate()
        ids(profiles, Profile::id)
        LocalDate.parse(profiles.single().onboardingStartDate)
        val activityIds = ids(activities, Activity::id)
        val batchIds = ids(batches, ParseBatch::id)
        val logIds = ids(logs, EnergyLog::id)
        require(schemaVersion >= 7 || (health.isEmpty() && healthReceipts.isEmpty()))
        require(health.distinctBy { it.date }.size == health.size)
        health.forEach(HealthSnapshot::validate)
        require(healthReceipts.distinctBy { Triple(it.recordId, it.start, it.end) }.size == healthReceipts.size)
        for (item in healthReceipts) {
            item.validate()
            require(item.logId == null || item.logId in logIds)
        }
        ids(events, CalibrationEvent::id)
        ids(reports, AiReport::id)
        ids(sessions, AutoSleepSession::id)

        val byCode = activities.associateBy(Activity::code)
        require(byCode.size == activities.size)
        require(activities.count { it.isPinnedQuick } <= 6)
        require(activities.distinctBy { it.name.trim().lowercase() }.size == activities.size)
        require(("sleep" in byCode) xor ("main_sleep" in byCode))
        Seed.activities(0).forEach { preset ->
            val saved = byCode.getValue(if (preset.code == "sleep" && "main_sleep" in byCode) "main_sleep" else preset.code)
            require(saved.isBuiltin)
            if (preset.protectedSleep) {
                require(!saved.isArchived && saved.defaultDurationMin == preset.defaultDurationMin)
                require(saved.defaultPolarity == preset.defaultPolarity && saved.isDualAttribute == preset.isDualAttribute)
                require(saved.durationCurveType == preset.durationCurveType)
                require(saved.category == preset.category && saved.mentalWeight == preset.mentalWeight &&
                    saved.physicalWeight == preset.physicalWeight && saved.emotionalWeight == preset.emotionalWeight)
            }
        }
        val activeIds = activities.filterNot { it.isArchived }.mapTo(hashSetOf()) { it.id }
        require(rules.distinctBy { it.packageName }.size == rules.size)
        require(rules.all { it.mappedActivityId in activeIds })
        val expected = activities.flatMap { activity ->
            require(!activity.isArchived || !activity.isPinnedQuick)
            require(activity.defaultDurationMin in 1..1440)
            require(activity.durationCurveType in setOf("linear", "convex_fatigue", "inverted_u_recovery", "sleep_cap"))
            Seed.models(activity, 0).map { it.activityId to it.polarity }
        }
        val tracks = models.mapTo(hashSetOf()) { it.activityId to it.polarity }
        // A polarity change can leave an inactive model referenced by historical logs or events.
        require(tracks.size == models.size && tracks.containsAll(expected))
        require(models.all { it.activityId in activityIds })
        val dates = days.mapTo(hashSetOf(), DailyState::logicalDate)
        require(dates.size == days.size)
        days.forEach {
            LocalDate.parse(it.logicalDate)
            require(it.predictedEndEnergy in 0.0..it.maxEnergy && it.maxEnergy > 0)
            require(it.totalDrain >= 0 && it.totalRestore >= 0)
        }
        batches.forEach {
            LocalDate.parse(it.logicalDate)
            json.parseToJsonElement(it.parsedItemsJson).jsonArray
        }
        val refs = hashSetOf<String>()
        logs.forEach {
            it.externalRefKey?.let { key -> require(refs.add(key)) }
            require(it.logicalDate in dates && (it.activityId to it.polarity) in tracks)
            require(it.batchId == null || it.batchId in batchIds)
            val elapsed = it.endedAt - it.startedAt
            require(it.durationMin in 1..1440)
            if (it.source.startsWith("auto_")) {
                require(elapsed >= it.durationMin * 60_000L)
                require(it.isDeleted || it.externalRefKey != null)
            } else require(elapsed == it.durationMin * 60_000L)
            require((it.usedRatePerHour > 0 || it.source == "auto_screen_time" && it.usedRatePerHour == 0.0)
                && abs(it.energyAfter - it.energyBefore - it.deltaEnergy) < 1e-6)
            require(abs(it.mentalDelta + it.physicalDelta + it.emotionalDelta - it.deltaEnergy) < 1e-6)
        }
        sessions.forEach {
            require(it.logicalDate in dates)
            require(it.linkedLogId == null || it.linkedLogId in logIds)
        }
        events.forEach {
            LocalDate.parse(it.logicalDate)
            require(it.logId == null || it.logId in logIds)
            if (it.activityId != null || it.polarity != null) {
                require(it.activityId != null && it.polarity != null && (it.activityId to it.polarity) in tracks)
            }
        }
        reports.forEach {
            require(LocalDate.parse(it.periodStart) <= LocalDate.parse(it.periodEnd))
            require(it.reportType in setOf("daily", "weekly", "monthly"))
            require(it.generationStatus in setOf("ok", "fallback_rule", "failed"))
            json.parseToJsonElement(it.metricsSnapshotJson).jsonObject
            json.parseToJsonElement(it.reportJson).jsonObject
        }
    }
}

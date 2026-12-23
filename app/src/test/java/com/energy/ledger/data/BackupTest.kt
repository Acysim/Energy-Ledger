package com.energy.ledger.data

import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    @Test fun alternateSleepKeyIsPreservedAndUnsafeCatalogIsRejected() {
        val alt = backup.copy(activities = activities.map { if (it.code == "sleep") it.copy(code = "main_sleep") else it })
        assertEquals(alt, Backup.read(encode(alt).byteInputStream()))
        for (extra in listOf(Activity(name = "学习"), Activity(name = "第七项", isPinnedQuick = true))) {
            val invalid = backup.copy(activities = activities + extra, models = backup.models + Seed.models(extra))
            assertThrows(IllegalArgumentException::class.java) { Backup.read(encode(invalid).byteInputStream()) }
        }
    }
    private val date = "2026-12-22"
    private val activities = Seed.activities()
    private val batch = ParseBatch(logicalDate = date, rawInput = "上午学习", parsedItemsJson = "[]", modelName = "local")
    private val row = EnergyLog(
        logicalDate = date, activityId = activities.first().id, activityNameSnapshot = "学习,\"写作\"",
        polarity = "drain", feedbackTier = 2, startedAt = 1, endedAt = 3600001, durationMin = 60,
        source = "nl_batch", batchId = batch.id, energyBefore = 100.0, energyAfter = 82.0, deltaEnergy = -18.0,
        mentalDelta = -15.3, physicalDelta = -0.9, emotionalDelta = -1.8, usedRatePerHour = 18.0,
        note = "=SUM(1,2)\n第二行"
    )
    private val deleted = row.copy(id = UUID.randomUUID().toString(), isDeleted = true, deletedAt = 123, note = "撤销")
    private val backup = Backup(
        5, listOf(Profile(onboardingStartDate = date)), activities, activities.flatMap { Seed.models(it) },
        listOf(DailyState(date, totalDrain = 18.0, predictedEndEnergy = 82.0)), listOf(batch), listOf(row, deleted),
        listOf(CalibrationEvent(triggerType = "event_log", logicalDate = date, logId = row.id,
            activityId = row.activityId, polarity = row.polarity)),
        listOf(AiReport(reportType = "daily", periodStart = date, periodEnd = date, inputHash = "sample",
            metricsSnapshotJson = "{}", reportJson = "{}", modelName = "local", confidenceNote = "样本收集期",
            generationStatus = "fallback_rule")),
        listOf(AppEnergyRule("org.example.app", "示例", "study", row.activityId, "drain", 13.0)),
        listOf(AutoSleepSession(logicalDate = date, sleepType = "nap", inferredBedtime = "2026-12-22T13:00",
            inferredWaketime = "2026-12-22T13:25", rawSpanMin = 25, effectiveSleepMin = 25,
            signalsJson = "[]", confidenceScore = 0.7))
    )

    private fun encode(data: Backup) = ByteArrayOutputStream().also { data.write(it) }.toString("UTF-8")

    @Test fun completeSnapshotRoundTripsWithDeletedLogs() {
        val text = encode(backup)
        assertTrue(text.startsWith("{\"schema_version\":5,\"user_profile\":["))
        assertTrue(text.contains("\"model_calibration_events\""))
        assertTrue(text.contains("\"deleted_at\":null"))
        assertEquals(backup, Backup.read(text.byteInputStream()))
    }

    @Test fun characterCardSurvivesRoundTripAndLegacyFilesGetDefaults() {
        val character = CompanionProfile(name = "小雪", memory = "准备远足", speakingStyle = "简洁",
            rawPromptBackup = "原文\n【描述】", userCallName = "小叶", warmMessageRules = "晚安", customFallbackLines = listOf("喝水", "小憩"))
        val customized = backup.copy(companions = listOf(character))
        val encoded = encode(customized)
        assertTrue(encoded.contains("\"custom_fallback_lines\":[\"喝水\",\"小憩\"]"))
        assertEquals(customized, Backup.read(encoded.byteInputStream()))
        val legacy = backup.copy(schemaVersion = 3, profiles = listOf(backup.profiles.single().copy(schemaVersion = 3)))
        fun withoutCharacter(value: Backup) =
            JsonObject(Json.parseToJsonElement(encode(value)).jsonObject - "companion_profile").toString()
        assertEquals(backup, Backup.read(withoutCharacter(legacy).byteInputStream()))
        assertThrows(IllegalArgumentException::class.java) { Backup.read(withoutCharacter(backup).byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) {
            Backup.read(encode(backup.copy(companions = listOf(character, character))).byteInputStream())
        }
    }

    @Test fun v4KeepsMemoryWhileV5RequiresTheNewField() {
        val customized = backup.copy(companions = listOf(CompanionProfile(memory = "请提醒我休息")))
        val current = Json.parseToJsonElement(encode(customized)).jsonObject
        val oldRow = current.getValue("companion_profile").jsonArray.single().jsonObject - "raw_prompt_backup"
        val withoutRaw = JsonObject(current + ("companion_profile" to JsonArray(listOf(JsonObject(oldRow))))).toString()
        val old = withoutRaw.replace("\"schema_version\":5", "\"schema_version\":4")
        assertEquals(customized, Backup.read(old.byteInputStream()))
        assertThrows(IllegalArgumentException::class.java) { Backup.read(withoutRaw.byteInputStream()) }
    }

    @Test fun portablePreferencesRoundTripButCredentialsAndUnsafePathsAreRejected() {
        val options = BackupPreferences(false, true, CollectionPrefs(screen = true, naps = true),
            null, null, true, listOf("https://updates.example.org/manifest.json"), true, false)
        val full = backup.copy(preferences = options)
        assertEquals(full, Backup.read(encode(full).byteInputStream()))
        for (bad in listOf(options.copy(avatarPath = "../file"),
            options.copy(updateSources = listOf("https://example.org/update?token=test")),
            options.copy(updateSources = listOf("https://user:password@example.org/update")),
            options.copy(collection = CollectionPrefs(start = -1)))) {
            assertThrows(IllegalArgumentException::class.java) {
                Backup.read(encode(full.copy(preferences = bad)).byteInputStream())
            }
        }
    }

    @Test fun invalidVersionMissingFieldsDuplicatesAndDanglingReferencesAreRejected() {
        val text = encode(backup)
        val corrupt = listOf(
            encode(backup.copy(schemaVersion = 1)),
            encode(backup.copy(profiles = listOf(backup.profiles.single().copy(schemaVersion = 2)))),
            encode(backup.copy(rules = backup.rules + backup.rules)),
            encode(backup.copy(rules = listOf(backup.rules.single().copy(mappedActivityId = "missing")))),
            encode(backup.copy(sessions = listOf(backup.sessions.single().copy(linkedLogId = "missing")))),
            text.replace("\"app_energy_rules\":", "\"unknown_rules\":"),
            text.replace("\"is_user_overridden\":false,", ""),
            text.replace("\"is_deleted\":false,", ""),
            text.take(text.length / 2),
            encode(backup.copy(logs = listOf(row, row))),
            encode(backup.copy(batches = emptyList())),
            encode(backup.copy(models = backup.models.drop(1))),
            encode(backup.copy(logs = listOf(row.copy(deltaEnergy = 1.0)))),
        )
        corrupt.forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { Backup.read(invalid.byteInputStream()) }
        }
    }

    @Test fun oldLedgerMigratesWithoutDroppingHistoricalRowsOrInventingMissingV2Fields() {
        val root = Json.parseToJsonElement(encode(backup.copy(schemaVersion = 2,
            profiles = listOf(backup.profiles.single().copy(schemaVersion = 2))))).jsonObject
        val rows = root.getValue("energy_logs").jsonArray.map {
            JsonObject(it.jsonObject - setOf("external_ref_key", "is_user_overridden", "package_name"))
        }
        val legacy = JsonObject(root - setOf("app_energy_rules", "auto_sleep_sessions", "companion_profile") +
            ("energy_logs" to JsonArray(rows))).toString()
        val restored = Backup.read(legacy.byteInputStream())
        assertEquals(5, restored.schemaVersion)
        assertEquals(5, restored.profiles.single().schemaVersion)
        assertEquals(backup.logs, restored.logs)
        assertEquals(Seed.rules(activities).map { it.packageName to it.mappedActivityId },
            restored.rules.map { it.packageName to it.mappedActivityId })
        assertTrue(restored.sessions.isEmpty())
        assertEquals(restored, Backup.read(encode(restored).byteInputStream()))
        assertThrows(IllegalArgumentException::class.java) {
            Backup.read(legacy.replace("\"is_deleted\":false,", "").byteInputStream())
        }
    }

    @Test fun archivesRetainOldPolarityModelsAndSnapshotsButCannotReceiveRules() {
        val previous = activities.first()
        val changed = previous.copy(name = "阅读笔记", defaultPolarity = "restore",
            isArchived = true, isPinnedQuick = false)
        val archived = backup.copy(activities = listOf(changed) + activities.drop(1),
            models = backup.models + Seed.models(changed))
        assertThrows(IllegalArgumentException::class.java) {
            Backup.read(encode(archived).byteInputStream())
        }
        val rebound = archived.copy(rules = listOf(backup.rules.single().copy(mappedActivityId = activities[1].id)))
        assertEquals(rebound, Backup.read(encode(rebound).byteInputStream()))
    }

    @Test fun sleepPresetsCanBeRenamedAndHiddenButNotArchivedOrRetunedByImport() {
        for (code in listOf("sleep", "nap")) {
            val renamed = activities.single { it.code == code }.copy(name = "休息", isPinnedQuick = false)
            fun withPreset(a: Activity) = backup.copy(activities = activities.map { if (it.code == code) a else it })
            assertEquals(withPreset(renamed), Backup.read(encode(withPreset(renamed)).byteInputStream()))
            listOf(renamed.copy(isArchived = true), renamed.copy(isBuiltin = false),
                renamed.copy(defaultDurationMin = 10), renamed.copy(durationCurveType = "linear"),
                renamed.copy(isDualAttribute = true), renamed.copy(defaultPolarity = "drain")).forEach { invalid ->
                assertThrows(IllegalArgumentException::class.java) {
                    Backup.read(encode(withPreset(invalid)).byteInputStream())
                }
            }
        }
    }

    @Test fun csvPreservesUnicodeEscapesFreeTextAndOmitsDeletedRows() {
        val output = ByteArrayOutputStream()
        Backup.writeCsv(backup.logs, output)
        val csv = output.toString("UTF-8")
        assertTrue(csv.startsWith("\uFEFF逻辑日,"))
        assertTrue(csv.contains("\"学习,\"\"写作\"\"\""))
        assertTrue(csv.contains("\"'=SUM(1,2)\n第二行\""))
        assertTrue(csv.contains(",-18.0,"))
        assertTrue(csv.endsWith("\r\n"))
        assertFalse(csv.contains(deleted.id))
    }
}

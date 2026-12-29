package com.energy.ledger.sync

import com.energy.ledger.data.*
import java.util.UUID
import kotlin.test.*

class SyncEngineTest {
    private val time = 1799568000000L
    private val fresh = newDesktopBook(time)
    private val work = fresh.activities.single { it.code == "work" }
    private val stamp = "2026-12-28T17:32:18Z"
    private var desktop = fresh
    private var serverCursor: String? = null
    private var mobileCursor: String? = null
    private fun send(packet: String): String {
        for (name in listOf("lastCounter", "counterBoot", "device_preferences", "screen_visits",
            "rest_session", "action_receipts")) assertFalse(packet.contains(name), name)
        val reply = SyncEngine.receive(desktop, serverCursor, packet)
        reply.commit?.let { desktop = it.book; serverCursor = it.cursor }
        return reply.response
    }
    private fun round(phone: Backup): SyncCommit =
        SyncEngine.exchange(phone, mobileCursor, ::send).also { mobileCursor = it.cursor }

    @Test fun phoneOwnsProfilePersonaHealthAndReceiptsEvenAfterDesktopDrift() {
        val summary = HealthSnapshot("2026-12-28", HEALTH_CONNECT, time, steps = 2000,
            stepSource = HEALTH_CONNECT, lastCounter = 888, counterBoot = 28)
        val receipt = HealthReceipt("event", time - 3000000, time, summary.date, "步行", "ignored", time)
        val phone = fresh.copy(health = listOf(summary), healthReceipts = listOf(receipt),
            companions = listOf(CompanionProfile(name = "本机")), profiles = listOf(fresh.profiles.single().copy(displayName = "手机")))
        round(phone)
        assertEquals(phone.portableBook(), desktop)
        desktop = desktop.copy(health = listOf(summary.copy(steps = 4000)), healthReceipts = emptyList(),
            companions = fresh.companions, profiles = fresh.profiles)
        val result = round(phone)
        assertEquals(phone.portableBook(), result.book)
        assertEquals(phone.portableBook(), desktop)
        round(phone.copy(health = emptyList(), healthReceipts = emptyList()))
        assertTrue(desktop.health.isEmpty() && desktop.healthReceipts.isEmpty())
    }

    @Test fun equalTimestampsPreferPhoneAcrossAllRuleFamiliesThenDesktopOnlyEditsFlowBack() {
        val packages = listOf("web:bilibili.com", "media:com.netease.cloudmusic",
            "game:chess", "win:code.exe", "com.reader", "media:win:player.exe")
        val rules = packages.map { AppEnergyRule(it, it, "work", work.id, "drain", 8.0, updatedAt = stamp) }
        val common = round(fresh.copy(rules = rules)).book
        desktop = desktop.copy(rules = rules.map { it.copy(defaultRatePerHour = 15.0) })
        val preferred = round(common.copy(rules = rules.map { it.copy(defaultRatePerHour = 17.0) })).book
        assertTrue(desktop.rules.all { it.defaultRatePerHour == 17.0 })
        desktop = desktop.copy(rules = rules.map { it.copy(defaultRatePerHour = 20.0) })
        assertTrue(round(preferred).book.rules.all { it.defaultRatePerHour == 20.0 })
    }

    @Test fun shorterPhoneIntervalWinsTieAndConflictingExternalKeysCannotDoubleCharge() {
        val initial = fresh.quickEntry(work.id, "drain", 2, 20, now = time)
        val row = initial.logs.single()
        val screen = row.copy(source = "auto_screen_time", packageName = "web:bilibili.com",
            externalRefKey = "screen:web:bilibili.com:${row.startedAt}")
        val common = round(initial.copy(logs = listOf(screen))).book
        desktop = desktop.copy(logs = listOf(screen.copy(note = "PC", updatedAt = time + 100)))
        val phone = screen.copy(note = "phone", endedAt = time - 60000L, durationMin = 19, updatedAt = time + 100)
        val accepted = round(common.copy(logs = listOf(phone))).book
        assertEquals(19, accepted.logs.single().durationMin)
        assertEquals("phone", desktop.logs.single().note)
        val repeat = round(accepted)
        assertEquals(0, repeat.sent)
        assertEquals(0, repeat.received)
        val newId = UUID.randomUUID().toString()
        val clash = accepted.logs.single().copy(id = newId, updatedAt = time + 200)
        desktop = desktop.copy(logs = desktop.logs + clash.copy(externalRefKey = null, isDeleted = true))
        val corrected = round(accepted.deleteEntry(accepted.logs.single().id, time + 300)).book
        assertTrue(corrected.logs.all { it.isDeleted })
        assertEquals(0, corrected.models.single { it.activityId == work.id && it.polarity == "drain" }.sampleCount)
    }

    @Test fun independentlyCreatedRecordsWithSameExternalKeyChoosePhone() {
        val seed = fresh.quickEntry(work.id, "drain", 2, 20, now = time)
        val row = seed.logs.single().copy(source = "auto_screen_time", packageName = "media:test",
            externalRefKey = "screen:media:test:${seed.logs.single().startedAt}")
        desktop = seed.copy(logs = listOf(row.copy(note = "PC")), events = emptyList())
        val phone = row.copy(id = UUID.randomUUID().toString(), note = "手机")
        val result = round(seed.copy(logs = listOf(phone), events = emptyList())).book
        assertEquals(phone.id, result.logs.single { !it.isDeleted }.id)
        assertEquals(1, result.logs.count { it.externalRefKey != null })
        result.validate()
    }

    @Test fun presenceRulesAndLogsRoundTripThroughStrictV7WithoutNewColumns() {
        val seed = fresh.quickEntry(work.id, "drain", 2, 20, now = time)
        val row = seed.logs.single()
        val keys = listOf("web:bilibili.com", "media:com.netease.cloudmusic", "com.reader",
            "game:chess", "win:code.exe", "media:win:player.exe")
        val book = seed.copy(
            rules = keys.map { AppEnergyRule(it, it, "work", work.id, "drain", 9.0, updatedAt = stamp) },
            logs = keys.map { key -> row.copy(id = UUID.randomUUID().toString(), source = "auto_screen_time",
                packageName = key, externalRefKey = "screen:$key:${row.startedAt}") }, events = emptyList()
        )
        val bytes = java.io.ByteArrayOutputStream().apply { book.write(this) }.toByteArray()
        assertEquals(7, book.schemaVersion)
        assertEquals(book, Backup.read(bytes.inputStream()))
        val extra = bytes.toString(Charsets.UTF_8).replaceFirst("{", """{"unrecognized":true,""")
        assertFailsWith<IllegalArgumentException> { Backup.read(extra.byteInputStream()) }
        assertFailsWith<IllegalArgumentException> { book.copy(rules = book.rules + book.rules.first()).validate() }
    }
}

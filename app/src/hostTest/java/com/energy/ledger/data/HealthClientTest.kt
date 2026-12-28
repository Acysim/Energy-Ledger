package com.energy.ledger.data

import android.app.Application
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ChangesResponse
import androidx.health.connect.client.response.ReadRecordsResponse
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Exercise the production SDK adapter. Only the Health Connect binder endpoint is substituted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HealthClientTest {
    private val day = LocalDate.of(2026, 11, 16)
    private val window = HealthWindow(day.atTime(20, 0).epoch(ZoneOffset.UTC), 240, 7, ZoneOffset.UTC)
    private val adapter get() = SystemHealth(RuntimeEnvironment.getApplication())
    private val now = Instant.ofEpochMilli(window.now)
    private val sample = HeartRateVariabilityRmssdRecord(now.minusSeconds(30), null, 45.0,
        Metadata.manualEntryWithId("sample"))
    private val steps = AggregationResult(mapOf(StepsRecord.COUNT_TOTAL.metricKey to 4321L), emptyMap(), emptySet())
    private val start = Instant.ofEpochMilli(window.boundary(day))

    private fun client(reply: (String, Any) -> Any): HealthConnectClient =
        Proxy.newProxyInstance(HealthConnectClient::class.java.classLoader,
            arrayOf(HealthConnectClient::class.java)) { _, method, args ->
            reply(method.name, args.first())
        } as HealthConnectClient

    @Test fun tokenPrecedesReadAndSleepCanBeginBeforeTheFirstCutoff() = runBlocking {
        val calls = mutableListOf<String>()
        val wake = Instant.ofEpochMilli(window.since).plusSeconds(3 * 3600L)
        val api = client { method, arg ->
            calls += method
            when (method) {
                "getChangesToken" -> "checkpoint"
                "readRecords" -> {
                    val request = arg as ReadRecordsRequest<*>
                    assertEquals(SleepSessionRecord::class, request.recordType)
                    assertEquals(Instant.ofEpochMilli(window.since - 86400000L), request.timeRangeFilter.startTime)
                    assertEquals(now, request.timeRangeFilter.endTime)
                    ReadRecordsResponse(listOf(SleepSessionRecord(wake.minusSeconds(8 * 3600L), null, wake, null,
                        Metadata.manualEntryWithId("leading-sleep"))), null)
                }
                "aggregateGroupByDuration" -> listOf(AggregationResultGroupedByDuration(steps, start, now, ZoneOffset.UTC))
                else -> throw AssertionError(method)
            }
        }
        val metrics = setOf(Metric.STEPS, Metric.SLEEP)
        val result = adapter.readFrom(api, window, metrics, null)
        assertEquals(listOf("getChangesToken", "readRecords", "aggregateGroupByDuration"), calls)
        assertEquals(metrics, result.complete)
        assertEquals("checkpoint", result.nextToken)
        assertEquals(480, result.mainNights(window)[window.first]?.minutes)
        assertEquals(4321L, result.measures[day]?.steps)
        assertEquals(1, result.measures.size)
    }

    @Test fun multiPageChangesOnlyRefreshTheAffectedColumnAndReadEveryPage() = runBlocking {
        val events = mutableListOf<String>()
        val api = client { method, arg ->
            when (method) {
                "getChanges" -> {
                    events += arg.toString()
                    if (arg == "before") ChangesResponse(listOf(UpsertionChange(sample)), "page2", true, false)
                    else ChangesResponse(emptyList(), "after", false, false)
                }
                "readRecords" -> {
                    val request = arg as ReadRecordsRequest<*>
                    assertEquals(HeartRateVariabilityRmssdRecord::class, request.recordType)
                    events += request.pageToken ?: "first"
                    if (request.pageToken == null) ReadRecordsResponse(listOf(sample), "more")
                    else ReadRecordsResponse(listOf(HeartRateVariabilityRmssdRecord(now.minusSeconds(15), null,
                        55.0, Metadata.manualEntryWithId("second"))), null)
                }
                else -> throw AssertionError(method)
            }
        }
        val result = adapter.readFrom(api, window, Metric.entries.toSet(), "before")
        assertEquals(listOf("before", "page2", "first", "more"), events)
        assertEquals(setOf(Metric.HRV), result.complete)
        assertEquals("after", result.nextToken)
        assertEquals(50.0, result.measures[day]?.hrv)
        val noChange = adapter.readFrom(api, window, Metric.entries.toSet(), "after")
        assertEquals(HealthBatch(nextToken = "after"), noChange)
    }

    @Test fun deletionOrExpiredCursorRebuildsTheWindowButPartialReadsNeverAdvanceIt() = runBlocking {
        val metrics = setOf(Metric.SLEEP, Metric.HRV)
        var fail = false
        val api = client { method, arg ->
            when (method) {
                "getChanges" -> if (arg == "expired") ChangesResponse(emptyList(), "", false, true)
                    else ChangesResponse(listOf(DeletionChange("old-id")), "after-delete", false, false)
                "getChangesToken" -> "fresh"
                "readRecords" -> {
                    val request = arg as ReadRecordsRequest<*>
                    if (fail && request.recordType == SleepSessionRecord::class) throw SecurityException("permission changed")
                    ReadRecordsResponse(emptyList<HeartRateVariabilityRmssdRecord>(), null)
                }
                else -> throw AssertionError(method)
            }
        }
        assertEquals(HealthBatch(metrics, nextToken = "fresh"), adapter.readFrom(api, window, metrics, "expired"))
        assertEquals(HealthBatch(metrics, nextToken = "after-delete"), adapter.readFrom(api, window, metrics, "old"))
        fail = true
        val partial = adapter.readFrom(api, window, metrics, null)
        assertEquals(setOf(Metric.HRV), partial.complete)
        assertNull(partial.nextToken)
        assertTrue(partial.failed)
    }

    @Test fun cyclicRecordPageDoesNotHangOrReplaceExistingSamples() = runBlocking {
        var calls = 0
        val api = client { method, _ ->
            when (method) {
                "getChangesToken" -> "checkpoint"
                "readRecords" -> {
                    calls++
                    if (calls > 3) throw AssertionError("looping page")
                    ReadRecordsResponse(listOf(sample), "repeated")
                }
                else -> throw AssertionError(method)
            }
        }
        val result = adapter.readFrom(api, window, setOf(Metric.HRV), null)
        assertEquals(2, calls)
        assertTrue(result.failed && result.complete.isEmpty() && result.measures.isEmpty())
        assertNull(result.nextToken)
    }

    @Test fun daylightSavingUsesCalendarDaysInsteadOfShiftingTheCutoff() = runBlocking {
        val zone = ZoneId.of("America/New_York")
        val through = LocalDate.of(2026, 3, 10).atTime(13, 0).epoch(zone)
        val dst = HealthWindow(through, 240, 7, zone)
        var queries = 0
        val api = client { method, _ ->
            when (method) {
                "getChangesToken" -> "start"
                "aggregate" -> { queries++; steps }
                else -> throw AssertionError(method)
            }
        }
        val result = adapter.readFrom(api, dst, setOf(Metric.STEPS), null)
        assertEquals(7, queries)
        assertEquals(dst.dates.toSet(), result.measures.keys)
        assertTrue(result.measures.values.all { it.steps == 4321L })
    }
}

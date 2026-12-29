package com.energy.ledger.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.*
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal val Metric.recordType: KClass<out Record> get() = when (this) {
    Metric.SLEEP -> SleepSessionRecord::class
    Metric.STEPS -> StepsRecord::class
    Metric.EXERCISE -> ExerciseSessionRecord::class
    Metric.HEART -> HeartRateRecord::class
    Metric.RESTING -> RestingHeartRateRecord::class
    Metric.HRV -> HeartRateVariabilityRmssdRecord::class
}
internal val Metric.permission get() = HealthPermission.getReadPermission(recordType)
internal const val BACKGROUND_READ = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

private val wearableApps = setOf(
    "com.mi.health", "com.xiaomi.wearable", "com.huawei.health", "com.huami.watch.hmwatchmanager",
    "com.zepp.z", "com.sec.android.app.shealth", "com.heytap.health", "com.vivo.health",
    "com.garmin.android.apps.connectmobile", "com.yf.smart.coros", "com.fitbit.FitbitMobile"
)

internal fun healthOrigin(type: Int?, app: String): HealthOriginTier = when (type) {
    Device.TYPE_WATCH, Device.TYPE_FITNESS_BAND, Device.TYPE_RING -> HealthOriginTier.WATCH
    Device.TYPE_PHONE -> HealthOriginTier.PHONE
    null, Device.TYPE_UNKNOWN -> if (app in wearableApps) HealthOriginTier.WEARABLE_APP else HealthOriginTier.OTHER
    else -> HealthOriginTier.OTHER
}

private val Metadata.tier get() = healthOrigin(device?.type, dataOrigin.packageName)

internal fun SleepSessionRecord.night(): HealthNight {
    fun minutes(vararg types: Int): Int? {
        if (stages.none { it.stage in types }) return null
        val millis = stages.filter { it.stage in types }.sumOf {
            Duration.between(maxOf(startTime, it.startTime), minOf(endTime, it.endTime)).toMillis().coerceAtLeast(0)
        }
        return (millis / 60000L).toInt()
    }
    return HealthNight(metadata.id, startTime.toEpochMilli(), endTime.toEpochMilli(),
        minutes(SleepSessionRecord.STAGE_TYPE_DEEP), minutes(SleepSessionRecord.STAGE_TYPE_LIGHT),
        minutes(SleepSessionRecord.STAGE_TYPE_REM), minutes(SleepSessionRecord.STAGE_TYPE_AWAKE,
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED),
        priority = metadata.tier.priority)
}

internal fun ExerciseSessionRecord.workout(): Workout {
    val label = when (exerciseType) {
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING, ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "步行"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "跑步"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "骑行"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "力量"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER, ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "游泳"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "瑜伽"
        else -> "运动"
    }
    return Workout(metadata.id, startTime.toEpochMilli(), endTime.toEpochMilli(), label)
}

internal inline fun <T> safelyRead(block: () -> T): T? = try { block() }
catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { null }
catch (_: LinkageError) { null } // Partially updated system modules on vendor ROMs.

/** No write client calls. Grant status is checked again at the start of every foreground and worker pass. */
internal class SystemHealth(context: Context) : HealthDataSource {
    private val app = context.applicationContext
    private val sensors = app.getSystemService(SensorManager::class.java)
    private fun stepGranted() = Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(
        app, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    override suspend fun access(): HealthAccess {
        val state = when (safelyRead { HealthConnectClient.getSdkStatus(app) }) {
            HealthConnectClient.SDK_AVAILABLE -> HealthService.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthService.UPDATE_REQUIRED
            else -> HealthService.UNAVAILABLE
        }
        val client = if (state == HealthService.AVAILABLE) safelyRead { HealthConnectClient.getOrCreate(app) } else null
        val permissions = safelyRead { client?.permissionController?.getGrantedPermissions() }.orEmpty()
        val background = safelyRead {
            client?.features?.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        } == true
        val grants = if (permissions.isEmpty()) emptySet() else Metric.entries.filter { it.permission in permissions }.toSet()
        return HealthAccess(state, grants,
            background, BACKGROUND_READ in permissions,
            safelyRead { sensors?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) } != null, stepGranted())
    }

    override suspend fun counter(): CounterReading? {
        val manager = sensors ?: return null
        if (!stepGranted()) return null
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        val deferred = CompletableDeferred<CounterReading>()
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1).toLong()
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                event.values.firstOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let {
                    deferred.complete(CounterReading(it.toLong(), boot))
                }
            }
        }
        return try {
            if (!manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL,
                    Handler(Looper.getMainLooper()))) null
            else withTimeoutOrNull(10_500) { deferred.await() }
        } finally { manager.unregisterListener(listener) }
    }

    override suspend fun read(window: HealthWindow, metrics: Set<Metric>, token: String?) =
        readFrom(HealthConnectClient.getOrCreate(app), window, metrics, token)

    internal suspend fun readFrom(
        client: HealthConnectClient, window: HealthWindow, metrics: Set<Metric>, token: String?
    ): HealthBatch {
        val (requested, cursor) = changes(client, metrics, token)
        if (requested.isEmpty()) return HealthBatch(nextToken = cursor)
        val completed = mutableSetOf<Metric>()
        val measures = mutableMapOf<LocalDate, Measures>()
        val from = Instant.ofEpochMilli(window.since)
        val until = Instant.ofEpochMilli(window.now)
        suspend fun <T : Record> records(type: KClass<T>, start: Instant = from, consume: (T) -> Unit) {
            val visited = hashSetOf<String>()
            var page: String? = null
            do {
                val next = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(start, until), pageToken = page))
                next.records.forEach(consume)
                next.pageToken?.let { check(visited.add(it)) }
                page = next.pageToken
            } while (page != null)
        }
        val nights = mutableListOf<HealthNight>()
        val priority = mutableMapOf<Workout, Int>()
        // Include records spanning the first logical boundary.
        val leading = from.minusSeconds(86400)
        if (Metric.SLEEP in requested) safelyRead {
            records(SleepSessionRecord::class, leading) { nights += it.night() }
            completed += Metric.SLEEP
        }
        if (Metric.EXERCISE in requested) safelyRead {
            records(ExerciseSessionRecord::class) { record ->
                val workout = record.workout()
                priority[workout] = maxOf(priority[workout] ?: Int.MIN_VALUE, record.metadata.tier.priority)
            }
            completed += Metric.EXERCISE
        }
        if (Metric.HRV in requested) safelyRead {
            val samples = WindowOrigins(window)
            records(HeartRateVariabilityRmssdRecord::class) {
                samples.point(it.time.toEpochMilli(), it.metadata.dataOrigin.packageName, it.metadata.tier,
                    it.heartRateVariabilityMillis)
            }
            for ((date, value) in samples.hrv()) measures[date] = Measures(hrv = value)
            completed += Metric.HRV
        }
        suspend fun selectOrigins(metric: Metric): Map<LocalDate, PreferredHealthOrigin> {
            if (!window.watchFirst) return emptyMap()
            val values = WindowOrigins(window)
            when (metric) {
                Metric.STEPS -> records(StepsRecord::class, leading) {
                    values.steps(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(),
                        it.metadata.dataOrigin.packageName, it.metadata.tier, it.count)
                }
                Metric.HEART -> records(HeartRateRecord::class, leading) { record ->
                    val app = record.metadata.dataOrigin.packageName
                    val tier = record.metadata.tier
                    for (sample in record.samples) values.point(sample.time.toEpochMilli(), app, tier,
                        sample.beatsPerMinute.toDouble())
                }
                Metric.RESTING -> records(RestingHeartRateRecord::class) {
                    values.point(it.time.toEpochMilli(), it.metadata.dataOrigin.packageName, it.metadata.tier,
                        it.beatsPerMinute.toDouble())
                }
                else -> error("不支持的聚合指标")
            }
            return values.preferred(steps = metric == Metric.STEPS)
        }
        val daily = mapOf<Metric, AggregateMetric<Long>>(Metric.STEPS to StepsRecord.COUNT_TOTAL,
            Metric.HEART to HeartRateRecord.BPM_AVG, Metric.RESTING to RestingHeartRateRecord.BPM_AVG)
        for ((metric, aggregate) in daily) if (metric in requested) safelyRead {
            for ((date, value) in client.dailyValues(window, aggregate, selectOrigins(metric))) {
                val m = measures[date] ?: Measures()
                measures[date] = when (metric) {
                    Metric.STEPS -> m.copy(steps = value)
                    Metric.HEART -> m.copy(heart = value.toInt())
                    else -> m.copy(resting = value.toInt())
                }
            }
            completed += metric
        }
        val partial = completed != requested
        return HealthBatch(completed, nights.takeIf { Metric.SLEEP in completed }.orEmpty(),
            priority.keys.toList().takeIf { Metric.EXERCISE in completed }.orEmpty(), measures,
            cursor.takeUnless { partial }, partial, priority.takeIf { Metric.EXERCISE in completed }.orEmpty())
    }

    private suspend fun HealthConnectClient.dailyValues(
        window: HealthWindow, metric: AggregateMetric<Long>, preferred: Map<LocalDate, PreferredHealthOrigin>
    ): Map<LocalDate, Long> {
        val boundaries = (window.dates + window.today.plusDays(1)).map { window.boundary(it) }
        if (preferred.isEmpty() && boundaries.zipWithNext().all { (a, b) -> b - a == 86_400_000L }) {
            val filter = TimeRangeFilter.between(Instant.ofEpochMilli(window.since), Instant.ofEpochMilli(window.now))
            val request = AggregateGroupByDurationRequest(setOf(metric), filter, Duration.ofDays(1))
            val groups = safelyRead { aggregateGroupByDuration(request) }
            if (groups != null) return groups.mapNotNull { group ->
                group.result[metric]?.let { window.day(group.startTime.toEpochMilli()) to it }
            }.toMap()
        }
        // Across a DST transition a fixed 24-hour bucket would move the user's cutoff.
        val totals = mutableMapOf<LocalDate, Long>()
        for ((i, day) in window.dates.withIndex()) {
            val end = minOf(window.now, boundaries[i + 1])
            if (end <= boundaries[i]) continue
            val filter = TimeRangeFilter.between(Instant.ofEpochMilli(boundaries[i]), Instant.ofEpochMilli(end))
            val choice = preferred[day]
            val origins = choice?.app?.takeIf { it.isNotBlank() }?.let { setOf(DataOrigin(it)) }.orEmpty()
            val value = aggregate(AggregateRequest(setOf(metric), filter, dataOriginFilter = origins))[metric]
            (choice?.resolve(value) ?: value)?.let { totals[day] = it }
        }
        return totals
    }

    /** Re-read changed columns only. A deletion has no type, so recompute the bounded window.
     * Acquire the initial token before reading. The caller persists it only after Room commits. */
    private suspend fun changes(client: HealthConnectClient, metrics: Set<Metric>, token: String?): Pair<Set<Metric>, String?> {
        if (token != null) {
            val delta = safelyRead {
                val dirty = mutableSetOf<Metric>()
                val visited = hashSetOf(token)
                var current: String = token
                do {
                    val response = client.getChanges(current)
                    check(!response.changesTokenExpired)
                    for (change in response.changes) {
                        val type = (change as? UpsertionChange)?.record?.let { it::class }
                        val metric = metrics.firstOrNull { it.recordType == type }
                        if (metric != null) dirty += metric else dirty += metrics
                    }
                    check(!response.hasMore || visited.add(response.nextChangesToken))
                    current = response.nextChangesToken
                } while (response.hasMore)
                dirty to current
            }
            if (delta != null) return delta
        }
        return metrics to safelyRead {
            client.getChangesToken(ChangesTokenRequest(metrics.map { it.recordType }.toSet()))
        }
    }
}

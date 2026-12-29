package com.energy.ledger.data

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keep only supplemental timestamps. Never persist package or activity names here.
 * API 26–27 lack screen events in UsageStats, so also record those broadcasts there.
 */
internal object SignalHistory : BroadcastReceiver() {
    private val history = stringSetPreferencesKey("signals")
    private val nextAlarm = longPreferencesKey("next_alarm")
    private val legacyScreen = Build.VERSION.SDK_INT < 28
    @Volatile private var sleepEnabled = false
    private var registered = false
    private var motion: TriggerEventListener? = null

    suspend fun configure(app: Context, sleep: Boolean, screen: Boolean) {
        val started = sleep && !sleepEnabled
        sleepEnabled = sleep
        val enabled = sleep || (legacyScreen && screen)
        if (registered && !enabled) {
            app.unregisterReceiver(this)
            registered = false
        }
        if (!registered && enabled) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            }
            // OEM policies may block supplemental broadcasts. QueryEvents still works.
            registered = runCatching {
                ContextCompat.registerReceiver(app, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            }.isSuccess
        }
        watchMotion(app, sleep && app.getSystemService(PowerManager::class.java)?.isInteractive == false)
        if (sleep) {
            if (started && app.getSystemService(BatteryManager::class.java)?.isCharging == true) {
                record(app, SignalKind.POWER_ON)
            }
            snapshotAlarm(app)
        } else {
            app.collectionStore.edit { data ->
                data.remove(nextAlarm)
                if (!enabled) data.remove(history)
                else data[history] = data[history].orEmpty().filterTo(mutableSetOf()) {
                    decode(it)?.kind in screenKinds
                }
            }
        }
    }

    private val screenKinds = setOf(SignalKind.ON, SignalKind.OFF, SignalKind.UNLOCK)

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val kind = when (intent.action) {
            Intent.ACTION_SCREEN_ON -> SignalKind.ON
            Intent.ACTION_SCREEN_OFF -> SignalKind.OFF
            Intent.ACTION_USER_PRESENT -> SignalKind.UNLOCK
            Intent.ACTION_POWER_CONNECTED -> SignalKind.POWER_ON
            Intent.ACTION_POWER_DISCONNECTED -> SignalKind.POWER_OFF
            AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> null
            else -> return
        }
        val pending = goAsync()
        collectionScope.launch {
            try {
                if (!UsageCollector(app).granted()) {
                    watchMotion(app, false)
                    return@launch
                }
                if (kind == SignalKind.OFF || kind == SignalKind.ON) {
                    watchMotion(app, kind == SignalKind.OFF)
                }
                if (kind == null) snapshotAlarm(app)
                else if (legacyScreen || kind == SignalKind.UNLOCK || kind !in screenKinds) record(app, kind, now)
            } finally {
                pending.finish()
            }
        }
    }

    /** Hardware one-shot sensor only. Unsupported or restricted devices need no fallback polling. */
    @Synchronized private fun watchMotion(app: Context, off: Boolean) {
        if ((!sleepEnabled || !off) && motion == null) return
        val manager = app.getSystemService(SensorManager::class.java) ?: return
        runCatching {
            val sensor = manager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
            if (!sleepEnabled || !off) {
                manager.cancelTriggerSensor(motion, sensor)
                motion = null
            } else if (motion == null) {
                val listener = object : TriggerEventListener() {
                    override fun onTrigger(event: TriggerEvent) {
                        synchronized(this@SignalHistory) { motion = null }
                        collectionScope.launch {
                            if (sleepEnabled && UsageCollector(app).granted()) record(app, SignalKind.MOTION)
                        }
                    }
                }
                if (manager.requestTriggerSensor(listener, sensor)) motion = listener
            }
        }
    }

    suspend fun snapshotAlarm(app: Context) {
        if (!sleepEnabled || !UsageCollector(app).granted()) return
        val next = runCatching {
            app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime ?: 0L
        }.getOrElse { return }
        val now = System.currentTimeMillis()
        app.collectionStore.edit { data ->
            if (data[collectSleep] != true) return@edit
            // Replacing/cancelling an alarm before its due time must not imply a wake.
            val due = data[nextAlarm] ?: 0L
            if (due in (now - HISTORY_MS)..now) {
                data[history] = append(data[history], Signal(due, SignalKind.ALARM), now)
            }
            if (next > now) data[nextAlarm] = next else data.remove(nextAlarm)
        }
    }

    private suspend fun record(app: Context, kind: SignalKind, now: Long = System.currentTimeMillis()) {
        app.collectionStore.edit { data ->
            if (data[collectSleep] == true || (data[collectScreen] == true && kind in screenKinds)) {
                data[history] = append(data[history], Signal(now, kind), now)
            }
        }
    }

    private fun append(raw: Set<String>?, signal: Signal, now: Long) =
        (raw.orEmpty().mapNotNull(::decode) + signal)
            .filter { it.at >= now - HISTORY_MS }.sortedBy { it.at }.takeLast(2048)
            .mapTo(mutableSetOf()) { "${it.at}:${it.kind.name}" }

    private fun decode(raw: String) = runCatching {
        Signal(raw.substringBefore(':').toLong(), SignalKind.valueOf(raw.substringAfter(':')))
    }.getOrNull()

    suspend fun read(app: Context, now: Long): List<Signal> =
        app.collectionStore.data.first()[history].orEmpty().mapNotNull(::decode)
            .filter { it.at in (now - HISTORY_MS)..now }
}

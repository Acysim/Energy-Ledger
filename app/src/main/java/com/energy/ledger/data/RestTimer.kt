package com.energy.ledger.data

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.*
import android.os.IBinder
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.energy.ledger.R
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.*

internal const val REST_NOTE = "回血倒计时"
private const val AUDIO_ID = 455
private const val AUDIO_CHANNEL = "ledger_noise"

internal suspend fun Ledger.startRest(app: Context, minutes: Int, sound: String): Boolean {
    require(minutes in setOf(10,20,30) && sound in setOf("off","white","pink"))
    finishRestIfDue(app)
    val session = RestSession(token = UUID.randomUUID().toString(), startedAt = System.currentTimeMillis(),
        minutes = minutes, sound = sound)
    db.withTransaction {
        require(db.journal().rest() == null) { "已有回血计时在进行" }
        db.journal().start(session)
    }
    JournalSchedule.timer(app, session)
    val started = sound == "off" || runCatching {
        app.startForegroundService(Intent(app, RestAudioService::class.java).putExtra("token", session.token)) != null
    }.getOrDefault(false)
    if (!started) db.journal().mute(session.token)
    return started
}

internal suspend fun Ledger.muteRest(app: Context, token: String) {
    if (db.journal().mute(token) != 0) app.stopService(Intent(app, RestAudioService::class.java))
}

internal suspend fun Ledger.cancelRest(app: Context, token: String) {
    if (finishRestIfDue(app)) return
    if (db.journal().stop(token) != 0) {
        app.stopService(Intent(app, RestAudioService::class.java))
        JournalSchedule.timer(app, null)
    }
}

internal suspend fun Ledger.consumeRest(now: Long): Boolean = db.withTransaction {
    val slot = db.journal().rest() ?: return@withTransaction false
    if (slot.endsAt > now) return@withTransaction false
    val nap = dao.activities().first { it.code == "nap" && !it.isArchived }
    check(db.journal().stop(slot.token) == 1)
    save(Draft(nap.id, "restore", 2, slot.minutes, slot.startedAt.localTime(), REST_NOTE, "quick_tap"))
    true
}

internal suspend fun Ledger.finishRestIfDue(app: Context): Boolean {
    if (!consumeRest(System.currentTimeMillis())) return false
    app.stopService(Intent(app, RestAudioService::class.java))
    JournalRuntime.changed()
    return true
}

class RestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val ledger = Ledger(LedgerDatabase.open(applicationContext))
        if (!ledger.finishRestIfDue(applicationContext)) {
            ledger.db.journal().rest()?.let { JournalSchedule.timer(applicationContext,it) }
        }
        Result.success()
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { Result.retry() }
}

/** Independent noise sources updated at octave rates. No files or microphone input. */
internal class Noise(val pink: Boolean, private val random: Random = Random.Default) {
    private val bands = FloatArray(10)
    private var tick = 0
    private var sum = 0f
    private fun white() = random.nextFloat() * 2f - 1f
    fun fill(samples: ShortArray, level: Float = 1f) {
        for (i in samples.indices) {
            val value = if (!pink) white() else {
                val index = Integer.numberOfTrailingZeros(++tick).coerceAtMost(bands.lastIndex)
                sum -= bands[index]
                bands[index] = white()
                sum += bands[index]
                ((sum + white()) * .30f).coerceIn(-1.5f,1.5f)
            }
            samples[i] = (value * 1900f * level.coerceIn(0f,1f)).toInt().toShort()
        }
    }
}

/** Only an explicit tap on white/pink noise starts a visible media-playback service. */
class RestAudioService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(AUDIO_CHANNEL, "回血环境音",
            NotificationManager.IMPORTANCE_LOW).apply { setSound(null,null); setShowBadge(false) })
        val open = PendingIntent.getActivity(this, AUDIO_ID, quickIntent("rest"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val token = intent?.getStringExtra("token")
        val stop = PendingIntent.getService(this, AUDIO_ID, Intent(this, RestAudioService::class.java)
            .setAction("mute").putExtra("token",token),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note = Notification.Builder(this, AUDIO_CHANNEL).setSmallIcon(R.drawable.ic_energy_notice)
            .setContentTitle("精力账本 · 回血中").setContentText("轻噪音播放中，点此查看剩余时间")
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "关闭声音", stop).build()).build()
        startForeground(AUDIO_ID, note)
        loop?.cancel()
        loop = scope.launch {
            try {
                val ledger = Ledger(LedgerDatabase.open(this@RestAudioService))
                val session = ledger.db.journal().rest() ?: return@launch
                if (session.token != token || session.sound == "off") return@launch
                try {
                    if (intent?.action != "mute") playNoise(session)
                    if (isActive) ledger.finishRestIfDue(this@RestAudioService)
                } finally {
                    // Audio focus can be revoked while the durable countdown keeps running.
                    withContext(NonCancellable) { ledger.db.journal().mute(session.token) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The independent timer remains active on audio failure. */ }
            finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }

    private suspend fun playNoise(session: RestSession) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val audio = getSystemService(AudioManager::class.java) ?: return
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) stopSelf() }.build()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        var track: AudioTrack? = null
        try {
            val rate = 16000
            val size = AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(size,4096)).build()
            val samples = ShortArray(1024)
            val noise = Noise(session.sound == "pink")
            track.play()
            while (currentCoroutineContext().isActive) {
                val now = System.currentTimeMillis()
                val remaining = session.endsAt - now
                if (remaining <= 0) break
                noise.fill(samples, minOf(remaining, now-session.startedAt)/1500f)
                if (track.write(samples,0,samples.size) < 0) break
            }
        } finally {
            track?.release()
            audio.abandonAudioFocusRequest(focus)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

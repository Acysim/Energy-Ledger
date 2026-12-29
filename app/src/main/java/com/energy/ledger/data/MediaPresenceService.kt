package com.energy.ledger.data

import android.content.ComponentName
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import com.energy.ledger.domain.PresenceKeys
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** Notification access permits observing active media sessions. No posted notification is read here. */
class MediaPresenceService : NotificationListenerService() {
    private val manager by lazy { getSystemService(MediaSessionManager::class.java) }
    private val usage by lazy { UsageCollector(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val controllers = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val playing = linkedMapOf<MediaSession.Token, String>()
    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { update(it.orEmpty()) }
    private var job: Job? = null
    private var tracking = false

    override fun onListenerConnected() {
        super.onListenerConnected()
        job?.cancel()
        job = collectionScope.launch(Dispatchers.Main.immediate) {
            PresenceStore(this@MediaPresenceService).options.collectLatest { settings ->
                stopTracking()
                if (!settings.screen || !settings.media) return@collectLatest
                val component = ComponentName(this@MediaPresenceService, MediaPresenceService::class.java)
                try {
                    tracking = true
                    manager?.addOnActiveSessionsChangedListener(listener, component, handler)
                    update(manager?.getActiveSessions(component).orEmpty())
                } catch (_: RuntimeException) { stopTracking() }
            }
        }
    }

    private fun update(sessions: List<MediaController>) {
        if (!tracking) return
        val selected = sessions.filter { it.packageName in PresenceKeys.players }.associateBy { it.sessionToken }
        for (token in controllers.keys - selected.keys) remove(token)
        for ((token, controller) in selected) {
            if (token in controllers) continue
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    if (!tracking || controllers[token]?.second !== this) return
                    this@MediaPresenceService.state(token, controller.packageName, state)
                    publish()
                }
                override fun onSessionDestroyed() {
                    if (controllers[token]?.second === this) { remove(token); publish() }
                }
            }
            runCatching {
                controller.registerCallback(callback, handler)
                controllers[token] = controller to callback
                state(token, controller.packageName, controller.playbackState)
            }.onFailure { remove(token) }
        }
        publish()
    }
    private fun state(token: MediaSession.Token, pkg: String, state: PlaybackState?) {
        if (state?.state == PlaybackState.STATE_PLAYING) playing[token] = pkg else playing.remove(token)
    }
    private fun publish() {
        PresenceJournal.player(this, if (tracking && usage.granted()) playing.values.firstOrNull() else null)
    }
    private fun remove(token: MediaSession.Token) {
        playing.remove(token)
        controllers.remove(token)?.let { (controller, callback) -> runCatching { controller.unregisterCallback(callback) } }
    }
    private fun stopTracking() {
        if (!tracking) return
        tracking = false
        runCatching { manager?.removeOnActiveSessionsChangedListener(listener) }
        controllers.keys.toList().forEach(::remove)
        PresenceJournal.player(this, null)
    }
    override fun onListenerDisconnected() {
        job?.cancel()
        stopTracking()
        super.onListenerDisconnected()
    }
    override fun onDestroy() {
        job?.cancel()
        stopTracking()
        super.onDestroy()
    }
}

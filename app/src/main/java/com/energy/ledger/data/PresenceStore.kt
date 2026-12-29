package com.energy.ledger.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.energy.ledger.domain.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class PresenceOptions(
    val web: Boolean = false, val media: Boolean = false, val exclusive: Boolean = true, val screen: Boolean = false
)

internal class PresenceStore(context: Context) {
    private val data = context.applicationContext.collectionStore
    private val web = booleanPreferencesKey("presence_sites")
    private val media = booleanPreferencesKey("presence_players")
    private val gate = booleanPreferencesKey("prefer_foreground")
    val options = data.data.map {
        PresenceOptions(it[web] == true, it[media] == true, it[gate] != false, it[collectScreen] == true)
    }.distinctUntilChanged()

    suspend fun saveWeb(value: Boolean) { data.edit { it[web] = value } }
    suspend fun saveMedia(value: Boolean) { data.edit { it[media] = value } }
    suspend fun saveExclusive(value: Boolean) { data.edit { it[gate] = value } }
}

/** Private, bounded interval cache. Never part of either the Room or LAN/JSON representation.
 * Only a validated site key and a player time span can enter the cache. A null mark means ordinary browsing. */
internal object PresenceJournal {
    private const val FILE = "local_presence"
    private const val ENTRIES = "events"
    private const val LIMIT = 3000
    private val playback = PlaybackTimeline()
    private fun prefs(app: Context) = app.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun read(app: Context, now: Long): List<String> {
        val state = prefs(app)
        val old = state.getStringSet(ENTRIES, emptySet()).orEmpty()
        val live = old.filter { it.substringBefore('|').toLongOrNull()?.let { t -> t >= now - HISTORY_MS } == true }
        if (old.size != live.size) state.edit().putStringSet(ENTRIES, live.toSet()).apply()
        return live
    }

    private fun append(app: Context, at: Long, value: String) {
        val history = read(app, at)
        val next = if (history.size < LIMIT) history else history.sorted().takeLast(LIMIT - 1)
        prefs(app).edit().putStringSet(ENTRIES, (next + "$at|$value").toSet()).apply()
    }

    @Synchronized fun page(app: Context, browser: String, siteKey: String?, at: Long, allowed: Set<String>) {
        if (browser !in PresenceKeys.browsers) return
        if (siteKey != null && (!siteKey.startsWith("web:") || siteKey.substringAfter(':') !in allowed ||
                PresenceKeys.domain(siteKey.substringAfter(':')) != siteKey.substringAfter(':'))) return
        append(app, at, "web|$browser|${siteKey.orEmpty()}")
    }

    @Synchronized fun player(app: Context, pkg: String?, at: Long = System.currentTimeMillis()) {
        val key = pkg?.takeIf { it in PresenceKeys.players }?.let { "media:$it" }
        playback.change(key, at)?.let { append(app, it.end, "media|${it.start}|${it.pkg}") }
    }

    @Synchronized fun clear(app: Context) {
        playback.change(null, System.currentTimeMillis())
        prefs(app).edit().clear().apply()
    }

    @Synchronized fun history(app: Context, window: EventWindow, options: PresenceOptions,
                              rules: List<AppEnergyRule>): PresenceHistory {
        val sites = allowedSites(rules)
        val pages = mutableListOf<BrowserMark>()
        val media = mutableListOf<Span>()
        for (line in read(app, System.currentTimeMillis())) {
            val fields = line.split('|')
            if (fields.size != 4) continue
            val at = fields[0].toLongOrNull() ?: continue
            if (at < window.from) continue
            val key = fields[3]
            when (fields[1]) {
                "web" -> if (at < window.until && fields[2] in PresenceKeys.browsers) {
                    val site = key.takeIf { it.startsWith("web:") && it.substringAfter(':') in sites }
                    pages += BrowserMark(at, fields[2], site)
                }
                "media" -> if (key.startsWith("media:") && key.substringAfter(':') in PresenceKeys.players) {
                    val start = maxOf(fields[2].toLongOrNull() ?: continue, window.from)
                    val end = minOf(at, window.until)
                    if (end > start) media += Span(key, start, end, ((end - start) / MINUTE_MS).toInt())
                }
            }
        }
        if (options.media && options.screen) media += playback.read(window.from, window.until).map { it.span }
        return PresenceHistory(pages, media, rules.filter { it.categoryTag == "game" }.map { it.packageName }.toSet(),
            options.exclusive)
    }

    fun allowedSites(rules: List<AppEnergyRule>): Set<String> = PresenceKeys.sites.keys +
        rules.mapNotNull { row ->
            if (!row.packageName.startsWith("web:")) null else PresenceKeys.domain(row.packageName.substringAfter(':'))
        }
}

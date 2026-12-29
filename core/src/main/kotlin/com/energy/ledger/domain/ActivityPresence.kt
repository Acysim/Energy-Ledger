package com.energy.ledger.domain

import java.net.IDN
import java.util.Locale

enum class PresenceKind { BACKGROUND_MEDIA, FOREGROUND_APP, FOREGROUND_WEB, GAME }
data class ActivityPresence(val kind: PresenceKind, val span: Span)
fun interface PresenceSource { fun read(from: Long, until: Long): List<ActivityPresence> }

/** Already reduced to a configured public site key, or null for a return to ordinary browsing. */
data class BrowserMark(val at: Long, val browser: String, val key: String?)
data class PresenceHistory(
    val pages: List<BrowserMark> = emptyList(),
    val media: List<Span> = emptyList(),
    val games: Set<String> = emptySet(),
    val exclusive: Boolean = true
)

data class PresencePreset(val title: String, val tag: String)

object PresenceKeys {
    val sites = mapOf(
        "bilibili.com" to PresencePreset("哔哩哔哩", "video"),
        "douyin.com" to PresencePreset("抖音", "video"),
        "xiaohongshu.com" to PresencePreset("小红书", "social"),
        "weibo.com" to PresencePreset("微博", "social"),
        "youtube.com" to PresencePreset("YouTube", "video"),
        "zhihu.com" to PresencePreset("知乎", "study"),
        "github.com" to PresencePreset("GitHub", "work"),
        "chatgpt.com" to PresencePreset("ChatGPT", "study"),
        "deepseek.com" to PresencePreset("DeepSeek", "study"),
        "notion.so" to PresencePreset("Notion", "work")
    )
    val players = mapOf(
        "com.netease.cloudmusic" to "网易云音乐", "com.tencent.qqmusic" to "QQ 音乐",
        "app.podcast.cosmos" to "小宇宙", "com.kugou.android" to "酷狗音乐",
        "cn.kuwo.player" to "酷我音乐", "com.apple.android.music" to "Apple Music",
        "com.spotify.music" to "Spotify", "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.ximalaya.ting.android" to "喜马拉雅", "com.miui.player" to "小米音乐",
        "com.android.mediacenter" to "华为音乐", "com.maxmpz.audioplayer" to "Poweramp"
    )
    val games = setOf("com.tencent.tmgp.sgame", "com.tencent.tmgp.pubgmhd", "com.tencent.jkchess",
        "com.tencent.tmgp.cf", "com.tencent.lolm", "com.tencent.tmgp.cod", "com.tencent.tmgp.speedmobile",
        "com.miHoYo.Yuanshen", "com.miHoYo.GenshinImpact", "com.miHoYo.hkrpg", "com.miHoYo.Nap",
        "com.HoYoverse.hkrpgoversea", "com.netease.party", "com.netease.dwrg", "com.netease.hyxd",
        "com.netease.mc", "com.netease.onmyoji", "com.hypergryph.arknights", "com.mojang.minecraftpe")
    val browsers = setOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.microsoft.emmx", "org.mozilla.firefox", "org.mozilla.fenix", "org.mozilla.firefox_beta",
        "mark.via", "mark.via.gp", "com.quark.browser", "com.android.browser", "com.mi.globalbrowser",
        "com.huawei.browser", "com.heytap.browser", "com.coloros.browser", "com.oppo.browser",
        "com.vivo.browser", "com.sec.android.app.sbrowser", "com.UCMobile", "com.UCMobile.intl",
        "com.uc.browser.en", "com.tencent.mtt", "com.brave.browser")

    val suggestions = sites.keys.map { "web:$it" } + players.keys.map { "media:$it" }

    fun preset(key: String): PresencePreset? = when {
        key.startsWith("web:") -> {
            val site = key.substringAfter(':')
            sites[site]?.let { it.copy(title = it.title + " · 网页") } ?: PresencePreset(site, "work")
        }
        key.startsWith("media:") -> {
            val name = key.substringAfter(':')
            PresencePreset((players[name] ?: name) + " · 播放", "audio")
        }
        else -> null
    }

    /** A custom rule accepts only a hostname, never credentials, paths, ports or arbitrary search strings. */
    fun domain(input: String): String? {
        if (input.length !in 3..254 || input.any { it.isWhitespace() || it in ":/?#@%\\" }) return null
        val ascii = runCatching { IDN.toASCII(input, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
            ?.lowercase(Locale.ROOT)?.removeSuffix(".")?.removePrefix("www.") ?: return null
        val labels = ascii.split('.')
        if (ascii.length > 253 || labels.size < 2 || labels.last().length < 2 || labels.last().all(Char::isDigit) ||
            labels.any { it.length !in 1..63 || it.startsWith('-') || it.endsWith('-') ||
                it.any { ch -> ch !in 'a'..'z' && ch !in '0'..'9' && ch != '-' } }) return null
        return ascii
    }

    /** Stop at the authority boundary. Never copy the underlying address or inspect its query or fragment. */
    fun website(address: CharSequence, allowed: Set<String> = sites.keys): String? {
        var index = when {
            address.startsWith("https://", true) -> 8
            address.startsWith("http://", true) -> 7
            else -> 0
        }
        val host = StringBuilder()
        var port = false
        var portDigits = 0
        while (index < address.length) {
            val ch = address[index++]
            when {
                ch == '/' || ch == '?' || ch == '#' -> break
                ch == ':' && !port -> port = true
                port && ch in '0'..'9' && ++portDigits <= 5 -> Unit
                port || ch.isWhitespace() || ch in "@%\\" || host.length >= 254 -> return null
                else -> host.append(ch)
            }
        }
        if (port && portDigits == 0) return null
        val value = domain(host.toString()) ?: return null
        val matched = allowed.filter { value == it || value.endsWith(".$it") }.maxByOrNull { it.length } ?: return null
        return "web:$matched"
    }

    /** For browsers whose collapsed toolbar only exposes a static site title. */
    fun siteTitle(label: CharSequence): String? {
        for ((site, preset) in sites) {
            val name = preset.title
            if (label.length == name.length && label.startsWith(name, true) ||
                label.endsWith(" - $name", true) || label.endsWith(" | $name", true))
                return "web:$site"
        }
        return null
    }
}

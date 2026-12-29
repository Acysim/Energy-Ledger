package com.energy.ledger.data

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.energy.ledger.domain.PresenceKeys
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Never inspect event.text, WebView contents, search boxes, cookies or editing controls. */
class BrowserContextService : AccessibilityService() {
    private var job: Job? = null
    private var sites = emptySet<String>()
    private var previous: Pair<String, String?>? = null
    private var lastAt = 0L
    private var lastRecorded = 0L
    private val usage by lazy { UsageCollector(this) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply { packageNames = PresenceKeys.browsers.toTypedArray() }
        job?.cancel()
        job = collectionScope.launch(Dispatchers.Main.immediate) {
            PresenceStore(this@BrowserContextService).options.collectLatest { options ->
                sites = emptySet()
                previous = null
                if (!options.web || !options.screen) return@collectLatest
                LedgerDatabase.open(applicationContext).dao().observeRules().collect {
                    sites = PresenceJournal.allowedSites(it)
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (sites.isEmpty() || event == null) return
        val browser = event.packageName?.toString()?.takeIf { it in PresenceKeys.browsers } ?: return
        val window = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!window && event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val clock = SystemClock.elapsedRealtime()
        if (!window && clock - lastAt < 400) return
        lastAt = clock
        if (!usage.granted()) return
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        try {
            if (root.packageName?.toString() != browser) return
            val site = runCatching { toolbarSite(root, browser) }.getOrNull()
            val marker = browser to site
            if (marker != previous || window || clock - lastRecorded > 30_000) {
                if (marker != previous || clock - lastRecorded >= 1000) {
                    PresenceJournal.page(this, browser, site, System.currentTimeMillis(), sites)
                    previous = marker
                    lastRecorded = clock
                }
            }
        } finally { release(root) }
    }

    private fun toolbarSite(root: AccessibilityNodeInfo, browser: String): String? {
        val ids = when (browser) {
            "org.mozilla.firefox", "org.mozilla.fenix", "org.mozilla.firefox_beta" ->
                listOf("mozac_browser_toolbar_url_view", "mozac_browser_toolbar_origin")
            "com.sec.android.app.sbrowser" -> listOf("location_bar_edit_text", "url_bar")
            "com.android.browser", "com.mi.globalbrowser" -> listOf("url", "url_bar", "address_bar")
            "com.huawei.browser", "com.heytap.browser", "com.oppo.browser", "com.vivo.browser" ->
                listOf("url_bar", "url", "address_bar", "location_bar")
            else -> listOf("url_bar", "address_bar", "location_bar", "url")
        }
        for (id in ids + listOf("toolbar_title", "page_title")) {
            val nodes = root.findAccessibilityNodeInfosByViewId("$browser:id/$id").orEmpty()
            try {
                for (node in nodes) {
                    if (node.packageName?.toString() != browser || !node.isVisibleToUser) continue
                    if (node.isFocused || node.isPassword) return null
                    // Some toolbars have a separate, static origin label next to an input control.
                    if (node.isEditable) continue
                    val label = node.text ?: continue
                    return if (id.endsWith("_title")) PresenceKeys.siteTitle(label)
                        else PresenceKeys.website(label, sites)
                }
            } finally { nodes.forEach(::release) }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun release(node: AccessibilityNodeInfo) {
        if (android.os.Build.VERSION.SDK_INT < 33) node.recycle()
    }

    override fun onInterrupt() { previous = null }
    override fun onDestroy() {
        sites = emptySet()
        job?.cancel()
        super.onDestroy()
    }
}

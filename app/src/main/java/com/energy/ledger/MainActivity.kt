package com.energy.ledger

import android.os.Bundle
import android.content.Intent
import android.content.ClipboardManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.energy.ledger.data.*
import java.time.LocalDate
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.energy.ledger.ui.*

class MainActivity : ComponentActivity() {
    private val vm by viewModels<LedgerViewModel>()

    private var checkRecipe = false

    override fun onResume() {
        super.onResume()
        checkRecipe = true
        if (hasWindowFocus()) inspectClipboard()
        vm.collector.onForeground()
        HealthRuntime.opened(applicationContext)
        if (!vm.healthPanelActive) vm.syncBody()
        vm.startLanForeground()
        JournalSchedule.check(applicationContext)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && checkRecipe) inspectClipboard()
    }

    private fun inspectClipboard() {
        checkRecipe = false
        lifecycleScope.launch {
            if (!vm.reminderStore.values.first().clipboard || !hasWindowFocus()) return@launch
            val raw = runCatching {
                val manager = getSystemService(ClipboardManager::class.java)
                if (manager?.primaryClipDescription?.label == "EnergyLedger.ELP1") null
                else manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
            }.getOrNull()
            vm.inspectRecipe(raw)
        }
    }

    override fun onPause() {
        vm.stopLanForeground()
        super.onPause()
    }

    override fun onStop() {
        vm.collector.onBackground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    private fun route(intent: Intent) {
        val page = intent.getStringExtra(OPEN_PAGE) ?: return
        val date = intent.getStringExtra(OPEN_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.takeIf { it.year in 1900..2100 }
        if (page == "health") {
            vm.openBody()
        } else if (page == "day" || page == "week") {
            vm.reviewDate.value = date
            vm.reviewSection.value = if (page == "week") 1 else 0
            vm.destination.value = 2
        } else if (page == "home") {
            vm.selected.value = null
            vm.destination.value = 0
        }
        intent.removeExtra(OPEN_PAGE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        route(intent)
        setContent { LedgerTheme { LedgerApp(vm) } }
    }
}

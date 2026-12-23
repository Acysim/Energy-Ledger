package com.energy.ledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.energy.ledger.ui.*

class MainActivity : ComponentActivity() {
    private val vm by viewModels<LedgerViewModel>()

    override fun onResume() {
        super.onResume()
        vm.collector.onForeground()
    }

    override fun onStop() {
        vm.collector.onBackground()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { LedgerTheme { LedgerApp(vm) } }
    }
}

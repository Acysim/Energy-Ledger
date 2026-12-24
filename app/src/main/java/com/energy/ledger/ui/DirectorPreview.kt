package com.energy.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.energy.ledger.data.DailyState
import com.energy.ledger.data.EnergyLog
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay

/** Isolated preview for screen recording. No ledger, model or remote requests. */
@Composable
internal fun DirectorPreview(close: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var playing by rememberSaveable { mutableStateOf(false) }
    val date = remember { LocalDate.now() }
    val scenes = remember(date) {
        var balance = 100.0
        listOf(Triple("晨间学习", 9, -24.0), Triple("午间休息", 12, 12.0),
            Triple("专注工作", 14, -31.0), Triple("散步放松", 18, 14.0)).map { (label, hour, delta) ->
            val start = date.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            EnergyLog(logicalDate = date.toString(), activityId = label, activityNameSnapshot = label,
                polarity = if (delta < 0) "drain" else "restore", feedbackTier = 2, durationMin = 60,
                startedAt = start, endedAt = start + 3600000, energyBefore = balance,
                energyAfter = balance + delta, deltaEnergy = delta).also { balance += delta }
        }
    }
    LaunchedEffect(playing, step) {
        if (playing) {
            delay(2400)
            if (step == scenes.lastIndex) playing = false else step++
        }
    }
    val rows = scenes.take(step + 1)
    val day = DailyState(date.toString(), predictedEndEnergy = rows.last().energyAfter,
        totalDrain = -rows.filter { it.deltaEnergy < 0 }.sumOf { it.deltaEnergy },
        totalRestore = rows.filter { it.deltaEnergy > 0 }.sumOf { it.deltaEnergy })
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val previewBackdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().layerBackdrop(previewBackdrop).ambientCanvas())
            CompositionLocalProvider(LocalCanvasBackdrop provides previewBackdrop) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("宣传片导演模式", Modifier.weight(1f), fontSize = 20.sp)
                        TextButton(onClick = close) { Text("退出") }
                    }
                    Text("演示画面 · ${step + 1} / ${scenes.size}    ${rows.last().activityNameSnapshot}", color = Sub)
                    Balance(day, rows.size)
                    EnergyChart(day, rows, 240)
                    Text("此处仅预览虚拟流水，个人账本不会发生变化。", color = Sub, fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ playing = false; step-- }, enabled = step > 0) { Text("上一幕") }
                        Button({ if (!playing && step == scenes.lastIndex) step = 0; playing = !playing }) {
                            Text(if (playing) "暂停" else "播放")
                        }
                        TextButton({ playing = false; step++ }, enabled = step < scenes.lastIndex) { Text("下一幕") }
                    }
                }
            }
        }
    }
}

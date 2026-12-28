package com.energy.ledger

import android.app.PendingIntent
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.energy.ledger.data.*
import com.energy.ledger.ui.*
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class QuickTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.tile_name)
            if (Build.VERSION.SDK_INT >= 29) subtitle = "记账 · 补录 · 回血"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val launch = Runnable {
            val request = PendingIntentActivityWrapper(this, 500, quickIntent("quick"),
                PendingIntent.FLAG_UPDATE_CURRENT, false)
            TileServiceCompat.startActivityAndCollapse(this, request)
        }
        if (isLocked) unlockAndRun(launch) else launch.run()
    }
}

class QuickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val page = intent.getStringExtra(OPEN_PAGE) ?: intent.action?.substringAfterLast('.')
        val initial = when (page) { "sentence" -> 1; "rest" -> 2; else -> 0 }
        val text = intent.getStringExtra(REPLY_KEY).orEmpty().take(500)
        val ledger = Ledger(LedgerDatabase.open(applicationContext))
        setContent {
            LedgerTheme {
                QuickSheet(ledger, initial, text, ::finish) { receipt ->
                    // A ROM can decline haptics or transient toasts after the commit. The write is still final.
                    runCatching { Toast.makeText(applicationContext, receipt, Toast.LENGTH_SHORT).show() }
                    setResult(RESULT_OK)
                    finish()
                }
            }
        }
    }
}

@Composable
private fun QuickSheet(ledger: Ledger, initial: Int, text: String, close: () -> Unit, done: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val token = rememberSaveable { UUID.randomUUID().toString() }
    var attempt by remember { mutableIntStateOf(0) }
    var catalog by remember(ledger) { mutableStateOf<List<Activity>>(emptyList()) }
    LaunchedEffect(ledger,attempt) {
        error = ""
        try {
            catalog = withContext(Dispatchers.IO) {
                ledger.initialize()
                ledger.dao.activities().filterNot { it.isArchived }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "未能加载本地活动，请重试。" }
    }
    fun submit(save: suspend () -> String) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            val output = try { withContext(Dispatchers.IO) { save() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                busy = false
                error = if (e is IllegalArgumentException) e.message.orEmpty() else "没有保存成功，请重试"
                return@launch
            }
            runCatching { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
            done(output)
        }
    }
    // The activity is already transparent. Use its single window for focus, the IME and state updates.
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f,spring(.85f,500f)) }
    BackHandler { if (!busy) close() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Ink.copy(.28f)).clickable(
            interactionSource=remember { MutableInteractionSource() },indication=null,enabled=!busy,
            onClickLabel="收起精力快记",onClick=close))
        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().statusBarsPadding().imePadding()
            .graphicsLayer { translationY = (1f-entrance.value).coerceAtLeast(0f)*size.height },
            shape=RoundedCornerShape(topStart=27.dp,topEnd=27.dp),color=CanvasBg,shadowElevation=12.dp) {
            Column(Modifier.fillMaxWidth().ambientCanvas().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(start=16.dp,end=16.dp,top=10.dp,bottom=10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Mascot(Modifier.size(32.dp))
                    Text("精力账本", Modifier.padding(start = 10.dp).weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    TextButton(close, enabled = !busy) { Text("收起") }
                }
                Choices(listOf("记一笔", "一句话", "回血"), tab) {
                    if (!busy && catalog.isNotEmpty()) { tab = it; error = "" }
                }
                if (catalog.isEmpty()) {
                    if (error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else OutlinedButton({ attempt++ }) { Text("重新加载活动") }
                }
                else when (tab) {
                    0 -> {
                        var selected by rememberSaveable { mutableStateOf<String?>(null) }
                        var all by rememberSaveable { mutableStateOf(false) }
                        val pins = catalog.filter { it.isPinnedQuick }.ifEmpty { catalog.take(6) }
                        val items = if (all) catalog else pins
                        items.chunked(3).forEach { group ->
                            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                group.forEach { item ->
                                    ActivityTile(item,selected == item.id,Modifier.weight(1f),enabled = !busy) {
                                        selected = if (selected == item.id) null else item.id
                                    }
                                }
                                repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        items.find { it.id == selected }?.let { item ->
                            key(item.id) {
                                var minutes by rememberSaveable { mutableIntStateOf(item.defaultDurationMin) }
                                var polarity by rememberSaveable { mutableStateOf(item.defaultPolarity) }
                                if (item.isDualAttribute) Choices(listOf("消耗", "恢复"), if (polarity == "drain") 0 else 1) {
                                    polarity = if (it == 0) "drain" else "restore"
                                }
                                DurationControls(minutes) { minutes = it }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    tiers(polarity).forEachIndexed { i, label ->
                                        Button({
                                            val draft = Draft(item.id, polarity, i + 1, minutes,
                                                LocalDateTime.now().minusMinutes(minutes.toLong()), source = "quick_tap")
                                            submit { ledger.fastPost(token) { _, _ -> FastEntry(listOf(draft), null) } }
                                        }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) {
                                            Text(label)
                                        }
                                    }
                                }
                            }
                        }
                        if (catalog.size > pins.size) TextButton({ all = !all; selected = null }) {
                            Text(if (all) "仅看常用" else "全部活动")
                        }
                    }
                    1 -> {
                        var input by rememberSaveable { mutableStateOf(text) }
                        val focus = remember { FocusRequester() }
                        fun post() = submit { ledger.reply(token, input) }
                        OutlinedTextField(input, { input = it.take(500) }, enabled = !busy,
                            label = { Text("活动与时长") }, placeholder = { Text("写代码 1h，散步 20 分钟") },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus), shape = CardShape, maxLines = 4,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (input.isNotBlank()) post() }))
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        Text("本机解析，多项用逗号分开。都没写时间时从现在按顺序倒推。", color = Sub, fontSize = 12.sp)
                        Button({ post() }, Modifier.fillMaxWidth(), enabled = input.isNotBlank() && !busy) {
                            Text("解析并入账")
                        }
                    }
                    2 -> RestControls(ledger) { done("回血计时已开始") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = NightPink, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

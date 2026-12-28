package com.energy.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.util.Locale
import kotlinx.coroutines.*

@Composable
internal fun RestControls(ledger: Ledger, initialMinutes: Int = 20, onStarted: () -> Unit = {}) {
    val app = LocalContext.current.applicationContext
    val current by remember(ledger) { ledger.db.journal().watchRest() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "操作未完成，请核对计时状态后重试。" }
            finally { busy = false }
        }
    }
    Panel(glass = true) {
        val session = current
        if (session == null) {
            var length by rememberSaveable(initialMinutes) { mutableIntStateOf((initialMinutes / 10 - 1).coerceIn(0, 2)) }
            var sound by rememberSaveable { mutableIntStateOf(0) }
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                RoundMark(Mark.Leaf,MintInk,Modifier.size(44.dp))
                Column(Modifier.weight(1f)) {
                    Text("回血倒计时",color=Ink,fontWeight=FontWeight.Bold,fontSize=17.sp)
                    Text("给忙碌按下暂停键",color=Sub,fontSize=12.sp)
                }
                Text("${(length+1)*10}:00",color=MintInk,fontWeight=FontWeight.ExtraBold,fontSize=25.sp)
            }
            Choices(listOf("10 分钟","20 分钟","30 分钟"),length) { length = it }
            Choices(listOf("安静","白噪音","粉红噪音"),sound) { sound = it }
            Text("结束后按实际开始时间自动记一笔午休。提前取消不会入账。", color = Sub, fontSize = 13.sp)
            Button({ run {
                val playing = ledger.startRest(app,(length+1)*10, listOf("off","white","pink")[sound])
                if (!playing) error = "计时已开始，系统未允许播放环境音。" else onStarted()
            } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("开始回血") }
        } else key(session.token) {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(session.token) {
                while (isActive) {
                    now = System.currentTimeMillis()
                    if (now >= session.endsAt) {
                        try { ledger.finishRestIfDue(app) } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "入账稍有延迟，正在重试。" }
                    }
                    delay(1000)
                }
            }
            val remaining = ((session.endsAt-now+999)/1000).coerceAtLeast(0)
            Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                EnergyOrb(1f-remaining/(session.minutes*60f),Modifier.size(85.dp),restoring=true)
                Column(Modifier.weight(1f)) {
                    Text("正在回血  ·  ${session.minutes} 分钟",color=MintInk,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                    Text(String.format(Locale.ROOT,"%02d:%02d", remaining/60,remaining%60),
                        fontSize = 34.sp, lineHeight=42.sp, fontWeight = FontWeight.ExtraBold)
                    Text(when (session.sound) {
                        "white" -> "白噪音"
                        "pink" -> "粉红噪音"
                        else -> "安静休息"
                    },color=Sub,fontSize=12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton({ run { ledger.cancelRest(app,session.token) } }, enabled = !busy) { Text("取消，不入账") }
                if (session.sound != "off") TextButton({
                    run { ledger.muteRest(app, session.token) }
                }, enabled = !busy) { Text("关闭声音") }
            }
        }
        if (error.isNotEmpty()) Text(error, color = Sub, fontSize = 13.sp)
    }
}

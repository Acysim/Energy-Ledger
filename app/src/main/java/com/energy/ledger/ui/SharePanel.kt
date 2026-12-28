package com.energy.ledger.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import kotlinx.coroutines.*

@Composable
internal fun SharePanel(card: ShareCard, close: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    var mask by remember(card) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val preview by loadedState<android.graphics.Bitmap?>(null, card, mask) {
        withContext(Dispatchers.Default) { CardRenderer.render(app, card, mask, 1) }
    }
    fun export(album: Boolean) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                val result = writePoster(app, card, mask, album)
                if (result != null) context.startActivity(Intent.createChooser(result, "分享精力账本"))
                else message = "已保存至相册 · Pictures/EnergyLedger"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "导出未完成，请检查剩余空间和相册权限，或改用系统分享。" }
            finally { busy = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) export(true) else message = "没有相册写入权限，仍可系统分享。"
    }
    // Use the available window in split screen, including when an IME is still dismissing.
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val previewHeight = (windowHeight - insets.calculateTopPadding() -
        insets.calculateBottomPadding() - 318.dp).coerceIn(180.dp, 435.dp)
    AlertDialog(onDismissRequest = { if (!busy) close() }, containerColor = CanvasBg,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${card.heading} · 预览", Modifier.weight(1f), fontSize = 17.sp)
                IconButton(close, enabled = !busy) { Icon(Icons.Default.Close, "关闭预览", tint = Sub) }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (card.type != "recipe") {
                    Choices(listOf("原味文案","自动打码和谐版"), if (mask) 1 else 0) {
                        if (!busy) { mask = it == 1; message = "" }
                    }
                }
                val bitmap = preview
                if (bitmap != null) {
                    Image(bitmap.asImageBitmap(), "战报预览", Modifier.fillMaxWidth().heightIn(max = previewHeight),
                        contentScale = ContentScale.Fit)
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(when {
                    card.type == "recipe" -> "分享会附上口令，部分平台只接收图片。单独保存图片时请另复制口令。"
                    mask -> "已隐藏昵称和个性化原文。日期、曲线与统计数值仍可见。"
                    else -> "原文可能含私人称呼。请确认预览后再分享。"
                }, color = Sub, fontSize = 12.sp)
                if (message.isNotEmpty()) Text(message, color = Blue, fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button({ export(false) }, enabled = !busy && preview != null) {
                Text(if (busy) "导出中…" else "系统分享")
            }
        },
        dismissButton = {
            OutlinedButton({
                if (Build.VERSION.SDK_INT <= 28 && app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else export(true)
            }, enabled = !busy && preview != null) { Text("保存相册") }
        })
}

@Composable
internal fun DailyShare(archive: DailyArchive) {
    var visible by remember(archive) { mutableStateOf(false) }
    ShareButton { visible = true }
    if (visible) SharePanel(remember(archive) { dailyCard(archive) }) { visible = false }
}

@Composable
internal fun WeekShare(vm: LedgerViewModel, metrics: Metrics, days: List<DailyState>, logs: List<EnergyLog>, body: Narrative?) {
    val person by vm.companion.collectAsStateWithLifecycle()
    val prefs by vm.reminders.collectAsStateWithLifecycle()
    var visible by remember(metrics) { mutableStateOf(false) }
    ShareButton { visible = true }
    if (visible) {
        val data by loadedState<ShareCard?>(null, metrics, person, prefs, body, days, logs) {
            withContext(Dispatchers.Default) {
                val start = LocalDate.parse(metrics.start)
                val visits = (0L..6L).flatMap { vm.dao.visibleVisits(start.plusDays(it).toString()) }
                weeklyCard(metrics, days, logs, visits, person ?: CompanionProfile(), prefs, body)
            }
        }
        data?.let { SharePanel(it) { visible = false } } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun ShareButton(open: () -> Unit) {
    Button(open,Modifier.fillMaxWidth()) {
        Symbol(Mark.Share,androidx.compose.ui.graphics.Color.White,Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text("生成分享战报")
    }
}

@Composable
internal fun RecipeShare(person: CompanionProfile, include: Boolean, close: () -> Unit) {
    val result by loadedState<Result<ShareCard>?>(null, person, include) {
        withContext(Dispatchers.Default) {
            runCatching { recipeCard(person, include) }
        }
    }
    val card = result?.getOrNull()
    if (card != null) SharePanel(card, close)
    else if (result?.isFailure == true) AlertDialog(onDismissRequest = close,
        text = { Text("配方过长或含异常字符。请缩短设定后再试。") }, confirmButton = { TextButton(close) { Text("关闭") } })
}

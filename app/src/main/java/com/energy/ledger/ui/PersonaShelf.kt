package com.energy.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RecipePreview(person: CompanionProfile, cancel: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, containerColor = CanvasBg, title = { Text("导入 ${person.name}？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("确认后切换，新旧人设都会保存在本机。若已启用 AI，人设与记忆可能随报告和气泡发送给配置的模型。",
                    color = Sub, fontSize = 13.sp)
                listOf("身份" to person.persona, "性格" to person.personality, "语气" to person.speakingStyle,
                    "称呼" to person.userCallName, "记忆" to person.memory, "触发风格" to person.warmMessageRules,
                    "离线短句" to person.customFallbackLines.joinToString("\n")).forEach { (title, value) ->
                    if (value.isNotBlank()) {
                        Text(title, color = Blue, fontSize = 12.sp)
                        Text(value, fontSize = 14.sp)
                    }
                }
            }
        }, confirmButton = { Button(accept) { Text("导入并使用") } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
internal fun PersonaShelf(vm: LedgerViewModel, saved: CompanionProfile, dirty: Boolean) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val prefs by vm.reminders.collectAsStateWithLifecycle()
    val cards by remember { vm.ledger.db.journal().watchCards() }.collectAsStateWithLifecycle(emptyList())
    var expanded by rememberSaveable { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf("") }
    var showPaste by rememberSaveable { mutableStateOf(false) }
    var removed by remember { mutableStateOf<PersonaCard?>(null) }
    Panel(glass = true, compact = true) {
        SectionTitle("人设配方", "当前 · ${saved.name.take(8)}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ sharing = true }, Modifier.weight(1f)) { Text("分享配方") }
            OutlinedButton({ showPaste = !showPaste }, Modifier.weight(1f)) { Text(if (showPaste) "收起输入" else "粘贴导入") }
        }
        if (showPaste) {
            OutlinedTextField(paste, { if (it.length <= PersonaRecipe.MAX_TEXT) paste = it },
                label = { Text("粘贴完整口令或含配方的评论") }, maxLines = 3, modifier = Modifier.fillMaxWidth())
            Row {
                TextButton({ vm.inspectRecipe(runCatching { clipboard?.primaryClip?.getItemAt(0)?.text }.getOrNull(), true) }) {
                    Text("读取剪贴板")
                }
                TextButton({ vm.inspectRecipe(paste, true) }, enabled = paste.isNotBlank()) { Text("预览配方") }
            }
        }
        SettingSwitch("回到前台时识别剪贴板配方", prefs.clipboard) { checked ->
            vm.runAction { vm.reminderStore.update { it.copy(clipboard = checked) } }
        }
        TextButton({ expanded = !expanded }) {
            Text(if (expanded) "收起人设库" else "5 套官方预设 · 我的收藏 ${cards.size}  ›")
        }
        if (dirty) Text("分享使用已保存版本。切换前请先保存下方修改。", color = NightPink, fontSize = 12.sp)
        if (expanded) {
            for ((label, person) in officialPresets) {
                val current = person == saved
                Column(Modifier.fillMaxWidth().glass(tint = if (current) Sky else Blush)
                    .clickable(enabled = !dirty && !current) { vm.usePersona(person) }.padding(12.dp)) {
                    Text("$label · ${person.name}" + if (current) "   使用中" else "  ›", fontWeight = FontWeight.Bold)
                    Text(person.persona, fontSize = 12.sp, color = Sub)
                }
            }
            cards.forEach { row ->
                val person = remember(row) { row.profile() }
                Row {
                    TextButton({ vm.usePersona(person) }, Modifier.weight(1f), enabled = !dirty && saved != person) {
                        Text(person.name.take(16) + (if (saved == person) " · 当前" else " · 切换"))
                    }
                    TextButton({ removed = row }) { Text("移除收藏", color = Sub) }
                }
            }
        }
    }
    removed?.let { item ->
        AlertDialog(onDismissRequest = { removed = null }, title = { Text("移除这份收藏？") },
            text = { Text("当前使用的人设和历史复盘不受影响。") },
            confirmButton = { TextButton({
                vm.runAction { vm.ledger.db.journal().removeCard(item.id) }
                removed = null
            }) { Text("移除") } }, dismissButton = { TextButton({ removed = null }) { Text("取消") } })
    }
    if (sharing) {
        var include by remember { mutableStateOf(false) }
        var card by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { sharing = false }, title = { Text("${saved.name}的配方") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("口令可还原名字、性格、称呼、触发规则和离线短句。照片、原始长设定及 API 配置不导出。", fontSize = 13.sp)
                    if (saved.memory.isNotBlank()) {
                        SettingSwitch("同时分享长期记忆", include) { include = it }
                        if (include) Text(saved.memory, color = NightPink, fontSize = 13.sp)
                    }
                    Text("口令可被任何人解码，请先检查各字段。图片分享时，口令会作为附带文字发送。", fontSize = 12.sp, color = Sub)
                    OutlinedButton({ card = true }, Modifier.fillMaxWidth()) { Text("生成本地分享卡片") }
                }
            }, confirmButton = { Button({
                vm.runAction {
                    val code = withContext(Dispatchers.Default) { PersonaRecipe.encode(saved, include) }
                    val clip = ClipData.newPlainText("EnergyLedger.ELP1", code)
                    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                    requireNotNull(clipboard).setPrimaryClip(clip)
                    sharing = false
                    vm.notifyUser("已复制配方码 · ${code.length} 字")
                }
            }) { Text("复制口令") } },
            dismissButton = { TextButton({ sharing = false }) { Text("关闭") } })
        if (card) RecipeShare(saved, include) { card = false }
    }
}

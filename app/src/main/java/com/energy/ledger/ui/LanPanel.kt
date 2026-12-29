package com.energy.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.PhoneSyncState
import com.energy.ledger.data.friendlyLanError
import com.energy.ledger.sync.LAN_PORT
import com.energy.ledger.sync.LanClient
import com.energy.ledger.sync.shortFingerprint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LanPanel(vm: LedgerViewModel, back: () -> Unit) {
    val link by vm.phoneSync.state.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(back) { Text("‹  返回") }
        Spacer(Modifier.weight(1f))
        Text("仅限局域网", color = BlueInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
    Panel(compact = true, glass = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundMark(Mark.Shield, if (link.address != null) MintInk else BlueInk)
            Column(Modifier.weight(1f)) {
                Text("电脑同步", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                LanHint(when {
                    !link.loaded -> "正在读取配对信息…"
                    link.invalid -> "需要重新配对"
                    link.address == null -> "与自己的 Windows 电脑加密直连"
                    else -> "已配对 · ${link.address}"
                })
            }
        }
        LanHint("双向合并账本、健康数据、提醒酱及记忆、复盘和规则。API Key、设备偏好、硬件计步计数器和私有缓存留在本机。")
        if (link.busy || !link.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
        link.error?.let { Text(it, color = CoralInk, fontSize = 14.sp) }
    }
    if (!link.loaded) return
    when {
        link.invalid -> Unit
        link.address == null -> PairComputer(vm, link.busy)
        else -> ConnectedComputer(vm, link)
    }
    if (link.address != null || link.invalid) {
        TextButton({ confirm = true }, Modifier.fillMaxWidth(), enabled = !link.busy) {
            Text(if (link.invalid) "清除配对信息" else "断开电脑配对", color = CoralInk)
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("断开电脑配对？") },
            text = { Text("将清除本机凭据和同步进度，关闭自动同步。两端已有的账本都会保留。建议同时在电脑端撤销配对。") },
            confirmButton = {
                TextButton({
                    confirm = false
                    vm.runAction { vm.phoneSync.unlink() }
                }, enabled = !link.busy) { Text("断开配对", color = CoralInk) }
            }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}

@Composable
private fun PairComputer(vm: LedgerViewModel, busy: Boolean) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var finding by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var fingerprint by remember { mutableStateOf<String?>(null) }
    var checked by remember(fingerprint) { mutableStateOf(false) }
    // Neither the code nor the identity confirmation is persisted in saved instance state.
    var code by remember(fingerprint, checked) { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { code = "" }
    fun inspectOrFind(host: String?) {
        finding = true
        fingerprint = null
        checked = false
        message = null
        scope.launch {
            try {
                if (host == null) {
                    results = withContext(Dispatchers.IO) { LanClient.discover() }.take(8)
                    if (results.isEmpty()) message = "未找到电脑。请打开电脑端配对码，或手动输入电脑显示的地址。"
                } else {
                    address = host
                    fingerprint = withContext(Dispatchers.IO) { LanClient.inspect(host) }
                    results = emptyList()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = friendlyLanError(error)
            } finally {
                finding = false
            }
        }
    }
    val editable = !busy && !finding
    Panel(glass = true) {
        SectionTitle("找到电脑", "第 1 步")
        LanHint("让两台设备接入同一可信网络，在电脑端开启同步服务并生成配对码。")
        OutlinedButton({ inspectOrFind(null) }, Modifier.fillMaxWidth(), enabled = editable) {
            Text("查找附近的电脑")
        }
        results.forEach { host ->
            TextButton({ inspectOrFind(host) }, Modifier.fillMaxWidth(), enabled = editable) {
                Text("连接 $host", color = BlueInk)
            }
        }
        AddressField(address, editable) {
            if (address != it) {
                address = it
                fingerprint = null
                checked = false
                message = null
            }
        }
        if (finding) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { LanHint(it) }
        if (fingerprint == null) {
            Button({ inspectOrFind(address.trim()) }, Modifier.fillMaxWidth(),
                enabled = editable && address.isNotBlank()) { Text("读取电脑指纹") }
        }
    }
    val pin = fingerprint ?: return
    Panel(glass = true) {
        SectionTitle("核对电脑指纹", "第 2 步")
        LanHint("请逐组比对电脑上显示的指纹。只要有一处不同，请立即停止配对。")
        Fingerprint(shortFingerprint(pin))
        Row(Modifier.fillMaxWidth().toggleable(checked, enabled = editable, role = Role.Checkbox,
            onValueChange = { checked = it }).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Checkbox(checked, onCheckedChange = null, enabled = editable)
            Text("两端指纹完全一致", fontWeight = FontWeight.Medium)
        }
        if (checked) {
            OutlinedTextField(code, { if (it.length <= 6 && it.all { c -> c in '0'..'9' }) code = it },
                Modifier.fillMaxWidth(), singleLine = true, enabled = editable,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                shape = RoundedCornerShape(16.dp), label = { Text("电脑上的 6 位配对码") })
            LanHint("配对会替换电脑先前绑定的手机。配对后，点「立即同步」或开启自动同步才会交换账本。")
            Button({
                val otp = code
                val host = address
                code = ""
                vm.runAction { vm.phoneSync.pair(host, otp, pin) }
            }, Modifier.fillMaxWidth(), enabled = code.length == 6 && editable) { Text("完成配对") }
        }
    }
}

@Composable
private fun ConnectedComputer(vm: LedgerViewModel, link: PhoneSyncState) {
    var changing by remember(link.address) { mutableStateOf(false) }
    var host by remember(link.address, changing) { mutableStateOf(link.address.orEmpty()) }
    Panel(glass = true) {
        SectionTitle("双向同步", if (link.automatic) "前台自动" else "手动")
        if (link.lastSync > 0) {
            val stamp = Instant.ofEpochMilli(link.lastSync).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            LanHint("上次成功 · $stamp")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("发往电脑" to link.sent, "收至手机" to link.received).forEachIndexed { index, entry ->
                    Surface(Modifier.weight(1f), shape = RoundedCornerShape(16.dp),
                        color = if (index == 0) Blush else Sky) {
                        Column(Modifier.padding(12.dp)) {
                            LanHint(entry.first)
                            Text("${entry.second} 条", fontSize = 19.sp, fontWeight = FontWeight.Bold,
                                color = if (index == 0) CoralInk else BlueInk)
                        }
                    }
                }
            }
        } else {
            LanHint("首次同步会合并两端账本。建议提前保存备份，后续只交换变化的数据。")
        }
        Button({ vm.runAction { vm.phoneSync.sync() } }, Modifier.fillMaxWidth(), enabled = !link.busy) {
            Text("立即同步")
        }
        HorizontalDivider(color = Border)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("前台自动同步", fontWeight = FontWeight.Bold)
                LanHint("返回前台时检查，使用中每 5 分钟检查一次。短时间内反复切换只检查一次。")
            }
            Switch(link.automatic, { enabled ->
                vm.runAction {
                    vm.phoneSync.setAutomatic(enabled)
                    if (enabled) vm.phoneSync.sync(auto = true)
                }
            }, enabled = !link.busy)
        }
    }
    Panel(glass = true, compact = true) {
        SectionTitle("已核对的电脑指纹")
        Fingerprint(link.fingerprint)
        LanHint("电脑更换网络后，可更新地址。只有原电脑的完整证书指纹通过验证才会保存。")
        if (changing) {
            AddressField(host, !link.busy) { host = it }
            Button({
                val next = host.trim()
                vm.runAction { vm.phoneSync.changeAddress(next) }
            }, Modifier.fillMaxWidth(), enabled = !link.busy && host.isNotBlank() && host.trim() != link.address) {
                Text("验证并更新地址")
            }
        }
        TextButton({ changing = !changing }, enabled = !link.busy) { Text(if (changing) "取消修改" else "更改电脑地址") }
    }
}

@Composable
private fun AddressField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 32) onChange(it) }, Modifier.fillMaxWidth(),
        enabled = enabled, singleLine = true, shape = RoundedCornerShape(16.dp),
        label = { Text("电脑地址") }, placeholder = { Text("192.168.1.5:$LAN_PORT") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
}

@Composable
private fun Fingerprint(text: String) {
    Surface(Modifier.fillMaxWidth(), color = Sky, shape = RoundedCornerShape(14.dp)) {
        Text(text, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace, fontSize = 17.sp,
            fontWeight = FontWeight.Bold, color = BlueInk)
    }
}

@Composable
private fun LanHint(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 20.sp, color = Sub)
}

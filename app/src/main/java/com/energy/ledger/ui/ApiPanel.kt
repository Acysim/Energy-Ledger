package com.energy.ledger.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import kotlinx.coroutines.CancellationException

// Deliberately not Saveable. Neither raw keys nor service replies belong in the saved state Bundle.
internal class ApiDraft(profile: ApiProfile) {
    var base by mutableStateOf(profile.baseUrl)
    var model by mutableStateOf(profile.model)
    private val keys = mutableStateMapOf<String, String>()
    val endpoint get() = runCatching { resolveChatCompletionsUrl(base) }.getOrNull()
    private val address get() = endpoint ?: base.trim()
    var key: String
        get() = keys[address].orEmpty()
        set(value) { if (value.isBlank()) keys.remove(address) else keys[address] = value }
    fun clearKeys() = keys.clear()
}

internal enum class ApiAction { MODELS, TEST, SAVE, REMOVE }

// Activity-owned, never saved to a Bundle. A tab change preserves progress and diagnostics.
internal class ApiPanelState {
    val drafts = mutableMapOf<ApiProvider, ApiDraft>()
    var selectedProvider by mutableStateOf<ApiProvider?>(null)
    var action by mutableStateOf<ApiAction?>(null)
    var models by mutableStateOf(emptyList<String>())
    var message by mutableStateOf("")
    var failed by mutableStateOf(false)
}

@Composable
fun ApiPanel(vm: LedgerViewModel, settings: Settings): Unit = with(vm.apiPanel) {
    val storageProblem by vm.settings.storageProblem.collectAsStateWithLifecycle()
    val provider = selectedProvider ?: settings.provider
    val profile = settings.profiles.getValue(provider)
    val draft = drafts.getOrPut(provider) { ApiDraft(profile) }
    val focus = LocalFocusManager.current
    var expanded by remember { mutableStateOf(false) }
    val enabled = action == null
    var confirmRemoval by remember { mutableStateOf(false) }
    val sameAddress = profile.canReuseKey(draft.base)
    val needsNewKey = profile.hasKey && !sameAddress && draft.key.isBlank()

    fun run(which: ApiAction) {
        if (action != null) return
        focus.clearFocus()
        message = ""
        failed = false
        action = which
        val api = ApiConfig(draft.base.trim(), draft.key.trim(), draft.model.trim())
        val selected = provider
        vm.runAction {
            try {
                when (which) {
                    ApiAction.MODELS -> {
                        require(!needsNewKey) { "请填写这个地址对应的 API Key" }
                        models = OpenAiCompatibleClient.models(vm.settings.preview(selected, api))
                    }
                    ApiAction.TEST, ApiAction.SAVE -> {
                        if (which == ApiAction.TEST) {
                            require(!needsNewKey) { "请填写这个地址对应的 API Key" }
                            require(sameAddress || api.key.isNotEmpty()) { "请先填写 API Key" }
                        }
                        val config = vm.settings.save(selected, api)
                        draft.base = config.baseUrl
                        draft.model = config.model
                        config.unavailableReason?.let { throw IllegalArgumentException(it) }
                        draft.clearKeys()
                        message = if (which == ApiAction.TEST) {
                            OpenAiCompatibleClient.complete(config, "", "Reply OK")
                            "连接成功，已启用 ${config.model}\n${config.endpoint()}"
                        } else if (config.key.isNotEmpty()) "已启用 ${selected.label}" else "已保存，当前使用本地规则"
                    }
                    ApiAction.REMOVE -> {
                        vm.settings.removeKey(selected)
                        draft.clearKeys()
                        message = "已移除 ${selected.label} 的密钥"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                val reason = when (e) {
                    is ApiException -> e.displayMessage
                    is IllegalArgumentException -> redact(e.message ?: "请检查填写的配置", api.key)
                    else -> e.storageDetails(when (which) {
                        ApiAction.MODELS -> "读取 API 配置"
                        ApiAction.REMOVE -> "移除密钥"
                        else -> "保存 API 配置"
                    }, api.key)
                }
                message = if (which == ApiAction.MODELS && "手动" !in reason)
                    "$reason\n仍可手动填写 Model。" else reason
            } finally {
                action = null
            }
        }
    }

    Panel {
        SectionTitle("API 设置", if (settings.hasKey) "已启用 AI" else "本地模式")
        Text("服务商预设", fontSize = 14.sp, color = Sub)
        Box {
            OutlinedButton(onClick = { focus.clearFocus(); expanded = true },
                enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = CardShape) {
                Text(provider.label, Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, "选择服务商")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                ApiProvider.entries.forEach { item ->
                    DropdownMenuItem(text = {
                        Column {
                            Text(item.label, color = if (item == provider) Pink else Ink)
                            val saved = settings.profiles.getValue(item)
                            Text(if (saved.hasKey) "密钥已保存" else saved.model, fontSize = 12.sp, color = Sub)
                        }
                    }, trailingIcon = {
                        if (settings.provider == item) Icon(Icons.Default.Check, "当前配置", tint = Green)
                    }, onClick = {
                        expanded = false
                        if (item != provider) {
                            selectedProvider = item
                            message = ""
                            models = emptyList()
                        }
                    })
                }
            }
        }
        Text("各服务商独立保存。点「测试连接」会先保存并启用当前配置，测试失败也会保留。", fontSize = 12.sp, color = Sub)
        OutlinedTextField(draft.base, { draft.base = it; message = "" }, Modifier.fillMaxWidth(),
            enabled = enabled, singleLine = true, label = { Text("Base URL") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(draft.key, { draft.key = it; message = "" }, Modifier.fillMaxWidth(),
            enabled = enabled, singleLine = true, label = { Text("API Key") },
            placeholder = { Text(if (sameAddress) "已加密保存，留空保留" else "填写此服务商的密钥") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        if (needsNewKey) Text("地址已更改，原密钥仅限已保存的地址。请填写新密钥或移除原密钥。", fontSize = 13.sp, color = Orange)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(draft.model, { draft.model = it; message = "" }, Modifier.weight(1f),
                enabled = enabled, label = { Text("Model") }, maxLines = 3)
            TextButton(onClick = { run(ApiAction.MODELS) }, enabled = enabled) {
                Text(if (action == ApiAction.MODELS) "拉取中…" else "拉取模型")
            }
        }
        Text("日常气泡与人设解析推荐非思考模型（如 DeepSeek-V3），响应快。R1 / 思考模型通常耗时 30 秒以上。",
            color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("优先关闭思考模式以加速响应", Modifier.weight(1f), color = Ink, fontSize = 14.sp)
            Switch(checked = settings.preferNoThinking, enabled = enabled, onCheckedChange = { checked ->
                vm.runAction {
                    try {
                        vm.settings.setPreferNoThinking(checked)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                        message = e.storageDetails("保存思考模式偏好", draft.key)
                    }
                }
            })
        }
        if (provider != ApiProvider.CUSTOM) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                provider.models.forEach { id ->
                    val selected = draft.model == id
                    Text(id, Modifier.background(if (selected) Sky else CanvasBg, CardShape)
                        .clickable(enabled = enabled) { draft.model = id; message = ""; focus.clearFocus() }
                        .padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 13.sp,
                        color = if (selected) androidx.compose.ui.graphics.Color(0xFF247291) else Sub)
                }
            }
        }
        storageProblem?.takeIf { it != message }?.let { AiErrorCard(it) }
        if (message.isNotEmpty()) {
            if (failed) AiErrorCard(message) else SelectionContainer {
                Text(message, Modifier.fillMaxWidth().background(Mint, CardShape)
                    .padding(12.dp), color = Ink, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { run(ApiAction.TEST) }, modifier = Modifier.weight(1f), enabled = enabled) {
                Text(if (action == ApiAction.TEST) "测试中…" else "测试连接")
            }
            Button(onClick = { run(ApiAction.SAVE) }, modifier = Modifier.weight(1f), enabled = enabled) {
                Text("保存并启用")
            }
        }
        if (profile.hasKey) TextButton(onClick = { confirmRemoval = true }, enabled = enabled) {
            Text("移除此服务商的密钥", color = Orange)
        }
    }
    Panel(compact = true) {
        SectionTitle("请求地址")
        val target = draft.endpoint
        if (target == null) Text("请填写有效的 HTTPS 地址。", color = Orange, fontSize = 13.sp)
        else SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("POST  $target", fontSize = 12.sp, color = Sub)
                Text("GET  ${resolveModelsUrl(draft.base)}", fontSize = 12.sp, color = Sub)
            }
        }
        Text("测试只发送简短问候，可能产生少量费用。补录发送文字与活动库，复盘发送统计汇总，一键解析发送设定文本。日报点评和气泡会发送人设原文、编辑后的角色资料和记忆。气泡还会发送精力区间和主要活动。单笔记账本身离线完成。", fontSize = 12.sp, color = Sub)
    }
    if (models.isNotEmpty()) ModelPicker(models, { models = emptyList() }) {
        draft.model = it
        models = emptyList()
        message = ""
    }
    if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
        title = { Text("移除密钥？") }, text = { Text("仅删除「${provider.label}」的本地密钥，保留地址和模型。") },
        confirmButton = { TextButton(onClick = { confirmRemoval = false; run(ApiAction.REMOVE) }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("取消") } })
}

@Composable
private fun ModelPicker(models: List<String>, dismiss: () -> Unit, select: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) { models.filter { it.contains(query.trim(), ignoreCase = true) } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("选择模型 · ${models.size}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("搜索模型") })
                if (filtered.isEmpty()) Text("未找到匹配的模型，可返回手动输入。", color = Sub)
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(filtered, key = { it }) { id ->
                        Text(id, Modifier.fillMaxWidth().clickable { select(id) }
                            .padding(vertical = 13.dp), fontSize = 14.sp)
                        HorizontalDivider(color = Border)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text("返回手动输入") } })
}

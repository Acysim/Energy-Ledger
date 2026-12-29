package com.energy.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.CompanionProfile
import com.energy.ledger.data.PersonaParser
import com.energy.ledger.data.TaskState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val profileDraft = Saver<CompanionProfile, String>(
    save = { Json.encodeToString(it) },
    restore = { Json.decodeFromString<CompanionProfile>(it) }
)

@Composable
fun CompanionPanel(vm: LedgerViewModel, onBack: () -> Unit) {
    val profile by vm.companion.collectAsStateWithLifecycle()
    val saved = profile ?: run {
        CircularProgressIndicator()
        return
    }
    val settings by vm.prefs.collectAsStateWithLifecycle()
    val task = vm.tasks.persona
    val state by task.state.collectAsStateWithLifecycle()
    val progress = (state as? TaskState.Running)?.progressText
    val focus = LocalFocusManager.current
    var draft by rememberSaveable(saved, stateSaver = profileDraft) { mutableStateOf(saved) }
    val description = draft.rawPromptBackup
    var status by rememberSaveable { mutableStateOf("") }
    // Error excerpts can contain private text. Keep them out of saved instance state.
    var failure by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf(false) }

    // Consume a completed parse once. Tab changes retain the user's subsequent edits.
    LaunchedEffect(state) {
        val completed = state as? TaskState.Success ?: return@LaunchedEffect
        if (task.state.value !== completed) return@LaunchedEffect
        val result = completed.value
        draft = result.profile
        failure = result.details
        showDetails = false
        status = if (failure == null) "已回填下方字段，核对后请保存。"
            else "已按原文在本地分段整理，请微调后保存。"
        task.reset()
    }
    val enabled = progress == null
    // Keep existing handwritten cards editable if they predate the structured field limits.
    val fieldLimit = PersonaParser.FIELD_LIMIT
    val ruleLimit = maxOf(PersonaParser.RULE_LIMIT, saved.warmMessageRules.length)
    val lineLimit = maxOf(PersonaParser.LINE_LIMIT, saved.customFallbackLines.size)
    val tooManyLines = draft.customFallbackLines.count(String::isNotBlank) > lineLimit
    val valid = remember(draft, saved) {
        !tooManyLines && draft.persona.length <= maxOf(fieldLimit, saved.persona.length) &&
            draft.personality.length <= maxOf(fieldLimit, saved.personality.length) &&
            draft.speakingStyle.length <= maxOf(fieldLimit, saved.speakingStyle.length) &&
            draft.memory.length <= maxOf(fieldLimit, saved.memory.length) &&
            draft.warmMessageRules.length <= ruleLimit && runCatching { draft.validate() }.isSuccess
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text("${saved.name}人设与记忆", Modifier.weight(1f), fontSize = 21.sp,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    PersonaShelf(vm, saved, draft != saved)
    Panel {
        SectionTitle("一键解析设定", if (settings.hasKey) "使用当前模型" else "本地解析")
        PersonaField(description, "粘贴人设或记忆描述", "例如，你叫小星，性格开朗。叫我阿月，记得我最近在准备考试。",
            enabled, minLines = 4, limit = Int.MAX_VALUE) {
            draft = draft.copy(rawPromptBackup = it)
            status = ""
            failure = null
            if (state is TaskState.Error) task.reset()
        }
        Text(if (settings.hasKey) "解析会将描述发送给${settings.provider.label}。未能解析时自动尝试本地规则。"
            else "可直接用自然语言描述，或分行填写名字、性格、记忆等。", color = Sub, fontSize = 13.sp)
        Button(onClick = {
            focus.clearFocus()
            status = ""
            failure = null
            vm.parseCompanion(description, draft)
        }, enabled = enabled && description.isNotBlank(),
            modifier = Modifier.fillMaxWidth()) { Text(progress ?: "一键解析") }
        if (status.isNotEmpty()) Text(status, color = Sub, fontSize = 13.sp)
        (state as? TaskState.Error)?.details?.let { AiErrorCard(it) }
        failure?.let {
            TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "收起详情" else "查看解析详情") }
            if (showDetails) AiErrorCard(it)
        }
    }
    Panel {
        SectionTitle("头像与称呼")
        CompanionAvatarEditor(vm)
        Text("头像保存到本机，更新前的自动备份包含头像。", color = Sub, fontSize = 12.sp)
        PersonaField(draft.name, "名字", "提醒酱", enabled, minLines = 1, limit = 40, required = true) {
            draft = draft.copy(name = it)
        }
        PersonaField(draft.userCallName, "对我的称呼", "留空即可自然称呼", enabled, minLines = 1) {
            draft = draft.copy(userCallName = it)
        }
    }
    Panel {
        SectionTitle("人设与记忆")
        PersonaField(draft.persona, "核心身份", "希望它和你是什么关系？", enabled,
            limit = maxOf(fieldLimit, saved.persona.length)) {
            draft = draft.copy(persona = it)
        }
        PersonaField(draft.personality, "性格特点", "例如，活泼、细心、尊重边界", enabled,
            limit = maxOf(fieldLimit, saved.personality.length)) {
            draft = draft.copy(personality = it)
        }
        PersonaField(draft.speakingStyle, "语气、口癖与禁区", "例如，温柔克制，不说教", enabled,
            limit = maxOf(fieldLimit, saved.speakingStyle.length)) {
            draft = draft.copy(speakingStyle = it)
        }
        PersonaField(draft.memory, "长期记忆", "习惯、近期目标、偏好和不喜欢的事", enabled, minLines = 3,
            limit = maxOf(fieldLimit, saved.memory.length)) {
            draft = draft.copy(memory = it)
        }
    }
    Panel {
        SectionTitle("暖心话")
        PersonaField(draft.warmMessageRules, "提醒场景与说话方式", "久坐时邀请我伸展，刚忙完时别催我继续。", enabled,
            limit = ruleLimit) {
            draft = draft.copy(warmMessageRules = it)
        }
        PersonaField(draft.customFallbackLines.joinToString("\n"), "离线轮播 · 每行一句", "慢慢来，休息也是今天的计划。", enabled, minLines = 3) {
            draft = draft.copy(customFallbackLines = it.split('\n'))
        }
        Text("离线轮播最多 $lineLimit 条。", color = if (tooManyLines) Orange else Sub, fontSize = 12.sp)
        Text("保存时会保留顶部原文，可清空后保存。启用 AI 后，日报点评和气泡会将原文、人设和记忆发送给当前服务商。气泡还会发送精力区间和主要活动。请避免填写敏感信息。",
            color = Sub, fontSize = 13.sp, lineHeight = 19.sp)
        Button(enabled = enabled && valid, modifier = Modifier.fillMaxWidth(), onClick = {
            focus.clearFocus()
            draft = draft.copy(name = draft.name.trim(),
                customFallbackLines = draft.customFallbackLines.map { it.trim() }.filter { it.isNotBlank() })
            vm.saveCompanion(draft)
            status = ""
            failure = null
        }) { Text("保存人设与记忆") }
    }
}

@Composable
private fun PersonaField(
    text: String, label: String, hint: String, enabled: Boolean, minLines: Int = 2,
    limit: Int = 8000, required: Boolean = false, change: (String) -> Unit
) {
    val error = when {
        required && text.isBlank() -> "请填写$label"
        text.length > limit -> "最多 $limit 字，当前 ${text.length} 字"
        else -> null
    }
    OutlinedTextField(text, change, Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(label) }, placeholder = { Text(hint) }, shape = CardShape,
        singleLine = minLines == 1, minLines = minLines, maxLines = if (minLines == 1) 1 else 8,
        isError = error != null,
        supportingText = if (error == null) null else ({ Text(error) }))
}

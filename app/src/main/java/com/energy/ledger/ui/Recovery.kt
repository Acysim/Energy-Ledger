package com.energy.ledger.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.BuildConfig
import com.energy.ledger.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class Recovery(private val app: Application, private val vm: LedgerViewModel) {
    private val state = app.getSharedPreferences("recovery", Context.MODE_PRIVATE)
    private val updates = app.getSharedPreferences("cloud_updates", Context.MODE_PRIVATE)
    private val store = UpdateBackupStore(app)
    private val lock = Mutex()
    val ready = MutableStateFlow(false)
    val prompt = MutableStateFlow<RestoreOffer?>(null)
    val silent = MutableStateFlow(state.getBoolean("silent", false))
    val working = MutableStateFlow(false)

    fun changeSilent(value: Boolean) {
        state.edit().putBoolean("silent", value).remove("skip_scan").apply()
        silent.value = value
    }

    suspend fun snapshot(): Backup = withContext(Dispatchers.IO) {
        val image = CompanionAvatar.exportJpeg(app)
        val prefs = vm.settings.values.first()
        val sources = updates.getString("sources", "").orEmpty()
        val options = BackupPreferences(prefs.bubble, prefs.preferNoThinking, vm.collector.prefs.first(),
            if (image != null) BackupPreferences.AVATAR else null, image,
            app.getSharedPreferences("companion_avatar", Context.MODE_PRIVATE).getBoolean("use_vector", false),
            sources.lines().map { it.trim() }.filter(BackupPreferences::portableSource),
            sources.isBlank() || updates.getBoolean("auto_check", false), silent.value,
            vm.reminderStore.values.first())
        options.validate()
        Backup.capture(vm.ledger.db).copy(preferences = options)
    }

    suspend fun backup(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            state.edit().remove("path").commit()
            val data = snapshot()
            val path = store.save(data)
            check(state.edit().putString("path", path).remove("skip_scan").commit())
            path
        }
    }

    suspend fun clearLedger() = withContext(Dispatchers.IO) {
        lock.withLock {
            // An intentional reset must not be undone by silent disaster recovery.
            state.edit().putBoolean("skip_scan", true).commit()
            vm.healthStore.update { HealthPrefs() }
            vm.healthStore.viewed(0)
            vm.phoneSync.replaceLedger { vm.ledger.clear() }
            JournalRuntime.dataReplaced(app)
            dismiss()
        }
    }

    suspend fun startup() = withContext(Dispatchers.IO) {
        try {
            val current = BuildConfig.VERSION_CODE
            val previous = state.getInt("version", current)
            val empty = !vm.dao.hasLedgerEntries()
            if (previous < current) {
                val path = state.getString("path", null)
                val kept = if (empty) "当前账本无流水" else "原有数据已完整保留"
                val where = path?.let { "，更新前备份已存至 " + it.substringBeforeLast('/') }.orEmpty()
                vm.notifyUser("已更新至 v${BuildConfig.VERSION_NAME}，$kept$where")
            }
            val editor = state.edit().putInt("version", current)
            if (previous < current) editor.remove("path")
            editor.apply()
            if (!empty || state.getBoolean("skip_scan", false)) return@withContext
            val found = store.newest() ?: return@withContext
            // The scan may take time. Recheck before offering to restore over an empty ledger.
            if (vm.dao.hasLedgerEntries()) return@withContext
            if (silent.value) restore(found.contents, true) else prompt.value = found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            vm.notifyUser("未能自动读取备份，可在「关于与云更新」手动选择 JSON")
        } finally {
            ready.value = prompt.value == null
        }
    }

    fun dismiss() {
        prompt.value = null
        ready.value = true
    }

    fun choose(uri: Uri) {
        if (working.value) return
        vm.runAction {
            working.value = true
            try {
                val data = withContext(Dispatchers.IO) {
                    requireNotNull(app.contentResolver.openInputStream(uri)) { "无法打开备份" }.use(Backup::read)
                }
                require(!vm.dao.hasLedgerEntries()) { "账本已有流水，请到「数据备份」核对后手动导入" }
                prompt.value = RestoreOffer(BackupCandidate("手选备份", 0, uri), data)
            } finally { working.value = false }
        }
    }

    suspend fun restore(backup: Backup, onlyEmpty: Boolean): String = withContext(Dispatchers.IO) {
        lock.withLock {
            working.value = true
            try {
                val options = backup.preferences
                val jpg = options?.avatarJpeg?.let(CompanionAvatar::checkJpeg)
                vm.phoneSync.replaceLedger { backup.restoreAndReplay(vm.ledger, onlyEmpty) }
                vm.selected.value = null
                state.edit().putBoolean("skip_scan", true).apply()
                var message = "已恢复账本并重算精力"
                if (options != null) {
                    try {
                        CompanionAvatar.importJpeg(app, jpg, options.useVector)
                        vm.settings.showBubble(options.bubble)
                        vm.settings.setPreferNoThinking(options.preferNoThinking)
                        vm.collector.save(options.collection)
                        options.reminders?.let { saved -> vm.reminderStore.update { saved } }
                        // Do not silently opt in to fetching remote addresses from an imported file.
                        val urls = options.updateSources.joinToString("\n")
                        val trusted = urls.isBlank() || (urls == updates.getString("sources", "") &&
                            updates.getBoolean("auto_check", false) && options.autoCheck)
                        updates.edit().putString("sources", urls)
                            .putBoolean("auto_check", trusted).apply()
                        if (!trusted) message += "，暂用内置更新源。请在「关于与云更新」核对自定义地址后点「信任并保存」"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message += "，部分本机偏好或头像恢复失败，请检查设置"
                    }
                }
                JournalRuntime.dataReplaced(app)
                if (onlyEmpty) {
                    dismiss()
                    vm.notifyUser(message)
                }
                message
            } finally { working.value = false }
        }
    }
}

@Composable
internal fun RecoveryDialogs(vm: LedgerViewModel) {
    val recovery = vm.recovery
    val offer by recovery.prompt.collectAsStateWithLifecycle()
    val busy by recovery.working.collectAsStateWithLifecycle()
    offer?.let { found ->
        AlertDialog(onDismissRequest = { if (!busy) recovery.dismiss() },
            title = { Text("检测到更新前自动备份") },
            text = { Text("${found.file.name}\n包含 ${found.contents.logs.count { !it.isDeleted }} 条有效流水。恢复将替换当前空账本、活动设置与人设，并重新计算精力。") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                vm.runAction { recovery.restore(found.contents, true) }
            }) { Text(if (busy) "正在恢复…" else "一键自动恢复") } },
            dismissButton = { TextButton(enabled = !busy, onClick = recovery::dismiss) { Text("暂不恢复") } })
    }
}

@Composable
internal fun RecoverySettings(vm: LedgerViewModel) {
    val recovery = vm.recovery
    val silent by recovery.silent.collectAsStateWithLifecycle()
    val working by recovery.working.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) recovery.choose(it)
    }
    Panel {
        SectionTitle("更新前备份")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("空库静默自动恢复", Modifier.weight(1f))
            Switch(checked = silent, onCheckedChange = recovery::changeSilent)
        }
        Text("仅在没有流水时恢复最近的有效备份，会替换空账本的设置。重装或换机后若系统限制访问，可手动选择 latest_auto_backup.json。", color = Sub, fontSize = 13.sp)
        Text("备份含账本、人设原文、记忆、头像和偏好，请妥善保管。API 密钥需重新填写。", color = Sub, fontSize = 13.sp)
        OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
            enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("选择备份文件恢复") }
    }
}

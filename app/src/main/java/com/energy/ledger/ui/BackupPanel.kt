package com.energy.ledger.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.Backup
import com.energy.ledger.data.capture
import com.energy.ledger.data.restore
import com.energy.ledger.data.restoreAndReplay
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun BackupPanel(vm: LedgerViewModel) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    var restoring by remember { mutableStateOf<Backup?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun transfer(action: suspend () -> String) {
        if (busy) return
        busy = true
        vm.runAction {
            try {
                vm.notifyUser(action())
            } finally {
                busy = false
            }
        }
    }

    fun export(uri: Uri?, csv: Boolean) {
        if (uri == null) return
        transfer {
            withContext(Dispatchers.IO) {
                requireNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }.use { output ->
                    if (csv) Backup.writeCsv(vm.dao.logs(), output)
                    else vm.recovery.snapshot().write(output)
                }
            }
            if (csv) "已导出有效流水" else "已导出完整账本"
        }
    }

    val jsonExport = rememberLauncherForActivityResult(CreateDocument("application/json")) { export(it, false) }
    val csvExport = rememberLauncherForActivityResult(CreateDocument("text/csv")) { export(it, true) }
    val jsonImport = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) transfer {
            restoring = withContext(Dispatchers.IO) {
                requireNotNull(resolver.openInputStream(uri)) { "无法读取所选文件" }.use { Backup.read(it) }
            }
            "备份校验通过"
        }
    }

    Panel {
        SectionTitle("数据备份", if (busy) "处理中…" else "v7 · 兼容 v2–v6")
        Text("JSON 包含活动与规则、流水、模型、复盘、人设与记忆、头像、日常偏好、健康快照和入账回执，请妥善保管。不会导出 API Key、系统授权或计步器原始读数。CSV 只包含有效流水。", color = Sub, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { jsonExport.launch("精力账本-" + LocalDate.now() + ".json") },
                modifier = Modifier.weight(1f), enabled = !busy
            ) { Text("导出 JSON") }
            OutlinedButton(
                onClick = { csvExport.launch("精力流水-" + LocalDate.now() + ".csv") },
                modifier = Modifier.weight(1f), enabled = !busy
            ) { Text("导出 CSV") }
        }
        OutlinedButton(
            onClick = { jsonImport.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            modifier = Modifier.fillMaxWidth(), enabled = !busy
        ) { Text("从 JSON 恢复") }
    }
    restoring?.let { backup ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("用备份替换当前账本？") },
            text = {
                val count = backup.logs.count { !it.isDeleted }
                Text("备份中有 " + count + " 条有效流水、" + backup.reports.size +
                    " 份报告。恢复会断开电脑配对并覆盖当前全部账本记录，请先保存需要保留的数据。")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    restoring = null
                    transfer {
                        vm.recovery.restore(backup, onlyEmpty = false)
                    }
                }) { Text("确认恢复", color = Orange) }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("取消") } }
        )
    }
}

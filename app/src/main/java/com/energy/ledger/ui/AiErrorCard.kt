package com.energy.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AiErrorCard(details: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().background(Blush, CardShape).padding(12.dp)) {
        SelectionContainer {
            Text(details, color = Ink, fontSize = 13.sp, lineHeight = 19.sp)
        }
        TextButton(onClick = {
            val copied = runCatching {
                val clip = ClipData.newPlainText("错误详情", details)
                // A short model excerpt can still contain personal information.
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            }.isSuccess
            Toast.makeText(context, if (copied) "已复制错误详情" else "请长按文字手动复制", Toast.LENGTH_SHORT).show()
        }, modifier = Modifier.align(Alignment.End)) {
            Text("复制错误详情")
        }
    }
}

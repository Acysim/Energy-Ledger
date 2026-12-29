package com.energy.ledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.ui.*

/** Both generations of the Health Connect permission UI resolve to this offline explanation. */
class HealthRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LedgerTheme {
                Column(Modifier.fillMaxSize().ambientCanvas().safeDrawingPadding()
                    .verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("精力账本 · 健康数据隐私说明", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Panel(glass = true) {
                        SectionTitle("由你决定读取什么")
                        Text("不用去小米运动健康里找开关。点「我的 → 系统健康数据 → 一键打开健康连接管理」，在系统「应用权限」里允许手表应用写入、精力账本读取相同项目。返回后自动同步已授权且已写入的数据。")
                        Text("睡眠和分期用于计算主睡眠与精力上限。步数、心率、静息心率和 HRV 用于本机趋势比较。运动记录可仅参考、待确认或自动入账。不会修改系统健康数据。")
                        Text("只有设备支持、你开启后台读取并授权后，才可在后台同步健康连接。手机计步另行开启，仅记录计数变化。跳过后仍可手动记账。")
                    }
                    Panel(glass = true) {
                        SectionTitle("保存在本机")
                        Text("账本保留每日汇总、运动时段和去重回执，不保存心率原始采样或运动路线。没有广告或自建服务器。身体趋势仅供日常回顾。")
                        Text("如你主动配置在线模型，已入账的睡眠时长、运动和精力指标可随原有复盘等功能发送至所选服务。步数、心率、HRV 和睡眠分期不加入模型请求。")
                        Text("JSON 备份和你主动配对的局域网账本同步均包含健康快照和回执，不含硬件计步器原始计数。请妥善保管备份，分享图片前核对内容。")
                    }
                    Panel {
                        SectionTitle("随时停用")
                        Text("在「我的 → 系统健康数据」关闭读取，或在健康连接中撤销授权。停用后本机历史仍保留。可单独删除已入账的流水，或在「我的 → 数据备份」清空本机账本。已导出的文件需另行删除。")
                    }
                    Button({ finish() }, Modifier.fillMaxWidth()) { Text("我知道了") }
                }
            }
        }
    }
}

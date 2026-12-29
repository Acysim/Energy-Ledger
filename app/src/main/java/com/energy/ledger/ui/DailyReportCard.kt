package com.energy.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.DailyReport
import com.energy.ledger.data.cleanReportText

@Composable
private fun Paragraph(text: String) {
    Text(cleanReportText(text), color = Ink, fontSize = 14.sp, lineHeight = 23.sp)
}

@Composable
private fun Comment(name: String, text: String) {
    Column(Modifier.fillMaxWidth().background(Sky, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${cleanReportText(name)}点评", color = Color(0xFF116B91), fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold)
        Paragraph(text)
    }
}

@Composable
private fun ReportHeading(title: String) {
    HorizontalDivider(Modifier.padding(vertical = 5.dp), color = Border)
    Text(cleanReportText(title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
}

@Composable
internal fun DailyReportCard(body: DailyReport, name: String) {
    HorizontalDivider(color = Border)
    Text("今日评价", fontSize = 13.sp, color = Sub)
    Text(cleanReportText(body.headline), fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
    Paragraph(body.overview)
    Comment(name, body.comment)

    ReportHeading(body.spending.title)
    if (body.spending.items.isNotEmpty()) {
        Text("今日消耗构成", fontSize = 12.sp, color = Sub)
        body.spending.items.forEach { item ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(cleanReportText(item.name), Modifier.weight(1f), fontSize = 14.sp)
                    Text("${number(item.percent)}%  ·  约 ${number(item.points)} 点", fontSize = 13.sp, color = Sub)
                }
                Box(Modifier.fillMaxWidth().height(6.dp).background(Blush, RoundedCornerShape(8.dp))) {
                    Box(Modifier.fillMaxWidth((item.percent / 100).coerceIn(0.0, 1.0).toFloat())
                        .fillMaxHeight().background(Pink, RoundedCornerShape(8.dp)))
                }
            }
        }
    }
    Paragraph(body.spending.analysis)
    Comment(name, body.spending.comment)

    ReportHeading(body.diagnosis.title)
    Paragraph(body.diagnosis.analysis)
    Comment(name, body.diagnosis.comment)

    ReportHeading(body.tomorrow.title)
    body.tomorrow.actions.forEach { action ->
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(cleanReportText(action.topic), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Paragraph(action.detail)
        }
    }
    Comment(name, body.tomorrow.closing)

    ReportHeading(body.credibility.title)
    Paragraph(body.credibility.analysis)
    Comment(name, body.credibility.comment)
    Column(Modifier.fillMaxWidth().background(Mint, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("明日观察重点", color = Color(0xFF087054), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Paragraph(body.watchpoint)
    }
}

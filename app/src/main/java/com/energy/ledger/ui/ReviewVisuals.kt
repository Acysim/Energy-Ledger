package com.energy.ledger.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.EnergySnapshot
import com.energy.ledger.data.drainText

@Composable
internal fun RouteChip(title: String, mark: Mark, accent: Color, modifier: Modifier = Modifier, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(modifier.pressDepth(source).glass(RoundedCornerShape(17.dp))
        .clickable(interactionSource=source,indication=null,role=Role.Button,onClick=open)
        .heightIn(min=54.dp).padding(horizontal=9.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        RoundMark(mark,accent,Modifier.size(32.dp))
        Text(title,Modifier.weight(1f),color=Ink,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Bold)
        Symbol(Mark.Arrow,accent,Modifier.size(13.dp))
    }
}

@Composable
internal fun MiniCurve(data: EnergySnapshot, modifier: Modifier = Modifier) {
    if (data.count == 0 || data.curve.isEmpty()) return
    Canvas(modifier.semantics { contentDescription = "精力曲线，最低 ${number(data.low)}，结余 ${number(data.end)}" }) {
        val line = Path()
        val range = data.curve.last().minute.coerceAtLeast(1)
        val gutter = 4.dp.toPx()
        val width = (size.width-2*gutter).coerceAtLeast(1f)
        val height = (size.height-2*gutter).coerceAtLeast(1f)
        var last = Offset.Zero
        data.curve.forEachIndexed { i, point ->
            val x = gutter+width*point.minute/range
            val y = gutter+height*(1-point.energy.toFloat()/data.max.toFloat()).coerceIn(0f,1f)
            if (i == 0) line.moveTo(x,y) else line.lineTo(x,y)
            last = Offset(x,y)
        }
        val wash = Path().apply {
            addPath(line)
            lineTo(last.x,size.height)
            lineTo(gutter,size.height)
            close()
        }
        drawPath(wash,Brush.verticalGradient(listOf(Pink.copy(.33f),Blue.copy(.03f))))
        drawPath(line,Brush.horizontalGradient(listOf(Pink,SleepBlue,Blue)),
            style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
        drawCircle(Blue,3.5.dp.toPx(),last)
        drawCircle(Color.White,1.45.dp.toPx(),last)
    }
}

@Composable
internal fun SnapshotStrip(s: EnergySnapshot) {
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Blush,Sky)),CardShape)
        .border(1.dp,rim,CardShape).padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("当日结余  ·  ${s.count} 笔",color=Sub,fontSize=12.sp,lineHeight=17.sp)
                Text("${number(s.end)} / ${number(s.max)}",color=Ink,fontWeight=FontWeight.ExtraBold,fontSize=22.sp)
                Text("最低精力 ${number(s.low)}",color=CoralInk,fontSize=12.sp,lineHeight=17.sp)
            }
            MiniCurve(s,Modifier.fillMaxWidth(.40f).height(57.dp))
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(Color.White.copy(.72f))
            .padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            listOf((if (s.inferred) "反推睡眠" else "睡眠") to minuteLabel(s.sleep),
                "刷机时长" to minuteLabel(s.screenMinutes),"刷机扣血" to drainText(s.screenDrain))
                .forEachIndexed { i,(label,value) ->
                    Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(label,color=Sub,fontSize=11.sp,lineHeight=17.sp)
                        Text(value,color=if (i==2) CoralInk else Ink,fontWeight=FontWeight.SemiBold,
                            fontSize=13.sp,lineHeight=19.sp)
                    }
                }
        }
    }
}

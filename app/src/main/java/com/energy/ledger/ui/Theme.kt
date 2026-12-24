package com.energy.ledger.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.Context
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.R
import java.util.Locale

val Pink = Color(0xFFFB7299)
internal val SleepBlue = Color(0xFF7B93FF)
internal val NightPink = Color(0xFFF0527F)
internal val TrackGray = Color(0xFFECEEF2)
val Blush = Color(0xFFFFF0F4)
val Blue = Color(0xFF00AEEC)
val Sky = Color(0xFFEAF8FE)
val Green = Color(0xFF00B578)
val Mint = Color(0xFFE8F8F2)
val Orange = Color(0xFFFF7A45)
val Ink = Color(0xFF18191C)
val Sub = Color(0xFF61666D)
val Muted = Color(0xFF9499A0)
val CanvasBg = Color(0xFFF6F7F8)
val Border = Color(0xFFE7E9EC)
val CardShape = RoundedCornerShape(16.dp)

private fun TextStyle.digits() = copy(fontFamily = FontFamily.SansSerif, fontFeatureSettings = "tnum")
private val types = Typography().run {
    copy(displayLarge = displayLarge.digits(), displayMedium = displayMedium.digits(),
        displaySmall = displaySmall.digits(), headlineLarge = headlineLarge.digits(),
        headlineMedium = headlineMedium.digits(), headlineSmall = headlineSmall.digits(),
        titleLarge = titleLarge.digits(), titleMedium = titleMedium.digits(), titleSmall = titleSmall.digits(),
        bodyLarge = bodyLarge.digits(), bodyMedium = bodyMedium.digits(), bodySmall = bodySmall.digits(),
        labelLarge = labelLarge.digits(), labelMedium = labelMedium.digits(), labelSmall = labelSmall.digits())
}

@Composable
fun LedgerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(context) { CompanionAvatar.load(context) }
    MaterialTheme(
        colorScheme = lightColorScheme(primary = Pink, onPrimary = Color.White, secondary = Blue,
            primaryContainer = Blush, secondaryContainer = Sky, background = CanvasBg,
            surface = Color.White, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Sub,
            outline = Muted, outlineVariant = Border, surfaceContainer = Color.White),
        typography = types, content = content
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, compact: Boolean = false, glass: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val surface = if (glass) {
        Modifier.glass(
            shape = CardShape,
            tint = Color.White,
            surfaceAlpha = 0.68f,
            blurRadius = 14.dp,
            refractionHeight = 10.dp,
            refractionAmount = 16.dp
        )
    } else {
        Modifier.glass(
            shape = CardShape,
            tint = Color.White,
            surfaceAlpha = 0.80f,
            blurRadius = 10.dp,
            refractionHeight = 6.dp,
            refractionAmount = 10.dp,
            shadow = LiquidSoftShadow
        )
    }
    Column(modifier.fillMaxWidth().then(surface).padding(horizontal = 15.dp, vertical = if (compact) 10.dp else 15.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp), content = content)
}

@Composable
fun SectionTitle(title: String, hint: String = "") {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (hint.isNotEmpty()) {
            Spacer(Modifier.weight(1f))
            Text(hint, fontSize = 12.sp, color = Sub)
        }
    }
}

@Composable
fun Choices(items: List<String>, index: Int, onPick: (Int) -> Unit) {
    LiquidSegmentedChoices(items = items, index = index, onPick = onPick)
}

fun number(value: Double): String = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")
fun clockText(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
fun tiers(polarity: String) = if (polarity == "drain") listOf("轻松", "一般", "很累")
    else listOf("小回血", "常规", "满血")

// Optional art reference: https://github.com/dqliming/antigravity-starlight-suite.git
// The optional file must not create a compile-time R dependency.
@Suppress("DiscouragedApi")
internal fun optionalMascot(context: Context, pixels: Int) = runCatching {
    val id = context.resources.getIdentifier("mascot_gemini", "drawable", context.packageName)
    if (id == 0) return@runCatching null
    val drawable = context.getDrawable(id) ?: return@runCatching null
    val ratio = drawable.intrinsicWidth.coerceAtLeast(1).toFloat() / drawable.intrinsicHeight.coerceAtLeast(1)
    drawable.toBitmap((pixels * ratio.coerceIn(1f, 3f)).toInt(),
        (pixels / ratio.coerceIn(0.333f, 1f)).toInt()).asImageBitmap()
}.getOrNull()

@Composable
fun Mascot(modifier: Modifier = Modifier) {
    val circle = modifier.size(44.dp).clip(CircleShape).background(Sky)
    val image by CompanionAvatar.image.collectAsStateWithLifecycle()
    val photo = image
    if (photo != null) Image(photo, "伙伴头像", circle, contentScale = ContentScale.Crop)
    else Image(painterResource(R.drawable.mascot_gemini_fallback), "星光头像", circle, contentScale = ContentScale.Crop)
}

@Composable
fun CompanionBanner(name: String, text: String, running: Boolean, onRefresh: () -> Unit, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mascot()
        Row(Modifier.weight(1f).glass(
            shape = RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp),
            tint = Sky,
            surfaceAlpha = 0.66f,
            blurRadius = 12.dp,
            refractionHeight = 9.dp,
            refractionAmount = 14.dp
        )
            .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "查看复盘", onClick = onClick)
                .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp)) {
                Text(name, color = Color(0xFF116B91), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(text, color = Color(0xFF247291), fontSize = 13.sp, lineHeight = 19.sp)
            }
            TextButton(onClick = onRefresh, enabled = !running, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Text(if (running) "生成中…" else "换一句", color = if (running) Sub else Color(0xFF007BA4), fontSize = 12.sp)
            }
        }
    }
}

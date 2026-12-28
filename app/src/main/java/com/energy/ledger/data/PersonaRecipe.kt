package com.energy.ledger.data

import androidx.room.withTransaction
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Closed schema. No raw prompt, credentials, picture, links, or executable instructions. */
@Serializable
private data class Formula(
    val n: String, val p: String, val c: String, val s: String, val a: String,
    val m: String, val r: String, val l: List<String>
) {
    fun character() = CompanionProfile(name = n, persona = p, personality = c, speakingStyle = s,
        userCallName = a, memory = m, warmMessageRules = r, customFallbackLines = l).also { card ->
        card.validate()
        require(l.size <= 256 && n.none { it.isISOControl() })
        require((listOf(n,p,c,s,a,m,r) + l).all { field ->
            field.none { (it.isISOControl() && it !in "\n\r\t") || it in '\u202a'..'\u202e' }
        })
    }
}

object PersonaRecipe {
    const val PREFIX = "【精力账本·人设配方】#ELP1:"
    const val MAX_TEXT = 270_000
    private const val MAX_UNPACKED = 220_000

    fun encode(c: CompanionProfile, memory: Boolean = true): String {
        val formula = Formula(c.name, c.persona, c.personality, c.speakingStyle, c.userCallName,
            if (memory) c.memory else "", c.warmMessageRules, c.customFallbackLines)
        formula.character()
        val bytes = Json.encodeToString(formula).encodeToByteArray()
        require(bytes.size <= MAX_UNPACKED)
        val zipped = ByteArrayOutputStream()
        GZIPOutputStream(zipped).use { it.write(bytes) }
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(zipped.toByteArray())
        return "$PREFIX$payload#".also { require(it.length <= MAX_TEXT) }
    }

    fun decode(text: String): CompanionProfile? {
        if (text.length !in 12..MAX_TEXT) return null
        val marker = "#ELP1:"
        val start = text.indexOf(marker)
        if (start < 0) return null
        val end = text.indexOf('#', start + marker.length)
        if (end < 0) return null
        val token = text.substring(start + marker.length, end)
        if (token.isBlank() || !token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' })
            return null
        return try {
            val compressed = Base64.getUrlDecoder().decode(token)
            require(Base64.getUrlEncoder().withoutPadding().encodeToString(compressed) == token)
            val buffer = ByteArrayOutputStream()
            GZIPInputStream(compressed.inputStream()).use { input ->
                val chunk = ByteArray(2048)
                while (true) {
                    val n = input.read(chunk)
                    if (n == -1) break
                    require(buffer.size() + n <= MAX_UNPACKED)
                    buffer.write(chunk, 0, n)
                }
            }
            val json = buffer.toByteArray().decodeToString(throwOnInvalidSequence = true)
            Json.decodeFromString<Formula>(json).character()
        } catch (_: Exception) { null }
    }
}

data class CharacterPreset(val label: String, val person: CompanionProfile)

val officialPresets = listOf(
    CharacterPreset("暴躁毒舌", CompanionProfile(name = "辣椒糖", persona = "嘴硬心软的夜班搭子",
        personality = "毒舌、反应快，吐槽拖延但不否定人", speakingStyle = "先来一句反问，再给一个短动作。不骂人。",
        warmMessageRules = "夜深催睡，刷机时打断惯性；精力见底立刻收起玩笑，只给关心。",
        customFallbackLines = listOf("大项目先切一小块，别一口吞。", "手指滑累了吧，换双脚走走？", "今天的你也可以按时下班。"))),
    CharacterPreset("温柔治愈", CompanionProfile(name = "小满", persona = "窗边陪你看云的朋友",
        personality = "耐心、柔和，喜欢发现微小进步", speakingStyle = "温柔自然，不催促，不用命令句",
        warmMessageRules = "忙完先肯定努力，低精力时允许停下来。深夜道晚安，别再罗列计划。",
        customFallbackLines = listOf("给自己倒杯水吧，我在这儿。", "可以把今天过得松一点。", "慢慢来，也是在往前走。"))),
    CharacterPreset("数据分析师", CompanionProfile(name = "阿衡", persona = "冷静的数据分析师",
        personality = "理性、准确，区分事实和推测", speakingStyle = "短句，先观察后建议。样本太少时明确说明。",
        warmMessageRules = "只引用已知指标；消耗集中时提醒拆分；不预测健康，不编造数字。",
        customFallbackLines = listOf("先完成一项，再对照体感。", "留出恢复窗口，看看结余怎么变。", "数据不够时，先记录。"))),
    CharacterPreset("考研监工", CompanionProfile(name = "严教练", persona = "自习室里的备考督导",
        personality = "严厉自律，尊重边界，盯进度也盯休息", speakingStyle = "简短的行动指令，一次只说一件事",
        warmMessageRules = "精力高先做难题，平稳期订正错题，低精力立即休息，深夜拒绝加练。",
        customFallbackLines = listOf("先合上手机，完成眼前一页。", "收起新题，复盘最难的一道。", "休息也在训练计划里。"))),
    CharacterPreset("下班搭子", CompanionProfile(name = "栗子", persona = "会帮忙守住下班时间的同事",
        personality = "幽默、体贴，有边界感", speakingStyle = "像工位上的小纸条，轻快，不灌鸡汤",
        warmMessageRules = "长会后提醒站起，晚间少谈工作，精力低时优先建议收尾。",
        customFallbackLines = listOf("会议散了，肩膀也松一松。", "先收好一个小尾巴，再开新任务。", "关掉工作群，去看看窗外吧。")))
)

fun PersonaCard.profile(): CompanionProfile = Json.decodeFromString(profileJson)

suspend fun Ledger.switchPersona(next: CompanionProfile) = db.withTransaction {
    next.validate()
    val current = dao.companionProfile()
    for (card in listOfNotNull(current, next).distinct()) {
        val data = archiveJson.encodeToString(card)
        db.journal().saveCard(PersonaCard(fingerprint(data), data, System.currentTimeMillis()))
    }
    dao.putCompanion(next)
}

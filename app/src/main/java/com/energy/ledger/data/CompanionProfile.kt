package com.energy.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
@Entity(tableName = "companion_profile")
@TypeConverters(LineListConverter::class)
data class CompanionProfile(
    @PrimaryKey val id: Int = 1,
    val name: String = "提醒酱",
    val persona: String = "陪你记录日常精力变化的伙伴",
    val personality: String = "细心，平和，尊重你的节奏",
    @SerialName("speaking_style") @ColumnInfo(name = "speaking_style")
    val speakingStyle: String = "温柔克制，不说教",
    @SerialName("user_call_name") @ColumnInfo(name = "user_call_name")
    val userCallName: String = "",
    val memory: String = "",
    @SerialName("warm_message_rules") @ColumnInfo(name = "warm_message_rules")
    val warmMessageRules: String = "精力值偏低时提醒休息，忙完后肯定付出的努力",
    @SerialName("custom_fallback_lines") @ColumnInfo(name = "custom_fallback_lines")
    val customFallbackLines: List<String> = emptyList(),
    @SerialName("raw_prompt_backup") @ColumnInfo(name = "raw_prompt_backup", defaultValue = "''")
    val rawPromptBackup: String = ""
) {
    // Older hand-edited cards could use up to 8,000 characters per field. Keep those readable.
    fun validate() {
        require(id == 1 && name.isNotBlank() && name.length <= 40) { "请填写 1 至 40 字的名字" }
        require(listOf(persona, personality, speakingStyle, userCallName, memory, warmMessageRules,
            customFallbackLines.joinToString("\n")).all { it.length <= 8000 }) { "每个字段最多 8000 字" }
    }
}

class LineListConverter {
    @TypeConverter fun encode(lines: List<String>): String = Json.encodeToString(lines)
    @TypeConverter fun decode(value: String): List<String> = Json.decodeFromString(value)
}

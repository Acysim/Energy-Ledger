package com.energy.ledger.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val thoughtTag = Regex("""<(/?)think\s*>""", RegexOption.IGNORE_CASE)

/** For plain-text messages and diagnostics only. Never expose an unfinished reasoning block. */
internal fun stripThinking(content: String): String = buildString {
    var depth = 0
    var start = 0
    thoughtTag.findAll(content).forEach { tag ->
        if (tag.groupValues[1].isEmpty()) {
            if (depth == 0) append(content, start, tag.range.first)
            depth++
        } else {
            if (depth > 0) depth-- else clear() // Some relays omit the opening marker.
            if (depth == 0) start = tag.range.last + 1
        }
    }
    if (depth == 0) append(content, start, content.length)
}.trim()
private val number = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")
private const val INVALID_CONTENT = "模型回复中没有完整、有效的 JSON 对象或数组"

// JsonElement may accept unquoted text as a primitive, e.g. a Markdown label [note].
private fun JsonElement.validLiterals(): Boolean = when (this) {
    is JsonObject -> values.all { it.validLiterals() }
    is JsonArray -> all { it.validLiterals() }
    is JsonPrimitive -> isString || content == "true" || content == "false" ||
        content == "null" || number.matches(content)
}

private fun looksLikeJson(text: String, start: Int): Boolean {
    var i = start + 1
    while (i < text.length && text[i].isWhitespace()) i++
    val first = text.getOrNull(i) ?: return false
    return if (text[start] == '{') first == '"' || first == '}'
    else first in """{["]-0123456789tfn"""
}

/**
 * Ignore prose and code fences outside the first complete JSON value. Only validate
 * disjoint top-level candidates, so a truncated batch cannot become a single action.
 * Never propagate parser diagnostics containing the model's raw reply.
 */
fun extractJson(content: String): String {
    val closers = CharArray(64)
    var depth = 0
    var thinking = 0
    var quoted = false
    var escaped = false
    var start = 0
    var index = 0
    while (index < content.length) {
        val c = content[index++]
        if (quoted) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') quoted = false
            continue
        }
        if (c == '<') {
            val tag = thoughtTag.matchAt(content, index - 1)
            if (tag != null) {
                if (tag.groupValues[1].isEmpty()) thinking++ else if (thinking > 0) thinking--
                index = tag.range.last + 1
                continue
            }
        }
        if (thinking > 0) continue
        when (c) {
            '"' -> quoted = depth > 0
            '{', '[' -> {
                if (depth == 0) {
                    start = index - 1
                    if (!looksLikeJson(content, start)) continue
                }
                require(depth < closers.size) { "模型回复的 JSON 嵌套层数过多" }
                closers[depth++] = if (c == '{') '}' else ']'
            }
            '}', ']' -> {
                if (depth == 0) continue
                if (closers[--depth] != c) {
                    depth = 0
                    continue
                }
                if (depth != 0) continue
                val candidate = content.substring(start, index)
                try {
                    if (Json.parseToJsonElement(candidate).validLiterals()) return candidate
                } catch (_: IllegalArgumentException) {
                    // A balanced example or heading may precede the actual result.
                }
            }
        }
    }
    throw IllegalArgumentException(INVALID_CONTENT)
}

package com.energy.ledger.data

import org.junit.Assert.*
import org.junit.Test

class JsonExtractionTest {
    @Test fun skipsReasoningAndReturnsFencedArray() {
        val result = """[{"activity_name":"学习","duration_min":30},{"activity_name":"午休"}]"""
        val text = """
            <think>
            假设的批次 [{"activity_name":"运动"}]
            </think>
            Answer 如下
            ```json
            $result
            ```
            以上为识别记录。
        """.trimIndent()
        assertEquals(result, extractJson(text))
    }

    @Test fun acceptsFencedObjectAfterMultipleReasoningBlocksWithMisleadingBraces() {
        val result = """{"items":[{"text":"阅读","levels":[1,true,null,false,-0.5e2]}]}"""
        val text = """<THINK> { ] " <think> [] </think> }</THINK><think >{"x":0}</think> ```JSON $result ```"""
        assertEquals(result, extractJson(text))
    }

    @Test fun preservesEscapedQuotesBracketsBackslashesTagsAndFencesInStrings() {
        val json = """{"text":"这里的 \"}]\" 和 <think>说明</think> 以及 ```json 不变","path":"D:\\"}"""
        assertEquals(json, extractJson("前缀 $json 说明 [1]"))
    }

    @Test fun skipsInvalidCandidatesAndDoesNotJoinSeparateValues() {
        val report = """{"summary_headline":"今日节奏平稳"}"""
        val text = """[note] {"bad":yes} [1,] {bad} [} 正确的报告 $report 附录 {"x":2}"""
        assertEquals(report, extractJson(text))
    }

    @Test fun rejectsPartialBatchesReasoningOnlyAndPrimitivesWithoutLeakingContent() {
        val privateData = "不可展示的原文"
        val failures = listOf(
            "", " \n\t", "null", "true", "hello", "[not-json]", """{"bad":$privateData}""",
            """{"items":[{"title":"$privateData"}]""", """[{"activity_name":"$privateData"}""",
            """<think>$privateData {"items":[]}</think>""", """<think>还在推理 [{"ok":true}]"""
        ).map { text ->
            val error = assertThrows(IllegalArgumentException::class.java) { extractJson(text) }
            assertNull(error.cause)
            assertFalse(error.message.orEmpty().contains(privateData))
            error.message
        }
        assertEquals(1, failures.distinct().size)
    }

    @Test fun handlesLongRepliesAndRejectsExcessiveNestingBeforeParsing() {
        val json = """{"items":[]}"""
        assertEquals(json, extractJson("<think>" + "{}".repeat(100_000) + "</think> " + json))
        assertThrows(IllegalArgumentException::class.java) {
            extractJson("[".repeat(50_000) + json + "]".repeat(50_000))
        }
    }
}

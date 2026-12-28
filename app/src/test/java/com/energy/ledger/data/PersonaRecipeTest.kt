package com.energy.ledger.data

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class PersonaRecipeTest {
    private val original = officialPresets.first().person.copy(
        userCallName="小林", memory="星期五练琴🎹\n工作日去图书馆", rawPromptBackup="隐藏的原稿")
    private fun envelope(json: String): String {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.toByteArray()) }
        return PersonaRecipe.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray()) + "#"
    }

    @Test fun unicodeCommentsAndOptionalMemoryRoundTripWithoutTheRawPrompt() {
        val full = PersonaRecipe.encode(original)
        val safe = PersonaRecipe.encode(original,false)
        assertTrue(full.startsWith("【精力账本·人设配方】#ELP1:"))
        assertNotEquals(safe,full)
        assertEquals(original.copy(rawPromptBackup=""),PersonaRecipe.decode("评论前缀 $full 评论后缀"))
        assertEquals(original.copy(rawPromptBackup="",memory=""),PersonaRecipe.decode(safe))
        assertEquals(5,officialPresets.map { it.person.name }.distinct().size)
        officialPresets.forEach { assertEquals(it.person,PersonaRecipe.decode(PersonaRecipe.encode(it.person))) }
    }

    @Test fun rejectsMalformedTruncatedInflatedAndUnrecognizedFormats() {
        val real = PersonaRecipe.encode(original)
        listOf("", "#ELP1:#", "#ELP1:!!!#", "#ELP1:YWJjZA#", real.dropLast(5)+"#", real.dropLast(1),
            real.replace("#ELP1:","#ELP2:"), "x".repeat(PersonaRecipe.MAX_TEXT+1), envelope("{}"),
            envelope("x".repeat(240_000)), envelope("""{"n": [],"raw_prompt_backup":"注入"}"""),
            envelope("""{"n":"","p":"","c":"","s":"","a":"","m":"","r":"","l":[]}"""),
            envelope("""{"n":"小提醒","p":"","c":"","s":"","a":"","m":"","r":"","l":[],"key":"X"}""")
        ).forEach { assertNull(PersonaRecipe.decode(it)) }
        assertThrows(IllegalArgumentException::class.java) { PersonaRecipe.encode(original.copy(name="a\nb")) }
        assertThrows(IllegalArgumentException::class.java) { PersonaRecipe.encode(original.copy(memory="a".repeat(8001))) }
    }

    @Test fun maskingNeverLeaksNameMemoryOrQuotedLanguage() {
        val card = ShareCard("day","2026-12-27","账本","小林，星期五练琴","小林","总分","消耗",
            listOf(TrendPoint(0,90.0)))
        assertFalse(safeQuote(card,true).contains("小林"))
        assertFalse(safeQuote(card,true).contains("练琴"))
        assertEquals(card.quote,safeQuote(card,false))
    }
}

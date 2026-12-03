package com.example.dokuflow.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextScriptTest {

    @Test
    fun `cyrillic text is detected, latin serbian is not`() {
        val cyrillic = ScriptSample.of("Ово је документ написан ћирилицом, са словима ђ, ж и џ.")
        assertTrue(cyrillic.hasText)
        assertTrue(cyrillic.isCyrillic)

        val latin = ScriptSample.of("Ovo je dokument napisan latinicom, sa slovima đ, ž i dž.")
        assertTrue(latin.hasText)
        assertFalse(latin.isCyrillic)
    }

    @Test
    fun `a few letters or page numbers are not text`() {
        val numbers = ScriptSample.of("1 2 3 4 5 6 7 8 9 10 — 11 / 12 ABC")
        assertFalse(numbers.hasText)
        assertFalse(numbers.isCyrillic)
        assertEquals(3, numbers.letters)
    }

    @Test
    fun `mixed text follows the majority and samples add up`() {
        val mostlyLatin = ScriptSample.of("Report for 2026, prepared by the team in Beograd") + ScriptSample.of("Извештај")
        assertTrue(mostlyLatin.hasText)
        assertFalse(mostlyLatin.isCyrillic)
        val mostlyCyrillic = ScriptSample.of("Годишњи извештај о раду, Београд") + ScriptSample.of("PDF")
        assertTrue(mostlyCyrillic.isCyrillic)
    }

    @Test
    fun `speech chunks join lines and hyphenated words`() {
        val raw = "The quick brown fox jum-\nped over the\nlazy dog.\n\n  \nSecond para-\ngraph here.\n"
        assertEquals(listOf("The quick brown fox jumped over the lazy dog.", "Second paragraph here."), SpeechText.chunks(raw))
    }

    @Test
    fun `hyphen before a capital letter is kept`() {
        assertEquals(listOf("Jean- Paul went home."), SpeechText.chunks("Jean-\nPaul went home."))
    }

    @Test
    fun `blank and symbol-only paragraphs are dropped`() {
        assertEquals(emptyList<String>(), SpeechText.chunks("\n\n — \n\n * * * \n"))
    }

    @Test
    fun `long paragraphs split at sentence ends within the limit`() {
        val sentence = "This sentence has exactly fifty characters in it. "
        val paragraph = sentence.repeat(10).trim()
        val chunks = SpeechText.chunks(paragraph, maxChunk = 120)
        assertTrue(chunks.all { it.length <= 120 })
        assertTrue(chunks.all { it.endsWith(".") })
        assertEquals(paragraph, chunks.joinToString(" "))
    }

    @Test
    fun `run-on text without sentence ends splits at words`() {
        val words = List(100) { "word$it" }.joinToString(" ")
        val chunks = SpeechText.chunks(words, maxChunk = 50)
        assertTrue(chunks.all { it.length <= 50 })
        assertEquals(words, chunks.joinToString(" "))
    }

    @Test
    fun `ocr line is placed in page points with matching width`() {
        // A4 page rendered at 2x: 1190 x 1684 px. Line box 100..500 x 200..240 px.
        val line = OcrLine("Hello", 100f, 200f, 500f, 240f)
        val placement = OcrLayout.place(line, 1190, 1684, 595f, 842f, unitWidth = 2.5f)
        assertNotNull(placement)
        placement!!
        assertEquals(50f, placement.x, 0.01f)
        val boxHeight = 20f
        assertEquals(boxHeight / 1.2f, placement.fontSize, 0.01f)
        // Bottom of the box is 842 - 120 = 722 pt; the baseline sits 22 % of the height above it.
        assertEquals(722f + boxHeight * 0.22f, placement.baseline, 0.01f)
        // Scaled text width equals the box width (200 pt).
        assertEquals(200f, 2.5f * placement.fontSize * placement.horizontalScaling / 100f, 0.01f)
    }

    @Test
    fun `degenerate ocr boxes are skipped and boxes are clamped to the image`() {
        assertNull(OcrLayout.place(OcrLine("x", 10f, 10f, 10.5f, 30f), 1000, 1000, 500f, 500f, 1f))
        assertNull(OcrLayout.place(OcrLine("x", 10f, 10f, 100f, 30f), 0, 1000, 500f, 500f, 1f))
        val clamped = OcrLayout.place(OcrLine("x", -50f, 990f, 2000f, 1100f), 1000, 1000, 500f, 500f, 1f)!!
        assertEquals(0f, clamped.x, 0.01f)
    }

    @Test
    fun `cyrillic misread as latin is spotted`() {
        // What ML Kit's Latin model returned for a scanned Cyrillic page on the emulator.
        val gibberish = """
            3anHCHHK Ca cacTaHKa
            IHeBHH pen: őy?eT H IponehHO H3nabe.
            TuM ce cIoKHO la ipBO O0jaBH YHTaH.
            CKeHHpabe IIpeno3HaBaHbe TeKcTa cIeIe.
            KOHTaKT: JOBaHa HopheBuh, MavaK
        """.trimIndent()
        assertTrue(MisreadScript.isLikely(gibberish))
    }

    @Test
    fun `real latin text is not flagged`() {
        val english = """
            Invoice No. 2026-117
            Dear customer, thank you for your order of December 2026.
            Please find the itemized invoice below. Payment is due within thirty days.
            Account: 160-0000000123456-78. Contact: Jovana Đorđević, Čačak. Search for PINEAPPLE.
        """.trimIndent()
        assertFalse(MisreadScript.isLikely(english))
        val tech = "Open the PDF on your iPhone, convert it with JavaScript in PowerPoint, " +
            "then upload the MP3 and A4 scans to eBay. DokuFlow handles the rest of the work today."
        assertFalse(MisreadScript.isLikely(tech))
        assertFalse(MisreadScript.isLikely("TuM ce"))
    }
}

package com.example.dokuflow.pdf

/** How many letters a text has, and how many of them are Cyrillic. */
data class ScriptSample(val letters: Int, val cyrillic: Int) {

    /** Enough letters to call it real text rather than page numbers or stray marks. */
    val hasText: Boolean get() = letters >= MIN_LETTERS

    /** Most of the letters are Cyrillic (read aloud and OCR only handle Latin script). */
    val isCyrillic: Boolean get() = hasText && cyrillic * 2 >= letters

    operator fun plus(other: ScriptSample) = ScriptSample(letters + other.letters, cyrillic + other.cyrillic)

    companion object {
        const val MIN_LETTERS = 20
        val EMPTY = ScriptSample(0, 0)

        fun of(text: CharSequence): ScriptSample {
            var letters = 0
            var cyrillic = 0
            var i = 0
            while (i < text.length) {
                val cp = Character.codePointAt(text, i)
                i += Character.charCount(cp)
                if (!Character.isLetter(cp)) continue
                letters++
                if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.CYRILLIC) cyrillic++
            }
            return ScriptSample(letters, cyrillic)
        }
    }
}

/** Turns text extracted from a PDF page into pieces a text-to-speech engine reads well. */
object SpeechText {

    /** Longest piece handed to the engine at once; well below every engine's input limit. */
    const val MAX_CHUNK = 1000

    private val hyphenBreak = Regex("(\\p{L})[-­]\\n(\\p{Ll})")
    private val paragraphBreak = Regex("\\n\\s*\\n")
    private val spaces = Regex("\\s+")
    private val sentenceEnd = Regex("(?<=[.!?…:;])\\s+")

    /**
     * Joins the lines of each paragraph (PDF text breaks at every printed line, often inside
     * words) and splits the result into chunks of at most [maxChunk] characters, preferably at
     * sentence ends.
     */
    fun chunks(raw: String, maxChunk: Int = MAX_CHUNK): List<String> {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').replace(hyphenBreak, "$1$2")
        return text.split(paragraphBreak)
            .map { it.replace(spaces, " ").trim() }
            .filter { paragraph -> paragraph.any { it.isLetterOrDigit() } }
            .flatMap { split(it, maxChunk) }
    }

    private fun split(paragraph: String, maxChunk: Int): List<String> {
        if (paragraph.length <= maxChunk) return listOf(paragraph)
        val result = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in paragraph.split(sentenceEnd)) {
            if (current.isNotEmpty() && current.length + 1 + sentence.length > maxChunk) {
                result += current.toString()
                current.clear()
            }
            if (sentence.length > maxChunk) {
                // A run-on "sentence" (tables, lists): cut at word boundaries.
                for (word in sentence.split(' ')) {
                    if (current.isNotEmpty() && current.length + 1 + word.length > maxChunk) {
                        result += current.toString()
                        current.clear()
                    }
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word.take(maxChunk))
                }
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(sentence)
            }
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }
}

/**
 * Spots OCR output that is really another script misread as Latin. The Latin model turns
 * Cyrillic into look-alike gibberish ("Записник" → "3anHCHHK"): most "words" then have capitals
 * after lowercase letters or digits between letters, which real text rarely has.
 */
object MisreadScript {

    private val token = Regex("[\\p{L}\\p{N}]+")

    fun isLikely(text: String): Boolean {
        var words = 0
        var odd = 0
        for (match in token.findAll(text)) {
            val word = match.value
            if (word.length < 3 || word.count { it.isLetter() } < 2) continue
            words++
            if (isOdd(word)) odd++
        }
        return odd >= MIN_ODD_WORDS && odd * 100 >= words * ODD_PERCENT
    }

    private fun isOdd(word: String): Boolean {
        for (i in 1 until word.length) {
            val previous = word[i - 1]
            val current = word[i]
            // "teKcT": a capital right after a lowercase letter.
            if (previous.isLowerCase() && current.isUpperCase()) return true
            // "H3nabe": a digit between two letters.
            if (current.isDigit() && previous.isLetter() && i + 1 < word.length && word[i + 1].isLetter()) return true
        }
        return false
    }

    private const val MIN_ODD_WORDS = 4
    private const val ODD_PERCENT = 35
}

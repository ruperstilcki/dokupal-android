package com.example.dokuflow.office

/** Number formats for list markers shared by the Word and OpenDocument converters. */
internal object ListNumbers {

    fun format(value: Int, format: String): String = when (format) {
        "decimalZero" -> if (value in 0..9) "0$value" else value.toString()
        "lowerLetter", "a" -> letters(value).lowercase()
        "upperLetter", "A" -> letters(value)
        "lowerRoman", "i" -> roman(value).lowercase()
        "upperRoman", "I" -> roman(value)
        "none", "" -> ""
        else -> value.toString()
    }

    /** a, b, ... z, aa, bb, ... like Word and LibreOffice. */
    fun letters(value: Int): String {
        if (value <= 0) return value.toString()
        val letter = 'A' + (value - 1) % 26
        val repeat = (value - 1) / 26 + 1
        return letter.toString().repeat(repeat.coerceAtMost(10))
    }

    fun roman(value: Int): String {
        if (value <= 0 || value >= 4000) return value.toString()
        val numerals = listOf(
            1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
            50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
        )
        var rest = value
        return buildString {
            for ((n, s) in numerals) while (rest >= n) {
                append(s)
                rest -= n
            }
        }
    }

    /** Bullets drawn from symbol fonts (Symbol, Wingdings) use private-use code points; show real ones. */
    fun bullet(text: String?, font: String? = null): String {
        val c = text?.firstOrNull() ?: return "•"
        val wingdings = font?.contains("Wingdings", ignoreCase = true) == true
        return when {
            c == '' || c == '·' -> "•"
            c == 'o' -> "◦"
            c == '' || wingdings && c == '§' -> "▪"
            c == '' || wingdings && c == 'Ø' -> "➢"
            c == '' || wingdings && c == 'v' -> "❖"
            c == '' || wingdings && c == 'ü' -> "✓"
            c == '' -> "☐"
            c == '' || wingdings && c == 'n' -> "■"
            c == '' || c == '' -> "➔"
            c in ''..'' -> "•"
            else -> text
        }
    }
}

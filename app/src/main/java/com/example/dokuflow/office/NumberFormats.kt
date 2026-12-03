package com.example.dokuflow.office

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Displays spreadsheet numbers the way their Excel number format asks for: decimals, grouping,
 * percentages, currency text, scientific notation, dates and times. Exotic parts (conditions,
 * fractions, fill characters) fall back to a sensible plain rendering.
 */
internal object NumberFormats {

    private val BUILT_IN = mapOf(
        0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
        5 to "\"$\"#,##0_);(\"$\"#,##0)", 6 to "\"$\"#,##0_);[Red](\"$\"#,##0)",
        7 to "\"$\"#,##0.00_);(\"$\"#,##0.00)", 8 to "\"$\"#,##0.00_);[Red](\"$\"#,##0.00)",
        9 to "0%", 10 to "0.00%", 11 to "0.00E+00", 12 to "# ?/?", 13 to "# ??/??",
        15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM",
        20 to "h:mm", 21 to "h:mm:ss", 37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)",
        39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)", 45 to "mm:ss", 46 to "[h]:mm:ss",
        47 to "mm:ss.0", 48 to "##0.0E+0", 49 to "@",
    )

    fun format(value: Double, formatId: Int, formatCode: String?, date1904: Boolean, locale: Locale): String {
        if (value.isNaN() || value.isInfinite()) return "#NUM!"
        when (formatId) {
            14 -> return date(value, date1904)?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale).format(it) }
                ?: general(value, locale)
            22 -> return date(value, date1904)?.let {
                DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale).format(it) + " " +
                    "%d:%02d".format(Locale.ROOT, it.hour, it.minute)
            } ?: general(value, locale)
        }
        return formatCode(value, formatCode ?: BUILT_IN[formatId] ?: "General", date1904, locale)
    }

    fun formatCode(value: Double, code: String, date1904: Boolean, locale: Locale): String {
        val sections = splitSections(code)
        var v = value
        var section = sections.first()
        var minus = false
        when {
            v < 0 && sections.size >= 2 && sections[1].isNotBlank() -> {
                section = sections[1]
                v = -v
            }
            v == 0.0 && sections.size >= 3 -> section = sections[2]
            v < 0 -> {
                minus = true
                v = -v
            }
        }
        val tokens = tokenize(section)
        val sign = if (minus) "-" else ""
        if (tokens.isEmpty() || tokens.any { it is Token.General }) return sign + general(v, locale)
        if (tokens.any { it is Token.DatePart }) {
            if (value < 0) return general(value, locale)
            return formatDate(v, tokens, date1904, locale) ?: general(value, locale)
        }
        if ("?/" in section || "/?" in section) return sign + general(v, locale)
        val firstNum = tokens.indexOfFirst { it is Token.Num }
        if (firstNum < 0) {
            // Text-only section, e.g. "-" for zero or "@" for text.
            return tokens.joinToString("") { t ->
                when (t) {
                    is Token.Literal -> t.text
                    Token.TextValue -> sign + general(v, locale)
                    Token.Percent -> "%"
                    else -> ""
                }
            }
        }
        val lastNum = tokens.indexOfLast { it is Token.Num }
        val percents = tokens.count { it is Token.Percent }
        var scaled = v
        repeat(percents) { scaled *= 100 }

        val middleLiteral = (firstNum..lastNum).any { tokens[it] is Token.Literal }
        val numChars = tokens.subList(firstNum, lastNum + 1).filterIsInstance<Token.Num>().joinToString("") { it.text }
        val number = if (middleLiteral && '.' !in numChars && 'E' !in numChars) {
            fillDigits(tokens.subList(firstNum, lastNum + 1), scaled)
        } else {
            formatNumber(numChars, scaled, locale)
        }
        val prefix = tokens.subList(0, firstNum).joinToString("") { literalText(it) }
        val suffix = tokens.subList(lastNum + 1, tokens.size).joinToString("") { literalText(it) }
        return sign + prefix + number + suffix
    }

    private fun literalText(t: Token): String = when (t) {
        is Token.Literal -> t.text
        Token.Percent -> "%"
        else -> ""
    }

    /** Integer patterns with separators inside, e.g. "000-00-0000" or "(###) ###-####". */
    private fun fillDigits(tokens: List<Token>, value: Double): String {
        var digits = abs(value).roundToLong().toString()
        if (digits == "0") digits = ""
        val out = StringBuilder()
        for (t in tokens.asReversed()) {
            when (t) {
                is Token.Num -> for (c in t.text.reversed()) {
                    when (c) {
                        '0', '#', '?' -> if (digits.isNotEmpty()) {
                            out.append(digits.last())
                            digits = digits.dropLast(1)
                        } else if (c == '0') {
                            out.append('0')
                        } else if (c == '?') {
                            out.append(' ')
                        }
                    }
                }
                is Token.Literal -> out.append(t.text.reversed())
                Token.Percent -> out.append('%')
                else -> Unit
            }
        }
        return digits + out.reverse().toString()
    }

    private fun formatNumber(pattern: String, value: Double, locale: Locale): String {
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val exponentAt = pattern.indexOfFirst { it == 'E' }
        val mantissa = if (exponentAt >= 0) pattern.substring(0, exponentAt) else pattern
        val exponentDigits = if (exponentAt >= 0) pattern.substring(exponentAt).count { it == '0' }.coerceAtLeast(1) else 0
        val dot = mantissa.indexOf('.')
        var intPart = if (dot >= 0) mantissa.substring(0, dot) else mantissa
        val fracPart = if (dot >= 0) mantissa.substring(dot + 1) else ""
        var scaled = value
        // Commas right after the last digit placeholder divide by 1000 each.
        while (intPart.endsWith(",")) {
            intPart = intPart.dropLast(1)
            scaled /= 1000
        }
        val grouping = ',' in intPart.trim(',')
        val minInt = intPart.count { it == '0' }
        val fracMin = fracPart.count { it == '0' }
        val fracMax = fracPart.count { it == '0' || it == '#' || it == '?' }
        val intPattern = when {
            exponentAt >= 0 -> "0".repeat(minInt.coerceAtLeast(1))
            grouping -> groupedPattern(minInt.coerceAtMost(30))
            minInt >= 1 -> "0".repeat(minInt.coerceAtMost(30))
            else -> "#"
        }
        val fracPattern = if (fracMax > 0) "." + "0".repeat(fracMin.coerceAtMost(30)) + "#".repeat((fracMax - fracMin).coerceIn(0, 30)) else ""
        val full = intPattern + fracPattern + if (exponentAt >= 0) "E" + "0".repeat(exponentDigits) else ""
        return try {
            val df = DecimalFormat(full, symbols).apply { roundingMode = RoundingMode.HALF_UP }
            var s = df.format(scaled)
            if (exponentAt >= 0) s = s.replace(Regex("E(\\d)"), "E+$1")
            s
        } catch (_: IllegalArgumentException) {
            general(scaled, locale)
        }
    }

    /** "#,##0" style integer pattern with [minInt] mandatory digits and groups of three. */
    private fun groupedPattern(minInt: Int): String {
        val positions = maxOf(minInt, 4)
        val out = StringBuilder()
        for (k in 0 until positions) {
            if (k > 0 && k % 3 == 0) out.append(',')
            out.append(if (k < minInt) '0' else '#')
        }
        return out.reverse().toString()
    }

    fun general(value: Double, locale: Locale): String {
        if (value == 0.0) return "0"
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val magnitude = abs(value)
        if (magnitude >= 1e11 || magnitude < 1e-9) {
            return DecimalFormat("0.#####E00", symbols).format(value).replace(Regex("E(\\d)"), "E+$1")
        }
        val plain = BigDecimal(value).round(MathContext(10, RoundingMode.HALF_UP)).stripTrailingZeros().toPlainString()
        return if (symbols.decimalSeparator != '.') plain.replace('.', symbols.decimalSeparator) else plain
    }

    /** Excel serial date (days since 1899-12-30, or since 1904-01-01) to a date-time. */
    fun date(serial: Double, date1904: Boolean): LocalDateTime? {
        if (serial < 0 || serial > 2_958_465) return null
        var days = floor(serial).toLong()
        val millis = ((serial - days) * 86_400_000).roundToLong()
        if (!date1904 && days < 61) days += 1 // Excel's fictional 1900-02-29.
        val epoch = if (date1904) LocalDate.of(1904, 1, 1) else LocalDate.of(1899, 12, 30)
        return epoch.plusDays(days).atStartOfDay().plusNanos(millis * 1_000_000)
    }

    private fun formatDate(value: Double, tokens: List<Token>, date1904: Boolean, locale: Locale): String? {
        val fractionToken = tokens.firstOrNull { it is Token.Num && it.text.startsWith(".") }
        val fractionDigits = (fractionToken as Token.Num?)?.text?.count { it == '0' } ?: 0
        val rounded = if (fractionDigits == 0) (value * 86400).let { Math.round(it) / 86400.0 } else value
        val dt = date(rounded, date1904) ?: return null
        val twelveHour = tokens.any { it is Token.AmPm }
        val parts = tokens.filterIsInstance<Token.DatePart>()
        val out = StringBuilder()
        for (t in tokens) {
            when (t) {
                is Token.Literal -> out.append(t.text)
                is Token.DatePart -> {
                    val n = t.text.length
                    val i = parts.indexOf(t)
                    when (t.text[0].lowercaseChar()) {
                        'y' -> out.append(if (n <= 2) "%02d".format(Locale.ROOT, dt.year % 100) else dt.year.toString())
                        'm' -> {
                            val previous = parts.getOrNull(i - 1)?.text?.get(0)?.lowercaseChar()
                            val next = parts.getOrNull(i + 1)?.text?.get(0)?.lowercaseChar()
                            if (n <= 2 && (previous == 'h' || next == 's')) {
                                out.append(if (n == 2) "%02d".format(Locale.ROOT, dt.minute) else dt.minute.toString())
                            } else {
                                out.append(
                                    when (n) {
                                        1 -> dt.monthValue.toString()
                                        2 -> "%02d".format(Locale.ROOT, dt.monthValue)
                                        3 -> dt.month.getDisplayName(TextStyle.SHORT, locale)
                                        5 -> dt.month.getDisplayName(TextStyle.NARROW, locale)
                                        else -> dt.month.getDisplayName(TextStyle.FULL, locale)
                                    },
                                )
                            }
                        }
                        'd' -> out.append(
                            when (n) {
                                1 -> dt.dayOfMonth.toString()
                                2 -> "%02d".format(Locale.ROOT, dt.dayOfMonth)
                                3 -> dt.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                                else -> dt.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                            },
                        )
                        'h' -> {
                            val hour = if (twelveHour) (dt.hour % 12).let { if (it == 0) 12 else it } else dt.hour
                            out.append(if (n >= 2) "%02d".format(Locale.ROOT, hour) else hour.toString())
                        }
                        's' -> out.append(if (n >= 2) "%02d".format(Locale.ROOT, dt.second) else dt.second.toString())
                        '[' -> {
                            val unit = t.text.trim('[', ']')
                            val total = when (unit[0].lowercaseChar()) {
                                'h' -> floor(value * 24).toLong()
                                'm' -> floor(value * 1440).toLong()
                                else -> floor(value * 86400).toLong()
                            }
                            out.append(if (unit.length >= 2) "%02d".format(Locale.ROOT, total) else total.toString())
                        }
                    }
                }
                is Token.AmPm -> out.append(
                    if (t.short) (if (dt.hour < 12) "A" else "P") else (if (dt.hour < 12) "AM" else "PM"),
                )
                is Token.Num -> if (t === fractionToken && fractionDigits > 0) {
                    val fraction = dt.nano / 1_000_000_000.0
                    val digits = "%.${fractionDigits}f".format(Locale.ROOT, fraction).substringAfter('.')
                    out.append(DecimalFormatSymbols.getInstance(locale).decimalSeparator).append(digits)
                } else {
                    out.append(t.text)
                }
                Token.Percent -> out.append('%')
                Token.TextValue, Token.General -> Unit
            }
        }
        return out.toString()
    }

    private sealed interface Token {
        data class Literal(val text: String) : Token
        data class Num(val text: String) : Token
        data class DatePart(val text: String) : Token
        data class AmPm(val short: Boolean) : Token
        data object Percent : Token
        data object TextValue : Token
        data object General : Token
    }

    private fun splitSections(code: String): List<String> {
        val sections = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        var bracket = false
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '"' -> quoted = !quoted
                c == '\\' && !quoted && i + 1 < code.length -> {
                    current.append(c).append(code[i + 1])
                    i += 2
                    continue
                }
                c == '[' && !quoted -> bracket = true
                c == ']' && !quoted -> bracket = false
                c == ';' && !quoted && !bracket -> {
                    sections += current.toString()
                    current.clear()
                    i++
                    continue
                }
            }
            current.append(c)
            i++
        }
        sections += current.toString()
        return sections
    }

    private fun tokenize(section: String): List<Token> {
        val tokens = ArrayList<Token>()
        val s = section
        var i = 0
        fun literal(text: String) {
            val last = tokens.lastOrNull()
            if (last is Token.Literal) tokens[tokens.lastIndex] = Token.Literal(last.text + text) else tokens += Token.Literal(text)
        }
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> {
                    val end = s.indexOf('"', i + 1).let { if (it < 0) s.length else it }
                    literal(s.substring(i + 1, end))
                    i = end + 1
                }
                c == '\\' -> {
                    if (i + 1 < s.length) literal(s[i + 1].toString())
                    i += 2
                }
                c == '_' -> {
                    literal(" ")
                    i += 2
                }
                c == '*' -> i += 2
                c == '[' -> {
                    val end = s.indexOf(']', i).let { if (it < 0) s.length - 1 else it }
                    val inner = s.substring(i + 1, end)
                    val lower = inner.lowercase(Locale.ROOT)
                    when {
                        inner.startsWith("$") -> literal(inner.drop(1).substringBefore('-'))
                        lower.isNotEmpty() && lower.all { it == 'h' } || lower.isNotEmpty() && lower.all { it == 'm' } ||
                            lower.isNotEmpty() && lower.all { it == 's' } -> tokens += Token.DatePart("[$lower]")
                    }
                    i = end + 1
                }
                s.regionMatches(i, "General", 0, 7, ignoreCase = true) -> {
                    tokens += Token.General
                    i += 7
                }
                s.regionMatches(i, "AM/PM", 0, 5, ignoreCase = true) -> {
                    tokens += Token.AmPm(short = false)
                    i += 5
                }
                s.regionMatches(i, "A/P", 0, 3, ignoreCase = true) -> {
                    tokens += Token.AmPm(short = true)
                    i += 3
                }
                (c == 'E' || c == 'e') && i + 1 < s.length && (s[i + 1] == '+' || s[i + 1] == '-') -> {
                    tokens += Token.Num("E")
                    i += 2
                }
                c.lowercaseChar() in "ymdhs" -> {
                    var j = i
                    while (j < s.length && s[j].lowercaseChar() == c.lowercaseChar()) j++
                    tokens += Token.DatePart(s.substring(i, j).lowercase(Locale.ROOT))
                    i = j
                }
                c == '0' || c == '#' || c == '?' || c == '.' || c == ',' -> {
                    var j = i
                    while (j < s.length && s[j] in "0#?.,") j++
                    tokens += Token.Num(s.substring(i, j))
                    i = j
                }
                c == '%' -> {
                    tokens += Token.Percent
                    i++
                }
                c == '@' -> {
                    tokens += Token.TextValue
                    i++
                }
                else -> {
                    literal(c.toString())
                    i++
                }
            }
        }
        // A comma that only follows literal text (e.g. "d, yyyy") is punctuation, not grouping.
        if (tokens.any { it is Token.DatePart }) {
            return tokens.map { if (it is Token.Num && it.text.all { c -> c == ',' }) Token.Literal(it.text) else it }
        }
        return tokens
    }
}

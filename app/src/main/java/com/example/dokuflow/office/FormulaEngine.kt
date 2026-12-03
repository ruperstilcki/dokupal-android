package com.example.dokuflow.office

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/** What a cell holds, or what a formula produces. */
sealed interface CellValue {
    data class Num(val value: Double) : CellValue
    data class Str(val value: String) : CellValue
    data class Bool(val value: Boolean) : CellValue
    /** An Excel error such as "#DIV/0!". */
    data class Err(val code: String) : CellValue
    data object Empty : CellValue

    companion object {
        const val DIV0 = "#DIV/0!"
        const val VALUE = "#VALUE!"
        const val NUM = "#NUM!"
        const val NA = "#N/A"
        val ERRORS = setOf("#NULL!", DIV0, VALUE, "#REF!", "#NAME?", NUM, NA)
    }
}

/** A rectangle of cells on one sheet (0-based, inclusive). */
internal data class Area(val sheet: Int, val top: Int, val left: Int, val bottom: Int, val right: Int) {
    val isCell: Boolean get() = top == bottom && left == right
    fun contains(sheet: Int, row: Int, col: Int) = sheet == this.sheet && row in top..bottom && col in left..right
}

/** A parsed formula. */
internal sealed interface Expr {
    data class Lit(val value: CellValue) : Expr
    data class Ref(val area: Area) : Expr
    data class Neg(val operand: Expr) : Expr
    data class Percent(val operand: Expr) : Expr
    data class Binary(val op: String, val left: Expr, val right: Expr) : Expr
    data class Call(val name: String, val args: List<Expr>) : Expr
}

/** The formula is broken: Excel would refuse it. */
internal class FormulaSyntaxException : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** Valid, but beyond what DokuFlow calculates (defined names, tables, arrays, other workbooks...). */
internal class UnsupportedFormulaException : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/**
 * Parses a formula as stored in the file (English function names, "," between arguments, no
 * leading "="). [rowOffset]/[colOffset] move relative references, for cells that share a formula.
 */
internal class FormulaParser(
    private val text: String,
    private val sheet: Int,
    private val sheetIndex: (String) -> Int?,
    private val rowOffset: Int = 0,
    private val colOffset: Int = 0,
) {
    private var pos = 0

    fun parse(): Expr {
        if (text.isBlank()) throw FormulaSyntaxException()
        val e = comparison()
        skipSpaces()
        if (pos < text.length) {
            // A space between two references (intersection) or a spill "#": valid but not handled.
            if (text[pos] == ')' || text[pos] == ',') throw FormulaSyntaxException()
            throw UnsupportedFormulaException()
        }
        return e
    }

    private fun peek(): Char? = text.getOrNull(pos)

    private fun skipSpaces() {
        while (pos < text.length && (text[pos] == ' ' || text[pos] == '\n' || text[pos] == '\r' || text[pos] == '\t')) pos++
    }

    private fun comparison(): Expr {
        var left = concat()
        while (true) {
            skipSpaces()
            val op = when {
                text.startsWith("<=", pos) -> "<="
                text.startsWith(">=", pos) -> ">="
                text.startsWith("<>", pos) -> "<>"
                peek() == '<' -> "<"
                peek() == '>' -> ">"
                peek() == '=' -> "="
                else -> return left
            }
            pos += op.length
            left = Expr.Binary(op, left, concat())
        }
    }

    private fun concat(): Expr {
        var left = additive()
        while (true) {
            skipSpaces()
            if (peek() != '&') return left
            pos++
            left = Expr.Binary("&", left, additive())
        }
    }

    private fun additive(): Expr {
        var left = multiplicative()
        while (true) {
            skipSpaces()
            val c = peek()
            if (c != '+' && c != '-') return left
            pos++
            left = Expr.Binary(c.toString(), left, multiplicative())
        }
    }

    private fun multiplicative(): Expr {
        var left = power()
        while (true) {
            skipSpaces()
            val c = peek()
            if (c != '*' && c != '/') return left
            pos++
            left = Expr.Binary(c.toString(), left, power())
        }
    }

    private fun power(): Expr {
        var left = percent()
        while (true) {
            skipSpaces()
            if (peek() != '^') return left
            pos++
            left = Expr.Binary("^", left, percent())
        }
    }

    private fun percent(): Expr {
        var e = unary()
        while (true) {
            skipSpaces()
            if (peek() != '%') return e
            pos++
            e = Expr.Percent(e)
        }
    }

    /** Excel binds a leading minus tighter than "^": -2^2 is 4. */
    private fun unary(): Expr {
        skipSpaces()
        return when (peek()) {
            '-' -> {
                pos++
                Expr.Neg(unary())
            }
            '+' -> {
                pos++
                unary()
            }
            else -> primary()
        }
    }

    private fun primary(): Expr {
        skipSpaces()
        val c = peek() ?: throw FormulaSyntaxException()
        return when {
            c == '(' -> {
                pos++
                val e = comparison()
                skipSpaces()
                if (peek() != ')') throw FormulaSyntaxException()
                pos++
                e
            }
            c == '"' -> Expr.Lit(CellValue.Str(string()))
            c == '#' -> {
                val code = CellValue.ERRORS.firstOrNull { text.startsWith(it, pos, ignoreCase = true) }
                    ?: throw FormulaSyntaxException()
                pos += code.length
                Expr.Lit(CellValue.Err(code))
            }
            c.isDigit() || (c == '.' && text.getOrNull(pos + 1)?.isDigit() == true) -> number()
            c == '\'' -> {
                val name = quotedSheet()
                if (peek() != '!') throw FormulaSyntaxException()
                pos++
                reference(sheetIndex(name) ?: throw UnsupportedFormulaException())
            }
            c == '$' || c.isLetter() || c == '_' || c == '\\' -> word()
            c == '{' || c == '[' || c == '@' -> throw UnsupportedFormulaException()
            else -> throw FormulaSyntaxException()
        }
    }

    private fun string(): String {
        val out = StringBuilder()
        pos++ // opening quote
        while (true) {
            val c = peek() ?: throw FormulaSyntaxException()
            pos++
            if (c == '"') {
                if (peek() == '"') {
                    out.append('"')
                    pos++
                } else {
                    return out.toString()
                }
            } else {
                out.append(c)
            }
        }
    }

    private fun quotedSheet(): String {
        val out = StringBuilder()
        pos++
        while (true) {
            val c = peek() ?: throw FormulaSyntaxException()
            pos++
            if (c == '\'') {
                if (peek() == '\'') {
                    out.append('\'')
                    pos++
                } else {
                    return out.toString()
                }
            } else {
                out.append(c)
            }
        }
    }

    private fun number(): Expr {
        val match = numberPattern.matchAt(text, pos) ?: throw FormulaSyntaxException()
        pos = match.range.last + 1
        if (peek() == ':') throw UnsupportedFormulaException() // whole rows, e.g. 1:3
        val value = match.value.toDoubleOrNull() ?: throw FormulaSyntaxException()
        return Expr.Lit(CellValue.Num(value))
    }

    private fun word(): Expr {
        val start = pos
        while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] in "_.$\\?")) pos++
        val word = text.substring(start, pos)
        when (peek()) {
            '!' -> {
                pos++
                return reference(sheetIndex(word) ?: throw UnsupportedFormulaException())
            }
            '(' -> {
                pos++
                val name = word.uppercase(Locale.ROOT).removePrefix("_XLFN.").removePrefix("_XLWS.")
                return Expr.Call(name, arguments())
            }
        }
        val upper = word.uppercase(Locale.ROOT)
        if (upper == "TRUE" || upper == "FALSE") return Expr.Lit(CellValue.Bool(upper == "TRUE"))
        pos = start
        return reference(sheet)
    }

    private fun arguments(): List<Expr> {
        val args = ArrayList<Expr>()
        skipSpaces()
        if (peek() == ')') {
            pos++
            return args
        }
        while (true) {
            skipSpaces()
            args += if (peek() == ',' || peek() == ')') Expr.Lit(CellValue.Empty) else comparison()
            skipSpaces()
            when (peek()) {
                ',' -> pos++
                ')' -> {
                    pos++
                    return args
                }
                else -> throw FormulaSyntaxException()
            }
        }
    }

    /** A cell (A1, $B$2), a range (A1:C3) or whole columns (A:C) on [sheetIdx]. */
    private fun reference(sheetIdx: Int): Expr {
        val first = cellOrColumn() ?: throw UnsupportedFormulaException()
        if (peek() == ':') {
            pos++
            val second = cellOrColumn() ?: throw UnsupportedFormulaException()
            if ((first.row == null) != (second.row == null)) throw UnsupportedFormulaException()
            val top = first.row ?: 0
            val bottom = second.row ?: (MAX_ROW - 1)
            return Expr.Ref(
                Area(sheetIdx, minOf(top, bottom), minOf(first.col, second.col), maxOf(top, bottom), maxOf(first.col, second.col)),
            )
        }
        val row = first.row ?: throw UnsupportedFormulaException() // a lone column or a defined name
        return Expr.Ref(Area(sheetIdx, row, first.col, row, first.col))
    }

    private class Part(val col: Int, val row: Int?)

    private fun cellOrColumn(): Part? {
        val match = cellPattern.matchAt(text, pos) ?: return null
        val end = match.range.last + 1
        // "Tax2026x" or "abc(" are names, not references.
        val next = text.getOrNull(end)
        if (next != null && (next.isLetterOrDigit() || next == '_' || next == '.' || next == '(')) return null
        val (colAbs, letters, rowAbs, digits) = match.destructured
        if (digits.isEmpty() && peekAfter(end) != ':' && text.getOrNull(pos - 1) != ':') return null
        var col = columnIndex(letters)
        if (colAbs.isEmpty()) col += colOffset
        var row: Int? = digits.takeIf { it.isNotEmpty() }?.toIntOrNull()?.minus(1)
        if (row != null && rowAbs.isEmpty()) row += rowOffset
        if (col !in 0 until MAX_COL || (row != null && row !in 0 until MAX_ROW)) throw UnsupportedFormulaException()
        pos = end
        return Part(col, row)
    }

    private fun peekAfter(index: Int): Char? = text.getOrNull(index)

    companion object {
        const val MAX_ROW = 1_048_576
        const val MAX_COL = 16_384
        private val numberPattern = Regex("(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")
        private val cellPattern = Regex("(\\$?)([A-Za-z]{1,3})(\\$?)(\\d*)")

        fun columnIndex(letters: String): Int =
            letters.uppercase(Locale.ROOT).fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1
    }
}

/**
 * Calculates a parsed formula. [cell] gives a cell's current value; [loaded] says how far a sheet
 * is known (whole-column ranges stop there). Anything not handled throws
 * [UnsupportedFormulaException], so the caller can leave the result to a spreadsheet app.
 */
internal class FormulaEvaluator(
    private val cell: (sheet: Int, row: Int, col: Int) -> CellValue,
    private val loaded: (sheet: Int) -> LoadedArea,
) {
    /** The used part of a sheet; [complete] is false when the sheet was cut for size. */
    data class LoadedArea(val maxRow: Int, val maxCol: Int, val complete: Boolean)

    private class Fail(val code: String) : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    fun evaluate(e: Expr): CellValue {
        val v = try {
            value(e)
        } catch (f: Fail) {
            CellValue.Err(f.code)
        }
        return when {
            v == CellValue.Empty -> CellValue.Num(0.0)
            v is CellValue.Num && !v.value.isFinite() -> CellValue.Err(CellValue.NUM)
            v is CellValue.Num && v.value == 0.0 -> CellValue.Num(0.0) // no "-0"
            else -> v
        }
    }

    private fun value(e: Expr): CellValue = when (e) {
        is Expr.Lit -> e.value
        is Expr.Ref -> if (e.area.isCell) cell(e.area.sheet, e.area.top, e.area.left) else throw UnsupportedFormulaException()
        is Expr.Neg -> CellValue.Num(-num(value(e.operand)))
        is Expr.Percent -> CellValue.Num(num(value(e.operand)) / 100.0)
        is Expr.Binary -> binary(e)
        is Expr.Call -> call(e.name, e.args)
    }

    private fun binary(e: Expr.Binary): CellValue {
        val l = value(e.left)
        val r = value(e.right)
        return when (e.op) {
            "+" -> CellValue.Num(num(l) + num(r))
            "-" -> CellValue.Num(num(l) - num(r))
            "*" -> CellValue.Num(num(l) * num(r))
            "/" -> {
                val a = num(l)
                val b = num(r)
                if (b == 0.0) throw Fail(CellValue.DIV0)
                CellValue.Num(a / b)
            }
            "^" -> {
                val a = num(l)
                val b = num(r)
                if (a == 0.0 && b == 0.0) throw Fail(CellValue.NUM)
                val p = a.pow(b)
                if (p.isNaN()) throw Fail(CellValue.NUM)
                if (p.isInfinite()) throw Fail(if (a == 0.0) CellValue.DIV0 else CellValue.NUM)
                CellValue.Num(p)
            }
            "&" -> CellValue.Str(text(l) + text(r))
            else -> {
                if (l is CellValue.Err) throw Fail(l.code)
                if (r is CellValue.Err) throw Fail(r.code)
                val c = compare(l, r)
                CellValue.Bool(
                    when (e.op) {
                        "=" -> c == 0
                        "<>" -> c != 0
                        "<" -> c < 0
                        ">" -> c > 0
                        "<=" -> c <= 0
                        else -> c >= 0
                    },
                )
            }
        }
    }

    // region Coercion

    private fun num(v: CellValue): Double = when (v) {
        is CellValue.Num -> v.value
        is CellValue.Bool -> if (v.value) 1.0 else 0.0
        CellValue.Empty -> 0.0
        is CellValue.Str -> v.value.trim().takeIf { numberText.matches(it) }?.toDoubleOrNull() ?: throw Fail(CellValue.VALUE)
        is CellValue.Err -> throw Fail(v.code)
    }

    private fun text(v: CellValue): String = when (v) {
        is CellValue.Num -> generalText(v.value)
        is CellValue.Bool -> if (v.value) "TRUE" else "FALSE"
        CellValue.Empty -> ""
        is CellValue.Str -> v.value
        is CellValue.Err -> throw Fail(v.code)
    }

    private fun bool(v: CellValue): Boolean = when (v) {
        is CellValue.Bool -> v.value
        is CellValue.Num -> v.value != 0.0
        CellValue.Empty -> false
        is CellValue.Str -> when (v.value.trim().uppercase(Locale.ROOT)) {
            "TRUE" -> true
            "FALSE" -> false
            else -> throw Fail(CellValue.VALUE)
        }
        is CellValue.Err -> throw Fail(v.code)
    }

    /** Excel's order: numbers < text < logical values; text ignores case; empty matches 0, "" and FALSE. */
    private fun compare(a: CellValue, b: CellValue): Int {
        val x = if (a == CellValue.Empty) emptyLike(b) else a
        val y = if (b == CellValue.Empty) emptyLike(a) else b
        fun rank(v: CellValue) = when (v) {
            is CellValue.Num -> 0
            is CellValue.Str -> 1
            else -> 2
        }
        val rx = rank(x)
        val ry = rank(y)
        if (rx != ry) return rx.compareTo(ry)
        return when (x) {
            is CellValue.Num -> x.value.compareTo((y as CellValue.Num).value)
            is CellValue.Str -> x.value.lowercase(Locale.ROOT).compareTo((y as CellValue.Str).value.lowercase(Locale.ROOT))
            is CellValue.Bool -> x.value.compareTo((y as CellValue.Bool).value)
            else -> 0
        }
    }

    private fun emptyLike(other: CellValue): CellValue = when (other) {
        is CellValue.Str -> CellValue.Str("")
        is CellValue.Bool -> CellValue.Bool(false)
        else -> CellValue.Num(0.0)
    }

    // endregion

    // region Ranges

    /** The cells of [area], limited to the part of the sheet that holds data. */
    private inline fun forEachCell(area: Area, action: (row: Int, col: Int, value: CellValue) -> Unit) {
        val used = loaded(area.sheet)
        if (!used.complete && (area.bottom > used.maxRow || area.right > used.maxCol)) throw UnsupportedFormulaException()
        val bottom = minOf(area.bottom, used.maxRow)
        val right = minOf(area.right, used.maxCol)
        if ((bottom - area.top + 1).toLong() * (right - area.left + 1) > MAX_RANGE_CELLS) throw UnsupportedFormulaException()
        for (r in area.top..bottom) {
            for (c in area.left..right) action(r, c, cell(area.sheet, r, c))
        }
    }

    /** Numbers for SUM-like functions: references skip text and logical values, typed values are converted. */
    private fun numbers(args: List<Expr>, onError: (String) -> Unit = { throw Fail(it) }): List<Double> {
        val out = ArrayList<Double>()
        for (arg in args) {
            if (arg is Expr.Ref) {
                forEachCell(arg.area) { _, _, v ->
                    when (v) {
                        is CellValue.Num -> out += v.value
                        is CellValue.Err -> onError(v.code)
                        else -> Unit
                    }
                }
            } else {
                when (val v = value(arg)) {
                    CellValue.Empty -> Unit
                    is CellValue.Err -> onError(v.code)
                    else -> try {
                        out += num(v)
                    } catch (f: Fail) {
                        onError(f.code)
                    }
                }
            }
        }
        return out
    }

    // endregion

    // region Functions

    private fun arity(args: List<Expr>, min: Int, max: Int = min) {
        if (args.size < min || args.size > max) throw UnsupportedFormulaException()
    }

    private fun call(name: String, args: List<Expr>): CellValue = when (name) {
        "SUM" -> CellValue.Num(numbers(args).sum())
        "PRODUCT" -> numbers(args).let { CellValue.Num(if (it.isEmpty()) 0.0 else it.fold(1.0) { a, b -> a * b }) }
        "AVERAGE" -> numbers(args).let { if (it.isEmpty()) throw Fail(CellValue.DIV0) else CellValue.Num(it.sum() / it.size) }
        "MIN" -> CellValue.Num(numbers(args).minOrNull() ?: 0.0)
        "MAX" -> CellValue.Num(numbers(args).maxOrNull() ?: 0.0)
        "COUNT" -> CellValue.Num(numbers(args, onError = {}).size.toDouble())
        "COUNTA" -> {
            var n = 0
            for (arg in args) {
                if (arg is Expr.Ref) forEachCell(arg.area) { _, _, v -> if (v != CellValue.Empty) n++ } else n++
            }
            CellValue.Num(n.toDouble())
        }
        "COUNTBLANK" -> {
            arity(args, 1)
            val area = (args[0] as? Expr.Ref)?.area ?: throw UnsupportedFormulaException()
            var n = 0
            forEachCell(area) { _, _, v -> if (v == CellValue.Empty || v == CellValue.Str("")) n++ }
            // Rows and columns past the data are blank too.
            val used = loaded(area.sheet)
            val total = (area.bottom - area.top + 1).toLong() * (area.right - area.left + 1)
            val seen = (minOf(area.bottom, used.maxRow) - area.top + 1).coerceAtLeast(0).toLong() *
                (minOf(area.right, used.maxCol) - area.left + 1).coerceAtLeast(0)
            CellValue.Num((n + total - seen).toDouble())
        }
        "ROUND", "ROUNDUP", "ROUNDDOWN" -> {
            arity(args, 2)
            val x = num(value(args[0]))
            val digits = num(value(args[1])).toInt()
            val mode = when (name) {
                "ROUND" -> RoundingMode.HALF_UP
                "ROUNDUP" -> RoundingMode.UP
                else -> RoundingMode.DOWN
            }
            CellValue.Num(BigDecimal(x.toString()).setScale(digits, mode).toDouble())
        }
        "INT" -> {
            arity(args, 1)
            CellValue.Num(floor(num(value(args[0]))))
        }
        "ABS" -> {
            arity(args, 1)
            CellValue.Num(kotlin.math.abs(num(value(args[0]))))
        }
        "MOD" -> {
            arity(args, 2)
            val a = num(value(args[0]))
            val b = num(value(args[1]))
            if (b == 0.0) throw Fail(CellValue.DIV0)
            CellValue.Num(a - b * floor(a / b))
        }
        "POWER" -> {
            arity(args, 2)
            binary(Expr.Binary("^", args[0], args[1]))
        }
        "SQRT" -> {
            arity(args, 1)
            val a = num(value(args[0]))
            if (a < 0) throw Fail(CellValue.NUM)
            CellValue.Num(sqrt(a))
        }
        "IF" -> {
            arity(args, 1, 3)
            if (bool(value(args[0]))) {
                if (args.size > 1) value(args[1]) else CellValue.Bool(true)
            } else {
                if (args.size > 2) value(args[2]) else CellValue.Bool(false)
            }
        }
        "IFERROR" -> {
            arity(args, 2)
            val v = try {
                value(args[0])
            } catch (_: Fail) {
                null
            }
            if (v == null || v is CellValue.Err) value(args[1]) else v
        }
        "AND", "OR" -> {
            val values = ArrayList<Boolean>()
            for (arg in args) {
                if (arg is Expr.Ref) {
                    forEachCell(arg.area) { _, _, v ->
                        when (v) {
                            is CellValue.Bool -> values += v.value
                            is CellValue.Num -> values += v.value != 0.0
                            is CellValue.Err -> throw Fail(v.code)
                            else -> Unit
                        }
                    }
                } else {
                    values += bool(value(arg))
                }
            }
            if (values.isEmpty()) throw Fail(CellValue.VALUE)
            CellValue.Bool(if (name == "AND") values.all { it } else values.any { it })
        }
        "NOT" -> {
            arity(args, 1)
            CellValue.Bool(!bool(value(args[0])))
        }
        "CONCATENATE" -> CellValue.Str(args.joinToString("") { text(value(it)) })
        "CONCAT" -> CellValue.Str(
            buildString {
                for (arg in args) {
                    if (arg is Expr.Ref) forEachCell(arg.area) { _, _, v -> append(text(v)) } else append(text(value(arg)))
                }
            },
        )
        "LEN" -> {
            arity(args, 1)
            CellValue.Num(text(value(args[0])).length.toDouble())
        }
        "UPPER", "LOWER" -> {
            arity(args, 1)
            val t = text(value(args[0]))
            CellValue.Str(if (name == "UPPER") t.uppercase() else t.lowercase())
        }
        "TRIM" -> {
            arity(args, 1)
            CellValue.Str(text(value(args[0])).trim(' ').replace(Regex(" {2,}"), " "))
        }
        "LEFT", "RIGHT" -> {
            arity(args, 1, 2)
            val t = text(value(args[0]))
            val n = if (args.size > 1) num(value(args[1])).toInt() else 1
            if (n < 0) throw Fail(CellValue.VALUE)
            CellValue.Str(if (name == "LEFT") t.take(n) else t.takeLast(n))
        }
        "MID" -> {
            arity(args, 3)
            val t = text(value(args[0]))
            val start = num(value(args[1])).toInt()
            val n = num(value(args[2])).toInt()
            if (start < 1 || n < 0) throw Fail(CellValue.VALUE)
            CellValue.Str(if (start > t.length) "" else t.substring(start - 1, minOf(t.length, start - 1 + n)))
        }
        "SUMIF", "AVERAGEIF" -> {
            arity(args, 2, 3)
            val range = (args[0] as? Expr.Ref)?.area ?: throw UnsupportedFormulaException()
            val target = if (args.size > 2) (args[2] as? Expr.Ref)?.area ?: throw UnsupportedFormulaException() else range
            val test = criterion(value(args[1]))
            val picked = ArrayList<Double>()
            forEachCell(range) { r, c, v ->
                if (test(v)) {
                    val t = cell(target.sheet, target.top + (r - range.top), target.left + (c - range.left))
                    if (t is CellValue.Num) picked += t.value else if (t is CellValue.Err) throw Fail(t.code)
                }
            }
            if (name == "SUMIF") {
                CellValue.Num(picked.sum())
            } else {
                if (picked.isEmpty()) throw Fail(CellValue.DIV0) else CellValue.Num(picked.sum() / picked.size)
            }
        }
        "COUNTIF" -> {
            arity(args, 2)
            val range = (args[0] as? Expr.Ref)?.area ?: throw UnsupportedFormulaException()
            val test = criterion(value(args[1]))
            var n = 0
            forEachCell(range) { _, _, v -> if (test(v)) n++ }
            CellValue.Num(n.toDouble())
        }
        else -> throw UnsupportedFormulaException()
    }

    /** A SUMIF/COUNTIF condition such as 5, ">10", "<>done" or "app*". */
    private fun criterion(c: CellValue): (CellValue) -> Boolean {
        when (c) {
            is CellValue.Num -> return { it is CellValue.Num && it.value == c.value }
            is CellValue.Bool -> return { it is CellValue.Bool && it.value == c.value }
            is CellValue.Err -> throw Fail(c.code)
            CellValue.Empty -> return { it is CellValue.Num && it.value == 0.0 }
            is CellValue.Str -> Unit
        }
        val s = c.value
        val op = listOf("<=", ">=", "<>", "<", ">", "=").firstOrNull { s.startsWith(it) }
        val operand = if (op == null) s else s.substring(op.length)
        val operator = op ?: "="
        val number = operand.trim().takeIf { numberText.matches(it) }?.toDoubleOrNull()
        if (number != null) {
            return { v ->
                if (v is CellValue.Num) {
                    val d = v.value.compareTo(number)
                    when (operator) {
                        "=" -> d == 0
                        "<>" -> d != 0
                        "<" -> d < 0
                        ">" -> d > 0
                        "<=" -> d <= 0
                        else -> d >= 0
                    }
                } else {
                    operator == "<>"
                }
            }
        }
        if (operator == "=" || operator == "<>") {
            val pattern = wildcard(operand)
            val matches: (CellValue) -> Boolean = when {
                operand.isEmpty() -> { v -> v == CellValue.Empty || v == CellValue.Str("") }
                else -> { v -> v is CellValue.Str && pattern.matches(v.value) }
            }
            return if (operator == "=") matches else { v -> !matches(v) }
        }
        val lower = operand.lowercase(Locale.ROOT)
        return { v ->
            if (v is CellValue.Str) {
                val d = v.value.lowercase(Locale.ROOT).compareTo(lower)
                when (operator) {
                    "<" -> d < 0
                    ">" -> d > 0
                    "<=" -> d <= 0
                    else -> d >= 0
                }
            } else {
                false
            }
        }
    }

    private fun wildcard(pattern: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            when {
                ch == '~' && i + 1 < pattern.length -> {
                    sb.append(Regex.escape(pattern[i + 1].toString()))
                    i++
                }
                ch == '*' -> sb.append(".*")
                ch == '?' -> sb.append('.')
                else -> sb.append(Regex.escape(ch.toString()))
            }
            i++
        }
        return Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }

    // endregion

    companion object {
        private const val MAX_RANGE_CELLS = 2_000_000L
        private val numberText = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")

        /** A number as Excel turns it into text: up to 15 significant digits. */
        fun generalText(d: Double): String {
            if (d == 0.0) return "0"
            val bd = BigDecimal(d).round(MathContext(15)).stripTrailingZeros()
            val abs = bd.abs()
            return if (abs >= BigDecimal("1E15") || abs < BigDecimal("1E-9")) bd.toString() else bd.toPlainString()
        }

        /** The number as it goes into a cell's <v> element. */
        fun storedNumber(d: Double): String = when {
            d == 0.0 -> "0"
            d == floor(d) && kotlin.math.abs(d) < 1e15 -> d.toLong().toString()
            else -> BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
        }
    }
}

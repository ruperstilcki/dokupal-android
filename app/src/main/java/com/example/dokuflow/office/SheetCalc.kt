package com.example.dokuflow.office

import java.util.Locale

/** A formula cell's new result after an edit. */
sealed interface FormulaResult {
    data class Value(val value: CellValue) : FormulaResult

    /** Beyond what DokuFlow calculates: the saved result is dropped so the spreadsheet app works it out. */
    data object Unknown : FormulaResult
}

/**
 * Recalculates the formulas that depend on edited cells, across the loaded sheets, so totals
 * update while editing and the saved copy carries correct results (LibreOffice and many viewers
 * show saved results without recalculating). Formulas it can't read keep their saved result;
 * Excel still recalculates everything when it opens the copy.
 */
internal class WorkbookCalc(private val sheets: List<EditableSheet>) {

    private class Formula(val expr: Expr, val refs: List<Area>)

    private val byName = sheets.withIndex().associate { (i, s) -> s.name.lowercase(Locale.ROOT) to i }
    private val sheetIndex: (String) -> Int? = { byName[it.lowercase(Locale.ROOT)] }

    /** Parsed formulas by cell id ([id]). */
    private val formulas = HashMap<Long, Formula>()
    private val cellDependents = HashMap<Long, MutableList<Long>>()
    private val rangeDependents = ArrayList<Pair<Area, Long>>()

    /** False for huge workbooks, where only typed formulas are checked. */
    private val tracking: Boolean

    init {
        var count = 0
        outer@ for ((si, sheet) in sheets.withIndex()) {
            for ((key, cell) in sheet.cells) {
                if (!cell.calculated || cell.opaqueFormula) continue
                if (++count > MAX_FORMULAS) break@outer
                val formula = parse(sheet, si, key, cell) ?: continue
                val id = id(si, key)
                formulas[id] = formula
                for (area in formula.refs) {
                    if (area.isCell) {
                        cellDependents.getOrPut(id(area.sheet, SheetGrid.key(area.top, area.left))) { ArrayList(2) } += id
                    } else {
                        rangeDependents += area to id
                    }
                }
            }
        }
        tracking = count <= MAX_FORMULAS
    }

    private fun parse(sheet: EditableSheet, si: Int, key: Long, cell: EditableCell): Formula? {
        val row = (key shr 20).toInt()
        val col = (key and 0xFFFFF).toInt()
        val (text, dr, dc) = when {
            cell.formula != null -> Triple(cell.formula, 0, 0)
            cell.sharedIndex != null -> {
                val master = sheet.sharedFormulas[cell.sharedIndex] ?: return null
                Triple(master.text, row - master.row, col - master.col)
            }
            else -> return null
        }
        return parseText(text, si, dr, dc)
    }

    private fun parseText(text: String, sheet: Int, dr: Int = 0, dc: Int = 0): Formula? = try {
        val expr = FormulaParser(text, sheet, sheetIndex, dr, dc).parse()
        Formula(expr, ArrayList<Area>().also { collectRefs(expr, it) })
    } catch (_: RuntimeException) {
        null
    }

    /** False when [expression] is broken in a way Excel would reject ("=SUM(A1", "=1+"). */
    fun isValid(expression: String, sheet: Int): Boolean = try {
        FormulaParser(expression, sheet, sheetIndex).parse()
        true
    } catch (_: FormulaSyntaxException) {
        false
    } catch (_: RuntimeException) {
        true
    }

    /** New results for formula cells, per sheet index: typed formulas and those that changed. */
    fun recalculate(edits: Map<Int, Map<Long, CellEdit>>): Map<Int, Map<Long, FormulaResult>> {
        val changed = HashMap<Long, CellEdit>()
        for ((si, cells) in edits) for ((key, edit) in cells) changed[id(si, key)] = edit
        if (changed.isEmpty()) return emptyMap()

        val nodes = HashMap<Long, Formula>()
        val unparsed = HashSet<Long>()
        for ((id, edit) in changed) {
            if (edit !is CellEdit.Formula) continue
            val formula = parseText(edit.expression, sheetOf(id))
            if (formula == null) unparsed += id else nodes[id] = formula
        }
        // Formulas that depend on a changed cell, directly or through other formulas.
        val dirty = LinkedHashSet<Long>()
        if (tracking) {
            val queue = ArrayDeque(changed.keys)
            while (queue.isNotEmpty() && dirty.size < MAX_DIRTY) {
                val cell = queue.removeFirst()
                forEachDependent(cell) { f -> if (f !in changed && dirty.add(f)) queue.addLast(f) }
            }
            for (id in dirty) nodes[id] = formulas.getValue(id)
        }

        val results = HashMap<Long, FormulaResult>()
        for (id in unparsed) results[id] = FormulaResult.Unknown
        val loaded = sheets.mapIndexed { si, sheet ->
            var maxRow = sheet.maxRow
            var maxCol = sheet.maxCol
            for (key in edits[si]?.keys.orEmpty()) {
                maxRow = maxOf(maxRow, (key shr 20).toInt())
                maxCol = maxOf(maxCol, (key and 0xFFFFF).toInt())
            }
            FormulaEvaluator.LoadedArea(maxRow, maxCol, !sheet.truncated)
        }
        val evaluator = FormulaEvaluator(
            cell = { s, r, c ->
                val id = id(s, SheetGrid.key(r, c))
                val edit = changed[id]
                when {
                    id in nodes -> when (val res = results[id]) {
                        is FormulaResult.Value -> res.value
                        else -> throw UnsupportedFormulaException()
                    }
                    edit is CellEdit.Formula -> throw UnsupportedFormulaException()
                    edit != null -> edit.value()
                    else -> sheets.getOrNull(s)?.cells?.get(SheetGrid.key(r, c))?.value ?: CellValue.Empty
                }
            },
            loaded = { s -> loaded.getOrNull(s) ?: throw UnsupportedFormulaException() },
        )

        // Calculate in dependency order; what is left over sits in a circle.
        val waitingOn = HashMap<Long, Int>()
        val next = HashMap<Long, MutableList<Long>>()
        for ((id, formula) in nodes) {
            val before = precedents(formula, nodes)
            waitingOn[id] = before.size
            for (p in before) next.getOrPut(p) { ArrayList(2) } += id
        }
        val ready = ArrayDeque(waitingOn.filterValues { it == 0 }.keys)
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            results[id] = try {
                FormulaResult.Value(evaluator.evaluate(nodes.getValue(id).expr))
            } catch (_: RuntimeException) {
                FormulaResult.Unknown
            }
            for (d in next[id].orEmpty()) {
                val left = waitingOn.getValue(d) - 1
                waitingOn[d] = left
                if (left == 0) ready.addLast(d)
            }
        }
        for (id in nodes.keys) results.putIfAbsent(id, FormulaResult.Unknown)

        val out = HashMap<Int, HashMap<Long, FormulaResult>>()
        for ((id, result) in results) {
            val si = sheetOf(id)
            val key = keyOf(id)
            if (id !in changed) {
                // Keep formulas whose result did not change as they are.
                val saved = sheets[si].cells[key]?.value
                if (result is FormulaResult.Value && saved != null && same(saved, result.value)) continue
            }
            out.getOrPut(si) { HashMap() }[key] = result
        }
        return out
    }

    private inline fun forEachDependent(cell: Long, action: (Long) -> Unit) {
        cellDependents[cell]?.forEach(action)
        if (rangeDependents.isEmpty()) return
        val s = sheetOf(cell)
        val key = keyOf(cell)
        val row = (key shr 20).toInt()
        val col = (key and 0xFFFFF).toInt()
        for ((area, f) in rangeDependents) if (area.contains(s, row, col)) action(f)
    }

    /** The formulas among [nodes] that [formula] reads. */
    private fun precedents(formula: Formula, nodes: Map<Long, Formula>): Set<Long> {
        val out = HashSet<Long>()
        for (area in formula.refs) {
            val cells = (area.bottom - area.top + 1).toLong() * (area.right - area.left + 1)
            if (cells <= nodes.size) {
                for (r in area.top..area.bottom) for (c in area.left..area.right) {
                    val id = id(area.sheet, SheetGrid.key(r, c))
                    if (id in nodes) out += id
                }
            } else {
                for (id in nodes.keys) {
                    val key = keyOf(id)
                    if (area.contains(sheetOf(id), (key shr 20).toInt(), (key and 0xFFFFF).toInt())) out += id
                }
            }
        }
        return out
    }

    private fun collectRefs(e: Expr, out: MutableList<Area>) {
        when (e) {
            is Expr.Ref -> out += e.area
            is Expr.Neg -> collectRefs(e.operand, out)
            is Expr.Percent -> collectRefs(e.operand, out)
            is Expr.Binary -> {
                collectRefs(e.left, out)
                collectRefs(e.right, out)
            }
            is Expr.Call -> e.args.forEach { collectRefs(it, out) }
            is Expr.Lit -> Unit
        }
    }

    private fun CellEdit.value(): CellValue = when (this) {
        is CellEdit.Text -> CellValue.Str(value)
        is CellEdit.Number -> CellValue.Num(value.toDouble())
        CellEdit.Clear -> CellValue.Empty
        is CellEdit.Formula -> throw UnsupportedFormulaException()
    }

    private fun same(a: CellValue, b: CellValue): Boolean =
        if (a is CellValue.Num && b is CellValue.Num) {
            kotlin.math.abs(a.value - b.value) <= 1e-12 * maxOf(1.0, kotlin.math.abs(a.value))
        } else {
            a == b
        }

    private companion object {
        const val MAX_FORMULAS = 100_000
        const val MAX_DIRTY = 100_000

        fun id(sheet: Int, key: Long): Long = (sheet.toLong() shl 42) or key
        fun sheetOf(id: Long): Int = (id ushr 42).toInt()
        fun keyOf(id: Long): Long = id and ((1L shl 42) - 1)
    }
}

/** [value] as the sheet shows it in a cell with [format]. */
internal fun EditableSheet.formatValue(value: CellValue, format: CellNumberFormat?, locale: Locale): String = when (value) {
    is CellValue.Num -> NumberFormats.format(value.value, format?.id ?: 0, format?.code, date1904, locale)
    is CellValue.Str -> value.value
    is CellValue.Bool -> if (value.value) "TRUE" else "FALSE"
    is CellValue.Err -> value.code
    CellValue.Empty -> ""
}

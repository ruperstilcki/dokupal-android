package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulaEngineTest {

    private fun key(ref: String): Long = SheetGrid.parseReference(ref)!!.let { (row, col) -> SheetGrid.key(row, col) }

    /** One sheet "Main" with the given values; formulas are evaluated against them. */
    private fun eval(formula: String, vararg cells: Pair<String, CellValue>): CellValue {
        val values = cells.associate { (ref, v) -> SheetGrid.parseReference(ref)!! to v }
        val maxRow = values.keys.maxOfOrNull { it.first } ?: -1
        val maxCol = values.keys.maxOfOrNull { it.second } ?: -1
        val expr = FormulaParser(formula, 0, { if (it.equals("Main", true)) 0 else null }).parse()
        return FormulaEvaluator(
            cell = { _, r, c -> values[r to c] ?: CellValue.Empty },
            loaded = { FormulaEvaluator.LoadedArea(maxRow, maxCol, true) },
        ).evaluate(expr)
    }

    private fun num(v: Double) = CellValue.Num(v)
    private fun str(v: String) = CellValue.Str(v)

    @Test
    fun `operators follow excel precedence`() {
        assertEquals(num(7.0), eval("1+2*3"))
        assertEquals(num(4.0), eval("-2^2"))
        assertEquals(num(64.0), eval("2^3^2"))
        assertEquals(num(0.25), eval("50%/2"))
        assertEquals(num(9.0), eval("(1+2)*3"))
        assertEquals(str("a3"), eval("\"a\"&1+2"))
        assertEquals(CellValue.Bool(true), eval("1+1=2"))
        assertEquals(CellValue.Bool(true), eval("\"abc\"=\"ABC\""))
        assertEquals(CellValue.Bool(true), eval("\"x\">5"))
        assertEquals(str("say \"hi\""), eval("\"say \"\"hi\"\"\""))
    }

    @Test
    fun `references, empty cells and errors`() {
        val cells = arrayOf("A1" to num(4.5), "A2" to num(10.0), "B1" to str("12"), "B2" to str("abc"), "C1" to CellValue.Err("#N/A"))
        assertEquals(num(45.0), eval("A1*A2", *cells))
        assertEquals(num(45.0), eval("\$A\$1*\$A2", *cells))
        assertEquals(num(16.5), eval("A1+B1", *cells))
        assertEquals(CellValue.Err("#VALUE!"), eval("A1+B2", *cells))
        assertEquals(CellValue.Err("#DIV/0!"), eval("A1/Z9", *cells))
        assertEquals(CellValue.Err("#N/A"), eval("C1*2", *cells))
        assertEquals(num(0.0), eval("Z9", *cells))
        assertEquals(num(4.5), eval("Main!A1", *cells))
        assertEquals(num(4.5), eval("'Main'!A1", *cells))
    }

    @Test
    fun `aggregates skip text in ranges`() {
        val cells = arrayOf("A1" to num(1.0), "A2" to str("x"), "A3" to num(3.0), "A4" to CellValue.Bool(true), "B1" to num(10.0))
        assertEquals(num(4.0), eval("SUM(A1:A4)", *cells))
        assertEquals(num(14.0), eval("SUM(A1:B4)", *cells))
        assertEquals(num(14.0), eval("SUM(A:B)", *cells))
        assertEquals(num(2.0), eval("AVERAGE(A1:A4)", *cells))
        assertEquals(num(3.0), eval("MAX(A1:A4)", *cells))
        assertEquals(num(1.0), eval("MIN(A1:A4)", *cells))
        assertEquals(num(2.0), eval("COUNT(A1:A4)", *cells))
        assertEquals(num(4.0), eval("COUNTA(A1:A4)", *cells))
        assertEquals(num(1.0), eval("COUNTBLANK(A1:A5)", *cells))
        assertEquals(num(6.0), eval("SUM(A1,2,\"3\")", *cells))
        assertEquals(CellValue.Err("#DIV/0!"), eval("AVERAGE(C1:C3)", *cells))
        assertEquals(num(3.0), eval("PRODUCT(A1:A3)", *cells))
    }

    @Test
    fun `logic, rounding and text functions`() {
        val cells = arrayOf("A1" to num(2.675), "A2" to num(-2.5), "B1" to str("  Hello   World "))
        assertEquals(num(2.68), eval("ROUND(A1,2)", *cells))
        assertEquals(num(-3.0), eval("ROUND(A2,0)", *cells))
        assertEquals(num(1200.0), eval("ROUND(1234,-2)", *cells))
        assertEquals(num(2.7), eval("ROUNDUP(A1,1)", *cells))
        assertEquals(num(2.6), eval("ROUNDDOWN(A1,1)", *cells))
        assertEquals(num(-3.0), eval("INT(A2)", *cells))
        assertEquals(num(1.0), eval("MOD(-3,2)", *cells))
        assertEquals(str("big"), eval("IF(A1>2,\"big\",\"small\")", *cells))
        assertEquals(CellValue.Bool(false), eval("IF(A1>5,\"big\")", *cells))
        assertEquals(num(0.0), eval("IFERROR(1/0,0)", *cells))
        assertEquals(CellValue.Bool(true), eval("AND(A1>2,NOT(A2>0))", *cells))
        assertEquals(CellValue.Bool(true), eval("OR(FALSE,A1)", *cells))
        assertEquals(str("Hello World"), eval("TRIM(B1)", *cells))
        assertEquals(str("HEL"), eval("UPPER(LEFT(TRIM(B1),3))", *cells))
        assertEquals(str("World"), eval("MID(TRIM(B1),7,10)", *cells))
        assertEquals(num(5.0), eval("LEN(RIGHT(TRIM(B1),5))", *cells))
        assertEquals(str("2.675-2.5"), eval("CONCATENATE(A1,A2)", *cells))
        assertEquals(str("0.333333333333333"), eval("1/3&\"\"", *cells))
        assertEquals(str("ab"), eval("_xlfn.CONCAT(\"a\",\"b\")", *cells))
    }

    @Test
    fun `conditional sums and counts`() {
        val cells = arrayOf(
            "A1" to str("Food"), "B1" to num(10.0),
            "A2" to str("Rent"), "B2" to num(300.0),
            "A3" to str("food"), "B3" to num(5.0),
            "A4" to str("Fuel"), "B4" to num(40.0),
        )
        assertEquals(num(15.0), eval("SUMIF(A1:A4,\"food\",B1:B4)", *cells))
        assertEquals(num(55.0), eval("SUMIF(A1:A4,\"F*\",B1:B4)", *cells))
        assertEquals(num(340.0), eval("SUMIF(B1:B4,\">=40\")", *cells))
        assertEquals(num(3.0), eval("COUNTIF(A1:A4,\"<>Rent\")", *cells))
        assertEquals(num(2.0), eval("COUNTIF(B1:B4,\"<20\")", *cells))
        assertEquals(num(7.5), eval("AVERAGEIF(A1:A4,\"food\",B1:B4)", *cells))
    }

    @Test
    fun `broken formulas are told apart from ones beyond the engine`() {
        for (broken in listOf("SUM(A1", "1+", "(1))", "\"open", "A1,B1", "")) {
            try {
                FormulaParser(broken, 0, { null }).parse()
                throw AssertionError("parsed $broken")
            } catch (_: FormulaSyntaxException) {
            }
        }
        for (unsupported in listOf("Rate*2", "Table1[Amount]", "{1,2,3}", "Other!A1", "SUM(1:3)")) {
            try {
                FormulaParser(unsupported, 0, { null }).parse()
                throw AssertionError("parsed $unsupported")
            } catch (_: UnsupportedFormulaException) {
            }
        }
        // Parses fine; the function is simply not calculated.
        val vlookup = FormulaParser("VLOOKUP(A1,B1:C9,2,FALSE)", 0, { null }).parse()
        assertTrue(vlookup is Expr.Call)
    }

    @Test
    fun `shared formulas move relative references only`() {
        val expr = FormulaParser("B2*\$C\$1+B\$2", 0, { null }, rowOffset = 2, colOffset = 1).parse()
        val refs = ArrayList<Area>()
        fun collect(e: Expr) {
            when (e) {
                is Expr.Ref -> refs += e.area
                is Expr.Binary -> {
                    collect(e.left)
                    collect(e.right)
                }
                else -> Unit
            }
        }
        collect(expr)
        assertEquals(listOf(Area(0, 3, 2, 3, 2), Area(0, 0, 2, 0, 2), Area(0, 1, 2, 1, 2)), refs)
    }

    @Test
    fun `typed formulas are tidied for the file`() {
        assertEquals("SUM(C2:C4)*B3", FormulaText.normalize("sum(c2:c4)*b3"))
        assertEquals("IF(A1>0,TRUE,\"no; way\")", FormulaText.normalize("if(a1>0;true;\"no; way\")"))
        assertEquals("'my sheet a1'!B2+SUM(A:C)", FormulaText.normalize("'my sheet a1'!b2+sum(a:c)"))
        assertEquals("_xlfn.XLOOKUP(A1,B:B,C:C)", FormulaText.toFile("xlookup(a1,b:b,c:c)"))
        assertEquals("LOG10(\$A\$1)", FormulaText.normalize("log10(\$a\$1)"))
    }

    // region Workbook recalculation

    private fun cell(value: CellValue, formula: String? = null, shared: Int? = null) = EditableCell(
        display = (value as? CellValue.Num)?.value?.let { FormulaEvaluator.generalText(it) } ?: (value as? CellValue.Str)?.value.orEmpty(),
        input = formula?.let { "=$it" } ?: "",
        isNumber = value is CellValue.Num,
        alignEnd = value is CellValue.Num,
        formula = formula,
        calculated = formula != null || shared != null,
        value = value,
        sharedIndex = shared,
    )

    private fun sheet(name: String, vararg cells: Pair<String, EditableCell>, shared: Map<Int, SharedFormula> = emptyMap()): EditableSheet {
        val map = cells.associate { (ref, c) -> key(ref) to c }
        return EditableSheet(
            name, "xl/worksheets/$name.xml", map,
            maxRow = map.keys.maxOf { (it shr 20).toInt() },
            maxCol = map.keys.maxOf { (it and 0xFFFFF).toInt() },
            columnWidths = emptyMap(), locked = emptyMap(), truncated = false, sharedFormulas = shared,
        )
    }

    @Test
    fun `edits flow through formulas and sheets`() {
        val budget = sheet(
            "Budget",
            "B2" to cell(num(4.5)), "C2" to cell(num(10.0)), "D2" to cell(num(45.0), "B2*C2"),
            "B3" to cell(num(22.0)), "C3" to cell(num(2.0)), "D3" to cell(num(44.0), "B3*C3"),
            "D4" to cell(num(89.0), "SUM(D2:D3)"),
            "E4" to cell(CellValue.Bool(true), "D4>0"),
            "F4" to cell(str("x"), "VLOOKUP(1,A1:B2,2)"),
            "G4" to cell(num(5.0), "C2/2"),
        )
        val summary = sheet("Summary", "A1" to cell(num(89.0), "Budget!D4*1"), "A2" to cell(num(1.0), "A1/A1"))
        val calc = WorkbookCalc(listOf(budget, summary))

        val results = calc.recalculate(mapOf(0 to mapOf(key("B3") to CellEdit.Number("25"))))
        assertEquals(FormulaResult.Value(num(50.0)), results[0]!![key("D3")])
        assertEquals(FormulaResult.Value(num(95.0)), results[0]!![key("D4")])
        assertEquals(FormulaResult.Value(num(95.0)), results[1]!![key("A1")])
        // Unchanged results (still TRUE, still 1) and formulas that don't depend on B3 are left alone.
        assertNull(results[0]!![key("E4")])
        assertNull(results[1]!![key("A2")])
        assertNull(results[0]!![key("G4")])
        assertNull(results[0]!![key("F4")])

        // A formula the engine can't calculate, depending on an edit, is left to the spreadsheet app.
        val lookup = calc.recalculate(mapOf(0 to mapOf(key("B2") to CellEdit.Number("1"))))
        assertEquals(FormulaResult.Unknown, lookup[0]!![key("F4")])
        assertEquals(FormulaResult.Value(num(10.0)), lookup[0]!![key("D2")])

        // A typed formula is calculated too, and so is what reads it.
        val typed = calc.recalculate(mapOf(0 to mapOf(key("D2") to CellEdit.Formula("B2*C2*2"))))
        assertEquals(FormulaResult.Value(num(90.0)), typed[0]!![key("D2")])
        assertEquals(FormulaResult.Value(num(134.0)), typed[0]!![key("D4")])
    }

    @Test
    fun `shared formulas and circles`() {
        val s = sheet(
            "S",
            "A1" to cell(num(1.0)), "A2" to cell(num(2.0)), "A3" to cell(num(3.0)),
            "B1" to cell(num(2.0), "A1*2", shared = 0),
            "B2" to cell(num(4.0), shared = 0),
            "B3" to cell(num(6.0), shared = 0),
            "C1" to cell(num(0.0), "C2+A1"),
            "C2" to cell(num(0.0), "C1+A1"),
            shared = mapOf(0 to SharedFormula(0, 1, "A1*2")),
        )
        val calc = WorkbookCalc(listOf(s))
        val results = calc.recalculate(mapOf(0 to mapOf(key("A3") to CellEdit.Number("10"), key("A1") to CellEdit.Number("5"))))
        assertEquals(FormulaResult.Value(num(20.0)), results[0]!![key("B3")])
        assertEquals(FormulaResult.Value(num(10.0)), results[0]!![key("B1")])
        assertNull(results[0]!![key("B2")])
        assertEquals(FormulaResult.Unknown, results[0]!![key("C1")])
        assertEquals(FormulaResult.Unknown, results[0]!![key("C2")])
        assertFalse(calc.isValid("SUM(A1", 0))
        assertTrue(calc.isValid("VLOOKUP(A1,B:C,2,0)", 0))
    }

    @Test
    fun `saved results replace only the value of formula cells`() {
        val xml = """<worksheet xmlns="x"><sheetData><row r="1">""" +
            """<c r="A1" s="1"><f t="shared" ref="A1:A2" si="0">B1*2</f><v>4</v></c>""" +
            """<c r="B1" t="str"><f>"a"&amp;C1</f><v>a</v></c>""" +
            """<c r="C1"><f>X1</f><v>1</v></c>""" +
            """</row></sheetData></worksheet>"""
        val out = SheetXmlPatcher.patch(
            xml,
            edits = emptyMap(),
            results = mapOf(
                key("A1") to FormulaResult.Value(num(10.5)),
                key("B1") to FormulaResult.Value(str("a<b")),
                key("C1") to FormulaResult.Unknown,
            ),
        )
        assertTrue(out, out.contains("""<c r="A1" s="1"><f t="shared" ref="A1:A2" si="0">B1*2</f><v>10.5</v></c>"""))
        assertTrue(out, out.contains("""<c r="B1" t="str"><f>"a"&amp;C1</f><v>a&lt;b</v></c>"""))
        assertTrue(out, out.contains("""<c r="C1"><f>X1</f></c>"""))
    }

    // endregion
}

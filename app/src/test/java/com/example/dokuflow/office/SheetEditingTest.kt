package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

class SheetEditingTest {

    private val x = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private val r = OFFICE_DOC_REL

    @Before
    fun setUp() = useJvmXmlParser()

    private fun key(ref: String): Long = SheetGrid.parseReference(ref)!!.let { (row, col) -> SheetGrid.key(row, col) }

    private fun edits(vararg pairs: Pair<String, CellEdit>): Map<Long, CellEdit> = pairs.associate { (ref, e) -> key(ref) to e }

    // region Input

    @Test
    fun `typed input becomes text, number, formula or clear`() {
        assertEquals(CellEdit.Clear, CellEdit.parse("   "))
        assertEquals(CellEdit.Number("42"), CellEdit.parse(" 42 "))
        assertEquals(CellEdit.Number("-12.5"), CellEdit.parse("-12,50"))
        assertEquals(CellEdit.Number("0.25"), CellEdit.parse(".25"))
        assertEquals(CellEdit.Number("1500"), CellEdit.parse("1.5e3"))
        assertEquals(CellEdit.Number("0"), CellEdit.parse("-0"))
        assertEquals(CellEdit.Number("0.5"), CellEdit.parse("0.5"))
        assertEquals(CellEdit.Formula("SUM(A1:A3)"), CellEdit.parse("= SUM(A1:A3)"))
        assertEquals(CellEdit.Text("="), CellEdit.parse("="))
        // Codes and phone numbers keep their leading zero; group separators are not numbers.
        assertEquals(CellEdit.Text("0641234567"), CellEdit.parse("0641234567"))
        assertEquals(CellEdit.Text("1,234.50"), CellEdit.parse("1,234.50"))
        assertEquals(CellEdit.Text("12 kg"), CellEdit.parse("12 kg"))
        assertEquals(CellEdit.MAX_TEXT, (CellEdit.parse("a".repeat(40_000)) as CellEdit.Text).value.length)
    }

    @Test
    fun `formulas get upper case names and the prefix newer functions need`() {
        assertEquals("SUM(A1:A3)", FormulaText.toFile("sum(A1:A3)"))
        assertEquals("_xlfn.XLOOKUP(B2,A:A,C:C)", FormulaText.toFile("xlookup(B2,A:A,C:C)"))
        assertEquals("_xlfn.IFNA(VLOOKUP(1,A1:B2,2,FALSE),\"none\")", FormulaText.toFile("IFNA(VLOOKUP(1,A1:B2,2,FALSE),\"none\")"))
        // Already prefixed, inside quotes, or a sheet name: unchanged.
        assertEquals("_xlfn.CONCAT(A1,\"concat(x)\")", FormulaText.toFile("_xlfn.CONCAT(A1,\"concat(x)\")"))
        assertEquals("Data!A1*2", FormulaText.toFile("Data!A1*2"))
        assertEquals("\"say \"\"hi(\"\"\"&UPPER(A1)", FormulaText.toFile("\"say \"\"hi(\"\"\"&upper(A1)"))
        assertEquals("_xlfn.STDEV.S(A1:A9)+LOG10(B1)", FormulaText.toFile("stdev.s(A1:A9)+log10(B1)"))
    }

    // endregion

    // region Sheet XML

    @Test
    fun `editing a cell keeps its style and replaces its type`() {
        val xml = """<worksheet xmlns="$x"><dimension ref="A1:B2"/><sheetData>""" +
            """<row r="1" spans="1:2"><c r="A1" s="3" t="s"><v>0</v></c><c r="B1"><v>5</v></c></row>""" +
            """<row r="2"><c r="A2"><v>1</v></c></row></sheetData></worksheet>"""
        val out = SheetXmlPatcher.patch(xml, edits("A1" to CellEdit.Text("Tom & <Jerry>"), "B1" to CellEdit.Number("7.5")))
        assertTrue(out, out.contains("""<row r="1"><c r="A1" s="3" t="inlineStr"><is><t xml:space="preserve">Tom &amp; &lt;Jerry&gt;</t></is></c><c r="B1"><v>7.5</v></c></row>"""))
        assertTrue(out.contains("""<row r="2"><c r="A2"><v>1</v></c></row>"""))
        assertTrue(out.contains("""<dimension ref="A1:B2"/>"""))
    }

    @Test
    fun `new cells and rows go in order and widen the dimension`() {
        val xml = """<worksheet xmlns="$x"><dimension ref="B2:C4"/><sheetData>""" +
            """<row r="2"><c r="C2"><v>1</v></c></row><row r="4"><c r="B4"><v>2</v></c></row></sheetData></worksheet>"""
        val out = SheetXmlPatcher.patch(
            xml,
            edits(
                "A2" to CellEdit.Number("10"),
                "D2" to CellEdit.Formula("C2*2"),
                "A3" to CellEdit.Text("new"),
                "E6" to CellEdit.Number("3"),
                "A1" to CellEdit.Number("0"),
            ),
        )
        val expected = """<row r="1"><c r="A1"><v>0</v></c></row>""" +
            """<row r="2"><c r="A2"><v>10</v></c><c r="C2"><v>1</v></c><c r="D2"><f>C2*2</f></c></row>""" +
            """<row r="3"><c r="A3" t="inlineStr"><is><t xml:space="preserve">new</t></is></c></row>""" +
            """<row r="4"><c r="B4"><v>2</v></c></row>""" +
            """<row r="6"><c r="E6"><v>3</v></c></row>"""
        assertTrue(out, out.contains("<sheetData>$expected</sheetData>"))
        assertTrue(out, out.contains("""<dimension ref="A1:E6"/>"""))
    }

    @Test
    fun `rows and cells without numbers get explicit ones`() {
        val xml = """<worksheet xmlns="$x"><sheetData><row><c><v>1</v></c><c><v>2</v></c></row><row><c><v>3</v></c></row></sheetData></worksheet>"""
        val out = SheetXmlPatcher.patch(xml, edits("B1" to CellEdit.Number("20"), "C3" to CellEdit.Number("9")))
        assertTrue(
            out,
            out.contains(
                """<row r="1"><c r="A1"><v>1</v></c><c r="B1"><v>20</v></c></row>""" +
                    """<row r="2"><c><v>3</v></c></row><row r="3"><c r="C3"><v>9</v></c></row>""",
            ),
        )
    }

    @Test
    fun `empty sheet, prefixed namespace and cleared cells`() {
        val empty = SheetXmlPatcher.patch("""<worksheet xmlns="$x"><sheetData/></worksheet>""", edits("B2" to CellEdit.Text("hi")))
        assertTrue(empty, empty.contains("""<sheetData><row r="2"><c r="B2" t="inlineStr"><is><t xml:space="preserve">hi</t></is></c></row></sheetData>"""))

        val prefixed = """<x:worksheet xmlns:x="$x"><x:sheetData><x:row r="1"><x:c r="A1" s="2"><x:v>1</x:v></x:c><x:c r="B1"><x:v>2</x:v></x:c></x:row></x:sheetData></x:worksheet>"""
        val cleared = SheetXmlPatcher.patch(prefixed, edits("A1" to CellEdit.Clear, "B1" to CellEdit.Clear, "C1" to CellEdit.Number("4")))
        // A styled cell stays (empty) so its formatting survives; an unstyled one disappears.
        assertTrue(cleared, cleared.contains("""<x:row r="1"><x:c r="A1" s="2"/><x:c r="C1"><x:v>4</x:v></x:c></x:row>"""))
    }

    @Test
    fun `row content after the cells stays last`() {
        val xml = """<worksheet xmlns="$x"><sheetData><row r="1"><c r="A1"><v>1</v></c><extLst><ext uri="u"/></extLst></row></sheetData></worksheet>"""
        val out = SheetXmlPatcher.patch(xml, edits("B1" to CellEdit.Number("2")))
        assertTrue(out, out.contains("""<c r="A1"><v>1</v></c><c r="B1"><v>2</v></c><extLst><ext uri="u"/></extLst>"""))
    }

    @Test
    fun `characters xml cannot hold are dropped`() {
        assertEquals("a\tb\nc", SheetXmlPatcher.escape("a\u0001\tb\nc￿"))
    }

    // endregion

    // region Workbook parts

    @Test
    fun `full calculation on load is switched on`() {
        assertEquals(
            """<workbook xmlns="$x"><sheets/><calcPr calcId="191029" fullCalcOnLoad="1"/></workbook>""",
            WorkbookXml.forceFullCalculation("""<workbook xmlns="$x"><sheets/><calcPr calcId="191029" fullCalcOnLoad="0"/></workbook>"""),
        )
        assertEquals(
            """<workbook xmlns="$x"><sheets/><calcPr fullCalcOnLoad="1"/><extLst/></workbook>""",
            WorkbookXml.forceFullCalculation("""<workbook xmlns="$x"><sheets/><extLst/></workbook>"""),
        )
        assertEquals(
            """<s:workbook xmlns:s="$x"><s:sheets/><s:calcPr fullCalcOnLoad="1"/></s:workbook>""",
            WorkbookXml.forceFullCalculation("""<s:workbook xmlns:s="$x"><s:sheets/></s:workbook>"""),
        )
    }

    // endregion

    // region Whole package

    private fun workbook(): File = zipOf(
        "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Override PartName="/xl/workbook.xml" ContentType="wb"/><Override PartName="/xl/calcChain.xml" ContentType="cc"/></Types>""",
        "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "xl/workbook.xml")),
        "xl/_rels/workbook.xml.rels" to relationships(
            Triple("rS1", "worksheet", "worksheets/sheet1.xml"),
            Triple("rSS", "sharedStrings", "sharedStrings.xml"),
            Triple("rCC", "calcChain", "calcChain.xml"),
        ),
        "xl/workbook.xml" to """<workbook xmlns="$x" xmlns:r="$r"><sheets><sheet name="Costs" sheetId="1" r:id="rS1"/></sheets><calcPr calcId="1"/></workbook>""",
        "xl/sharedStrings.xml" to """<sst xmlns="$x"><si><t>Item</t></si><si><t>Price</t></si><si><t>Paper</t></si></sst>""",
        "xl/calcChain.xml" to """<calcChain xmlns="$x"><c r="B4" i="1"/></calcChain>""",
        "xl/worksheets/_rels/sheet1.xml.rels" to relationships(Triple("rT", "table", "../tables/table1.xml")),
        "xl/tables/table1.xml" to """<table xmlns="$x" id="1" name="T" displayName="T" ref="A1:B3"/>""",
        "xl/worksheets/sheet1.xml" to """<worksheet xmlns="$x"><dimension ref="A1:C4"/><sheetData>""" +
            """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>""" +
            """<row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>3.5</v></c><c r="C2"><f t="shared" ref="C2:C3" si="0">B2*2</f><v>7</v></c></row>""" +
            """<row r="3"><c r="B3"><v>4</v></c><c r="C3"><f t="shared" si="0"/><v>8</v></c></row>""" +
            """<row r="4"><c r="B4"><f>SUM(B2:B3)</f><v>7.5</v></c></row>""" +
            """</sheetData></worksheet>""",
        "xl/media/image1.png" to "not really a png",
    )

    @Test
    fun `the editor reads values, formulas and cells it must not change`() {
        val sheets = OfficePackage(workbook()).use { XlsxConverter(it, OfficeLabels(), Locale.US).readForEditing() }
        val sheet = sheets.single()
        assertEquals("Costs", sheet.name)
        assertEquals("xl/worksheets/sheet1.xml", sheet.part)
        assertEquals(3, sheet.maxRow)
        assertEquals(2, sheet.maxCol)
        val b2 = sheet.cells.getValue(key("B2"))
        assertEquals("3.5", b2.input)
        assertTrue(b2.isNumber && b2.alignEnd && !b2.calculated)
        assertEquals("=SUM(B2:B3)", sheet.cells.getValue(key("B4")).input)
        // A cell that only follows a shared formula keeps its value as input but counts as calculated.
        val c3 = sheet.cells.getValue(key("C3"))
        assertEquals("8", c3.input)
        assertTrue(c3.calculated)
        assertEquals(CellLock.SHARED_FORMULA, sheet.locked[key("C2")])
        assertEquals(CellLock.TABLE_HEADER, sheet.locked[key("A1")])
        assertEquals(CellLock.TABLE_HEADER, sheet.locked[key("B1")])
        assertNull(sheet.locked[key("C3")])
    }

    @Test
    fun `saving writes a copy that reads back with the changes`() {
        val source = workbook()
        val target = File.createTempFile("edited", ".xlsx").apply { deleteOnExit() }
        target.outputStream().use { out ->
            XlsxEditor.save(
                source,
                mapOf(
                    "xl/worksheets/sheet1.xml" to edits(
                        "A2" to CellEdit.Text("Ink"),
                        "B3" to CellEdit.Number("10"),
                        "B4" to CellEdit.Formula("sum(B2:B3)"),
                        "A6" to CellEdit.Text("Šećer ćup"),
                    ),
                ),
                out,
            )
        }

        ZipFile(source).use { before ->
            ZipFile(target).use { after ->
                val names = after.entries().toList().map { it.name }
                assertFalse("xl/calcChain.xml" in names)
                assertEquals(before.entries().toList().map { it.name } - "xl/calcChain.xml", names)
                fun text(zip: ZipFile, name: String) = zip.getInputStream(zip.getEntry(name)).use { String(it.readBytes()) }
                // Untouched parts are copied byte for byte.
                for (name in listOf("xl/sharedStrings.xml", "xl/media/image1.png", "xl/tables/table1.xml", "_rels/.rels")) {
                    assertEquals(text(before, name), text(after, name))
                }
                assertFalse(text(after, "[Content_Types].xml").contains("calcChain"))
                assertTrue(text(after, "[Content_Types].xml").contains("/xl/workbook.xml"))
                assertFalse(text(after, "xl/_rels/workbook.xml.rels").contains("calcChain"))
                assertTrue(text(after, "xl/_rels/workbook.xml.rels").contains("sharedStrings"))
                assertTrue(text(after, "xl/workbook.xml").contains("""<calcPr calcId="1" fullCalcOnLoad="1"/>"""))
                assertTrue(text(after, "xl/worksheets/sheet1.xml").contains("""<dimension ref="A1:C6"/>"""))
            }
        }

        val sheet = OfficePackage(target).use { XlsxConverter(it, OfficeLabels(), Locale.US).readForEditing() }.single()
        assertEquals("Ink", sheet.cells.getValue(key("A2")).display)
        assertEquals("Šećer ćup", sheet.cells.getValue(key("A6")).display)
        assertEquals("10", sheet.cells.getValue(key("B3")).input)
        // No saved result yet: the formula itself is shown until a spreadsheet app recalculates.
        val b4 = sheet.cells.getValue(key("B4"))
        assertEquals("=SUM(B2:B3)", b4.input)
        assertEquals("=SUM(B2:B3)", b4.display)
        // Neighbours keep their values and the shared formula stays intact.
        assertEquals("7", sheet.cells.getValue(key("C2")).display)
        assertEquals("Item", sheet.cells.getValue(key("A1")).display)
        assertEquals(CellLock.SHARED_FORMULA, sheet.locked[key("C2")])

        // The preview renders the edited copy too.
        val html = OfficePackage(target).use { XlsxConverter(it, OfficeLabels(), Locale.US).convert() }.single().body.visibleText()
        for (expected in listOf("Ink", "Šećer ćup", "Price", "=SUM(B2:B3)")) {
            assertTrue("missing $expected in $html", html.contains(expected))
        }
    }

    @Test
    fun `dependent formulas get new saved results`() {
        val source = workbook()
        val sheets = OfficePackage(source).use { XlsxConverter(it, OfficeLabels(), Locale.US).readForEditing() }
        val edits = mapOf(0 to mapOf(key("B3") to CellEdit.Number("10")))
        val results = WorkbookCalc(sheets).recalculate(edits)
        assertEquals(FormulaResult.Value(CellValue.Num(13.5)), results[0]!![key("B4")])
        assertEquals(FormulaResult.Value(CellValue.Num(20.0)), results[0]!![key("C3")])

        val target = File.createTempFile("recalc", ".xlsx").apply { deleteOnExit() }
        target.outputStream().use { out ->
            XlsxEditor.save(
                source,
                edits.mapKeys { sheets[it.key].part },
                out,
                results.mapKeys { sheets[it.key].part },
            )
        }
        val xml = ZipFile(target).use { zip -> zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).use { String(it.readBytes()) } }
        assertTrue(xml, xml.contains("""<c r="C3"><f t="shared" si="0"/><v>20</v></c>"""))
        assertTrue(xml, xml.contains("""<c r="B4"><f>SUM(B2:B3)</f><v>13.5</v></c>"""))

        val sheet = OfficePackage(target).use { XlsxConverter(it, OfficeLabels(), Locale.US).readForEditing() }.single()
        assertEquals("13.5", sheet.cells.getValue(key("B4")).display)
        assertEquals("20", sheet.cells.getValue(key("C3")).display)
        assertEquals("7", sheet.cells.getValue(key("C2")).display)
    }

    // endregion
}

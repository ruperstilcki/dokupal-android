package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Converts real documents from `build/testdocs` (made with LibreOffice or Office, if present) and
 * writes the pages to `build/testdocs/html` for viewing in a desktop browser. Skipped when the
 * folder does not exist.
 */
class SampleDocumentsTest {

    private val samples = File("../build/testdocs")

    @Before
    fun setUp() = useJvmXmlParser()

    @Test
    fun `sample documents convert`() {
        assumeTrue(samples.isDirectory)
        val outDir = File(samples, "html").apply { mkdirs() }
        val files = samples.listFiles { f -> f.isFile }.orEmpty().sortedBy { it.name }
        for (file in files) {
            val hint = OfficeFormat.detect(file.name, null) ?: continue
            val copy = File.createTempFile("sample", ".bin").also { file.copyTo(it, overwrite = true) }
            val document = try {
                OfficeConversion.convert(copy, file.name, hint, OfficeLabels(), Locale.US)
            } catch (e: OfficeException) {
                copy.delete()
                if (file.extension.lowercase() in setOf("doc", "xls", "ppt")) {
                    assertEquals(OfficeException.Reason.PROTECTED_OR_LEGACY, e.reason)
                    continue
                }
                throw AssertionError("${file.name}: ${e.reason}", e.cause ?: e)
            }
            document.use { doc ->
                assertTrue(file.name, doc.pages.isNotEmpty())
                doc.pages.forEachIndexed { index, page ->
                    val html = page.html.replace(Regex(Regex.escape(OfficeHtml.BASE_URL) + "([^\"')\\s]+)")) { match ->
                        val path = java.net.URLDecoder.decode(match.groupValues[1], "UTF-8")
                        val target = File(outDir, "${file.name}.res/$path")
                        doc.openResource(path)?.use { input ->
                            target.parentFile?.mkdirs()
                            target.outputStream().use { input.copyTo(it) }
                        }
                        "${file.name}.res/$path"
                    }
                    File(outDir, "${file.name}.$index.html").writeText(html)
                }
            }
        }
    }
}

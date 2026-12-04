package com.example.dokuflow.office

import java.util.Locale

/** What kind of reader a document needs; also drives icons in the recent list. */
enum class DocumentFamily { PDF, TEXT, SPREADSHEET, PRESENTATION }

/** Non-PDF formats DokuFlow can preview. */
enum class OfficeFormat(val family: DocumentFamily, val extensions: Set<String>, val mimeTypes: Set<String>) {
    DOCX(
        DocumentFamily.TEXT,
        setOf("docx", "docm", "dotx", "dotm"),
        setOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-word.document.macroenabled.12",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        ),
    ),
    ODT(
        DocumentFamily.TEXT,
        setOf("odt", "ott"),
        setOf("application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.text-template"),
    ),
    XLSX(
        DocumentFamily.SPREADSHEET,
        setOf("xlsx", "xlsm", "xltx", "xltm"),
        setOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel.sheet.macroenabled.12",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
        ),
    ),
    ODS(
        DocumentFamily.SPREADSHEET,
        setOf("ods", "ots"),
        setOf("application/vnd.oasis.opendocument.spreadsheet", "application/vnd.oasis.opendocument.spreadsheet-template"),
    ),
    CSV(
        DocumentFamily.SPREADSHEET,
        setOf("csv", "tsv"),
        setOf("text/csv", "text/comma-separated-values", "text/tab-separated-values", "application/csv"),
    ),
    PPTX(
        DocumentFamily.PRESENTATION,
        setOf("pptx", "pptm", "ppsx", "ppsm", "potx"),
        setOf(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            "application/vnd.ms-powerpoint.presentation.macroenabled.12",
            "application/vnd.openxmlformats-officedocument.presentationml.template",
        ),
    ),
    ODP(
        DocumentFamily.PRESENTATION,
        setOf("odp", "otp"),
        setOf("application/vnd.oasis.opendocument.presentation", "application/vnd.oasis.opendocument.presentation-template"),
    ),
    DOC(
        DocumentFamily.TEXT,
        setOf("doc", "dot"),
        setOf("application/msword", "application/vnd.ms-word"),
    ),
    XLS(
        DocumentFamily.SPREADSHEET,
        setOf("xls", "xlt"),
        setOf("application/vnd.ms-excel", "application/excel", "application/x-excel", "application/x-msexcel"),
    ),
    PPT(
        DocumentFamily.PRESENTATION,
        setOf("ppt", "pps", "pot"),
        setOf("application/vnd.ms-powerpoint", "application/mspowerpoint", "application/powerpoint", "application/x-mspowerpoint"),
    ),
    TXT(DocumentFamily.TEXT, setOf("txt", "text", "log", "md", "markdown"), setOf("text/plain", "text/markdown")),
    ;

    companion object {
        const val PDF_MIME = "application/pdf"

        /** MIME types offered in the file picker (PDF first). */
        val PICKER_MIME_TYPES: Array<String> = (listOf(PDF_MIME) + entries.flatMap { it.mimeTypes }).distinct().toTypedArray()

        /**
         * The format for a file name and the MIME type its provider reports, or null for PDF and
         * unknown types (which open in the PDF viewer). The extension wins because many apps
         * report a generic type such as application/octet-stream.
         */
        fun detect(name: String?, mimeType: String?): OfficeFormat? {
            val extension = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
            if (extension == "pdf") return null
            entries.firstOrNull { extension in it.extensions }?.let { return it }
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
            if (mime == PDF_MIME) return null
            entries.firstOrNull { mime in it.mimeTypes }?.let { return it }
            return if (mime.startsWith("text/")) TXT else null
        }

        fun familyOf(name: String?, mimeType: String?): DocumentFamily = detect(name, mimeType)?.family ?: DocumentFamily.PDF
    }
}

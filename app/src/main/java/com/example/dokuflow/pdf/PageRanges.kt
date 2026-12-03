package com.example.dokuflow.pdf

/**
 * Parses user-typed page ranges such as `"1-3, 5, 8-"` (1-based, inclusive).
 * `"8-"` means "page 8 to the end", `"-3"` means "pages 1 to 3".
 */
object PageRanges {

    sealed interface Result {
        /** Zero-based, inclusive ranges in the order the user typed them. */
        data class Ok(val ranges: List<IntRange>) : Result
        data class Error(val reason: Reason, val token: String = "") : Result
    }

    enum class Reason { EMPTY, SYNTAX, OUT_OF_BOUNDS, REVERSED }

    private val separators = Regex("[,;\\s]+")
    private val spacedDash = Regex("\\s*[-–]\\s*")

    fun parse(input: String, pageCount: Int): Result {
        val tokens = input.trim()
            .replace(spacedDash, "-")
            .split(separators)
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return Result.Error(Reason.EMPTY)

        val ranges = mutableListOf<IntRange>()
        for (token in tokens) {
            val parts = token.split('-')
            val (start, end) = when (parts.size) {
                1 -> {
                    val page = parts[0].toIntOrNull() ?: return Result.Error(Reason.SYNTAX, token)
                    page to page
                }
                2 -> {
                    val start = if (parts[0].isEmpty()) 1 else parts[0].toIntOrNull()
                    val end = if (parts[1].isEmpty()) pageCount else parts[1].toIntOrNull()
                    if (start == null || end == null || (parts[0].isEmpty() && parts[1].isEmpty())) {
                        return Result.Error(Reason.SYNTAX, token)
                    }
                    start to end
                }
                else -> return Result.Error(Reason.SYNTAX, token)
            }
            if (start < 1 || end > pageCount) return Result.Error(Reason.OUT_OF_BOUNDS, token)
            if (start > end) return Result.Error(Reason.REVERSED, token)
            ranges += (start - 1)..(end - 1)
        }
        return Result.Ok(ranges)
    }

    /** Formats zero-based page indexes compactly, e.g. [0,1,2,4] -> "1-3, 5". */
    fun format(pages: List<Int>): String {
        if (pages.isEmpty()) return ""
        val parts = mutableListOf<String>()
        var start = pages.first()
        var previous = start
        fun flush() {
            parts += if (start == previous) "${start + 1}" else "${start + 1}-${previous + 1}"
        }
        for (page in pages.drop(1)) {
            if (page == previous + 1) {
                previous = page
            } else {
                flush()
                start = page
                previous = page
            }
        }
        flush()
        return parts.joinToString(", ")
    }
}

/** How a document is cut into output files; each inner list holds the zero-based pages of one file. */
object SplitPlan {
    fun everyNPages(pageCount: Int, n: Int): List<List<Int>> {
        require(n >= 1) { "n must be at least 1" }
        return (0 until pageCount).chunked(n)
    }

    fun onePerRange(ranges: List<IntRange>): List<List<Int>> = ranges.map { it.toList() }

    fun extractIntoOne(ranges: List<IntRange>): List<List<Int>> = listOf(ranges.flatMap { it.toList() })
}

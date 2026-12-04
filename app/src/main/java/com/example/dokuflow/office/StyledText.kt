package com.example.dokuflow.office

/** Keeps per-character [CharFormat] values in step with what the user types. */
object StyledText {

    /**
     * Styles for [newText] after the user changed [oldText] into it. The changed stretch is found
     * by comparing both ends; typed characters get [typing] if set, otherwise the style of the
     * text they replace (so a keyboard correcting a word keeps its formatting), else of the
     * character before them (after them at the very start, or [fallback] in an empty paragraph).
     */
    fun afterChange(oldText: String, oldStyles: IntArray, newText: String, typing: Int?, fallback: Int): IntArray {
        if (oldText == newText) return oldStyles
        var prefix = 0
        val maxPrefix = minOf(oldText.length, newText.length)
        while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        val maxSuffix = minOf(oldText.length, newText.length) - prefix
        while (suffix < maxSuffix && oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
        val inserted = newText.length - prefix - suffix
        val removed = oldText.length - prefix - suffix
        val style = typing ?: when {
            removed > 0 -> oldStyles[prefix]
            prefix > 0 -> oldStyles[prefix - 1]
            oldStyles.isNotEmpty() -> oldStyles[0]
            else -> fallback
        }
        val out = IntArray(newText.length)
        System.arraycopy(oldStyles, 0, out, 0, prefix)
        out.fill(style, prefix, prefix + inserted)
        System.arraycopy(oldStyles, oldStyles.size - suffix, out, prefix + inserted, suffix)
        return out
    }

    /** True when every character in [start]..[end] has [flag]. */
    fun allHave(styles: IntArray, start: Int, end: Int, flag: Int): Boolean =
        (start until end).all { CharFormat.has(styles[it], flag) }

    /** Turns [flag] on for [start]..[end], or off when the whole stretch already has it. */
    fun toggle(styles: IntArray, start: Int, end: Int, flag: Int): IntArray {
        if (start >= end) return styles
        val on = !allHave(styles, start, end, flag)
        return styles.copyOf().also { out ->
            for (i in start until end) out[i] = if (on) out[i] or flag else out[i] and flag.inv()
        }
    }
}

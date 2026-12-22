package com.aisummarypodcast.util

import java.text.Normalizer

/**
 * Cleans text that a third party wrote before it is stored and later reaches LLM prompts, logs and
 * published output.
 *
 * Invisible characters are removed because they can carry instructions a person reviewing the text
 * never sees: Unicode tag characters (U+E0000 to U+E007F) mirror ASCII invisibly and models read
 * them, and zero-width and bidirectional controls hide or reorder words. Nearly all of them are
 * Unicode format characters (category Cf), so that category goes, along with control characters and
 * a few invisible characters outside it (variation selectors, fillers, the Braille blank).
 * Zero-width joiner and non-joiner stay: Persian and Indic scripts and emoji sequences need them.
 * NFKC folds look-alike forms (fullwidth letters, ligatures) into their plain equivalents.
 */
object UntrustedText {

    const val MAX_URL_CHARS = 2048

    /** Multi-line text such as an article body: line breaks and tabs stay. */
    fun clean(text: String, maxChars: Int = Int.MAX_VALUE): String {
        val cleaned = stripInvisible(Normalizer.normalize(text, Normalizer.Form.NFKC))
        return truncate(cleaned.trim(), maxChars)
    }

    /** Text that must fit on one line, such as a title, an author or a label. */
    fun singleLine(text: String, maxChars: Int): String =
        truncate(clean(text).replace(WHITESPACE_RUN, " ").trim(), maxChars).trimEnd()

    /** A URL on one line. Not normalised and not cut: either would make it a different URL. */
    fun url(text: String): String = stripInvisible(text).replace(WHITESPACE_RUN, " ").trim()

    private fun stripInvisible(text: String): String {
        val unified = text.replace("\r\n", "\n").replace(LINE_SEPARATORS, "\n")
        return buildString(unified.length) {
            unified.codePoints().forEach { codePoint ->
                when {
                    codePoint == '\n'.code || codePoint == '\t'.code -> appendCodePoint(codePoint)
                    // Other control characters separate words, so they become a space rather than joining them.
                    Character.getType(codePoint) == Character.CONTROL.toInt() -> append(' ')
                    isVisible(codePoint) -> appendCodePoint(codePoint)
                }
            }
        }
    }

    private fun isVisible(codePoint: Int): Boolean {
        if (codePoint == ZERO_WIDTH_NON_JOINER || codePoint == ZERO_WIDTH_JOINER) return true
        if (Character.getType(codePoint) == Character.FORMAT.toInt()) return false
        return INVISIBLE_RANGES.none { codePoint in it }
    }

    /** Cuts at [maxChars] without splitting a surrogate pair. */
    private fun truncate(text: String, maxChars: Int): String {
        require(maxChars > 0) { "maxChars must be positive, was $maxChars" }
        if (text.length <= maxChars) return text
        val end = if (Character.isHighSurrogate(text[maxChars - 1])) maxChars - 1 else maxChars
        return text.substring(0, end)
    }

    private const val ZERO_WIDTH_NON_JOINER = 0x200C
    private const val ZERO_WIDTH_JOINER = 0x200D

    /**
     * Invisible characters that are not format characters. U+FE0F (emoji presentation) stays, the
     * other variation selectors go: they carry no meaning in news text and are a known carrier for
     * hidden data.
     */
    private val INVISIBLE_RANGES = listOf(
        0xFE00..0xFE0E, // variation selectors 1 to 15
        0xE0100..0xE01EF, // variation selectors supplement
        0x115F..0x1160, // Hangul choseong and jungseong fillers
        0x3164..0x3164, // Hangul filler
        0xFFA0..0xFFA0, // halfwidth Hangul filler
        0x2800..0x2800, // Braille pattern blank
    )

    private val LINE_SEPARATORS = Regex("[\\r\\u2028\\u2029\\u0085]")
    private val WHITESPACE_RUN = Regex("\\s+")
}

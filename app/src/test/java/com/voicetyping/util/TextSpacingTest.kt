package com.voicetyping.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [TextSpacing.compose]: the rules that decide whether dictated text gets a
 * leading space, a trailing space, or neither. Pure JVM, no Android needed.
 */
class TextSpacingTest {

    // --- empty input ---------------------------------------------------------------------

    @Test
    fun `empty transcript returns empty string`() {
        assertEquals("", TextSpacing.compose("word", "", trailingSpace = true))
        assertEquals("", TextSpacing.compose("word", "", trailingSpace = false))
    }

    @Test
    fun `whitespace-only transcript returns empty string even with trailing space enabled`() {
        assertEquals("", TextSpacing.compose(null, "   \n\t ", trailingSpace = true))
        assertEquals("", TextSpacing.compose("word", " \n ", trailingSpace = false))
    }

    // --- leading space: when the text before the cursor is empty or unknown -----------------

    @Test
    fun `null before means no leading space`() {
        assertEquals("hello", TextSpacing.compose(null, "hello", trailingSpace = false))
    }

    @Test
    fun `empty before means no leading space`() {
        assertEquals("hello", TextSpacing.compose("", "hello", trailingSpace = false))
    }

    // --- leading space: when the text before the cursor ends in something ----------------

    @Test
    fun `letter before gets a leading space`() {
        assertEquals(" hello", TextSpacing.compose("word", "hello", trailingSpace = false))
    }

    @Test
    fun `digit before gets a leading space`() {
        assertEquals(" hello", TextSpacing.compose("42", "hello", trailingSpace = false))
    }

    @Test
    fun `only the last character before the cursor decides the leading space`() {
        assertEquals(" world", TextSpacing.compose("hello there", "world", trailingSpace = false))
        assertEquals("world", TextSpacing.compose("hello there ", "world", trailingSpace = false))
    }

    @Test
    fun `space before means no extra leading space`() {
        assertEquals("hello", TextSpacing.compose("word ", "hello", trailingSpace = false))
    }

    @Test
    fun `newline before means no leading space`() {
        assertEquals("hello", TextSpacing.compose("line\n", "hello", trailingSpace = false))
    }

    @Test
    fun `tab before means no leading space`() {
        assertEquals("hello", TextSpacing.compose("word\t", "hello", trailingSpace = false))
    }

    @Test
    fun `opening brackets and quotes before mean no leading space`() {
        for (before in listOf("(", "[", "{", "\"", "'", "“", "‘", "/", "@", "#")) {
            assertEquals("before=$before", "hi", TextSpacing.compose(before, "hi", trailingSpace = false))
        }
    }

    @Test
    fun `dashes before mean no leading space`() {
        for (before in listOf("-", "—", "–")) {
            assertEquals("before=$before", "hi", TextSpacing.compose(before, "hi", trailingSpace = false))
        }
    }

    // --- transcript starting with punctuation attaches to the previous word --------------

    @Test
    fun `transcript starting with closing punctuation gets no leading space`() {
        for (punctuation in listOf(",", ".", "?", "!", ";", ":", ")", "]", "}", "…")) {
            assertEquals(
                "transcript starts with $punctuation",
                "$punctuation more",
                TextSpacing.compose("word", "$punctuation more", trailingSpace = false),
            )
        }
    }

    @Test
    fun `transcript starting with a letter after a letter does get a leading space`() {
        assertEquals(" and", TextSpacing.compose("word", "and", trailingSpace = false))
    }

    // --- trailing space ------------------------------------------------------------------

    @Test
    fun `trailing space enabled appends one space`() {
        assertEquals(" hello ", TextSpacing.compose("word", "hello", trailingSpace = true))
        assertEquals("hello ", TextSpacing.compose(null, "hello", trailingSpace = true))
    }

    @Test
    fun `trailing space disabled appends nothing`() {
        assertEquals(" hello", TextSpacing.compose("word", "hello", trailingSpace = false))
        assertEquals("hello", TextSpacing.compose(null, "hello", trailingSpace = false))
    }

    @Test
    fun `trailing space is added once even when the transcript already ends with a space`() {
        assertEquals("hi ", TextSpacing.compose(null, "hi ", trailingSpace = true))
    }

    // --- transcript is trimmed ----------------------------------------------------------

    @Test
    fun `surrounding whitespace in the transcript is trimmed`() {
        assertEquals("hello there", TextSpacing.compose(null, "  hello there  ", trailingSpace = false))
        assertEquals(" hello", TextSpacing.compose("word", "\n hello \n", trailingSpace = false))
    }

    @Test
    fun `trimming happens before the punctuation check`() {
        assertEquals(",hi", TextSpacing.compose("word", "  ,hi", trailingSpace = false))
    }

    // --- composeAtCursor: only the cursor position is known --------------------------------

    @Test
    fun `cursor at start of field gets no leading space`() {
        assertEquals("hello ", TextSpacing.composeAtCursor(true, "hello", trailingSpace = true))
    }

    @Test
    fun `cursor after existing text gets a leading space`() {
        assertEquals(" hello", TextSpacing.composeAtCursor(false, "hello", trailingSpace = false))
    }

    @Test
    fun `cursor after existing text still attaches leading punctuation`() {
        assertEquals(", and then", TextSpacing.composeAtCursor(false, ", and then", trailingSpace = false))
    }

    @Test
    fun `unknown cursor position gets no leading space`() {
        assertEquals("hello", TextSpacing.composeAtCursor(null, "hello", trailingSpace = false))
    }
}

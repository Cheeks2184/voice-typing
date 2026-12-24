package com.voicetyping.readaloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SpeechText]: cleaning message text for speech, and splitting it into
 * pieces that are voiced one after another. Pure JVM, no Android needed.
 */
class SpeechTextTest {

    /** The words in [s], in order. Used to prove that splitting never drops or reorders words. */
    private fun words(s: String): List<String> = s.split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Asserts piece 0 fits [firstLimit] and every later piece fits [limit]. */
    private fun assertWithinLimits(pieces: List<String>, firstLimit: Int, limit: Int) {
        pieces.forEachIndexed { i, piece ->
            val max = if (i == 0) firstLimit else limit
            assertTrue("piece $i has ${piece.length} chars, limit is $max: [$piece]", piece.length <= max)
        }
    }

    // --- clean(): markdown ---------------------------------------------------------------

    @Test
    fun `clean removes bold italic strikethrough and code markers`() {
        assertEquals(
            "bold italic both gone code",
            SpeechText.clean("**bold** *italic* ***both*** ~~gone~~ `code`"),
        )
    }

    @Test
    fun `clean removes heading hashes and bullet symbols`() {
        assertEquals(
            "Title\nSub\none\ntwo\nthree",
            SpeechText.clean("# Title\n## Sub\n- one\n* two\n• three"),
        )
    }

    // --- clean(): links ------------------------------------------------------------------

    @Test
    fun `clean replaces links with the word link`() {
        assertEquals(
            "See link and link now",
            SpeechText.clean("See https://example.com/a?b=1 and www.example.org/x now"),
        )
    }

    // --- clean(): whitespace -------------------------------------------------------------

    @Test
    fun `clean collapses runs of spaces tabs and non-breaking spaces`() {
        assertEquals("a b c d", SpeechText.clean("a    b\t\tc\u00A0\u00A0d"))
    }

    @Test
    fun `a link inside brackets leaves the closing bracket alone`() {
        assertEquals("(see link)", SpeechText.clean("(see https://example.com)"))
    }

    @Test
    fun `a link at the end of a sentence leaves the full stop alone`() {
        assertEquals("Go to link.", SpeechText.clean("Go to https://x.io/a."))
    }

    @Test
    fun `clean keeps single line breaks`() {
        assertEquals("first line\nsecond line", SpeechText.clean("first line\nsecond line"))
    }

    @Test
    fun `clean collapses runs of blank lines into one blank line`() {
        assertEquals("para one\n\npara two", SpeechText.clean("para one\n\n\n\n   \n para two"))
    }

    @Test
    fun `clean normalises Windows and old Mac line endings`() {
        assertEquals("a\nb\nc", SpeechText.clean("a\r\nb\rc"))
    }

    @Test
    fun `clean trims surrounding whitespace`() {
        assertEquals("hello", SpeechText.clean("   hello  \n\n "))
    }

    @Test
    fun `clean of blank text is empty`() {
        assertEquals("", SpeechText.clean(" \n\t "))
    }

    @Test
    fun `clean caps very long text at the total character limit`() {
        val cleaned = SpeechText.clean("x".repeat(SpeechText.MAX_TOTAL_CHARS + 5_000))
        assertEquals(SpeechText.MAX_TOTAL_CHARS, cleaned.length)
    }

    // --- chunks(): empty and short input -------------------------------------------------

    @Test
    fun `empty input gives no pieces`() {
        assertEquals(emptyList<String>(), SpeechText.chunks(""))
    }

    @Test
    fun `whitespace-only input gives no pieces`() {
        assertEquals(emptyList<String>(), SpeechText.chunks("  \n \n\t"))
    }

    @Test
    fun `short text stays in one piece`() {
        assertEquals(listOf("Hello there."), SpeechText.chunks("Hello there."))
    }

    // --- chunks(): size limits -----------------------------------------------------------

    @Test
    fun `first piece obeys the first limit and later pieces obey the normal limit`() {
        val text = (1..60).joinToString(" ") { "Sentence $it is here." }
        val pieces = SpeechText.chunks(text, firstLimit = 60, limit = 200)
        assertTrue(pieces.size > 2)
        assertWithinLimits(pieces, firstLimit = 60, limit = 200)
        assertEquals(words(text), words(pieces.joinToString(" ")))
    }

    @Test
    fun `default limits keep the first piece short and later pieces bigger`() {
        val text = (1..300).joinToString(" ") { "Sentence number $it is here." }
        val pieces = SpeechText.chunks(text)
        assertTrue(pieces.size > 2)
        assertWithinLimits(pieces, SpeechText.FIRST_PIECE_CHARS, SpeechText.PIECE_CHARS)
        assertTrue("later piece should be bigger than the first", pieces[1].length > pieces[0].length)
    }

    @Test
    fun `model limit caps both the first and later pieces`() {
        val text = (1..300).joinToString(" ") { "Sentence number $it is here." }
        val pieces = SpeechText.chunks(text, firstLimit = 240, limit = 1_200, modelLimit = 50)
        assertTrue(pieces.size > 2)
        assertWithinLimits(pieces, firstLimit = 50, limit = 50)
    }

    @Test
    fun `pieces are never blank and never have stray edge spaces`() {
        val text = "First paragraph here.\n\n   \n  Second   paragraph here.  \n\nThird one."
        val pieces = SpeechText.chunks(text, firstLimit = 20, limit = 20)
        assertTrue(pieces.isNotEmpty())
        pieces.forEach { piece ->
            assertTrue("blank piece found", piece.isNotBlank())
            assertEquals(piece.trim(), piece)
        }
    }

    // --- chunks(): nothing lost or reordered ---------------------------------------------

    @Test
    fun `joining pieces keeps every word in order across paragraphs`() {
        val text = "The quick brown fox jumps over the lazy dog. Pack my box with five dozen liquor jugs!\n" +
            "How vexingly quick daft zebras jump? Sphinx of black quartz, judge my vow.\n\n" +
            "A final paragraph with an unusually-long-hyphenated-compound-word inside it, then more."
        for ((first, rest) in listOf(30 to 45, 60 to 120, 240 to 1_200)) {
            val pieces = SpeechText.chunks(text, firstLimit = first, limit = rest)
            assertEquals("limits $first/$rest", words(text), words(pieces.joinToString(" ")))
        }
    }

    @Test
    fun `joining pieces keeps every word when the limit is tiny`() {
        val text = "Pack my box with five dozen liquor jugs. How vexingly quick daft zebras jump."
        val pieces = SpeechText.chunks(text, firstLimit = 12, limit = 12)
        assertWithinLimits(pieces, firstLimit = 12, limit = 12)
        assertEquals(words(text), words(pieces.joinToString(" ")))
    }

    // --- chunks(): where breaks go -------------------------------------------------------

    @Test
    fun `sentences are packed whole and never split when they fit`() {
        val pieces = SpeechText.chunks("Short one. Short two. Short three.", firstLimit = 20, limit = 20)
        assertEquals(listOf("Short one.", "Short two.", "Short three."), pieces)
    }

    @Test
    fun `a sentence too long for one piece is broken at a space not mid word`() {
        val pieces = SpeechText.chunks(
            "One two three. Four five six seven eight nine ten eleven.",
            firstLimit = 20,
            limit = 20,
        )
        assertEquals(listOf("One two three.", "Four five six seven", "eight nine ten", "eleven."), pieces)
    }

    @Test
    fun `an overlong single word is hard split`() {
        assertEquals(
            listOf("a".repeat(10), "a".repeat(10), "a".repeat(5)),
            SpeechText.chunks("a".repeat(25), firstLimit = 10, limit = 10),
        )
    }

    @Test
    fun `an overlong word inside a sentence is hard split and the rest packs after it`() {
        assertEquals(
            listOf("Hi", "x".repeat(10), "x".repeat(10), "xxxxx bye."),
            SpeechText.chunks("Hi " + "x".repeat(25) + " bye.", firstLimit = 10, limit = 10),
        )
    }

    // --- chunks(): text fidelity (beyond the original spec, see report) ------------------

    @Test
    fun `closing quotes after a sentence end are kept in the spoken text`() {
        val text = "He said \"Stop.\" Then he left."
        val pieces = SpeechText.chunks(text, firstLimit = 100, limit = 100)
        assertEquals(words(text), words(pieces.joinToString(" ")))
    }
}

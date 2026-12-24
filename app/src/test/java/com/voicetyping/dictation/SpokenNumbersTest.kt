package com.voicetyping.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Writing spelled-out numbers in dictation as digits. Pure JVM. */
class SpokenNumbersTest {

    private fun digits(text: String, keep: List<String> = emptyList()) = SpokenNumbers.toDigits(text, keep)

    @Test fun `the reported case`() {
        assertEquals("For example, 22 instead of 22.", digits("For example, twenty two instead of 22."))
        assertEquals("I need 22 of them", digits("I need twenty-two of them"))
    }

    @Test fun `ten and up become digits`() {
        assertEquals("10 people", digits("ten people"))
        assertEquals("About 15 minutes", digits("About fifteen minutes"))
        assertEquals("40", digits("forty"))
        assertEquals("99 problems", digits("ninety nine problems"))
        assertEquals("20 Questions", digits("Twenty Questions"))
    }

    @Test fun `one to nine alone stay words`() {
        assertEquals("one thing that maybe you could change", digits("one thing that maybe you could change"))
        assertEquals("on cloud nine", digits("on cloud nine"))
        assertEquals("zero chance", digits("zero chance"))
        assertEquals("one or two", digits("one or two"))
        assertEquals("one-on-one", digits("one-on-one"))
    }

    @Test fun `hundreds thousands and larger`() {
        assertEquals("105", digits("one hundred and five"))
        assertEquals("120 of them", digits("one hundred twenty of them"))
        assertEquals("1900", digits("nineteen hundred"))
        assertEquals("2500", digits("twenty five hundred"))
        assertEquals("5000", digits("five thousand"))
        assertEquals("12,500", digits("twelve thousand five hundred"))
        assertEquals("2026", digits("two thousand twenty six"))
        assertEquals("2005", digits("two thousand and five"))
        assertEquals("2,300,000", digits("two million three hundred thousand"))
        assertEquals("5 million", digits("five million"))
        assertEquals("300 million", digits("three hundred million"))
        assertEquals("100,000", digits("a hundred thousand"))
        assertEquals("120", digits("a hundred and twenty"))
    }

    @Test fun `a hundred on its own stays words`() {
        assertEquals("a hundred times", digits("a hundred times"))
        assertEquals("a million reasons", digits("a million reasons"))
        assertEquals("a dog", digits("a dog"))
    }

    @Test fun `years and decades`() {
        assertEquals("1999", digits("nineteen ninety nine"))
        assertEquals("in 2026", digits("in twenty twenty six"))
        assertEquals("2020", digits("twenty twenty"))
        assertEquals("1905", digits("nineteen oh five"))
        assertEquals("the 1980s", digits("the nineteen eighties"))
    }

    @Test fun `decimals money and percentages`() {
        assertEquals("3.5", digits("three point five"))
        assertEquals("pi is 3.14", digits("pi is three point one four"))
        assertEquals("version 2.0", digits("version two point oh"))
        assertEquals("2.5 million", digits("two point five million"))
        assertEquals("$20", digits("twenty dollars"))
        assertEquals("$1", digits("one dollar"))
        assertEquals("$20.50", digits("twenty dollars and fifty cents"))
        assertEquals("5%", digits("five percent"))
        assertEquals("100%", digits("one hundred percent"))
        assertEquals("5 cents", digits("five cents"))
    }

    @Test fun `ordinals from tenth up`() {
        assertEquals("the 21st century", digits("the twenty first century"))
        assertEquals("our 50th anniversary", digits("our fiftieth anniversary"))
        assertEquals("10th", digits("tenth"))
        assertEquals("the first time", digits("the first time"))
        assertEquals("the 11th, 12th and 13th", digits("the eleventh, twelfth and thirteenth"))
        assertEquals("the eleventh hour", digits("the eleventh hour"))
    }

    @Test fun `second is an ordinal only in dates`() {
        assertEquals("December 22nd", digits("December twenty second"))
        assertEquals("the 22nd of May", digits("the twenty second of May"))
        assertEquals("a 20 second clip", digits("a twenty second clip"))
        assertEquals("the 23rd", digits("the twenty third"))
    }

    @Test fun `clock times need a cue`() {
        assertEquals("at 3:30", digits("at three thirty"))
        assertEquals("3:30 p.m.", digits("three thirty p.m."))
        assertEquals("until 11:45", digits("until eleven forty five"))
        assertEquals("at 12:05", digits("at twelve oh five"))
        assertEquals("3 pm", digits("three pm"))
        assertEquals("5 o'clock", digits("five o'clock"))
        // Without a cue it could be a price or two numbers.
        assertEquals("three thirty", digits("three thirty"))
    }

    @Test fun `number words side by side are left alone`() {
        assertEquals("nine eleven", digits("nine eleven"))
        assertEquals("two three", digits("two three"))
        assertEquals("ten four", digits("ten four"))
        assertEquals("four twenty", digits("four twenty"))
        assertEquals("24/7", digits("twenty four seven"))
    }

    @Test fun `punctuation separates numbers`() {
        assertEquals("20, 22, 24.", digits("twenty, twenty two, twenty four."))
        assertEquals("10 or 20", digits("ten or twenty"))
        assertEquals("10-year-old", digits("ten-year-old"))
    }

    @Test fun `plurals and other words are untouched`() {
        assertEquals("hundreds of people", digits("hundreds of people"))
        assertEquals("thousands", digits("thousands"))
        assertEquals("someone", digits("someone"))
        assertEquals("Often tense", digits("Often tense"))
    }

    @Test fun `protected vocabulary stays as typed`() {
        assertEquals("Ocean's Eleven had 11 people", digits("Ocean's Eleven had eleven people", listOf("Ocean's Eleven")))
        assertEquals("Twenty One Pilots", digits("Twenty One Pilots", listOf("twenty one pilots")))
    }

    @Test fun `text without numbers comes back unchanged`() {
        val s = "Gotcha. I guess I could probably change that."
        assertEquals(s, digits(s))
        assertEquals("", digits(""))
    }

    @Test fun `number words joined to other letters or digits are not numbers`() {
        assertEquals("twenty2", digits("twenty2"))
        assertEquals("2twenty", digits("2twenty"))
        assertEquals("tenía 10 años", digits("tenía ten años"))
    }

    @Test fun `typographic dashes and no-break spaces join`() {
        assertEquals("99", digits("ninety–nine"))
        assertEquals("22", digits("twenty—two"))
        assertEquals("22", digits("twenty\u2011two"))
        assertEquals("22", digits("twenty\u00A0two"))
        assertEquals("20\ntwo", digits("twenty\ntwo"))
    }

    @Test fun `possessive and place ordinals`() {
        assertEquals("my 22nd birthday", digits("my twenty second birthday"))
        assertEquals("our 22nd anniversary", digits("our twenty-second anniversary"))
        assertEquals("finished 22nd place", digits("finished twenty second place"))
    }

    @Test fun `24-hour times and prices are not years`() {
        assertEquals("at thirteen thirty", digits("at thirteen thirty"))
        assertEquals("fifteen twenty dollars", digits("fifteen twenty dollars"))
        assertEquals("since 1999", digits("since nineteen ninety nine"))
    }

    @Test fun `idioms stay words`() {
        assertEquals("twenty-something", digits("twenty-something"))
        assertEquals("catch forty winks", digits("catch forty winks"))
        assertEquals("eighty-sixed it", digits("eighty-sixed it"))
        assertEquals("one point two of them", digits("one point two of them"))
        assertEquals("5 o clock", digits("five o clock"))
    }

    @Test fun `protected vocabulary ignores apostrophe style`() {
        assertEquals("Ocean’s Eleven had 11", digits("Ocean’s Eleven had eleven", listOf("Ocean's Eleven")))
        assertEquals("Ocean's Eleven had 11", digits("Ocean's Eleven had eleven", listOf("Ocean’s Eleven")))
    }

    @Test fun `only English is changed`() {
        assertTrue(SpokenNumbers.appliesTo(null))
        assertTrue(SpokenNumbers.appliesTo(""))
        assertTrue(SpokenNumbers.appliesTo("en"))
        assertTrue(SpokenNumbers.appliesTo("en-GB"))
        assertFalse(SpokenNumbers.appliesTo("es"))
    }
}

package com.voicetyping.readaloud

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [VoiceNames]: turning provider voice IDs into short friendly names, and
 * keeping the longer form when shortening would make two voices in one list look the same.
 * Pure JVM, no Android needed.
 */
class VoiceNamesTest {

    // --- displayName(): one voice ---------------------------------------------------------

    @Test
    fun `a plain name is capitalised`() {
        assertEquals("Sarah", VoiceNames.displayName("sarah"))
    }

    @Test
    fun `a locale voice shows the name followed by the locale`() {
        assertEquals("Harper (en-US)", VoiceNames.displayName("en-US-Harper:MAI-Voice-2.1-Flash"))
    }

    @Test
    fun `a two letter prefix before an underscore is dropped`() {
        assertEquals("Heart", VoiceNames.displayName("af_heart"))
    }

    @Test
    fun `underscores inside a name become spaces`() {
        assertEquals("Paul Neutral", VoiceNames.displayName("en_paul_neutral"))
    }

    @Test
    fun `anything after a colon is ignored`() {
        assertEquals("Sarah", VoiceNames.displayName("sarah:v2"))
    }

    // --- displayNames(): a whole list -----------------------------------------------------

    @Test
    fun `an empty list gives an empty list`() {
        assertEquals(emptyList<String>(), VoiceNames.displayNames(emptyList()))
    }

    @Test
    fun `results come back in the same order as the ids`() {
        assertEquals(listOf("Sarah", "Heart"), VoiceNames.displayNames(listOf("sarah", "af_heart")))
    }

    @Test
    fun `names that would look identical fall back to the long form`() {
        assertEquals(
            listOf("Af Bella", "Bf Bella"),
            VoiceNames.displayNames(listOf("af_bella", "bf_bella")),
        )
    }

    @Test
    fun `names that stay unique keep the short form even when others fall back`() {
        assertEquals(
            listOf("Af Bella", "Bf Bella", "Heart"),
            VoiceNames.displayNames(listOf("af_bella", "bf_bella", "af_heart")),
        )
    }

    @Test
    fun `locale voices for different locales stay short`() {
        assertEquals(
            listOf("Harper (en-US)", "Harper (en-GB)"),
            VoiceNames.displayNames(
                listOf("en-US-Harper:MAI-Voice-2.1-Flash", "en-GB-Harper:MAI-Voice-2.1-Flash"),
            ),
        )
    }
}

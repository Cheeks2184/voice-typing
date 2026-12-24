package com.voicetyping.readaloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing Fish Audio's voice listing, and which models use a voice library. Pure JVM. */
class VoiceLibraryTest {

    private val listing = """
        {"total": 1000, "has_more": true, "items": [
          {"_id": "933563129e564b19a115bedd57b7406a", "type": "tts", "state": "trained", "title": " Sarah ",
           "tags": ["female", "young", "conversational", "narration", "calm"], "languages": ["en"],
           "samples": [{"title": "Default Sample", "audio": "https://platform.r2.fish.audio/task/4e2049.mp3"}]},
          {"_id": "aaaa", "type": "svc", "state": "trained", "title": "Singing voice"},
          {"_id": "bbbb", "type": "tts", "state": "training", "title": "Not ready"},
          {"_id": "cccc", "type": "tts", "state": "trained", "title": "No sample", "tags": [], "languages": ["it", "en"], "samples": []},
          {"_id": "", "type": "tts", "state": "trained", "title": "No id"}
        ]}
    """.trimIndent()

    @Test
    fun `keeps finished speech voices with their details`() {
        val page = VoiceLibrary.parsePage(listing)

        assertTrue(page.hasMore)
        assertEquals(listOf("933563129e564b19a115bedd57b7406a", "cccc"), page.voices.map { it.id })
        val sarah = page.voices[0]
        assertEquals("Sarah", sarah.name)
        assertEquals("https://platform.r2.fish.audio/task/4e2049.mp3", sarah.previewUrl)
        assertNull(page.voices[1].previewUrl)
    }

    @Test
    fun `an empty or odd listing gives no voices`() {
        assertTrue(VoiceLibrary.parsePage("{}").voices.isEmpty())
        assertFalse(VoiceLibrary.parsePage("{}").hasMore)
    }

    @Test
    fun `describes a voice in one short line`() {
        val sarah = VoiceLibrary.parsePage(listing).voices[0]
        val names = mapOf("en" to "English", "it" to "Italian")

        assertEquals("Female · Young · Conversational · Narration · English", VoiceLibrary.describe(sarah) { names[it] ?: it })
        assertEquals("Female · Young · Conversational · Narration", VoiceLibrary.describe(sarah, showLanguages = false) { names[it] ?: it })
    }

    @Test
    fun `tags that only repeat the language are skipped`() {
        val sheila = VoiceLibrary.Voice("f3a2", "Sheila", listOf("english", "female", "young", "en-us", "calm"), listOf("en"), null)
        assertEquals("Female · Young · Calm", VoiceLibrary.describe(sheila, showLanguages = false) { it })
        assertEquals("Young · Calm", VoiceLibrary.describe(sheila, showLanguages = false, skipTags = setOf("female")) { it })
    }

    @Test
    fun `the language filter starts on the phone's language when Fish Audio has voices in it`() {
        assertEquals("en", VoiceLibrary.defaultLanguage("en"))
        assertEquals("ja", VoiceLibrary.defaultLanguage("JA"))
        assertNull(VoiceLibrary.defaultLanguage("zu"))
    }

    @Test
    fun `the phone's language uses current codes`() {
        assertEquals("id", VoiceLibrary.phoneLanguage(java.util.Locale.forLanguageTag("id-ID")))
        assertEquals("he", VoiceLibrary.phoneLanguage(java.util.Locale("iw", "IL")))
        assertEquals("en", VoiceLibrary.phoneLanguage(java.util.Locale.US))
    }

    @Test
    fun `only Fish Audio models browse a voice library`() {
        assertTrue(VoiceLibrary.supports("fish-audio/drama-3"))
        assertTrue(VoiceLibrary.supports("fish-audio/s3-pro:free"))
        assertFalse(VoiceLibrary.supports("elevenlabs/eleven-v4-turbo"))
    }
}

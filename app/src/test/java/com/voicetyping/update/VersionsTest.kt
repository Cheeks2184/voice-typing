package com.voicetyping.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [Versions]: reading version numbers, deciding whether a release is newer
 * than the installed app, and showing versions to people. Pure JVM, no Android needed.
 */
class VersionsTest {

    // --- parse() -------------------------------------------------------------------------

    @Test
    fun `parse reads a v prefixed three part version`() {
        assertEquals(listOf(1, 2, 3), Versions.parse("v1.2.3"))
    }

    @Test
    fun `parse reads a two part version`() {
        assertEquals(listOf(1, 2), Versions.parse("1.2"))
    }

    @Test
    fun `parse ignores a capital V and anything after the numbers`() {
        assertEquals(listOf(2, 0), Versions.parse("V2.0-beta"))
    }

    @Test
    fun `parse trims surrounding whitespace`() {
        assertEquals(listOf(1, 0, 0), Versions.parse("  v1.0.0 "))
    }

    @Test
    fun `parse returns null for text with no version`() {
        assertNull(Versions.parse("abc"))
    }

    @Test
    fun `parse returns null for empty input`() {
        assertNull(Versions.parse(""))
    }

    @Test
    fun `parse returns null when a part is not a number`() {
        assertNull(Versions.parse("1..2"))
    }

    // --- isNewer() -----------------------------------------------------------------------

    @Test
    fun `a higher minor version is newer than a higher patch on the installed one`() {
        assertTrue(Versions.isNewer("v1.2.0", "1.1.1"))
    }

    @Test
    fun `an equal version is not newer`() {
        assertFalse(Versions.isNewer("v1.2.0", "1.2.0"))
    }

    @Test
    fun `a missing part counts as zero so 1 2 is the same as 1 2 0`() {
        assertFalse(Versions.isNewer("1.2", "1.2.0"))
        assertFalse(Versions.isNewer("1.2.0", "1.2"))
    }

    @Test
    fun `a patch after a two part version is newer`() {
        assertTrue(Versions.isNewer("1.2.1", "1.2"))
    }

    @Test
    fun `parts are compared as numbers not as text`() {
        assertTrue(Versions.isNewer("1.10.0", "1.9.0"))
    }

    @Test
    fun `an older version is not newer`() {
        assertFalse(Versions.isNewer("1.0.9", "1.1.0"))
    }

    @Test
    fun `an unreadable candidate is never newer`() {
        assertFalse(Versions.isNewer("latest", "1.0.0"))
    }

    @Test
    fun `an unreadable installed version is always older than a readable candidate`() {
        assertTrue(Versions.isNewer("1.0.0", "unknown"))
    }

    @Test
    fun `two unreadable versions are not newer`() {
        assertFalse(Versions.isNewer("latest", "unknown"))
    }

    // --- display() -----------------------------------------------------------------------

    @Test
    fun `display drops a zero patch number`() {
        assertEquals("1.2", Versions.display("v1.2.0"))
    }

    @Test
    fun `display keeps a non zero patch number`() {
        assertEquals("1.2.3", Versions.display("v1.2.3"))
    }

    @Test
    fun `display shows unreadable text without a v prefix`() {
        assertEquals("next", Versions.display("vnext"))
    }
}

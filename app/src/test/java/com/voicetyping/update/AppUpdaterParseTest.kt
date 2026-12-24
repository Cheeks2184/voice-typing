package com.voicetyping.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for the parsing helpers in [AppUpdater]'s companion: reading GitHub's
 * latest-release JSON, and turning release notes into short plain text. Only companion
 * functions are called, so no Context is needed. No network calls.
 */
class AppUpdaterParseTest {

    private val apkUrl = "https://github.com/example/app/releases/download/v1.2.0/voice-typing-1.2.0.apk"
    private val hashUrl = "https://github.com/example/app/releases/download/v1.2.0/voice-typing-1.2.0.apk.sha256"

    /** A release shaped like GitHub's latest-release response, with an APK, its hash file, and notes. */
    private val releaseJson = """
        {
          "tag_name": "v1.2.0",
          "body": "## What's new\n- Read aloud\n- **Faster** dictation\n🤖 Generated with Claude Code",
          "assets": [
            {"name": "voice-typing-1.2.0.apk", "browser_download_url": "$apkUrl", "size": 12345, "digest": "sha256:ABCDEF0123"},
            {"name": "voice-typing-1.2.0.apk.sha256", "browser_download_url": "$hashUrl", "size": 90}
          ]
        }
    """.trimIndent()

    // --- parseRelease() -----------------------------------------------------------------

    @Test
    fun `parseRelease reads the tag and the apk download`() {
        val release = requireNotNull(AppUpdater.parseRelease(releaseJson))

        assertEquals("v1.2.0", release.tag)
        assertEquals(apkUrl, release.apkUrl)
        assertEquals(12_345L, release.apkSize)
    }

    @Test
    fun `parseRelease lowercases the sha256 digest`() {
        val release = requireNotNull(AppUpdater.parseRelease(releaseJson))

        assertEquals("abcdef0123", release.sha256)
    }

    @Test
    fun `parseRelease finds the sha256 file uploaded next to the apk`() {
        val release = requireNotNull(AppUpdater.parseRelease(releaseJson))

        assertEquals(hashUrl, release.sha256Url)
    }

    @Test
    fun `parseRelease turns the body into plain notes`() {
        val release = requireNotNull(AppUpdater.parseRelease(releaseJson))

        assertEquals("• Read aloud\n• Faster dictation", release.notes)
    }

    @Test
    fun `parseRelease returns null when no apk is listed`() {
        val json = """
            {"tag_name": "v1.2.0", "assets": [
              {"name": "source.zip", "browser_download_url": "$apkUrl", "size": 1},
              {"name": "voice-typing-1.2.0.apk.sha256", "browser_download_url": "$hashUrl", "size": 90}
            ]}
        """.trimIndent()

        assertNull(AppUpdater.parseRelease(json))
    }

    @Test
    fun `parseRelease returns null when the apk link is not https`() {
        val json = releaseJson.replace(apkUrl, apkUrl.replace("https://", "http://"))

        assertNull(AppUpdater.parseRelease(json))
    }

    @Test
    fun `parseRelease returns null when the tag is missing`() {
        val json = releaseJson.replace("\"tag_name\": \"v1.2.0\",", "")

        assertNull(AppUpdater.parseRelease(json))
    }

    @Test
    fun `parseRelease leaves the sha256 null when the apk has no sha256 digest`() {
        val json = releaseJson.replace("\"digest\": \"sha256:ABCDEF0123\"", "\"digest\": \"\"")
        val release = requireNotNull(AppUpdater.parseRelease(json))

        assertNull(release.sha256)
        assertEquals(hashUrl, release.sha256Url)
    }

    @Test
    fun `parseRelease ignores a digest that is not sha256`() {
        val json = releaseJson.replace("sha256:ABCDEF0123", "md5:ABCDEF0123")
        val release = requireNotNull(AppUpdater.parseRelease(json))

        assertNull(release.sha256)
    }

    // --- plainNotes() -------------------------------------------------------------------

    @Test
    fun `plainNotes drops heading lines`() {
        assertEquals("Text", AppUpdater.plainNotes("# Release\n## Fixes\nText"))
    }

    @Test
    fun `plainNotes drops the generated-by robot line`() {
        assertEquals("Text", AppUpdater.plainNotes("Text\n🤖 Generated with Claude Code"))
    }

    @Test
    fun `plainNotes turns dash and star bullets into bullet dots`() {
        assertEquals("• one\n• two", AppUpdater.plainNotes("- one\n* two"))
    }

    @Test
    fun `plainNotes strips bold markers and backticks`() {
        assertEquals("Bold and code and under", AppUpdater.plainNotes("**Bold** and `code` and __under__"))
    }

    @Test
    fun `plainNotes of blank text is empty`() {
        assertEquals("", AppUpdater.plainNotes("  \n\n  "))
    }

    @Test
    fun `plainNotes leaves text at the length limit alone`() {
        assertEquals("a".repeat(400), AppUpdater.plainNotes("a".repeat(400)))
    }

    @Test
    fun `plainNotes cuts text over the limit at a word and ends with an ellipsis`() {
        // "word " x 200 is 999 characters. The first 400 end on a space, so the cut lands after
        // the 79th full word plus one more, and the ellipsis is added.
        assertEquals("word ".repeat(79) + "word…", AppUpdater.plainNotes("word ".repeat(200)))
    }

    @Test
    fun `plainNotes cuts a long word without spaces at the limit`() {
        assertEquals("a".repeat(400) + "…", AppUpdater.plainNotes("a".repeat(401)))
    }
}

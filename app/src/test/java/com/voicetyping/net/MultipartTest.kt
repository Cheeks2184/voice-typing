package com.voicetyping.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets.US_ASCII
import java.nio.charset.StandardCharsets.UTF_8

/**
 * Unit tests for [Multipart]. The upload relies on [Multipart.contentLength] matching the
 * exact bytes [Multipart.writeTo] produces (it is sent as a fixed Content-Length), so most
 * tests check both the body text and that the precomputed length agrees with it.
 */
class MultipartTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val boundary = "BOUNDARY"

    private fun render(m: Multipart): ByteArray =
        ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray()

    /** Asserts the precomputed length equals the bytes actually written, and returns those bytes. */
    private fun renderChecked(m: Multipart): ByteArray {
        val bytes = render(m)
        assertEquals("contentLength() must equal the bytes writeTo() produces", bytes.size.toLong(), m.contentLength())
        return bytes
    }

    private fun file(name: String, bytes: ByteArray): File = tmp.newFile(name).also { it.writeBytes(bytes) }

    @Test
    fun `content type carries the boundary`() {
        assertEquals("multipart/form-data; boundary=BOUNDARY", Multipart(boundary).contentType)
    }

    @Test
    fun `default boundaries are unique per body`() {
        assertNotEquals(Multipart().contentType, Multipart().contentType)
    }

    @Test
    fun `text-only body has exact framing and a matching length`() {
        val body = renderChecked(Multipart(boundary).text("model", "x/y"))
        assertEquals(
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"model\"\r\n" +
                "\r\n" +
                "x/y\r\n" +
                "--BOUNDARY--\r\n",
            String(body, UTF_8),
        )
    }

    @Test
    fun `multi-byte UTF-8 text is measured and written in UTF-8`() {
        val value = "héllo ✓ 日本 🎙"
        val body = renderChecked(Multipart(boundary).text("note", value).text("language", "ja"))
        assertEquals(
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"note\"\r\n" +
                "\r\n" +
                "$value\r\n" +
                "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"language\"\r\n" +
                "\r\n" +
                "ja\r\n" +
                "--BOUNDARY--\r\n",
            String(body, UTF_8),
        )
    }

    @Test
    fun `repeated keyterms parts are each written and counted`() {
        val body = renderChecked(
            Multipart(boundary)
                .text("model", "m")
                .text("keyterms[]", "alpha")
                .text("keyterms[]", "naïve")
                .text("keyterms[]", "Zoë"),
        )
        assertEquals(
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"model\"\r\n\r\nm\r\n" +
                "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"keyterms[]\"\r\n\r\nalpha\r\n" +
                "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"keyterms[]\"\r\n\r\nnaïve\r\n" +
                "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"keyterms[]\"\r\n\r\nZoë\r\n" +
                "--BOUNDARY--\r\n",
            String(body, UTF_8),
        )
    }

    @Test
    fun `text plus file body has exact bytes, filename and audio content type`() {
        // Includes CR, LF and high bytes to prove the file is copied byte-for-byte, not as text.
        val audio = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, 0x0D, 0x0A, 0xFF.toByte(), 0x80.toByte(), 0x00)
        val wav = file("recording.wav", audio)

        val body = renderChecked(
            Multipart(boundary)
                .text("model", "m")
                .file("file", "recording.wav", "audio/wav", wav),
        )

        val expected = (
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"model\"\r\n\r\nm\r\n" +
                "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"recording.wav\"\r\n" +
                "Content-Type: audio/wav\r\n" +
                "\r\n"
            ).toByteArray(US_ASCII) + audio + "\r\n--BOUNDARY--\r\n".toByteArray(US_ASCII)
        assertArrayEquals(expected, body)
    }

    @Test
    fun `transcription-style body with fields, keyterms and file has exact bytes and length`() {
        // Mirrors what OpenRouterClient sends: model, language, two keyterms[] parts, then the audio.
        val audio = ByteArray(1_024) { (it % 251).toByte() }
        val wav = file("recording.wav", audio)
        val body = renderChecked(
            Multipart(boundary)
                .text("model", "assemblyai/universal-3-6-pro")
                .text("language", "en")
                .text("keyterms[]", "Kubernetes")
                .text("keyterms[]", "café")
                .file("file", "recording.wav", "audio/wav", wav),
        )
        val expected = (
            "--BOUNDARY\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nassemblyai/universal-3-6-pro\r\n" +
                "--BOUNDARY\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\nen\r\n" +
                "--BOUNDARY\r\nContent-Disposition: form-data; name=\"keyterms[]\"\r\n\r\nKubernetes\r\n" +
                "--BOUNDARY\r\nContent-Disposition: form-data; name=\"keyterms[]\"\r\n\r\ncafé\r\n" +
                "--BOUNDARY\r\nContent-Disposition: form-data; name=\"file\"; filename=\"recording.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n"
            ).toByteArray(UTF_8) + audio + "\r\n--BOUNDARY--\r\n".toByteArray(UTF_8)
        assertArrayEquals(expected, body)
    }

    @Test
    fun `empty file part has a matching length and an empty body section`() {
        val empty = file("empty.wav", ByteArray(0))
        val body = renderChecked(Multipart(boundary).file("file", "empty.wav", "audio/wav", empty))
        assertEquals(
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"empty.wav\"\r\n" +
                "Content-Type: audio/wav\r\n" +
                "\r\n" +
                "\r\n" +
                "--BOUNDARY--\r\n",
            String(body, UTF_8),
        )
    }

    @Test
    fun `large file streams through the copy buffer with an exact length`() {
        // Larger than the 64 KB copy buffer, so the copy loop runs more than once.
        val size = 200_000
        val audio = ByteArray(size) { (it * 31).toByte() }
        val wav = file("big.wav", audio)
        val body = renderChecked(Multipart(boundary).file("file", "big.wav", "audio/wav", wav))
        val headerLength = body.size - size - "\r\n--BOUNDARY--\r\n".length
        assertArrayEquals(audio, body.copyOfRange(headerLength, headerLength + size))
    }

    @Test
    fun `quotes in names are percent-encoded and line breaks are dropped`() {
        val wav = file("x.wav", byteArrayOf(1))
        val body = renderChecked(
            Multipart(boundary)
                .text("we\"ird\nname", "v")
                .file("file", "re\"c\r\nording.wav", "audio/wav", wav),
        )
        val text = String(body, UTF_8)
        assertTrue(text.contains("Content-Disposition: form-data; name=\"we%22irdname\"\r\n"))
        assertTrue(text.contains("Content-Disposition: form-data; name=\"file\"; filename=\"re%22cording.wav\"\r\n"))
    }
}

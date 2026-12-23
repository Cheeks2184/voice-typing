package com.voicetyping.net

import java.io.File
import java.io.OutputStream
import java.util.UUID

/**
 * Minimal multipart/form-data body (RFC 7578) with a precomputed length, so the upload
 * can use fixed-length streaming: the audio file is streamed from disk, never fully
 * loaded into memory, and the server knows the size up front.
 */
class Multipart(private val boundary: String = "vt-" + UUID.randomUUID().toString()) {

    private sealed interface Part
    private class TextPart(val name: String, val value: String) : Part
    private class FilePart(val name: String, val filename: String, val contentType: String, val file: File) : Part

    private val parts = mutableListOf<Part>()

    val contentType: String get() = "multipart/form-data; boundary=$boundary"

    fun text(name: String, value: String) = apply { parts += TextPart(name, value) }

    fun file(name: String, filename: String, contentType: String, file: File) =
        apply { parts += FilePart(name, filename, contentType, file) }

    private fun head(part: Part): ByteArray = when (part) {
        is TextPart ->
            "--$boundary\r\nContent-Disposition: form-data; name=\"${escape(part.name)}\"\r\n\r\n"
        is FilePart ->
            "--$boundary\r\nContent-Disposition: form-data; name=\"${escape(part.name)}\"; " +
                "filename=\"${escape(part.filename)}\"\r\nContent-Type: ${part.contentType}\r\n\r\n"
    }.toByteArray(Charsets.UTF_8)

    private fun bodyLength(part: Part): Long = when (part) {
        is TextPart -> part.value.toByteArray(Charsets.UTF_8).size.toLong()
        is FilePart -> part.file.length()
    }

    private val closing get() = "--$boundary--\r\n".toByteArray(Charsets.UTF_8)

    fun contentLength(): Long =
        parts.sumOf { head(it).size + bodyLength(it) + CRLF.size } + closing.size

    fun writeTo(out: OutputStream) {
        for (part in parts) {
            out.write(head(part))
            when (part) {
                is TextPart -> out.write(part.value.toByteArray(Charsets.UTF_8))
                is FilePart -> part.file.inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            out.write(CRLF)
        }
        out.write(closing)
        out.flush()
    }

    private fun escape(s: String) = s.replace("\"", "%22").replace("\r", "").replace("\n", "")

    private companion object {
        val CRLF = "\r\n".toByteArray(Charsets.US_ASCII)
    }
}

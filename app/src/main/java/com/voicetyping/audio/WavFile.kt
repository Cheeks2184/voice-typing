package com.voicetyping.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams 16-bit mono PCM to a .wav file on disk.
 *
 * Audio is written to disk as it arrives rather than held in memory, so a long
 * recording can't exhaust memory and a failed upload can be retried from the file.
 * The header is written with placeholder sizes first and patched in [close].
 */
class WavFile(private val file: File, private val sampleRate: Int) : AutoCloseable {

    private val out = RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(header(dataBytes = 0))
    }
    private var dataBytes = 0L
    private val scratch = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)

    val durationMs: Long get() = dataBytes / 2 * 1000 / sampleRate

    fun write(samples: ShortArray, count: Int) {
        var i = 0
        while (i < count) {
            scratch.clear()
            while (i < count && scratch.remaining() >= 2) {
                scratch.putShort(samples[i++])
            }
            out.write(scratch.array(), 0, scratch.position())
            dataBytes += scratch.position()
        }
    }

    override fun close() {
        out.seek(0)
        out.write(header(dataBytes))
        out.close()
    }

    private fun header(dataBytes: Long): ByteArray = header(sampleRate, dataBytes)

    companion object {
        const val HEADER_BYTES = 44

        /**
         * Turns raw 16-bit mono PCM (as some voice models return it) into a playable .wav
         * by putting the standard header in front. [raw] is left untouched.
         */
        fun wrapRawPcm(raw: File, wav: File, sampleRate: Int) {
            val dataBytes = raw.length() - raw.length() % 2 // whole samples only
            wav.outputStream().use { out ->
                out.write(header(sampleRate, dataBytes))
                raw.inputStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    var left = dataBytes
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        }

        private fun header(sampleRate: Int, dataBytes: Long): ByteArray =
            ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36 + dataBytes).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)                    // fmt chunk size
                putShort(1)                   // PCM
                putShort(1)                   // mono
                putInt(sampleRate)
                putInt(sampleRate * 2)        // byte rate (mono, 16-bit)
                putShort(2)                   // block align
                putShort(16)                  // bits per sample
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes.toInt())
            }.array()
    }
}

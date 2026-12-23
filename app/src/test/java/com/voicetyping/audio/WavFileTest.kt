package com.voicetyping.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unit tests for [WavFile]: the on-disk RIFF layout the speech service receives.
 * Each test writes a real file to a temporary folder and reads the bytes back.
 */
class WavFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Writes [samples] as one call, closes the file (which patches the header), and returns its bytes. */
    private fun writeWav(samples: ShortArray, sampleRate: Int = 16_000): ByteArray {
        val file = tmp.newFile()
        WavFile(file, sampleRate).use { it.write(samples, samples.size) }
        return file.readBytes()
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int) =
        String(bytes, offset, length, Charsets.US_ASCII)

    @Test
    fun `header is a canonical 44-byte RIFF WAVE header for 16 kHz mono 16-bit PCM`() {
        val n = 16_000
        val bytes = writeWav(ShortArray(n) { (it % 1000).toShort() })
        assertEquals(WavFile.HEADER_BYTES + 2 * n, bytes.size)
        assertEquals(44, WavFile.HEADER_BYTES)

        val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", ascii(bytes, 0, 4))
        assertEquals("RIFF chunk size = 36 + data bytes", 36 + 2 * n, h.getInt(4))
        assertEquals("WAVE", ascii(bytes, 8, 4))
        assertEquals("fmt ", ascii(bytes, 12, 4))
        assertEquals("fmt chunk size", 16, h.getInt(16))
        assertEquals("format tag: PCM", 1, h.getShort(20).toInt())
        assertEquals("channels: mono", 1, h.getShort(22).toInt())
        assertEquals("sample rate", 16_000, h.getInt(24))
        assertEquals("byte rate = rate * 2", 32_000, h.getInt(28))
        assertEquals("block align = 2", 2, h.getShort(32).toInt())
        assertEquals("bits per sample", 16, h.getShort(34).toInt())
        assertEquals("data", ascii(bytes, 36, 4))
        assertEquals("data chunk size = 2 bytes per sample", 2 * n, h.getInt(40))
    }

    @Test
    fun `header reflects a non-default sample rate`() {
        val bytes = writeWav(ShortArray(8_000), sampleRate = 8_000)
        val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8_000, h.getInt(24))
        assertEquals(16_000, h.getInt(28))
    }

    @Test
    fun `samples follow the header as little-endian 16-bit values`() {
        val samples = shortArrayOf(0x0102.toShort(), (-2).toShort(), Short.MAX_VALUE, Short.MIN_VALUE)
        val bytes = writeWav(samples)
        val expected = byteArrayOf(
            0x02, 0x01,
            0xFE.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0x7F,
            0x00, 0x80.toByte(),
        )
        assertArrayEquals(expected, bytes.copyOfRange(44, bytes.size))
    }

    @Test
    fun `samples survive the internal buffer boundary intact`() {
        // The writer batches through an 8 KB scratch buffer; 10 000 samples (20 000 bytes)
        // forces several flushes, so any off-by-one in batching would corrupt the data.
        val n = 10_000
        val samples = ShortArray(n) { (it * 3 - 15_000).toShort() }
        val bytes = writeWav(samples)
        val data = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            assertEquals("sample $i", samples[i], data.getShort())
        }
        assertEquals(44 + 2 * n, bytes.size)
    }

    @Test
    fun `empty recording has a valid header with zero data bytes`() {
        val bytes = writeWav(ShortArray(0))
        assertEquals(44, bytes.size)
        val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36, h.getInt(4))
        assertEquals(0, h.getInt(40))
    }

    @Test
    fun `only the first count samples are written`() {
        val file = tmp.newFile()
        WavFile(file, 16_000).use { it.write(ShortArray(16_000), 1_234) }
        val bytes = file.readBytes()
        assertEquals(44 + 2 * 1_234, bytes.size)
        assertEquals(2 * 1_234, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
    }

    @Test
    fun `durationMs tracks the samples written so far`() {
        val file = tmp.newFile()
        WavFile(file, 16_000).use { wav ->
            assertEquals(0L, wav.durationMs)
            wav.write(ShortArray(8_000), 8_000)
            assertEquals(500L, wav.durationMs)
            wav.write(ShortArray(8_000), 8_000)
            assertEquals(1_000L, wav.durationMs)
        }
    }

    @Test
    fun `durationMs rounds down to whole milliseconds`() {
        val file = tmp.newFile()
        WavFile(file, 16_000).use { wav ->
            wav.write(ShortArray(1_234), 1_234) // 1234 / 16 = 77.125 ms
            assertEquals(77L, wav.durationMs)
        }
    }
}

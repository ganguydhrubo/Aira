package com.ganguydhrubo.aira.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Conversion between 16-bit mono PCM and standard WAV (44-byte header + little-endian data): for the speech-to-text interface uploaded to a provider, or for reading back the built-in recording. */
object Wav {
    const val RATE = 16_000
    private const val HEADER = 44

    fun encode(pcm16: ShortArray, rate: Int = RATE): ByteArray {
        val dataSize = pcm16.size * 2
        val buf = ByteBuffer.allocate(HEADER + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)              // fmt chunk length
        buf.putShort(1)             // PCM
        buf.putShort(1)             // mono
        buf.putInt(rate)
        buf.putInt(rate * 2)        // bytes per second = sample rate x channels x 2 bytes
        buf.putShort(2)             // block alignment
        buf.putShort(16)            // bit depth
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        for (s in pcm16) buf.putShort(s)
        return buf.array()
    }

    /**
     * Takes the PCM samples (little-endian) out of a 16-bit mono WAV. It finds `data` chunk by chunk, so it can read even when there are other chunks before it (LIST and so on);
     * when no `data` chunk is found it treats the data after the standard 44-byte header. It does no resampling or mixing, and the format must be consistent with [encode].
     */
    fun decode(wav: ByteArray): ShortArray {
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val end = wav.size.toLong()
        var start = HEADER.toLong()
        var stop = end
        // Offsets are computed as Long: the chunk length is unsigned 32-bit, and a large length in a bad file must not overflow into a negative number or go out of bounds
        var off = 12L
        while (off + 8 <= end) {
            val id = String(wav, off.toInt(), 4, Charsets.US_ASCII)
            val len = buf.getInt(off.toInt() + 4).toLong() and 0xFFFF_FFFFL
            if (id == "data") {
                start = off + 8
                // A length beyond the file (the length was not written back during recording, or the file was truncated) is treated as reading to the end of the file
                stop = if (start + len > end) end else start + len
                break
            }
            off += 8 + len + (len and 1)
        }
        if (start >= stop) return ShortArray(0)
        val s = start.toInt()
        return ShortArray(((stop - start) / 2).toInt()) { i -> buf.getShort(s + 2 * i) }
    }

    /** An all-zero silent WAV, used to probe whether a model can transcribe (no real recording needed). */
    fun silence(ms: Int, rate: Int = RATE): ByteArray = encode(ShortArray(rate * ms / 1000), rate)
}

package com.ganguydhrubo.aira.core.screen.vision

/**
 * Image processing interface: the input is encoded image bytes (a screenshot PNG etc.), and the output is likewise encoded bytes.
 * The box coordinates [box] are [left, top, right, bottom], normalised to 0-999, the same basis as the bounds of screen-read elements.
 */
interface ImageOps {
    fun size(img: ByteArray): Pair<Int, Int>

    /** 8x8 grayscale average hash; the smaller the [hamming] distance between two frames, the more alike they are. */
    fun aHash(img: ByteArray): Long

    /** Compress before sending to the model: long side no more than [maxSide]. */
    fun toJpeg(img: ByteArray, maxSide: Int = 1280, quality: Int = 80): ByteArray

    /** Draw a red box at [expandPx] outside [box]. */
    fun drawFrame(img: ByteArray, box: IntArray, expandPx: Int = 3, strokePx: Int = 4): ByteArray

    fun crop(img: ByteArray, box: IntArray): ByteArray

    fun scale(img: ByteArray, factor: Double): ByteArray

    /** Per-pixel ARGB, row-major. */
    fun pixels(img: ByteArray): IntArray

    /** Almost entirely black: this is what a screenshot of a protected page looks like. */
    fun isMostlyBlack(img: ByteArray): Boolean
}

fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

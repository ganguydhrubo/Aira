package com.ganguydhrubo.aira.cap.phone.display

/** ROTATION_0/90/180/270 are 0/1/2/3 respectively. The physical buffer does not change, and at a quarter turn the logical display swaps width and height. */
internal data class DisplayFrameGeometry(val bufferWidth: Int, val bufferHeight: Int, val rotation: Int) {
    private val sideways get() = rotation == 1 || rotation == 3
    val width: Int get() = if (sideways) bufferHeight else bufferWidth
    val height: Int get() = if (sideways) bufferWidth else bufferHeight

    /** The viewport uses rotated logical coordinates; when adjusting the buffer the current rotation direction is kept. */
    fun resized(width: Int, height: Int): DisplayFrameGeometry =
        if (sideways) copy(bufferWidth = height, bufferHeight = width)
        else copy(bufferWidth = width, bufferHeight = height)

    /** Preview limited by the short side: portrait and landscape keep a similar pixel count, to avoid landscape being left with a strip of low-resolution picture. */
    fun previewWidth(shortSide: Int): Int =
        if (width > height) maxOf(1, (width.toLong() * shortSide / height).toInt()) else shortSide

    fun previewSize(maxWidth: Int): Pair<Int, Int> {
        val w = minOf(maxWidth, width)
        return w to maxOf(1, (height.toLong() * w / width).toInt())
    }
}

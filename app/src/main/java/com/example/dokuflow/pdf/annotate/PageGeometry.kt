package com.example.dokuflow.pdf.annotate

/**
 * Maps the editor's coordinates (points from the top-left of the page as displayed, i.e. with
 * /Rotate applied, relative to the crop box) to PDF user space.
 */
object PageGeometry {

    fun normalizeRotation(rotation: Int): Int = ((rotation % 360) + 360) % 360 / 90 * 90

    /** Displayed (width, height) of a crop box of [width] x [height] with [rotation] applied. */
    fun displaySize(rotation: Int, width: Float, height: Float): Pair<Float, Float> =
        if (normalizeRotation(rotation) % 180 == 0) width to height else height to width

    /**
     * The PDF matrix (a, b, c, d, e, f) that maps "display, y-up" coordinates — x from the left
     * edge, y from the bottom edge of the page as displayed — into user space for a page whose
     * crop box starts at ([left], [bottom]) and measures [width] x [height] (unrotated).
     */
    fun displayToUser(rotation: Int, left: Float, bottom: Float, width: Float, height: Float): FloatArray =
        when (normalizeRotation(rotation)) {
            90 -> floatArrayOf(0f, 1f, -1f, 0f, left + width, bottom)
            180 -> floatArrayOf(-1f, 0f, 0f, -1f, left + width, bottom + height)
            270 -> floatArrayOf(0f, -1f, 1f, 0f, left, bottom + height)
            else -> floatArrayOf(1f, 0f, 0f, 1f, left, bottom)
        }

    /** Applies [matrix] (as returned by [displayToUser]) to a point. */
    fun apply(matrix: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        (matrix[0] * x + matrix[2] * y + matrix[4]) to (matrix[1] * x + matrix[3] * y + matrix[5])
}

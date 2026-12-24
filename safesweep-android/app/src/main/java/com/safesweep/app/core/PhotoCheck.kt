package com.safesweep.app.core

import kotlin.math.abs

/** What we need to know about a photo, worked out from a tiny grey copy of it. */
data class PhotoInfo(val hash: Long, val brightness: Int, val sharpness: Double)

/** Pure picture maths, kept free of Android so it can be tested. */
object PhotoCheck {
    /** @param grey brightness 0..255 of each pixel, row by row. */
    fun analyse(grey: IntArray, width: Int, height: Int): PhotoInfo {
        require(width >= 9 && height >= 8 && grey.size == width * height)
        // Difference hash: 9x8 cells, is each cell brighter than the one to its right?
        val cells = Array(8) { cy ->
            IntArray(9) { cx ->
                var sum = 0L; var n = 0
                for (y in cy * height / 8 until (cy + 1) * height / 8)
                    for (x in cx * width / 9 until (cx + 1) * width / 9) { sum += grey[y * width + x]; n++ }
                (sum / n).toInt()
            }
        }
        var hash = 0L
        for (y in 0 until 8) for (x in 0 until 8) hash = (hash shl 1) or (if (cells[y][x] > cells[y][x + 1]) 1L else 0L)
        // Sharpness: how strongly neighbouring pixels differ anywhere in the picture (Laplacian variance).
        var sum = 0.0; var sq = 0.0; var n = 0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val l = (4 * grey[i] - grey[i - 1] - grey[i + 1] - grey[i - width] - grey[i + width]).toDouble()
            sum += l; sq += l * l; n++
        }
        val mean = sum / n
        return PhotoInfo(hash, (grey.sumOf { it.toLong() } / grey.size).toInt(), sq / n - mean * mean)
    }

    fun looksSame(a: PhotoInfo, b: PhotoInfo) =
        java.lang.Long.bitCount(a.hash xor b.hash) <= 6 && abs(a.brightness - b.brightness) <= 20

    /** Only clear failures. Returns the reason, or null if the photo looks fine. */
    fun problem(p: PhotoInfo): String? = when {
        p.brightness < 14 -> "Almost black"
        p.brightness > 243 -> "Almost white"
        p.sharpness < 12 -> "Very blurry"
        else -> null
    }
}

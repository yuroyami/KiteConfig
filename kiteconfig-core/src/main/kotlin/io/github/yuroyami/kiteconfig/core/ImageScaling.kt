package io.github.yuroyami.kiteconfig.core

import java.awt.image.BufferedImage

/**
 * The part [w] x [h] at ([x], [y]) of [src] scaled to [scaledW] x [scaledH].
 *
 * A side that gets smaller uses an exact area average, so each output pixel uses all
 * the source pixels under it and thin lines stay visible. A side that gets larger uses
 * a cubic curve. Colors are weighted by their alpha, so transparent pixels add no color.
 *
 * Java2D is not used here: its scaler reads 4x4 source pixels at every scale. Plain
 * arithmetic also gives the same pixels on every JDK and operating system.
 */
internal fun scaledPart(
    src: BufferedImage,
    scaledW: Int,
    scaledH: Int,
    x: Int,
    y: Int,
    w: Int,
    h: Int,
): BufferedImage {
    val columns = axisWeights(src.width, scaledW, x, w)
    val rows = axisWeights(src.height, scaledH, y, h)
    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val sourceRow = IntArray(src.width)
    val outRow = IntArray(w)
    val sums = DoubleArray(w * 4)
    // Neighboring output rows share up to four source rows.
    val cachedRows = Array(4) { DoubleArray(w * 4) }
    val cachedIndex = IntArray(4) { -1 }

    for (row in 0 until h) {
        sums.fill(0.0)
        val weights = rows.weights[row]
        for (tap in weights.indices) {
            val sourceY = rows.starts[row] + tap
            val slot = sourceY and 3
            if (cachedIndex[slot] != sourceY) {
                readArgbRow(src, sourceY, sourceRow)
                scaleRow(sourceRow, columns, cachedRows[slot])
                cachedIndex[slot] = sourceY
            }
            val weight = weights[tap]
            val scaledRow = cachedRows[slot]
            for (i in sums.indices) sums[i] += scaledRow[i] * weight
        }
        for (column in 0 until w) outRow[column] = toArgb(sums, column * 4)
        out.raster.setDataElements(0, row, w, 1, outRow)
    }
    return out
}

/** For each output pixel of one axis: the first source pixel, and the weight of it and its neighbors. */
private class AxisWeights(val starts: IntArray, val weights: Array<DoubleArray>)

private fun axisWeights(sourceSize: Int, scaledSize: Int, offset: Int, count: Int): AxisWeights {
    val starts = IntArray(count)
    val weights = Array(count) { index ->
        val target = offset + index
        if (scaledSize <= sourceSize) {
            // Whole numbers: output pixel t covers [t, t + 1) * sourceSize, and
            // source pixel s covers [s, s + 1) * scaledSize.
            val from = target.toLong() * sourceSize
            val to = from + sourceSize
            val first = (from / scaledSize).toInt()
            val last = ((to - 1) / scaledSize).toInt()
            starts[index] = first
            DoubleArray(last - first + 1) { tap ->
                val pixelStart = (first + tap).toLong() * scaledSize
                val overlap = minOf(to, pixelStart + scaledSize) - maxOf(from, pixelStart)
                overlap.toDouble() / sourceSize
            }
        } else {
            val center = (target + 0.5) * sourceSize / scaledSize - 0.5
            val base = Math.floor(center).toInt()
            val first = (base - 1).coerceIn(0, sourceSize - 1)
            val last = (base + 2).coerceIn(0, sourceSize - 1)
            starts[index] = first
            val taps = DoubleArray(last - first + 1)
            // Outside the image, the edge pixel repeats.
            for (source in base - 1..base + 2) {
                taps[source.coerceIn(first, last) - first] += cubic(center - source)
            }
            taps
        }
    }
    return AxisWeights(starts, weights)
}

/** The Catmull-Rom curve, the one that Java2D calls bicubic. */
private fun cubic(distance: Double): Double {
    val d = Math.abs(distance)
    return when {
        d < 1.0 -> (1.5 * d - 2.5) * d * d + 1.0
        d < 2.0 -> ((-0.5 * d + 2.5) * d - 4.0) * d + 2.0
        else -> 0.0
    }
}

/** Writes alpha, then red, green and blue times alpha, for each output column. */
private fun scaleRow(argb: IntArray, columns: AxisWeights, into: DoubleArray) {
    for (column in columns.starts.indices) {
        val start = columns.starts[column]
        val weights = columns.weights[column]
        var alpha = 0.0
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        for (tap in weights.indices) {
            val pixel = argb[start + tap]
            val weight = weights[tap] * (pixel ushr 24)
            if (weight == 0.0) continue
            alpha += weight
            red += weight * (pixel shr 16 and 0xff)
            green += weight * (pixel shr 8 and 0xff)
            blue += weight * (pixel and 0xff)
        }
        val at = column * 4
        into[at] = alpha
        into[at + 1] = red
        into[at + 2] = green
        into[at + 3] = blue
    }
}

private fun toArgb(sums: DoubleArray, at: Int): Int {
    val alpha = sums[at]
    val alphaByte = toByte(alpha)
    if (alphaByte == 0) return 0
    return (alphaByte shl 24) or (toByte(sums[at + 1] / alpha) shl 16) or
        (toByte(sums[at + 2] / alpha) shl 8) or toByte(sums[at + 3] / alpha)
}

private fun toByte(value: Double): Int = (value + 0.5).toInt().coerceIn(0, 255)

/** One row as plain ARGB. The two integer types skip the slow color model of [BufferedImage.getRGB]. */
internal fun readArgbRow(image: BufferedImage, y: Int, into: IntArray) {
    when (image.type) {
        BufferedImage.TYPE_INT_ARGB -> image.raster.getDataElements(0, y, image.width, 1, into)
        BufferedImage.TYPE_INT_RGB -> {
            image.raster.getDataElements(0, y, image.width, 1, into)
            for (i in 0 until image.width) into[i] = into[i] or (0xff shl 24)
        }
        else -> image.getRGB(0, y, image.width, 1, into, 0, image.width)
    }
}

/**
 * [image] halved as often as possible while it stays at least two times [largestTarget].
 *
 * Use it before many draws of the same large art. An even side halves exactly, so the
 * later area average sees the same art.
 */
internal fun halvedForTargets(image: BufferedImage, largestTarget: Int): BufferedImage {
    var width = image.width
    var height = image.height
    while (width % 2 == 0 && height % 2 == 0 && minOf(width, height) / 2 >= largestTarget * 2) {
        width /= 2
        height /= 2
    }
    return resize(image, width, height)
}

/** Lines per pixel that [maskedByRoundedCorners] measures. */
private const val MASK_LINES = 16

/**
 * [src] with elliptic corners of [radiusX] x [radiusY]. Edge pixels get partial alpha.
 *
 * Java2D never smooths a shape clip, so the covered part of each edge pixel is measured
 * here: exact along x, on [MASK_LINES] lines along y.
 */
internal fun maskedByRoundedCorners(src: BufferedImage, radiusX: Double, radiusY: Double): BufferedImage {
    val width = src.width
    val height = src.height
    val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val row = IntArray(width)
    val insets = DoubleArray(MASK_LINES)
    for (y in 0 until height) {
        readArgbRow(src, y, row)
        for (line in 0 until MASK_LINES) {
            insets[line] = cornerInset(y + (line + 0.5) / MASK_LINES, height, radiusX, radiusY)
        }
        for (x in 0 until width) {
            var covered = 0.0
            for (inset in insets) {
                covered += (minOf(x + 1.0, width - inset) - maxOf(x.toDouble(), inset)).coerceIn(0.0, 1.0)
            }
            if (covered == MASK_LINES.toDouble()) continue
            val alpha = toByte((row[x] ushr 24) * covered / MASK_LINES)
            row[x] = if (alpha == 0) 0 else (alpha shl 24) or (row[x] and 0xffffff)
        }
        out.raster.setDataElements(0, y, width, 1, row)
    }
    return out
}

/** How far the shape starts from the left and right side at height [y]. */
private fun cornerInset(y: Double, height: Int, radiusX: Double, radiusY: Double): Double {
    val intoCorner = maxOf(radiusY - y, radiusY - (height - y))
    if (intoCorner <= 0.0 || radiusY <= 0.0) return 0.0
    val part = intoCorner / radiusY
    return radiusX * (1.0 - Math.sqrt(1.0 - part * part))
}

/** Alpha up to this value cannot be seen on a plate, so it does not count as artwork. */
private const val INVISIBLE_ALPHA = 8

/** Distance from the center of [image] to the farthest visible point, in pixels of [image]. 0 when it is empty. */
internal fun visibleRadius(image: BufferedImage): Double {
    val centerX = image.width / 2.0
    val centerY = image.height / 2.0
    val row = IntArray(image.width)
    var farthest = 0.0
    for (y in 0 until image.height) {
        readArgbRow(image, y, row)
        val left = row.indexOfFirst { it ushr 24 > INVISIBLE_ALPHA }
        if (left < 0) continue
        val right = row.indexOfLast { it ushr 24 > INVISIBLE_ALPHA }
        // The outer corner of the pixel, so the whole pixel counts.
        val dx = maxOf(centerX - left, right + 1 - centerX)
        val dy = maxOf(centerY - y, y + 1 - centerY)
        farthest = maxOf(farthest, dx * dx + dy * dy)
    }
    return Math.sqrt(farthest)
}

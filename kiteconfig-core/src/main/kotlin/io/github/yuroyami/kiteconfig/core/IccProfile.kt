package io.github.yuroyami.kiteconfig.core

import java.nio.ByteBuffer

private const val ICC_HEADER_BYTES = 128
private const val MAX_ICC_TAGS = 1_024

/** The primaries of sRGB for a D50 white, as every sRGB profile stores them. Row by row: X, Y, Z. */
private val SRGB_TO_XYZ = doubleArrayOf(
    0.43607, 0.38515, 0.14307,
    0.22249, 0.71687, 0.06061,
    0.01392, 0.09708, 0.71410,
)

/** The small part of an ICC profile that a conversion of 8-bit colors to sRGB needs. */
internal class IccProfile private constructor(
    private val data: ByteBuffer,
    private val tags: Map<String, IntRange>,
) {
    /** `RGB ` or `GRAY` for the profiles a PNG can hold. */
    val colorSpace: String = data.signature(16)

    /** Null when the profile holds tables, works in Lab, or lacks a part. */
    fun arithmeticConversion(): SrgbConversion? {
        if (data.signature(20) != "XYZ " || tags.keys.any { it.startsWith("A2B") }) {
            return null
        }
        if (colorSpace == "GRAY") {
            val curve = curve("kTRC") ?: return null
            val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            return SrgbConversion(listOf(curve, curve, curve), identity)
        }
        val curves = listOf("rTRC", "gTRC", "bTRC").map { curve(it) ?: return null }
        val primaries = listOf("rXYZ", "gXYZ", "bXYZ").map { xyz(it) ?: return null }
        val toXyz = DoubleArray(9) { primaries[it % 3][it / 3] }
        return SrgbConversion(curves, multiply(inverse(SRGB_TO_XYZ), toXyz))
    }

    private fun xyz(tag: String): DoubleArray? {
        val range = tags[tag] ?: return null
        if (range.count() < 20 || data.signature(range.first) != "XYZ ") return null
        return DoubleArray(3) { data.fixed(range.first + 8 + it * 4) }
    }

    /** The light value from 0 to 1 for each of the 256 stored values. */
    private fun curve(tag: String): DoubleArray? {
        val range = tags[tag] ?: return null
        val size = range.count()
        val at = range.first
        if (size < 12) return null
        return when (data.signature(at)) {
            "curv" -> {
                val count = data.getInt(at + 8)
                when {
                    count < 0 || count > (size - 12) / 2 -> null
                    count == 0 -> DoubleArray(256) { it / 255.0 }
                    count == 1 -> {
                        val gamma = data.unsignedShort(at + 12) / 256.0
                        DoubleArray(256) { StrictMath.pow(it / 255.0, gamma) }
                    }
                    else -> DoubleArray(256) {
                        val position = it / 255.0 * (count - 1)
                        val index = position.toInt().coerceAtMost(count - 2)
                        val low = data.unsignedShort(at + 12 + index * 2) / 65535.0
                        val high = data.unsignedShort(at + 14 + index * 2) / 65535.0
                        low + (high - low) * (position - index)
                    }
                }
            }
            "para" -> parametricCurve(at, size)
            else -> null
        }
    }

    private fun parametricCurve(at: Int, size: Int): DoubleArray? {
        val type = data.unsignedShort(at + 8)
        val parameterCount = intArrayOf(1, 3, 4, 5, 7).getOrNull(type) ?: return null
        if (size < 12 + parameterCount * 4) return null
        val p = DoubleArray(7) { if (it < parameterCount) data.fixed(at + 12 + it * 4) else 0.0 }
        val (gamma, a, b, c, d) = p
        fun power(x: Double) = StrictMath.pow((a * x + b).coerceAtLeast(0.0), gamma)
        return DoubleArray(256) {
            val x = it / 255.0
            val light = when (type) {
                0 -> StrictMath.pow(x, gamma)
                1 -> if (a * x + b >= 0.0) power(x) else 0.0
                2 -> if (a * x + b >= 0.0) power(x) + c else c
                3 -> if (x >= d) power(x) else c * x
                else -> if (x >= d) power(x) + p[5] else c * x + p[6]
            }
            light.coerceIn(0.0, 1.0)
        }
    }

    companion object {
        /** Null when [bytes] is not a readable profile. */
        fun parse(bytes: ByteArray): IccProfile? {
            if (bytes.size < ICC_HEADER_BYTES + 4) return null
            val data = ByteBuffer.wrap(bytes)
            if (data.signature(36) != "acsp") return null
            val count = data.getInt(ICC_HEADER_BYTES)
            if (count !in 1..MAX_ICC_TAGS || ICC_HEADER_BYTES + 4 + count * 12 > bytes.size) return null
            val tags = (0 until count).associate { index ->
                val entry = ICC_HEADER_BYTES + 4 + index * 12
                val offset = data.getInt(entry + 4)
                val size = data.getInt(entry + 8)
                if (offset < 0 || size < 4 || offset > bytes.size - size) return null
                data.signature(entry) to (offset until offset + size)
            }
            return IccProfile(data, tags)
        }
    }
}

/** Light curves, then a matrix, then the sRGB curve. */
internal class SrgbConversion(private val curves: List<DoubleArray>, private val matrix: DoubleArray) {

    fun rgb(color: Int): Int {
        val red = curves[0][color shr 16 and 0xff]
        val green = curves[1][color shr 8 and 0xff]
        val blue = curves[2][color and 0xff]
        return (channel(0, red, green, blue) shl 16) or (channel(3, red, green, blue) shl 8) or
            channel(6, red, green, blue)
    }

    /**
     * True when no color moves by more than one step. Most art has an sRGB profile, and
     * the rounding inside the profile must not change its pixels.
     */
    fun isAlmostIdentity(): Boolean {
        for (value in 0..255) if (!isStable(value * 0x010101)) return false
        for (red in 0..255 step 51) for (green in 0..255 step 51) for (blue in 0..255 step 51) {
            if (!isStable((red shl 16) or (green shl 8) or blue)) return false
        }
        return true
    }

    private fun isStable(color: Int): Boolean {
        val converted = rgb(color)
        return (0..16 step 8).all { Math.abs((color shr it and 0xff) - (converted shr it and 0xff)) <= 1 }
    }

    private fun channel(row: Int, red: Double, green: Double, blue: Double): Int {
        val light = matrix[row] * red + matrix[row + 1] * green + matrix[row + 2] * blue
        return SRGB_BYTES[(light.coerceIn(0.0, 1.0) * SRGB_BYTES.lastIndex + 0.5).toInt()].toInt() and 0xff
    }

    private companion object {
        /** The stored sRGB value for a light value from 0 to 1. */
        val SRGB_BYTES = ByteArray(65_536) {
            val light = it / 65_535.0
            val stored = if (light <= 0.0031308) light * 12.92 else 1.055 * StrictMath.pow(light, 1 / 2.4) - 0.055
            (stored * 255 + 0.5).toInt().toByte()
        }
    }
}

private fun ByteBuffer.signature(at: Int): String =
    String(ByteArray(4) { get(at + it) }, Charsets.ISO_8859_1)

private fun ByteBuffer.fixed(at: Int): Double = getInt(at) / 65536.0

private fun ByteBuffer.unsignedShort(at: Int): Int = getShort(at).toInt() and 0xffff

private fun multiply(left: DoubleArray, right: DoubleArray): DoubleArray = DoubleArray(9) { index ->
    val row = index / 3 * 3
    val column = index % 3
    left[row] * right[column] + left[row + 1] * right[column + 3] + left[row + 2] * right[column + 6]
}

private fun inverse(m: DoubleArray): DoubleArray {
    val determinant = m[0] * (m[4] * m[8] - m[5] * m[7]) -
        m[1] * (m[3] * m[8] - m[5] * m[6]) +
        m[2] * (m[3] * m[7] - m[4] * m[6])
    return doubleArrayOf(
        m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
        m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
        m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3],
    ).also { for (i in it.indices) it[i] /= determinant }
}

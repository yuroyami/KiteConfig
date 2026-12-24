package io.github.yuroyami.kiteconfig.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** A PNG written by hand, because ImageIO cannot write every encoding or a color profile. */
internal fun pngBytes(
    width: Int,
    height: Int,
    colorType: Int,
    bitDepth: Int,
    palette: ByteArray? = null,
    transparency: ByteArray? = null,
    profile: ByteArray? = null,
    row: (y: Int) -> ByteArray,
): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    chunk(out, "IHDR") {
        writeInt(width)
        writeInt(height)
        write(byteArrayOf(bitDepth.toByte(), colorType.toByte(), 0, 0, 0))
    }
    if (profile != null) {
        chunk(out, "iCCP") {
            write("profile".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0, 0))
            write(deflate { sink -> sink(profile) })
        }
    }
    if (palette != null) chunk(out, "PLTE") { write(palette) }
    if (transparency != null) chunk(out, "tRNS") { write(transparency) }
    val pixels = deflate { sink ->
        for (y in 0 until height) {
            sink(byteArrayOf(0))
            sink(row(y))
        }
    }
    chunk(out, "IDAT") { write(pixels) }
    chunk(out, "IEND") { }
    return out.toByteArray()
}

private fun chunk(out: ByteArrayOutputStream, type: String, content: DataOutputStream.() -> Unit) {
    val body = ByteArrayOutputStream()
    DataOutputStream(body).use {
        it.write(type.toByteArray(Charsets.US_ASCII))
        it.content()
    }
    val bytes = body.toByteArray()
    DataOutputStream(out).apply {
        writeInt(bytes.size - 4)
        write(bytes)
        writeInt(CRC32().apply { update(bytes) }.value.toInt())
    }
}

private fun deflate(write: ((ByteArray) -> Unit) -> Unit): ByteArray {
    val deflater = Deflater(Deflater.BEST_SPEED)
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    write { bytes ->
        deflater.setInput(bytes)
        while (!deflater.needsInput()) out.write(buffer, 0, deflater.deflate(buffer))
    }
    deflater.finish()
    while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
    deflater.end()
    return out.toByteArray()
}

/** A small ICC profile with the given tags. */
internal fun iccBytes(connectionSpace: String, tags: Map<String, ByteArray>, colorSpace: String = "RGB "): ByteArray {
    val dataStart = 128 + 4 + tags.size * 12
    val size = dataStart + tags.values.sumOf { it.size }
    val out = ByteArrayOutputStream()
    DataOutputStream(out).apply {
        fun ascii(value: String) = write(value.toByteArray(Charsets.US_ASCII))
        writeInt(size)
        ascii("none")
        writeInt(0x04000000)
        ascii("mntr")
        ascii(colorSpace)
        ascii(connectionSpace)
        // The date, 12 bytes.
        for (part in intArrayOf(2026, 1, 1, 0, 0, 0)) writeShort(part)
        ascii("acsp")
        write(ByteArray(28))
        // The D50 white of the connection space.
        for (value in doubleArrayOf(0.9642, 1.0, 0.8249)) writeInt((value * 65536 + 0.5).toInt())
        write(ByteArray(48))
        writeInt(tags.size)
        var offset = dataStart
        tags.forEach { (name, data) ->
            ascii(name)
            writeInt(offset)
            writeInt(data.size)
            offset += data.size
        }
        tags.values.forEach { write(it) }
    }
    return out.toByteArray()
}

private fun tag(type: String, content: DataOutputStream.() -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    DataOutputStream(out).apply {
        write(type.toByteArray(Charsets.US_ASCII))
        writeInt(0)
        content()
    }
    return out.toByteArray()
}

private fun DataOutputStream.fixed(vararg values: Double) =
    values.forEach { writeInt(Math.round(it * 65536).toInt()) }

/** Display P3 as macOS writes it: three primaries for a D50 white, and the sRGB curve. */
internal fun displayP3Profile(): ByteArray {
    val curve = tag("para") {
        writeInt(3 shl 16)
        fixed(2.4, 1 / 1.055, 0.055 / 1.055, 1 / 12.92, 0.04045)
    }
    return iccBytes(
        "XYZ ",
        mapOf(
            "rXYZ" to tag("XYZ ") { fixed(0.51512, 0.24120, -0.00105) },
            "gXYZ" to tag("XYZ ") { fixed(0.29198, 0.69225, 0.04189) },
            "bXYZ" to tag("XYZ ") { fixed(0.15710, 0.06657, 0.78407) },
            "rTRC" to curve,
            "gTRC" to curve,
            "bTRC" to curve,
        ),
    )
}

/** A gray profile where light is the square of the stored value. */
internal fun squareGrayProfile(): ByteArray =
    iccBytes("XYZ ", mapOf("kTRC" to tag("curv") { writeInt(1); writeShort(2 * 256) }), colorSpace = "GRAY")

/** A profile made of tables that gives the same middle gray for every color. */
internal fun tableProfile(): ByteArray = iccBytes(
    "Lab ",
    mapOf(
        "A2B0" to tag("mft1") {
            write(byteArrayOf(3, 3, 2, 0))
            fixed(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            repeat(3) { for (value in 0..255) write(value) }
            repeat(8) { write(byteArrayOf(128.toByte(), 128.toByte(), 128.toByte())) }
            repeat(3) { for (value in 0..255) write(value) }
        },
    ),
)

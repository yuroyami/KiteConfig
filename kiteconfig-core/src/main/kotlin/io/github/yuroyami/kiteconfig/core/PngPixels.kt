package io.github.yuroyami.kiteconfig.core

import java.awt.Rectangle
import java.awt.color.CMMException
import java.awt.color.ColorSpace
import java.awt.color.ICC_Profile
import java.awt.image.BufferedImage
import java.awt.image.ColorConvertOp
import java.awt.image.ComponentColorModel
import java.awt.image.DataBuffer
import java.awt.image.IndexColorModel
import java.awt.image.Raster
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.imageio.ImageReader

/** Pixels decoded at once. Larger art is read in bands, so the slow decoded form stays small. */
private const val MAX_BAND_PIXELS = 8 * 1024 * 1024

/** Limit for an unpacked color profile, so a small file cannot fill the memory. */
private const val MAX_PROFILE_BYTES = 4 * 1024 * 1024

/**
 * The image of [reader] as 8-bit sRGB in `TYPE_INT_ARGB`, or `TYPE_INT_RGB` when it has no alpha.
 *
 * ImageIO returns a different image type for each PNG encoding. Gray with alpha comes in
 * a linear gray color space, and 16-bit art has no fast draw path. One plain type gives
 * every encoding of the same art the same pixels, and the same speed.
 */
internal fun readPngAsSrgb(reader: ImageReader, bytes: ByteArray): BufferedImage {
    val width = reader.getWidth(0)
    val height = reader.getHeight(0)
    val bandHeight = (MAX_BAND_PIXELS / width).coerceIn(1, height)
    val row = IntArray(width)
    var result: BufferedImage? = null
    for (top in 0 until height step bandHeight) {
        val param = reader.defaultReadParam
        param.sourceRegion = Rectangle(0, top, width, minOf(bandHeight, height - top))
        val band = reader.read(0, param) ?: throw IllegalArgumentException("The PNG decoded to no image.")
        val target = result ?: BufferedImage(
            width,
            height,
            if (band.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB,
        ).also { result = it }
        val rows = StoredRows(band)
        for (y in 0 until band.height) {
            rows.read(y, row)
            target.raster.setDataElements(0, top + y, width, 1, row)
        }
    }
    val image = checkNotNull(result)
    // Byte 25 of a PNG is the color type: 0 is gray, 4 is gray with alpha.
    val gray = bytes[25].toInt() == 0 || bytes[25].toInt() == 4
    embeddedProfile(bytes)?.let { convertToSrgb(image, it, gray) }
    return image
}

/** Reads the stored sample values as ARGB, with no color conversion. */
private class StoredRows(private val image: BufferedImage) {
    private val model = image.colorModel
    private val palette = (model as? IndexColorModel)?.let { index -> IntArray(index.mapSize, index::getRGB) }
    private val bands = image.raster.numBands
    private val samples = IntArray(image.width * bands)
    private val limits = IntArray(bands) { (1 shl image.sampleModel.getSampleSize(it)) - 1 }

    fun read(y: Int, into: IntArray) {
        val width = image.width
        if (palette == null && model !is ComponentColorModel) {
            image.getRGB(0, y, width, 1, into, 0, width)
            return
        }
        image.raster.getPixels(0, y, width, 1, samples)
        if (palette != null) {
            for (x in 0 until width) into[x] = palette.getOrElse(samples[x]) { 0 }
            return
        }
        val hasAlpha = bands == 2 || bands == 4
        for (x in 0 until width) {
            val at = x * bands
            val alpha = if (hasAlpha) sample(at, bands - 1) else 255
            val red = sample(at, 0)
            into[x] = (alpha shl 24) or (red shl 16) or if (bands < 3) {
                (red shl 8) or red
            } else {
                (sample(at, 1) shl 8) or sample(at, 2)
            }
        }
    }

    private fun sample(at: Int, band: Int): Int {
        val limit = limits[band]
        val value = samples[at + band]
        return when (limit) {
            255 -> value
            // The same rounding as below, without a division for each sample of 16-bit art.
            65_535 -> (value * 255 + 32_895) ushr 16
            else -> (value * 255 + limit / 2) / limit
        }
    }
}

/** The unpacked `iCCP` chunk, or null when there is none or it is damaged. */
private fun embeddedProfile(png: ByteArray): ByteArray? {
    val buffer = ByteBuffer.wrap(png)
    var at = 8
    while (at + 12 <= png.size) {
        val length = buffer.getInt(at)
        val data = at + 8
        if (length < 0 || length > png.size - data - 4) return null
        when (String(png, at + 4, 4, Charsets.ISO_8859_1)) {
            // The profile must stand before the palette and the image data.
            "IDAT", "PLTE" -> return null
            "iCCP" -> {
                val nameEnd = (data until minOf(data + 80, data + length)).firstOrNull { png[it].toInt() == 0 } ?: return null
                // One zero byte ends the name, one byte holds the compression method.
                val packed = nameEnd + 2
                if (packed > data + length) return null
                return inflate(png, packed, data + length - packed)
            }
        }
        at = data + length + 4
    }
    return null
}

private fun inflate(source: ByteArray, offset: Int, length: Int): ByteArray? {
    val inflater = Inflater()
    try {
        inflater.setInput(source, offset, length)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val count = inflater.inflate(buffer)
            if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
            if (out.size() + count > MAX_PROFILE_BYTES) return null
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    } catch (_: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
}

/**
 * Converts the pixels of [image] from [profile] to sRGB, in place.
 *
 * Profiles made of three primaries and curves cover Display P3, Adobe RGB and every sRGB
 * variant. They are converted with plain arithmetic, so each JDK gives the same pixels.
 * Only the rare table based profile goes through the color engine of the JDK. A damaged
 * profile, or one for another kind of image, is ignored and the values are read as sRGB.
 */
private fun convertToSrgb(image: BufferedImage, profile: ByteArray, gray: Boolean) {
    val icc = IccProfile.parse(profile) ?: return
    if ((icc.colorSpace == "GRAY") != gray) return
    val convert = icc.arithmeticConversion()
    if (convert != null) {
        if (convert.isAlmostIdentity()) return
        val row = IntArray(image.width)
        for (y in 0 until image.height) {
            readArgbRow(image, y, row)
            var lastIn = 0
            var lastOut = convert.rgb(0)
            for (x in row.indices) {
                val color = row[x] and 0xffffff
                if (color != lastIn) {
                    lastIn = color
                    lastOut = convert.rgb(color)
                }
                row[x] = (row[x] and (0xff shl 24)) or lastOut
            }
            image.raster.setDataElements(0, y, image.width, 1, row)
        }
    } else if (!gray) {
        convertWithJdk(image, profile)
    }
}

private fun convertWithJdk(image: BufferedImage, profile: ByteArray) {
    try {
        val operation = ColorConvertOp(
            arrayOf(ICC_Profile.getInstance(profile), ICC_Profile.getInstance(ColorSpace.CS_sRGB)),
            null,
        )
        val width = image.width
        val source = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, width, 1, 3, null)
        val target = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, width, 1, 3, null)
        val row = IntArray(width)
        val samples = IntArray(width * 3)
        for (y in 0 until image.height) {
            readArgbRow(image, y, row)
            for (x in 0 until width) {
                samples[x * 3] = row[x] shr 16 and 0xff
                samples[x * 3 + 1] = row[x] shr 8 and 0xff
                samples[x * 3 + 2] = row[x] and 0xff
            }
            source.setPixels(0, 0, width, 1, samples)
            operation.filter(source, target)
            target.getPixels(0, 0, width, 1, samples)
            for (x in 0 until width) {
                row[x] = (row[x] and (0xff shl 24)) or (samples[x * 3] shl 16) or
                    (samples[x * 3 + 1] shl 8) or samples[x * 3 + 2]
            }
            image.raster.setDataElements(0, y, width, 1, row)
        }
    } catch (_: CMMException) {
        // The JDK refuses the profile before the first row, so the pixels are unchanged.
    } catch (_: IllegalArgumentException) {
        // Not a profile the JDK can read.
    }
}

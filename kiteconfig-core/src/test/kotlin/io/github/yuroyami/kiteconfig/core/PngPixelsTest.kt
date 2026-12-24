package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.color.ColorSpace
import java.awt.color.ICC_Profile
import java.io.File
import java.time.Duration

class PngPixelsTest {
    @TempDir
    lateinit var directory: File

    private fun firstPixel(png: ByteArray): String {
        val file = directory.resolve("logo.png").apply { writeBytes(png) }
        return "%08x".format(readBoundedLogoPng(file, "foreground").getRGB(0, 0))
    }

    private fun flat(
        colorType: Int,
        bitDepth: Int,
        vararg pixel: Int,
        palette: ByteArray? = null,
        transparency: ByteArray? = null,
        profile: ByteArray? = null,
    ): ByteArray = pngBytes(1, 1, colorType, bitDepth, palette, transparency, profile) {
        ByteArray(pixel.size) { pixel[it].toByte() }
    }

    @Test
    fun `the same gray has the same pixel in every PNG encoding`() {
        val gray = 0x80
        val palette = byteArrayOf(0, 0, 0, 0x80.toByte(), 0x80.toByte(), 0x80.toByte())
        val encodings = mapOf(
            "gray 8" to flat(0, 8, gray),
            "gray 16" to flat(0, 16, gray, gray),
            "rgb 8" to flat(2, 8, gray, gray, gray),
            "rgb 16" to flat(2, 16, gray, gray, gray, gray, gray, gray),
            "palette 1" to flat(3, 1, 0x80, palette = palette),
            "palette 2" to flat(3, 2, 0x40, palette = palette),
            "palette 4" to flat(3, 4, 0x10, palette = palette),
            "palette 8" to flat(3, 8, 1, palette = palette),
            "gray alpha 8" to flat(4, 8, gray, 255),
            "gray alpha 16" to flat(4, 16, gray, gray, 255, 255),
            "rgba 8" to flat(6, 8, gray, gray, gray, 255),
            "rgba 16" to flat(6, 16, gray, gray, gray, gray, gray, gray, 255, 255),
        )

        encodings.forEach { (name, png) -> assertEquals("ff808080", firstPixel(png), name) }
    }

    @Test
    fun `small gray depths cover the whole range`() {
        assertEquals("ffffffff", firstPixel(flat(0, 1, 0x80)))
        assertEquals("ffaaaaaa", firstPixel(flat(0, 2, 0x80)))
        assertEquals("ff888888", firstPixel(flat(0, 4, 0x80)))
    }

    @Test
    fun `partial alpha and a transparent color survive`() {
        val gray = 0x80
        val palette = byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte())

        assertEquals("40808080", firstPixel(flat(4, 8, gray, 0x40)))
        assertEquals("40808080", firstPixel(flat(4, 16, gray, gray, 0x40, 0x40)))
        assertEquals("40808080", firstPixel(flat(6, 16, gray, gray, gray, gray, gray, gray, 0x40, 0x40)))
        assertEquals("40808080", firstPixel(flat(3, 8, 0, palette = palette, transparency = byteArrayOf(0x40))))
        val transparentGray = flat(0, 8, gray, transparency = byteArrayOf(0, 0x80.toByte()))
        assertTrue(firstPixel(transparentGray).startsWith("00"), firstPixel(transparentGray))
    }

    @Test
    fun `art without alpha says so`() {
        val file = directory.resolve("opaque.png").apply { writeBytes(flat(2, 16, 1, 1, 2, 2, 3, 3)) }

        assertEquals(false, readBoundedLogoPng(file, "foreground").colorModel.hasAlpha())
    }

    @Test
    fun `an embedded Display P3 profile is converted to sRGB`() {
        // The expected colors come from littleCMS.
        val colors = mapOf(
            intArrayOf(230, 40, 40) to intArrayOf(251, 0, 18),
            intArrayOf(128, 200, 90) to intArrayOf(103, 202, 71),
            intArrayOf(10, 20, 30) to intArrayOf(7, 20, 31),
        )
        colors.forEach { (stored, expected) ->
            val converted = firstPixel(flat(2, 8, *stored, profile = displayP3Profile())).toLong(16).toInt()
            assertNear(expected[0], converted shr 16 and 0xff)
            assertNear(expected[1], converted shr 8 and 0xff)
            assertNear(expected[2], converted and 0xff)
        }
        assertEquals("ffffffff", firstPixel(flat(2, 8, 255, 255, 255, profile = displayP3Profile())))
        assertEquals("ff000000", firstPixel(flat(2, 8, 0, 0, 0, profile = displayP3Profile())))
    }

    @Test
    fun `an embedded gray profile is converted to sRGB`() {
        // 0.5 squared is 0.25 of the light, and sRGB stores that as 137.
        val converted = firstPixel(flat(4, 8, 128, 255, profile = squareGrayProfile())).toLong(16).toInt()

        assertNear(137, converted and 0xff)
        assertEquals(converted and 0xff, converted shr 16 and 0xff)
    }

    @Test
    fun `a table based profile is converted too`() {
        val converted = firstPixel(flat(2, 8, 230, 40, 40, profile = tableProfile())).toLong(16).toInt()

        for (shift in listOf(0, 8, 16)) assertNear(119, converted shr shift and 0xff, tolerance = 4)
    }

    @Test
    fun `an sRGB profile changes no pixel`() {
        val profile = ICC_Profile.getInstance(ColorSpace.CS_sRGB).data
        val png = pngBytes(256, 4, 2, 8, profile = profile) { y ->
            ByteArray(256 * 3) { i ->
                val value = i / 3
                (if (y == 3 || y == i % 3) value else 255 - value).toByte()
            }
        }
        val file = directory.resolve("srgb.png").apply { writeBytes(png) }

        val image = readBoundedLogoPng(file, "foreground")

        for (value in 0..255) {
            assertEquals(0xff shl 24 or value * 0x010101, image.getRGB(value, 3), "gray $value")
            assertEquals(value, image.getRGB(value, 0) shr 16 and 0xff, "red $value")
            assertEquals(255 - value, image.getRGB(value, 0) and 0xff, "blue $value")
        }
    }

    @Test
    fun `a damaged or unfitting profile is ignored`() {
        val damaged = displayP3Profile().apply { fill(0x7f, 128, size) }

        listOf(damaged, ByteArray(10), displayP3Profile().copyOf(200), squareGrayProfile()).forEach { profile ->
            assertEquals("ffe62828", firstPixel(flat(2, 8, 230, 40, 40, profile = profile)))
        }
        assertEquals("ff808080", firstPixel(flat(0, 8, 128, profile = displayP3Profile())))
    }

    /** Large art is decoded in bands. Every row must land in its own place. */
    @Test
    fun `large art keeps its rows in order`() {
        val png = pngBytes(4096, 4096, 0, 16) { y ->
            ByteArray(4096 * 2) { if (it % 2 == 0) (y / 16).toByte() else 0 }
        }
        val file = directory.resolve("large.png").apply { writeBytes(png) }

        val image = readBoundedLogoPng(file, "foreground")

        for (y in 0 until 4096 step 16) assertNear(y / 16, image.getRGB(4095, y + 8) and 0xff, tolerance = 1)
    }

    /** The test JVM has the default heap of 512 MB. */
    @Test
    fun `16-bit art of the largest size renders in a default heap and in time`() {
        fun art(shift: Int) = directory.resolve("art$shift.png").apply {
            writeBytes(
                pngBytes(4096, 4096, 6, 16) { y ->
                    val row = ByteArray(4096 * 8)
                    row.fill(0x55, (y + shift) % 2048 * 8, ((y + shift) % 2048 + 2048) * 8)
                    row
                },
            )
        }
        val files = listOf(art(0), art(700), art(1400))
        assertTrue(Runtime.getRuntime().maxMemory() <= 512L * 1024 * 1024, "the heap is no longer the default")

        assertTimeout(Duration.ofSeconds(60)) {
            val (foreground, overlay, background) =
                files.map { readBoundedLogoPngSnapshot(it, "logo").reducedFor(LARGEST_ANDROID_ICON).image }
            val icons = renderAndroidLauncherIcons(applyLogoOverlay(foreground, overlay), background, 0.66, true)
            assertEquals(24, icons.size)
        }
    }

    private fun assertNear(expected: Int, actual: Int, tolerance: Int = 2) =
        assertTrue(Math.abs(expected - actual) <= tolerance, "expected about $expected, got $actual")
}

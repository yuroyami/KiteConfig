package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.imageio.ImageIO

class ImageScalingTest {

    private fun art(width: Int, height: Int = width, draw: Graphics2D.() -> Unit): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).withGraphics(draw)

    private fun alpha(argb: Int) = argb ushr 24

    @Test
    fun `a checkerboard of single pixels becomes an even half`() {
        val board = BufferedImage(1023, 1023, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 1023) for (x in 0 until 1023) if ((x + y) % 2 == 0) board.setRGB(x, y, Color.BLACK.rgb)

        val small = resize(board, 48, 48)

        for (y in 0 until 48) for (x in 0 until 48) {
            assertTrue(alpha(small.getRGB(x, y)) in 125..130, "alpha ${alpha(small.getRGB(x, y))} at $x,$y")
            assertEquals(0, small.getRGB(x, y) and 0xffffff, "a transparent pixel added its color")
        }
    }

    /** The reference counts the source pixels under each output pixel, with no resampling code. */
    @Test
    fun `a thin ring keeps every line at small icon sizes`() {
        val side = 3840
        val ring = art(side) {
            color = Color(20, 30, 60)
            stroke = BasicStroke(60f)
            draw(Ellipse2D.Double(280.0, 280.0, 3280.0, 3280.0))
            drawLine(400, 1800, 3400, 2100)
        }
        for (size in listOf(16, 24, 32, 48)) {
            val small = resize(ring, size, size)
            val cell = side / size
            for (y in 0 until size) for (x in 0 until size) {
                var sum = 0L
                for (sy in y * cell until (y + 1) * cell) for (sx in x * cell until (x + 1) * cell) {
                    sum += alpha(ring.getRGB(sx, sy))
                }
                val expected = sum.toDouble() / (cell * cell)
                assertTrue(
                    Math.abs(expected - alpha(small.getRGB(x, y))) <= 0.51,
                    "size $size at $x,$y: expected $expected, got ${alpha(small.getRGB(x, y))}",
                )
            }
        }
    }

    @Test
    fun `an enlarged flat color stays flat and opaque`() {
        val large = resize(art(3, 5) { color = Color(12, 34, 56); fillRect(0, 0, 3, 5) }, 100, 90)

        for (y in 0 until 90) for (x in 0 until 100) assertEquals(Color(12, 34, 56).rgb, large.getRGB(x, y))
    }

    @Test
    fun `scaled sides are exact for every source size`() {
        val boxes = listOf(16, 48, 72, 96, 108, 144, 162, 192, 216, 324, 432, 512, 824, 1024)
        for (box in boxes) for (side in 1..4096) {
            assertEquals(box, coveringSide(side, side, box, box), "cover $side in $box")
            assertEquals(box, containedSide(side, side, box, box), "contain $side in $box")
            for (other in intArrayOf(1, 347, 1500, 4096)) {
                val cover = coveringSide(side, other, box, box) to coveringSide(other, side, box, box)
                assertTrue(minOf(cover.first, cover.second) == box, "cover ${side}x$other in $box: $cover")
                val contain = containedSide(side, other, box, box) to containedSide(other, side, box, box)
                assertTrue(maxOf(contain.first, contain.second) == box, "contain ${side}x$other in $box: $contain")
                assertTrue(minOf(contain.first, contain.second) >= 1, "contain ${side}x$other in $box: $contain")
            }
        }
    }

    @Test
    fun `a background of any size reaches the last row and column of each icon`() {
        for (size in listOf(347, 750, 941, 1250, 1500, 2500, 3000)) {
            val background = art(size) { color = Color.RED; fillRect(0, 0, size, size) }
            val icons = renderAndroidLauncherIcons(art(64) { }, background, 0.66, emitMonochrome = false)
            icons.filterKeys { it.endsWith("/ic_launcher.png") || it.endsWith("_background.png") }.forEach { (path, png) ->
                val icon = ImageIO.read(ByteArrayInputStream(png))
                assertEquals(Color.RED.rgb, icon.getRGB(icon.width - 1, icon.height / 2), "$size px, right of $path")
                assertEquals(Color.RED.rgb, icon.getRGB(icon.width / 2, icon.height - 1), "$size px, bottom of $path")
            }
        }
    }

    /** The overflow of a strip would need a scaled image of billions of pixels. */
    @Test
    fun `a narrow background covers the icon`() {
        val strip = art(1, 4096) { color = Color.RED; fillRect(0, 0, 1, 4096) }

        val icon = art(1024) { drawCover(strip, 0, 0, 1024, 1024) }

        assertEquals(Color.RED.rgb, icon.getRGB(1023, 1023))
        assertEquals(Color.RED.rgb, icon.getRGB(0, 0))
    }

    @Test
    fun `round icons and rounded corners have smooth edges`() {
        val square = art(48) { color = Color.RED; fillRect(0, 0, 48, 48) }
        for (masked in listOf(applyCircleMask(square), applyRoundedRectMask(square, 0.225))) {
            val alphas = masked.getRGB(0, 0, 48, 48, null, 0, 48).map(::alpha)
            assertTrue(alphas.filter { it in 1..254 }.toSet().size > 5, "alpha values: ${alphas.toSet()}")
            assertEquals(Color.RED.rgb, masked.getRGB(24, 24))
            assertTrue(alpha(masked.getRGB(24, 0)) >= 250, "the side does not reach the edge")
            assertEquals(0, alpha(masked.getRGB(0, 0)))
            // The shape is the same from all four sides.
            for (y in 0 until 48) for (x in 0 until 48) {
                assertEquals(masked.getRGB(x, y), masked.getRGB(47 - x, y))
                assertEquals(masked.getRGB(x, y), masked.getRGB(x, 47 - y))
            }
        }
    }

    @Test
    fun `the macOS icon keeps the border of the icon grid`() {
        val icon = macOsGridIcon(art(1024) { color = Color.RED; fillRect(0, 0, 1024, 1024) })

        assertEquals(1024, icon.width)
        for (y in 0 until 1024) for (x in 0 until 1024) {
            if (x < 100 || y < 100 || x >= 924 || y >= 924) assertEquals(0, alpha(icon.getRGB(x, y)), "$x,$y")
        }
        for (middle in listOf(100 to 512, 923 to 512, 512 to 100, 512 to 923)) {
            assertEquals(Color.RED.rgb, icon.getRGB(middle.first, middle.second))
        }
        assertEquals(0, alpha(icon.getRGB(110, 110)), "the corner is not rounded")
    }

    @Test
    fun `square art shrinks until its corners are inside the circle`() {
        for (canvas in listOf(288, 432, 576, 864, 1152)) {
            val icon = padToSafeCircle(art(512) { color = Color.RED; fillRect(0, 0, 512, 512) }, canvas, 192.0 / 288)
            val center = canvas / 2.0
            for (y in 0 until canvas) for (x in 0 until canvas) {
                if (alpha(icon.getRGB(x, y)) == 0) continue
                val dx = maxOf(center - x, x + 1 - center)
                val dy = maxOf(center - y, y + 1 - center)
                assertTrue(Math.hypot(dx, dy) <= canvas / 3.0, "$canvas px: visible at $x,$y")
            }
            assertEquals(Color.RED.rgb, icon.getRGB(canvas / 2, canvas / 2))
        }
    }

    @Test
    fun `round art keeps its splash size`() {
        val round = art(512) { color = Color.RED; fill(Ellipse2D.Double(0.0, 0.0, 512.0, 512.0)) }

        val before = padToSafeZone(round, 1152, 192.0 / 288)
        val after = padToSafeCircle(round, 1152, 192.0 / 288)

        assertEquals(
            before.getRGB(0, 0, 1152, 1152, null, 0, 1152).toList(),
            after.getRGB(0, 0, 1152, 1152, null, 0, 1152).toList(),
        )
        assertEquals(1152, padToSafeCircle(art(8) { }, 1152, 192.0 / 288).width, "empty art")
    }

    /**
     * The installer compares files by their hash, so each JDK must make the same pixels.
     * A change here means that installed icons change: raise the renderer fingerprint versions.
     */
    @Test
    fun `the pixels of a known icon set are pinned`() {
        val mark = BufferedImage(700, 500, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 500) for (x in 0 until 700) {
            if ((x / 37 + y / 23) % 3 != 0) mark.setRGB(x, y, (x * y % 256 shl 24) or (x * 91 + y * 57 and 0xffffff))
        }
        val plate = BufferedImage(333, 341, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 341) for (x in 0 until 333) plate.setRGB(x, y, x * 1031 + y * 77 and 0xffffff)

        val digest = MessageDigest.getInstance("SHA-256")
        val icons = renderAndroidLauncherIcons(mark, plate, 0.66, emitMonochrome = false)
        icons.filterKeys { it.endsWith(".png") }.values.map { ImageIO.read(ByteArrayInputStream(it)) }
            .plus(macOsGridIcon(resize(plate, 1024, 1024)))
            .forEach { image ->
                val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                val bytes = ByteBuffer.allocate(pixels.size * 4).also { it.asIntBuffer().put(pixels) }
                digest.update(bytes.array())
            }

        assertEquals("85c358bc7724564d17bd33a5c885df5b9e0a3837c8915275ab88fc5475534345", digest.digest().joinToString("") { "%02x".format(it) })
    }
}

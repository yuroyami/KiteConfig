package io.github.yuroyami.kiteconfig

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Reads the splash files that the tasks write, so a call site with the wrong platform cannot pass. */
class SplashPerPlatformFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val catalog get() = projectDir.resolve("iosApp/iosApp/Assets.xcassets")

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text.trimIndent()) }
    }

    private fun writeArt(path: String, color: Color) {
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply { this.color = color; fillRect(0, 0, 64, 64); dispose() }
        ImageIO.write(image, "PNG", projectDir.resolve(path).apply { parentFile.mkdirs() })
    }

    private fun run(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")
        .build()

    private fun writeIosProject(body: String) {
        write("settings.gradle.kts", """rootProject.name = "splash"""")
        write("build.gradle.kts", "plugins { id(\"io.github.yuroyami.kiteconfig\") }\nkiteConfig {\n$body\n}")
        write(
            "iosApp/iosApp/Info.plist",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0">
            <dict>
            	<key>CFBundleExecutable</key>
            	<string>App</string>
            </dict>
            </plist>
            """,
        )
    }

    private fun colorset() = catalog.resolve("KiteSplashBackground.colorset/Contents.json").readText()

    @Test
    fun `iOS takes its own splash values and not the Android ones`() {
        writeArt("art/root.png", Color.RED)
        writeArt("art/ios.png", Color.GREEN)
        writeIosProject(
            """
            splash {
                enabled = true
                image = file("art/root.png")
                backgroundColor = "#111111"
                dark { backgroundColor = "#222222" }
            }
            ios { splash { image = file("art/ios.png"); backgroundColor = "#00FF00" } }
            android { splash { backgroundColor = "#ABCDEF" } }
            """,
        )

        run("kiteApplyIos")

        val colors = colorset()
        assertTrue(colors.contains("\"green\" : \"1.000\""), colors)
        assertFalse(colors.contains("0.804"), "the Android color reached iOS: $colors")
        // The shared dark color still applies.
        assertTrue(colors.contains("\"red\" : \"0.133\""), colors)
        val art = ImageIO.read(catalog.resolve("KiteSplashImage.imageset/KiteSplashImage.png"))
        assertEquals(Color.GREEN.rgb, art.getRGB(32, 32))
    }

    @Test
    fun `a splash that only iOS declares is installed without its dark variant`() {
        writeArt("art/ios.png", Color.GREEN)
        writeIosProject(
            """
            splash { dark { image = file("art/ios.png"); backgroundColor = "#222222" } }
            ios {
                splash {
                    enabled = true
                    image = file("art/ios.png")
                    backgroundColor = "#00FF00"
                    dark { enabled = false }
                }
            }
            """,
        )

        run("kiteApplyIos")

        assertFalse(colorset().contains("appearances"), colorset())
        assertFalse(catalog.resolve("KiteSplashImage.imageset/KiteSplashImage-dark.png").exists())
        val images = catalog.resolve("KiteSplashImage.imageset/Contents.json").readText()
        assertFalse(images.contains("appearances"), images)
    }

    @Test
    fun `desktop takes its own splash values and not the Android ones`() {
        writeArt("art/root.png", Color.RED)
        writeArt("art/desktop.png", Color.BLUE)
        write(
            "settings.gradle.kts",
            """
            pluginManagement { repositories { mavenCentral(); gradlePluginPortal(); google() } }
            dependencyResolutionManagement { repositories { mavenCentral(); google() } }
            rootProject.name = "splash"
            include(":desktopApp")
            """,
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("org.jetbrains.kotlin.plugin.compose") apply false
                id("org.jetbrains.compose") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                only(desktop)
                splash { enabled = true; image = file("art/root.png"); backgroundColor = "#111111" }
                desktop { splash { image = file("art/desktop.png"); backgroundColor = "#00FF00" } }
                android { splash { backgroundColor = "#ABCDEF" } }
            }
            """,
        )
        write(
            "desktopApp/build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("org.jetbrains.kotlin.plugin.compose")
                id("org.jetbrains.compose")
            }
            kotlin { jvm() }
            compose.desktop { application { mainClass = "MainKt" } }
            """,
        )

        run(":desktopApp:kiteInternalDesktopSplash")

        val splash = projectDir.resolve("desktopApp/build").walkTopDown().single { it.name == "splash.png" }
        val image = ImageIO.read(splash)
        assertEquals(Color.GREEN.rgb, image.getRGB(0, 0))
        assertEquals(Color.BLUE.rgb, image.getRGB(image.width / 2, image.height / 2))
    }
}

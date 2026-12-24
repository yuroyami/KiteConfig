package io.github.yuroyami.kiteconfig

import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The four-line setup of the README on a project in the shape of the Kotlin Multiplatform wizard.
 *
 * The files are written by hand after that shape. The shared module has a JVM target only, so the
 * test needs no Android SDK and no Kotlin/Native download. Xcode itself does not run here.
 */
class WizardProjectFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val pbxproj get() = projectDir.resolve("iosApp/iosApp.xcodeproj/project.pbxproj")
    private val plist get() = projectDir.resolve("iosApp/iosApp/Info.plist")

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text) }
    }

    private fun fixture(path: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$path")) { "fixture $path is missing" }
            .bufferedReader().use { it.readText() }

    private fun run(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--configuration-cache", "--configuration-cache-problems=fail", "--stacktrace")
        .build()

    @BeforeEach
    fun writeProject() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = "Wizard"
            include(":shared")
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("io.github.yuroyami.kiteconfig")
                kotlin("multiplatform") apply false
            }
            kiteConfig {
                appName = "Jetzy"
                appId   = "com.example.jetzy"
                version = "1.4.0"
                autoApply = true
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle.kts",
            """
            plugins { kotlin("multiplatform") }
            kotlin { jvm() }
            """.trimIndent(),
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", fixture("WizardApp.xcodeproj/project.pbxproj"))
        write("iosApp/Configuration/Config.xcconfig", fixture("WizardApp/Configuration/Config.xcconfig"))
        write("iosApp/iosApp/Info.plist", fixture("WizardApp/iosApp/Info.plist"))
    }

    @Test
    fun `an IDE sync puts the four values into both configurations and a second one changes nothing`() {
        val xcconfig = projectDir.resolve("iosApp/Configuration/Config.xcconfig").readText()

        run(":shared:prepareKotlinIdeaImport")

        val synced = pbxproj.readText()
        listOf(
            "PRODUCT_NAME = Jetzy;",
            "PRODUCT_BUNDLE_IDENTIFIER = com.example.jetzy;",
            "MARKETING_VERSION = 1.4.0;",
            "CURRENT_PROJECT_VERSION = 1001004000;",
        ).forEach { setting ->
            assertEquals(2, synced.lines().count { it.trim() == setting }, "$setting\n$synced")
        }
        val syncedPlist = plist.readText()
        listOf("CFBundleDisplayName", "CFBundleShortVersionString", "CFBundleVersion").forEach {
            assertTrue("<key>$it</key>" in syncedPlist, syncedPlist)
        }
        // The user's own files stay the source for everything else.
        assertEquals(xcconfig, projectDir.resolve("iosApp/Configuration/Config.xcconfig").readText())

        val second = run(":shared:prepareKotlinIdeaImport")
        assertEquals(synced, pbxproj.readText())
        assertEquals(syncedPlist, plist.readText())
        assertFalse(second.output.contains("[kiteConfig] selected"), second.output)
    }

    @Test
    fun `kiteCheck reports drift before the apply and passes after it`() {
        fun finding(): String {
            val report = projectDir.resolve("build/reports/kiteconfig/diagnostics.json").readText()
            return Regex("""\{[^{}]*"KTCNFG021"[^{}]*\}""").find(report)?.value.orEmpty()
        }

        GradleRunner.create().withProjectDir(projectDir).withPluginClasspath().withArguments("kiteCheck").buildAndFail()
        assertTrue(finding().contains("PRODUCT_BUNDLE_IDENTIFIER"), finding())

        run("kiteApplyIos")
        GradleRunner.create().withProjectDir(projectDir).withPluginClasspath().withArguments("kiteCheck").run()
        assertTrue(finding().contains("\"PASS\""), finding())
    }
}

package io.github.yuroyami.kiteconfig

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Runs the real iOS tasks and reads the Info.plist they leave behind. */
class IosInfoPlistFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val defaultPlist get() = projectDir.resolve("iosApp/iosApp/Info.plist")
    private val catalog get() = projectDir.resolve("iosApp/iosApp/Assets.xcassets")

    private val oldPlist = """
        |<?xml version="1.0" encoding="UTF-8"?>
        |<plist version="1.0">
        |<dict>
        |	<key>CFBundleName</key>
        |	<string>Old</string>
        |	<key>CFBundleShortVersionString</key>
        |	<string>1.0</string>
        |	<key>CFBundleVersion</key>
        |	<string>1</string>
        |	<key>NSCameraUsageDescription</key>
        |	<string></string>
        |</dict>
        |</plist>
        |
    """.trimMargin()

    private val splash = """
        splash { enabled = true; image = file("art/splash.png"); backgroundColor = "#111111" }
    """.trimIndent()

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text) }
    }

    private fun configure(body: String) {
        write("settings.gradle.kts", "rootProject.name = \"plist\"")
        write("build.gradle.kts", "plugins { id(\"io.github.yuroyami.kiteconfig\") }\nkiteConfig {\n$body\n}")
        projectDir.resolve("art").mkdirs()
        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "PNG", projectDir.resolve("art/splash.png"))
    }

    private fun writeXcodeProject(plistSetting: String? = null) = write(
        "iosApp/iosApp.xcodeproj/project.pbxproj",
        """
        {
        	objects = {
        		AA00000000000000000000AA = {
        			isa = PBXNativeTarget;
        			name = App;
        			buildConfigurationList = AA00000000000000000000A1;
        			productType = "com.apple.product-type.application";
        		};
        		AA00000000000000000000A1 = {
        			isa = XCConfigurationList;
        			buildConfigurations = ( AA00000000000000000000A2, );
        		};
        		AA00000000000000000000A2 = {
        			isa = XCBuildConfiguration;
        			buildSettings = { ${plistSetting?.let { "INFOPLIST_FILE = $it; " }.orEmpty()}PRODUCT_NAME = Old; };
        			name = Release;
        		};
        		EE00000000000000000000EE = {
        			isa = PBXProject;
        			knownRegions = ( Base, en, );
        			targets = ( AA00000000000000000000AA, );
        		};
        	};
        	rootObject = EE00000000000000000000EE;
        }
        """.trimIndent() + "\n",
    )

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")

    @Test
    fun `values that only iOS declares reach the plist`() {
        writeXcodeProject()
        write("iosApp/iosApp/Info.plist", oldPlist)
        configure("""ios { appName = "IosName"; version = "2.0.0" }""")

        val result = runner("kiteApplyIos", "kiteInternalPlistClean").build()

        val plist = defaultPlist.readText()
        assertTrue(plist.contains("<string>\$(MARKETING_VERSION)</string>"), plist)
        assertTrue(plist.contains("<string>\$(CURRENT_PROJECT_VERSION)</string>"), plist)
        assertTrue(plist.contains("<key>CFBundleName</key>\n\t<string>\$(PRODUCT_NAME)</string>"), plist)
        assertTrue(plist.contains("<string></string>"), "an unmanaged key was spelled anew: $plist")
        assertEquals(TaskOutcome.SUCCESS, result.task(":kiteInternalPlistClean")?.outcome)
        runner("kiteApplyIos").build()
        assertEquals(plist, defaultPlist.readText(), "a second run changed the plist")
    }

    @Test
    fun `a locale list alone reaches the plist`() {
        writeXcodeProject()
        write("iosApp/iosApp/Info.plist", oldPlist)
        configure("""locales { tags = listOf("en", "fr") }""")

        runner("kiteApplyIos").build()

        val plist = defaultPlist.readText()
        assertTrue(plist.contains("<key>CFBundleLocalizations</key>"), plist)
        assertTrue(plist.contains("<string>fr</string>"), plist)
        assertTrue(plist.contains("<string>1.0</string>"), "a version nobody declared was replaced: $plist")
    }

    @Test
    fun `turning the splash off takes its plist entries and folders back out`() {
        writeXcodeProject()
        write("iosApp/iosApp/Info.plist", oldPlist)
        configure(splash)
        runner("kiteApplyIos").build()
        assertTrue(defaultPlist.readText().contains("KiteSplashImage"))
        assertTrue(catalog.resolve("KiteSplashImage.imageset/KiteSplashImage.png").isFile)

        configure("splash { enabled = false }")
        runner("kiteApplyIos").build()

        val plist = defaultPlist.readText()
        assertFalse(plist.contains("KiteSplash"), plist)
        assertFalse(plist.contains("UIImageRespectsSafeAreaInsets"), plist)
        assertTrue(plist.contains("<key>UILaunchScreen</key>"), plist)
        assertEquals(emptyList<String>(), catalog.list().orEmpty().filter { it.startsWith("KiteSplash") })
        runner("kiteApplyIos").build()
        assertEquals(plist, defaultPlist.readText(), "a second run changed the plist")
    }

    @Test
    fun `a splash or a plist flag without a source plist fails before anything is installed`() {
        writeXcodeProject()
        configure("$splash\nios { infoPlist { proMotion = true } }")

        val apply = runner("kiteApplyIos").buildAndFail()

        assertTrue(apply.output.contains("needs a source Info.plist"), apply.output)
        assertTrue(apply.output.contains("splash { enabled }, ios { infoPlist { proMotion } }"), apply.output)
        assertTrue(apply.output.contains("ios { infoPlist { path } }"), apply.output)
        assertFalse(catalog.exists(), "assets were installed that nothing refers to")
        val check = runner("kiteCheck").buildAndFail()
        assertTrue(check.output.contains("KTCNFG090"), check.output)
    }

    @Test
    fun `a splash in a project without an iOS app installs nothing`() {
        configure(splash)

        val result = runner("kiteApplyIos").build()

        assertTrue(result.output.contains("The iOS splash was not installed"), result.output)
        assertFalse(projectDir.resolve("iosApp").exists(), "apply created an iOS tree")
    }

    @Test
    fun `the default plist is the one that the Xcode target names`() {
        writeXcodeProject("\"\$(SRCROOT)/Config/App-Info.plist\"")
        write("iosApp/Config/App-Info.plist", oldPlist)
        configure("""appName = "Demo"""")

        runner("kiteApplyIos").build()

        val plist = projectDir.resolve("iosApp/Config/App-Info.plist").readText()
        assertTrue(plist.contains("<string>\$(PRODUCT_NAME)</string>"), plist)
        assertFalse(defaultPlist.exists())
    }

    @Test
    fun `a chosen plist that Xcode does not read is kept with a warning`() {
        writeXcodeProject("Config/App-Info.plist")
        write("iosApp/Config/App-Info.plist", oldPlist)
        write("iosApp/iosApp/Info.plist", oldPlist)
        configure("""appName = "Demo"; ios { infoPlist { path = file("iosApp/iosApp/Info.plist") } }""")

        val result = runner("kiteApplyIos").build()

        assertTrue(result.output.contains("the Xcode target reads iosApp/Config/App-Info.plist"), result.output)
        assertTrue(defaultPlist.readText().contains("\$(PRODUCT_NAME)"))
        assertEquals(oldPlist, projectDir.resolve("iosApp/Config/App-Info.plist").readText())
    }
}

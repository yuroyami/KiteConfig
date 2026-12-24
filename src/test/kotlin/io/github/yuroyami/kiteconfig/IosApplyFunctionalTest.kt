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

/** Runs the real iOS tasks and reads the files they leave behind. */
class IosApplyFunctionalTest {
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

    private fun findings(): String {
        return runner("kiteDoctor").build().output
    }

    @Test
    fun `a new foreground scale makes the installed icons stale`() {
        writeXcodeProject()
        fun icons(scale: String, debugScale: String) = configure(
            """
            logo { foreground = file("art/splash.png"); background = color("#112233") }
            ios { logo { foregroundScale = $scale } }
            debug { logo { foreground = file("art/splash.png"); background = color("#445566"); foregroundScale = $debugScale } }
            ios { debug { configurations = listOf("Release") } }
            """.trimIndent(),
        )
        icons("0.9", "0.8")
        runner("kiteApplyIos").build()
        findings().let {
            assertTrue(it.contains("[PASS] KTCNFG022"), it)
            assertTrue(it.contains("[PASS] KTCNFG025"), it)
        }

        icons("0.3", "0.8")
        findings().let {
            assertTrue(it.contains("[FAIL] KTCNFG022"), it)
            assertTrue(it.contains("[PASS] KTCNFG025"), it)
        }

        icons("0.9", "0.2")
        findings().let {
            assertTrue(it.contains("[PASS] KTCNFG022"), it)
            assertTrue(it.contains("[FAIL] KTCNFG025"), it)
        }
    }

    @Test
    fun `an edit in Xcode keeps the configuration cache of other builds`() {
        writeXcodeProject()
        configure("""logo { foreground = file("art/splash.png"); background = color("#112233") }""")
        runner("help", "--configuration-cache").build()

        val project = projectDir.resolve("iosApp/iosApp.xcodeproj/project.pbxproj")
        project.appendText("// edited in Xcode\n")
        val second = runner("help", "--configuration-cache").build()

        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
    }

    @Test
    fun `a shared module rename lists the lines that it leaves`() {
        writeXcodeProject()
        write("iosApp/Podfile", "pod 'ComposeApp', :path => '../ComposeApp', :configurations => ['Debug']\n")
        write("iosApp/iosApp/A.swift", "import ComposeApp\n@preconcurrency import ComposeApp\nlet a = ComposeApp.Foo()\n")
        write("iosApp/iosApp/B.swift", "import Foundation\nlet broken = \"never closed\n")
        configure("""ios { renameSharedModule(from = "ComposeApp", to = "Shared") }""")

        val result = runner("kiteApplyIos").build()

        listOf("Podfile:1: ", "iosApp/A.swift:2: ", "iosApp/A.swift:3: ").forEach {
            assertTrue(result.output.contains("- $it"), "$it is missing: ${result.output}")
        }
        assertTrue(projectDir.resolve("iosApp/iosApp/A.swift").readText().startsWith("import Shared\n"))

        write("iosApp/iosApp/C.swift", "import ComposeApp\nlet broken = \"never closed\n")
        val refused = runner("kiteApplyIos").buildAndFail()
        assertTrue(refused.output.contains("iosApp/C.swift, line 2: "), refused.output)
    }

    /** The name of a target is free, so the link task of `iosArm64("phone")` does not say iOS. */
    @Test
    fun `an iOS framework of a target with a custom name applies the plan`() {
        configure("""appName = "Demo"; autoApply = true""")
        projectDir.resolve("settings.gradle.kts").appendText(
            "\ndependencyResolutionManagement { repositories { mavenCentral() } }\ninclude(\":shared\")\n",
        )
        projectDir.resolve("build.gradle.kts").apply {
            writeText(readText().replace("plugins { ", "plugins { id(\"org.jetbrains.kotlin.multiplatform\") apply false; "))
        }
        write(
            "shared/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin {
                iosArm64("phone").binaries.framework()
                macosArm64("desk").binaries.framework()
            }
            """.trimIndent(),
        )

        val phone = runner(":shared:linkDebugFrameworkPhone", "--dry-run").build()
        assertTrue(phone.output.contains(":kiteApplyIos SKIPPED"), phone.output)
        val desk = runner(":shared:linkDebugFrameworkDesk", "--dry-run").build()
        assertFalse(desk.output.contains(":kiteApplyIos"), desk.output)
    }
}

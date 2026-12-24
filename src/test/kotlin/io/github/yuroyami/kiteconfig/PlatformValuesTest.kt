package io.github.yuroyami.kiteconfig

import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Every rule and every write reads the value that its own platform receives. */
class PlatformValuesTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        File(projectDir, path).also { it.parentFile.mkdirs() }.writeText(content.trimIndent())
    }

    private fun run(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")
        .build()

    private fun failures(configure: KiteConfigExtension.() -> Unit): List<String> {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        val ext = project.extensions.getByType(KiteConfigExtension::class.java)
        ext.configure()
        return KiteConfigPlugin().collectModelFailures(ext).map { it.message.orEmpty() }
    }

    private val pbxproj = """
        // !${'$'}*UTF8*${'$'}!
        {
            objects = {
                AA00000000000000000000AA = {
                    isa = PBXNativeTarget;
                    name = "Phone";
                    buildConfigurationList = AA00000000000000000000A1;
                    productType = "com.apple.product-type.application";
                };
                AA00000000000000000000A1 = {
                    isa = XCConfigurationList;
                    buildConfigurations = (
                        AA00000000000000000000A2,
                    );
                };
                AA00000000000000000000A2 = {
                    isa = XCBuildConfiguration;
                    buildSettings = {
                        CURRENT_PROJECT_VERSION = 1;
                        MARKETING_VERSION = 0.0.1;
                        PRODUCT_BUNDLE_IDENTIFIER = com.example.fixture;
                        PRODUCT_NAME = Phone;
                    };
                    name = Debug;
                };
                EE00000000000000000000EE = {
                    isa = PBXProject;
                    knownRegions = (
                        Base,
                        en,
                    );
                };
            };
            rootObject = EE00000000000000000000EE;
        }
    """

    @Test
    fun `an identifier of the ios block alone reaches the Xcode project`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { ios { appName = "Lite"; appId = "com.example.lite"; version = "2.0.0" } }
            """,
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", pbxproj)

        run("kiteApplyIos")

        val written = File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").readText()
        assertTrue("PRODUCT_BUNDLE_IDENTIFIER = com.example.lite;" in written, written)
    }

    @Test
    fun `an identifier or a name of one block is validated`() {
        assertTrue(failures { ios.appId.set("not an id") }.isNotEmpty())
        assertTrue(failures { android.appId.set("not an id") }.isNotEmpty())
        assertTrue(failures { ios.appName.set(" ") }.isNotEmpty())
        assertEquals(emptyList<String>(), failures { ios.appId.set("com.example.my-app") })
    }

    @Test
    fun `a minor SDK level needs its major level`() {
        assertTrue(failures { android.compileSdkMinor.set(1) }.single().contains("needs compileSdk"))
        assertEquals(emptyList<String>(), failures { android.compileSdk.set(36); android.compileSdkMinor.set(1) })
    }

    @Test
    fun `the plist upkeep runs for a name of the ios block alone`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        val ext = project.extensions.getByType(KiteConfigExtension::class.java)
        ext.android.appName.set("Droid")
        assertFalse(ext.effectiveSanitizeIosProject.get())
        ext.ios.appName.set("Phone")
        assertTrue(ext.effectiveSanitizeIosProject.get())
    }

    /** A published app keeps its Windows upgrade code when desktop gets an identifier of its own. */
    @Test
    fun `the upgrade code comes from the shared identifier when there is one`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        val ext = project.extensions.getByType(KiteConfigExtension::class.java)
        ext.desktop.appId.set("com.example.desk")
        assertEquals("com.example.desk", ext.upgradeUuidSeed.get())
        ext.appId.set("com.example.app")
        assertEquals("com.example.app", ext.upgradeUuidSeed.get())
    }

    @Test
    fun `a rule stops at the platform that opted out`() {
        assertEquals(emptyList<String>(), failures {
            appName.set("Demo")
            version.set("1.4.0")
            appId.set("com.example.demo")
            ios { xcodeTargets("A", "B"); appId { enabled.set(false) } }
        })
        assertEquals(emptyList<String>(), failures {
            version.set("1.2.3-beta.1")
            android { version { buildNumber.set("5") } }
            ios { version { enabled.set(false) } }
            desktop { version { enabled.set(false) } }
        })
        assertEquals(emptyList<String>(), failures {
            version.set("1.4.150")
            android { version { enabled.set(false) } }
            ios { version { buildNumber.set("5") } }
            desktop { version { enabled.set(false) } }
        })
        assertTrue(failures {
            appId.set("com.example.demo")
            ios { xcodeTargets("A", "B") }
            android { appId { enabled.set(false) } }
        }.single().contains("multiple application targets"))
    }

    @Test
    fun `an icon of the ios block alone is installed on iOS`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { ios { logo { foreground = file("art/logo.png"); background = color("#102A43") } } }
            """,
        )
        File(projectDir, "art").mkdirs()
        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "PNG", File(projectDir, "art/logo.png"))
        File(projectDir, "iosApp/iosApp/Assets.xcassets").mkdirs()

        run("help")
        run("kiteApplyIos")

        assertTrue(File(projectDir, "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png").isFile)
    }

    @Test
    fun `each platform is asked for the art it receives`() {
        val art = File("art/logo.png")
        assertEquals(emptyList<String>(), failures {
            logo { foreground.set(art) }
            android { logo { background.set(color("#101014")) } }
            ios { logo { background.set(color("#FFFFFF")) } }
        })
        val missing = failures {
            logo { foreground.set(art) }
            android { logo { background.set(color("#101014")) } }
        }.single()
        assertTrue("no background on ios" in missing, missing)
        assertTrue(failures {
            ios { logo { foreground.set(art); background.set(color("blue")) } }
        }.isNotEmpty())
        assertTrue(failures {
            logo { foreground.set(art); background.set(color("#101014")) }
            ios { logo { foregroundScale.set(1.5) } }
        }.isNotEmpty())
    }
}

package io.github.yuroyami.kiteconfig.core

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Compatibility coverage on complete project files.
 *
 * `RealApp` comes from the Ruby xcodeproj library, with object version 46. The other
 * fixtures are written by hand in the shape of newer projects. Xcode saved none of them.
 */
class RealXcodeProjectCompatibilityTest {

    @TempDir
    lateinit var tempDir: File

    private fun fixture(name: String): String = checkNotNull(
        javaClass.getResourceAsStream("/fixtures/$name.xcodeproj/project.pbxproj"),
    ) { "fixture $name is missing" }.bufferedReader().use { it.readText() }

    /** The lines [after] has and [before] does not, without their indentation. Fails when a line of [before] is gone. */
    private fun addedLines(before: String, after: String): List<String> {
        val rest = ArrayDeque(before.lines())
        val added = after.lines().filter { line ->
            if (rest.firstOrNull() == line) { rest.removeFirst(); false } else true
        }
        assertTrue(rest.isEmpty(), "a line of the original changed or is gone: ${rest.firstOrNull()}")
        return added.map(String::trim)
    }

    /** A wizard project states its name, id and versions only in Config.xcconfig. The target gets its own. */
    @Test
    fun `a wizard project gets the settings that only its xcconfig states`() {
        val original = fixture("WizardApp")
        fun rewrite(text: String) = rewritePbxproj(
            original = text,
            marketingVersion = "1.2.0",
            buildNumber = "1001002000",
            appName = "Jetzy",
            bundleId = "com.example.jetzy",
            locales = listOf("en"),
            appIconName = "AppIcon",
            configurationOverrides = mapOf("Debug" to PbxConfigurationOverride(bundleId = "com.example.jetzy.debug")),
        )

        val first = rewrite(original)

        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(emptyList<String>(), first.warnings)
        fun settings(bundleId: String) = listOf(
            "CURRENT_PROJECT_VERSION = 1001002000;",
            "MARKETING_VERSION = 1.2.0;",
            "PRODUCT_BUNDLE_IDENTIFIER = $bundleId;",
            "PRODUCT_NAME = Jetzy;",
        )
        assertEquals(settings("com.example.jetzy.debug") + settings("com.example.jetzy"), addedLines(original, first.text))
        // git on Windows checks the fixture out with CRLF, and the rewrite keeps the line ends.
        val end = if ("\r\n" in original) "\r\n" else "\n"
        assertTrue("\n\t\t\t\tCURRENT_PROJECT_VERSION = 1001002000;$end\t\t\t\tDEVELOPMENT_ASSET_PATHS" in first.text, first.text)

        val second = rewrite(first.text)
        assertEquals(first.text, second.text)
        assertEquals(emptySet<String>(), second.changedSettings)
    }

    /** Every value of [key] in file order. Debug comes before Release in each target. */
    private fun values(text: String, key: String): List<String> =
        Regex("\\t$key = (.*);").findAll(text).map { it.groupValues[1] }.toList()

    @Test
    fun `embedded bundles keep the id prefix and the versions of the application`() {
        val original = fixture("ExtensionApp")
        fun rewrite(text: String, debugId: String? = "com.new.app.debug") = rewritePbxproj(
            original = text,
            marketingVersion = "2.0.0",
            buildNumber = "42",
            appName = null,
            bundleId = "com.new.app",
            locales = null,
            targetNames = setOf("Host"),
            configurationOverrides = debugId?.let { mapOf("Debug" to PbxConfigurationOverride(bundleId = it)) }.orEmpty(),
        )

        val first = rewrite(original)

        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(emptyList<String>(), first.warnings)
        assertEquals(
            listOf(
                "com.new.app.debug", "com.new.app",
                "com.new.app.debug.Widget", "com.new.app.Widget",
                // The test targets are not embedded, so they keep their ids and versions.
                "com.example.HostTests", "com.example.HostTests", "com.example.HostUITests", "com.example.HostUITests",
                "com.new.app.debug.watchkitapp", "com.new.app.watchkitapp",
            ),
            values(first.text, "PRODUCT_BUNDLE_IDENTIFIER"),
        )
        assertEquals(listOf("com.new.app.debug", "com.new.app"), values(first.text, "INFOPLIST_KEY_WKCompanionAppBundleIdentifier"))
        val versions = listOf("2.0.0", "2.0.0", "2.0.0", "2.0.0", "1.0", "1.0", "1.0", "1.0", "2.0.0", "2.0.0")
        assertEquals(versions, values(first.text, "MARKETING_VERSION"))
        assertEquals(6, values(first.text, "CURRENT_PROJECT_VERSION").count { it == "42" })

        assertEquals(first.text, rewrite(first.text).text)
        // Without the debug id, the Debug bundles go back to the release id.
        val back = rewrite(first.text, debugId = null)
        assertEquals(listOf("com.new.app.Widget", "com.new.app.Widget"), values(back.text, "PRODUCT_BUNDLE_IDENTIFIER").subList(2, 4))
    }

    @Test
    fun `an embedded bundle with an id KiteConfig cannot move gives a warning with its target`() {
        fun warnings(widgetId: String): List<String> {
            val original = fixture("ExtensionApp").replace("= com.example.host.Widget;", "= $widgetId;")
            val result = rewritePbxproj(original, null, null, null, "com.new.app", null, targetNames = setOf("Host"))
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            assertEquals(2, values(result.text, "PRODUCT_BUNDLE_IDENTIFIER").count { it == widgetId }, result.text)
            return result.warnings
        }

        listOf("org.other.Widget", "\"\$(WIDGET_ID)\"").forEach { id ->
            val found = warnings(id)
            assertEquals(2, found.size, found.toString())
            assertTrue(found.first().startsWith("target 'WidgetExtension', configuration 'Debug'"), found.toString())
        }
    }

    @Test
    fun `the unit test host follows the application name in each configuration`() {
        val original = fixture("ExtensionApp")
        fun rewrite(text: String) = rewritePbxproj(
            text, null, null, "My App", null, null,
            targetNames = setOf("Host"),
            configurationOverrides = mapOf("Debug" to PbxConfigurationOverride(appName = "My \$ Dev")),
        )

        val first = rewrite(original)

        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(emptyList<String>(), first.warnings)
        val folder = "\$(BUNDLE_EXECUTABLE_FOLDER_PATH)"
        assertEquals(
            listOf(
                "\"\$(BUILT_PRODUCTS_DIR)/My \$\$ Dev.app/$folder/My \$\$ Dev\"",
                "\"\$(BUILT_PRODUCTS_DIR)/My App.app/$folder/My App\"",
            ),
            values(first.text, "TEST_HOST"),
        )
        assertEquals(listOf("\"\$(TEST_HOST)\"", "\"\$(TEST_HOST)\""), values(first.text, "BUNDLE_LOADER"))
        assertEquals(first.text, rewrite(first.text).text)
    }

    @Test
    fun `a test host that names another application gives a warning`() {
        val original = fixture("ExtensionApp").replace("/Host.app/", "/Other.app/")

        val result = rewritePbxproj(original, null, null, "My App", null, null, targetNames = setOf("Host"))

        assertEquals(2, result.warnings.size, result.warnings.toString())
        assertTrue(result.warnings.first().contains("target 'HostTests', configuration 'Debug'"), result.warnings.toString())
        assertEquals(values(original, "TEST_HOST"), values(result.text, "TEST_HOST"))
    }

    @Test
    fun `a CocoaPods project changes only the managed lines`() {
        val original = fixture("PodsApp")
        fun rewrite(text: String) = rewritePbxproj(
            text, "1.2.0", "7", "Podded", "com.example.podded-app", listOf("en", "fr"), appIconName = "AppIcon",
        )

        val first = rewrite(original)

        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(emptyList<String>(), first.warnings)
        val changed = original.lines().filterNot { it in first.text.lines() }.map(String::trim).distinct()
        assertEquals(
            listOf("CURRENT_PROJECT_VERSION = 1;", "MARKETING_VERSION = 1.0;", "PRODUCT_NAME = \"\$(TARGET_NAME)\";"),
            changed,
        )
        assertEquals(original.lines().size + 1, first.text.lines().size)
        assertEquals(first.text, rewrite(first.text).text)
    }

    @Test
    fun `the deployment target of a wizard project is read from the project level`() {
        assertEquals("18.2", iosDeploymentTargetFrom(fixture("WizardApp")))
    }

    @Test
    fun `a project from the xcodeproj library remains parseable and rewrite is idempotent`() {
        val original = fixture("RealApp")

        val first = rewritePbxproj(
            original = original,
            marketingVersion = "2.3.4",
            buildNumber = "42",
            appName = "Renamed App",
            bundleId = "dev.example.renamed",
            locales = listOf("en", "fr", "pt-BR"),
            targetNames = setOf("Fixture App"),
        )

        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(listOf("Fixture App"), first.selectedTargets)
        assertFalse(first.text == original, "fixture was not rewritten")
        assertTrue(first.text.contains("MARKETING_VERSION = 2.3.4;"), first.text)
        assertTrue(first.text.contains("CURRENT_PROJECT_VERSION = 42;"), first.text)
        assertTrue(first.text.contains("PRODUCT_BUNDLE_IDENTIFIER = dev.example.renamed;"), first.text)
        assertTrue(first.text.contains("PRODUCT_NAME = \"Renamed App\";"), first.text)
        assertTrue(first.text.contains("pt-BR"), first.text)

        val second = rewritePbxproj(
            original = first.text,
            marketingVersion = "2.3.4",
            buildNumber = "42",
            appName = "Renamed App",
            bundleId = "dev.example.renamed",
            locales = listOf("en", "fr", "pt-BR"),
            targetNames = setOf("Fixture App"),
        )
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(first.text, second.text, "second rewrite changed an already-canonical project")
        // Nothing is left to change, so the doctor has nothing to report.
        assertEquals(emptySet<String>(), second.changedSettings)

        validateWithInstalledXcode(first.text)
    }

    /** The value the reader now depends on, taken from a complete project file. */
    @Test
    fun `the deployment target is read out of a complete project`() {
        val original = fixture("RealApp")

        assertEquals("14.0", iosDeploymentTargetFrom(original))
        assertEquals("14.0", iosDeploymentTargetFrom(original, setOf("Fixture App")))
    }

    @Test
    fun `a Debug override on a complete project is applied once and stays put`() {
        val original = fixture("RealApp")
        val overrides = mapOf(
            "Debug" to PbxConfigurationOverride(
                appName = "Renamed Dev",
                bundleId = "dev.example.renamed.debug",
                appIconName = "AppIcon-Debug",
            ),
        )

        fun rewrite(text: String) = rewritePbxproj(
            original = text,
            marketingVersion = "2.3.4",
            buildNumber = "42",
            appName = "Renamed App",
            bundleId = "dev.example.renamed",
            locales = null,
            targetNames = setOf("Fixture App"),
            appIconName = "AppIcon",
            configurationOverrides = overrides,
        )

        val first = rewrite(original)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(1, Regex("PRODUCT_BUNDLE_IDENTIFIER = dev\\.example\\.renamed\\.debug;").findAll(first.text).count(), first.text)
        assertEquals(1, Regex("PRODUCT_BUNDLE_IDENTIFIER = dev\\.example\\.renamed;").findAll(first.text).count(), first.text)
        assertEquals(1, Regex("PRODUCT_NAME = \"Renamed Dev\";").findAll(first.text).count(), first.text)
        assertEquals(1, Regex("ASSETCATALOG_COMPILER_APPICON_NAME = \"AppIcon-Debug\";").findAll(first.text).count(), first.text)
        assertEquals(1, Regex("ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon;").findAll(first.text).count(), first.text)

        val second = rewrite(first.text)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(first.text, second.text)
        assertEquals(emptySet<String>(), second.changedSettings)

        validateWithInstalledXcode(first.text)
    }

    private fun validateWithInstalledXcode(pbxproj: String) {
        val xcodebuild = File("/usr/bin/xcodebuild")
        assumeTrue(xcodebuild.canExecute(), "xcodebuild is unavailable on this host")
        val project = tempDir.resolve("Rewritten.xcodeproj")
        project.mkdirs()
        project.resolve("project.pbxproj").writeText(pbxproj)

        val process = ProcessBuilder(
            xcodebuild.path,
            "-list",
            "-project",
            project.path,
        ).redirectErrorStream(true).apply {
            environment()["HOME"] = tempDir.path
            environment()["CFFIXED_USER_HOME"] = tempDir.path
        }.start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()

        assertEquals(0, exit, output)
        assertTrue(output.contains("Fixture App"), output)
    }
}

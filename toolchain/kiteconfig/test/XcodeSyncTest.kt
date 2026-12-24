package io.github.yuroyami.kiteconfig.toolchain

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class XcodeSyncTest {

    private fun project(): Path {
        val root = Files.createTempDirectory("kite-xcode")
        val fixture = checkNotNull(javaClass.getResource("/RealApp.pbxproj")).readText()
        root.resolve("iosApp/iosApp.xcodeproj").createDirectories().resolve("project.pbxproj").writeText(fixture)
        return root
    }

    private fun Path.pbxproj(): Path = resolve("iosApp/iosApp.xcodeproj/project.pbxproj")

    private fun sync(
        root: Path,
        targets: List<String> = listOf("Fixture App"),
        version: String = "4.1.1",
        buildNumber: String? = null,
    ) = syncXcodeProject(
        version = version, rebuild = 1, buildNumber = buildNumber, appId = "com.acme.app", iosBundleId = null,
        locales = listOf("en", "pt-BR"), xcodeProject = "iosApp/iosApp.xcodeproj", targets = targets,
        projectRootDir = root.toString(),
    )

    private fun check(root: Path) = checkXcodeProject(
        version = "4.1.1", rebuild = 1, buildNumber = null, appId = "com.acme.app", iosBundleId = null,
        locales = listOf("en", "pt-BR"), xcodeProject = "iosApp/iosApp.xcodeproj", targets = listOf("Fixture App"),
        projectRootDir = root.toString(),
    )

    @Test
    fun `a sync writes the version, the build number and the bundle id`() {
        val root = project()
        sync(root)
        val text = root.pbxproj().readText()
        assertTrue("MARKETING_VERSION = 4.1.1;" in text, text)
        assertTrue("CURRENT_PROJECT_VERSION = 1004001011;" in text, text)
        assertTrue("PRODUCT_BUNDLE_IDENTIFIER = com.acme.app;" in text, text)
        assertTrue("\"pt-BR\"" in text || "pt-BR," in text, text)
    }

    @Test
    fun `a sync keeps its lock in the kiteconfig folder and creates no build folder`() {
        val root = project()
        sync(root)
        assertTrue(Files.isDirectory(root.resolve(".kiteconfig")), "the lock folder is missing")
        assertTrue(!Files.exists(root.resolve("build")), "a sync must not create a build folder in the module")
    }

    @Test
    fun `a second sync changes no byte`() {
        val root = project()
        sync(root)
        val first = root.pbxproj().readText()
        sync(root)
        assertEquals(first, root.pbxproj().readText())
    }

    @Test
    fun `the check fails on an unsynced project and names the command`() {
        val root = project()
        val before = root.pbxproj().readText()
        val failure = assertFailsWith<IllegalStateException> { check(root) }
        assertTrue("./kotlin do kiteSyncIos" in failure.message.orEmpty(), failure.message)
        assertEquals(before, root.pbxproj().readText(), "the check must not write")
    }

    @Test
    fun `the check passes on a synced project`() {
        val root = project()
        sync(root)
        check(root)
    }

    // Xcode may write the same value with quotes. That is not a difference in value.
    @Test
    fun `the check passes when Xcode wrote the same values with other quotes`() {
        val root = project()
        sync(root)
        val synced = root.pbxproj().readText()
        val respelled = synced.replace(
            "PRODUCT_BUNDLE_IDENTIFIER = com.acme.app;",
            "PRODUCT_BUNDLE_IDENTIFIER = \"com.acme.app\";",
        )
        assertTrue(respelled != synced, "the fixture must hold the bundle id")
        root.pbxproj().writeText(respelled)

        check(root)
    }

    @Test
    fun `a sync writes a region with a hyphen in quotes, as Xcode does`() {
        val root = project()
        sync(root)
        assertTrue("\"pt-BR\"," in root.pbxproj().readText(), root.pbxproj().readText())
    }

    @Test
    fun `an unknown target name fails and leaves the file alone`() {
        val root = project()
        val before = root.pbxproj().readText()
        assertFailsWith<IllegalStateException> { sync(root, targets = listOf("Widget")) }
        assertEquals(before, root.pbxproj().readText())
    }

    @Test
    fun `several target names are refused because they would share one bundle id`() {
        val root = project()
        val before = root.pbxproj().readText()
        val failure = assertFailsWith<IllegalArgumentException> { sync(root, targets = listOf("Fixture App", "Widget")) }
        assertTrue("Name one application target" in failure.message.orEmpty(), failure.message)
        assertEquals(before, root.pbxproj().readText())
    }

    @Test
    fun `a duplicate or blank target name is refused`() {
        val root = project()
        assertFailsWith<IllegalArgumentException> { sync(root, targets = listOf("Fixture App", "Fixture App")) }
        assertFailsWith<IllegalArgumentException> { sync(root, targets = listOf(" ")) }
    }

    @Test
    fun `a message of the shared code names the module yaml setting`() {
        val text = "pbxproj has multiple application targets (A, B); name one with ios { xcodeTargets(...) }"
        assertEquals(
            "pbxproj has multiple application targets (A, B); name one with plugins: kiteconfig: ios: targets",
            text.inToolchainWords(),
        )
    }

    @Test
    fun `no xcode project means nothing to do`() {
        val root = Files.createTempDirectory("kite-none")
        syncXcodeProject("4.1.1", 1, null, "com.acme.app", null, emptyList(), null, emptyList(), root.toString())
        checkXcodeProject("4.1.1", 1, null, "com.acme.app", null, emptyList(), null, emptyList(), root.toString())
    }

    @Test
    fun `a version with outer spaces is trimmed, as in the generated object`() {
        val root = project()
        sync(root, version = " 4.1.1 ")
        assertTrue("MARKETING_VERSION = 4.1.1;" in root.pbxproj().readText())
    }

    @Test
    fun `errors for the version and the build number name the module yaml setting`() {
        val root = project()
        val version = assertFailsWith<IllegalStateException> { sync(root, version = "1.2.3.4", buildNumber = "7") }
        assertTrue("  plugins: kiteconfig: version" in version.message.orEmpty(), version.message)
        assertTrue("kiteConfig {" !in version.message.orEmpty(), version.message)
        val build = assertFailsWith<IllegalStateException> { sync(root, buildNumber = "abc") }
        assertTrue("  plugins: kiteconfig: buildNumber" in build.message.orEmpty(), build.message)
        assertTrue("kiteConfig {" !in build.message.orEmpty(), build.message)
    }
}

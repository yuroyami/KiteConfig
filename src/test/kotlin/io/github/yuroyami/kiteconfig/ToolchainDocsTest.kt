package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Checks of the documents that describe the Kotlin Toolchain plugin. */
class ToolchainDocsTest {
    private val toolchainReadme = File("toolchain/README.md").readText()

    @Test
    fun `no document pipes the install script into a shell`() {
        val documents = listOf("README.md", "FEATURES.md", "toolchain/README.md").map(::File) + docsPages()
        for (document in documents) {
            val text = document.readText()
            assertFalse(Regex("""curl[^\n]*\|\s*(ba)?sh""").containsMatchIn(text), "$document pipes a download into a shell")
            assertFalse(
                text.contains("KiteConfig/main/toolchain/install-kiteconfig.sh"),
                "$document downloads the install script from the main branch",
            )
        }
    }

    @Test
    fun `the install steps download the script of a release and check it before the run`() {
        val download = toolchainReadme.indexOf("releases/latest/download/install-kiteconfig.sh")
        val check = toolchainReadme.indexOf("shasum -a 256 -c install-kiteconfig.sh.sha256")
        val run = toolchainReadme.indexOf("bash install-kiteconfig.sh")
        assertTrue(download in 0 until check, "the download step comes first")
        assertTrue(check in 0 until run, "the checksum step comes before the run")
    }

    @Test
    fun `the readme names the manual CFBundleLocalizations step`() {
        val section = toolchainReadme.substringAfter("## The Xcode project").substringBefore("\n## ")
        assertTrue(section.contains("<key>CFBundleLocalizations</key>"), section)
        assertTrue(section.contains("It does not change `Info.plist`"), section)
    }

    @Test
    fun `one table lists every feature that the toolchain plugin lacks`() {
        val table = toolchainReadme.substringAfter("## What the plugin can and cannot do").substringBefore("\n## ")
        val features = listOf(
            "Custom build number schemes", "Locale discovery", "Android locale filter", "manifest overlay",
            "Debug variants", "`Info.plist` changes", "Shared-module rename", "App icons and launch screens",
            "Desktop packaging", "Web Worker", "`autoApply`", "`kiteDoctor`",
        )
        for (feature in features) {
            val row = table.lineSequence().firstOrNull { it.startsWith("|") && it.contains(feature) }
            assertTrue(row != null && row.contains("| Lacks |"), "no \"Lacks\" row for $feature")
        }
    }

    @Test
    fun `the other documents link to the table and keep no list of their own`() {
        val anchor = "toolchain/README.md#what-the-plugin-can-and-cannot-do"
        val readme = File("README.md").readText().substringAfter("## Setup with the Kotlin Toolchain").substringBefore("\n## ")
        val features = File("FEATURES.md").readText().substringAfter("## Kotlin Toolchain plugin").substringBefore("\n## ")
        for ((name, section) in listOf("README.md" to readme, "FEATURES.md" to features)) {
            assertTrue(section.contains(anchor), "$name does not link to the table")
            assertFalse(section.contains("launch screens"), "$name keeps its own list")
        }
    }

    @Test
    fun `the readme names the minimum toolchain and the rule for replacing a folder`() {
        val minimum = File("toolchain/kiteconfig/minimum-toolchain.txt").readText().trim()
        assertTrue("Kotlin Toolchain $minimum or newer" in toolchainReadme)
        assertTrue("only when an earlier run of the script made that folder" in toolchainReadme)
    }
}

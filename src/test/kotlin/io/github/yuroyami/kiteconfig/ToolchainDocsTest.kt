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
        val documents = listOf("README.md", "FEATURES.md", "toolchain/README.md", "docs/index.md")
        for (document in documents) {
            val text = File(document).readText()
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
}

package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/**
 * Runs `toolchain/install-kiteconfig.sh` in a temporary Kotlin Toolchain project.
 * `KITECONFIG_PLUGIN_DIR` points at the plugin module of this checkout, so no download happens.
 */
@DisabledOnOs(OS.WINDOWS)
class InstallScriptTest {
    @TempDir
    lateinit var project: File

    private val script = File("toolchain/install-kiteconfig.sh").absoluteFile
    private val pluginModule = File("toolchain/kiteconfig").absoluteFile

    private data class Run(val exitCode: Int, val output: String)

    private fun install(version: String = "9.9.9"): Run {
        val process = ProcessBuilder("bash", script.path, version)
            .directory(project)
            .redirectErrorStream(true)
            .apply { environment()["KITECONFIG_PLUGIN_DIR"] = pluginModule.path }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        return Run(process.waitFor(), output)
    }

    private fun projectYaml(pluginLine: String = "  - ./kiteconfig") {
        File(project, "project.yaml").writeText("modules:\n  - kiteconfig\n\nplugins:\n$pluginLine\n")
    }

    private fun wrapper(version: String) {
        File(project, "kotlin").writeText("#!/usr/bin/env bash\nkotlin_cli_version=$version\n")
    }

    private val installed get() = File(project, "kiteconfig/module.yaml")

    @Test
    fun `a project on the minimum toolchain gets the plugin module`() {
        projectYaml()
        wrapper(File(pluginModule, "minimum-toolchain.txt").readText().trim())

        val result = install()

        assertEquals(0, result.exitCode, result.output)
        assertTrue(installed.readText().contains("io.github.yuroyami:kiteconfig:9.9.9"), installed.readText())
        assertFalse(File(project, "kiteconfig/test").exists(), "the tests of the module must not be installed")
        assertFalse(result.output.contains("Add the module to project.yaml"), result.output)
    }

    @Test
    fun `a project on an older toolchain is refused and nothing is written`() {
        projectYaml()
        wrapper("0.13.0")

        val result = install()

        assertNotEquals(0, result.exitCode, result.output)
        assertTrue(result.output.contains("needs Kotlin Toolchain"), result.output)
        assertTrue(result.output.contains("This project uses 0.13.0"), result.output)
        assertFalse(File(project, "kiteconfig").exists(), "nothing may be installed")
    }

    @Test
    fun `a folder that the script did not install is not replaced`() {
        projectYaml()
        wrapper("9.0.0")
        val own = File(project, "kiteconfig/module.yaml").apply {
            parentFile.mkdirs()
            writeText("product: jvm/amper-plugin\nrepositories:\n  - mavenLocal\n")
        }

        val result = install()

        assertNotEquals(0, result.exitCode, result.output)
        assertTrue(result.output.contains("this script did not install it"), result.output)
        assertTrue(own.readText().contains("mavenLocal"), "the folder must stay as it was")
    }

    @Test
    fun `a folder from an earlier install is replaced and no work folder stays`() {
        projectYaml()
        wrapper("9.0.0")
        File(project, "kiteconfig/module.yaml").apply {
            parentFile.mkdirs()
            writeText("# Installed by install-kiteconfig.sh from KiteConfig 1.0.0.\nproduct: jvm/amper-plugin\n")
        }
        File(project, "kiteconfig/stale.txt").writeText("old")

        val result = install()

        assertEquals(0, result.exitCode, result.output)
        assertFalse(File(project, "kiteconfig/stale.txt").exists(), "the old folder must be gone")
        assertTrue(installed.readText().contains("kiteconfig:9.9.9"), installed.readText())
        val leftovers = project.list()!!.filter { it.startsWith("kiteconfig.") }
        assertTrue(leftovers.isEmpty(), leftovers.toString())
    }

    @Test
    fun `the project yaml hint accepts the double slash path form`() {
        projectYaml(pluginLine = "  - //kiteconfig")
        wrapper("9.0.0")

        val result = install()

        assertEquals(0, result.exitCode, result.output)
        assertFalse(result.output.contains("Add the module to project.yaml"), result.output)
    }

    @Test
    fun `a checkout install with the dev version keeps the jar of the local Maven repository`() {
        projectYaml()
        wrapper(File(pluginModule, "minimum-toolchain.txt").readText().trim())

        val result = install("0.0.0-dev")

        assertEquals(0, result.exitCode, result.output)
        val text = installed.readText()
        assertTrue(text.startsWith("# Installed by install-kiteconfig.sh"), text)
        assertTrue(text.contains("\n  - mavenLocal\n"), text)
        assertTrue(text.contains("\n  - io.github.yuroyami:kiteconfig:0.0.0-dev\n"), text)
        assertFalse(text.contains("plugins.gradle.org"), text)
    }

    @Test
    fun `both workflows run the tests of an installed plugin module`() {
        val ci = File(".github/workflows/ci.yml").readText()
        assertTrue(ci.contains("\"${'$'}install\" 0.0.0-dev && ./kotlin test"), "CI must test the installed module of the checkout")

        val publish = File(".github/workflows/publish.yml").readText()
        val portal = publish.indexOf("./gradlew publishPlugins")
        val installed = publish.indexOf("\"${'$'}install\" \"${'$'}KITE_CONFIG_VERSION\" && ./kotlin test")
        assertTrue(portal in 0 until installed, "the publish workflow must test the installed release after the Plugin Portal step")
    }
}

package io.github.yuroyami.kiteconfig

import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The task type of `kiteCheck` is internal, so a build chooses the report on the command line. */
class KiteCheckOptionsTest {
    @TempDir
    lateinit var projectDir: File

    private fun runCheck(vararg options: String): String {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "check-options"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.0.0"
                appId = "com.example.demo"
            }
            """.trimIndent(),
        )
        // The findings of this small project do not matter here. The report is written
        // before the task fails, so the run may end either way.
        return GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("kiteCheck", *options, "--stacktrace")
            .run()
            .output
    }

    private val reports get() = File(projectDir, "build/reports/kiteconfig")

    @Test
    fun `kiteCheck writes JSON by default`() {
        val output = runCheck()

        assertTrue(File(reports, "diagnostics.json").isFile, output)
        assertFalse(File(reports, "diagnostics.sarif").exists(), output)
    }

    @Test
    fun `the format option selects a SARIF report`() {
        val output = runCheck("--format=SARIF")

        val report = File(reports, "diagnostics.sarif")
        assertTrue(report.isFile, output)
        assertTrue(report.readText().contains("\"version\": \"2.1.0\"") || report.readText().contains("\"version\":\"2.1.0\""), report.readText())
    }

    @Test
    fun `the fail-on-warnings option is accepted`() {
        val output = runCheck("--fail-on-warnings")

        assertFalse(output.contains("Unknown command-line option"), output)
        assertTrue(File(reports, "diagnostics.json").isFile, output)
    }
}

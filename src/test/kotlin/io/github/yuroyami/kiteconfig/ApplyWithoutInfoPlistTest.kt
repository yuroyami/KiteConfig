package io.github.yuroyami.kiteconfig

import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A project with no source Info.plist generates its plist, so apply must leave it alone. */
class ApplyWithoutInfoPlistTest {
    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text.trimIndent()) }
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")

    private fun writeProject(iosBlock: String = "") {
        write("settings.gradle.kts", """rootProject.name = "no-plist"""")
        write("build.gradle.kts", """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.0.0"
                appId = "com.example.demo"
                $iosBlock
            }
        """)
    }

    @Test
    fun `kiteApply passes when the default Info plist does not exist`() {
        writeProject()

        val result = runner("kiteApply", "--info").build()

        assertTrue(result.output.contains("No source Info.plist"), result.output)
        assertFalse(projectDir.resolve("iosApp").exists(), "apply must not create an iOS tree")
    }

    @Test
    fun `kiteApply fails when the build script names an Info plist that does not exist`() {
        writeProject("""ios { infoPlist { path = layout.projectDirectory.file("ios/Missing.plist") } }""")

        val result = runner("kiteApply").buildAndFail()

        // Windows prints the path with backslashes, so the check names only the file.
        assertTrue(result.output.contains("Missing.plist"), result.output)
        assertTrue(result.output.contains("points at a file that does not exist"), result.output)
        assertFalse(result.output.contains("disable ios { infoPlist }"), result.output)
    }

    @Test
    fun `kiteCheck agrees with kiteApply on a project without iOS files`() {
        writeProject()

        // kiteApply passes in this project, so kiteCheck must pass too.
        runner("kiteCheck").build()
        val report = projectDir.resolve("build/reports/kiteconfig/diagnostics.json").readText()
        val finding = Regex("""\{[^{}]*"KTCNFG010"[^{}]*\}""").find(report)?.value.orEmpty()

        assertTrue(finding.contains("No source Info.plist"), report)
        assertFalse(finding.contains("ERROR", ignoreCase = false), finding)
    }
}

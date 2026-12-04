package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/**
 * The publish workflow calls two shell scripts. These tests run them with a fake `gh` and a
 * fake `curl` first on the PATH, so no network and no GitHub token is needed.
 */
@DisabledOnOs(OS.WINDOWS)
class ReleaseScriptsTest {
    @TempDir
    lateinit var work: File

    private val scripts = File(".github/scripts").absoluteFile

    private fun fakeTool(name: String, body: String) {
        File(work, "bin").mkdirs()
        File(work, "bin/$name").apply {
            writeText("#!/usr/bin/env bash\n$body\n")
            setExecutable(true)
        }
    }

    private data class Run(val exitCode: Int, val output: String, val calls: List<String>)

    private fun run(script: String, vararg args: String, env: Map<String, String> = emptyMap()): Run {
        val log = File(work, "calls.log")
        val process = ProcessBuilder(listOf("bash", File(scripts, script).path) + args)
            .directory(work)
            .redirectErrorStream(true)
            .apply {
                environment()["PATH"] = File(work, "bin").path + File.pathSeparator + environment()["PATH"]
                environment()["CALLS"] = log.path
                environment().putAll(env)
            }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        return Run(process.waitFor(), output, if (log.isFile) log.readLines() else emptyList())
    }

    /** A `gh` that records each call. `view` succeeds only when the test says the release exists. */
    private fun fakeGh() = fakeTool(
        "gh",
        """
        echo "${'$'}*" >> "${'$'}CALLS"
        if [ "${'$'}1 ${'$'}2" = "release view" ]; then
          [ "${'$'}{FAKE_RELEASE_EXISTS:-no}" = "yes" ] || exit 1
          case "${'$'}*" in *--json*) printf '%s' "${'$'}{FAKE_RELEASE_BODY:-}" ;; esac
        fi
        exit 0
        """.trimIndent(),
    )

    @Test
    fun `a tag push with no release creates the release`() {
        fakeGh()

        val result = run("publish-github-release.sh", "v9.9.9", "KiteConfig 9.9.9", "a.jar", "a.jar.asc")

        assertEquals(0, result.exitCode, result.output)
        val create = result.calls.single { it.startsWith("release create") }
        assertTrue("v9.9.9 --title KiteConfig 9.9.9 a.jar a.jar.asc --verify-tag --latest" in create, create)
        assertTrue("--generate-notes" in create, create)
        assertFalse(result.calls.any { it.startsWith("release upload") }, result.calls.toString())
    }

    @Test
    fun `a release that exists gets the files and keeps its notes`() {
        fakeGh()

        val result = run(
            "publish-github-release.sh", "v9.9.9", "KiteConfig 9.9.9", "a.jar",
            env = mapOf("FAKE_RELEASE_EXISTS" to "yes", "FAKE_RELEASE_BODY" to "Notes by the owner"),
        )

        assertEquals(0, result.exitCode, result.output)
        assertTrue("release upload v9.9.9 a.jar --clobber" in result.calls, result.calls.toString())
        assertFalse(result.calls.any { it.startsWith("release create") }, result.calls.toString())
        assertFalse(result.calls.any { it.startsWith("release edit") }, result.calls.toString())
    }

    @Test
    fun `a release that exists without notes gets the notes file of the tag`() {
        fakeGh()
        File(work, ".github/release-notes").mkdirs()
        File(work, ".github/release-notes/v9.9.9.md").writeText("Notes from the repository")

        val result = run(
            "publish-github-release.sh", "v9.9.9", "KiteConfig 9.9.9", "a.jar",
            env = mapOf("FAKE_RELEASE_EXISTS" to "yes"),
        )

        assertEquals(0, result.exitCode, result.output)
        assertTrue(
            "release edit v9.9.9 --notes-file .github/release-notes/v9.9.9.md" in result.calls,
            result.calls.toString(),
        )
    }

    @Test
    fun `a published file is reported so the publish step can skip`() {
        fakeTool("curl", """echo "${'$'}*" >> "${'$'}CALLS"; exit 0""")

        val result = run("is-published.sh", "https://example.invalid/a.pom", env = mapOf("IS_PUBLISHED_TOKEN" to "t0ken"))

        assertEquals(0, result.exitCode, result.output)
        assertTrue("Authorization: Bearer t0ken" in result.calls.single(), result.calls.toString())
    }

    @Test
    fun `a missing file lets the publish step run`() {
        fakeTool("curl", "exit 22")

        val result = run("is-published.sh", "https://example.invalid/a.pom")

        assertEquals(1, result.exitCode, result.output)
        assertTrue("Not published yet" in result.output, result.output)
    }

    @Test
    fun `the staged install script matches its checksum file`() {
        val out = File(work, "install-script")
        val stage = ProcessBuilder("bash", File(scripts, "stage-install-script.sh").path, out.path)
            .directory(File(".").absoluteFile)
            .redirectErrorStream(true)
            .start()
        assertEquals(0, stage.waitFor(), stage.inputStream.bufferedReader().readText())

        assertEquals(
            File("toolchain/install-kiteconfig.sh").readText(),
            File(out, "install-kiteconfig.sh").readText(),
        )
        // A user runs this command next to the two downloaded files.
        val check = ProcessBuilder("shasum", "-a", "256", "-c", "install-kiteconfig.sh.sha256")
            .directory(out)
            .redirectErrorStream(true)
            .start()
        val output = check.inputStream.bufferedReader().readText()
        assertEquals(0, check.waitFor(), output)
        assertTrue(output.contains("install-kiteconfig.sh: OK"), output)
    }

    @Test
    fun `the publish workflow uploads the install script and its checksum`() {
        val workflow = File(".github/workflows/publish.yml").readText()
        assertTrue(workflow.contains(".github/scripts/stage-install-script.sh build/install-script"), workflow)
        assertTrue(workflow.contains("build/install-script/install-kiteconfig.sh \\"), workflow)
        assertTrue(workflow.contains("build/install-script/install-kiteconfig.sh.sha256 \\"), workflow)
    }
}

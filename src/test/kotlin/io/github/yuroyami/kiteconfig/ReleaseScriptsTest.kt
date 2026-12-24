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
        fakeTool("curl", """echo "${'$'}*" >> "${'$'}CALLS"; printf 200""")

        val result = run("is-published.sh", "https://example.invalid/a.pom", env = mapOf("IS_PUBLISHED_TOKEN" to "t0ken"))

        assertEquals(0, result.exitCode, result.output)
        assertTrue("Authorization: Bearer t0ken" in result.calls.single(), result.calls.toString())
    }

    @Test
    fun `a missing file lets the publish step run`() {
        fakeTool("curl", "printf 404")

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
        val stage = workflow.indexOf(".github/scripts/stage-release-files.sh \"${'$'}KITE_CONFIG_VERSION\" build/release-files")
        val upload = workflow.indexOf("build/release-files/*\n")
        assertTrue(stage in 0 until upload, workflow)
        assertTrue("stage-install-script.sh" in File(scripts, "stage-release-files.sh").readText())
    }

    /** A `gh` that answers `run list` with the JSON that the test gives. */
    private fun fakeGhRuns() = fakeTool(
        "gh",
        """
        echo "${'$'}*" >> "${'$'}CALLS"
        printf '%s' "${'$'}FAKE_RUNS"
        """.trimIndent(),
    )

    private fun requireGreenCi(runs: String): Run {
        fakeGhRuns()
        return run("require-green-ci.sh", "abc123", env = mapOf("FAKE_RUNS" to runs))
    }

    @Test
    fun `a commit with a green CI run may publish`() {
        val result = requireGreenCi("""[{"status":"completed","conclusion":"success","url":"https://example.com/1"}]""")

        assertEquals(0, result.exitCode, result.output)
        assertEquals(listOf("run list --workflow ci.yml --commit abc123 --limit 20 --json status,conclusion,url"), result.calls)
    }

    @Test
    fun `a commit with a failed CI run does not publish`() {
        val result = requireGreenCi("""[{"status":"completed","conclusion":"failure","url":"https://example.com/1"}]""")

        assertEquals(1, result.exitCode, result.output)
        assertTrue(result.output.contains("CI did not pass for commit abc123"), result.output)
    }

    @Test
    fun `a newer failed run wins over an older green run`() {
        val result = requireGreenCi(
            """[{"status":"completed","conclusion":"failure","url":"u2"},{"status":"completed","conclusion":"success","url":"u1"}]""",
        )

        assertEquals(1, result.exitCode, result.output)
    }

    @Test
    fun `a commit whose CI still runs does not publish`() {
        val result = requireGreenCi("""[{"status":"in_progress","conclusion":"","url":"https://example.com/1"}]""")

        assertEquals(1, result.exitCode, result.output)
        assertTrue(result.output.contains("CI still runs for commit abc123"), result.output)
    }

    @Test
    fun `a commit with no CI run does not publish`() {
        val result = requireGreenCi("[]")

        assertEquals(1, result.exitCode, result.output)
        assertTrue(result.output.contains("has no run for commit abc123"), result.output)
    }

    @Test
    fun `the stage job checks CI before it builds`() {
        val workflow = File(".github/workflows/publish.yml").readText()
        val check = workflow.indexOf(".github/scripts/require-green-ci.sh \"${'$'}GITHUB_SHA\"")
        val build = workflow.indexOf("./gradlew")
        assertTrue(check in 0 until build, "the CI check must be the first step that runs a command")
    }

    @Test
    fun `CI runs the release-only build steps as a dry run with the script of the publish workflow`() {
        val ci = File(".github/workflows/ci.yml").readText()
        val publish = File(".github/workflows/publish.yml").readText()
        val dryRun = File(scripts, "release-dry-run.sh").readText()

        assertTrue(ci.contains("run: .github/scripts/release-dry-run.sh"), "CI must run the dry run")
        assertTrue(publish.contains(".github/scripts/stage-release-candidate.sh \"${'$'}KITE_CONFIG_VERSION\""), publish)
        assertTrue(dryRun.contains("stage-release-candidate.sh"), "the dry run must use the script of the publish workflow")
        for (task in listOf("verifyReleaseMetadata", "cyclonedxBom")) {
            assertTrue(dryRun.contains(task), "the dry run must run ${'$'}task")
        }
        assertTrue(File(scripts, "stage-release-candidate.sh").readText().contains("stageUnsignedReleaseCandidate"))
    }

    @Test
    fun `an answer other than 200 or 404 stops the publish step`() {
        for (status in listOf("500", "401", "503")) {
            fakeTool("curl", "printf $status")
            val result = run("is-published.sh", "https://example.invalid/a.pom")
            assertEquals(2, result.exitCode, result.output)
            assertTrue("HTTP $status" in result.output, result.output)
        }
        fakeTool("curl", "printf 000; exit 6")
        val offline = run("is-published.sh", "https://example.invalid/a.pom")
        assertEquals(2, offline.exitCode, offline.output)
        assertFalse("Not published yet" in offline.output, offline.output)
    }

    @Test
    fun `the publish workflow stops when it cannot ask whether a version is published`() {
        val workflow = File(".github/workflows/publish.yml").readText()
        assertEquals(2, workflow.split("|| published=${'$'}?").size - 1, workflow)
        assertFalse("if .github/scripts/is-published.sh" in workflow, workflow)
    }

    @Test
    fun `a second attempt of the publish job finds the candidate of the first attempt`() {
        val workflow = File(".github/workflows/publish.yml").readText()
        val names = workflow.lines().filter { "name: release-candidate-" in it }
        assertEquals(2, names.size, names.toString())
        assertEquals(1, names.map(String::trim).distinct().size, names.toString())
        assertFalse(names.any { "run_attempt" in it }, names.toString())
        assertTrue("overwrite: true" in workflow, workflow)
    }

    @Test
    fun `the checksum file verifies every downloaded release file`() {
        for (name in listOf("kiteconfig-9.9.9.jar", "kiteconfig-9.9.9.jar.asc", "kiteconfig-9.9.9-sources.jar", "kiteconfig-9.9.9-sources.jar.asc")) {
            File(work, "build/libs/$name").apply { parentFile.mkdirs(); writeText(name) }
        }
        for (name in listOf("bom.json", "bom.xml")) {
            File(work, "build/reports/cyclonedx/$name").apply { parentFile.mkdirs(); writeText(name) }
        }
        File(work, "toolchain").mkdirs()
        File("toolchain/install-kiteconfig.sh").copyTo(File(work, "toolchain/install-kiteconfig.sh"))

        val staged = run("stage-release-files.sh", "9.9.9", "build/release-files")
        assertEquals(0, staged.exitCode, staged.output)

        val folder = File(work, "build/release-files")
        val check = ProcessBuilder("shasum", "-a", "256", "-c", "artifact-checksums.sha256")
            .directory(folder).redirectErrorStream(true).start()
        val output = check.inputStream.bufferedReader().readText()
        assertEquals(0, check.waitFor(), output)
        val listed = output.lines().filter { it.endsWith(": OK") }.map { it.removeSuffix(": OK") }.toSet()
        assertEquals(folder.list()!!.toSet() - "artifact-checksums.sha256", listed)
        assertTrue("install-kiteconfig.sh" in listed, output)
    }
}

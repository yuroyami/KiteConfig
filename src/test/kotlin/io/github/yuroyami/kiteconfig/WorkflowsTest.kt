package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Checks of the GitHub workflow files that no workflow run can make before a release. */
class WorkflowsTest {
    private val workflows = File(".github/workflows").listFiles { file -> file.extension == "yml" }!!.sortedBy { it.name }

    @Test
    fun `the docs site is built from a release and not from each push to main`() {
        val docs = File(".github/workflows/docs.yml").readText()
        val triggers = docs.substringAfter("\non:\n").substringBefore("\npermissions:")

        assertFalse(triggers.contains("push:"), "a push must not deploy the site")
        assertTrue(triggers.contains("workflow_run:") && triggers.contains("workflows: [Publish]"), triggers)
        assertTrue(triggers.contains("workflow_dispatch:"), "a manual run must stay possible")
        assertTrue(docs.contains("ref: ${'$'}{{ steps.revision.outputs.ref }}"), "the checkout must use the chosen revision")
    }

    @Test
    fun `each workflow pins its actions by commit and names its runner image`() {
        val pinned = Regex("""uses:\s+[\w.-]+/[\w./-]+@[0-9a-f]{40}\s+#\s+v\S+""")
        for (workflow in workflows) {
            for (line in workflow.readLines()) {
                val text = line.trim().removePrefix("- ")
                if (text.startsWith("uses:")) {
                    assertTrue(pinned.matches(text), "${'$'}{workflow.name} has an action that is not pinned by commit: ${'$'}text")
                }
                if (text.startsWith("runs-on:")) {
                    assertFalse(text.contains("-latest"), "${'$'}{workflow.name} uses a floating runner image: ${'$'}text")
                }
            }
        }
    }

    @Test
    fun `each action pin names the exact release in its comment`() {
        for (workflow in workflows) {
            for (line in workflow.readLines().map(String::trim).filter { "uses:" in it }) {
                assertTrue(Regex(""".*#\s+v\d+\.\d+\.\d+""").matches(line), "${workflow.name}: $line")
            }
        }
    }

    @Test
    fun `a release reuses no build output of another run`() {
        val publish = File(".github/workflows/publish.yml").readText().replace("\r\n", "\n")
        val setups = publish.split("uses: gradle/actions/setup-gradle@").drop(1)
        assertTrue(setups.isNotEmpty())
        for (setup in setups) {
            assertTrue(setup.substringBefore("\n      - name:").contains("cache-disabled: true"), setup.take(200))
        }
        val scripts = publish + File(".github/scripts/stage-release-candidate.sh").readText()
        val commands = scripts.replace("\\\n", " ").lines().map(String::trim).filter { it.startsWith("./gradlew ") }
        assertTrue(commands.size >= 6, commands.toString())
        for (command in commands) assertTrue("--no-build-cache" in command, command)
    }

    @Test
    fun `the docs site builds only for a tag of this repository and deploys with its own rights`() {
        val docs = File(".github/workflows/docs.yml").readText()
        assertTrue("github.event.workflow_run.event == 'push'" in docs, docs)
        assertTrue("github.event.workflow_run.head_repository.full_name == github.repository" in docs, docs)
        assertTrue("pip install --require-hashes -r docs/requirements.txt" in docs, docs)
        val beforeDeploy = docs.substringBefore("\n  deploy:")
        assertFalse("pages: write" in beforeDeploy || "id-token: write" in beforeDeploy, beforeDeploy)
        val deploy = docs.substringAfter("\n  deploy:")
        assertTrue("pages: write" in deploy && "id-token: write" in deploy, deploy)

        val requirements = File("docs/requirements.txt").readLines().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        for (line in requirements.filter { !it.startsWith(" ") }) assertTrue("==" in line, "not pinned: $line")
        assertTrue(requirements.any { "--hash=sha256:" in it })
    }
}

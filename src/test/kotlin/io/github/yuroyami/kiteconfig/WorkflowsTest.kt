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
}

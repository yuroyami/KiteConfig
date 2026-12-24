package io.github.yuroyami.kiteconfig

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class VersionGuardFlagTest {

    private fun ext(): KiteConfigExtension {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        return project.extensions.getByType(KiteConfigExtension::class.java)
    }

    @Test
    fun `guards are on by default`() {
        assertFalse(ext().effectiveIgnoreVersionGuards.get())
    }

    @Test
    @OptIn(DiscouragedKiteApi::class)
    fun `the flag flips the effective value`() {
        val e = ext()
        e.ignoreVersionGuards.set(true)
        assertTrue(e.effectiveIgnoreVersionGuards.get())
    }

    @Test
    fun `compatibility findings soften to warnings under the flag`() {
        val hard = KiteConfigDiagnosticEngine.evaluate(
            KiteConfigDiagnosticContext(
                agpOnClasspath = true, agpRequired = true, activeAgpVersion = "9.9.0",
                kgpOnClasspath = true, kgpRequired = true, activeKgpVersion = "2.9.0",
            ),
        )
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, hard.single { it.id == "KTCNFG061" }.severity)
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, hard.single { it.id == "KTCNFG062" }.severity)

        val soft = KiteConfigDiagnosticEngine.evaluate(
            KiteConfigDiagnosticContext(
                agpOnClasspath = true, agpRequired = true, activeAgpVersion = "9.9.0",
                kgpOnClasspath = true, kgpRequired = true, activeKgpVersion = "2.9.0",
                versionGuardsIgnored = true,
            ),
        )
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, soft.single { it.id == "KTCNFG061" }.severity)
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, soft.single { it.id == "KTCNFG062" }.severity)
        assertTrue(soft.single { it.id == "KTCNFG061" }.detail.contains("ignoreVersionGuards"))
    }

    /** The build and the reports ask one question, so a value of one platform counts in both. */
    @Test
    fun `a JVM level of one platform makes an unsupported Kotlin plugin an error`() {
        fun kgpFinding(configure: KiteConfigExtension.() -> Unit): KiteConfigDiagnostic {
            val e = ext().apply(configure)
            val inputs = resolveDiagnosticInputs(
                e,
                projectRootDir = File("."),
                buildFile = File("build.gradle.kts"),
                census = KiteProjectCensus(kotlinJvmProjects = listOf(":app")),
                plugins = KitePeerPlugins(
                    agpOnClasspath = false, agpVersion = null,
                    kgpOnClasspath = true, kgpVersion = "2.3.20",
                    composeOnClasspath = false, composeVersion = null,
                ),
                modelFindings = { emptyList() },
            )
            return KiteConfigDiagnosticEngine.evaluate(inputs.context).single { it.id == "KTCNFG062" }
        }

        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, kgpFinding { }.severity)
        assertEquals(
            KiteConfigDiagnosticSeverity.ERROR,
            kgpFinding { desktop.jvm { target.set(17) } }.severity,
        )
        assertEquals(
            KiteConfigDiagnosticSeverity.ERROR,
            kgpFinding { android.jvm { toolchain.set(21) } }.severity,
        )
    }

    @Test
    fun `the override activates the adapters an untested version would refuse`() {
        assertTrue(typedIntegrationsActive(supported = true, ignoreGuards = false))
        assertTrue(typedIntegrationsActive(supported = true, ignoreGuards = true))
        assertTrue(typedIntegrationsActive(supported = false, ignoreGuards = true))
        assertFalse(typedIntegrationsActive(supported = false, ignoreGuards = false))
    }

    /**
     * The KMP-native Android branch used to decide on the tested matrix alone, so
     * the override left that adapter off while the console said every typed
     * integration stayed active. Nothing but the declarations may name the
     * matrix answer directly.
     */
    @Test
    fun `no adapter branch decides on the tested matrix alone`() {
        val source = File("src/main/kotlin/io/github/yuroyami/kiteconfig/KiteConfigPlugin.kt")
        assertTrue(source.isFile, "expected the project root, got ${File(".").absolutePath}")

        val offenders = source.readLines().withIndex().filter { (_, line) ->
            line.contains("AdaptersUsable") &&
                !line.contains("typedIntegrationsActive") &&
                !line.trimStart().startsWith("val ")
        }
        assertTrue(
            offenders.isEmpty(),
            "these lines gate an adapter without typedIntegrationsActive: " +
                offenders.joinToString { "line ${it.index + 1}: ${it.value.trim()}" },
        )
    }
}

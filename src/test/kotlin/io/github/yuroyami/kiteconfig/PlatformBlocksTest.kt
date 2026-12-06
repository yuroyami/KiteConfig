package io.github.yuroyami.kiteconfig

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlatformBlocksTest {

    private fun ext(): KiteConfigExtension {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        return project.extensions.getByType(KiteConfigExtension::class.java)
    }

    @Test
    fun `sdk function sets any subset`() {
        val e = ext()
        e.android { sdk(min = 26, target = 36) }
        assertEquals(26, e.android.minSdk.get())
        assertEquals(36, e.android.targetSdk.get())
        assertFalse(e.android.compileSdk.isPresent)
        assertTrue(e.effectiveApplySdkLevels.get())
    }

    // The AGP 8 adapter reads this snapshot. It must hold the android value, as the AGP 9 adapter does.
    @Test
    fun `the AGP 8 inputs take the android jvm target`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        val e = project.extensions.getByType(KiteConfigExtension::class.java)
        e.jvm { target.set(17) }
        e.android { jvm { target.set(11) } }

        assertEquals(11, e.resolveAgp8Inputs(project, resilient = false).javaVersion)
    }

    @Test
    fun `sdk levels flow only when declared`() {
        val e = ext()
        assertFalse(e.effectiveApplySdkLevels.get())
    }

    @Test
    fun `iOS source work exists whenever iOS is selected`() {
        val e = ext()
        e.ios { xcodeTargets("iosApp") }

        assertTrue(e.effectiveSyncIos.get())
        assertEquals(listOf("iosApp"), e.effectiveIosTargets.get())

        val excluded = ext()
        excluded.skip(excluded.ios)
        assertFalse(excluded.effectiveSyncIos.get())
    }

    /** The plist is maintained when there is a managed key or fact to write. */
    @Test
    fun `the plist is touched only when something needs writing`() {
        assertFalse(ext().effectiveSanitizeIosProject.get())

        val named = ext()
        named.appName.set("Jetzy")
        assertTrue(named.effectiveSanitizeIosProject.get())

        val fact = ext()
        fact.ios.infoPlist { proMotion.set(true) }
        assertTrue(fact.effectiveSanitizeIosProject.get())
    }

    @Test
    fun `desktop flows automatically`() {
        val e = ext()
        assertTrue(e.effectiveDesktopEnabled.get())
    }

    /** The guards and the early check read only the root target (#57). */
    @Test
    fun `a JVM value in a platform block counts as declared`() {
        val e = ext()
        assertFalse(e.anyJvmValueDeclared)

        e.desktop.jvm { toolchain.set(21) }

        assertTrue(e.anyJvmValueDeclared)
        assertEquals(
            listOf("desktop { jvm { toolchain } }"),
            e.declaredJvmValues.filter { it.second.isPresent }.map { it.first },
        )
    }
}

package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopIdentityTest {

    @Test
    fun `a normal version passes every format`() {
        val formats = setOf("Msi", "Exe", "Dmg", "Pkg", "Deb", "Rpm", "AppImage")
        assertEquals("1.4.0", validateDesktopPackageVersion("1.4.0", formats))
    }

    @Test
    fun `a minor above the Windows cap fails and names the limits`() {
        val failure = assertThrows(KiteConfigException::class.java) {
            validateDesktopPackageVersion("1.300.0", setOf("Msi"))
        }
        assertTrue(failure.message!!.contains("1.300.0"), failure.message)
        assertTrue(failure.message!!.contains("255"), failure.message)
        assertTrue(failure.message!!.contains("targetFormats"), failure.message)
    }

    @Test
    fun `the same version passes when no Windows format is requested`() {
        assertEquals("1.300.0", validateDesktopPackageVersion("1.300.0", setOf("Dmg", "Deb")))
    }

    @Test
    fun `a build above the Windows cap fails`() {
        assertThrows(KiteConfigException::class.java) {
            validateDesktopPackageVersion("1.0.70000", setOf("Exe"))
        }
    }

    @Test
    fun `a non-numeric minor fails closed rather than being read as zero`() {
        val failure = assertThrows(KiteConfigException::class.java) {
            validateDesktopPackageVersion("1.abc.0", setOf("Msi"))
        }
        assertTrue(failure.message!!.contains("1.abc.0"), failure.message)
    }

    @Test
    fun `a component too large for an Int fails closed`() {
        val failure = assertThrows(KiteConfigException::class.java) {
            validateDesktopPackageVersion("1.99999999999.0", setOf("Msi"))
        }
        assertTrue(failure.message!!.contains("99999999999"), failure.message)
    }

    @Test
    fun `the Linux slug lowercases and replaces punctuation`() {
        assertEquals("jetzy", deriveLinuxPackageName("Jetzy"))
        assertEquals("my-app", deriveLinuxPackageName("My App"))
        assertEquals("acme-tool", deriveLinuxPackageName("Acme_Tool"))
    }

    @Test
    fun `a slug that cannot start with an alphanumeric fails and names the escape hatch`() {
        val failure = assertThrows(KiteConfigException::class.java) { deriveLinuxPackageName("!!!") }
        assertTrue(failure.message!!.contains("desktop { linuxPackageName }"), failure.message)
    }

    @Test
    fun `a slug under Debian's two-character minimum fails and names the escape hatch`() {
        val failure = assertThrows(KiteConfigException::class.java) { deriveLinuxPackageName("X") }
        assertTrue(failure.message!!.contains("desktop { linuxPackageName }"), failure.message)
    }

    /** jpackage builds the .deb file, and it refuses a leading digit that Debian itself would take. */
    @Test
    fun `a derived name that starts with a digit is refused for a deb and names the escape hatch`() {
        listOf("2048 Game", "7 Minute Workout").forEach { appName ->
            val derived = deriveLinuxPackageName(appName)
            val failure = assertThrows(KiteConfigException::class.java) { validateLinuxPackageName(derived) }
            assertTrue(failure.message!!.contains("desktop { linuxPackageName }"), failure.message)
        }
    }

    @Test
    fun `an explicit Linux package name follows the rule of jpackage`() {
        listOf("jetzy", "my-app", "lib++", "a1.b").forEach { assertEquals(it, validateLinuxPackageName(it)) }
        listOf("9lives", "Jetzy", "my app", "x", "my_app", "My App!! ", "").forEach { name ->
            assertThrows(KiteConfigException::class.java, { validateLinuxPackageName(name) }, name)
        }
    }

    @Test
    fun `the derived upgrade uuid is stable and depends on appId`() {
        assertEquals(deriveUpgradeUuid("com.acme.app"), deriveUpgradeUuid("com.acme.app"))
        assertNotEquals(deriveUpgradeUuid("com.acme.app"), deriveUpgradeUuid("com.acme.other"))
        assertTrue(
            Regex("[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                .matches(deriveUpgradeUuid("com.acme.app")),
            deriveUpgradeUuid("com.acme.app"),
        )
    }
}

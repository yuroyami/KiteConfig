package io.github.yuroyami.kiteconfig

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginCompatibilityTest {
    @Test
    fun `AGP support is explicit and bounded`() {
        assertFalse(isSupportedAgpVersion("8.5.1"))
        assertFalse(isSupportedAgpVersion("8.5"))
        assertTrue(isSupportedAgpVersion("8.5.2"))
        assertFalse(isSupportedAgpVersion("9.1"))
        assertTrue(isSupportedAgpVersion("9.1.1"))
        assertFalse(isSupportedAgpVersion("9.1.1-alpha01"))
        assertTrue(isSupportedAgpVersion("9.2.0"))
        assertTrue(isSupportedAgpVersion("9.2.1"))
        assertTrue(isSupportedAgpVersion("9.3.0"))
        assertTrue(isSupportedAgpVersion("9.3.1"))
        assertFalse(isSupportedAgpVersion("9.3.1-alpha01"))
        assertTrue(isSupportedAgpVersion("9.4.0"))
        assertTrue(isSupportedAgpVersion("9.4.1"))
        assertTrue(isSupportedAgpVersion("9.5.0"))
        assertTrue(isSupportedAgpVersion("9.5.3"))
        assertFalse(isSupportedAgpVersion("9.5.0-rc02"))
        assertFalse(isSupportedAgpVersion("9.6.0"))
        assertFalse(isSupportedAgpVersion("unknown"))
    }

    @Test
    fun `KGP support is explicit and bounded`() {
        assertFalse(isSupportedKgpVersion("2.3.20"))
        assertFalse(isSupportedKgpVersion("2.4"))
        assertFalse(isSupportedKgpVersion("2.4-release-281"))
        assertTrue(isSupportedKgpVersion("2.4.0"))
        assertTrue(isSupportedKgpVersion("2.4.0-release-281"))
        assertTrue(isSupportedKgpVersion("2.4.10"))
        assertFalse(isSupportedKgpVersion("2.4.10-RC"))
        assertFalse(isSupportedKgpVersion("2.4.0-Beta2"))
        assertFalse(isSupportedKgpVersion("2.4.0-dev-1234"))
        assertFalse(isSupportedKgpVersion("2.4.0-release-candidate"))
        assertFalse(isSupportedKgpVersion("2.4.0-release-281-extra"))
        assertTrue(isSupportedKgpVersion("2.5.0"))
        assertTrue(isSupportedKgpVersion("2.5.0-release-1"))
        assertFalse(isSupportedKgpVersion("2.5.0-RC2"))
        assertFalse(isSupportedKgpVersion("2.6.0"))
    }

    @Test
    fun `the compose range accepts the tested line and its pre-release builds`() {
        assertTrue(isSupportedComposeVersion("1.11.0"))
        assertTrue(isSupportedComposeVersion("1.12.0"))
        assertTrue(isSupportedComposeVersion("1.12.0-rc01"), "Compose ships long rc lines people build on")
        assertTrue(isSupportedComposeVersion("1.12.0-beta03"))
        assertTrue(isSupportedComposeVersion("1.13.0"))
        assertTrue(isSupportedComposeVersion("1.13.0-beta01"))
        assertTrue(isSupportedComposeVersion("1.14.0-alpha01"))
        assertTrue(isSupportedComposeVersion("1.14.0"))
    }

    @Test
    fun `the compose range rejects versions outside it`() {
        assertFalse(isSupportedComposeVersion("1.10.9"))
        assertFalse(isSupportedComposeVersion("1.15.0"))
        assertFalse(isSupportedComposeVersion("not-a-version"))
    }

    @Test
    fun `a compose version outside the range stops the desktop wiring`() {
        val message = unsupportedComposeMessage("1.10.3", guardsIgnored = false)

        assertTrue(message!!.startsWith("[KITECONFIG-COMPAT-008] Unsupported Compose Gradle plugin 1.10.3;"), message)
        assertTrue(message.contains("ignoreVersionGuards = true"), message)
    }

    @Test
    fun `the compose gate lets a supported, an ignored and an unknown version pass`() {
        assertNull(unsupportedComposeMessage("1.14.0-alpha01", guardsIgnored = false))
        assertNull(unsupportedComposeMessage("1.15.0-alpha01", guardsIgnored = true))
        assertNull(unsupportedComposeMessage(null, guardsIgnored = false))
    }
}

package io.github.yuroyami.kiteconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opentest4j.AssertionFailedError
import org.opentest4j.TestAbortedException

class AndroidSdkRequirementTest {
    @Test
    fun `a found SDK is returned on CI and on a developer machine`() {
        assertEquals("sdk", requireOnCi("sdk", "the Android SDK", ci = true))
        assertEquals("sdk", requireOnCi("sdk", "the Android SDK", ci = false))
    }

    @Test
    fun `a missing SDK fails the test on CI`() {
        val failure = assertThrows(AssertionFailedError::class.java) {
            requireOnCi<String>(null, "the Android SDK", ci = true)
        }
        assertTrue(failure.message!!.contains("the Android SDK is missing"), failure.message)
    }

    @Test
    fun `a missing SDK skips the test on a developer machine`() {
        assertThrows(TestAbortedException::class.java) {
            requireOnCi<String>(null, "the Android SDK", ci = false)
        }
    }
}

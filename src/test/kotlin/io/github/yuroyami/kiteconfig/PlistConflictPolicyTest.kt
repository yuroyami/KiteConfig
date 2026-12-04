package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Nothing can select a plist conflict policy, so the docs and the API must not promise one. */
class PlistConflictPolicyTest {
    @Test
    fun `the public policy type is deprecated`() {
        // Loaded by name, so this test does not use the deprecated type itself.
        val type = Class.forName("io.github.yuroyami.kiteconfig.PlistConflictPolicy")
        assertNotNull(type.getAnnotation(Deprecated::class.java), "PlistConflictPolicy must be deprecated")
    }

    @Test
    fun `the feature reference describes the one rule and no policy table`() {
        val section = File("FEATURES.md").readText().substringAfter("### Source Info.plist").substringBefore("\n### ")
        assertTrue(section.contains("KiteConfig replaces the value of each key that it manages"), section)
        assertFalse(section.contains("| `FAIL` |"), "FEATURES.md still lists a FAIL policy")
        assertFalse(section.contains("This is the default"), "FEATURES.md still names a default policy")
    }
}

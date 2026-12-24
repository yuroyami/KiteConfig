package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkerPackageTest {

    @Test
    fun `accepts valid packages`() {
        assertNull(invalidWorkerPackageReason("com.acme.app.generated"))
        assertNull(invalidWorkerPackageReason("kiteconfig.generated"))
        assertNull(invalidWorkerPackageReason("a"))
    }

    @Test
    fun `rejects malformed packages`() {
        assertNotNull(invalidWorkerPackageReason("1bad.pkg")) // leading digit
        assertNotNull(invalidWorkerPackageReason("com..empty")) // empty segment
        assertNotNull(invalidWorkerPackageReason("com._.generated")) // reserved underscore-only identifier
        assertNotNull(invalidWorkerPackageReason("com.___.generated"))
        assertNotNull(invalidWorkerPackageReason("a".repeat(513)))
    }

    @Test
    fun `rejects the package of the Kotlin standard library`() {
        assertNotNull(invalidWorkerPackageReason("kotlin"))
        assertNotNull(invalidWorkerPackageReason("kotlin.demo"))
        assertNull(invalidWorkerPackageReason("kotlinx.demo"))
        assertNull(invalidWorkerPackageReason("com.kotlin.demo"))
    }

    @Test
    fun `rejects a hard-keyword segment`() {
        val reason = invalidWorkerPackageReason("com.fun.gen")
        assertNotNull(reason)
        assertTrue(reason!!.contains("keyword"), reason)
    }
}

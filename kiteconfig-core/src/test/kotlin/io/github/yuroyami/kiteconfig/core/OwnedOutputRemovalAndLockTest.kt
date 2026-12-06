package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OwnedOutputRemovalAndLockTest {
    @TempDir
    lateinit var directory: File

    private val project get() = directory.resolve("project").apply { mkdirs() }

    private fun install(root: File, manifest: File, files: Map<String, String>) {
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = root,
            manifestFile = manifest,
            projectRoot = project,
            owner = "test",
            files = files.mapValues { it.value.toByteArray() },
        )
    }

    /** Two Gradle tasks in one daemon used to fail with OverlappingFileLockException (#52). */
    @Test
    fun `two threads of one JVM wait for the same installation lock`() {
        val manifest = project.resolve(".kiteconfig/owned-files-v1")
        val firstInside = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<Unit> {
                OwnedOutputSafety.withInstallationLock(manifest, project) {
                    firstInside.countDown()
                    releaseFirst.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(firstInside.await(10, TimeUnit.SECONDS))
            val second = pool.submit<String> {
                OwnedOutputSafety.withInstallationLock(manifest, project) { "second" }
            }
            Thread.sleep(200)
            assertTrue(!second.isDone, "the second caller did not wait for the first")
            releaseFirst.countDown()
            first.get(10, TimeUnit.SECONDS)
            assertEquals("second", second.get(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }

    /** A modified file used to stop the removal halfway, with earlier files already gone (#58). */
    @Test
    fun `a modified file stops the removal before anything is deleted`() {
        val root = project.resolve("ios/Assets.xcassets")
        val manifest = project.resolve(".kiteconfig/ios/owned-files-v1")
        install(root, manifest, mapOf("a.json" to "a", "b.json" to "b"))
        root.resolve("b.json").writeText("edited")

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.removeInstalledFiles(root, manifest, project, "test")
        }

        assertEquals("a", root.resolve("a.json").readText())
        assertEquals("edited", root.resolve("b.json").readText())
    }

    /** Removal skipped the install path checks (#58). */
    @Test
    fun `removal refuses an installation root outside the project`() {
        val root = project.resolve("ios/Assets.xcassets")
        val manifest = project.resolve(".kiteconfig/ios/owned-files-v1")
        install(root, manifest, mapOf("a.json" to "a"))
        val outside = directory.resolve("elsewhere").apply { mkdirs() }

        val error = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.removeInstalledFiles(outside, manifest, project, "test")
        }

        assertTrue(error.message.orEmpty().contains("outside the root project directory"), error.message)
        assertEquals("a", root.resolve("a.json").readText())
    }
}

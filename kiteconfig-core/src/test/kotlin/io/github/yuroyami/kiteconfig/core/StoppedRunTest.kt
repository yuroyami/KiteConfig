package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * Stops a write at every single change it makes on disk, in three ways: an IO error, a killed
 * process and a cancelled build. After each stop a normal run must succeed.
 */
class StoppedRunTest {

    @TempDir
    lateinit var directory: File

    private val log = RecordingLog()
    private var caseNumber = 0

    /** Not an Exception, so no rollback code runs for it, exactly like after a kill. */
    private class Killed : Error()

    private fun newProject(): File = directory.resolve("case${caseNumber++}").apply { mkdirs() }

    private fun failOnceAt(number: Int): (FileStep, Path) -> Unit {
        var count = 0
        return { step, path -> if (count++ == number) throw IOException("injected at $step $path") }
    }

    /** Every change after the kill fails too, so the disk stays as the kill left it. */
    private fun killAt(number: Int): (FileStep, Path) -> Unit {
        var count = 0
        return { _, _ -> if (count++ >= number) throw Killed() }
    }

    private fun interruptAt(number: Int): (FileStep, Path) -> Unit {
        var count = 0
        return { _, _ -> if (count++ == number) Thread.currentThread().interrupt() }
    }

    /** How many changes [block] makes on disk. */
    private fun countSteps(block: () -> Unit): Int {
        var count = 0
        FileSwap.withProbe({ _, _ -> count++ }, block)
        return count
    }

    private fun hiddenFiles(root: File) =
        root.walkTopDown().filter { it.isFile && (it.name.endsWith(".tmp") || it.name.endsWith(".journal")) }.toList()

    // ---------------------------------------------------------------- text

    private fun textProject(): File = newProject().also { root ->
        root.resolve("project.pbxproj").writeText("user project")
        root.resolve("Info.plist").writeText("user plist")
    }

    private fun texts(root: File) =
        listOf("project.pbxproj", "Info.plist").map { root.resolve(it).takeIf(File::exists)?.readText() }

    private val oldTexts = listOf("user project", "user plist")
    private val newTexts = listOf("new project", "new plist")

    private fun rewriteTexts(root: File, beforeMutation: (Int, Path) -> Unit = { _, _ -> }) {
        val files = listOf(root.resolve("project.pbxproj"), root.resolve("Info.plist"))
        files.forEach { recoverStoppedRewrite(root, it, dryRun = false, logger = log) }
        val plan = files.zip(newTexts).mapNotNull { (file, text) -> planTextChange(root, file, text, file.name) }
        applyTextRewritePlan(root, plan, backup = true, dryRun = false, logger = log, beforeMutation = beforeMutation)
    }

    private fun textSteps(): Int = textProject().let { root -> countSteps { rewriteTexts(root) } }

    @Test
    fun `an IO error at any step of a rewrite leaves all old or all new files`() {
        for (number in 0 until textSteps()) {
            val root = textProject()
            val failure = runCatching { FileSwap.withProbe(failOnceAt(number)) { rewriteTexts(root) } }.exceptionOrNull()

            assertEquals(if (failure == null) newTexts else oldTexts, texts(root), "step $number: $failure")
            assertEquals(emptyList<File>(), hiddenFiles(root).filter { failure != null }, "step $number")
            rewriteTexts(root)
            assertEquals(newTexts, texts(root), "step $number, next run")
            assertEquals(emptyList<File>(), hiddenFiles(root), "step $number, next run")
        }
    }

    @Test
    fun `a process killed at any step of a rewrite never leaves a target missing`() {
        val steps = textSteps()
        assertTrue(steps > 10, "only $steps steps were seen")
        for (number in 0 until steps) {
            val root = textProject()
            runCatching { FileSwap.withProbe(killAt(number)) { rewriteTexts(root) } }

            texts(root).forEachIndexed { index, text ->
                assertTrue(text == oldTexts[index] || text == newTexts[index], "step $number left '$text'")
            }
            rewriteTexts(root)
            assertEquals(newTexts, texts(root), "step $number, next run")
            assertEquals(emptyList<File>(), hiddenFiles(root), "step $number, next run")
        }
    }

    @Test
    fun `a cancel at any step of a rewrite takes effect after the whole batch`() {
        for (number in 0 until textSteps()) {
            val root = textProject()
            val interrupted = try {
                FileSwap.withProbe(interruptAt(number)) { rewriteTexts(root) }
                Thread.interrupted()
            } finally {
                Thread.interrupted()
            }

            assertTrue(interrupted, "step $number lost the interrupt")
            assertEquals(newTexts, texts(root), "step $number")
            assertEquals(emptyList<File>(), hiddenFiles(root), "step $number")
        }
    }

    // The rename failed with nothing at the target, and the only copy of the user's file was deleted.
    @Test
    fun `a new file that vanishes before its move leaves the original in place`() {
        val root = textProject()

        assertThrows(IOException::class.java) {
            rewriteTexts(root) { index, target ->
                if (index == 1) hiddenFiles(root).filter { target.fileName.toString() in it.name }.forEach(File::delete)
            }
        }

        assertEquals(oldTexts, texts(root))
    }

    @Test
    fun `an edit in the moment of the rename wins over the new content`() {
        val root = textProject()
        val target = root.resolve("project.pbxproj")
        var edited = false

        val failure = assertThrows(IllegalStateException::class.java) {
            FileSwap.withProbe({ step, path ->
                if (step == FileStep.SWAP && path.fileName.toString() == target.name && !edited) {
                    edited = true
                    target.writeText("typed just now")
                }
            }) { rewriteTexts(root) }
        }

        assertTrue(failure.message.orEmpty().contains("newer content was put back"), failure.message)
        assertEquals(listOf("typed just now", "user plist"), texts(root))
    }

    /** What a kill of version 3.3.0 between its two renames looks like. */
    private fun projectStoppedBy330(): File = textProject().also { root ->
        root.resolve("project.pbxproj").renameTo(root.resolve(".project.pbxproj.kiteconfig-current-123.tmp"))
        root.resolve(".project.pbxproj.kiteconfig-456.tmp").writeText("new project")
    }

    @Test
    fun `an original parked by 3_3_0 is put back before the next rewrite`() {
        val root = projectStoppedBy330()
        val target = root.resolve("project.pbxproj")
        assertEquals(".project.pbxproj.kiteconfig-current-123.tmp", parkedRewriteOriginal(target)?.name)

        recoverStoppedRewrite(root, target, dryRun = true, logger = log)
        assertFalse(target.exists(), "a dry run changed the project")
        assertTrue(log.lines.any { "would put" in it }, log.lines.toString())

        recoverStoppedRewrite(root, target, dryRun = false, logger = log)
        assertEquals("user project", target.readText())
        assertTrue(log.lines.any { "The original was put back" in it }, log.lines.toString())

        rewriteTexts(root)
        assertEquals(newTexts, texts(root))
        rewriteTexts(root)
        assertEquals(emptyList<File>(), hiddenFiles(root))
    }

    @Test
    fun `two parked originals are named and neither is chosen`() {
        val root = projectStoppedBy330()
        root.resolve(".project.pbxproj.kiteconfig-current-789.tmp").writeText("another one")

        val failure = assertThrows(IllegalStateException::class.java) {
            recoverStoppedRewrite(root, root.resolve("project.pbxproj"), dryRun = false, logger = log)
        }

        assertTrue(failure.message.orEmpty().contains("kiteconfig-current-123.tmp"), failure.message)
        assertTrue(failure.message.orEmpty().contains("kiteconfig-current-789.tmp"), failure.message)
        assertEquals(3, hiddenFiles(root).size)
    }

    @Test
    fun `a parked file that differs from its target is named and kept`() {
        val root = textProject()
        val parked = root.resolve(".Info.plist.kiteconfig-current-5.tmp").apply { writeText("maybe an edit") }

        rewriteTexts(root)

        assertEquals("maybe an edit", parked.readText())
        assertTrue(log.lines.any { parked.name in it }, log.lines.toString())
    }

    // ---------------------------------------------------------------- owned files

    private val userIcon = "user icon".toByteArray()
    private val userTemplate = "user template".toByteArray()

    private fun iconSet(version: String, count: Int = 3) =
        (1..count).associate { "mipmap/icon$it.png" to "$version-$it".toByteArray() }

    private fun install(root: File, files: Map<String, ByteArray>) = OwnedOutputSafety.installWithTakeover(
        installationRoot = root.resolve("res"),
        manifestFile = root.resolve("meta/owned-files-v1"),
        backupRoot = root.resolve("recovery"),
        projectRoot = root,
        owner = "test",
        files = files,
        additionalTakeoverFiles = listOf(root.resolve("res/mipmap/icon1.webp")),
    )

    private fun assertInstalled(root: File, files: Map<String, ByteArray>, label: String) {
        val found = root.resolve("res").walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(root.resolve("res")).invariantSeparatorsPath to it.readText() }
        assertEquals(files.mapValues { String(it.value) }, found, label)
        assertEquals(emptyList<File>(), hiddenFiles(root), label)
        assertTrue(install(root, files).isEmpty, "$label: a repeated run found work to do")
    }

    private fun firstContactProject() = newProject().also { root ->
        root.resolve("res/mipmap").mkdirs()
        root.resolve("res/mipmap/icon1.png").writeBytes(userIcon)
        root.resolve("res/mipmap/icon1.webp").writeBytes(userTemplate)
    }

    private fun updateProject() = newProject().also { install(it, iconSet("v1", count = 4)) }

    private fun eachStop(
        project: () -> File,
        stop: (Int) -> (FileStep, Path) -> Unit,
        check: (File, Throwable?, String) -> Unit,
    ) {
        val steps = project().let { root -> countSteps { install(root, iconSet("v2")) } }
        assertTrue(steps > 10, "only $steps steps were seen")
        for (number in 0 until steps) {
            val root = project()
            val failure = runCatching { FileSwap.withProbe(stop(number)) { install(root, iconSet("v2")) } }.exceptionOrNull()
            check(root, failure, "step $number")
        }
    }

    @Test
    fun `an IO error at any step of an update restores the set or completes it`() {
        eachStop(::updateProject, ::failOnceAt) { root, failure, label ->
            if (failure != null) {
                iconSet("v1", count = 4).forEach { (name, bytes) ->
                    assertArrayEquals(bytes, root.resolve("res/$name").readBytes(), "$label: $name")
                }
                assertEquals(emptyList<File>(), hiddenFiles(root), label)
            }
            install(root, iconSet("v2"))
            assertInstalled(root, iconSet("v2"), label)
        }
    }

    @Test
    fun `an update killed at any step can be repeated`() {
        eachStop(::updateProject, ::killAt) { root, _, label ->
            (1..3).forEach { assertTrue(root.resolve("res/mipmap/icon$it.png").isFile, "$label: icon$it is missing") }
            install(root, iconSet("v2"))
            assertInstalled(root, iconSet("v2"), label)
        }
    }

    /** The user may change the logo, or go back to the old one, before the next run. */
    @Test
    fun `an update killed at any step can be followed by a different one`() {
        listOf(iconSet("v1", count = 4), iconSet("v3", count = 2)).forEach { next ->
            eachStop(::updateProject, ::killAt) { root, _, label ->
                install(root, next)
                assertInstalled(root, next, label)
            }
        }
    }

    @Test
    fun `two killed runs in a row still leave a tree the next run accepts`() {
        val steps = updateProject().let { root -> countSteps { install(root, iconSet("v2")) } }
        for (first in 0 until steps) {
            for (second in 0 until steps step 3) {
                val root = updateProject()
                runCatching { FileSwap.withProbe(killAt(first)) { install(root, iconSet("v2")) } }
                runCatching { FileSwap.withProbe(killAt(second)) { install(root, iconSet("v3")) } }
                install(root, iconSet("v4"))
                assertInstalled(root, iconSet("v4"), "steps $first and $second")
            }
        }
    }

    @Test
    fun `a first contact killed at any step keeps the user's files reachable`() {
        eachStop(::firstContactProject, ::killAt) { root, _, label ->
            assertTrue(root.resolve("res/mipmap/icon1.png").isFile, "$label: the launcher icon is missing")
            fun reachable(content: ByteArray) =
                root.walkTopDown().any { it.isFile && it.readBytes().contentEquals(content) }
            assertTrue(reachable(userIcon) && reachable(userTemplate), "$label lost a user file")

            install(root, iconSet("v2"))
            assertInstalled(root, iconSet("v2"), label)
            assertTrue(reachable(userIcon) && reachable(userTemplate), "$label: the next run lost a user file")
        }
    }

    @Test
    fun `an IO error at any step of a first contact restores the user's files`() {
        eachStop(::firstContactProject, ::failOnceAt) { root, failure, label ->
            if (failure == null) {
                // Only a cleanup step failed. The next run repeats it.
                install(root, iconSet("v2"))
                return@eachStop assertInstalled(root, iconSet("v2"), label)
            }
            assertArrayEquals(userIcon, root.resolve("res/mipmap/icon1.png").readBytes(), label)
            assertArrayEquals(userTemplate, root.resolve("res/mipmap/icon1.webp").readBytes(), label)
            assertEquals(2, root.resolve("res").walkTopDown().count { it.isFile }, label)
        }
    }

    @Test
    fun `a cancel at any step of an update takes effect after the whole batch`() {
        eachStop(::updateProject, ::interruptAt) { root, failure, label ->
            assertTrue(Thread.interrupted(), "$label lost the interrupt")
            assertEquals(null, failure, label)
            assertInstalled(root, iconSet("v2"), label)
        }
    }

    /** Version 3.3.0 had no journal: some files are new, and the receipt is still the old one. */
    @Test
    fun `a half written update of 3_3_0 can be repeated`() {
        val root = updateProject()
        root.resolve("res/mipmap/icon1.png").writeText("v2-1")
        root.resolve("res/mipmap/.icon2.png.rollback-current-77.tmp").writeText("v1-2")
        root.resolve("res/mipmap/.icon2.png.rollback-snapshot-78.tmp").writeText("v2-2")
        root.resolve("meta/.owned-files-v1.rollback-snapshot-79.tmp").writeText("half a receipt")

        install(root, iconSet("v2"))

        assertInstalled(root, iconSet("v2"), "3.3.0 leftovers")
    }

    @Test
    fun `a stopped update of a generated folder can be repeated`() {
        val steps = run {
            val root = newProject()
            generate(root, "one")
            countSteps { generate(root, "two") }
        }
        for (number in 0 until steps) {
            val root = newProject()
            generate(root, "one")
            runCatching { FileSwap.withProbe(killAt(number)) { generate(root, "two") } }
            generate(root, "three")
            assertEquals("three", root.resolve("build/out/App.kt").readText(), "step $number")
            assertEquals(emptyList<File>(), hiddenFiles(root), "step $number")
        }
    }

    private fun generate(root: File, content: String) = OwnedOutputSafety.replaceGeneratedTree(
        root.resolve("build/out"), root.resolve("build"), "test", mapOf("App.kt" to content.toByteArray()),
    )
}

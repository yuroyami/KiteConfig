package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

class RewriteSafetyTest {

    private val log = RecordingLog()

    /** Plans and applies one new content for [file], and returns how many files were written. */
    private fun rewrite(
        dir: File,
        file: File,
        content: String,
        backup: Boolean = false,
        beforeMutation: (Int, java.nio.file.Path) -> Unit = { _, _ -> },
    ): Int = applyTextRewritePlan(
        dir,
        listOfNotNull(planTextChange(dir, file, content, "x")),
        backup = backup,
        dryRun = false,
        logger = log,
        beforeMutation = beforeMutation,
    ).written

    private fun hiddenFiles(dir: File) = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

    // --- F4: backup is write-once. The earliest pristine copy survives later
    // (possibly already-modified) writes. -------------------------------------
    @Test
    fun `backup is write-once and keeps the first pristine copy`(@TempDir dir: File) {
        val f = File(dir, "project.pbxproj").apply { writeText("ORIGINAL") }

        rewrite(dir, f, "EDIT1", backup = true)
        rewrite(dir, f, "EDIT2", backup = true)

        assertEquals("ORIGINAL", textBackupFile(dir, f).readText())
        assertEquals("EDIT2", f.readText())
    }

    // --- F1: write goes through a temp file and lands atomically, leaving no
    // stray temp behind. ------------------------------------------------------
    @Test
    fun `atomic write replaces content and leaves no temp file`(@TempDir dir: File) {
        val created = File(dir, "a.txt")
        val replaced = File(dir, "b.txt").apply { writeText("old") }
        rewrite(dir, created, "hello")
        rewrite(dir, replaced, "hello")

        assertEquals("hello", created.readText())
        assertEquals("hello", replaced.readText())
        assertTrue(hiddenFiles(dir).isEmpty(), dir.listFiles()!!.joinToString())
    }

    @Test
    fun `identical content is a no-op and writes no backup`(@TempDir dir: File) {
        val f = File(dir, "a.txt").apply { writeText("same") }

        assertEquals(0, rewrite(dir, f, "same", backup = true))
        assertTrue(!textBackupFile(dir, f).exists())
    }

    // The app folder of a new Xcode project belongs to the target as a whole, so a backup
    // in it could end up in the app.
    @Test
    fun `a new backup goes to the recovery folder and an older one stays the only one`(@TempDir dir: File) {
        val app = File(dir, "iosApp").apply { mkdirs() }
        val fresh = File(app, "Info.plist").apply { writeText("first") }
        val known = File(app, "project.pbxproj").apply { writeText("second") }
        val olderBackup = File(known.path + BACKUP_SUFFIX).apply { writeText("first") }

        rewrite(dir, fresh, "changed", backup = true)
        rewrite(dir, known, "changed", backup = true)

        assertEquals("first", File(dir, ".kiteconfig/recovery/text/iosApp/Info.plist$BACKUP_SUFFIX").readText())
        assertEquals(setOf("Info.plist", "project.pbxproj", olderBackup.name), app.list()!!.toSet())
        assertEquals("first", olderBackup.readText())
        assertEquals(olderBackup, textBackupFile(dir, known))
    }

    @Test
    fun `contained path rejects parent traversal`(@TempDir dir: File) {
        val outside = File(dir, "../outside.txt")
        assertThrows(IllegalArgumentException::class.java) {
            requireContainedPath(dir, outside, mustExist = false)
        }
    }

    @Test
    fun `contained path rejects a symlink target`(@TempDir dir: File) {
        val real = File(dir, "real.txt").apply { writeText("x") }
        val link = File(dir, "link.txt")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        assertThrows(IllegalArgumentException::class.java) { requireContainedPath(dir, link) }
    }

    @Test
    fun `strict text snapshot rejects an oversized sparse file without an unbounded read`(@TempDir dir: File) {
        val file = dir.resolve("oversized.txt")
        FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.position(MAX_REWRITE_TEXT_BYTES)
            channel.write(ByteBuffer.wrap(byteArrayOf(0)))
        }

        val failure = assertThrows(IllegalArgumentException::class.java) {
            readUtf8SnapshotStrict(file)
        }

        assertTrue(failure.message.orEmpty().contains("limit $MAX_REWRITE_TEXT_BYTES bytes"), failure.message)
    }

    @Test
    fun `batch plan writes all files and creates pristine backups`(@TempDir dir: File) {
        val first = File(dir, "first.txt").apply { writeText("one") }
        val second = File(dir, "second.txt").apply { writeText("two") }
        val plan = listOfNotNull(
            planTextChange(dir, first, "ONE", "first"),
            planTextChange(dir, second, "TWO", "second"),
        )
        val result = applyTextRewritePlan(dir, plan, backup = true, dryRun = false, logger = log)
        assertEquals(2, result.written)
        assertEquals("ONE", first.readText())
        assertEquals("TWO", second.readText())
        assertEquals("one", textBackupFile(dir, first).readText())
        assertEquals("two", textBackupFile(dir, second).readText())
    }

    // Two Gradle tasks of one build can commit at the same time on two threads of the daemon.
    // The second one must wait for the first, not fail on the file lock of its own JVM.
    @Test
    fun `a second rewrite in the same JVM waits for the first one`(@TempDir dir: File) {
        val first = File(dir, "a.txt").apply { writeText("a") }
        val second = File(dir, "b.txt").apply { writeText("b") }
        val insideLock = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val holder = pool.submit {
                applyTextRewritePlan(
                    dir, listOf(planTextChange(dir, first, "a2", "a")!!), backup = false, dryRun = false, logger = log,
                    beforeMutation = { _, _ ->
                        insideLock.countDown()
                        release.await()
                    },
                )
            }
            assertTrue(insideLock.await(10, java.util.concurrent.TimeUnit.SECONDS), "the first rewrite never took the lock")
            val waiter = pool.submit {
                applyTextRewritePlan(
                    dir, listOf(planTextChange(dir, second, "b2", "b")!!), backup = false, dryRun = false, logger = log,
                )
            }
            // The waiter must still be waiting, not failed, while the first rewrite holds the lock.
            assertThrows(java.util.concurrent.TimeoutException::class.java) {
                waiter.get(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            release.countDown()
            holder.get(10, java.util.concurrent.TimeUnit.SECONDS)
            waiter.get(10, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertEquals("a2", first.readText())
        assertEquals("b2", second.readText())
    }

    @Test
    fun `dry run prints plan without touching target`(@TempDir dir: File) {
        val file = File(dir, "Info.plist").apply { writeText("old") }
        val plan = listOfNotNull(planTextChange(dir, file, "new", "plist"))
        val result = applyTextRewritePlan(dir, plan, backup = true, dryRun = true, logger = log)
        assertTrue(result.dryRun)
        assertEquals("old", file.readText())
        assertTrue(!textBackupFile(dir, file).exists())
    }

    @Test
    fun `diff preview bounds changed regions and escapes terminal controls`(@TempDir dir: File) {
        val old = (0 until 100).joinToString("\n") { "old-$it-${"o".repeat(1_000)}" }
        val new = (0 until 100).joinToString("\n") { "new-$it-\u001B[31m${"n".repeat(1_000)}" }

        val preview = renderUnifiedDiff(dir.resolve("unsafe\u001B[2J.pbxproj"), old, new)

        assertTrue(preview.length < 50_000, preview.length.toString())
        assertTrue(preview.contains("removed line(s) omitted"), preview)
        assertTrue(preview.contains("added line(s) omitted"), preview)
        assertTrue(preview.contains("\\u001b[31m"), preview)
        assertTrue(!preview.contains('\u001B'), preview)
        assertTrue(!preview.contains("n".repeat(600)), preview)
    }

    // The preview printed one block from the first to the last change, cut after 40 lines.
    @Test
    fun `diff preview shows every changed line of edits far apart and nothing else`(@TempDir dir: File) {
        val old = (1..200).map { "line $it" }.toMutableList()
        old[19] = "MARKETING_VERSION = 1;"
        old[149] = "PRODUCT_BUNDLE_IDENTIFIER = a;"
        val new = old.toMutableList()
        new[19] = "MARKETING_VERSION = 2;"
        new[149] = "PRODUCT_BUNDLE_IDENTIFIER = b;"
        new.add(100, "inserted")

        val changed = renderUnifiedDiff(dir.resolve("project.pbxproj"), old.joinToString("\n"), new.joinToString("\n"))
            .lines().drop(2).filter { it.startsWith("-") || it.startsWith("+") }

        assertEquals(
            listOf(
                "-MARKETING_VERSION = 1;", "+MARKETING_VERSION = 2;", "+inserted",
                "-PRODUCT_BUNDLE_IDENTIFIER = a;", "+PRODUCT_BUNDLE_IDENTIFIER = b;",
            ),
            changed,
        )
    }

    @Test
    fun `diff preview matches a reference on random edits`(@TempDir dir: File) {
        val random = java.util.Random(7)
        repeat(300) {
            val old = List(random.nextInt(12)) { "abc"[random.nextInt(3)].toString() }
            val new = List(random.nextInt(12)) { "abc"[random.nextInt(3)].toString() }
            val body = renderUnifiedDiff(dir, old.joinToString("\n"), new.joinToString("\n")).lines().drop(2)
                .filterNot { it.startsWith("@@") }
            val a = old.joinToString("\n").split("\n")
            val b = new.joinToString("\n").split("\n")
            // Longest common subsequence, the slow way.
            val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
            for (i in a.indices) for (j in b.indices) {
                lcs[i + 1][j + 1] = if (a[i] == b[j]) lcs[i][j] + 1 else maxOf(lcs[i][j + 1], lcs[i + 1][j])
            }
            val shared = lcs[a.size][b.size]
            assertEquals(a.size - shared, body.count { it.startsWith("-") }, "$a -> $b: $body")
            assertEquals(b.size - shared, body.count { it.startsWith("+") }, "$a -> $b: $body")
        }
    }

    @Test
    fun `a diff preview cut for size still lists the settings it hides`(@TempDir dir: File) {
        val old = (0 until 100).joinToString("\n") { "a$it ${"x".repeat(600)}" } + "\nPRODUCT_BUNDLE_IDENTIFIER = a;"
        val new = (0 until 100).joinToString("\n") { "b$it ${"x".repeat(600)}" } +
            "\nPRODUCT_BUNDLE_IDENTIFIER = ${"b".repeat(600)};"

        val preview = renderUnifiedDiff(dir, old, new)

        assertTrue(preview.lines().last().contains("PRODUCT_BUNDLE_IDENTIFIER"), preview.takeLast(300))
    }

    @Test
    fun `rewrite derived from an old snapshot refuses a concurrent edit`(@TempDir dir: File) {
        val file = dir.resolve("Info.plist").apply { writeText("source A") }
        val snapshot = readUtf8SnapshotStrict(file)
        file.writeText("external B")
        val plan = listOfNotNull(planTextChange(dir, file, "derived from A", "plist", snapshot))

        assertThrows(IllegalStateException::class.java) {
            applyTextRewritePlan(dir, plan, backup = false, dryRun = false, logger = log)
        }

        assertEquals("external B", file.readText())
    }

    @Test
    fun `batch revalidates each target immediately before its move`(@TempDir dir: File) {
        val first = dir.resolve("first.txt").apply { writeText("one") }
        val second = dir.resolve("second.txt").apply { writeText("two") }
        val plan = listOfNotNull(
            planTextChange(dir, first, "ONE", "first"),
            planTextChange(dir, second, "TWO", "second"),
        )

        assertThrows(IllegalStateException::class.java) {
            applyTextRewritePlan(
                dir,
                plan,
                backup = false,
                dryRun = false,
                logger = log,
            ) { index, _ ->
                if (index == 1) second.writeText("external second")
            }
        }

        assertEquals("one", first.readText())
        assertEquals("external second", second.readText())
    }

    @Test
    fun `batch backup contains planned bytes when target changes before mutation`(@TempDir dir: File) {
        val file = dir.resolve("Info.plist").apply { writeText("planned original") }
        val plan = listOfNotNull(planTextChange(dir, file, "generated", "plist"))

        assertThrows(IllegalStateException::class.java) {
            applyTextRewritePlan(
                dir,
                plan,
                backup = true,
                dryRun = false,
                logger = log,
            ) { _, _ -> file.writeText("external edit") }
        }

        assertEquals("planned original", textBackupFile(dir, file).readText())
        assertEquals("external edit", file.readText())
    }

    @Test
    fun `rollback preserves an external edit made after an earlier batch write`(@TempDir dir: File) {
        val first = dir.resolve("first.txt").apply { writeText("one") }
        val second = dir.resolve("second.txt").apply { writeText("two") }
        val plan = listOfNotNull(
            planTextChange(dir, first, "ONE", "first"),
            planTextChange(dir, second, "TWO", "second"),
        )

        assertThrows(java.io.IOException::class.java) {
            applyTextRewritePlan(
                dir,
                plan,
                backup = false,
                dryRun = false,
                logger = log,
            ) { index, _ ->
                if (index == 1) {
                    first.writeText("external after write")
                    throw java.io.IOException("injected second-write failure")
                }
            }
        }

        assertEquals("external after write", first.readText())
        assertEquals("two", second.readText())
    }
}

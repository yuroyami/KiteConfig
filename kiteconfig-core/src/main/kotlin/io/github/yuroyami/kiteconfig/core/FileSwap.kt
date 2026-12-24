package io.github.yuroyami.kiteconfig.core

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ThreadLocalRandom

/** One change on disk. Tests stop or fail a transaction before each of them. */
internal enum class FileStep { STAGE, WRITE, LINK, SWAP, CREATE, MOVE_ASIDE, DELETE }

/** What a hidden sibling of a target is, read back from its name. */
internal enum class LeftoverKind(val marker: String) {
    /** New content that was never moved into place. Always written by this plugin. */
    NEW("kiteconfig-new"),

    /** The replaced or removed original, kept until its batch is complete. */
    OLD("kiteconfig-old"),

    /** Content that a message named, because no other place was free. Never deleted here. */
    KEPT("kiteconfig-kept"),

    /** New content or a rollback snapshot of version 3.3.0 or older. */
    LEGACY_TEXT_STAGED("kiteconfig"),
    LEGACY_OWNED_STAGED("rollback-snapshot"),

    /** The original that version 3.3.0 or older moved away before it moved the new file in. */
    LEGACY_TEXT_PARKED("kiteconfig-current"),
    LEGACY_OWNED_PARKED("rollback-current"),
}

/** A hidden sibling that an earlier, stopped run left beside [target]. */
internal class Leftover(val path: Path, val target: Path, val kind: LeftoverKind)

/**
 * The file steps that every writer of this plugin shares.
 *
 * A replacement is one atomic rename over the target, so the target path holds
 * either the old or the new file, also when the process is killed. Before that
 * rename the original gets a second, hidden name. The second name shows an edit
 * that arrives in the same moment, and it is the source of a rollback, so a
 * rollback needs no free disk space.
 *
 * A build cancel interrupts the thread, and an interrupt closes any open file
 * channel. Each step that uses a channel holds the interrupt back until it is
 * done, so a cancel never cuts a batch in half.
 *
 * Callers check containment and symlinks first. Conflicts throw [IllegalStateException].
 */
internal object FileSwap {
    private val probe = ThreadLocal<((FileStep, Path) -> Unit)?>()

    /** Runs [block] with [onStep] called before each change on disk. For tests only. */
    fun <T> withProbe(onStep: (FileStep, Path) -> Unit, block: () -> T): T {
        probe.set(onStep)
        try {
            return block()
        } finally {
            probe.remove()
        }
    }

    private fun step(kind: FileStep, path: Path) {
        probe.get()?.invoke(kind, path)
    }

    /** Runs [block] to its end. A pending interrupt is set again afterwards. */
    fun <T> uninterrupted(block: () -> T): T {
        var interrupted = false
        try {
            while (true) {
                if (Thread.interrupted()) interrupted = true
                try {
                    return block()
                } catch (_: ClosedByInterruptException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    fun exists(path: Path): Boolean = Files.exists(path, NOFOLLOW_LINKS)

    /**
     * Writes [bytes] to a new hidden sibling of [target] and syncs it to disk.
     *
     * The file gets the mode of [modeOf] when that exists, else the mode any new file gets.
     */
    fun stage(target: Path, bytes: ByteArray, modeOf: Path = target): Path = uninterrupted {
        Files.createDirectories(target.parent)
        val staged = unusedSibling(target, LeftoverKind.NEW)
        val mode = posixMode(modeOf)
        step(FileStep.STAGE, staged)
        try {
            val options = setOf<OpenOption>(CREATE_NEW, WRITE, NOFOLLOW_LINKS)
            val channel = if (mode == null) {
                Files.newByteChannel(staged, options)
            } else {
                Files.newByteChannel(staged, options, PosixFilePermissions.asFileAttribute(mode))
            }
            channel.use {
                step(FileStep.WRITE, staged)
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) it.write(buffer)
                (it as? FileChannel)?.force(true)
            }
            // The mode above went through the umask, so set it exactly.
            if (mode != null) runCatching { Files.setPosixFilePermissions(staged, mode) }
            staged
        } catch (failure: Throwable) {
            discard(staged)
            throw failure
        }
    }

    private fun posixMode(path: Path): Set<PosixFilePermission>? = runCatching {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return null
        Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            ?.readAttributes()?.permissions()
    }.getOrNull()

    /**
     * True when [path] is a regular file with exactly [expected], or is absent and [expected] is null.
     *
     * A file that cannot be read is an error, not a difference.
     */
    fun holds(path: Path, expected: ByteArray?): Boolean {
        if (!exists(path)) return expected == null
        if (expected == null) return false
        return uninterrupted {
            try {
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attributes.isRegularFile || attributes.size() != expected.size.toLong()) return@uninterrupted false
                var offset = 0
                var equal = true
                consumeStable(path, expected.size.toLong(), "transaction file", { throw Unstable() }) { buffer, start, count ->
                    for (index in 0 until count) {
                        if (buffer[start + index] != expected[offset + index]) equal = false
                    }
                    offset += count
                }
                equal && offset == expected.size
            } catch (_: Unstable) {
                false
            } catch (_: NoSuchFileException) {
                false
            }
        }
    }

    private class Unstable : RuntimeException()

    /**
     * Moves [staged] over [target] in one step, if [target] still holds [expected].
     *
     * With [expected] null the target must be absent. Returns the second name of the original, or
     * null when there is none. The caller keeps that name until its batch is complete.
     */
    fun swap(target: Path, staged: Path, stagedBytes: ByteArray, expected: ByteArray?): Path? {
        if (expected == null) {
            check(createOnly(staged, target)) { "$target appeared after it was checked, so it was not overwritten" }
            return null
        }
        val original = secondName(target)
        var swapped = false
        try {
            check(exists(target)) { "$target disappeared after it was read, so it was not written" }
            check(holds(target, expected)) { "$target changed after it was read, so it was not overwritten" }
            step(FileStep.SWAP, target)
            Files.move(staged, target, ATOMIC_MOVE)
            swapped = true
        } finally {
            if (!swapped) original?.let(::discard)
        }
        forceDirectory(target.parent)
        if (original != null && !holds(original, expected)) {
            // Another program wrote into the old file in the moment before the rename.
            if (holds(target, stagedBytes)) {
                step(FileStep.SWAP, target)
                Files.move(original, target, ATOMIC_MOVE)
                error("$target changed while it was being replaced, so the newer content was put back")
            }
            error("$target changed while it was being replaced. The other version is at ${keep(original, target)}")
        }
        return original
    }

    /** A hard link beside [target], or null where the file system has none. */
    private fun secondName(target: Path): Path? {
        val link = unusedSibling(target, LeftoverKind.OLD)
        return try {
            step(FileStep.LINK, link)
            Files.createLink(link, target)
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Moves [source] to [target] only when nothing is there. False when something is. */
    fun createOnly(source: Path, target: Path): Boolean {
        try {
            step(FileStep.CREATE, target)
            // ATOMIC_MOVE may replace an existing target. A plain sibling move never does.
            Files.move(source, target)
        } catch (failure: Exception) {
            if (exists(source) && exists(target)) return false
            throw failure
        }
        forceDirectory(target.parent)
        return true
    }

    /** Overwrites a file that only this plugin reads. */
    fun overwriteOwn(target: Path, bytes: ByteArray) {
        val staged = stage(target, bytes)
        try {
            step(FileStep.SWAP, target)
            Files.move(staged, target, ATOMIC_MOVE)
            forceDirectory(target.parent)
        } finally {
            discard(staged)
        }
    }

    /**
     * Takes [target] away if it still holds [expected], and returns its hidden name.
     *
     * The file is moved first and compared afterwards, so an edit in between is never deleted.
     */
    fun takeAway(target: Path, expected: ByteArray): Path {
        val aside = unusedSibling(target, LeftoverKind.OLD)
        try {
            step(FileStep.MOVE_ASIDE, target)
            Files.move(target, aside)
        } catch (_: NoSuchFileException) {
            error("$target disappeared before it was removed")
        }
        forceDirectory(target.parent)
        val unchanged = try {
            holds(aside, expected)
        } catch (failure: Exception) {
            if (!createOnly(aside, target)) {
                failure.addSuppressed(IllegalStateException("The unreadable file is at ${keep(aside, target)}"))
            }
            throw failure
        }
        if (!unchanged) {
            check(createOnly(aside, target)) {
                "$target changed while it was being removed. The other version is at ${keep(aside, target)}"
            }
            error("$target changed before it was removed, so it was left in place")
        }
        return aside
    }

    /**
     * Brings [target] back to [original] after a failed batch.
     *
     * [written] is what the batch put there, null when it removed the file. [kept] is the second
     * name of the original, when one exists. A missing target is restored. A target that holds
     * anything else is newer, so it stays, and the result is false.
     */
    fun putBack(target: Path, written: ByteArray?, original: ByteArray?, kept: Path?): Boolean {
        if (holds(target, original)) return true
        val present = exists(target)
        if (present && (written == null || !holds(target, written))) return false
        if (original == null) {
            discard(takeAway(target, checkNotNull(written)))
            return true
        }
        val source = kept?.takeIf { holds(it, original) } ?: stage(target, original)
        if (!present) return createOnly(source, target)
        step(FileStep.SWAP, target)
        Files.move(source, target, ATOMIC_MOVE)
        forceDirectory(target.parent)
        return true
    }

    /** Gives [path] a name that later runs do not clean up, for a message to point at. */
    fun keep(path: Path, target: Path): Path {
        val kept = unusedSibling(target, LeftoverKind.KEPT)
        return runCatching {
            Files.move(path, kept)
            kept
        }.getOrDefault(path)
    }

    /** Deletes a hidden file. A failure is harmless, because the next run cleans up. */
    fun discard(path: Path) {
        runCatching {
            step(FileStep.DELETE, path)
            Files.deleteIfExists(path)
        }
    }

    /** Deletes what a stopped run staged for [target]. Call it under the lock that guards the target. */
    fun discardStaged(target: Path) {
        leftovers(listOf(target)).filter { it.kind == LeftoverKind.NEW }.forEach { discard(it.path) }
    }

    fun forceDirectory(directory: Path) {
        runCatching { uninterrupted { FileChannel.open(directory, READ).use { it.force(true) } } }
    }

    private fun unusedSibling(target: Path, kind: LeftoverKind): Path = target.resolveSibling(
        ".${target.fileName}.${kind.marker}-${ThreadLocalRandom.current().nextLong(Long.MAX_VALUE)}.tmp",
    )

    /** The hidden files that stopped runs left beside [targets]. Reads each folder once. */
    fun leftovers(targets: Collection<Path>): List<Leftover> =
        targets.distinct().groupBy { it.parent }.flatMap { (parent, inParent) ->
            if (parent == null || !Files.isDirectory(parent, NOFOLLOW_LINKS)) return@flatMap emptyList()
            val byName = inParent.associateBy { it.fileName.toString() }
            Files.newDirectoryStream(parent, ".*.tmp").use { entries ->
                entries.mapNotNull { entry ->
                    val (name, kind) = parseLeftoverName(entry.fileName.toString()) ?: return@mapNotNull null
                    val target = byName[name] ?: return@mapNotNull null
                    Leftover(entry, target, kind).takeIf { Files.isRegularFile(entry, NOFOLLOW_LINKS) }
                }
            }.sortedBy { it.path.toString() }
        }

    private val leftoverName = Regex(
        """\.(.+)\.(${LeftoverKind.entries.joinToString("|") { Regex.escape(it.marker) }})-\d+\.tmp""",
    )

    /** The target name and the kind behind a hidden file name, or null for any other file. */
    fun parseLeftoverName(name: String): Pair<String, LeftoverKind>? {
        val match = leftoverName.matchEntire(name) ?: return null
        return match.groupValues[1] to LeftoverKind.entries.first { it.marker == match.groupValues[2] }
    }

    /**
     * Streams one regular file with a hard size limit, and fails when it changes meanwhile.
     *
     * [fail] gets the reason and must throw. Channel use, so callers wrap it in [uninterrupted].
     */
    inline fun consumeStable(
        path: Path,
        maximumBytes: Long,
        label: String,
        fail: (String) -> Nothing,
        consume: (ByteArray, Int, Int) -> Unit,
    ) {
        require(maximumBytes >= 0) { "maximumBytes must not be negative" }
        val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!before.isRegularFile) fail("$label is not a regular no-follow file: $path")
        if (before.size() > maximumBytes) fail("$label is too large or unsafe: $path (limit $maximumBytes bytes)")
        var total = 0L
        Files.newByteChannel(path, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use { channel ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val byteBuffer = ByteBuffer.wrap(buffer)
            while (true) {
                byteBuffer.clear()
                val count = channel.read(byteBuffer)
                if (count < 0) break
                if (count == 0) continue
                if (count.toLong() > maximumBytes - total) {
                    fail("$label grew beyond $maximumBytes bytes while being read: $path")
                }
                consume(buffer, 0, count)
                total += count
            }
        }
        val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (
            !after.isRegularFile ||
            total != before.size() ||
            after.size() != before.size() ||
            after.fileKey() != before.fileKey() ||
            after.lastModifiedTime() != before.lastModifiedTime() ||
            after.creationTime() != before.creationTime()
        ) {
            fail("$label changed while being read: $path")
        }
    }
}

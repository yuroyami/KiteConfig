package io.github.yuroyami.kiteconfig.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Suffix of the copy KiteConfig keeps of a user-owned text file. See [textBackupFile]. */
@InternalKiteCoreApi
public const val BACKUP_SUFFIX: String = ".kiteconfig.bak"

/** Where those copies go, below the rewrite root and outside every app source folder. */
private const val TEXT_BACKUP_DIRECTORY = ".kiteconfig/recovery/text"
private const val DEFAULT_LOCK_DIRECTORY = ".gradle/kiteconfig"
internal const val MAX_REWRITE_TEXT_BYTES = 64L * 1024L * 1024L

/** How many characters a preview spends on removed lines, on added lines and on context, each. */
private const val MAX_DIFF_CHARS_PER_SIDE = 20_000
private const val MAX_DIFF_CONTEXT_LINES = 3
private const val MAX_DIFF_LISTED_NAMES = 40

/** Above this many changed lines the exact diff is not worth its memory. */
private const val MAX_EXACT_DIFF_EDITS = 1_000
private const val MAX_DIFF_LINE_CHARS = 512
private const val MAX_DIFF_PATH_CHARS = 1_024

@InternalKiteCoreApi
public data class PlannedTextChange(
    val file: File,
    val originalBytes: ByteArray?,
    val originalText: String?,
    val newText: String,
    val label: String,
)

/** One strict UTF-8 read used both to derive and later validate a rewrite. */
@InternalKiteCoreApi
public data class Utf8FileSnapshot(
    val file: File,
    val bytes: ByteArray,
    val text: String,
)

@InternalKiteCoreApi
public data class RewriteApplyResult(public val planned: Int, public val written: Int, public val dryRun: Boolean)

/** Decode UTF-8 without silently replacing malformed bytes or accepting a BOM. */
@InternalKiteCoreApi
public fun readUtf8SnapshotStrict(file: File): Utf8FileSnapshot {
    val bytes = readRegularFileBoundedStable(
        file.toPath(),
        MAX_REWRITE_TEXT_BYTES,
        "in-place text migration input",
    )
    require(!(bytes.size >= 2 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
        (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())))) {
        "${file.path} is UTF-16; the in-place migration supports UTF-8 text only"
    }
    val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
    require(offset == 0) { "${file.path} has a UTF-8 BOM; refusing a rewrite that would change its encoding marker" }
    val text = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
    return Utf8FileSnapshot(file.absoluteFile.normalize(), bytes, text)
}

internal fun readUtf8Strict(file: File): String = readUtf8SnapshotStrict(file).text

/**
 * Resolve [candidate] inside [root], rejecting `..` escapes and every symlink in
 * the existing path. The returned file is normalized but not symlink-resolved.
 */
@InternalKiteCoreApi
public fun requireContainedPath(
    root: File,
    candidate: File,
    mustExist: Boolean = true,
    requireRegularFile: Boolean = true,
): File {
    val rootPath = root.toPath().toAbsolutePath().normalize()
    require(Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) { "rewrite root is not a directory: $rootPath" }
    require(!Files.isSymbolicLink(rootPath)) { "rewrite root may not be a symlink: $rootPath" }
    val path = candidate.toPath().toAbsolutePath().normalize()
    require(path.startsWith(rootPath)) { "path escapes the allowed rewrite root $rootPath: $path" }

    var cursor = rootPath
    val relative = rootPath.relativize(path)
    relative.forEach { part ->
        cursor = cursor.resolve(part)
        if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
            require(!Files.isSymbolicLink(cursor)) { "symlink traversal is not allowed for rewrites: $cursor" }
            // The JDK reports a Windows junction as "other", not as a symlink.
            require(!Files.readAttributes(cursor, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isOther) {
                "junction or special file is not allowed for rewrites: $cursor"
            }
        }
    }
    if (mustExist) require(Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { "rewrite target does not exist: $path" }
    if (mustExist && requireRegularFile) {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "rewrite target is not a regular file: $path" }
    }

    val rootReal = rootPath.toRealPath(LinkOption.NOFOLLOW_LINKS)
    val existing = generateSequence(path) { it.parent }.firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        ?: error("no existing ancestor for $path")
    require(existing.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(rootReal)) {
        "resolved path escapes the allowed rewrite root $rootReal: $path"
    }
    return path.toFile()
}

@InternalKiteCoreApi
public fun planTextChange(
    root: File,
    file: File,
    content: String,
    label: String,
    snapshot: Utf8FileSnapshot? = null,
): PlannedTextChange? {
    val exists = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    val safe = requireContainedPath(root, file, mustExist = snapshot != null || exists, requireRegularFile = true)
    val original = snapshot?.also {
        require(it.file.toPath().toAbsolutePath().normalize() == safe.toPath().toAbsolutePath().normalize()) {
            "rewrite snapshot belongs to ${it.file.path}, not ${safe.path}"
        }
    } ?: if (Files.exists(safe.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        readUtf8SnapshotStrict(safe)
    } else {
        null
    }
    if (original?.text == content) return null
    return PlannedTextChange(safe, original?.bytes, original?.text, content, label)
}

/**
 * The copy of [file] that a rewrite with backups on makes, or has made.
 *
 * New copies go below `.kiteconfig/recovery/text` of [root]. Version 3.3.0 and older put the copy
 * beside the file. When such a copy exists it stays the one copy, so the first version survives.
 */
@InternalKiteCoreApi
public fun textBackupFile(root: File, file: File): File {
    val beside = File(file.path + BACKUP_SUFFIX)
    if (Files.exists(beside.toPath(), LinkOption.NOFOLLOW_LINKS)) return beside
    val rootPath = root.toPath().toAbsolutePath().normalize()
    val path = file.toPath().toAbsolutePath().normalize()
    if (path == rootPath || !path.startsWith(rootPath)) return beside
    return rootPath.resolve(TEXT_BACKUP_DIRECTORY).resolve(rootPath.relativize(path).toString() + BACKUP_SUFFIX).toFile()
}

/**
 * The hidden original of [file], when a stopped run of version 3.3.0 or older left the path empty.
 *
 * Those versions moved the original away before they moved the new file in.
 */
@InternalKiteCoreApi
public fun parkedRewriteOriginal(file: File): File? {
    val path = file.toPath().toAbsolutePath().normalize()
    if (FileSwap.exists(path)) return null
    return FileSwap.leftovers(listOf(path)).firstOrNull { it.kind in ORIGINAL_KINDS }?.path?.toFile()
}

private val ORIGINAL_KINDS = setOf(LeftoverKind.OLD, LeftoverKind.LEGACY_TEXT_PARKED)

/**
 * Puts back what an earlier, stopped rewrite of [file] left hidden beside it.
 *
 * Call this before the file is read or skipped as missing. A dry run only reports.
 */
@InternalKiteCoreApi
public fun recoverStoppedRewrite(
    root: File,
    file: File,
    dryRun: Boolean,
    logger: KiteLog,
    lockDirectoryPath: String = DEFAULT_LOCK_DIRECTORY,
) {
    val safeRoot = requireContainedPath(root, root, mustExist = true, requireRegularFile = false)
    val safe = requireContainedPath(safeRoot, file, mustExist = false).toPath()
    if (FileSwap.leftovers(listOf(safe)).isEmpty()) return
    if (dryRun) {
        parkedRewriteOriginal(safe.toFile())?.let { parked ->
            logger.lifecycle(
                "[kiteConfig][dry-run] would put ${shownPath(safe)} back from ${shownPath(parked.toPath())}. " +
                    "An earlier run was stopped while it replaced the file.",
            )
        }
        return
    }
    withRewriteLock(safeRoot, lockDirectoryPath) { settleLeftovers(safe, logger) }
}

/** Restores a missing [target] from its hidden original, then clears what a stopped run left. */
private fun settleLeftovers(target: Path, logger: KiteLog) {
    val found = FileSwap.leftovers(listOf(target))
    if (found.isEmpty()) return
    var restored: Path? = null
    if (!FileSwap.exists(target)) {
        val originals = found.filter { it.kind in ORIGINAL_KINDS }
        check(originals.size <= 1) {
            "$target is missing after an earlier run was stopped, and more than one copy of it exists: " +
                "${originals.joinToString { it.path.toString() }}. Rename the right one to ${target.fileName}."
        }
        originals.singleOrNull()?.let { original ->
            check(FileSwap.createOnly(original.path, target)) { "$target appeared while it was being put back" }
            restored = original.path
            logger.lifecycle(
                "[kiteConfig] An earlier run was stopped while it replaced ${shownPath(target)}. " +
                    "The original was put back from ${original.path.fileName}.",
            )
        }
    }
    found.filter { it.path != restored }.forEach { leftover ->
        val superseded = when (leftover.kind) {
            LeftoverKind.NEW -> true
            // A complete run deletes this name too, as soon as the target holds the new content.
            LeftoverKind.OLD -> FileSwap.exists(target)
            else -> FileSwap.exists(target) && sameContent(leftover.path, target)
        }
        if (superseded) {
            FileSwap.discard(leftover.path)
        } else {
            logger.lifecycle(
                "[kiteConfig] ${shownPath(leftover.path)} is a copy of ${target.fileName} that an earlier run left. " +
                    "It differs from the current file, so it was not deleted. Delete it when you do not need it.",
            )
        }
    }
}

private fun sameContent(first: Path, second: Path): Boolean = runCatching {
    FileSwap.holds(first, readRegularFileBoundedStable(second, MAX_REWRITE_TEXT_BYTES, "rewrite target"))
}.getOrDefault(false)

private fun shownPath(path: Path): String = diagnosticSafeText(path.toString(), MAX_DIFF_PATH_CHARS)

/**
 * Apply a batch under one process lock.
 *
 * Every new file is staged before the first change, and every target is checked again right before
 * its move. Each move is one atomic rename, so a target always holds the old or the new content.
 * If a later move fails, the files already written get their original back, but only while they
 * still hold what this batch wrote: a newer edit is never overwritten. File systems have no
 * content-aware compare-and-swap, so a program that keeps an already open file handle remains
 * outside this transaction.
 *
 * A build cancel does not cut the batch in half. It takes effect when the batch is done.
 */
@InternalKiteCoreApi
public fun applyTextRewritePlan(
    root: File,
    changes: List<PlannedTextChange>,
    backup: Boolean,
    dryRun: Boolean,
    logger: KiteLog,
    lockDirectoryPath: String = DEFAULT_LOCK_DIRECTORY,
    beforeMutation: (index: Int, target: Path) -> Unit = { _, _ -> },
): RewriteApplyResult {
    if (changes.isEmpty()) return RewriteApplyResult(0, 0, dryRun)
    val safeRoot = requireContainedPath(root, root, mustExist = true, requireRegularFile = false)
    val normalized = changes.map { change ->
        val safe = requireContainedPath(safeRoot, change.file, mustExist = change.originalBytes != null)
        change.copy(file = safe)
    }
    require(normalized.map { it.file.toPath() }.distinct().size == normalized.size) { "rewrite plan contains duplicate target paths" }

    if (dryRun) {
        normalized.forEach { change ->
            logger.lifecycle(renderUnifiedDiff(change.file, change.originalText.orEmpty(), change.newText))
        }
        return RewriteApplyResult(normalized.size, 0, true)
    }

    withRewriteLock(safeRoot, lockDirectoryPath) {
        normalized.forEach { change ->
            check(isUnchanged(change)) {
                "${change.file.path} changed after the rewrite plan was computed; no changes were applied"
            }
        }
        normalized.forEach { settleLeftovers(it.file.toPath(), logger) }
        commitTextChanges(safeRoot, normalized, backup, beforeMutation)
    }
    return RewriteApplyResult(normalized.size, normalized.size, false)
}

private fun commitTextChanges(
    safeRoot: File,
    changes: List<PlannedTextChange>,
    backup: Boolean,
    beforeMutation: (index: Int, target: Path) -> Unit,
) {
    class Staged(val change: PlannedTextChange, val target: Path, val bytes: ByteArray, val path: Path)

    val staged = mutableListOf<Staged>()
    val attempted = mutableListOf<Staged>()
    val originals = mutableMapOf<Path, Path>()
    try {
        changes.forEach { change ->
            val target = change.file.toPath()
            val bytes = change.newText.toByteArray(StandardCharsets.UTF_8)
            staged += Staged(change, target, bytes, FileSwap.stage(target, bytes))
        }
        if (backup) {
            changes.forEach { change ->
                change.originalBytes?.let { original -> backupOnce(safeRoot, change.file, original) }
            }
        }
        staged.forEachIndexed { index, item ->
            beforeMutation(index, item.target)
            requireContainedPath(
                safeRoot,
                item.change.file,
                mustExist = item.change.originalBytes != null,
                requireRegularFile = true,
            )
            attempted += item
            FileSwap.swap(item.target, item.path, item.bytes, item.change.originalBytes)
                ?.let { originals[item.target] = it }
        }
    } catch (failure: Exception) {
        attempted.asReversed().forEach { item ->
            val kept = originals.remove(item.target)
            val problem = runCatching {
                if (FileSwap.putBack(item.target, item.bytes, item.change.originalBytes, kept)) {
                    kept?.let(FileSwap::discard)
                    null
                } else {
                    "${item.target} holds a newer change, so the rollback left it as it is."
                }
            }.getOrElse { "${item.target} could not be put back: ${it.message}" }
            if (problem != null) {
                val copy = kept?.takeIf(FileSwap::exists)
                    ?.let { " The original is at ${FileSwap.keep(it, item.target)}." }.orEmpty()
                failure.addSuppressed(IllegalStateException(problem + copy))
            }
        }
        throw failure
    } finally {
        staged.forEach { FileSwap.discard(it.path) }
        originals.values.forEach(FileSwap::discard)
    }
}

/**
 * Runs [block] under the rewrite lock of [safeRoot].
 *
 * The lock file lives in the host's ignored metadata ([lockDirectoryPath]) rather than beside user
 * source. It is never deleted, because a process that waits on a deleted lock file would not
 * exclude the next one.
 */
private fun <T> withRewriteLock(safeRoot: File, lockDirectoryPath: String, block: () -> T): T {
    val lockDirectory = safeRoot.toPath().resolve(lockDirectoryPath)
    requireContainedPath(safeRoot, lockDirectory.toFile(), mustExist = false, requireRegularFile = false)
    Files.createDirectories(lockDirectory)
    requireContainedPath(safeRoot, lockDirectory.toFile(), mustExist = true, requireRegularFile = false)
    val lockPath = lockDirectory.resolve("rewrite.lock")
    require(!Files.isSymbolicLink(lockPath)) { "rewrite lock may not be a symlink: $lockPath" }
    // Threads of one Gradle daemon queue on a JVM lock first, see JvmFileLocks.
    return JvmFileLocks.withLock(lockPath) {
        // NOFOLLOW_LINKS on the open itself closes the window between the check above and the open.
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { block() }
        }
    }
}

private fun isUnchanged(change: PlannedTextChange): Boolean =
    FileSwap.holds(change.file.toPath(), change.originalBytes)

/** Keeps the first version of [file] that this plugin ever replaced. */
private fun backupOnce(safeRoot: File, file: File, originalBytes: ByteArray) {
    val backup = textBackupFile(safeRoot, file)
    requireContainedPath(safeRoot, backup, mustExist = false)
    val path = backup.toPath()
    if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "backup path is not a regular file: $backup" }
        return
    }
    FileSwap.discardStaged(path)
    val staged = FileSwap.stage(path, originalBytes, modeOf = file.toPath())
    try {
        // False means that another run made the copy first. The first one counts.
        FileSwap.createOnly(staged, path)
    } finally {
        FileSwap.discard(staged)
    }
}

/**
 * The preview of one change: every changed line, with a little context around each group.
 *
 * Very large changes are cut at a fixed size. The names set in the cut lines are still listed.
 */
internal fun renderUnifiedDiff(file: File, old: String, new: String): String {
    val oldLines = old.split('\n')
    val newLines = new.split('\n')
    val lines = diffLines(oldLines, newLines)
    val safePath = diagnosticSafeText(file.path, MAX_DIFF_PATH_CHARS)
    val spent = mutableMapOf('-' to 0, '+' to 0, ' ' to 0)
    val omitted = mutableMapOf('-' to mutableListOf<String>(), '+' to mutableListOf<String>())
    return buildString {
        appendLine("--- $safePath")
        appendLine("+++ $safePath (kiteConfig plan)")
        diffHunks(lines).forEach { hunk ->
            val shown = hunk.mapNotNull { line ->
                val text = diagnosticSafeText(line.text, MAX_DIFF_LINE_CHARS)
                val total = spent.getValue(line.marker) + text.length + 1
                if (total <= MAX_DIFF_CHARS_PER_SIDE) {
                    spent[line.marker] = total
                    line.marker + text
                } else {
                    omitted[line.marker]?.add(line.text)
                    null
                }
            }
            if (shown.none { it[0] != ' ' }) return@forEach
            appendLine(
                "@@ -${hunk.first().oldNumber},${hunk.count { it.marker != '+' }} " +
                    "+${hunk.first().newNumber},${hunk.count { it.marker != '-' }} @@",
            )
            shown.forEach(::appendLine)
        }
        val removed = omitted.getValue('-')
        val added = omitted.getValue('+')
        if (removed.isNotEmpty()) appendLine("-… ${removed.size} removed line(s) omitted …")
        if (added.isNotEmpty()) appendLine("+… ${added.size} added line(s) omitted …")
        val names = (removed + added).asSequence().mapNotNull(::settingName).distinct().take(MAX_DIFF_LISTED_NAMES).toList()
        if (names.isNotEmpty()) appendLine("The omitted lines set: ${names.joinToString()}")
    }.trimEnd()
}

private val SETTING_NAME = Regex("""^\s*(?:"?([A-Za-z_][\w.\-\[\]*]{0,99})"?\s*=|<key>([^<]{1,100})</key>)""")

private fun settingName(line: String): String? =
    SETTING_NAME.find(line)?.let { diagnosticSafeText(it.groupValues[1].ifEmpty { it.groupValues[2] }) }

/** One line of a diff. The numbers are the 1-based positions the line has, or would have, on each side. */
private class DiffLine(val marker: Char, val text: String, val oldNumber: Int, val newNumber: Int)

private fun diffLines(old: List<String>, new: List<String>): List<DiffLine> {
    val (oldKept, newKept) = keptLines(old, new)
    return buildList {
        var i = 0
        var j = 0
        while (i < old.size || j < new.size) {
            when {
                i < old.size && !oldKept[i] -> add(DiffLine('-', old[i], ++i, j + 1))
                j < new.size && !newKept[j] -> add(DiffLine('+', new[j], i + 1, ++j))
                else -> add(DiffLine(' ', old[i], ++i, ++j))
            }
        }
    }
}

/** Groups of changed lines with their context. Groups that touch become one. */
private fun diffHunks(lines: List<DiffLine>): List<List<DiffLine>> {
    val hunks = mutableListOf<List<DiffLine>>()
    var start = -1
    var end = -1
    lines.forEachIndexed { index, line ->
        if (line.marker == ' ') return@forEachIndexed
        if (start >= 0 && index - MAX_DIFF_CONTEXT_LINES > end) {
            hunks += lines.subList(start, end)
            start = -1
        }
        if (start < 0) start = (index - MAX_DIFF_CONTEXT_LINES).coerceAtLeast(0)
        end = (index + 1 + MAX_DIFF_CONTEXT_LINES).coerceAtMost(lines.size)
    }
    if (start >= 0) hunks += lines.subList(start, end)
    return hunks
}

/**
 * Marks the lines that both sides share, in order.
 *
 * Uses the shortest edit script. When the sides differ too much for that, lines are compared by
 * position, which is exact for a rewriter that only replaces values inside lines.
 */
private fun keptLines(old: List<String>, new: List<String>): Pair<BooleanArray, BooleanArray> {
    val oldKept = BooleanArray(old.size)
    val newKept = BooleanArray(new.size)
    var prefix = 0
    while (prefix < old.size && prefix < new.size && old[prefix] == new[prefix]) {
        oldKept[prefix] = true
        newKept[prefix] = true
        prefix++
    }
    var suffix = 0
    while (suffix < old.size - prefix && suffix < new.size - prefix &&
        old[old.lastIndex - suffix] == new[new.lastIndex - suffix]
    ) {
        oldKept[old.lastIndex - suffix] = true
        newKept[new.lastIndex - suffix] = true
        suffix++
    }
    val a = old.subList(prefix, old.size - suffix)
    val b = new.subList(prefix, new.size - suffix)
    if (!markShortestEdit(a, b) { i, j -> oldKept[prefix + i] = true; newKept[prefix + j] = true } && a.size == b.size) {
        a.indices.filter { a[it] == b[it] }.forEach { oldKept[prefix + it] = true; newKept[prefix + it] = true }
    }
    return oldKept to newKept
}

/** Myers' greedy algorithm. Calls [keep] for each shared line pair, or returns false above the edit limit. */
private fun markShortestEdit(a: List<String>, b: List<String>, keep: (Int, Int) -> Unit): Boolean {
    val limit = minOf(a.size + b.size, MAX_EXACT_DIFF_EDITS)
    val zero = limit + 1
    val furthest = IntArray(2 * limit + 3)
    // History round d holds the diagonals -d-1..d+1 as they were before that round.
    val history = mutableListOf<IntArray>()
    fun goesDown(d: Int, k: Int, at: (Int) -> Int) = k == -d || (k != d && at(k - 1) < at(k + 1))

    for (d in 0..limit) {
        history += furthest.copyOfRange(zero - d - 1, zero + d + 2)
        for (k in -d..d step 2) {
            var x = if (goesDown(d, k) { furthest[zero + it] }) furthest[zero + k + 1] else furthest[zero + k - 1] + 1
            var y = x - k
            while (x < a.size && y < b.size && a[x] == b[y]) {
                x++
                y++
            }
            furthest[zero + k] = x
            if (x < a.size || y < b.size) continue

            // Reached the end. Walk back and mark every diagonal step.
            x = a.size
            y = b.size
            for (round in d downTo 0) {
                val before = { diagonal: Int -> history[round][diagonal + round + 1] }
                val diagonal = x - y
                val previous = if (goesDown(round, diagonal, before)) diagonal + 1 else diagonal - 1
                val startX = if (round == 0) 0 else before(previous)
                val startY = if (round == 0) 0 else startX - previous
                while (x > startX && y > startY) keep(--x, --y)
                x = startX
                y = startY
            }
            return true
        }
    }
    return false
}

/** Reads one regular-file snapshot with a hard streaming bound and stability check. */
private fun readRegularFileBoundedStable(path: Path, maximumBytes: Long, label: String): ByteArray =
    FileSwap.uninterrupted {
        val output = ByteArrayOutputStream(minOf(maximumBytes, DEFAULT_BUFFER_SIZE.toLong()).toInt())
        FileSwap.consumeStable(path, maximumBytes, label, { throw IllegalArgumentException(it) }, output::write)
        output.toByteArray()
    }

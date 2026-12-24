package io.github.yuroyami.kiteconfig.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * Provenance-aware file installation for generated sources and source-tree assets.
 *
 * A previous file is removed only when a manifest says this plugin owns it and its
 * current checksum still matches that manifest. All traversal is no-follow and every
 * target is constrained to its declared root. This intentionally fails closed rather
 * than guessing that a familiar filename is generated.
 *
 * Every file changes with one atomic rename. A journal beside the manifest names the
 * old and the new checksums while a batch is under way, so the next run accepts the
 * files of a run that was killed.
 */
@InternalKiteCoreApi
public object OwnedOutputSafety {
    internal const val OWNERSHIP_MANIFEST_NAME = ".kiteconfig-owned-files-v1"
    private const val OWNERSHIP_HEADER = "kiteconfig-owned-files-v1"
    private const val JOURNAL_HEADER = "kiteconfig-owned-files-journal-v1"
    private const val JOURNAL_SUFFIX = ".journal"
    private const val NO_FILE = "-"
    private const val REMOVAL_HEADER = "kiteconfig-removal-provenance-v1"
    private const val MAX_MANIFEST_BYTES = 1024L * 1024L
    private const val MAX_MIGRATION_FILE_BYTES = 64L * 1024L * 1024L
    private const val MAX_TRANSACTION_SNAPSHOT_BYTES = 256L * 1024L * 1024L
    private const val MAX_OWNED_OUTPUT_ENTRIES = 10_000
    private const val MAX_OWNED_OUTPUT_DEPTH = 64

    /** Text that git may check out with CRLF line ends. */
    private val TEXT_OUTPUT_EXTENSIONS = setOf("xml", "json")

    /** Files that a file manager drops into every folder it shows. */
    private val FILE_MANAGER_FILES = setOf(".DS_Store", "Thumbs.db", "desktop.ini")

    private data class OwnedEntry(val relativePath: String, val sha256: String)
    private data class OwnershipSnapshot(
        val entries: List<OwnedEntry>,
        val bytes: ByteArray?,
        val inputFingerprint: String?,
    )
    /** What to install, with every path already normalized. */
    private class InstallRequest(
        val root: Path,
        val manifest: Path,
        val owner: String,
        val files: Map<String, ByteArray>,
        val inputFingerprint: String? = null,
        val exclusiveRoot: Boolean = false,
        /** Without a receipt, existing files at the wanted paths are taken over instead of refused. */
        val takeOver: Boolean = false,
        /** The user's files to remove once the new files are in place. */
        val retire: Map<Path, ByteArray> = emptyMap(),
        /** Where files that are taken over are copied first. Null when no copies are wanted. */
        val recovery: Path? = null,
    ) {
        val lock: Path get() = manifest.resolveSibling("${manifest.fileName}.lock")
        val journal: Path get() = manifest.resolveSibling("${manifest.fileName}$JOURNAL_SUFFIX")
        fun relative(path: Path): String = root.relativize(path).joinToString("/") { it.toString() }
    }

    /** The checked difference between the disk and an [InstallRequest]. */
    private class InstallPlan(
        val writes: Map<Path, ByteArray>,
        val deletes: Set<Path>,
        val adopted: Set<Path>,
        val retired: Set<Path>,
        /** What each path of this plan held when it was checked. */
        val current: Map<Path, ByteArray?>,
        val receiptBytes: ByteArray?,
        /** The receipt to write, or null when the one on disk is right. */
        val newReceipt: ByteArray?,
        val journalText: String,
        val journalBytes: ByteArray?,
        val leftovers: List<Path>,
    ) {
        val userFiles: Set<Path> = adopted + retired
        val changesFiles: Boolean get() = writes.isNotEmpty() || deletes.isNotEmpty() || retired.isNotEmpty()
    }

    /** Read-only verification used by diagnostics; never repairs or claims files. */
    public fun inspectInstalledFiles(
        installationRoot: File,
        manifestFile: File,
        projectRoot: File,
        owner: String,
        expectedRelativePaths: Collection<String>,
        expectedInputFingerprint: String? = null,
    ): List<String> = runCatching {
        requireProjectContainedPath(installationRoot, projectRoot, "owned output root")
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        requireSafePath(installationRoot, "owned output root")
        val root = installationRoot.toPath().absoluteNormalized()
        val manifest = manifestFile.toPath().absoluteNormalized()
        val snapshot = readOwnershipManifest(manifest, owner)
        if (snapshot.bytes == null) {
            return@runCatching listOf("ownership manifest is missing: $manifest")
        }
        val expected = expectedRelativePaths.map(::validateRelativePath).toSet()
        val actual = snapshot.entries.mapTo(linkedSetOf(), OwnedEntry::relativePath)
        buildList {
            if (expectedInputFingerprint != null && snapshot.inputFingerprint != expectedInputFingerprint) {
                add(
                    if (snapshot.inputFingerprint == null) {
                        "ownership manifest has no input/renderer fingerprint; rerun the installer"
                    } else {
                        "installed outputs were produced from different logo inputs or renderer policy"
                    },
                )
            }
            (expected - actual).sorted().forEach { add("expected owned output is absent from the manifest: $it") }
            (actual - expected).sorted().forEach { add("manifest contains stale or unexpected owned output: $it") }
            snapshot.entries.forEach { entry ->
                val target = root.resolve(entry.relativePath).normalize()
                requireContained(root, target, "owned output inspection")
                if (!Files.exists(target, NOFOLLOW_LINKS)) {
                    add("manifest-owned output is missing: ${entry.relativePath}")
                } else {
                    val attrs = safeAttributes(target, "manifest-owned output")
                    when {
                        !attrs.isRegularFile -> add("manifest-owned output is not a regular file: ${entry.relativePath}")
                        attrs.size() > MAX_MIGRATION_FILE_BYTES -> add("manifest-owned output is too large: ${entry.relativePath}")
                        !hasChecksum(
                            entry.relativePath,
                            readRegularFileBounded(target, MAX_MIGRATION_FILE_BYTES, "manifest-owned output"),
                            setOf(entry.sha256),
                        ) -> add("manifest-owned output checksum differs: ${entry.relativePath}")
                    }
                }
            }
        }
    }.getOrElse { failure ->
        listOf(failure.message ?: "ownership inspection failed: ${failure::class.simpleName}")
    }

    /**
     * True when the receipt records [inputFingerprint] and every expected file is in place and unchanged.
     *
     * An installer can then stop before it renders anything. A stopped earlier run gives false.
     */
    public fun isInstalled(
        installationRoot: File,
        manifestFile: File,
        projectRoot: File,
        owner: String,
        expectedRelativePaths: Collection<String>,
        inputFingerprint: String,
    ): Boolean {
        if (File(manifestFile.path + JOURNAL_SUFFIX).exists()) return false
        val problems = inspectInstalledFiles(
            installationRoot,
            manifestFile,
            projectRoot,
            owner,
            expectedRelativePaths,
            inputFingerprint,
        )
        if (problems.isNotEmpty()) return false
        val root = installationRoot.toPath().absoluteNormalized()
        return FileSwap.leftovers(expectedRelativePaths.map { root.resolve(it).normalize() })
            .none { it.kind == LeftoverKind.NEW || it.kind == LeftoverKind.OLD }
    }

    /**
     * Replaces an exclusive generated tree below [allowedRoot] as one batch. Unknown
     * content is never deleted: its presence aborts generation with recovery advice.
     */
    public fun replaceGeneratedTree(
        outputRoot: File,
        allowedRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        beforeMutation: (index: Int, target: Path) -> Unit = { _, _ -> },
    ) {
        val lexicalRoot = outputRoot.toPath().toAbsolutePath().normalize()
        val lexicalBoundary = allowedRoot.toPath().toAbsolutePath().normalize()
        requireLexicallyContainedNoSymlink(
            lexicalBoundary,
            lexicalRoot,
            "generated output root",
        )
        val root = lexicalRoot.absoluteNormalized()
        val boundary = lexicalBoundary.absoluteNormalized()
        if (root == boundary || !root.startsWith(boundary)) {
            throw KiteConfigException(
                "[kiteConfig] Refusing generated output outside the plugin-owned directory: " +
                    "$root (required descendant of $boundary).",
            )
        }
        val request = InstallRequest(
            root = root,
            manifest = root.resolve(OWNERSHIP_MANIFEST_NAME),
            owner = owner,
            files = files,
            exclusiveRoot = true,
        )
        withExclusiveLock(request.lock) { commit(request, plan(request), beforeMutation = beforeMutation) }
    }

    /**
     * Replaces only manifest-owned files in a larger user-owned tree. Unrelated files
     * are ignored; an unowned file at a requested output path is never overwritten.
     */
    public fun replaceInstalledFiles(
        installationRoot: File,
        manifestFile: File,
        projectRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        inputFingerprint: String? = null,
        /**
         * Called before each write, with its position in the batch.
         *
         * Production passes nothing. Tests throw from it to prove that a failure
         * partway through a batch leaves the tree as it was, which is the one
         * property that cannot be checked by reading the code.
         */
        beforeMutation: (index: Int, target: Path) -> Unit = { _, _ -> },
    ) {
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        val request = InstallRequest(
            root = installationRoot.toPath().absoluteNormalized(),
            manifest = manifestFile.toPath().absoluteNormalized(),
            owner = owner,
            files = files,
            inputFingerprint = inputFingerprint,
        )
        withExclusiveLock(request.lock) { commit(request, plan(request), beforeMutation = beforeMutation) }
    }

    /**
     * Removes everything an owner installed, and its receipt.
     *
     * This is how a feature that was turned off gets taken back out. Only files
     * the receipt still vouches for are removed: one that was edited by hand
     * since it was written is left where it is and reported, exactly as it would
     * be during a replacement.
     *
     * Returns the paths that were removed, relative to [installationRoot].
     */
    public fun removeInstalledFiles(
        installationRoot: File,
        manifestFile: File,
        projectRoot: File,
        owner: String,
    ): List<String> {
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        val manifest = manifestFile.toPath().absoluteNormalized()
        if (!Files.exists(manifest, NOFOLLOW_LINKS)) return emptyList()
        // The same checks as an install: the folder sits inside the project, with no symlink on the way.
        requireInstallerInsideProject(installationRoot, projectRoot, "installation root")
        requireSafePath(installationRoot, "installation root")
        val root = installationRoot.toPath().absoluteNormalized()
        return withInstallationLock(manifestFile, projectRoot) {
            val snapshot = readOwnershipManifest(manifest, owner)
            val journalFile = manifest.resolveSibling("${manifest.fileName}$JOURNAL_SUFFIX")
            val journal = readJournal(journalFile, owner)
            val receipt = snapshot.entries.associate { it.relativePath to it.sha256 }
            // Check every entry before the first delete, so a modified file stops the removal
            // with nothing removed.
            val targets = (receipt.keys + journal.keys).mapNotNull { relative ->
                val target = root.resolve(relative).normalize()
                requireContained(root, target, "owned output")
                if (!Files.exists(target, NOFOLLOW_LINKS)) return@mapNotNull null
                val attrs = safeAttributes(target, "owned output")
                if (!attrs.isRegularFile) {
                    throw KiteConfigException("[kiteConfig] Owned output is no longer a regular file: $target")
                }
                val bytes = readRegularFileBounded(target, MAX_MIGRATION_FILE_BYTES, "owned output")
                if (!hasChecksum(relative, bytes, journal[relative].orEmpty() + setOfNotNull(receipt[relative]))) {
                    if (relative !in receipt) return@mapNotNull null
                    throw KiteConfigException(
                        "[kiteConfig] Refusing to remove modified generated output: $target. " +
                            "Move your changes, or delete the file yourself. Nothing was removed.",
                    )
                }
                Triple(relative, target, bytes)
            }
            targets.forEach { (_, target, bytes) ->
                asKiteFailure { FileSwap.discard(FileSwap.takeAway(target, bytes)) }
            }
            Files.deleteIfExists(manifest)
            FileSwap.discard(journalFile)
            targets.map { (relative, _, _) -> relative }
        }
    }

    /**
     * First-contact variant for an explicit source installer. Existing requested
     * outputs are copied to a checksummed recovery area before this plugin claims
     * them; later runs use the ownership manifest and reject manual modifications.
     */
    public fun replaceInstalledFilesWithBackup(
        installationRoot: File,
        manifestFile: File,
        backupRoot: File,
        projectRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        inputFingerprint: String? = null,
        additionalTakeoverFiles: Collection<File> = emptyList(),
        afterTakeoverBeforeInstall: (targets: List<Path>) -> Unit = { _ -> },
    ) {
        installWithTakeover(
            installationRoot,
            manifestFile,
            backupRoot,
            projectRoot,
            owner,
            files,
            inputFingerprint,
            additionalTakeoverFiles,
            afterTakeoverBeforeInstall,
        )
    }

    /**
     * Installs [files], and takes over the user's files at those paths when no receipt exists yet.
     *
     * [additionalTakeoverFiles] are removed once the new files are in place. With [backupRoot] set,
     * every file taken over is copied there first and verified. With null no copy is made. In both
     * cases a user's file stays at its path until the new file replaces it in one step.
     *
     * Returns what the call changed.
     */
    public fun installWithTakeover(
        installationRoot: File,
        manifestFile: File,
        backupRoot: File?,
        projectRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        inputFingerprint: String? = null,
        additionalTakeoverFiles: Collection<File> = emptyList(),
        afterBackup: (targets: List<Path>) -> Unit = { _ -> },
        beforeMutation: (index: Int, target: Path) -> Unit = { _, _ -> },
    ): OwnedInstallPlan {
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        return withInstallationLock(manifestFile, projectRoot) {
            val request = takeoverRequest(
                installationRoot, manifestFile, backupRoot, projectRoot, owner, files, inputFingerprint,
                additionalTakeoverFiles,
            )
            val plan = plan(request)
            commit(request, plan, afterBackup, beforeMutation)
            describe(request, plan)
        }
    }

    /**
     * What [installWithTakeover] would do with the same arguments, without touching the disk.
     *
     * It runs the same checks, so it throws the same refusal.
     */
    public fun planInstallWithTakeover(
        installationRoot: File,
        manifestFile: File,
        backupRoot: File?,
        projectRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        inputFingerprint: String? = null,
        additionalTakeoverFiles: Collection<File> = emptyList(),
    ): OwnedInstallPlan {
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        val request = takeoverRequest(
            installationRoot, manifestFile, backupRoot, projectRoot, owner, files, inputFingerprint,
            additionalTakeoverFiles,
        )
        return describe(request, plan(request))
    }

    private fun takeoverRequest(
        installationRoot: File,
        manifestFile: File,
        backupRoot: File?,
        projectRoot: File,
        owner: String,
        files: Map<String, ByteArray>,
        inputFingerprint: String?,
        additionalTakeoverFiles: Collection<File>,
    ): InstallRequest {
        requireProjectContainedPath(installationRoot, projectRoot, "owned output root")
        val root = installationRoot.toPath().absoluteNormalized()
        requireSafeExistingComponents(root)
        return InstallRequest(
            root = root,
            manifest = manifestFile.toPath().absoluteNormalized(),
            owner = owner,
            files = files,
            inputFingerprint = inputFingerprint,
            takeOver = true,
            retire = readRemovalCandidates(root, projectRoot, additionalTakeoverFiles),
            recovery = backupRoot?.let { recoveryDirectory(root, it, projectRoot) },
        )
    }

    private fun describe(request: InstallRequest, plan: InstallPlan): OwnedInstallPlan {
        fun names(paths: Collection<Path>) = paths.map(request::relative).sorted()
        val fresh = plan.writes.keys - plan.adopted
        return OwnedInstallPlan(
            added = names(fresh.filter { plan.current[it] == null }),
            replaced = names(fresh.filter { plan.current[it] != null }),
            removed = names(plan.deletes),
            takenOver = names(plan.adopted),
            retired = names(plan.retired),
        )
    }

    /** Coordinate a migration with every installer that owns [manifestFile]. */
    public fun <T> withInstallationLock(manifestFile: File, projectRoot: File, action: () -> T): T {
        requireProjectContainedPath(manifestFile, projectRoot, "ownership manifest")
        val manifest = manifestFile.toPath().absoluteNormalized()
        requireSafeExistingComponents(manifest)
        return withExclusiveLock(manifest.resolveSibling("${manifest.fileName}.lock"), action)
    }

    /**
     * Copies every migration target to [backupRoot], records checksums and paths, and
     * only then removes the originals. The returned files are the originals removed
     * (or that would be removed when [dryRun] is true).
     */
    public fun backupThenRemove(
        installationRoot: File,
        backupRoot: File,
        projectRoot: File,
        candidates: Collection<File>,
        dryRun: Boolean,
        beforeBackup: (index: Int, source: Path) -> Unit = { _, _ -> },
    ): List<File> {
        requireProjectContainedPath(installationRoot, projectRoot, "logo migration root")
        val root = installationRoot.toPath().absoluteNormalized()
        requireSafeExistingComponents(root)
        val backups = recoveryDirectory(root, backupRoot, projectRoot)
        val originals = readRemovalCandidates(root, projectRoot, candidates)
        if (originals.isNotEmpty() && !dryRun) {
            val copies = copyToRecovery(root, backups, originals, beforeBackup)
            deleteWithRollback(originals.keys.toList(), copies, originals.mapValues { (_, bytes) -> sha256(bytes) })
        }
        return originals.keys.map(Path::toFile)
    }

    /** Reads the existing files among [candidates], and refuses anything that is not a plain file below [root]. */
    private fun readRemovalCandidates(
        root: Path,
        projectRoot: File,
        candidates: Collection<File>,
    ): Map<Path, ByteArray> {
        var snapshotBytes = 0L
        val originals = linkedMapOf<Path, ByteArray>()
        candidates.map { requireProjectContainedPath(it, projectRoot, "logo migration target").second }.distinct().forEach { path ->
            requireContained(root, path, "logo migration target")
            if (!Files.exists(path, NOFOLLOW_LINKS)) return@forEach
            if (!safeAttributes(path, "logo migration target").isRegularFile) {
                throw KiteConfigException("[kiteConfig] Refusing to remove non-regular logo artifact: $path")
            }
            val bytes = readRegularFileBounded(path, MAX_MIGRATION_FILE_BYTES, "logo migration target")
            snapshotBytes += bytes.size
            requireTransactionSize(snapshotBytes)
            originals[path] = bytes
        }
        return originals
    }

    /** Checks the recovery directory of [root] and returns its normalized path. */
    private fun recoveryDirectory(root: Path, backupRoot: File, projectRoot: File): Path {
        requireProjectContainedPath(backupRoot, projectRoot, "installer recovery directory")
        val backups = backupRoot.toPath().absoluteNormalized()
        if (backups.startsWith(root) || root.startsWith(backups)) {
            throw KiteConfigException(
                "[kiteConfig] The recovery directory must be separate from the installed files: $backups",
            )
        }
        return backups
    }

    /**
     * Copies [files] below [backups], verifies each copy and records its origin.
     *
     * Returns the copy of each file. Nothing outside [backups] changes.
     */
    private fun copyToRecovery(
        root: Path,
        backups: Path,
        files: Map<Path, ByteArray>,
        beforeBackup: (index: Int, source: Path) -> Unit = { _, _ -> },
    ): Map<Path, Path> {
        requireSafeExistingComponents(backups)
        Files.createDirectories(backups)
        requireSafeExistingComponents(backups)
        return withExclusiveLock(backups.resolve(".migration.lock")) {
            val manifest = backups.resolve("removal-provenance.tsv")
            val (oldRecords, manifestBytes) = readRemovalManifest(manifest)
            val records = oldRecords.toSortedSet()
            val copies = linkedMapOf<Path, Path>()
            FileSwap.discardStaged(manifest)
            files.entries.forEachIndexed { index, (source, bytes) ->
                beforeBackup(index, source)
                val relative = root.relativize(source).portablePath()
                val hash = sha256(bytes)
                val copyRelative = "files/$hash/$relative"
                val copy = backups.resolve(copyRelative).normalize()
                requireContained(backups, copy, "recovery copy")
                if (!Files.exists(copy, NOFOLLOW_LINKS)) {
                    FileSwap.discardStaged(copy)
                    val staged = stageOwned(copy, bytes, modeOf = source)
                    try {
                        FileSwap.createOnly(staged, copy)
                    } finally {
                        FileSwap.discard(staged)
                    }
                }
                if (sha256Bounded(copy, MAX_MIGRATION_FILE_BYTES, "recovery copy") != hash) {
                    throw KiteConfigException("[kiteConfig] The recovery copy does not match its checksum: $copy")
                }
                copies[source] = copy
                records += listOf(hash, relative, copyRelative).joinToString("\t")
            }
            val text = buildString {
                appendLine(REMOVAL_HEADER)
                records.forEach(::appendLine)
            }.toByteArray(StandardCharsets.UTF_8)
            if (manifestBytes == null || !manifestBytes.contentEquals(text)) {
                val staged = stageOwned(manifest, text)
                try {
                    asKiteFailure { FileSwap.swap(manifest, staged, text, manifestBytes) }?.let(FileSwap::discard)
                } finally {
                    FileSwap.discard(staged)
                }
            }
            copies
        }
    }

    /**
     * Deletes a fully backed-up batch and restores every removed source if any later
     * verification/deletion fails. [beforeDelete] exists solely for deterministic
     * failure testing; production uses the no-op default.
     */
    internal fun deleteWithRollback(
        targets: List<Path>,
        backups: Map<Path, Path>,
        expectedHashes: Map<Path, String>,
        beforeDelete: (index: Int, source: Path) -> Unit = { _, _ -> },
    ) {
        // Verify every fallback before moving the first source out of place.
        val originals = linkedMapOf<Path, ByteArray>()
        targets.forEach { target ->
            val source = target.normalizedSelectedEntry("logo migration target")
            val backup = backups.getValue(target).normalizedSelectedEntry("logo migration backup")
            val bytes = readRegularFileBounded(backup, MAX_MIGRATION_FILE_BYTES, "verified migration backup")
            if (sha256(bytes) != expectedHashes.getValue(target)) {
                throw KiteConfigException("[kiteConfig] Verified migration backup changed: $backup")
            }
            require(originals.put(source, bytes) == null) { "Duplicate logo migration targets are not allowed." }
        }

        val parked = linkedMapOf<Path, Path>()
        try {
            originals.entries.forEachIndexed { index, (source, bytes) ->
                beforeDelete(index, source)
                requireSafeExistingComponents(source.parent)
                parked[source] = FileSwap.takeAway(source, bytes)
            }
            val recreated = parked.keys.filter { Files.exists(it, NOFOLLOW_LINKS) }
            if (recreated.isNotEmpty()) {
                throw KiteConfigException(
                    "[kiteConfig] Logo artifacts were recreated during migration and were preserved: " +
                        recreated.joinToString(),
                )
            }
        } catch (failure: Exception) {
            val restoreFailures = mutableListOf<Throwable>()
            val preserved = mutableListOf<Path>()
            parked.entries.reversed().forEach { (source, displaced) ->
                runCatching {
                    if (!FileSwap.putBack(source, null, originals.getValue(source), displaced)) preserved.add(source)
                    FileSwap.discard(displaced)
                }.exceptionOrNull()?.let(restoreFailures::add)
            }
            if (restoreFailures.isNotEmpty()) {
                throw KiteConfigException(
                    "[kiteConfig] Logo migration failed and automatic rollback was incomplete. " +
                        "Use the checksummed provenance backups to restore files manually.",
                    failure,
                ).also { combined -> restoreFailures.forEach(combined::addSuppressed) }
            }
            if (preserved.isNotEmpty()) {
                throw KiteConfigException(
                    "[kiteConfig] Logo migration failed; rollback preserved newer external changes at: " +
                        preserved.joinToString() +
                        ". Verified recovery copies remain available.",
                    failure,
                )
            }
            throw KiteConfigException(
                "[kiteConfig] Logo migration failed; all removed source artifacts were restored.",
                failure,
            )
        }
        parked.values.forEach(FileSwap::discard)
    }

    /** Rejects a configured input located inside a directory this task installs into. */
    public fun requireInputOutsideOutput(input: File, outputRoot: File, label: String) {
        val source = input.toPath().absoluteNormalized()
        val output = outputRoot.toPath().absoluteNormalized()
        requireSafeExistingComponents(source)
        requireSafeExistingComponents(output)
        if (source.startsWith(output)) {
            throw KiteConfigException(
                "[kiteConfig] $label must be outside the generated output directory $output; got $source.",
            )
        }
    }

    /** Requires an installer destination to be a strict, no-follow descendant of the project root. */
    public fun requireInstallerInsideProject(directory: File, projectRoot: File, label: String) {
        val (root, destination) = requireProjectContainedPath(directory, projectRoot, label)
        if (destination == root || !destination.startsWith(root)) {
            throw KiteConfigException(
                "[kiteConfig] Refusing $label outside the root project directory $root: $destination",
            )
        }
    }

    private fun requireProjectContainedPath(candidate: File, projectRoot: File, label: String): Pair<Path, Path> {
        val lexicalRoot = projectRoot.toPath().toAbsolutePath().normalize()
        val lexicalCandidate = candidate.toPath().toAbsolutePath().normalize()
        if (Files.isSymbolicLink(lexicalRoot) || Files.isSymbolicLink(lexicalCandidate)) {
            throw KiteConfigException("[kiteConfig] Refusing symlinked $label path: $lexicalCandidate")
        }
        if (lexicalCandidate.startsWith(lexicalRoot)) {
            var cursor = lexicalRoot
            lexicalRoot.relativize(lexicalCandidate).forEach { component ->
                cursor = cursor.resolve(component)
                if (Files.exists(cursor, NOFOLLOW_LINKS) && Files.isSymbolicLink(cursor)) {
                    throw KiteConfigException("[kiteConfig] Refusing $label through symlink: $cursor")
                }
            }
        }
        val root = projectRoot.toPath().absoluteNormalized()
        val resolved = candidate.toPath().absoluteNormalized()
        requireSafeExistingComponents(root)
        requireSafeExistingComponents(resolved)
        if (resolved != root && !resolved.startsWith(root)) {
            throw KiteConfigException("[kiteConfig] Refusing $label outside the root project directory $root: $resolved")
        }
        return root to resolved
    }

    /**
     * Throws when the path itself is a symlink, or when a component of its real path is
     * a junction or special file.
     *
     * The real path has its symlinks resolved, so a symlink higher up is not seen here.
     * [requireInstallerInsideProject] rejects those inside the project; run it first.
     */
    public fun requireSafePath(file: File, label: String) {
        try {
            val original = file.toPath().toAbsolutePath().normalize()
            // Platform aliases such as macOS /var may appear above the selected
            // path, but the selected entry itself must never be a symlink.
            if (Files.isSymbolicLink(original)) {
                throw KiteConfigException("path is a symbolic link: $original")
            }
            requireSafeExistingComponents(file.toPath().absoluteNormalized())
        } catch (e: KiteConfigException) {
            throw KiteConfigException("[kiteConfig] Unsafe $label path: ${e.message}", e)
        }
    }

    /** Read-only no-follow containment check shared by diagnostics and installers. */
    public fun projectPathExists(file: File, projectRoot: File, label: String): Boolean {
        requireProjectContainedPath(file, projectRoot, label)
        return Files.exists(file.toPath().toAbsolutePath().normalize(), NOFOLLOW_LINKS)
    }

    /** Reads one stable regular-file snapshot without ever exceeding [maximumBytes]. */
    public fun readProjectFileBounded(
        file: File,
        projectRoot: File,
        maximumBytes: Long,
        label: String,
    ): ByteArray {
        requireProjectContainedPath(file, projectRoot, label)
        return readRegularFileBounded(
            file.toPath().absoluteNormalized(),
            maximumBytes,
            label,
        )
    }

    /** Compares [request] with the disk. Reads only, and throws when a file is not ours to change. */
    private fun plan(request: InstallRequest): InstallPlan {
        requireValid(request)
        val root = request.root
        requireSafeExistingComponents(root)
        requireSafeExistingComponents(request.manifest.parent)
        val desired = request.files.entries.associate { (name, bytes) -> validateRelativePath(name) to bytes }
        if (desired.size != request.files.size) {
            throw KiteConfigException("[kiteConfig] Duplicate normalized generated output paths are not allowed.")
        }
        val desiredHashes = desired.mapValues { (_, bytes) -> sha256(bytes) }
        val receipt = readOwnershipManifest(request.manifest, request.owner)
        val receiptHashes = receipt.entries.associate { it.relativePath to it.sha256 }
        val journalBytes = readJournalBytes(request.journal)
        val journal = parseJournal(journalBytes, request.owner)
        val firstContact = request.takeOver && receipt.bytes == null

        val current = linkedMapOf<Path, ByteArray?>()
        val writes = linkedMapOf<Path, ByteArray>()
        val deletes = linkedSetOf<Path>()
        val adopted = linkedSetOf<Path>()
        var snapshotBytes = 0L
        (receiptHashes.keys + journal.keys + desired.keys).sorted().forEach { relative ->
            val target = root.resolve(relative).normalize()
            requireContained(root, target, "owned output")
            val bytes = readTarget(target)
            snapshotBytes += bytes?.size ?: 0
            requireTransactionSize(snapshotBytes)
            val wanted = desired[relative]
            // Ours: what the receipt says, what a stopped run left, or the wanted content itself.
            val ours = bytes != null && hasChecksum(
                relative,
                bytes,
                journal[relative].orEmpty() + setOfNotNull(receiptHashes[relative], desiredHashes[relative]),
            )
            if (bytes != null && !ours) {
                when {
                    firstContact && wanted != null -> adopted.add(target)
                    relative in receiptHashes -> throw modifiedOutput(request, target)
                    wanted != null -> throw KiteConfigException(
                        "[kiteConfig] Refusing to overwrite unowned file at generated path: $target. " +
                            "Move or back up that file, then retry.",
                    )
                    // A stopped run wrote here once, and somebody replaced the file since. It is not ours.
                    else -> return@forEach
                }
            }
            current[target] = bytes
            when {
                wanted == null -> if (bytes != null) deletes.add(target)
                bytes == null || !hasChecksum(relative, bytes, setOf(desiredHashes.getValue(relative))) ->
                    writes[target] = wanted
            }
        }
        val retired = request.retire.filterKeys { it !in current }
        current.putAll(retired)
        requireTransactionSize(snapshotBytes + retired.values.sumOf { it.size.toLong() })

        val known = receiptHashes.keys + journal.keys + desired.keys
        if (request.exclusiveRoot) requireOnlyKnownFiles(request, known)

        val receiptIsRight = receipt.bytes != null &&
            receipt.inputFingerprint == request.inputFingerprint && receiptHashes == desiredHashes
        val newReceipt = renderReceipt(request, desiredHashes)
        return InstallPlan(
            writes = writes,
            deletes = deletes,
            adopted = adopted,
            retired = retired.keys,
            current = current,
            receiptBytes = receipt.bytes,
            newReceipt = newReceipt.takeUnless { receiptIsRight },
            journalText = renderJournal(request, current, adopted + retired.keys, desiredHashes),
            journalBytes = journalBytes,
            leftovers = ownLeftovers(request, known, receiptHashes, journal, desiredHashes),
        )
    }

    private fun requireValid(request: InstallRequest) {
        if (!request.owner.matches(Regex("[a-z0-9._-]+"))) {
            throw KiteConfigException("[kiteConfig] Invalid ownership id: ${request.owner}")
        }
        require(request.inputFingerprint == null || request.inputFingerprint.matches(Regex("[0-9a-f]{64}"))) {
            "Invalid ownership input fingerprint."
        }
        val files = request.files
        if (files.isEmpty()) throw KiteConfigException("[kiteConfig] Refusing to install an empty owned output set.")
        if (files.size > MAX_OWNED_OUTPUT_ENTRIES) {
            throw KiteConfigException(
                "[kiteConfig] Refusing to install more than $MAX_OWNED_OUTPUT_ENTRIES owned output files.",
            )
        }
        files.entries.firstOrNull { (_, bytes) -> bytes.size.toLong() > MAX_MIGRATION_FILE_BYTES }?.let { (relative, _) ->
            throw KiteConfigException(
                "[kiteConfig] Refusing owned output larger than $MAX_MIGRATION_FILE_BYTES bytes: $relative",
            )
        }
        requireTransactionSize(files.values.sumOf { it.size.toLong() })
    }

    private fun requireTransactionSize(bytes: Long) {
        if (bytes > MAX_TRANSACTION_SNAPSHOT_BYTES) {
            throw KiteConfigException(
                "[kiteConfig] Refusing an output transaction with more than " +
                    "$MAX_TRANSACTION_SNAPSHOT_BYTES bytes.",
            )
        }
    }

    private fun readTarget(target: Path): ByteArray? {
        if (!Files.exists(target, NOFOLLOW_LINKS)) return null
        val attrs = safeAttributes(target, "owned output")
        if (!attrs.isRegularFile) {
            throw KiteConfigException("[kiteConfig] Owned output is no longer a regular file: $target")
        }
        return readRegularFileBounded(target, MAX_MIGRATION_FILE_BYTES, "owned output")
    }

    private fun modifiedOutput(request: InstallRequest, target: Path): KiteConfigException {
        val advice = if (request.exclusiveRoot) {
            "Delete this file, or delete ${request.root}: that folder holds only generated files."
        } else {
            "It does not match its checksum in the receipt ${request.manifest}. " +
                "To let KiteConfig write it again, delete this one file. To keep your version, copy it first."
        }
        val manyFiles = if (request.takeOver) {
            " If git changed many of these files, delete the receipt instead: the next run then treats the files as " +
                "yours, " + (if (request.recovery != null) "backs them up and " else "") + "replaces them."
        } else {
            ""
        }
        return KiteConfigException("[kiteConfig] Refusing to replace modified generated output: $target. $advice$manyFiles")
    }

    /** An unknown file in a generated folder could be compiled or packaged, so it stops the run. */
    private fun requireOnlyKnownFiles(request: InstallRequest, known: Set<String>) {
        if (!Files.exists(request.root, NOFOLLOW_LINKS)) return
        val bookkeeping = setOf(request.manifest, request.lock, request.journal)
        walkRegularFilesNoFollow(request.root).forEach { path ->
            val name = path.fileName.toString()
            if (path in bookkeeping || request.relative(path) in known) return@forEach
            if (name in FILE_MANAGER_FILES || name.startsWith("._")) return@forEach
            val target = FileSwap.parseLeftoverName(name)?.let { (original, _) -> path.resolveSibling(original) }
            if (target != null && (target in bookkeeping || request.relative(target) in known)) return@forEach
            throw KiteConfigException(
                "[kiteConfig] Refusing to clean generated directory containing unowned file: $path. " +
                    "Move it out or remove the generated directory deliberately.",
            )
        }
    }

    /** The hidden files of stopped runs that hold nothing but our own content. */
    private fun ownLeftovers(
        request: InstallRequest,
        known: Set<String>,
        vararg hashes: Map<String, Any>,
    ): List<Path> {
        val bookkeeping = setOf(request.manifest, request.journal)
        val targets = known.map { request.root.resolve(it).normalize() }
        return FileSwap.leftovers(targets + bookkeeping).filter { leftover ->
            when {
                leftover.kind == LeftoverKind.KEPT -> false
                leftover.kind == LeftoverKind.NEW || leftover.kind == LeftoverKind.OLD -> true
                leftover.target in bookkeeping -> true
                else -> {
                    val relative = request.relative(leftover.target)
                    val ours = hashes.flatMapTo(mutableSetOf()) { known ->
                        when (val entry = known[relative]) {
                            is String -> listOf(entry)
                            is Set<*> -> entry.filterIsInstance<String>()
                            else -> emptyList()
                        }
                    }
                    runCatching {
                        sha256Bounded(leftover.path, MAX_MIGRATION_FILE_BYTES, "leftover") in ours
                    }.getOrDefault(false)
                }
            }
        }.map(Leftover::path)
    }

    private fun renderReceipt(request: InstallRequest, hashes: Map<String, String>): ByteArray {
        val bytes = buildString {
            appendLine(OWNERSHIP_HEADER)
            appendLine("owner\t${request.owner}")
            request.inputFingerprint?.let { appendLine("input-fingerprint\t$it") }
            hashes.toSortedMap().forEach { (relative, hash) -> appendLine("$hash\t$relative") }
        }.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size.toLong() > MAX_MANIFEST_BYTES) {
            throw KiteConfigException(
                "[kiteConfig] Refusing an ownership manifest larger than $MAX_MANIFEST_BYTES bytes.",
            )
        }
        return bytes
    }

    /**
     * Commits a plan as one recoverable batch.
     *
     * All new content is staged before the first change. The journal is written next, then
     * the new files, then the removals, then the receipt. A failure puts every file back. A
     * killed process leaves the journal, so the next run knows both contents of each path.
     */
    private fun commit(
        request: InstallRequest,
        plan: InstallPlan,
        afterBackup: (targets: List<Path>) -> Unit = {},
        beforeMutation: (index: Int, target: Path) -> Unit,
    ) {
        val staged = linkedMapOf<Path, Path>()
        val attempted = linkedMapOf<Path, ByteArray?>()
        val originals = linkedMapOf<Path, Path>()
        val before = plan.current + (request.manifest to plan.receiptBytes)
        try {
            val userFiles = plan.userFiles.associateWith { checkNotNull(plan.current[it]) }
            if (userFiles.isNotEmpty()) {
                request.recovery?.let { copyToRecovery(request.root, it, userFiles) }
                afterBackup(userFiles.keys.toList())
            }
            val writes = plan.writes + listOfNotNull(plan.newReceipt?.let { request.manifest to it })
            writes.forEach { (target, bytes) -> staged[target] = stageOwned(target, bytes) }
            if (plan.changesFiles) FileSwap.overwriteOwn(request.journal, plan.journalText.toByteArray(StandardCharsets.UTF_8))

            var index = 0
            fun write(target: Path, bytes: ByteArray) {
                beforeMutation(index++, target)
                attempted[target] = bytes
                requireSafeExistingComponents(target.parent)
                FileSwap.swap(target, staged.getValue(target), bytes, before[target])?.let { originals[target] = it }
            }
            plan.writes.forEach { (target, bytes) -> write(target, bytes) }
            (plan.deletes + plan.retired).sorted().forEach { target ->
                beforeMutation(index++, target)
                requireSafeExistingComponents(target.parent)
                attempted[target] = null
                originals[target] = FileSwap.takeAway(target, checkNotNull(before[target]))
            }
            plan.newReceipt?.let { write(request.manifest, it) }
        } catch (failure: Exception) {
            staged.values.forEach(FileSwap::discard)
            throw rollBack(request, plan, before, attempted, originals, failure)
        } finally {
            staged.values.forEach(FileSwap::discard)
        }

        // The batch is complete. What is left is cleanup, and the next run repeats it if needed.
        // The journal goes last, because it is what tells the next run about the hidden files.
        val hidden = originals.values + plan.leftovers
        hidden.forEach(FileSwap::discard)
        if (hidden.none(FileSwap::exists)) FileSwap.discard(request.journal)
        (plan.deletes + plan.retired).forEach { runCatching { pruneEmptyParents(it.parent, request.root) } }
    }

    /** Puts back every attempted path, and returns the exception that says how that went. */
    private fun rollBack(
        request: InstallRequest,
        plan: InstallPlan,
        before: Map<Path, ByteArray?>,
        attempted: Map<Path, ByteArray?>,
        originals: Map<Path, Path>,
        failure: Exception,
    ): KiteConfigException {
        val rollbackFailures = mutableListOf<Throwable>()
        val preserved = linkedSetOf<Path>()
        attempted.entries.reversed().forEach { (path, written) ->
            val original = originals[path]
            runCatching {
                requireSafeExistingComponents(path.parent)
                if (FileSwap.putBack(path, written, before[path], original)) {
                    original?.let(FileSwap::discard)
                } else {
                    preserved.add(path)
                    // The user's own original stays reachable. Our earlier output does not need to.
                    if (path in plan.userFiles) {
                        original?.takeIf(FileSwap::exists)?.let {
                            failure.addSuppressed(
                                KiteConfigException("[kiteConfig] The original of $path is at ${FileSwap.keep(it, path)}."),
                            )
                        }
                    } else {
                        original?.let(FileSwap::discard)
                    }
                }
            }.exceptionOrNull()?.let { cause ->
                val copy = original?.takeIf { path in plan.userFiles && FileSwap.exists(it) }
                    ?.let { " Its original is at ${FileSwap.keep(it, path)}." }.orEmpty()
                rollbackFailures += KiteConfigException("[kiteConfig] Could not put $path back.$copy", cause)
            }
        }
        plan.userFiles.filter { it !in attempted }.filterTo(preserved) { path ->
            runCatching { !FileSwap.holds(path, before[path]) }.getOrDefault(true)
        }
        // With an incomplete rollback the journal of this run is still true, so it stays.
        if (rollbackFailures.isEmpty()) {
            runCatching {
                if (plan.journalBytes == null) {
                    FileSwap.discard(request.journal)
                } else if (!FileSwap.holds(request.journal, plan.journalBytes)) {
                    FileSwap.overwriteOwn(request.journal, plan.journalBytes)
                }
            }
        }
        plan.writes.keys.filter { before[it] == null }.forEach { path ->
            runCatching { pruneEmptyParents(path.parent, request.root) }
        }

        val copies = request.recovery?.takeIf { plan.userFiles.isNotEmpty() }
            ?.let { " Verified copies of the files that were there first are under $it." }.orEmpty()
        val preservedDetail = if (preserved.isEmpty()) {
            ""
        } else {
            " Rollback preserved newer external changes at: ${preserved.joinToString()}."
        }
        return when {
            rollbackFailures.isNotEmpty() -> KiteConfigException(
                "[kiteConfig] Owned-output installation failed and automatic rollback was incomplete." +
                    preservedDetail + copies,
                failure,
            ).also { combined -> rollbackFailures.forEach(combined::addSuppressed) }
            preserved.isNotEmpty() -> KiteConfigException(
                "[kiteConfig] Owned-output installation failed; rollback preserved newer external changes at: " +
                    "${preserved.joinToString()}.$copies",
                failure,
            )
            else -> KiteConfigException(
                "[kiteConfig] Owned-output installation failed; the previous output set was restored.",
                failure,
            )
        }
    }

    /** Stages beside [target], with the parent folder checked before and after it is created. */
    private fun stageOwned(target: Path, bytes: ByteArray, modeOf: Path = target): Path {
        requireSafeExistingComponents(target.parent)
        Files.createDirectories(target.parent)
        requireSafeExistingComponents(target.parent)
        return FileSwap.stage(target, bytes, modeOf)
    }

    /** Reports a conflict found by [FileSwap] like every other refusal of this class. */
    private inline fun <T> asKiteFailure(block: () -> T): T = try {
        block()
    } catch (conflict: IllegalStateException) {
        throw KiteConfigException("[kiteConfig] ${conflict.message}", conflict)
    }

    private fun readOwnershipManifest(manifest: Path, expectedOwner: String): OwnershipSnapshot {
        if (!Files.exists(manifest, NOFOLLOW_LINKS)) return OwnershipSnapshot(emptyList(), null, null)
        val bytes = readRegularFileBounded(manifest, MAX_MANIFEST_BYTES, "ownership manifest")
        val text = String(bytes, StandardCharsets.UTF_8)
        if (!text.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes)) {
            throw KiteConfigException("[kiteConfig] Ownership manifest is not valid UTF-8: $manifest")
        }
        val lines = text.lineSequence().toList()
        if (lines.any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") }) {
            throw KiteConfigException(
                "[kiteConfig] The ownership receipt has git conflict markers: $manifest. Take the receipt and " +
                    "the files it lists from the same side of the merge, or delete the receipt and run the " +
                    "installer again.",
            )
        }
        if (lines.size < 2 || lines.first() != OWNERSHIP_HEADER) {
            throw KiteConfigException("[kiteConfig] Unknown ownership manifest format: $manifest")
        }
        val ownerParts = lines[1].split('\t')
        if (ownerParts.size != 2 || ownerParts[0] != "owner" || ownerParts[1] != expectedOwner) {
            throw KiteConfigException("[kiteConfig] Ownership manifest belongs to another generator: $manifest")
        }
        val fingerprintParts = lines.getOrNull(2)?.split('\t')
        val inputFingerprint = if (fingerprintParts?.firstOrNull() == "input-fingerprint") {
            if (fingerprintParts.size != 2 || !fingerprintParts[1].matches(Regex("[0-9a-f]{64}"))) {
                throw KiteConfigException("[kiteConfig] Malformed ownership input fingerprint: $manifest")
            }
            fingerprintParts[1]
        } else {
            null
        }
        val entryStart = if (inputFingerprint == null) 2 else 3
        val seen = mutableSetOf<String>()
        val entries = lines.drop(entryStart).filter(String::isNotBlank).map { line ->
            val parts = line.split('\t')
            if (parts.size != 2 || !parts[0].matches(Regex("[0-9a-f]{64}"))) {
                throw KiteConfigException("[kiteConfig] Malformed ownership manifest entry: $manifest")
            }
            val relative = validateRelativePath(parts[1])
            if (!seen.add(relative)) {
                throw KiteConfigException("[kiteConfig] Duplicate ownership manifest entry for $relative")
            }
            OwnedEntry(relative, parts[0])
        }
        return OwnershipSnapshot(entries, bytes, inputFingerprint)
    }

    /**
     * The journal of a batch: for each path the checksum of our file before and after it.
     *
     * A file that belongs to the user is written as "no file of ours", so it is never claimed.
     */
    private fun renderJournal(
        request: InstallRequest,
        current: Map<Path, ByteArray?>,
        userFiles: Set<Path>,
        desiredHashes: Map<String, String>,
    ): String = buildString {
        appendLine(JOURNAL_HEADER)
        appendLine("owner\t${request.owner}")
        current.forEach { (path, bytes) ->
            val old = bytes?.takeIf { path !in userFiles }?.let(::sha256) ?: NO_FILE
            val relative = request.relative(path)
            appendLine("$old\t${desiredHashes[relative] ?: NO_FILE}\t$relative")
        }
    }

    private fun readJournalBytes(journal: Path): ByteArray? =
        if (Files.exists(journal, NOFOLLOW_LINKS)) {
            readRegularFileBounded(journal, 2 * MAX_MANIFEST_BYTES, "ownership journal")
        } else {
            null
        }

    private fun readJournal(journal: Path, owner: String): Map<String, Set<String>> =
        parseJournal(readJournalBytes(journal), owner)

    /** The checksums that count as ours for each path. A journal that does not parse vouches for nothing. */
    private fun parseJournal(bytes: ByteArray?, owner: String): Map<String, Set<String>> {
        val lines = bytes?.let { String(it, StandardCharsets.UTF_8).lines().filter(String::isNotBlank) } ?: return emptyMap()
        if (lines.getOrNull(0) != JOURNAL_HEADER || lines.getOrNull(1) != "owner\t$owner") return emptyMap()
        return runCatching {
            lines.drop(2).associate { line ->
                val (old, new, relative) = line.split('\t').also { require(it.size == 3) }
                val hashes = setOf(old, new) - NO_FILE
                require(hashes.all { it.matches(Regex("[0-9a-f]{64}")) })
                validateRelativePath(relative) to hashes
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * True when [bytes] has one of [hashes]. For XML and JSON a CRLF checkout of the same text counts too,
     * because git converts line ends and the checksum is taken from LF text.
     */
    private fun hasChecksum(relative: String, bytes: ByteArray, hashes: Set<String>): Boolean {
        if (hashes.isEmpty()) return false
        if (sha256(bytes) in hashes) return true
        if (relative.substringAfterLast('.', "").lowercase() !in TEXT_OUTPUT_EXTENSIONS) return false
        val text = String(bytes, StandardCharsets.ISO_8859_1)
        return "\r\n" in text && sha256(text.replace("\r\n", "\n").toByteArray(StandardCharsets.ISO_8859_1)) in hashes
    }

    private fun readRemovalManifest(manifest: Path): Pair<Set<String>, ByteArray?> {
        if (!Files.exists(manifest, NOFOLLOW_LINKS)) return emptySet<String>() to null
        val bytes = readRegularFileBounded(manifest, MAX_MANIFEST_BYTES, "removal provenance manifest")
        val text = String(bytes, StandardCharsets.UTF_8)
        if (!text.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes)) {
            throw KiteConfigException("[kiteConfig] Removal provenance manifest is not valid UTF-8: $manifest")
        }
        val lines = text.lineSequence().toList()
        if (lines.isEmpty() || lines.first() != REMOVAL_HEADER) {
            throw KiteConfigException("[kiteConfig] Unknown removal provenance format: $manifest")
        }
        val records = lines.drop(1).filter(String::isNotBlank).onEach { line ->
            val parts = line.split('\t')
            if (parts.size != 3 || !parts[0].matches(Regex("[0-9a-f]{64}"))) {
                throw KiteConfigException("[kiteConfig] Malformed removal provenance entry: $manifest")
            }
            validateRelativePath(parts[1])
            validateRelativePath(parts[2])
        }.toSet()
        return records to bytes
    }

    internal fun walkRegularFilesNoFollow(
        root: Path,
        maximumDepth: Int = MAX_OWNED_OUTPUT_DEPTH,
        maximumEntries: Int = MAX_OWNED_OUTPUT_ENTRIES,
    ): List<Path> {
        require(maximumDepth >= 0) { "maximumDepth must not be negative" }
        require(maximumDepth < Int.MAX_VALUE) { "maximumDepth is too large" }
        require(maximumEntries > 0) { "maximumEntries must be positive" }
        val files = mutableListOf<Path>()
        var entries = 0

        fun record(path: Path) {
            entries++
            if (entries > maximumEntries) {
                throw KiteConfigException(
                    "[kiteConfig] Refusing to traverse more than $maximumEntries generated output entries: $path",
                )
            }
        }

        Files.walkFileTree(
            root,
            emptySet<java.nio.file.FileVisitOption>(),
            maximumDepth + 1,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    record(dir)
                    if (root.relativize(dir).nameCount > maximumDepth) {
                        throw KiteConfigException(
                            "[kiteConfig] Refusing generated output deeper than $maximumDepth components: $dir",
                        )
                    }
                    if (attrs.isSymbolicLink || attrs.isOther) {
                        throw KiteConfigException("[kiteConfig] Refusing to traverse unsafe generated directory: $dir")
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    record(file)
                    if (attrs.isDirectory && root.relativize(file).nameCount > maximumDepth) {
                        throw KiteConfigException(
                            "[kiteConfig] Refusing generated output deeper than $maximumDepth components: $file",
                        )
                    }
                    if (!attrs.isRegularFile) {
                        throw KiteConfigException("[kiteConfig] Refusing special/symlink output entry: $file")
                    }
                    files.add(file)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                    record(file)
                    throw KiteConfigException("[kiteConfig] Could not inspect generated output entry: $file", exc)
                }
            },
        )
        return files
    }

    private fun validateRelativePath(value: String): String {
        if (value.isBlank() || '\\' in value || '\t' in value || '\n' in value || '\r' in value) {
            throw KiteConfigException("[kiteConfig] Invalid portable relative output path: $value")
        }
        val segments = value.split('/')
        if (segments.any { it.isBlank() || it == "." || it == ".." || ':' in it }) {
            throw KiteConfigException("[kiteConfig] Invalid portable relative output path: $value")
        }
        return segments.joinToString("/")
    }

    /**
     * Lexical containment/no-follow check performed before any real-path
     * normalization can hide a selected symlink behind its destination.
     */
    private fun requireLexicallyContainedNoSymlink(boundary: Path, candidate: Path, label: String) {
        val root = boundary.toAbsolutePath().normalize()
        val path = candidate.toAbsolutePath().normalize()
        if (path != root && !path.startsWith(root)) {
            throw KiteConfigException("[kiteConfig] Refusing $label outside $root: $path")
        }
        if (Files.isSymbolicLink(root)) {
            throw KiteConfigException("[kiteConfig] Refusing symlinked $label boundary: $root")
        }
        var cursor = root
        root.relativize(path).forEach { component ->
            cursor = cursor.resolve(component)
            if (Files.exists(cursor, NOFOLLOW_LINKS) && Files.isSymbolicLink(cursor)) {
                throw KiteConfigException("[kiteConfig] Refusing $label through symlink: $cursor")
            }
        }
    }

    private fun requireContained(root: Path, path: Path, label: String) {
        if (path == root || !path.startsWith(root)) {
            throw KiteConfigException("[kiteConfig] Refusing $label outside $root: $path")
        }
    }

    private fun requireSafeExistingComponents(path: Path) {
        var current = path.root ?: throw KiteConfigException("Path must be absolute: $path")
        path.forEach { component ->
            current = current.resolve(component)
            if (Files.exists(current, NOFOLLOW_LINKS)) {
                val attrs = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (attrs.isSymbolicLink || attrs.isOther) {
                    throw KiteConfigException("path contains a symlink, junction, or special entry: $current")
                }
            }
        }
    }

    private fun safeAttributes(path: Path, label: String): BasicFileAttributes {
        requireSafeExistingComponents(path)
        return try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                if (it.isSymbolicLink || it.isOther) {
                    throw KiteConfigException("[kiteConfig] Refusing unsafe $label: $path")
                }
            }
        } catch (e: KiteConfigException) {
            throw e
        } catch (e: Exception) {
            throw KiteConfigException("[kiteConfig] Could not inspect $label: $path", e)
        }
    }

    private fun pruneEmptyParents(start: Path?, stop: Path) {
        var current = start
        while (current != null && current != stop && current.startsWith(stop)) {
            if (!Files.exists(current, NOFOLLOW_LINKS)) {
                current = current.parent
                continue
            }
            val attrs = safeAttributes(current, "generated output directory")
            if (!attrs.isDirectory) return
            val empty = Files.newDirectoryStream(current).use { !it.iterator().hasNext() }
            if (!empty) return
            Files.delete(current)
            current = current.parent
        }
    }

    private inline fun <T> withExclusiveLock(lock: Path, crossinline block: () -> T): T {
        val parent = lock.parent ?: throw KiteConfigException("[kiteConfig] Lock has no parent: $lock")
        requireSafeExistingComponents(parent)
        Files.createDirectories(parent)
        requireSafeExistingComponents(parent)
        if (Files.exists(lock, NOFOLLOW_LINKS)) {
            val attrs = safeAttributes(lock, "ownership lock")
            if (!attrs.isRegularFile) throw KiteConfigException("[kiteConfig] Invalid ownership lock: $lock")
        }
        // NOFOLLOW_LINKS is passed to the open itself, not just the check above.
        // Checking and then opening leaves a window in which the lock path can be
        // swapped for a symlink, and a following open would then truncate whatever
        // it points at, outside the project. Opening no-follow closes that window.
        return JvmFileLocks.withLock(lock) {
            FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                channel.lock().use { block() }
            }
        }
    }

    /**
     * Normalize through an existing platform prefix (notably macOS `/var` ->
     * `/private/var`) while preserving any not-yet-created suffix. Containment is
     * subsequently checked against a boundary normalized the same way, so a
     * symlink that redirects an output outside that boundary still fails.
     */
    private fun Path.absoluteNormalized(): Path {
        val absolute = toAbsolutePath().normalize()
        val existing = generateSequence(absolute) { it.parent }
            .firstOrNull { Files.exists(it, NOFOLLOW_LINKS) }
            ?: return absolute
        val real = existing.toRealPath()
        return real.resolve(existing.relativize(absolute)).normalize()
    }

    /**
     * Normalize platform aliases through the selected entry's parent without
     * allowing the selected entry itself to be a symlink. Callers have already
     * established project containment for these transaction paths.
     */
    private fun Path.normalizedSelectedEntry(label: String): Path {
        val lexical = toAbsolutePath().normalize()
        if (Files.isSymbolicLink(lexical)) {
            throw KiteConfigException("[kiteConfig] Refusing symlinked $label: $lexical")
        }
        val parent = lexical.parent ?: throw KiteConfigException("[kiteConfig] $label has no parent: $lexical")
        val normalized = parent.absoluteNormalized().resolve(lexical.fileName).normalize()
        requireSafeExistingComponents(normalized)
        return normalized
    }

    private fun Path.portablePath(): String = joinToString("/") { it.toString() }
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun readRegularFileBounded(path: Path, maximumBytes: Long, label: String): ByteArray =
        FileSwap.uninterrupted {
            val output = ByteArrayOutputStream(minOf(maximumBytes, DEFAULT_BUFFER_SIZE.toLong()).toInt())
            consumeRegularFileBounded(path, maximumBytes, label, output::write)
            output.toByteArray()
        }

    private fun sha256Bounded(path: Path, maximumBytes: Long, label: String): String =
        FileSwap.uninterrupted {
            val digest = MessageDigest.getInstance("SHA-256")
            consumeRegularFileBounded(path, maximumBytes, label, digest::update)
            digest.digest().toHex()
        }

    private inline fun consumeRegularFileBounded(
        path: Path,
        maximumBytes: Long,
        label: String,
        consume: (ByteArray, Int, Int) -> Unit,
    ) {
        safeAttributes(path, label)
        FileSwap.consumeStable(path, maximumBytes, label, { throw KiteConfigException("[kiteConfig] $it") }, consume)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

/**
 * What an install changes, as paths relative to its folder. Empty lists mean that nothing is left to do.
 */
@InternalKiteCoreApi
public class OwnedInstallPlan(
    /** New files at free paths. */
    public val added: List<String>,
    /** Files of this plugin that get new content. */
    public val replaced: List<String>,
    /** Files of this plugin that are not wanted any more. */
    public val removed: List<String>,
    /** The user's files at wanted paths, which get replaced. */
    public val takenOver: List<String>,
    /** The user's files that are removed because they would collide. */
    public val retired: List<String>,
) {
    /** True when every file already has its wanted content. */
    public val isEmpty: Boolean
        get() = listOf(added, replaced, removed, takenOver, retired).all { it.isEmpty() }

    /** The files that get written. */
    public val written: List<String>
        get() = (added + replaced + takenOver).sorted()
}

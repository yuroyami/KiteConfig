package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class OwnedOutputSafetyTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun `source installer destination must stay beneath the project root`() {
        val project = directory.resolve("project").apply { mkdirs() }
        val outside = directory.resolve("outside/res")

        val error = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.requireInstallerInsideProject(outside, project, "Android logo output")
        }

        assertTrue(error.message.orEmpty().contains("outside the root project directory"), error.message)
    }

    @Test
    fun `package move removes only the checksummed prior generated file`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val old = "com/old/AppConfig.kt"
        val moved = "com/new/AppConfig.kt"

        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(old to "old".toByteArray()))
        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(moved to "new".toByteArray()))

        assertFalse(output.resolve(old).exists())
        assertTrue(output.resolve(moved).readText() == "new")
        assertTrue(output.resolve(OwnedOutputSafety.OWNERSHIP_MANIFEST_NAME).isFile)
    }

    @Test
    fun `modified owned output is preserved and generation fails closed`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("jsMain/kotlin")
        val relative = "generated/Worker.kt"
        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(relative to "generated".toByteArray()))
        output.resolve(relative).writeText("hand edit")

        val error = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(relative to "next".toByteArray()))
        }

        assertTrue(error.message.orEmpty().contains("modified generated output"), error.message)
        assertTrue(output.resolve(relative).readText() == "hand edit")
    }

    @Test
    fun `owned output replacement rolls back every file and manifest on commit failure`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val manifest = output.resolve(OwnedOutputSafety.OWNERSHIP_MANIFEST_NAME)
        OwnedOutputSafety.replaceGeneratedTree(
            output,
            allowed,
            "test",
            mapOf("old/One.kt" to "one".toByteArray(), "old/Two.kt" to "two".toByteArray()),
        )
        val oldManifest = manifest.readBytes()

        val failure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("new/One.kt" to "next-one".toByteArray(), "new/Two.kt" to "next-two".toByteArray()),
            ) { index, _ ->
                if (index == 1) throw java.io.IOException("injected second-write failure")
            }
        }

        assertTrue(failure.message.orEmpty().contains("previous output set was restored"), failure.message)
        assertTrue(output.resolve("old/One.kt").readText() == "one")
        assertTrue(output.resolve("old/Two.kt").readText() == "two")
        assertFalse(output.resolve("new/One.kt").exists())
        assertFalse(output.resolve("new/Two.kt").exists())
        assertArrayEquals(oldManifest, manifest.readBytes())
    }

    @Test
    fun `concurrent edit after transaction snapshot is preserved`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val relative = "generated/App.kt"
        val target = output.resolve(relative)
        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(relative to "old".toByteArray()))

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf(relative to "new".toByteArray()),
            ) { _, mutationTarget ->
                if (mutationTarget.toFile().canonicalFile == target.canonicalFile) {
                    mutationTarget.toFile().writeText("external edit")
                }
            }
        }

        assertTrue(target.readText() == "external edit")
    }

    @Test
    fun `concurrent same-content symlink is never followed or deleted`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val relative = "generated/App.kt"
        val original = "same owned bytes".toByteArray()
        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf(relative to original))
        val targetFile = output.resolve(relative)
        // Normalize only through the parent so the selected entry remains
        // no-follow, while still accounting for macOS /var -> /private/var.
        val target = targetFile.parentFile.canonicalFile.toPath().resolve(targetFile.name)

        val external = directory.resolve("external/App.kt").apply {
            parentFile.mkdirs()
            writeBytes(original)
        }.toPath().toAbsolutePath().normalize()
        val probe = directory.resolve("symlink-probe").toPath()
        try {
            Files.createSymbolicLink(probe, external)
            Files.delete(probe)
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }

        val failure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf(relative to "replacement".toByteArray()),
            ) { _, mutationTarget ->
                if (mutationTarget.toAbsolutePath().normalize() == target) {
                    Files.delete(target)
                    Files.createSymbolicLink(target, external)
                }
            }
        }

        assertTrue(failure.message.orEmpty().contains("preserved newer external changes"), failure.message)
        assertTrue(Files.isSymbolicLink(target), "the concurrent symlink entry must remain at the public path")
        assertTrue(Files.readSymbolicLink(target) == external)
        assertArrayEquals(original, Files.readAllBytes(external))
        assertFalse(
            Files.list(target.parent).use { entries ->
                entries.anyMatch { it.fileName.toString().endsWith(".tmp") }
            },
            "the parked symlink must have been restored instead of leaked",
        )
    }

    @Test
    fun `owned batch revalidates each target immediately before mutation`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val first = output.resolve("generated/A.kt")
        val second = output.resolve("generated/B.kt")
        OwnedOutputSafety.replaceGeneratedTree(
            output,
            allowed,
            "test",
            mapOf("generated/A.kt" to "old-a".toByteArray(), "generated/B.kt" to "old-b".toByteArray()),
        )

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("generated/A.kt" to "new-a".toByteArray(), "generated/B.kt" to "new-b".toByteArray()),
            ) { index, _ ->
                if (index == 1) second.writeText("external-b")
            }
        }

        assertTrue(first.readText() == "old-a")
        assertTrue(second.readText() == "external-b")
    }

    @Test
    fun `owned rollback preserves an external edit made after an earlier write`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val first = output.resolve("generated/A.kt")
        val second = output.resolve("generated/B.kt")
        OwnedOutputSafety.replaceGeneratedTree(
            output,
            allowed,
            "test",
            mapOf("generated/A.kt" to "old-a".toByteArray(), "generated/B.kt" to "old-b".toByteArray()),
        )

        val failure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("generated/A.kt" to "new-a".toByteArray(), "generated/B.kt" to "new-b".toByteArray()),
            ) { index, _ ->
                if (index == 1) {
                    first.writeText("external after write")
                    throw java.io.IOException("injected second-write failure")
                }
            }
        }

        assertTrue(failure.message.orEmpty().contains("preserved newer external changes"), failure.message)
        assertTrue(first.readText() == "external after write")
        assertTrue(second.readText() == "old-b")
    }

    @Test
    fun `unowned file created after transaction snapshot is not overwritten`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        OwnedOutputSafety.replaceGeneratedTree(output, allowed, "test", mapOf("old/App.kt" to "old".toByteArray()))
        val unowned = output.resolve("new/App.kt")

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("new/App.kt" to "generated".toByteArray()),
            ) { _, mutationTarget ->
                if (mutationTarget.toFile().canonicalFile == unowned.canonicalFile) {
                    mutationTarget.parent.toFile().mkdirs()
                    mutationTarget.toFile().writeText("mine")
                }
            }
        }

        assertTrue(unowned.readText() == "mine")
        assertTrue(output.resolve("old/App.kt").readText() == "old")
    }

    @Test
    fun `failed first-contact takeover restores from its verified backup`() {
        val resources = directory.resolve("android/src/main/res")
        val target = resources.resolve("mipmap-mdpi/ic_launcher.png")
        target.parentFile.mkdirs()
        val original = byteArrayOf(7, 6, 5, 4)
        target.writeBytes(original)

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceInstalledFilesWithBackup(
                installationRoot = resources,
                manifestFile = resources.resolve(".kiteconfig-icons"),
                backupRoot = directory.resolve("build/recovery"),
                projectRoot = directory,
                owner = "INVALID OWNER",
                files = mapOf("mipmap-mdpi/ic_launcher.png" to byteArrayOf(1, 2, 3)),
            )
        }

        assertArrayEquals(original, target.readBytes())
    }

    @Test
    fun `failed first-contact takeover preserves a source recreated after removal`() {
        val resources = directory.resolve("android/src/main/res")
        val target = resources.resolve("mipmap-mdpi/ic_launcher.png")
        target.parentFile.mkdirs()
        val original = byteArrayOf(7, 6, 5, 4)
        val external = byteArrayOf(9, 8, 7, 6)
        target.writeBytes(original)

        val failure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceInstalledFilesWithBackup(
                installationRoot = resources,
                manifestFile = resources.resolve(".kiteconfig-icons"),
                backupRoot = directory.resolve("build/recovery"),
                projectRoot = directory,
                owner = "test",
                files = mapOf("mipmap-mdpi/ic_launcher.png" to byteArrayOf(1, 2, 3)),
                afterTakeoverBeforeInstall = {
                    target.writeBytes(external)
                    throw java.io.IOException("injected install failure after external recreation")
                },
            )
        }

        assertTrue(failure.message.orEmpty().contains("preserved newer external changes"), failure.message)
        assertArrayEquals(external, target.readBytes())
        val recoveryCopy = directory.resolve("build/recovery").walkTopDown()
            .first { it.isFile && it.name == target.name }
        assertArrayEquals(original, recoveryCopy.readBytes())
    }

    private fun installTo(root: File, files: Map<String, ByteArray>, backups: Boolean = true) =
        OwnedOutputSafety.installWithTakeover(
            installationRoot = root.resolve("res"),
            manifestFile = root.resolve(".kiteconfig/owned-files-v1"),
            backupRoot = root.resolve(".kiteconfig/recovery").takeIf { backups },
            projectRoot = root,
            owner = "test",
            files = files,
        )

    /** Git for Windows checks text out with CRLF line ends by default. */
    @Test
    fun `a CRLF checkout of an XML or JSON output is not a manual edit`() {
        val files = mapOf("a.xml" to "<a>\n</a>\n".toByteArray(), "b.json" to "{\n}\n".toByteArray(), "c.png" to "x\ny".toByteArray())
        installTo(directory, files)
        val receipt = directory.resolve(".kiteconfig/owned-files-v1")
        directory.resolve("res/a.xml").writeText("<a>\r\n</a>\r\n")
        directory.resolve("res/b.json").writeText("{\r\n}\r\n")

        assertEquals(
            emptyList<String>(),
            OwnedOutputSafety.inspectInstalledFiles(directory.resolve("res"), receipt, directory, "test", files.keys),
        )
        assertTrue(installTo(directory, files).isEmpty, "the checkout was rewritten")
        installTo(directory, files + ("a.xml" to "<b/>\n".toByteArray()))
        assertEquals("<b/>\n", directory.resolve("res/a.xml").readText())

        // Line ends inside a PNG are data.
        directory.resolve("res/c.png").writeText("x\r\ny")
        assertThrows(KiteConfigException::class.java) { installTo(directory, files) }
    }

    @Test
    fun `the refusal of a modified file names the receipt and never a folder to delete`() {
        installTo(directory, mapOf("icon.png" to byteArrayOf(1)))
        directory.resolve("res/icon.png").writeBytes(byteArrayOf(9))

        val message = assertThrows(KiteConfigException::class.java) {
            installTo(directory, mapOf("icon.png" to byteArrayOf(2)))
        }.message.orEmpty()

        assertTrue(message.contains(".kiteconfig${File.separator}owned-files-v1"), message)
        assertTrue(message.contains("delete this one file"), message)
        assertFalse(message.contains("generated directory"), message)

        // The way out that the message names: without the receipt the file counts as the user's.
        directory.resolve(".kiteconfig/owned-files-v1").delete()
        assertEquals(listOf("icon.png"), installTo(directory, mapOf("icon.png" to byteArrayOf(2))).takenOver)
        assertTrue(
            directory.resolve(".kiteconfig/recovery").walkTopDown()
                .any { it.isFile && it.readBytes().contentEquals(byteArrayOf(9)) },
        )
    }

    @Test
    fun `a receipt with git conflict markers is reported as such`() {
        installTo(directory, mapOf("icon.png" to byteArrayOf(1)))
        val receipt = directory.resolve(".kiteconfig/owned-files-v1")
        receipt.writeText(receipt.readText().replaceFirst("owner\ttest\n", "owner\ttest\n<<<<<<< HEAD\n") + "=======\n>>>>>>> logo\n")

        val failure = assertThrows(KiteConfigException::class.java) { installTo(directory, mapOf("icon.png" to byteArrayOf(1))) }

        assertTrue(failure.message.orEmpty().contains("conflict markers"), failure.message)
    }

    @Test
    fun `without backups an existing file is taken over and no copy is made`() {
        val icon = directory.resolve("res/icon.png").apply { parentFile.mkdirs(); writeText("mine") }

        val plan = installTo(directory, mapOf("icon.png" to byteArrayOf(1)), backups = false)

        assertEquals(listOf("icon.png"), plan.takenOver)
        assertArrayEquals(byteArrayOf(1), icon.readBytes())
        assertFalse(directory.resolve(".kiteconfig/recovery").exists())
        assertEquals(listOf("icon.png"), icon.parentFile.list()!!.toList())
    }

    @Test
    fun `a plan names what an install would do and changes nothing`() {
        installTo(directory, mapOf("same.png" to byteArrayOf(1), "new.png" to byteArrayOf(2), "gone.png" to byteArrayOf(3)))
        val collision = directory.resolve("res/icon.webp").apply { writeText("mine") }
        val before = directory.walkTopDown().filter { it.isFile }.associate { it.path to it.lastModified() }

        val plan = OwnedOutputSafety.planInstallWithTakeover(
            installationRoot = directory.resolve("res"),
            manifestFile = directory.resolve(".kiteconfig/owned-files-v1"),
            backupRoot = null,
            projectRoot = directory,
            owner = "test",
            files = mapOf("same.png" to byteArrayOf(1), "new.png" to byteArrayOf(4), "more.png" to byteArrayOf(5)),
            additionalTakeoverFiles = listOf(collision),
        )

        assertEquals(listOf("more.png"), plan.added)
        assertEquals(listOf("new.png"), plan.replaced)
        assertEquals(listOf("gone.png"), plan.removed)
        assertEquals(listOf("icon.webp"), plan.retired)
        assertEquals(emptyList<String>(), plan.takenOver)
        assertEquals(before, directory.walkTopDown().filter { it.isFile }.associate { it.path to it.lastModified() })
    }

    /** Finder writes .DS_Store into every folder somebody opens. */
    @Test
    fun `a file manager's own file does not stop a generated folder`() {
        val output = directory.resolve("build/out")
        OwnedOutputSafety.replaceGeneratedTree(output, directory.resolve("build"), "test", mapOf("a/App.kt" to byteArrayOf(1)))
        val finder = output.resolve("a/.DS_Store").apply { writeText("finder") }

        OwnedOutputSafety.replaceGeneratedTree(output, directory.resolve("build"), "test", mapOf("a/App.kt" to byteArrayOf(2)))

        assertArrayEquals(byteArrayOf(2), output.resolve("a/App.kt").readBytes())
        assertEquals("finder", finder.readText())
    }

    @Test
    fun `installed files get the mode of a normal file and a replaced file keeps its own`() {
        val posix = Files.getFileStore(directory.toPath()).supportsFileAttributeView("posix")
        assumeTrue(posix, "the file system has no POSIX modes")
        val normal = directory.resolve("normal").apply { writeText("x") }
        fun mode(file: File) = java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))
        val executable = directory.resolve("res/tool.png").apply { parentFile.mkdirs(); writeText("mine") }
        Files.setPosixFilePermissions(executable.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr--"))

        installTo(directory, mapOf("icon.png" to byteArrayOf(1), "tool.png" to byteArrayOf(2)))

        assertEquals(mode(normal), mode(directory.resolve("res/icon.png")))
        assertEquals(mode(normal), mode(directory.resolve(".kiteconfig/owned-files-v1")))
        assertEquals("rwxr-xr--", mode(executable))
    }

    @Test
    fun `unowned generated-tree content is never removed`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val unowned = output.resolve("keep/me.kt")
        unowned.parentFile.mkdirs()
        unowned.writeText("mine")

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("generated/App.kt" to "generated".toByteArray()),
            )
        }
        assertTrue(unowned.exists())
        assertTrue(unowned.readText() == "mine")
    }

    @Test
    fun `symlinked output cannot redirect cleanup`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        allowed.mkdirs()
        val handwritten = directory.resolve("handwritten").apply { mkdirs() }
        val sentinel = handwritten.resolve("Keep.kt").apply { writeText("keep") }
        val output = allowed.toPath().resolve("commonMain")
        try {
            Files.createSymbolicLink(output, handwritten.toPath())
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output.toFile(),
                allowed,
                "test",
                mapOf("Generated.kt" to "generated".toByteArray()),
            )
        }
        assertTrue(sentinel.exists())
        assertTrue(sentinel.readText() == "keep")
    }

    @Test
    fun `generated output symlink to another allowed descendant is rejected lexically`() {
        val allowed = directory.resolve("build/generated/kiteconfig").apply { mkdirs() }
        val realOutput = allowed.resolve("real/commonMain").apply { mkdirs() }
        val selectedOutput = allowed.resolve("selected")
        try {
            Files.createSymbolicLink(selectedOutput.toPath(), realOutput.toPath())
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                selectedOutput,
                allowed,
                "test",
                mapOf("Generated.kt" to "generated".toByteArray()),
            )
        }
        assertFalse(realOutput.resolve("Generated.kt").exists())
    }

    @Test
    fun `exclusive output traversal enforces depth and all-entry bounds`() {
        val root = directory.resolve("generated").apply { mkdirs() }
        root.resolve("a/b/file.kt").apply { parentFile.mkdirs(); writeText("x") }

        val depthFailure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.walkRegularFilesNoFollow(root.toPath(), maximumDepth = 1, maximumEntries = 100)
        }
        assertTrue(depthFailure.message.orEmpty().contains("deeper than 1"), depthFailure.message)

        val entryFailure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.walkRegularFilesNoFollow(root.toPath(), maximumDepth = 10, maximumEntries = 3)
        }
        assertTrue(entryFailure.message.orEmpty().contains("more than 3"), entryFailure.message)
    }

    @Test
    fun `oversized desired output is rejected before its file or manifest is installed`() {
        val allowed = directory.resolve("build/generated/kiteconfig")
        val output = allowed.resolve("commonMain/kotlin")
        val oversized = ByteArray(64 * 1024 * 1024 + 1)

        val failure = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceGeneratedTree(
                output,
                allowed,
                "test",
                mapOf("Huge.bin" to oversized),
            )
        }

        assertTrue(failure.message.orEmpty().contains("owned output larger than"), failure.message)
        assertFalse(output.resolve("Huge.bin").exists())
        assertFalse(output.resolve(OwnedOutputSafety.OWNERSHIP_MANIFEST_NAME).exists())
    }

    @Test
    fun `symlinked ownership metadata cannot escape the project`() {
        val project = directory.resolve("project").apply { mkdirs() }
        val resources = project.resolve("android/src/main/res").apply { mkdirs() }
        val outside = directory.resolve("outside-metadata").apply { mkdirs() }
        val metadata = resources.parentFile.resolve(".kiteconfig")
        try {
            Files.createSymbolicLink(metadata.toPath(), outside.toPath())
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.replaceInstalledFiles(
                installationRoot = resources,
                manifestFile = metadata.resolve("owned-files-v1"),
                projectRoot = project,
                owner = "test",
                files = mapOf("mipmap-mdpi/icon.png" to byteArrayOf(1)),
            )
        }
        assertTrue(outside.listFiles().isNullOrEmpty())
    }

    @Test
    fun `symlinked recovery root cannot redirect backups`() {
        val project = directory.resolve("project").apply { mkdirs() }
        val resources = project.resolve("android/src/main/res")
        val candidate = resources.resolve("mipmap-mdpi/icon.webp").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val outside = directory.resolve("outside-backup").apply { mkdirs() }
        val backup = project.resolve("build/recovery")
        backup.parentFile.mkdirs()
        try {
            Files.createSymbolicLink(backup.toPath(), outside.toPath())
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.backupThenRemove(resources, backup, project, listOf(candidate), dryRun = false)
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), candidate.readBytes())
        assertTrue(outside.listFiles().isNullOrEmpty())
    }

    @Test
    fun `migration candidate symlink to an in-root file is rejected before normalization`() {
        val project = directory.resolve("project").apply { mkdirs() }
        val resources = project.resolve("android/src/main/res").apply { mkdirs() }
        val real = resources.resolve("mipmap-mdpi/real.webp").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val selected = resources.resolve("mipmap-mdpi/selected.webp")
        try {
            Files.createSymbolicLink(selected.toPath(), real.toPath())
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "symbolic links are not supported")
        } catch (_: java.nio.file.FileSystemException) {
            assumeTrue(false, "symbolic links are not permitted")
        }
        val backup = project.resolve("build/recovery")

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.backupThenRemove(
                installationRoot = resources,
                backupRoot = backup,
                projectRoot = project,
                candidates = listOf(selected),
                dryRun = false,
            )
        }

        assertTrue(Files.isSymbolicLink(selected.toPath()))
        assertArrayEquals(byteArrayOf(1, 2, 3), real.readBytes())
        assertFalse(backup.exists())
    }

    @Test
    fun `migration verifies backup and records provenance before removal`() {
        val resources = directory.resolve("android/src/main/res")
        val candidate = resources.resolve("mipmap-mdpi/ic_launcher.webp")
        candidate.parentFile.mkdirs()
        val original = byteArrayOf(1, 2, 3, 4, 5)
        candidate.writeBytes(original)
        val backups = directory.resolve("build/kiteconfig/backups")

        val removed = OwnedOutputSafety.backupThenRemove(
            installationRoot = resources,
            backupRoot = backups,
            projectRoot = directory,
            candidates = listOf(candidate),
            dryRun = false,
        )

        assertTrue(removed.size == 1 && removed.single().canonicalFile == candidate.canonicalFile)
        assertFalse(candidate.exists())
        assertTrue(backups.resolve("removal-provenance.tsv").isFile)
        val backup = backups.walkTopDown().first { it.isFile && it.name == candidate.name }
        assertArrayEquals(original, backup.readBytes())
    }

    @Test
    fun `migration backup contains planned bytes when source changes before backup`() {
        val resources = directory.resolve("android/src/main/res")
        val candidate = resources.resolve("mipmap-mdpi/ic_launcher.webp")
        candidate.parentFile.mkdirs()
        val planned = byteArrayOf(1, 2, 3, 4)
        val external = byteArrayOf(9, 8, 7)
        candidate.writeBytes(planned)
        val backups = directory.resolve("build/kiteconfig/backups")

        assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.backupThenRemove(
                installationRoot = resources,
                backupRoot = backups,
                projectRoot = directory,
                candidates = listOf(candidate),
                dryRun = false,
            ) { _, _ -> candidate.writeBytes(external) }
        }

        val backup = backups.walkTopDown().first { it.isFile && it.name == candidate.name }
        assertArrayEquals(planned, backup.readBytes())
        assertArrayEquals(external, candidate.readBytes())
    }

    @Test
    fun `dry-run migration leaves source and backup tree untouched`() {
        val resources = directory.resolve("android/src/main/res")
        val candidate = resources.resolve("drawable/ic_launcher.xml")
        candidate.parentFile.mkdirs()
        candidate.writeText("user content")
        val backups = directory.resolve("build/kiteconfig/backups")

        OwnedOutputSafety.backupThenRemove(resources, backups, directory, listOf(candidate), dryRun = true)

        assertTrue(candidate.exists())
        assertFalse(backups.exists())
    }

    @Test
    fun `batch deletion rolls back earlier removals when a later operation fails`() {
        val sourceOne = directory.resolve("res/one.webp").apply { parentFile.mkdirs(); writeBytes(byteArrayOf(1, 2)) }
        val sourceTwo = directory.resolve("res/two.webp").apply { writeBytes(byteArrayOf(3, 4)) }
        val backupOne = directory.resolve("backup/one.webp").apply { parentFile.mkdirs(); writeBytes(sourceOne.readBytes()) }
        val backupTwo = directory.resolve("backup/two.webp").apply { writeBytes(sourceTwo.readBytes()) }
        val sources = listOf(sourceOne.toPath(), sourceTwo.toPath())
        val backups = mapOf(sourceOne.toPath() to backupOne.toPath(), sourceTwo.toPath() to backupTwo.toPath())
        val hashes = sources.associateWith { path ->
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        val error = assertThrows(KiteConfigException::class.java) {
            OwnedOutputSafety.deleteWithRollback(sources, backups, hashes) { index, _ ->
                if (index == 1) throw java.io.IOException("injected second-delete failure")
            }
        }

        assertTrue(error.message.orEmpty().contains("all removed source artifacts were restored"), error.message)
        assertArrayEquals(byteArrayOf(1, 2), sourceOne.readBytes())
        assertArrayEquals(byteArrayOf(3, 4), sourceTwo.readBytes())
    }
    /**
     * Covers the static case only: a lock path that is already a symlink when the
     * safety check runs.
     *
     * The check/open race itself is deliberately not covered here. The open now
     * passes NOFOLLOW_LINKS so a symlink swapped in after the check cannot be
     * followed, but reproducing that window needs a hook inside the production
     * path, which is not worth adding for a release.
     */
    @Test
    fun `an ownership lock that is already a symlink is refused`(@TempDir dir: File) {
        val project = File(dir, "project").apply { mkdirs() }
        val victim = File(dir, "victim.txt").apply { writeText("precious") }
        val manifest = File(project, "state/owned-files-v1").apply { parentFile.mkdirs() }
        val lock = File(project, "state/owned-files-v1.lock")
        java.nio.file.Files.createSymbolicLink(lock.toPath(), victim.toPath())

        assertThrows(Exception::class.java) {
            OwnedOutputSafety.withInstallationLock(manifest, project) { "unreachable" }
        }

        assertEquals("precious", victim.readText(), "the symlink target was written through")
    }

}

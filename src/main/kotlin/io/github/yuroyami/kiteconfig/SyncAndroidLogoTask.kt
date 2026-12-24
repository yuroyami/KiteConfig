package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.ANDROID_DENSITIES
import io.github.yuroyami.kiteconfig.core.LARGEST_ANDROID_ICON
import io.github.yuroyami.kiteconfig.core.LogoPngSnapshot
import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import io.github.yuroyami.kiteconfig.core.applyLogoOverlay
import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import io.github.yuroyami.kiteconfig.core.flattenOverWhite
import io.github.yuroyami.kiteconfig.core.logoInputFingerprint
import io.github.yuroyami.kiteconfig.core.logoInputFingerprintForFiles
import io.github.yuroyami.kiteconfig.core.overlayFingerprintParameter
import io.github.yuroyami.kiteconfig.core.parseLogoBackgroundColor
import io.github.yuroyami.kiteconfig.core.readBoundedLogoPngSnapshot
import io.github.yuroyami.kiteconfig.core.renderAndroidLauncherIcons
import io.github.yuroyami.kiteconfig.core.solidColorImage
import io.github.yuroyami.kiteconfig.core.validateLogoSafeZoneRatio
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

/**
 * Propagates the FG/BG layer PNGs to a complete Android launcher-icon resource
 * tree. Source PNGs are treated as **the icon as designed** (fills the canvas
 * like an iOS marketing icon). Non-square sources are aspect-fit, never
 * stretched: the FG is *contained* (letterboxed) inside the safe zone, the BG
 * *covers* the canvas (center-cropped).
 *
 *  - Adaptive FG: source FG fit inside [safeZoneRatio] of the canvas.
 *  - Adaptive BG: source BG covers the 108dp canvas (parallax bleed).
 *  - Legacy fallback: BG cover + FG contain, at the legacy launcher size.
 *
 * This is an installer into a user-owned Android source tree, so it is deliberately
 * non-cacheable and always performs its validation. A checksum ownership manifest
 * prevents overwriting or deleting user-authored files at generated paths. It still
 * ends early, before it decodes or renders anything, when the receipt matches the art
 * and every installed file matches the receipt.
 *
 * ## Safety rails on every source-writing task
 *
 * | Rail | Behaviour |
 * |---|---|
 * | Explicit only | runs when you invoke it by name. An ordinary build runs it only with `autoApply` on |
 * | Authorized | the matching DSL block must be configured, or the task is skipped |
 * | `-Pkiteconfig.dryRun=true` | reports what it would write **and remove**, changes nothing |
 * | `-Pkiteconfig.backups=true` | keeps a recovery copy before replacing anything (default) |
 * | Ownership | refuses to overwrite or delete a file it does not own |
 * | Atomic per file | each file is replaced in one step. A failed run is rolled back, a killed run can be repeated |
 *
 * Both `-P` switches accept exactly `true` or `false`; anything else fails the
 * build rather than being read as `false`.
 */
@DisableCachingByDefault(because = "Installs and validates files in a user-owned Android resource tree.")
internal abstract class SyncAndroidLogoTask : DefaultTask() {

    init {
        group = "kiteconfig"
        description = "Propagate the FG+BG app-logo PNGs to the Android launcher-icon resource tree."
        outputs.upToDateWhen { false }
        projectRootDir.convention(project.layout.projectDirectory)
        emitMonochrome.convention(false)
        backup.convention(true)
        backupDir.convention(project.layout.projectDirectory.dir(".kiteconfig/recovery/android-logo"))
    }

    /**
     * The art. Declared as inputs, so a task that makes the art runs first.
     *
     * [InputFiles] accepts a missing file, unlike InputFile. This task reports that itself, with the DSL name.
     */
    @get:[InputFiles Optional PathSensitive(PathSensitivity.NONE)]
    abstract val foregroundPng: RegularFileProperty

    @get:[InputFiles Optional PathSensitive(PathSensitivity.NONE)]
    abstract val backgroundPng: RegularFileProperty

    @get:[InputFiles Optional PathSensitive(PathSensitivity.NONE)]
    abstract val overlayPng: RegularFileProperty

    @get:[Input Optional] abstract val backgroundColorHex: Property<String>
    @get:Input abstract val safeZoneRatio: Property<Double>
    @get:Input abstract val emitMonochrome: Property<Boolean>
    @get:Internal abstract val dryRun: Property<Boolean>

    /** Whether files that are taken over get copied to [backupDir] first. */
    @get:Internal abstract val backup: Property<Boolean>

    /** False when no Android application module was selected or detected. */
    @get:Internal abstract val outputSinkApproved: Property<Boolean>

    @get:Internal abstract val androidResDir: DirectoryProperty
    @get:Internal abstract val projectRootDir: DirectoryProperty
    @get:Internal abstract val backupDir: DirectoryProperty

    /** Compatibility surface for diagnostics/wiring; source-tree files are not Gradle task outputs. */
    @get:Internal abstract val outputFiles: ConfigurableFileCollection

    @TaskAction
    fun sync() {
        val dry = dryRun.get()
        val fgFile = foregroundPng.asFile.orNull
        if (fgFile == null) {
            logger.lifecycle("[kiteConfig] Android logo sync skipped: logo { foreground } is not configured.")
            return
        }
        if (!fgFile.exists()) {
            throw GradleException(
                "[kiteConfig] logo { foreground } points to a missing file: " +
                    "${displayProjectPath(projectRootDir.asFile.get(), fgFile)}. " +
                    "Fix the path or disable logo propagation.",
            )
        }
        if (!outputSinkApproved.getOrElse(false)) {
            throw GradleException(
                "[kiteConfig] No Android application project was found, so there is no directory " +
                    "to install launcher icons into. Installing into the root project would create " +
                    "resources nothing packages. Apply com.android.application to a module, or name " +
                    "the sink with modules { androidApps(\":app\") } or modules { androidAppDirectory }.",
            )
        }
        val resDir = androidResDir.asFile.get()
        OwnedOutputSafety.requireInstallerInsideProject(
            resDir,
            projectRootDir.asFile.get(),
            "Android logo output",
        )
        OwnedOutputSafety.requireInputOutsideOutput(fgFile, resDir, "logo { foreground }")
        val overlayFile = overlayPng.asFile.orNull
        if (overlayFile != null) {
            if (!overlayFile.exists()) {
                throw GradleException(
                    "[kiteConfig] logo { overlay } points to a missing file: " +
                        "${displayProjectPath(projectRootDir.asFile.get(), overlayFile)}. " +
                        "Fix the path or remove the overlay.",
                )
            }
            OwnedOutputSafety.requireInputOutsideOutput(overlayFile, resDir, "logo { overlay }")
        }
        val configuredColor = backgroundColorHex.orNull
        val bgFile = if (configuredColor == null) requireBackgroundFile(resDir) else null
        val ratio = validateLogoSafeZoneRatio(safeZoneRatio.get())
        val monochrome = emitMonochrome.getOrElse(false)
        OwnedOutputSafety.requireSafePath(resDir, "Android resource output")

        val fingerprintParameters = mapOf(
            "emitMonochrome" to monochrome.toString(),
            "safeZoneRatio" to ratio.toString(),
        )
        // Files under other names that hold, or would collide with, a launcher icon.
        val takeoverFiles = LEGACY_RELATIVE_PATHS.map(resDir::resolve) + collidingTemplateIcons(resDir)
        val manifest = resDir.parentFile.resolve(".kiteconfig/android-logo-owned-files-v1")

        // Hashing the art is enough to see that nothing changed, so an ordinary build renders nothing.
        val fileFingerprint = namingTheArt {
            logoInputFingerprintForFiles(
                rendererVersion = RENDERER_FINGERPRINT_VERSION,
                foreground = fgFile,
                background = bgFile,
                backgroundColor = configuredColor,
                parameters = fingerprintParameters,
                overlay = overlayFile,
            )
        }
        val expectedPaths = OUTPUT_RELATIVE_PATHS.filter { monochrome || !it.startsWith("mipmap-anydpi-v33/") }
        if (
            takeoverFiles.none(File::exists) && OwnedOutputSafety.isInstalled(
                installationRoot = resDir,
                manifestFile = manifest,
                projectRoot = projectRootDir.asFile.get(),
                owner = OWNER,
                expectedRelativePaths = expectedPaths,
                inputFingerprint = fileFingerprint,
            )
        ) {
            logger.info("[kiteConfig] Android logo is up to date.")
            return
        }

        val fgArt = decodeLogo(fgFile, "logo { foreground }")
        val fgSnapshot = fgArt.snapshot
        val overlaySnapshot = overlayFile?.let { decodeLogo(it, "logo { overlay }").snapshot }
        val fg = overlaySnapshot?.let { applyLogoOverlay(fgSnapshot.image, it.image) } ?: fgSnapshot.image
        val bgArt = bgFile?.let { decodeLogo(it, "logo { background }") }
        val bgSnapshot = bgArt?.snapshot
        val bg = bgSnapshot?.image ?: backgroundPlate(checkNotNull(configuredColor))

        if (bgArt != null && bgArt.width != bgArt.height) {
            logger.warn("[kiteConfig] logo { background } is not square (${bgArt.width}×${bgArt.height}), so it will be center-cropped to fill the canvas.")
        }
        if (fgArt.width != fgArt.height) {
            logger.warn("[kiteConfig] logo { foreground } is not square (${fgArt.width}×${fgArt.height}), so it will be letterboxed inside the safe zone, preserving aspect ratio.")
        }
        if (!fgArt.hasAlpha) {
            logger.warn("[kiteConfig] logo { foreground } has no alpha channel, so it will fully cover the background. Use a PNG with transparency for proper layering.")
        }
        if (fgArt.width < 432) {
            logger.warn("[kiteConfig] logo { foreground } is ${fgArt.width}px wide. Use ≥432px (the xxxhdpi adaptive size) to avoid upscaling artifacts.")
        }

        val rendered = renderAndroidLauncherIcons(
            foreground = fg,
            background = bg,
            safeZoneRatio = ratio,
            emitMonochrome = monochrome,
        )
        // Taken from the bytes that were rendered, in case a file changed after the check above.
        val inputFingerprint = logoInputFingerprint(
            rendererVersion = RENDERER_FINGERPRINT_VERSION,
            foregroundSha256 = fgSnapshot.sha256,
            backgroundSha256 = bgSnapshot?.sha256,
            backgroundColor = configuredColor,
            parameters = fingerprintParameters + overlayFingerprintParameter(overlaySnapshot?.sha256),
        )

        val installer = LogoInstaller(
            label = "Android logo",
            installationRoot = resDir,
            manifestFile = manifest,
            backupRoot = backupDir.asFile.get().takeIf { backup.get() },
            projectRoot = projectRootDir.asFile.get(),
            owner = OWNER,
            files = rendered,
            inputFingerprint = inputFingerprint,
            takeoverFiles = takeoverFiles,
        )
        if (dry) {
            installer.preview(logger)
        } else if (installer.install()) {
            logger.lifecycle("[kiteConfig] Android logo synced from ${fgFile.name} + ${bgFile?.name ?: "color $configuredColor"}.")
        } else {
            logger.info("[kiteConfig] Android logo is up to date.")
        }
    }

    private fun requireBackgroundFile(resDir: File): File {
        val bgFile = backgroundPng.asFile.orNull
            ?: throw GradleException(
                "[kiteConfig] Android logo requires logo { background }. Set it to color(\"#RRGGBB\") or to image(file).",
            )
        if (!bgFile.exists()) {
            throw GradleException(
                "[kiteConfig] logo { background } points to a missing file: " +
                    "${displayProjectPath(projectRootDir.asFile.get(), bgFile)}. " +
                    "Fix the path or set logo { background = color(\"#RRGGBB\") }.",
            )
        }
        OwnedOutputSafety.requireInputOutsideOutput(bgFile, resDir, "logo { background }")
        return bgFile
    }

    private fun backgroundPlate(hex: String): BufferedImage {
        var color = parseLogoBackgroundColor(hex)
        if (color.alpha < 255) {
            logger.warn("[kiteConfig] The color $hex of logo { background } is semi-transparent, so it will be flattened over white to match the iOS icon.")
            color = flattenOverWhite(color)
        }
        // 432px matches xxxhdpi adaptive canvas; downscaled per density.
        return solidColorImage(432, color)
    }

    /** One decoded file. The snapshot can hold a smaller image, so the facts of the file stay here for the messages. */
    private class LogoArt(val width: Int, val height: Int, val hasAlpha: Boolean, val snapshot: LogoPngSnapshot)

    private fun decodeLogo(file: File, label: String): LogoArt = namingTheArt {
        val decoded = readBoundedLogoPngSnapshot(file, label)
        LogoArt(
            width = decoded.image.width,
            height = decoded.image.height,
            hasAlpha = decoded.image.colorModel.hasAlpha(),
            snapshot = decoded.reducedFor(LARGEST_ANDROID_ICON),
        )
    }

    /** The core names the bad file and the reason. Gradle should show that text and not a stack trace. */
    private inline fun <T> namingTheArt(block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) {
        throw GradleException("[kiteConfig] ${e.message}", e)
    }

    companion object {
        internal const val RENDERER_FINGERPRINT_VERSION = "android-logo-renderer-v2"
        private const val MAX_RESOURCE_SCAN_ENTRIES = 10_000
        private const val OWNER = "android-logo"

        /** Launcher icon files that versions before the two-layer logo generated. */
        internal val LEGACY_RELATIVE_PATHS = listOf("drawable/ic_launcher.xml", "values/ic_launcher_background.xml")

        /** Stems of every launcher icon the plugin generates (as PNG). */
        internal val LAUNCHER_STEMS = setOf(
            "ic_launcher", "ic_launcher_round", "ic_launcher_foreground", "ic_launcher_background",
        )

        /**
         * Files under `mipmap-*` that share a launcher stem with a generated PNG but
         * carry a different extension (e.g. template `.webp`), so they'd collide in
         * the resource merge. Shared, so the sync task and the cleanup task see the
         * same set.
         */
        internal fun collidingTemplateIcons(
            resDir: File,
            maximumEntries: Int = MAX_RESOURCE_SCAN_ENTRIES,
        ): List<File> {
            require(maximumEntries > 0) { "maximumEntries must be positive" }
            val collisions = mutableListOf<File>()
            var entryCount = 0
            ANDROID_DENSITIES.forEach { (q, _) ->
                val directory = resDir.resolve("mipmap-$q").toPath()
                if (!Files.exists(directory, NOFOLLOW_LINKS)) return@forEach
                OwnedOutputSafety.requireSafePath(directory.toFile(), "Android mipmap directory")
                Files.newDirectoryStream(directory).use { entries ->
                    for (path in entries) {
                        entryCount += 1
                        if (entryCount > maximumEntries) {
                            throw GradleException(
                                "[kiteConfig] Refusing to scan more than $maximumEntries Android mipmap " +
                                    "entries below ${diagnosticSafeText(resDir.path)}.",
                            )
                        }
                        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                        if (attrs.isSymbolicLink || attrs.isOther) {
                            throw GradleException(
                                "[kiteConfig] Refusing unsafe launcher resource entry: " +
                                    diagnosticSafeText(path.toString()),
                            )
                        }
                        val file = path.toFile()
                        if (
                            attrs.isRegularFile && file.nameWithoutExtension in LAUNCHER_STEMS &&
                                file.extension.lowercase() != "png"
                        ) {
                            collisions.add(file)
                        }
                    }
                }
            }
            return collisions.sortedBy { it.toPath().toAbsolutePath().normalize().toString() }
        }

        /** Relative paths (under the Android res dir) of every file this task writes. */
        internal val OUTPUT_RELATIVE_PATHS: List<String> = buildList {
            ANDROID_DENSITIES.forEach { (q, _) ->
                add("mipmap-$q/ic_launcher_foreground.png")
                add("mipmap-$q/ic_launcher_background.png")
                add("mipmap-$q/ic_launcher.png")
                add("mipmap-$q/ic_launcher_round.png")
            }
            add("mipmap-anydpi-v26/ic_launcher.xml")
            add("mipmap-anydpi-v26/ic_launcher_round.xml")
            add("mipmap-anydpi-v33/ic_launcher.xml")
            add("mipmap-anydpi-v33/ic_launcher_round.xml")
        }
    }
}

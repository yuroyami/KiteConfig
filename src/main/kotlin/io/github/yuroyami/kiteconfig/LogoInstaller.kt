package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.OwnedInstallPlan
import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import org.gradle.api.logging.Logger
import java.io.File

/**
 * One icon installation of the Android or the iOS logo task.
 *
 * The preview and the real run pass the same values to the same check, so a dry run fails
 * where the real run would fail and names only files that would change.
 */
internal class LogoInstaller(
    private val label: String,
    private val installationRoot: File,
    private val manifestFile: File,
    /** Where files that are taken over are copied first. Null with backups off. */
    private val backupRoot: File?,
    private val projectRoot: File,
    private val owner: String,
    private val files: Map<String, ByteArray>,
    private val inputFingerprint: String,
    private val takeoverFiles: List<File> = emptyList(),
) {
    /** Installs the files, and returns false when all of them were in place already. */
    fun install(): Boolean = !OwnedOutputSafety.installWithTakeover(
        installationRoot = installationRoot,
        manifestFile = manifestFile,
        backupRoot = backupRoot,
        projectRoot = projectRoot,
        owner = owner,
        files = files,
        inputFingerprint = inputFingerprint,
        additionalTakeoverFiles = takeoverFiles,
    ).isEmpty

    /** Logs what [install] would do. */
    fun preview(logger: Logger) {
        val plan = OwnedOutputSafety.planInstallWithTakeover(
            installationRoot = installationRoot,
            manifestFile = manifestFile,
            backupRoot = backupRoot,
            projectRoot = projectRoot,
            owner = owner,
            files = files,
            inputFingerprint = inputFingerprint,
            additionalTakeoverFiles = takeoverFiles,
        )
        lines(plan).forEach { logger.lifecycle("[kiteConfig][dry-run] $it") }
    }

    private fun lines(plan: OwnedInstallPlan): List<String> {
        if (plan.isEmpty) return listOf("$label is up to date.")
        val copy = if (backupRoot != null) "backed up" else "no copy kept"
        return plan.written.map { file ->
            "would write $label: $file" + if (file in plan.takenOver) " (replaces your file, $copy)" else ""
        } +
            plan.removed.map { "would remove $label: $it" } +
            plan.retired.map { "would take over $label ($copy, then removed): $it" }
    }
}

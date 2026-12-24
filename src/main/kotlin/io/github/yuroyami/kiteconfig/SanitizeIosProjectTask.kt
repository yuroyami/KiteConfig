package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.applyTextRewritePlan
import io.github.yuroyami.kiteconfig.core.planTextChange
import io.github.yuroyami.kiteconfig.core.readUtf8SnapshotStrict
import io.github.yuroyami.kiteconfig.core.requireContainedPath
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Ensures a source iOS `Info.plist` holds the references that this task's
 * propagation inputs enable. Each enabled entry points at its build variable:
 *
 * ```
 * CFBundleDisplayName        → $(PRODUCT_NAME)
 * CFBundleName               → $(PRODUCT_NAME)
 * CFBundleShortVersionString → $(MARKETING_VERSION)
 * CFBundleVersion            → $(CURRENT_PROJECT_VERSION)
 * ```
 *
 * App-name propagation enables the first two entries. Marketing-version and
 * build-number propagation independently enable the remaining entries. When no
 * string entry or optional Boolean flag is enabled, the task is a no-op.
 * An existing key gets the value of the build script. Other keys stay as they are.
 *
 * It also propagates the Boolean feature flags from `kiteConfig { ios { } }`:
 *
 * ```
 * ITSAppUsesNonExemptEncryption        ← ios.usesNonExemptEncryption
 * CADisableMinimumFrameDurationOnPhone ← ios.proMotion120Hz
 * ```
 *
 * The keys come from [IosPlistFacts], like those of [SyncIosConfigTask]. The XML reader
 * is hardened: binary, malformed, duplicate-key and unsafe-entity inputs fail without
 * writing. Generated plists are unsupported by this source-file migration task.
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
@DisableCachingByDefault(because = "Mutates user-owned source files and must execute current safety checks.")
internal abstract class SanitizeIosProjectTask : DefaultTask() {

    init {
        group = "kiteconfig"
        description = "Explicitly plan/apply KiteConfig keys and ios{} flags to a source XML Info.plist."
        projectRootDir.convention(project.layout.projectDirectory)
        infoPlistExplicit.convention(false)
        targetNames.convention(emptyList())
    }

    @get:Internal abstract val projectRootDir: DirectoryProperty
    @get:Internal abstract val infoPlistFile: RegularFileProperty

    /** Names the plist that Xcode reads when the build script chooses none. */
    @get:Internal abstract val pbxprojFile: RegularFileProperty
    @get:Input abstract val targetNames: ListProperty<String>

    /** True when the build script chose the plist path. A missing default path is not an error. */
    @get:Input abstract val infoPlistExplicit: Property<Boolean>

    @get:Input abstract val propagateAppName: Property<Boolean>
    @get:Input abstract val propagateMarketingVersion: Property<Boolean>
    @get:Input abstract val propagateBuildNumber: Property<Boolean>

    /** The languages the app offers. Written as CFBundleLocalizations. */
    @get:Input abstract val propagateLocaleList: Property<Boolean>
    @get:Input abstract val locales: ListProperty<String>

    // Read at execution via isPresent; @Optional only applies to input annotations
    // and conflicts with @Internal under Gradle 9.
    @get:Input @get:Optional abstract val usesNonExemptEncryption: Property<Boolean>
    @get:Input @get:Optional abstract val proMotion120Hz: Property<Boolean>

    @get:Input abstract val dryRun: Property<Boolean>
    @get:Input abstract val backup: Property<Boolean>

    @TaskAction
    fun sanitize() {
        val root = projectRootDir.asFile.get()
        // The project file comes first, because it names the plist to look at.
        recoverStoppedRewrites(root, listOf(pbxprojFile.asFile.orNull), dryRun.get())
        val facts = IosPlistFacts(
            appName = propagateAppName.get(),
            marketingVersion = propagateMarketingVersion.get(),
            buildNumber = propagateBuildNumber.get(),
            locales = if (propagateLocaleList.get()) locales.get() else emptyList(),
            usesNonExemptEncryption = usesNonExemptEncryption.orNull,
            proMotion120Hz = proMotion120Hz.orNull,
        )
        val configuredFile = chooseIosInfoPlist(
            infoPlistFile.asFile.get(), infoPlistExplicit.get(), pbxprojFile.asFile.orNull, targetNames.get(),
        ).file
        recoverStoppedRewrites(root, listOf(configuredFile), dryRun.get())
        val file = try {
            requireContainedPath(root, configuredFile, mustExist = configuredFile.exists())
        } catch (failure: IllegalArgumentException) {
            throw GradleException("Unsafe Info.plist path: ${failure.message}", failure)
        }
        if (!file.exists()) {
            // The same rule as SyncIosConfigTask: no source plist means a generated one,
            // which KiteConfig does not maintain. Only a path chosen by hand is an error.
            if (infoPlistExplicit.get()) {
                throw GradleException(
                    "kiteConfig { ios { infoPlist { path } } } points at a file that does not exist: " +
                        "${file.path}. Fix the path, or remove it if the project generates its plist.",
                )
            }
            if (facts.plistOnlySettings.isNotEmpty() && pbxprojFile.asFile.orNull?.isFile == true) {
                throw GradleException("[kiteConfig] " + missingInfoPlistMessage(file, facts.plistOnlySettings))
            }
            logger.info(
                "[kiteConfig] No source Info.plist at ${file.path}; the project generates one, so " +
                    "KiteConfig left plist keys alone.",
            )
            return
        }

        if (facts.isEmpty) return

        val snapshot = readUtf8SnapshotStrict(file)
        val result = facts.applyTo(snapshot.text)
        result.warnings.forEach { logger.warn("[kiteConfig] $it") }
        if (result.errors.isNotEmpty()) {
            throw GradleException("Info.plist migration refused:\n- ${result.errors.joinToString("\n- ")}")
        }

        val newText = result.text ?: run {
            logger.info("[kiteConfig] Info.plist already sanitized.")
            return
        }

        val plan = planTextChange(root, file, newText, "Info.plist", snapshot) ?: return
        val applied = applyTextRewritePlan(root, listOf(plan), backup.get(), dryRun.get(), logger.asKiteLog())
        if (applied.written > 0) {
            val parts = buildList {
                if (result.inserted.isNotEmpty()) add("inserted ${result.inserted.joinToString(", ")}")
                if (result.overwritten.isNotEmpty()) add("overwrote ${result.overwritten.joinToString(", ")}")
            }
            logger.lifecycle("[kiteConfig] Info.plist sanitized: ${parts.joinToString("; ")}.")
        } else if (applied.dryRun) {
            logger.lifecycle("[kiteConfig] Info.plist plan contains one change; dry-run left the file untouched.")
        }
    }
}

package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Read-only report of the resolved single source of truth and selected platform
 * paths. Provider and filesystem inspection failures are rendered inline rather
 * than aborting the report. Use [KiteConfigPlanTask] to inspect mutation policies
 * and [KiteConfigCheckTask] to gate CI on diagnostics.
 *
 * ## The four read-only tasks
 *
 * | Task | Answers | Fails the build |
 * |---|---|---|
 * | `kiteVerify` | which values did KiteConfig resolve? | no |
 * | `kiteDoctor` | what is wrong with my setup? | no |
 * | `kiteCheck` | the same, for CI | yes, on ERROR findings |
 * | `kitePlan` | what would the mutation tasks write? | no |
 *
 * None of the four writes to your source tree, and none of them needs `dryRun`.
 * Colour needs `--console=rich` or `-Pkiteconfig.color=true`, because the Gradle daemon
 * cannot tell whether a terminal is attached. `NO_COLOR` and `TERM=dumb` turn it off.
 */
@DisableCachingByDefault(because = "Reporting task; prints current state.")
internal abstract class KiteConfigVerifyTask : DefaultTask() {

    init {
        group = "kiteconfig"
        description = "Report resolved KiteConfig values and iOS target files. Modifies nothing."
        outputs.upToDateWhen { false }
        androidApplicationProjects.convention(emptyList())
        androidAppDirectories.convention(emptyList())
        colorEnabled.convention(false)
    }

    /** Presentation only, so it never affects up-to-date checks. */
    @get:Internal abstract val colorEnabled: Property<Boolean>
    @get:Internal abstract val appName: Property<String>
    @get:Internal abstract val versionName: Property<String>

    /** The values that differ from the shared ones, by row title. */
    @get:Internal abstract val platformValues: MapProperty<String, String>
    @get:Internal abstract val versionCode: Property<Int>
    @get:Internal abstract val androidApplicationId: Property<String>
    @get:Internal abstract val iosBundleId: Property<String>
    @get:Internal abstract val locales: ListProperty<String>
    @get:Internal abstract val iosSharedModuleName: Property<String>
    @get:Internal abstract val pbxprojFile: RegularFileProperty
    @get:Internal abstract val infoPlistFile: RegularFileProperty
    @get:Internal abstract val podfile: RegularFileProperty

    @get:Internal abstract val androidApplicationProjects: ListProperty<String>
    @get:Internal abstract val androidAppDirectories: ListProperty<String>
    @get:Internal abstract val compileSdk: Property<Int>
    @get:Internal abstract val minSdk: Property<Int>
    @get:Internal abstract val targetSdk: Property<Int>
    @get:Internal abstract val ndkVersion: Property<String>
    @get:Internal abstract val javaVersion: Property<Int>
    @get:Internal abstract val propagateInteropOptIns: Property<Boolean>
    @get:Internal abstract val generateIoWorker: Property<Boolean>
    @get:Internal abstract val logoForeground: Property<Boolean>
    @get:Internal abstract val logoBackground: Property<Boolean>
    @get:Internal abstract val logoBackgroundColor: Property<String>
    @get:Internal abstract val desktopBundleId: Property<String>
    @get:Internal abstract val desktopBuildNumber: Property<String>
    @get:Internal abstract val desktopUpgradeCode: Property<String>
    @get:Internal abstract val desktopLinuxPackageName: Property<String>
    @get:Internal abstract val desktopIcons: Property<Boolean>
    @get:Internal abstract val debugAndroidAppName: Property<String>
    @get:Internal abstract val debugIosAppName: Property<String>
    @get:Internal abstract val debugAndroidApplicationId: Property<String>
    @get:Internal abstract val debugIosBundleId: Property<String>
    @get:Internal abstract val debugAndroidIcon: Property<Boolean>
    @get:Internal abstract val debugIosIcon: Property<Boolean>
    @get:Internal abstract val projectRootDir: DirectoryProperty

    @TaskAction
    fun report() {
        fun show(p: Property<*>) = runCatching {
            if (p.isPresent) diagnosticSafeText(p.get().toString()) else "[unset]"
        }.getOrElse { "[error: ${diagnosticExceptionSummary(it)}]" }
        val localeDescription = runCatching {
            locales.orNull?.takeIf { it.isNotEmpty() }
                ?.joinToString(", ") { diagnosticSafeText(it, 256) }
                ?: "[none]"
        }.getOrElse { "[error: ${diagnosticExceptionSummary(it)}]" }
        fun listDescription(values: ListProperty<String>) = runCatching {
            values.getOrElse(emptyList()).takeIf { it.isNotEmpty() }
                ?.take(100)
                ?.joinToString(", ") { diagnosticSafeText(it, 256) }
                ?: "[none]"
        }.getOrElse { "[error: ${diagnosticExceptionSummary(it)}]" }
        val foregroundDescription = runCatching {
            if (logoForeground.getOrElse(false)) "set" else "[unset]"
        }.getOrElse { "[error: ${diagnosticExceptionSummary(it)}]" }
        val derivedVc = runCatching {
            if (versionCode.isPresent) versionCode.get().toString() else "[unset]"
        }.getOrElse { "ERROR: ${diagnosticExceptionSummary(it)}" }
        val console = KiteConfigConsole(colorEnabled.getOrElse(false))
        val root = runCatching { projectRootDir.asFile.orNull?.toPath() }.getOrNull()

        fun section(title: String) = console.paint("  $title", KiteConfigStyle.SECTION)
        fun rows(vararg entries: Pair<String, String>) =
            alignedRows(entries.toList(), indent = "    ", console = console)

        val platformRows = runCatching { platformValues.getOrElse(emptyMap()) }.getOrDefault(emptyMap())
            .map { (title, value) -> title to diagnosticSafeText(value) }
            .toTypedArray()

        logger.lifecycle(
            buildString {
                appendLine(console.paint("[kiteConfig] Resolved single source of truth", KiteConfigStyle.HEADING))
                appendLine(section("Identity"))
                rows(
                    "appName" to show(appName),
                    "version" to show(versionName),
                    "versionCode" to derivedVc,
                    "androidApplicationId" to show(androidApplicationId),
                    "iosBundleId" to show(iosBundleId),
                    "locales" to localeDescription,
                    "ios.sync renameTo" to show(iosSharedModuleName),
                    *platformRows,
                ).forEach(::appendLine)
                appendLine(section("Android"))
                rows(
                    "selected projects" to listDescription(androidApplicationProjects),
                    "app directories" to listDescription(androidAppDirectories),
                    "compileSdk" to show(compileSdk),
                    "minSdk" to show(minSdk),
                    "targetSdk" to show(targetSdk),
                    "ndk" to show(ndkVersion),
                    "jvmTarget" to show(javaVersion),
                ).forEach(::appendLine)
                appendLine(section("Toolchain"))
                rows(
                    "optIns" to show(propagateInteropOptIns),
                    "web.ioWorker" to show(generateIoWorker),
                ).forEach(::appendLine)
                appendLine(section("App logo"))
                rows(
                    "foreground" to foregroundDescription,
                    "background" to logoBackgroundDescription(),
                ).forEach(::appendLine)
                appendLine(section("Desktop"))
                rows(
                    "bundleId" to show(desktopBundleId),
                    "buildNumber" to show(desktopBuildNumber),
                    "upgradeCode" to show(desktopUpgradeCode),
                    "linuxPackageName" to show(desktopLinuxPackageName),
                    "icons" to show(desktopIcons),
                ).forEach(::appendLine)
                appendLine(section("Debug builds"))
                rows(
                    "appName (android)" to show(debugAndroidAppName),
                    "appName (ios)" to show(debugIosAppName),
                    "androidApplicationId" to show(debugAndroidApplicationId),
                    "iosBundleId" to show(debugIosBundleId),
                    "icon (android)" to show(debugAndroidIcon),
                    "icon (ios)" to show(debugIosIcon),
                ).forEach(::appendLine)
                appendLine(section("iOS target files"))
                rows(
                    "pbxproj" to presence(pbxprojFile, root, console),
                    "Info.plist" to presence(infoPlistFile, root, console),
                    "Podfile" to presence(podfile, root, console),
                ).forEach(::appendLine)
                append(
                    console.paint(
                        "  Inspect selected mutation paths and policies with: ./gradlew kitePlan",
                        KiteConfigStyle.MUTED,
                    ),
                )
            }
        )
    }

    private fun presence(
        p: RegularFileProperty,
        root: java.nio.file.Path?,
        console: KiteConfigConsole,
    ): String {
        return runCatching {
            val f = p.asFile.orNull ?: return console.paint("[path unset]", KiteConfigStyle.MUTED)
            val path = f.toPath()
            val shown = root?.let { relativeDisplayPath(it, path) } ?: f.path
            val display = console.paint(diagnosticSafeText(shown), KiteConfigStyle.PATH)
            when {
                java.nio.file.Files.isSymbolicLink(path) ->
                    console.paint("SYMLINK", KiteConfigStyle.WARN) + " $display"
                java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ->
                    console.paint("found", KiteConfigStyle.PASS) + "   $display"
                java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ->
                    console.paint("OTHER", KiteConfigStyle.WARN) + "   $display"
                else -> console.paint("MISSING", KiteConfigStyle.FAIL) + " $display"
            }
        }.getOrElse { console.paint("ERROR   (${diagnosticExceptionSummary(it)})", KiteConfigStyle.FAIL) }
    }

    private fun logoBackgroundDescription(): String = when {
        runCatching { logoBackgroundColor.isPresent }.getOrElse { false } -> "color ${showSafely(logoBackgroundColor)}"
        runCatching { logoBackground.getOrElse(false) }.getOrElse { false } -> "PNG"
        else -> "[unset]"
    }

    private fun showSafely(property: Property<*>): String =
        runCatching { property.orNull?.toString()?.let(::diagnosticSafeText) ?: "[unset]" }
            .getOrElse { "[error: ${diagnosticExceptionSummary(it)}]" }
}

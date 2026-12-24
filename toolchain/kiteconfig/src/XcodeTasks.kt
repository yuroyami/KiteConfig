package io.github.yuroyami.kiteconfig.toolchain

import io.github.yuroyami.kiteconfig.core.KiteConfigException
import io.github.yuroyami.kiteconfig.core.KiteLog
import io.github.yuroyami.kiteconfig.core.PbxprojResult
import io.github.yuroyami.kiteconfig.core.applyTextRewritePlan
import io.github.yuroyami.kiteconfig.core.canonicalizeLocales
import io.github.yuroyami.kiteconfig.core.planTextChange
import io.github.yuroyami.kiteconfig.core.readUtf8SnapshotStrict
import io.github.yuroyami.kiteconfig.core.requireContainedPath
import io.github.yuroyami.kiteconfig.core.rewritePbxproj
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.TaskAction
import java.io.File

/**
 * The rewrite lock lives in `.kiteconfig/` of the module. The toolchain keeps one build folder
 * at the project root, so a `build/` folder inside a module would never be cleaned.
 */
internal const val LOCK_DIRECTORY = ".kiteconfig"

private object ConsoleLog : KiteLog {
    override fun lifecycle(message: String) = println(message)
    override fun info(message: String) = println(message)
}

/**
 * Writes the version, the build number, the bundle id and the locales into the Xcode project.
 *
 * The project root is a String, not a Path: every module with the plugin gets this task,
 * and the toolchain allows only one task to declare a given output path.
 */
@TaskAction(ExecutionAvoidance.Disabled)
fun syncXcodeProject(
    version: String,
    rebuild: Int,
    buildNumber: String?,
    appId: String?,
    iosBundleId: String?,
    locales: List<String>,
    xcodeProject: String?,
    targets: List<String>,
    projectRootDir: String,
) {
    val root = File(projectRootDir)
    val pbxproj = pbxprojFile(root, xcodeProject) ?: return
    val snapshot = readUtf8SnapshotStrict(pbxproj)
    val result = rewrite(snapshot.text, version, rebuild, buildNumber, appId, iosBundleId, locales, targets)
    val plan = planTextChange(root, pbxproj, result.text, "project.pbxproj", snapshot)
    if (plan == null) {
        println("[kiteconfig] ${pbxproj.path} is already in line.")
        return
    }
    applyTextRewritePlan(root, listOf(plan), backup = true, dryRun = false, logger = ConsoleLog, lockDirectoryPath = LOCK_DIRECTORY)
    // A sync can also only respell a value, for example add the quotes that Xcode writes.
    val written = (result.changedSettings + result.reformattedSettings).sorted().joinToString()
    println("[kiteconfig] Updated $written in ${pbxproj.path}.")
}

/** Fails when [syncXcodeProject] would change the Xcode project. It never writes. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkXcodeProject(
    version: String,
    rebuild: Int,
    buildNumber: String?,
    appId: String?,
    iosBundleId: String?,
    locales: List<String>,
    xcodeProject: String?,
    targets: List<String>,
    projectRootDir: String,
) {
    val root = File(projectRootDir)
    val pbxproj = pbxprojFile(root, xcodeProject) ?: return
    val original = readUtf8SnapshotStrict(pbxproj).text
    val result = rewrite(original, version, rebuild, buildNumber, appId, iosBundleId, locales, targets)
    // Only a value that differs fails. Xcode may spell the same value another way, with quotes or in another order.
    check(result.changedSettings.isEmpty()) {
        "${pbxproj.path} does not match plugins: kiteconfig. A sync would change " +
            "${result.changedSettings.sorted().joinToString()}. Run ./kotlin do kiteSyncIos and commit the file."
    }
    if (result.reformattedSettings.isNotEmpty()) {
        println(
            "[kiteconfig] ${pbxproj.path} matches. A sync would only respell " +
                "${result.reformattedSettings.sorted().joinToString()}.",
        )
    }
}

/** Runs shared code and words its failure for a `module.yaml` user. */
internal inline fun <T> inToolchainWords(block: () -> T): T = try {
    block()
} catch (failure: KiteConfigException) {
    throw IllegalArgumentException(failure.message.orEmpty().inToolchainWords(), failure)
} catch (failure: IllegalArgumentException) {
    // The shared code also uses `require`, for example for the buildConfig fields.
    throw IllegalArgumentException(failure.message.orEmpty().inToolchainWords(), failure)
}

/** The shared code names Gradle DSL in its messages. A `module.yaml` user needs the setting name. */
internal fun String.inToolchainWords(): String = this
    .replace("ios { xcodeTargets(...) }", "plugins: kiteconfig: ios: targets")
    .replace("kiteConfig { locales }", "plugins: kiteconfig: locales")
    .replace("kiteConfig { appName }", "plugins: kiteconfig: appName")
    .replace("kiteConfig { version }", "plugins: kiteconfig: version")
    .replace("kiteConfig { ios { version { buildNumber = \"...\" } } }", "plugins: kiteconfig: buildNumber")
    .replace("kiteConfig { buildConfig }", "plugins: kiteconfig: buildConfig")
    .replace("kiteConfig buildConfig field", "plugins: kiteconfig: buildConfig field")
    .replace("kiteConfig Apple marketing version", "plugins: kiteconfig: version")
    .replace("kiteConfig resolved Android applicationId", "plugins: kiteconfig: androidApplicationId")
    .replace("kiteConfig resolved Apple bundle identifier", "plugins: kiteconfig: iosBundleId")

/** The `project.pbxproj` of [xcodeProject], or null when no Xcode project is configured. */
private fun pbxprojFile(root: File, xcodeProject: String?): File? {
    if (xcodeProject == null) return null
    val file = root.resolve(xcodeProject).resolve("project.pbxproj")
    return requireContainedPath(root, file)
}

private fun rewrite(
    original: String,
    version: String,
    rebuild: Int,
    buildNumber: String?,
    appId: String?,
    iosBundleId: String?,
    locales: List<String>,
    targets: List<String>,
): PbxprojResult = inToolchainWords {
    require(targets.none(String::isBlank) && targets.distinct().size == targets.size) {
        "plugins: kiteconfig: ios: targets must hold unique names that are not blank."
    }
    // Every named target would get the same PRODUCT_BUNDLE_IDENTIFIER, and two apps cannot share one.
    require(targets.size <= 1) {
        "plugins: kiteconfig: ios: targets names ${targets.size} targets (${targets.joinToString()}), " +
            "but the plugin writes one bundle id. Name one application target."
    }
    val result = rewritePbxproj(
        original = original,
        marketingVersion = version.trim(),
        buildNumber = resolveBuildNumber(version, rebuild, buildNumber),
        appName = null,
        bundleId = iosIdOf(appId, iosBundleId),
        locales = canonicalizeLocales(locales).ifEmpty { null },
        targetNames = targets.toSet(),
    )
    check(result.errors.isEmpty()) {
        "The Xcode project cannot be updated:\n" + result.errors.joinToString("\n") { "  ${it.inToolchainWords()}" }
    }
    result.warnings.forEach { println("[kiteconfig] $it") }
    result
}

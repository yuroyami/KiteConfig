package io.github.yuroyami.kiteconfig.toolchain

import io.github.yuroyami.kiteconfig.core.KiteConfigException
import io.github.yuroyami.kiteconfig.core.canonicalizeLocales
import io.github.yuroyami.kiteconfig.core.generateBuildConfigSource
import io.github.yuroyami.kiteconfig.core.isValidKotlinIdentifier
import io.github.yuroyami.kiteconfig.core.kotlinStringLiteral
import io.github.yuroyami.kiteconfig.core.validateAndroidApplicationId
import io.github.yuroyami.kiteconfig.core.validateAppName
import io.github.yuroyami.kiteconfig.core.validateAppleBundleId
import io.github.yuroyami.kiteconfig.core.validateVersionName
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

/** The task name that the generated header points at. */
private const val TASK_NAME = "buildConfig@kiteconfig"

/** Writes `KiteBuildConfig` (or the configured name) into [outputDir]. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun generateBuildConfig(
    appName: String,
    version: String,
    rebuild: Int,
    buildNumber: String?,
    appId: String?,
    androidApplicationId: String?,
    iosBundleId: String?,
    locales: List<String>,
    buildConfig: BuildConfigSettings,
    @Output outputDir: Path,
) {
    outputDir.deleteRecursively()
    if (!buildConfig.enabled) return
    // Without identity the object holds only the extra fields, so no id and no version is resolved.
    val identity = buildConfig.includeIdentity
    if (identity) {
        // The same rules as the Gradle plugin. An id is checked against the rule of its own
        // platform only when the module sets it for that platform: appId alone can serve one
        // platform, and the plugin cannot see which platforms the module has.
        inToolchainWords {
            validateAppName(appName)
            validateVersionName(version.trim())
            androidApplicationId?.let(::validateAndroidApplicationId)
            iosBundleId?.let(::validateAppleBundleId)
        }
    }
    val source = generateBuildConfigSource(
        packageName = buildConfig.packageName,
        className = buildConfig.className,
        includeIdentity = identity,
        appName = if (identity) appName else "",
        versionName = if (identity) version.trim() else "",
        versionCode = if (identity) androidVersionCode(resolveBuildNumber(version, rebuild, buildNumber)) else 0,
        androidApplicationId = if (identity) androidIdOf(appId, androidApplicationId) else "",
        iosBundleId = if (identity) iosIdOf(appId, iosBundleId) else "",
        locales = if (identity) canonicalizeLocales(locales) else emptyList(),
        customFields = fieldLines(buildConfig.fields),
        regeneratedBy = TASK_NAME,
    )
    val directory = outputDir.resolve(buildConfig.packageName.replace('.', '/')).createDirectories()
    directory.resolve("${buildConfig.className}.kt").writeText(source)
}

/** Runs a check of the shared code and words its failure for a `module.yaml` user. */
private inline fun inToolchainWords(check: () -> Unit) {
    try {
        check()
    } catch (failure: KiteConfigException) {
        throw IllegalArgumentException(failure.message.orEmpty().inToolchainWords(), failure)
    }
}

/** The extra String fields in the line form that the shared generator reads. */
internal fun fieldLines(fields: Map<String, String>): List<String> = fields.map { (name, value) ->
    require(isValidKotlinIdentifier(name)) {
        "plugins: kiteconfig: buildConfig: fields has the name \"$name\", which is not a Kotlin identifier."
    }
    "$name: String = ${kotlinStringLiteral(value)}"
}

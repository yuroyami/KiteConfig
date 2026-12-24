package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import io.github.yuroyami.kiteconfig.core.iosSplashCatalogIdentity
import io.github.yuroyami.kiteconfig.core.iosSplashManifestFile
import io.github.yuroyami.kiteconfig.core.iosSplashOwnedPaths
import io.github.yuroyami.kiteconfig.core.mergeIosSplashLaunchScreen
import io.github.yuroyami.kiteconfig.core.parseIosSplashColor
import io.github.yuroyami.kiteconfig.core.planPodfileRewrite
import io.github.yuroyami.kiteconfig.core.planSwiftRewrite
import io.github.yuroyami.kiteconfig.core.readBoundedLogoPng
import io.github.yuroyami.kiteconfig.core.readUtf8SnapshotStrict
import io.github.yuroyami.kiteconfig.core.removeIosSplashLaunchScreen
import io.github.yuroyami.kiteconfig.core.renderIosSplashAssets
import java.io.File

/** What kiteApply would read, beyond the values the checks already have. */
internal data class KitePendingInputs(
    val operations: List<KiteOperation>,
    val context: KiteConfigDiagnosticContext,
    val splashColor: String?,
    val splashDarkColor: String?,
    val splashImage: File?,
    val splashDarkImage: File?,
    val iosAppDirectory: File?,
    val podfile: File?,
    val previousSharedModule: String?,
    val sharedModule: String?,
)

/** Reads the inputs of [pendingChanges] from the model, for the operations the plan has. */
internal fun resolvePendingInputs(
    ext: KiteConfigExtension,
    operations: List<KiteOperation>,
    context: KiteConfigDiagnosticContext,
) = KitePendingInputs(
    operations = operations,
    context = context,
    splashColor = ext.effectiveSplashColorFor(KitePlatform.IOS).orNull,
    splashDarkColor = ext.effectiveSplashDarkColorFor(KitePlatform.IOS).orNull,
    splashImage = ext.effectiveSplashImageFor(KitePlatform.IOS).orNull?.asFile,
    splashDarkImage = ext.effectiveSplashDarkImageFor(KitePlatform.IOS).orNull?.asFile,
    iosAppDirectory = ext.effectiveIosAppDirectory.orNull?.asFile,
    podfile = ext.effectiveIosPodfile.orNull?.asFile,
    previousSharedModule = ext.effectiveIosPreviousSharedModuleName.orNull,
    sharedModule = ext.effectiveIosSharedModuleName.orNull,
)

/**
 * The changes that kiteApply would still make, one line for each file or catalog. It writes nothing.
 *
 * It asks the same rewriters and ownership receipts as the tasks that write, so an empty list means
 * that an apply leaves the source tree as it is. A part that cannot be calculated says why.
 */
internal fun pendingChanges(inputs: KitePendingInputs): List<String> = buildList {
    val context = inputs.context
    val root = context.projectRootDir ?: return listOf("The project directory is not known.")
    fun part(label: String, calculate: () -> List<String>) {
        addAll(
            runCatching(calculate).getOrElse { listOf("$label: could not be calculated: ${diagnosticExceptionSummary(it)}") },
        )
    }

    if (inputs.operations.any { it == KiteOperation.IOS_PLIST || it == KiteOperation.IOS_SPLASH || it == KiteOperation.IOS_SPLASH_REMOVAL }) {
        part("Info.plist") { pendingPlistChange(inputs, root) }
    }
    if (KiteOperation.IOS_PROJECT in inputs.operations) part("Xcode project") { pendingXcodeChange(context, root) }
    if (KiteOperation.IOS_SHARED_MODULE in inputs.operations) part("Shared module") { pendingModuleRename(inputs, root) }
    if (KiteOperation.IOS_SPLASH in inputs.operations) part("iOS launch screen") { pendingSplashChange(inputs, root) }
    if (KiteOperation.IOS_SPLASH_REMOVAL in inputs.operations) {
        add("${catalogPath(context, root)}: remove the launch screen assets installed earlier")
    }
    if (KiteOperation.IOS_APP_ICON in inputs.operations) {
        part("iOS app icon") { pendingAppIcon(root, context.appiconsetDir, context.iosLogoInputFingerprint) }
    }
    if (KiteOperation.IOS_DEBUG_APP_ICON in inputs.operations) {
        part("iOS debug app icon") { pendingAppIcon(root, context.iosDebugAppiconsetDir, context.iosDebugLogoInputFingerprint) }
    }
    if (KiteOperation.IOS_DEBUG_APP_ICON_REMOVAL in inputs.operations) {
        add("${context.iosDebugAppiconsetDir?.let { displayProjectPath(root, it) } ?: "The debug app icon"}: remove the catalog installed earlier")
    }
    if (KiteOperation.ANDROID_LAUNCHER_ICON in inputs.operations) {
        context.androidResDirs.forEach { res ->
            part("Android launcher icons") {
                val problems = KiteConfigDiagnosticEngine.androidIconProblems(context, root, res)
                if (problems.isEmpty()) emptyList() else listOf("${displayProjectPath(root, res)}: install the launcher icons")
            }
        }
    }
    if (KiteOperation.ANDROID_LEGACY_ICONS in inputs.operations) {
        context.androidResDirs.filter(File::isDirectory).forEach { res ->
            part("Old launcher icons") {
                SyncAndroidLogoTask.collidingTemplateIcons(res).map { "${displayProjectPath(root, it)}: remove the old launcher icon" }
            }
        }
    }
}

private fun pendingPlistChange(inputs: KitePendingInputs, root: File): List<String> {
    val context = inputs.context
    val file = context.sourceInfoPlist()?.takeIf(File::isFile) ?: return emptyList()
    val source = readUtf8SnapshotStrict(file).text
    val managed = if (KiteOperation.IOS_PLIST in inputs.operations) {
        KiteConfigDiagnosticEngine.planInfoPlist(context, source)
    } else {
        null
    }
    managed?.errors?.takeIf { it.isNotEmpty() }?.let { error(it.joinToString("; ")) }
    val afterManaged = managed?.text ?: source
    val splash = when {
        KiteOperation.IOS_SPLASH in inputs.operations -> mergeIosSplashLaunchScreen(afterManaged)
        KiteOperation.IOS_SPLASH_REMOVAL in inputs.operations -> removeIosSplashLaunchScreen(afterManaged)
        else -> null
    }
    splash?.errors?.takeIf { it.isNotEmpty() }?.let { error(it.joinToString("; ")) }
    if ((splash?.text ?: afterManaged) == source) return emptyList()
    val inserted = managed?.inserted.orEmpty() + splash?.inserted.orEmpty()
    val replaced = managed?.overwritten.orEmpty() + splash?.overwritten.orEmpty()
    val parts = buildList {
        if (inserted.isNotEmpty()) add("insert ${inserted.joinToString()}")
        if (replaced.isNotEmpty()) add("replace ${replaced.joinToString()}")
    }
    return listOf("${displayProjectPath(root, file)}: ${parts.joinToString("; ").ifEmpty { "rewrite the managed keys" }}")
}

private fun pendingXcodeChange(context: KiteConfigDiagnosticContext, root: File): List<String> {
    val file = context.pbxprojFile?.takeIf(File::isFile) ?: return emptyList()
    val source = readUtf8SnapshotStrict(file).text
    val result = KiteConfigDiagnosticEngine.planPbxproj(context, source)
    if (result.errors.isNotEmpty()) error(result.errors.joinToString("; "))
    if (result.text == source) return emptyList()
    val parts = buildList {
        if (result.changedSettings.isNotEmpty()) add("change ${result.changedSettings.sorted().joinToString()}")
    }
    return listOf("${displayProjectPath(root, file)}: ${parts.joinToString("; ").ifEmpty { "rewrite the project file" }}")
}

private fun pendingModuleRename(inputs: KitePendingInputs, root: File): List<String> {
    val from = inputs.previousSharedModule ?: return emptyList()
    val to = inputs.sharedModule ?: return emptyList()
    if (from == to) return emptyList()
    return buildList {
        inputs.podfile?.takeIf(File::isFile)?.let { podfile ->
            val source = readUtf8SnapshotStrict(podfile).text
            if (planPodfileRewrite(source, from, to).text != source) {
                add("${displayProjectPath(root, podfile)}: rename the pod $from to $to")
            }
        }
        inputs.iosAppDirectory?.takeIf(File::isDirectory)?.let { directory ->
            discoverIosSwiftFiles(directory.toPath()).map { it.toFile() }.forEach { swift ->
                val source = readUtf8SnapshotStrict(swift).text
                if (planSwiftRewrite(source, from, to).text != source) {
                    add("${displayProjectPath(root, swift)}: import $to in place of $from")
                }
            }
        }
    }
}

private fun pendingSplashChange(inputs: KitePendingInputs, root: File): List<String> {
    val assets = inputs.context.appiconsetDir?.parentFile ?: return emptyList()
    val rendered = renderIosSplashAssets(
        color = parseIosSplashColor(checkNotNull(inputs.splashColor) { "The launch screen has no color." }, "splash { backgroundColor }"),
        darkColor = inputs.splashDarkColor?.let { parseIosSplashColor(it, "splash { dark { backgroundColor } }") },
        image = readBoundedLogoPng(checkNotNull(inputs.splashImage) { "The launch screen has no image." }, "splash { image }"),
        darkImage = inputs.splashDarkImage?.let { readBoundedLogoPng(it, "splash { dark { image } }") },
    )
    val identity = iosSplashCatalogIdentity(root, assets)
    val receiptProblems = OwnedOutputSafety.inspectInstalledFiles(
        installationRoot = assets,
        manifestFile = iosSplashManifestFile(assets, identity),
        projectRoot = root,
        owner = identity,
        expectedRelativePaths = rendered.keys.toList(),
        expectedInputFingerprint = null,
    )
    val outOfDate = rendered.any { (path, bytes) ->
        val installed = assets.resolve(path)
        !installed.isFile || !installed.readBytes().contentEquals(bytes)
    }
    // A dark image from an earlier apply is taken out when the build script no longer sets one.
    val staleDark = iosSplashOwnedPaths(assets, withDarkImage = true)
        .any { it.isFile && it.relativeTo(assets).invariantSeparatorsPath !in rendered.keys }
    return if (receiptProblems.isEmpty() && !outOfDate && !staleDark) {
        emptyList()
    } else {
        listOf("${displayProjectPath(root, assets)}: install the launch screen color and image")
    }
}

private fun pendingAppIcon(root: File, catalog: File?, fingerprint: String?): List<String> {
    if (catalog == null) return emptyList()
    val problems = KiteConfigDiagnosticEngine.appIconProblems(root, catalog, fingerprint)
    return if (problems.isEmpty()) emptyList() else listOf("${displayProjectPath(root, catalog)}: install the app icon")
}

private fun catalogPath(context: KiteConfigDiagnosticContext, root: File): String =
    context.appiconsetDir?.parentFile?.let { displayProjectPath(root, it) } ?: "The asset catalog"

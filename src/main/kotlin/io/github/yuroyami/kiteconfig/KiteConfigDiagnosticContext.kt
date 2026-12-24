package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.iosAppIconCatalogName
import io.github.yuroyami.kiteconfig.core.iosDeploymentTargetFrom
import io.github.yuroyami.kiteconfig.core.iosIconInputFingerprintForFiles
import io.github.yuroyami.kiteconfig.core.logoInputFingerprintForFiles
import java.io.File

/**
 * Immutable input to the read-only diagnostic engine.
 *
 * To give a rule one more value, add a field here and read it in [resolveDiagnosticInputs].
 */
internal data class KiteConfigDiagnosticContext(
    /**
     * Everything the model and project validators refused.
     *
     * The same layer an ordinary build runs, so the strict check can no longer
     * pass a configuration the build rejects.
     */
    val modelFindings: List<String> = emptyList(),

    // What each platform receives, read from the same providers as the tasks that write it.
    val android: KiteDeliveredValues = KiteDeliveredValues(),
    val ios: KiteDeliveredValues = KiteDeliveredValues(),
    val desktop: KiteDeliveredValues = KiteDeliveredValues(),

    val projectRootDir: File? = null,
    /** The root build script, where a finding without a file of its own points in SARIF. */
    val buildFile: File? = null,

    // Android
    val androidApplicationProjects: List<String> = emptyList(),
    val detectedAndroidApplicationProjects: List<String> = emptyList(),
    /** True when a value is on its way to one Android application, so several of them are ambiguous. */
    val androidSelectionNeeded: Boolean = false,
    val androidManifestFiles: List<File> = emptyList(),
    /** False when no Android application exists, so kiteApply installs no launcher icon. */
    val androidAppFound: Boolean = true,
    val androidResDirs: List<File> = emptyList(),
    val filterAndroidResources: Boolean = false,
    val hasVersionCodeOverride: Boolean = false,
    /** Later versions that do not get a higher versionCode, each with its code. Only for a scheme of your own. */
    val versionCodeDrops: List<String> = emptyList(),
    val androidEmitMonochrome: Boolean = false,
    val androidLogoInputFingerprint: String? = null,
    val splashThemeSet: Boolean = false,

    // iOS
    val syncIos: Boolean = false,
    val sanitizeIosProject: Boolean = false,
    val usesNonExemptEncryption: Boolean? = null,
    val proMotion120Hz: Boolean? = null,
    val iosTargetNames: List<String> = emptyList(),
    val infoPlistFile: File? = null,
    /** True when the build script sets ios { infoPlist { path } }. A missing default file is no error. */
    val infoPlistExplicit: Boolean = true,
    val pbxprojFile: File? = null,
    /** True when the build script sets ios { pbxproj }. A missing default file is no error. */
    val pbxprojExplicit: Boolean = true,
    val appiconsetDir: File? = null,
    /** False when neither an Xcode project nor an asset catalog exists, so kiteApply installs no icon. */
    val iosAppFound: Boolean = true,
    val iosLogoInputFingerprint: String? = null,
    val iosDeploymentTarget: String? = null,
    val iosDebugConfigurations: List<String> = emptyList(),
    val iosDebugBundleId: String? = null,
    val iosDebugAppName: String? = null,
    val iosDebugAppIconName: String? = null,
    val propagateIosDebugLogo: Boolean = false,
    val iosDebugAppiconsetDir: File? = null,
    val iosDebugLogoInputFingerprint: String? = null,

    // Desktop
    val desktopEnabled: Boolean = false,
    val desktopApplicationProjects: List<String> = emptyList(),
    val detectedDesktopApplicationProjects: List<String> = emptyList(),
    /** The installer formats the desktop applications build, or null when they could not be read. */
    val desktopFormats: Set<String>? = null,
    /** The name from the kiteConfig block. */
    val desktopLinuxPackageName: String? = null,
    /** The Linux names the desktop applications have in their own Compose block. */
    val desktopModuleLinuxPackageNames: List<String> = emptyList(),
    val desktopDeriveUpgradeUuid: Boolean = false,
    /** The identifier the Windows upgrade code comes from. */
    val desktopUpgradeUuidSeed: String? = null,

    // The toolchain and how changes are applied
    val agpOnClasspath: Boolean = false,
    val agpRequired: Boolean = false,
    val activeAgpVersion: String? = null,
    val kgpOnClasspath: Boolean = false,
    val kgpRequired: Boolean = false,
    val activeKgpVersion: String? = null,
    val composeOnClasspath: Boolean = false,
    val composeRequired: Boolean = false,
    val activeComposeVersion: String? = null,
    val versionGuardsIgnored: Boolean = false,
    val autoRewrites: Boolean = false,
) {
    /** True when a desktop application exists to receive a value, detected or named by the build script. */
    val hasDesktopApplication: Boolean
        get() = desktopApplicationProjects.isNotEmpty() || detectedDesktopApplicationProjects.isNotEmpty()

    /** The plist that Xcode reads, found the same way as in the apply tasks. */
    fun sourceInfoPlist(): File? = infoPlistFile?.let {
        chooseIosInfoPlist(it, infoPlistExplicit, pbxprojFile, iosTargetNames).file
    }
}

/** The projects of this build, sorted by what they apply. Taken once every project is evaluated. */
internal data class KiteProjectCensus(
    val androidApplications: List<String> = emptyList(),
    val androidProjects: List<String> = emptyList(),
    val kmpProjects: List<String> = emptyList(),
    val kotlinJvmProjects: List<String> = emptyList(),
    val composeProjects: List<String> = emptyList(),
    val desktopApplications: List<String> = emptyList(),
    val desktopFormats: Set<String>? = null,
    val desktopLinuxPackageNames: List<String> = emptyList(),
    val kmpAndroidProjectsWithoutComponents: List<String> = emptyList(),
    val androidProjectsWithoutSharedClassloader: List<String> = emptyList(),
    val kmpProjectsWithoutSharedClassloader: List<String> = emptyList(),
    /** The directories of the Android applications that receive values. */
    val androidAppDirectories: List<File> = emptyList(),
    /** The directories that receive launcher icons. */
    val androidIconDirectories: List<File> = emptyList(),
)

/** The peer plugins KiteConfig can see, and the version of each. */
internal data class KitePeerPlugins(
    val agpOnClasspath: Boolean,
    val agpVersion: String?,
    val kgpOnClasspath: Boolean,
    val kgpVersion: String?,
    val composeOnClasspath: Boolean,
    val composeVersion: String?,
)

/** The resolved context, plus one finding for each value that could not be resolved. */
internal data class KiteConfigDiagnosticInputs(
    val context: KiteConfigDiagnosticContext,
    val resolutionFindings: List<KiteConfigDiagnostic> = emptyList(),
)

/** Reads values that may throw, and turns a failure into a finding with its own id. */
private class DiagnosticValueReader {
    val findings = mutableListOf<KiteConfigDiagnostic>()

    fun <T> resolve(id: String, name: String, fallback: T, value: () -> T): T =
        runCatching(value).getOrElse { failure ->
            val detail = "Could not resolve $name: ${diagnosticExceptionSummary(failure)}"
            // One broken shared value fails once for each platform. Say it once.
            if (findings.none { it.id == id && it.detail == detail }) {
                findings += KiteConfigDiagnostic(
                    id,
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Configuration provider '$name'",
                    detail,
                    "Fix the provider or DSL value so it can be resolved during task execution.",
                )
            }
            fallback
        }

    fun delivered(ext: KiteConfigExtension, p: KitePlatform) = KiteDeliveredValues(
        appName = resolve<String?>("KTCNFG902", "appName", null) { ext.deliveredAppName(p).orNull },
        appId = resolve<String?>("KTCNFG922", "appId", null) { ext.deliveredAppId(p).orNull },
        version = resolve<String?>("KTCNFG904", "version", null) { ext.deliveredVersion(p).orNull },
        // A number that cannot be derived is reported by KTCNFG050 and KTCNFG100.
        buildNumber = runCatching {
            if (p == KitePlatform.ANDROID) {
                ext.deliveredBuildNumber(p).orNull?.let { androidVersionCodeFrom(it).toString() }
            } else {
                ext.deliveredBuildNumber(p).orNull
            }
        }.getOrNull(),
        locales = resolve("KTCNFG907", "locales { tags }", emptyList()) {
            val wanted = ext.localesFlowsTo(p).get() ||
                (p == KitePlatform.ANDROID && ext.effectiveFilterAndroidResources.get())
            if (wanted) ext.effectiveLocalesFor(p).getOrElse(emptyList()) else emptyList()
        },
        logo = resolve("KTCNFG917", "logo { }", false) { ext.logoFlowsTo(p).get() },
        splash = resolve("KTCNFG960", "splash { }", false) { ext.splashFlowsTo(p).get() },
    )
}

/**
 * Reads every value the checks need, straight from the model.
 *
 * This never throws. A value that cannot be read gets a safe fallback and a finding, so one
 * broken provider does not hide the rest of the report.
 */
internal fun resolveDiagnosticInputs(
    ext: KiteConfigExtension,
    projectRootDir: File,
    buildFile: File,
    census: KiteProjectCensus,
    plugins: KitePeerPlugins,
    modelFindings: () -> List<String>,
): KiteConfigDiagnosticInputs {
    val reader = DiagnosticValueReader()
    val context = with(reader) {
        KiteConfigDiagnosticContext(
            modelFindings = resolve("KTCNFG968", "model validation", emptyList(), modelFindings),
            android = delivered(ext, KitePlatform.ANDROID),
            ios = delivered(ext, KitePlatform.IOS),
            desktop = delivered(ext, KitePlatform.DESKTOP),
            projectRootDir = projectRootDir,
            buildFile = buildFile,

            androidApplicationProjects = resolve("KTCNFG932", "modules { androidApps }", emptyList()) {
                ext.effectiveAndroidApps.get()
            },
            detectedAndroidApplicationProjects = census.androidApplications,
            androidSelectionNeeded = needsAndroidApplicationSelection(ext, ::safely),
            androidManifestFiles = census.androidAppDirectories.map { it.resolve("src/main/AndroidManifest.xml") },
            androidAppFound = runCatching { ext.androidAppFound.getOrElse(true) }.getOrDefault(true),
            androidResDirs = census.androidIconDirectories.map { it.resolve("src/main/res") },
            filterAndroidResources = resolve("KTCNFG938", "android { locales { filterResources } }", false) {
                ext.effectiveFilterAndroidResources.get()
            },
            hasVersionCodeOverride = resolve("KTCNFG905", "android { version { buildNumber } }", false) {
                ext.effectiveHasExplicitVersionCode.get()
            },
            versionCodeDrops = runCatching { versionCodeDrops(ext) }.getOrDefault(emptyList()),
            androidEmitMonochrome = resolve("KTCNFG927", "android { compileSdk }", false) {
                ext.android.compileSdk.map { it >= 33 }.getOrElse(false)
            },
            androidLogoInputFingerprint = resolve<String?>("KTCNFG930", "the Android logo inputs", null) {
                if (!ext.effectiveAndroidLogoInstall.get()) {
                    null
                } else {
                    logoInputFingerprintForFiles(
                        rendererVersion = SyncAndroidLogoTask.RENDERER_FINGERPRINT_VERSION,
                        foreground = ext.effectiveLogoForegroundFor(KitePlatform.ANDROID).get().asFile,
                        background = ext.effectiveLogoBackgroundImageFor(KitePlatform.ANDROID).orNull,
                        backgroundColor = ext.effectiveLogoBackgroundColorFor(KitePlatform.ANDROID).orNull,
                        parameters = mapOf(
                            "emitMonochrome" to (ext.android.compileSdk.orNull?.let { it >= 33 } == true).toString(),
                            "safeZoneRatio" to ext.effectiveLogoSafeZone.get().toString(),
                        ),
                        overlay = ext.effectiveLogoOverlayFor(KitePlatform.ANDROID).orNull?.asFile,
                    )
                }
            },
            splashThemeSet = resolve("KTCNFG964", "android { splash { theme } }", false) {
                ext.effectiveSplashAndroidTheme.isPresent
            },

            syncIos = resolve("KTCNFG908", "skip and only", false) { ext.effectiveSyncIos.get() },
            sanitizeIosProject = resolve("KTCNFG918", "ios { infoPlist { } }", false) {
                ext.effectiveSanitizeIosProject.get()
            },
            usesNonExemptEncryption = resolve<Boolean?>("KTCNFG923", "ios { infoPlist { nonExemptEncryption } }", null) {
                ext.effectiveNonExemptEncryption.orNull
            },
            proMotion120Hz = resolve<Boolean?>("KTCNFG924", "ios { infoPlist { proMotion } }", null) {
                ext.effectiveProMotion.orNull
            },
            iosTargetNames = resolve("KTCNFG909", "ios { xcodeTargets }", emptyList()) { ext.effectiveIosTargets.get() },
            infoPlistFile = resolve<File?>("KTCNFG911", "ios { infoPlist { path } }", null) {
                ext.effectiveIosInfoPlist.orNull?.asFile
            },
            infoPlistExplicit = runCatching { ext.effectiveIosInfoPlistExplicit.get() }.getOrDefault(true),
            pbxprojFile = resolve<File?>("KTCNFG912", "ios { pbxproj }", null) { ext.effectiveIosPbxproj.orNull?.asFile },
            pbxprojExplicit = runCatching { ext.effectiveIosPbxprojExplicit.get() }.getOrDefault(true),
            appiconsetDir = resolve<File?>("KTCNFG913", "ios { appIconDirectory }", null) {
                ext.effectiveIosAppIconDirectory.orNull?.asFile
            },
            iosAppFound = runCatching { ext.iosAppFound.getOrElse(true) }.getOrDefault(true),
            iosLogoInputFingerprint = resolve<String?>("KTCNFG931", "the iOS logo inputs", null) {
                if (!ext.effectiveIosLogoInstall.get()) {
                    null
                } else {
                    iosIconInputFingerprintForFiles(
                        foreground = ext.effectiveLogoForegroundFor(KitePlatform.IOS).get().asFile,
                        background = ext.effectiveLogoBackgroundImageFor(KitePlatform.IOS).orNull,
                        backgroundColor = ext.effectiveLogoBackgroundColorFor(KitePlatform.IOS).orNull,
                        overlay = ext.effectiveLogoOverlayFor(KitePlatform.IOS).orNull?.asFile,
                        foregroundScale = ext.effectiveLogoScaleFor(KitePlatform.IOS).orNull,
                    )
                }
            },
            // Read from the Xcode project, which already states it. A second copy in
            // kiteConfig { } could only ever disagree with the first.
            iosDeploymentTarget = runCatching {
                ext.effectiveIosPbxproj.orNull?.asFile?.takeIf(File::isFile)
                    ?.let { iosDeploymentTargetFrom(it.readText(), ext.effectiveIosTargets.get().toSet()) }
            }.getOrNull(),
            // The debug values the Xcode rewrite and the debug catalog installer use,
            // so the doctor expects exactly what kiteApplyIos writes.
            iosDebugConfigurations = resolve("KTCNFG969", "ios { debug { configurations } }", emptyList()) {
                ext.effectiveIosDebugConfigurations.get()
            },
            iosDebugBundleId = resolve<String?>("KTCNFG970", "debug { appId }", null) {
                if (ext.debugAppIdFlowsTo(KitePlatform.IOS).get()) ext.effectiveDebugAppIdFor(KitePlatform.IOS).orNull else null
            },
            iosDebugAppName = resolve<String?>("KTCNFG971", "debug { appName }", null) {
                if (ext.debugAppNameFlowsTo(KitePlatform.IOS).get()) ext.effectiveDebugAppNameFor(KitePlatform.IOS).orNull else null
            },
            iosDebugAppIconName = resolve<String?>("KTCNFG972", "the debug AppIcon name", null) {
                if (ext.debugLogoFlowsTo(KitePlatform.IOS).get()) {
                    ext.iosDebugAppIconDirectory.orNull?.let { iosAppIconCatalogName(it.asFile.name) }
                } else {
                    null
                }
            },
            propagateIosDebugLogo = resolve("KTCNFG973", "debug { logo }", false) {
                ext.debugLogoFlowsTo(KitePlatform.IOS).get()
            },
            iosDebugAppiconsetDir = resolve<File?>("KTCNFG974", "the debug appiconset", null) {
                ext.iosDebugAppIconDirectory.orNull?.asFile
            },
            iosDebugLogoInputFingerprint = resolve<String?>("KTCNFG975", "the iOS debug logo inputs", null) {
                if (!ext.debugLogoFlowsTo(KitePlatform.IOS).get()) {
                    null
                } else {
                    iosIconInputFingerprintForFiles(
                        foreground = ext.effectiveDebugLogoForegroundFor(KitePlatform.IOS).get().asFile,
                        background = ext.effectiveDebugLogoBackgroundImageFor(KitePlatform.IOS).orNull,
                        backgroundColor = ext.effectiveDebugLogoBackgroundColorFor(KitePlatform.IOS).orNull,
                        overlay = ext.effectiveDebugLogoOverlayFor(KitePlatform.IOS).orNull?.asFile,
                        foregroundScale = ext.effectiveDebugLogoScaleFor(KitePlatform.IOS).orNull,
                    )
                }
            },

            desktopEnabled = resolve("KTCNFG941", "skip and only", false) { ext.effectiveDesktopEnabled.get() },
            desktopApplicationProjects = resolve("KTCNFG946", "modules { desktopApps }", emptyList()) {
                ext.effectiveDesktopApps.get()
            },
            detectedDesktopApplicationProjects = census.desktopApplications,
            desktopFormats = census.desktopFormats,
            desktopLinuxPackageName = resolve<String?>("KTCNFG950", "desktop { linuxPackageName }", null) {
                ext.desktop.linuxPackageName.orNull
            },
            desktopModuleLinuxPackageNames = census.desktopLinuxPackageNames,
            desktopDeriveUpgradeUuid = resolve("KTCNFG951", "desktop { deriveUpgradeUuid }", false) {
                ext.desktop.deriveUpgradeUuid.getOrElse(false)
            },
            // A broken identifier is reported by KTCNFG922.
            desktopUpgradeUuidSeed = runCatching { ext.upgradeUuidSeed.orNull }.getOrNull(),

            agpOnClasspath = plugins.agpOnClasspath,
            agpRequired = needsAndroidIntegration(ext, census, ::safely),
            activeAgpVersion = plugins.agpVersion,
            kgpOnClasspath = plugins.kgpOnClasspath,
            kgpRequired = needsKgpIntegration(ext, census, ::safely),
            activeKgpVersion = plugins.kgpVersion,
            composeOnClasspath = plugins.composeOnClasspath,
            composeRequired = census.composeProjects.isNotEmpty() && safely { ext.effectiveDesktopEnabled.get() },
            activeComposeVersion = plugins.composeVersion,
            versionGuardsIgnored = resolve("KTCNFG966", "ignoreVersionGuards", false) {
                ext.effectiveIgnoreVersionGuards.get()
            },
            autoRewrites = resolve("KTCNFG967", "autoApply", false) {
                ext.effectiveAutoRewriteLogo.get() || ext.effectiveAutoRewriteXcode.get()
            },
        )
    }
    return KiteConfigDiagnosticInputs(context, reader.findings.toList())
}

/** The answer of [question], or false when a provider behind it fails. */
internal fun safely(question: () -> Boolean): Boolean = runCatching(question).getOrDefault(false)

/*
 * The questions below decide whether a peer plugin matters to this build. An ordinary build asks
 * them as they are, so a broken value stops it. A report passes `safely` as [ask], so one broken
 * value does not hide the others.
 */

/** True when a value is on its way into an Android application module. */
internal fun needsAndroidApplicationSelection(
    ext: KiteConfigExtension,
    ask: (() -> Boolean) -> Boolean = { it() },
): Boolean =
    ext.androidAppValueGates.any(ask)

/** True when a value has to go through the Android Gradle plugin. */
internal fun needsAndroidIntegration(
    ext: KiteConfigExtension,
    census: KiteProjectCensus,
    ask: (() -> Boolean) -> Boolean = { it() },
): Boolean = census.androidProjects.isNotEmpty() && ext.androidIntegrationGates.any(ask)

/** True when a value has to go through the Kotlin Gradle plugin. */
internal fun needsKgpIntegration(
    ext: KiteConfigExtension,
    census: KiteProjectCensus,
    ask: (() -> Boolean) -> Boolean = { it() },
): Boolean =
    ask { ext.effectiveNativeOptInsEnabled.get() } ||
        ask { ext.effectiveIoWorkerEnabled.get() } ||
        ask { ext.effectiveBuildConfigEnabled.get() } ||
        ((census.kmpProjects.isNotEmpty() || census.kotlinJvmProjects.isNotEmpty()) && ask { ext.anyJvmValueDeclared })

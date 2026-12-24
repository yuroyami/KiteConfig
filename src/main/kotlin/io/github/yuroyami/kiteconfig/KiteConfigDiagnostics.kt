package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import io.github.yuroyami.kiteconfig.core.PbxConfigurationOverride
import io.github.yuroyami.kiteconfig.core.PbxprojResult
import io.github.yuroyami.kiteconfig.core.PlistSanitizeResult
import io.github.yuroyami.kiteconfig.core.canonicalizeLocales
import io.github.yuroyami.kiteconfig.core.deriveLinuxPackageName
import io.github.yuroyami.kiteconfig.core.deriveUpgradeUuid
import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import io.github.yuroyami.kiteconfig.core.hardenedXmlBuilder
import io.github.yuroyami.kiteconfig.core.iosAppIconCatalogName
import io.github.yuroyami.kiteconfig.core.mergeIosSplashLaunchScreen
import io.github.yuroyami.kiteconfig.core.parkedRewriteOriginal
import io.github.yuroyami.kiteconfig.core.readUtf8SnapshotStrict
import io.github.yuroyami.kiteconfig.core.rewritePbxproj
import io.github.yuroyami.kiteconfig.core.validateAppleBundleId
import io.github.yuroyami.kiteconfig.core.validateDesktopPackageVersion
import io.github.yuroyami.kiteconfig.core.validateLinuxPackageName
import io.github.yuroyami.kiteconfig.core.validateUniversalAppIconDeploymentTarget
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader

/** Stable severity used by human- and machine-readable kiteconfig diagnostic reports. */
internal enum class KiteConfigDiagnosticSeverity {
    PASS,
    SKIPPED,
    WARNING,
    ERROR,
}

/**
 * One internal diagnostic finding. [id] is a stable report contract intended for
 * CI suppressions and IDE integrations; it must not be derived from prose.
 */
internal data class KiteConfigDiagnostic(
    val id: String,
    val severity: KiteConfigDiagnosticSeverity,
    val title: String,
    val detail: String,
    val remediation: String? = null,
    val location: String? = null,
    val expected: String? = null,
    val actual: String? = null,
)

private const val NO_ANDROID_APP_FOR_ICONS = "No Android application exists, so kiteApply installs no launcher icon."

/** Pure orchestration around guarded filesystem reads and fail-closed parsers. */
internal object KiteConfigDiagnosticEngine {

    fun evaluate(context: KiteConfigDiagnosticContext): List<KiteConfigDiagnostic> = buildList {
        diagnoseModel(context)
        diagnoseAndroidApplicationSelection(context)
        diagnoseIosTargetSelection(context)
        diagnoseIosAppName(context)
        diagnoseAndroidManifest(context)
        diagnoseAndroidLauncherIconReferences(context)
        diagnoseInfoPlist(context)
        diagnosePbxproj(context)
        diagnoseAndroidIcons(context)
        diagnoseLocales(context)
        diagnoseVersion(context)
        diagnoseKgp(context)
        diagnosePluginCompatibility(context)
        diagnoseDesktop(context)
        diagnoseSplash(context)
    }

    /**
     * KTCNFG100: whatever the model validator refused.
     *
     * An ordinary build stops on the first of these. Reporting them here is what
     * makes kiteCheck agree with the build instead of having its own opinion.
     */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseModel(context: KiteConfigDiagnosticContext) {
        if (context.modelFindings.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG100",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Model validation",
                    "The configuration satisfies every rule an ordinary build checks.",
                ),
            )
            return
        }
        context.modelFindings.forEach { finding ->
            add(
                diagnostic(
                    "KTCNFG100",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Model validation",
                    finding,
                    "An ordinary build stops here too.",
                ),
            )
        }
    }

    /** Reports a launch screen that the app cannot show, because no plist refers to it. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseIosSplashPlist(context: KiteConfigDiagnosticContext): Boolean {
        val plist = context.sourceInfoPlist() ?: return false
        if (!plist.exists()) {
            // Without an Xcode project there is no iOS app that could show a splash.
            if (context.pbxprojFile?.isFile != true) return false
            add(
                diagnostic(
                    "KTCNFG090",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Splash screen",
                    missingInfoPlistMessage(plist, listOf("splash { enabled }")),
                    "Add the plist, or turn the splash off for iOS with ios { splash { enabled = false } }.",
                    location = plist.path,
                ),
            )
            return true
        }
        val merged = runCatching { mergeIosSplashLaunchScreen(readUtf8SnapshotStrict(plist).text) }.getOrNull()
        if (merged?.text == null) return false
        add(
            diagnostic(
                "KTCNFG090",
                KiteConfigDiagnosticSeverity.ERROR,
                "Splash screen",
                "The iOS splash is on, but UILaunchScreen in Info.plist does not refer to it yet.",
                "Run kiteApplyIos.",
                location = plist.path,
            ),
        )
        return true
    }

    /** KTCNFG090-095: splash delivery, its two Android prerequisites, and when changes are applied. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseSplash(context: KiteConfigDiagnosticContext) {
        if (!context.android.splash && !context.desktop.splash && !context.ios.splash) {
            add(
                diagnostic("KTCNFG090", KiteConfigDiagnosticSeverity.SKIPPED, "Splash screen", "splash { } is not enabled."),
            )
        } else if (!context.ios.splash || !diagnoseIosSplashPlist(context)) {
            fun state(on: Boolean) = if (on) "on" else "off"
            add(
                diagnostic(
                    "KTCNFG090",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Splash screen",
                    "android=${state(context.android.splash)}, desktop=${state(context.desktop.splash)}, " +
                        "ios=${state(context.ios.splash)}",
                ),
            )
        }
        if (context.android.splash && !context.splashThemeSet) {
            add(
                diagnostic(
                    "KTCNFG091",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Splash Android theme",
                    "splash { } flows to Android, but android { splash { theme } } is not set.",
                    "Set it to your app theme name, for example android { splash { theme = \"AppTheme\" } }.",
                ),
            )
        }
        if (context.android.splash) diagnoseSplashTheme(context)
        if (context.autoRewrites) {
            add(
                diagnostic(
                    "KTCNFG094",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Automatic application",
                    "autoApply is on: ordinary builds apply the configured source changes. A checkout that has " +
                        "not been applied yet builds dirty once. Turn it off to apply only when you run kiteApply.",
                ),
            )
        }
        // Xcode reads project.pbxproj, Info.plist and the asset catalog when it
        // starts. Gradle runs inside that build, so what it writes is read by the
        // build after it. Nobody discovers this on their own from a passing build.
        // This is advice, not a defect, so it never stops a strict check.
        if (context.syncIos && context.pbxprojFile?.isFile == true) {
            add(
                diagnostic(
                    "KTCNFG095",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Xcode-driven builds",
                    if (context.autoRewrites) {
                        "A build you start from Xcode applies the iOS changes while it is already running, " +
                            "so they show up in the next Xcode build, not this one. Sync Gradle in Android " +
                            "Studio or IntelliJ first, or run ./gradlew kiteApplyIos."
                    } else {
                        "autoApply is off, so a build you start from Xcode changes no iOS file at all. " +
                            "Run ./gradlew kiteApplyIos before you build from Xcode."
                    },
                ),
            )
        }
        if (context.ios.splash && !context.autoRewrites) {
            add(
                diagnostic(
                    "KTCNFG093",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Splash iOS delivery",
                    "The iOS launch screen is enabled, and automatic application is off.",
                    "Run kiteApply when you want it written, or set autoApply = true.",
                ),
            )
        }
    }

    /** Reads the theme from the same manifests as KTCNFG001 to 003. A broken manifest is reported there. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseSplashTheme(context: KiteConfigDiagnosticContext) {
        val overridden = context.androidManifestFiles.mapNotNull { manifest ->
            val declared = manifestText(context, manifest)?.let(::androidManifestApplicationTheme)
            if (declared == null || declared == "\${kiteSplashTheme}" || declared == "@style/$ANDROID_SPLASH_STYLE") {
                null
            } else {
                manifest to declared
            }
        }
        overridden.forEach { (manifest, declared) ->
            add(
                diagnostic(
                    "KTCNFG092",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Splash theme",
                    "The manifest sets android:theme=\"$declared\" on <application>, and the " +
                        "generated splash theme replaces it in the built app.",
                    "Remove the android:theme line, or turn the splash off for Android with " +
                        "android { splash { enabled = false } }.",
                    location = manifest.path,
                    expected = "@style/$ANDROID_SPLASH_STYLE",
                    actual = declared,
                ),
            )
        }
        if (overridden.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG092",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Splash theme",
                    "The generated splash theme reaches <application> through the manifest overlay.",
                ),
            )
        }
    }

    private fun manifestText(context: KiteConfigDiagnosticContext, manifest: File): String? = runCatching {
        val root = context.projectRootDir ?: return null
        if (!OwnedOutputSafety.projectPathExists(manifest, root, "Android manifest")) return null
        val bytes = OwnedOutputSafety.readProjectFileBounded(manifest, root, MAX_DIAGNOSTIC_TEXT_BYTES, "Android manifest")
        String(bytes, StandardCharsets.UTF_8)
    }.getOrNull()

    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktop(context: KiteConfigDiagnosticContext) {
        diagnoseDesktopIdentity(context)
        diagnoseDesktopIcons(context)
        diagnoseComposeCompatibility(context)
        diagnoseDesktopApplicationSelection(context)
        diagnoseDesktopBundleId(context)
        diagnoseDesktopPackageVersion(context)
        diagnoseDesktopLinuxPackageName(context)
        diagnoseWindowsUpgradeCode(context)
    }

    /** Why no desktop value is written, or null when a desktop application receives them. */
    private fun noDesktopReason(context: KiteConfigDiagnosticContext): String? = when {
        !context.desktopEnabled -> "Desktop is not a selected platform."
        !context.hasDesktopApplication -> "No Compose Desktop application was found."
        else -> null
    }

    /** What gets written to Compose Desktop. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopIdentity(context: KiteConfigDiagnosticContext) {
        noDesktopReason(context)?.let { reason ->
            add(diagnostic("KTCNFG080", KiteConfigDiagnosticSeverity.SKIPPED, "Desktop identity propagation", reason))
            return
        }
        val propagated = buildList {
            if (context.desktop.appName != null) add("packageName from appName")
            if (context.desktop.version != null) add("packageVersion and macOS build number from version")
            if (context.desktop.appId != null) add("macOS.bundleID from appId")
        }
        if (propagated.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG080",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Desktop identity propagation",
                    "Desktop is selected, but no appName, version, or appId reaches it, so no identity value " +
                        "is written to Compose Desktop.",
                    "Set appName, version, and appId at the kiteConfig { } root or in desktop { }, or use skip(desktop).",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG080",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Desktop identity propagation",
                    "KiteConfig writes to Compose Desktop: ${propagated.joinToString("; ")}.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopIcons(context: KiteConfigDiagnosticContext) {
        val off = noDesktopReason(context)
            ?: "No logo { } art reaches desktop, so icon generation is off.".takeIf { !context.desktop.logo }
        if (off != null) {
            add(diagnostic("KTCNFG081", KiteConfigDiagnosticSeverity.SKIPPED, "Desktop app icons", off))
        } else {
            add(
                diagnostic(
                    "KTCNFG081",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Desktop app icons",
                    "Desktop icon generation is enabled from the configured logo { } art.",
                ),
            )
        }
    }

    /** Mirrors KTCNFG061/KTCNFG062: a soft diagnostic for the same classpath and version gate. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseComposeCompatibility(context: KiteConfigDiagnosticContext) {
        when {
            !context.composeRequired -> add(
                diagnostic(
                    "KTCNFG082",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Compose Gradle plugin compatibility",
                    "No detected Compose Desktop project needs an enabled typed Compose integration.",
                ),
            )
            !context.composeOnClasspath -> add(
                diagnostic(
                    "KTCNFG082",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Compose Gradle plugin compatibility",
                    "Compose types are not visible to kiteconfig, so the active version cannot be verified.",
                    "Declare org.jetbrains.compose with apply false in the root plugins block.",
                ),
            )
            context.activeComposeVersion == null -> add(
                diagnostic(
                    "KTCNFG082",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Compose Gradle plugin compatibility",
                    "Could not determine the active Compose Gradle plugin version.",
                    "Use a Compose release in the supported range 1.11.0 through 1.14.x.",
                    expected = "1.11.0..1.14.x",
                ),
            )
            !isSupportedComposeVersion(context.activeComposeVersion) -> add(
                diagnostic(
                    "KTCNFG082",
                    if (context.versionGuardsIgnored) KiteConfigDiagnosticSeverity.WARNING else KiteConfigDiagnosticSeverity.ERROR,
                    "Compose Gradle plugin compatibility",
                    "Active Compose Gradle plugin ${context.activeComposeVersion} is unsupported." +
                        if (context.versionGuardsIgnored) " ignoreVersionGuards keeps it active." else "",
                    "Use a Compose release in the supported range 1.11.0 through 1.14.x.",
                    expected = "1.11.0..1.14.x",
                    actual = context.activeComposeVersion,
                ),
            )
            else -> add(
                diagnostic(
                    "KTCNFG082",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Compose Gradle plugin compatibility",
                    "Active Compose Gradle plugin ${context.activeComposeVersion} is supported.",
                ),
            )
        }
    }

    /** Mirrors KTCNFG070 (Android application selection) for `modules { desktopApps }`. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopApplicationSelection(context: KiteConfigDiagnosticContext) {
        if (!context.desktopEnabled) {
            add(diagnostic("KTCNFG083", KiteConfigDiagnosticSeverity.SKIPPED, "Desktop application selection", "Desktop is not a selected platform."))
            return
        }
        val selected = context.desktopApplicationProjects
        if (selected.isEmpty()) {
            val detected = context.detectedDesktopApplicationProjects.distinct().sorted()
            if (detected.size > 1) {
                add(
                    diagnostic(
                        "KTCNFG083",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "Desktop application selection",
                        "Multiple Compose Desktop application projects are eligible for active identity values: " +
                            "${detected.joinToString()}; no explicit modules { desktopApps } selector is configured.",
                        "Select every intended application explicitly with unique absolute Gradle project paths.",
                    ),
                )
            } else {
                add(
                    diagnostic(
                        "KTCNFG083",
                        KiteConfigDiagnosticSeverity.SKIPPED,
                        "Desktop application selection",
                        "No explicit modules { desktopApps } selector is configured; " +
                            if (detected.size == 1) {
                                "the sole detected application is unambiguous."
                            } else {
                                "no Compose Desktop application was detected."
                            },
                    ),
                )
            }
            return
        }
        val invalid = selected.filter { selector ->
            runCatching { validateGradleProjectPath(selector, "modules { desktopApps }") }.isFailure
        }
        val duplicates = selected.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.sorted()
        val unknown = selected.asSequence()
            .filterNot(invalid::contains)
            .filterNot(context.detectedDesktopApplicationProjects.toSet()::contains)
            .distinct()
            .sorted()
            .toList()
        val problems = buildList {
            if (invalid.isNotEmpty()) {
                add("invalid absolute Gradle project path(s): ${invalid.distinct().joinToString { renderSelector(it) }}")
            }
            if (duplicates.isNotEmpty()) {
                add("duplicate selector(s): ${duplicates.joinToString { renderSelector(it) }}")
            }
            if (unknown.isNotEmpty()) {
                add(
                    "selector(s) do not identify a detected Compose Desktop application: " +
                        unknown.joinToString { renderSelector(it) },
                )
            }
        }
        if (problems.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG083",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Desktop application selection",
                    "Every explicit Compose Desktop application selector resolves exactly: ${selected.joinToString()}.",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG083",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Desktop application selection",
                    problems.joinToString("; "),
                    "Use unique absolute Gradle paths for projects that apply org.jetbrains.compose and configure " +
                        "a desktop application (for example :desktopApp).",
                ),
            )
        }
    }

    /** The bundle ID gets the same treatment as version: checked before Compose sees it. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopBundleId(context: KiteConfigDiagnosticContext) {
        val raw = context.desktop.appId
        val off = noDesktopReason(context)
        if (off != null || raw == null) {
            add(
                diagnostic(
                    "KTCNFG084",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Desktop bundle identifier",
                    off ?: "No appId reaches desktop.",
                ),
            )
            return
        }
        runCatching { validateAppleBundleId(raw) }.fold(
            onSuccess = { value ->
                add(
                    diagnostic(
                        "KTCNFG084",
                        KiteConfigDiagnosticSeverity.PASS,
                        "Desktop bundle identifier",
                        "Resolved desktop bundle identifier \"$value\" is valid reverse-DNS.",
                    ),
                )
            },
            onFailure = { failure ->
                add(
                    diagnostic(
                        "KTCNFG084",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "Desktop bundle identifier",
                        diagnosticExceptionSummary(failure),
                        "Use reverse-DNS segments containing letters, digits, or hyphens, for appId and " +
                            "desktop { appId { suffix } } together.",
                        actual = diagnosticSafeText(raw, 255),
                    ),
                )
            },
        )
    }

    /**
     * Windows is the only real failure mode, and only when Msi or Exe is an
     * enabled target format. When the formats cannot be read, a version over the
     * cap is a warning, so kiteCheck does not fail CI over a format the project
     * may never enable.
     */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopPackageVersion(context: KiteConfigDiagnosticContext) {
        val version = context.desktop.version
        val off = noDesktopReason(context)
        if (off != null || version == null) {
            add(
                diagnostic(
                    "KTCNFG085",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Desktop package version",
                    off ?: "No version reaches desktop.",
                ),
            )
            return
        }
        // No pre-filter here: a present-but-unparseable component (non-numeric or
        // Int-overflowing) must reach validateDesktopPackageVersion and be reported, the
        // same as an over-cap component. It only defaults an ABSENT component to 0.
        runCatching { validateDesktopPackageVersion(version, setOf("Msi", "Exe")) }.fold(
            onSuccess = {
                add(
                    diagnostic(
                        "KTCNFG085",
                        KiteConfigDiagnosticSeverity.PASS,
                        "Desktop package version",
                        "\"$version\" satisfies the Windows MSI/EXE numeric limits (255, 255, 65535).",
                    ),
                )
            },
            onFailure = { failure ->
                add(
                    formatFinding(
                        context,
                        formats = setOf("Msi", "Exe"),
                        id = "KTCNFG085",
                        title = "Desktop package version",
                        detail = diagnosticExceptionSummary(failure),
                        remediation = "Lower the version component, or remove Msi and Exe from targetFormats.",
                    ),
                )
            },
        )
    }

    /**
     * A problem that only matters to some installer [formats]: an error when the project builds one of
     * them, no problem when it builds none, and a warning when the formats could not be read.
     */
    private fun formatFinding(
        context: KiteConfigDiagnosticContext,
        formats: Set<String>,
        id: String,
        title: String,
        detail: String,
        remediation: String,
    ): KiteConfigDiagnostic {
        val names = formats.joinToString(" and ")
        val enabled = context.desktopFormats
        return when {
            enabled == null -> diagnostic(
                id,
                KiteConfigDiagnosticSeverity.WARNING,
                title,
                detail,
                "This only fails a build that enables $names, and the target formats could not be read here. $remediation",
            )
            enabled.any(formats::contains) -> diagnostic(id, KiteConfigDiagnosticSeverity.ERROR, title, detail, remediation)
            else -> diagnostic(
                id,
                KiteConfigDiagnosticSeverity.PASS,
                title,
                "Not used: no desktop application builds $names. It would not work there: $detail",
            )
        }
    }

    /** The Linux package name, by the rule of the tool that builds the .deb file. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseDesktopLinuxPackageName(context: KiteConfigDiagnosticContext) {
        // A name in the Compose block of the module wins over the kiteConfig block.
        val explicit = context.desktopModuleLinuxPackageNames.firstOrNull { runCatching { validateLinuxPackageName(it) }.isFailure }
            ?: context.desktopModuleLinuxPackageNames.firstOrNull()
            ?: context.desktopLinuxPackageName
        val appName = context.desktop.appName
        val off = noDesktopReason(context)
        if (off != null || (explicit == null && appName == null)) {
            add(
                diagnostic(
                    "KTCNFG086",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Desktop Linux package name",
                    off ?: "No appName reaches desktop.",
                ),
            )
            return
        }
        fun problem(formats: Set<String>, failure: Throwable) = add(
            formatFinding(
                context,
                formats = formats,
                id = "KTCNFG086",
                title = "Desktop Linux package name",
                detail = diagnosticExceptionSummary(failure),
                remediation = "Set desktop { linuxPackageName } to a legal name.",
            ),
        )
        val name = explicit ?: runCatching { deriveLinuxPackageName(appName.orEmpty()) }.getOrElse { failure ->
            problem(setOf("Deb", "Rpm"), failure)
            return
        }
        runCatching { validateLinuxPackageName(name) }.fold(
            onSuccess = {
                add(
                    diagnostic(
                        "KTCNFG086",
                        KiteConfigDiagnosticSeverity.PASS,
                        "Desktop Linux package name",
                        if (explicit != null) {
                            "The Linux package name is \"$name\", which jpackage accepts."
                        } else {
                            "appName derives to the package name \"$name\" when Deb or Rpm is enabled."
                        },
                    ),
                )
            },
            // jpackage lets the name of an .rpm file be freer.
            onFailure = { failure -> problem(setOf("Deb"), failure) },
        )
    }

    /** kiteDoctor always prints the resolved UUID, whether derived or not, so it can be checked before release. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseWindowsUpgradeCode(context: KiteConfigDiagnosticContext) {
        val appId = context.desktop.appId
        val off = noDesktopReason(context)
        when {
            off != null -> add(
                diagnostic("KTCNFG087", KiteConfigDiagnosticSeverity.SKIPPED, "Windows upgrade code", off),
            )
            !context.desktopDeriveUpgradeUuid -> add(
                diagnostic(
                    "KTCNFG087",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Windows upgrade code",
                    "desktop { deriveUpgradeUuid } is disabled (the default); jpackage derives an upgrade code " +
                        "from the app name unless windows.upgradeUuid is set explicitly, and that code changes " +
                        "if the app is renamed.",
                ),
            )
            appId == null -> add(
                diagnostic(
                    "KTCNFG087",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Windows upgrade code",
                    "desktop { deriveUpgradeUuid } is enabled, but no appId reaches desktop.",
                ),
            )
            else -> add(
                diagnostic(
                    "KTCNFG087",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Windows upgrade code",
                    "appId derives to Windows upgradeUuid ${deriveUpgradeUuid(context.desktopUpgradeUuidSeed ?: appId)}. " +
                        "An upgradeUuid already set on the module always wins.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidApplicationSelection(
        context: KiteConfigDiagnosticContext,
    ) {
        val selected = context.androidApplicationProjects
        if (selected.isEmpty()) {
            val detected = context.detectedAndroidApplicationProjects.distinct().sorted()
            val needsSelection = context.androidSelectionNeeded || context.android.logo
            if (needsSelection && detected.size > 1) {
                add(
                    diagnostic(
                        "KTCNFG070",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "Android application selection",
                        "Multiple Android application projects are eligible for active app-scoped values: " +
                            "${detected.joinToString()}; no explicit modules { androidApps } selector is configured.",
                        "Select every intended application explicitly with unique absolute Gradle project paths.",
                    ),
                )
            } else {
                add(
                    diagnostic(
                        "KTCNFG070",
                        KiteConfigDiagnosticSeverity.SKIPPED,
                        "Android application selection",
                        "No explicit modules { androidApps } selector is configured; " +
                            if (detected.size == 1) {
                                "the sole detected application is unambiguous."
                            } else {
                                "no active app-scoped value requires disambiguation."
                            },
                    ),
                )
            }
            return
        }

        val invalid = selected.filter { selector ->
            runCatching { validateGradleProjectPath(selector, "modules { androidApps }") }.isFailure
        }
        val duplicates = selected.groupingBy { it }.eachCount()
            .filterValues { it > 1 }
            .keys
            .sorted()
        val unknown = selected.asSequence()
            .filterNot(invalid::contains)
            .filterNot(context.detectedAndroidApplicationProjects.toSet()::contains)
            .distinct()
            .sorted()
            .toList()
        val problems = buildList {
            if (invalid.isNotEmpty()) {
                add("invalid absolute Gradle project path(s): ${invalid.distinct().joinToString { renderSelector(it) }}")
            }
            if (duplicates.isNotEmpty()) {
                add("duplicate selector(s): ${duplicates.joinToString { renderSelector(it) }}")
            }
            if (unknown.isNotEmpty()) {
                add(
                    "selector(s) do not identify a project applying com.android.application: " +
                        unknown.joinToString { renderSelector(it) },
                )
            }
            if (selected.distinct().size > 1 && context.android.appId != null) {
                add("one application identifier cannot be assigned to multiple Android applications")
            }
            if (selected.distinct().size > 1 && context.android.logo) {
                add("logo installation and legacy-logo cleanup require at most one effective Android application")
            }
        }
        if (problems.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG070",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Android application selection",
                    "Every explicit Android application selector resolves exactly: ${selected.joinToString()}.",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG070",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android application selection",
                    problems.joinToString("; "),
                    "Use unique absolute Gradle paths for projects that apply com.android.application (for example :app).",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseIosTargetSelection(context: KiteConfigDiagnosticContext) {
        if (!context.syncIos) {
            add(
                diagnostic(
                    "KTCNFG071",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "iOS target selection",
                    "iOS source synchronization is disabled.",
                ),
            )
            return
        }
        val selected = context.iosTargetNames
        if (selected.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG071",
                    KiteConfigDiagnosticSeverity.PASS,
                    "iOS target selection",
                    "No explicit target is configured; pbxproj inspection will require exactly one application target.",
                ),
            )
            return
        }

        val invalid = selected.filter { it.isBlank() || it.any(Char::isISOControl) }
        val duplicates = selected.groupingBy { it }.eachCount()
            .filterValues { it > 1 }
            .keys
            .sorted()
        val problems = buildList {
            if (invalid.isNotEmpty()) {
                add("blank or control-bearing target name(s): ${invalid.distinct().joinToString { renderSelector(it) }}")
            }
            if (duplicates.isNotEmpty()) {
                add("duplicate target name(s): ${duplicates.joinToString { renderSelector(it) }}")
            }
            if (selected.distinct().size > 1 && context.ios.appId != null) {
                add("one propagated bundle identifier cannot be assigned to multiple iOS application targets")
            }
        }
        if (problems.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG071",
                    KiteConfigDiagnosticSeverity.PASS,
                    "iOS target selection",
                    "Every explicit iOS target name is unique and non-blank: ${selected.joinToString()}.",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG071",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "iOS target selection",
                    problems.joinToString("; "),
                    "Use unique, non-blank Xcode application target names without control characters.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseIosAppName(context: KiteConfigDiagnosticContext) {
        val name = context.ios.appName
        when {
            !context.syncIos || name == null -> add(
                diagnostic(
                    "KTCNFG012",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Apple bundle name",
                    "No appName reaches iOS.",
                ),
            )
            name.length >= 16 -> add(
                diagnostic(
                    "KTCNFG012",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Apple bundle name",
                    "appName has ${name.length} characters; Apple recommends CFBundleName contain fewer than 16.",
                    "Set a shorter name for iOS with ios { appName }, or use a shorter shared appName.",
                ),
            )
            else -> add(
                diagnostic(
                    "KTCNFG012",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Apple bundle name",
                    "appName fits Apple's recommended CFBundleName length.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidManifest(context: KiteConfigDiagnosticContext) {
        if (context.android.appName == null) {
            add(diagnostic("KTCNFG001", KiteConfigDiagnosticSeverity.SKIPPED, "Android manifest", "No appName reaches Android."))
            return
        }
        val manifests = context.androidManifestFiles
        if (manifests.isEmpty()) {
            add(diagnostic("KTCNFG001", KiteConfigDiagnosticSeverity.SKIPPED, "Android manifest", "No Android application was found."))
            return
        }
        manifests.forEach { manifest -> diagnoseAndroidManifestFile(context, manifest) }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidManifestFile(
        context: KiteConfigDiagnosticContext,
        manifest: File,
    ) {
        val manifestExists = safeExists(context, manifest, "KTCNFG001", "Android manifest") ?: return
        if (!manifestExists) {
            add(
                diagnostic(
                    "KTCNFG001",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Android manifest",
                    "Manifest not found at ${context.shortPath(manifest)}, so the app label cannot be checked.",
                    "Point the Android application selection at a project with src/main/AndroidManifest.xml.",
                ),
            )
            return
        }
        val text = safeRead(context, manifest, "KTCNFG002", "Android manifest") ?: return
        val label = runCatching { androidApplicationAttributes(text).label }.getOrElse { failure ->
            add(ioFailure("KTCNFG002", "Android manifest", manifest, failure))
            return
        }
        if (label.isEmpty() || label == "\${appName}") {
            add(
                diagnostic(
                    "KTCNFG002",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Android manifest",
                    "appName reaches <application> through the manifest overlay.",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG002",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Android manifest",
                    "The manifest sets android:label=\"$label\" on <application>, and appName " +
                        "replaces it in the built app.",
                    "Remove the android:label line, or stop appName from reaching Android with " +
                        "android { appName { enabled = false } }.",
                    location = manifest.path,
                    expected = context.android.appName,
                    actual = label,
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidLauncherIconReferences(
        context: KiteConfigDiagnosticContext,
    ) {
        if (!context.android.logo) {
            add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Android launcher icon references",
                    "No logo reaches Android.",
                ),
            )
            return
        }
        if (!context.androidAppFound) {
            add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Android launcher icon references",
                    NO_ANDROID_APP_FOR_ICONS,
                ),
            )
            return
        }
        val manifests = context.androidManifestFiles
        if (manifests.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android launcher icon references",
                    "No selected Android application manifest is available, so installed launcher resources cannot be proven reachable.",
                    "Select one Android application and point its main manifest at @mipmap/ic_launcher.",
                ),
            )
            return
        }
        manifests.forEach { manifest -> diagnoseAndroidLauncherIconManifest(context, manifest) }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidLauncherIconManifest(
        context: KiteConfigDiagnosticContext,
        manifest: File,
    ) {
        val exists = safeExists(context, manifest, "KTCNFG003", "Android launcher icon references") ?: return
        if (!exists) {
            add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android launcher icon references",
                    "Manifest not found at ${context.shortPath(manifest)}; installed launcher resources cannot be consumed.",
                    "Create/select the application manifest and reference @mipmap/ic_launcher.",
                    location = manifest.path,
                ),
            )
            return
        }
        val text = safeRead(context, manifest, "KTCNFG003", "Android launcher icon references") ?: return
        val attributes = runCatching { androidApplicationAttributes(text) }.getOrElse { failure ->
            add(ioFailure("KTCNFG003", "Android launcher icon references", manifest, failure))
            return
        }
        // The build adds an icon attribute that no manifest of the module names.
        val icon = attributes.icon.ifEmpty { if (namedInModule(manifest, "android:icon")) "" else ANDROID_LAUNCHER_ICON_REFERENCE }
        val roundIcon = attributes.roundIcon
            .ifEmpty { if (namedInModule(manifest, "android:roundIcon")) "" else ANDROID_ROUND_ICON_REFERENCE }
        val wrongIcon = icon != ANDROID_LAUNCHER_ICON_REFERENCE
        val wrongRoundIcon = roundIcon.isNotEmpty() && roundIcon != ANDROID_ROUND_ICON_REFERENCE
        when {
            wrongIcon || wrongRoundIcon -> add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android launcher icon references",
                    "The selected <application> does not consume the launcher resources installed by kiteconfig.",
                    "Set android:icon=\"$ANDROID_LAUNCHER_ICON_REFERENCE\" and, when roundIcon is present, " +
                        "android:roundIcon=\"$ANDROID_ROUND_ICON_REFERENCE\".",
                    location = manifest.path,
                    expected = "$ANDROID_LAUNCHER_ICON_REFERENCE; $ANDROID_ROUND_ICON_REFERENCE",
                    actual = diagnosticSafeText("${icon.ifEmpty { "<unset>" }}; ${roundIcon.ifEmpty { "<unset>" }}"),
                ),
            )
            roundIcon.isEmpty() -> add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Android launcher icon references",
                    "android:icon consumes the generated launcher icon, but android:roundIcon is unset.",
                    "Set android:roundIcon=\"$ANDROID_ROUND_ICON_REFERENCE\" to consume the generated round asset on launchers that support it.",
                    location = manifest.path,
                ),
            )
            else -> add(
                diagnostic(
                    "KTCNFG003",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Android launcher icon references",
                    "The built application uses both generated launcher icon resources.",
                    location = manifest.path,
                ),
            )
        }
    }

    /** Whether any source set beside [manifest] names [attribute]. The build then leaves it alone. */
    private fun namedInModule(manifest: File, attribute: String): Boolean =
        manifest.parentFile?.parentFile?.listFiles().orEmpty()
            .map { it.resolve(manifest.name) }
            .filter(File::isFile)
            .any { runCatching { attribute in it.readText() }.getOrDefault(true) }

    /** Reports a missing [file] whose original lies hidden beside it, because an older version was stopped there. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseParkedOriginal(
        context: KiteConfigDiagnosticContext,
        file: File,
        code: String,
        title: String,
    ): Boolean {
        val parked = runCatching { parkedRewriteOriginal(file) }.getOrNull() ?: return false
        add(
            diagnostic(
                code,
                KiteConfigDiagnosticSeverity.ERROR,
                title,
                "${context.shortPath(file)} is missing. An earlier run was stopped while it replaced the file, " +
                    "and the original is at ${context.shortPath(parked)}.",
                "Run kiteApplyIos to put it back, or rename that file yourself.",
                location = parked.path,
            ),
        )
        return true
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseInfoPlist(context: KiteConfigDiagnosticContext) {
        if (!context.syncIos || !context.sanitizeIosProject) {
            add(diagnostic("KTCNFG010", KiteConfigDiagnosticSeverity.SKIPPED, "iOS Info.plist", "Source-plist sanitization is disabled."))
            return
        }
        val plist = context.sourceInfoPlist() ?: return
        val plistExists = safeExists(context, plist, "KTCNFG010", "iOS Info.plist") ?: return
        if (!plistExists && diagnoseParkedOriginal(context, plist, "KTCNFG010", "iOS Info.plist")) return
        if (!plistExists && !context.infoPlistExplicit) {
            // A project that generates its plist has no source file. kiteApply skips it too.
            add(
                diagnostic(
                    "KTCNFG010",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "iOS Info.plist",
                    "No source Info.plist at the default path ${context.shortPath(plist)}, so no plist key is checked.",
                    location = plist.path,
                ),
            )
            return
        }
        if (!plistExists) {
            add(
                diagnostic(
                    "KTCNFG010",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "iOS Info.plist",
                    "Configured source Info.plist does not exist at ${context.shortPath(plist)}.",
                    "Correct ios { infoPlist { path } }. A project that generates its plist needs no source file: kiteApply skips it.",
                    location = plist.path,
                ),
            )
            return
        }
        val text = safeRead(context, plist, "KTCNFG011", "iOS Info.plist") ?: return
        val result = planInfoPlist(context, text)
        when {
            result == null ->
                add(diagnostic("KTCNFG011", KiteConfigDiagnosticSeverity.SKIPPED, "iOS Info.plist", "No source-plist key is configured for verification."))

            result.errors.isNotEmpty() -> add(
                diagnostic(
                    "KTCNFG011",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "iOS Info.plist",
                    result.errors.joinToString("; "),
                    "Correct the plist structure.",
                    location = plist.path,
                ),
            )

            result.text != null -> {
                val changes = buildList {
                    if (result.inserted.isNotEmpty()) {
                        add("insert ${result.inserted.joinToString()}")
                    }
                    if (result.overwritten.isNotEmpty()) {
                        add("overwrite ${result.overwritten.joinToString()}")
                    }
                    addAll(result.warnings)
                }
                add(
                    diagnostic(
                        "KTCNFG011",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "iOS Info.plist",
                        "The source plist does not carry the configured values; kiteApplyIos would ${changes.joinToString("; ")}.",
                        "Review the plan with kitePlan, then run kiteApplyIos.",
                        location = plist.path,
                    ),
                )
            }

            else -> add(
                diagnostic(
                    "KTCNFG011",
                    KiteConfigDiagnosticSeverity.PASS,
                    "iOS Info.plist",
                    "Every configured source-plist reference is structurally correct.",
                ),
            )
        }
    }

    /**
     * What kiteApplyIos would do to the managed keys of the source plist, or null when no key is managed.
     *
     * A managed key always takes the configured value, so there is no conflict to report.
     */
    fun planInfoPlist(context: KiteConfigDiagnosticContext, text: String): PlistSanitizeResult? {
        val facts = IosPlistFacts(
            appName = context.ios.appName != null,
            marketingVersion = context.ios.version != null,
            buildNumber = context.ios.buildNumber != null,
            locales = canonicalIosLocales(context),
            usesNonExemptEncryption = context.usesNonExemptEncryption,
            proMotion120Hz = context.proMotion120Hz,
        )
        return if (facts.isEmpty) null else facts.applyTo(text)
    }

    /** The iOS tags as the apply task writes them. An illegal tag is reported by KTCNFG040. */
    private fun canonicalIosLocales(context: KiteConfigDiagnosticContext): List<String> =
        runCatching { canonicalizeLocales(context.ios.locales) }.getOrDefault(emptyList())

    /** What kiteApplyIos would do to the Xcode project. Throws when the project cannot be rewritten at all. */
    fun planPbxproj(context: KiteConfigDiagnosticContext, source: String): PbxprojResult = rewritePbxproj(
        original = source,
        marketingVersion = context.ios.version,
        buildNumber = context.ios.buildNumber,
        appName = context.ios.appName,
        bundleId = context.ios.appId,
        locales = canonicalIosLocales(context).takeIf { it.isNotEmpty() },
        targetNames = context.iosTargetNames.toSet(),
        appIconName = context.appiconsetDir?.takeIf { context.ios.logo }
            ?.let { runCatching { iosAppIconCatalogName(it.name) }.getOrNull() },
        configurationOverrides = debugConfigurationOverrides(context),
    )

    private fun MutableList<KiteConfigDiagnostic>.diagnosePbxproj(context: KiteConfigDiagnosticContext) {
        if (!context.syncIos) {
            add(diagnostic("KTCNFG020", KiteConfigDiagnosticSeverity.SKIPPED, "iOS project", "iOS source synchronization is disabled."))
            return
        }
        if (context.ios.logo) diagnoseAppIconSelection(context)
        val pbxproj = context.pbxprojFile
        if (pbxproj != null && validIosTargetNames(context.iosTargetNames)) {
            val pbxprojExists = safeExists(context, pbxproj, "KTCNFG020", "iOS pbxproj")
            if (pbxprojExists == false && diagnoseParkedOriginal(context, pbxproj, "KTCNFG020", "iOS pbxproj")) {
                // Reported. The checks below need the file.
            } else if (pbxprojExists == false && !context.pbxprojExplicit) {
                // A project without an Xcode tree has no settings to check. kiteApply skips it too.
                add(
                    diagnostic(
                        "KTCNFG020",
                        KiteConfigDiagnosticSeverity.SKIPPED,
                        "iOS pbxproj",
                        "No Xcode project at the default path ${context.shortPath(pbxproj)}, so no build setting is checked.",
                    ),
                )
            } else if (pbxprojExists == false) {
                add(
                    diagnostic(
                        "KTCNFG020",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "iOS pbxproj",
                        "Project file not found at ${context.shortPath(pbxproj)}.",
                        "Correct ios { pbxproj }, or exclude iOS with skip(ios).",
                    ),
                )
            } else if (pbxprojExists == true) {
                val text = safeRead(context, pbxproj, "KTCNFG021", "iOS pbxproj")
                val result = text?.let { source ->
                    runCatching {
                        planPbxproj(context, source)
                    }.getOrElse { failure ->
                        add(ioFailure("KTCNFG021", "iOS pbxproj", pbxproj, failure))
                        null
                    }
                }
                if (result != null) {
                    when {
                        result.errors.isNotEmpty() -> add(
                            diagnostic(
                                "KTCNFG021",
                                KiteConfigDiagnosticSeverity.ERROR,
                                "iOS pbxproj target scope and values",
                                result.errors.joinToString("; "),
                                "Select every intended application target explicitly; malformed or ambiguous projects are never rewritten globally.",
                                location = pbxproj.path,
                            ),
                        )
                        // The same value spelled another way, like "Jetzy" and Jetzy, is not drift.
                        result.changedSettings.isNotEmpty() -> add(
                            diagnostic(
                                "KTCNFG021",
                                KiteConfigDiagnosticSeverity.ERROR,
                                "iOS pbxproj configuration drift",
                                "Configured setting(s) differ: ${result.changedSettings.sorted().joinToString()}.",
                                "Review the bounded dry-run diff, then run kiteApplyIos explicitly.",
                                location = pbxproj.path,
                            ),
                        )
                        else -> {
                            val aligned = if (result.selectedTargets.isEmpty()) {
                                "No target-scoped setting is configured; project-level metadata is aligned."
                            } else {
                                "Selected application target(s) are structurally valid and aligned: " +
                                    result.selectedTargets.joinToString() + "."
                            }
                            add(
                                diagnostic(
                                    "KTCNFG021",
                                    KiteConfigDiagnosticSeverity.PASS,
                                    "iOS pbxproj target scope and values",
                                    aligned,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (!context.ios.logo) {
            add(diagnostic("KTCNFG022", KiteConfigDiagnosticSeverity.SKIPPED, "iOS app icon set", "No logo reaches iOS."))
            add(diagnostic("KTCNFG025", KiteConfigDiagnosticSeverity.SKIPPED, "iOS debug app icon set", "No debug icon reaches iOS."))
            return
        }
        if (!context.iosAppFound) {
            val reason = "There is no Xcode project and no asset catalog, so kiteApply installs no icon."
            add(diagnostic("KTCNFG022", KiteConfigDiagnosticSeverity.SKIPPED, "iOS app icon set", reason))
            add(diagnostic("KTCNFG025", KiteConfigDiagnosticSeverity.SKIPPED, "iOS debug app icon set", reason))
            return
        }
        val deploymentTarget = context.iosDeploymentTarget
        val deploymentFailure = deploymentTarget?.let {
            runCatching { validateUniversalAppIconDeploymentTarget(it) }.exceptionOrNull()
        }
        add(
            when {
                // The project is the only source now, so a project that does not say
                // is a fact to report, not a value somebody forgot to type.
                deploymentTarget == null -> diagnostic(
                    "KTCNFG023",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Universal AppIcon compatibility",
                    "The Xcode project does not state IPHONEOS_DEPLOYMENT_TARGET, so Xcode's own default applies.",
                )
                deploymentFailure == null -> diagnostic(
                    "KTCNFG023",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Universal AppIcon compatibility",
                    "The Xcode project targets iOS $deploymentTarget, which runs the single-size AppIcon catalog.",
                )
                else -> diagnostic(
                    "KTCNFG023",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Universal AppIcon compatibility",
                    diagnosticExceptionSummary(deploymentFailure),
                    "Raise the target's iOS deployment target to 12.0 or newer in Xcode, and build the " +
                        "asset catalog with Xcode 14 or newer.",
                )
            },
        )
        diagnoseAppIconCatalog(context, "KTCNFG022", "iOS app icon set", context.appiconsetDir, context.iosLogoInputFingerprint)
        if (!context.propagateIosDebugLogo) {
            add(diagnostic("KTCNFG025", KiteConfigDiagnosticSeverity.SKIPPED, "iOS debug app icon set", "No debug icon reaches iOS."))
        } else {
            diagnoseAppIconCatalog(
                context,
                "KTCNFG025",
                "iOS debug app icon set",
                context.iosDebugAppiconsetDir,
                context.iosDebugLogoInputFingerprint,
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAppIconSelection(context: KiteConfigDiagnosticContext) {
        val catalog = context.appiconsetDir
        if (catalog == null) {
            add(
                diagnostic(
                    "KTCNFG024",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Xcode AppIcon selection",
                    "A logo reaches iOS, but ios { appIconDirectory } is unset.",
                    "Configure a named .appiconset directory and select that catalog in every application configuration.",
                ),
            )
            return
        }
        runCatching { iosAppIconCatalogName(catalog.name) }.fold(
            onSuccess = { name ->
                add(
                    diagnostic(
                        "KTCNFG024",
                        KiteConfigDiagnosticSeverity.PASS,
                        "Xcode AppIcon selection",
                        "The configured catalog maps to ASSETCATALOG_COMPILER_APPICON_NAME=$name; selected-target alignment is checked with KTCNFG021.",
                    ),
                )
            },
            onFailure = { failure ->
                add(
                    diagnostic(
                        "KTCNFG024",
                        KiteConfigDiagnosticSeverity.ERROR,
                        "Xcode AppIcon selection",
                        diagnosticExceptionSummary(failure),
                        "Point ios { appIconDirectory } at a named .appiconset directory.",
                    ),
                )
            },
        )
    }

    /** The same overrides the installer applies, so the doctor and the apply agree on each configuration. */
    private fun debugConfigurationOverrides(context: KiteConfigDiagnosticContext): Map<String, PbxConfigurationOverride> {
        val override = PbxConfigurationOverride(
            appName = context.iosDebugAppName.takeIf { context.ios.appName != null },
            bundleId = context.iosDebugBundleId.takeIf { context.ios.appId != null },
            appIconName = context.iosDebugAppIconName.takeIf { context.ios.logo && context.propagateIosDebugLogo },
        )
        if (override == PbxConfigurationOverride()) return emptyMap()
        return context.iosDebugConfigurations.associateWith { override }
    }

    /** Receipt inspection shared by the release and the debug AppIcon catalogs. */
    private fun MutableList<KiteConfigDiagnostic>.diagnoseAppIconCatalog(
        context: KiteConfigDiagnosticContext,
        id: String,
        title: String,
        icons: File?,
        expectedFingerprint: String?,
    ) {
        if (icons == null) {
            add(diagnostic(id, KiteConfigDiagnosticSeverity.WARNING, title, "The appiconset path is unset."))
            return
        }
        val iconsExist = safeExists(context, icons, id, title) ?: return
        if (iconsExist && Files.isDirectory(icons.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            val projectRoot = context.projectRootDir
            if (projectRoot == null) {
                add(diagnostic(id, KiteConfigDiagnosticSeverity.ERROR, title, "Project root is unavailable; ownership cannot be verified."))
                return
            }
            val problems = appIconProblems(projectRoot, icons, expectedFingerprint)
            if (problems.isEmpty()) {
                add(diagnostic(id, KiteConfigDiagnosticSeverity.PASS, title, "Every expected AppIcon output is present and checksum-owned."))
            } else {
                add(
                    diagnostic(
                        id,
                        KiteConfigDiagnosticSeverity.ERROR,
                        title,
                        problems.joinToString("; "),
                        "Review and explicitly rerun kiteApplyIos; unowned files are never repaired automatically.",
                        location = icons.path,
                    ),
                )
            }
        } else {
            add(
                diagnostic(
                    id,
                    KiteConfigDiagnosticSeverity.ERROR,
                    title,
                    "No directory exists at ${context.shortPath(icons)}.",
                    "Configure ios { appIconDirectory } or run the explicitly requested logo installer.",
                ),
            )
        }
    }

    /** What is missing, changed or out of date in an installed AppIcon catalog. Empty when it is right. */
    fun appIconProblems(projectRoot: File, icons: File, expectedFingerprint: String?): List<String> = runCatching {
        val identity = SyncIosLogoTask.catalogIdentity(projectRoot, icons)
        val metadataBase = (icons.parentFile?.parentFile ?: icons.parentFile ?: icons)
            .resolve(".kiteconfig/$identity")
        OwnedOutputSafety.inspectInstalledFiles(
            installationRoot = icons,
            manifestFile = metadataBase.resolve("owned-files-v1"),
            projectRoot = projectRoot,
            owner = identity,
            expectedRelativePaths = SyncIosLogoTask.OUTPUT_FILE_NAMES,
            expectedInputFingerprint = expectedFingerprint,
        )
    }.getOrElse { listOf(diagnosticExceptionSummary(it)) }

    /** The same question for the launcher icons in [res]. */
    fun androidIconProblems(context: KiteConfigDiagnosticContext, projectRoot: File, res: File): List<String> =
        OwnedOutputSafety.inspectInstalledFiles(
            installationRoot = res,
            manifestFile = res.parentFile.resolve(".kiteconfig/android-logo-owned-files-v1"),
            projectRoot = projectRoot,
            owner = "android-logo",
            expectedRelativePaths = if (context.androidEmitMonochrome) {
                SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS
            } else {
                SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS.filterNot { it.startsWith("mipmap-anydpi-v33/") }
            },
            expectedInputFingerprint = context.androidLogoInputFingerprint,
        )

    /**
     * Render [file] the way a report should: short and relative to the project when
     * it lives there. An absolute path pushes the rest of the finding off screen.
     */
    private fun KiteConfigDiagnosticContext.shortPath(file: File): String {
        val root = projectRootDir?.toPath() ?: return file.path
        return relativeDisplayPath(root, file.toPath())
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidIcons(context: KiteConfigDiagnosticContext) {
        if (!context.android.logo) {
            add(diagnostic("KTCNFG030", KiteConfigDiagnosticSeverity.SKIPPED, "Android launcher icons", "No logo reaches Android."))
            return
        }
        if (!context.androidAppFound) {
            add(diagnostic("KTCNFG030", KiteConfigDiagnosticSeverity.SKIPPED, "Android launcher icons", NO_ANDROID_APP_FOR_ICONS))
            return
        }
        context.androidResDirs.forEach { res -> diagnoseAndroidIconDirectory(context, res) }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseAndroidIconDirectory(
        context: KiteConfigDiagnosticContext,
        res: File,
    ) {
        val resExists = safeExists(context, res, "KTCNFG030", "Android resources") ?: return
        if (!resExists) {
            add(diagnostic("KTCNFG030", KiteConfigDiagnosticSeverity.ERROR, "Android resources", "No Android resource directory exists at ${context.shortPath(res)}."))
            return
        }
        if (!Files.isDirectory(res.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            add(diagnostic("KTCNFG030", KiteConfigDiagnosticSeverity.ERROR, "Android resources", "${context.shortPath(res)} is not a directory."))
            return
        }
        val collisions = runCatching { SyncAndroidLogoTask.collidingTemplateIcons(res) }.getOrElse { failure ->
            add(ioFailure("KTCNFG031", "Android launcher icons", res, failure))
            return
        }
        val projectRoot = context.projectRootDir
        if (projectRoot == null) {
            add(diagnostic("KTCNFG031", KiteConfigDiagnosticSeverity.ERROR, "Android launcher icons", "Project root is unavailable; ownership cannot be verified."))
            return
        }
        val ownershipProblems = androidIconProblems(context, projectRoot, res)
        if (ownershipProblems.isNotEmpty()) {
            add(
                diagnostic(
                    "KTCNFG031",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android launcher icons",
                    ownershipProblems.joinToString("; "),
                    "Review and explicitly rerun kiteApplyAndroid; modified or unowned files are never overwritten automatically.",
                    location = res.path,
                ),
            )
        } else if (collisions.isEmpty()) {
            add(diagnostic("KTCNFG031", KiteConfigDiagnosticSeverity.PASS, "Android launcher icons", "Every expected launcher output is present and checksum-owned; no collisions were found."))
        } else {
            add(
                diagnostic(
                    "KTCNFG031",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Android launcher icons",
                    "${collisions.size} colliding template icon(s): ${collisions.joinToString { it.relativeToOrSelf(res).path }}.",
                    "Review, then run the explicit legacy-logo migration task; it backs up every removed file.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseLocales(context: KiteConfigDiagnosticContext) {
        // Platforms usually share one list. A platform with its own list gets its own check.
        val lists = listOf(context.android.locales, context.ios.locales, context.desktop.locales)
            .filter { it.isNotEmpty() }
            .distinct()
        if (context.filterAndroidResources && context.android.locales.isEmpty()) {
            add(
                diagnostic(
                    "KTCNFG040",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Locales",
                    "Android resource filtering is enabled, but the canonical locale allow-list is empty.",
                    "Configure locales explicitly or add a supported values-<locale> resource directory.",
                ),
            )
        } else if (lists.isEmpty()) {
            add(diagnostic("KTCNFG040", KiteConfigDiagnosticSeverity.SKIPPED, "Locales", "No locale tag reaches a platform."))
        }
        lists.forEach { tags -> diagnoseLocaleTags(tags) }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseLocaleTags(tags: List<String>) {
        val canonical = runCatching { canonicalizeLocales(tags) }.getOrElse { failure ->
            add(
                diagnostic(
                    "KTCNFG040",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Locales",
                    diagnosticExceptionSummary(failure),
                    "Use canonical BCP-47 language tags such as en, en-US, or zh-Hant-TW.",
                ),
            )
            return
        }
        if (canonical == tags) {
            add(diagnostic("KTCNFG040", KiteConfigDiagnosticSeverity.PASS, "Locales", "All locale tags are canonical and unique."))
        } else {
            add(
                diagnostic(
                    "KTCNFG040",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Locales",
                    "Configured ${tags.joinToString()} canonicalizes to ${canonical.joinToString()}.",
                    "Store canonical BCP-47 tags in the kiteConfig { } DSL.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseVersion(context: KiteConfigDiagnosticContext) {
        if (context.hasVersionCodeOverride) {
            add(diagnostic("KTCNFG050", KiteConfigDiagnosticSeverity.SKIPPED, "Android versionCode", "android { version { buildNumber } } sets the versionCode, so none is derived."))
            return
        }
        val version = context.android.version
        if (version == null) {
            add(diagnostic("KTCNFG050", KiteConfigDiagnosticSeverity.SKIPPED, "Android versionCode", "No version reaches Android."))
            return
        }
        val resolved = context.android.buildNumber
        if (resolved == null) {
            add(
                diagnostic(
                    "KTCNFG050",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android versionCode",
                    "No Android versionCode could be derived from version \"$version\".",
                    "Use three numeric segments (x.y.z), supply version { scheme { v -> ... } }, " +
                        "or set android { version { buildNumber = \"...\" } }.",
                ),
            )
        } else if (context.versionCodeDrops.isNotEmpty()) {
            add(
                diagnostic(
                    "KTCNFG050",
                    KiteConfigDiagnosticSeverity.WARNING,
                    "Android versionCode",
                    "$version derives to $resolved, but the code does not grow with the version: " +
                        "${context.versionCodeDrops.joinToString()}.",
                    "Google Play refuses a code that is not higher than the last one. Change version { scheme { v -> ... } } " +
                        "so that a later version gets a higher number.",
                ),
            )
        } else {
            add(
                diagnostic(
                    "KTCNFG050",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Android versionCode",
                    "$version derives to $resolved.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnoseKgp(context: KiteConfigDiagnosticContext) {
        when {
            !context.kgpRequired -> add(diagnostic("KTCNFG060", KiteConfigDiagnosticSeverity.SKIPPED, "Kotlin Gradle plugin", "No enabled feature requires typed KGP access."))
            context.kgpOnClasspath -> add(diagnostic("KTCNFG060", KiteConfigDiagnosticSeverity.PASS, "Kotlin Gradle plugin", "KGP types are visible to kiteconfig."))
            else -> add(
                diagnostic(
                    "KTCNFG060",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Kotlin Gradle plugin",
                    "KGP types are not visible to kiteconfig's classloader, but an enabled feature requires them.",
                    "Declare kotlin(\"multiplatform\") apply false in the root plugins block.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.diagnosePluginCompatibility(context: KiteConfigDiagnosticContext) {
        when {
            !context.agpRequired -> add(
                diagnostic(
                    "KTCNFG061",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Android Gradle plugin compatibility",
                    "No detected Android project needs an enabled typed AGP integration.",
                ),
            )

            !context.agpOnClasspath -> add(
                diagnostic(
                    "KTCNFG061",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android Gradle plugin compatibility",
                    "AGP types are not visible to kiteconfig, so the active version cannot be verified.",
                    "Declare the Android plugin version with apply false in the root plugins block.",
                ),
            )

            context.activeAgpVersion == null -> add(
                diagnostic(
                    "KTCNFG061",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Android Gradle plugin compatibility",
                    "Could not determine the active Android Gradle plugin version.",
                    "Use an AGP release in the supported range 8.5.2 through 9.5.x.",
                    expected = "8.5.2..9.5.x",
                ),
            )

            !isSupportedAgpVersion(context.activeAgpVersion) -> add(
                diagnostic(
                    "KTCNFG061",
                    if (context.versionGuardsIgnored) KiteConfigDiagnosticSeverity.WARNING else KiteConfigDiagnosticSeverity.ERROR,
                    "Android Gradle plugin compatibility",
                    "Active Android Gradle plugin ${context.activeAgpVersion} is unsupported." +
                        if (context.versionGuardsIgnored) " ignoreVersionGuards keeps it active." else "",
                    "Use an AGP release in the supported range 8.5.2 through 9.5.x.",
                    expected = "8.5.2..9.5.x",
                    actual = context.activeAgpVersion,
                ),
            )

            else -> add(
                diagnostic(
                    "KTCNFG061",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Android Gradle plugin compatibility",
                    "Active Android Gradle plugin ${context.activeAgpVersion} is supported.",
                ),
            )
        }

        when {
            !context.kgpRequired -> add(
                diagnostic(
                    "KTCNFG062",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Kotlin Gradle plugin compatibility",
                    "No enabled feature requires typed KGP integration.",
                ),
            )

            !context.kgpOnClasspath -> add(
                diagnostic(
                    "KTCNFG062",
                    KiteConfigDiagnosticSeverity.SKIPPED,
                    "Kotlin Gradle plugin compatibility",
                    "The active KGP version cannot be inspected until the KTCNFG060 classloader error is fixed.",
                ),
            )

            context.activeKgpVersion == null -> add(
                diagnostic(
                    "KTCNFG062",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Kotlin Gradle plugin compatibility",
                    "Could not determine the active Kotlin Gradle plugin version.",
                    "Use a KGP 2.4.x or 2.5.x release.",
                    expected = "2.4.x or 2.5.x",
                ),
            )

            !isSupportedKgpVersion(context.activeKgpVersion) -> add(
                diagnostic(
                    "KTCNFG062",
                    if (context.versionGuardsIgnored) KiteConfigDiagnosticSeverity.WARNING else KiteConfigDiagnosticSeverity.ERROR,
                    "Kotlin Gradle plugin compatibility",
                    "Active Kotlin Gradle plugin ${context.activeKgpVersion} is unsupported." +
                        if (context.versionGuardsIgnored) " ignoreVersionGuards keeps it active." else "",
                    "Use a KGP 2.4.x or 2.5.x release.",
                    expected = "2.4.x or 2.5.x",
                    actual = context.activeKgpVersion,
                ),
            )

            else -> add(
                diagnostic(
                    "KTCNFG062",
                    KiteConfigDiagnosticSeverity.PASS,
                    "Kotlin Gradle plugin compatibility",
                    "Active Kotlin Gradle plugin ${context.activeKgpVersion} is supported.",
                ),
            )
        }
    }

    private fun MutableList<KiteConfigDiagnostic>.safeExists(
        context: KiteConfigDiagnosticContext,
        file: File,
        id: String,
        title: String,
    ): Boolean? =
        runCatching {
            val projectRoot = requireNotNull(context.projectRootDir) {
                "root project directory is unavailable; path containment cannot be verified"
            }
            OwnedOutputSafety.projectPathExists(file, projectRoot, title)
        }.fold(
            onSuccess = { it },
            onFailure = { failure -> add(ioFailure(id, title, file, failure)); null },
        )

    private fun MutableList<KiteConfigDiagnostic>.safeRead(
        context: KiteConfigDiagnosticContext,
        file: File,
        id: String,
        title: String,
    ): String? =
        runCatching {
            val projectRoot = requireNotNull(context.projectRootDir) {
                "root project directory is unavailable; path containment cannot be verified"
            }
            val bytes = OwnedOutputSafety.readProjectFileBounded(
                file,
                projectRoot,
                MAX_DIAGNOSTIC_TEXT_BYTES,
                title,
            )
            String(bytes, StandardCharsets.UTF_8).also { text ->
                require(text.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes)) {
                    "configured file is not valid UTF-8"
                }
            }
        }.getOrElse { failure ->
            add(ioFailure(id, title, file, failure))
            null
        }
}

private fun validIosTargetNames(names: List<String>): Boolean =
    names.distinct().size == names.size && names.none { it.isBlank() || it.any(Char::isISOControl) }

private fun renderSelector(value: String): String = buildString {
    append('"')
    val abbreviated = if (value.length > 256) value.take(256) + "…" else value
    abbreviated.forEach { character ->
        when {
            character == '"' -> append("\\\"")
            character == '\\' -> append("\\\\")
            character.isISOControl() -> append("\\u").append(character.code.toString(16).padStart(4, '0'))
            else -> append(character)
        }
    }
    append('"')
}

private fun diagnostic(
    id: String,
    severity: KiteConfigDiagnosticSeverity,
    title: String,
    detail: String,
    remediation: String? = null,
    location: String? = null,
    expected: String? = null,
    actual: String? = null,
) = KiteConfigDiagnostic(id, severity, title, detail, remediation, location, expected, actual)

private fun ioFailure(id: String, title: String, file: File, failure: Throwable) = diagnostic(
    id,
    KiteConfigDiagnosticSeverity.ERROR,
    title,
    "Could not inspect ${file.path}: ${diagnosticExceptionSummary(failure)}",
    "Restore read access and verify that the configured path points to the expected file type.",
    location = file.path,
)

private const val ANDROID_XML_NAMESPACE = "http://schemas.android.com/apk/res/android"
private const val ANDROID_LAUNCHER_ICON_REFERENCE = "@mipmap/ic_launcher"
private const val ANDROID_ROUND_ICON_REFERENCE = "@mipmap/ic_launcher_round"
private const val MAX_DIAGNOSTIC_TEXT_BYTES = 64L * 1024L * 1024L

private data class AndroidApplicationAttributes(
    val label: String,
    val icon: String,
    val roundIcon: String,
    val theme: String,
)

/**
 * The `android:theme` the module's own manifest declares, or null when it declares
 * none or the file cannot be parsed. A broken manifest is the manifest diagnostic's
 * business, not this reader's.
 */
internal fun androidManifestApplicationTheme(text: String): String? =
    runCatching { androidApplicationAttributes(text).theme }.getOrNull()?.takeIf(String::isNotBlank)

private fun androidApplicationAttributes(text: String): AndroidApplicationAttributes {
    val document = parseXmlSecurely(text, "Android manifest")
    val applications = document.getElementsByTagName("application")
    require(applications.length == 1) { "Android manifest must contain exactly one <application> element" }
    val application = applications.item(0) as Element
    fun attribute(name: String): String = application.getAttributeNS(ANDROID_XML_NAMESPACE, name)
        .ifBlank { application.getAttribute("android:$name") }
    return AndroidApplicationAttributes(
        label = attribute("label"),
        icon = attribute("icon"),
        roundIcon = attribute("roundIcon"),
        theme = attribute("theme"),
    )
}

private fun parseXmlSecurely(text: String, label: String): Document {
    require(!text.contains("<!DOCTYPE")) { "$label must not contain a DOCTYPE declaration" }
    return hardenedXmlBuilder(namespaceAware = true).parse(InputSource(StringReader(text)))
}

/** Deepest actionable cause, bounded and escaped for reports or console output. */
internal fun diagnosticExceptionSummary(failure: Throwable): String {
    val root = generateSequence(failure) { it.cause }.last()
    return buildString {
        append(root::class.simpleName ?: "failure")
        root.message?.takeIf(String::isNotBlank)?.let { append(": ").append(diagnosticSafeText(it)) }
    }
}

/**
 * Render a file location for reports and error messages. Locations under the
 * project root are shown project-relative with '/' separators on every OS so
 * plugin output stays stable across platforms; anything outside the root (or a
 * path the filesystem cannot relativize, e.g. another Windows drive) falls back
 * to the native path.
 */
internal fun displayProjectPath(root: java.io.File, file: java.io.File): String = runCatching {
    val rootPath = root.toPath().toAbsolutePath().normalize()
    val target = file.toPath().toAbsolutePath().normalize()
    if (target.startsWith(rootPath)) {
        rootPath.relativize(target).joinToString("/").ifEmpty { "." }
    } else {
        target.toString()
    }
}.getOrElse { file.path }

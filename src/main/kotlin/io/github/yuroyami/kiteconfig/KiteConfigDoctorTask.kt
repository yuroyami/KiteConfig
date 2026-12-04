package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.PlistConflictPolicy
import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Shared, read-only input wiring and resilient evaluation engine for the human
 * doctor and strict machine-readable check tasks. Filesystem, provider, and
 * parser failures become stable ERROR findings instead of escaping evaluation;
 * each concrete task decides whether those findings gate the build.
 */
@DisableCachingByDefault(
    because = "Reads mutable source-tree state; concrete diagnostic tasks must report the current checkout.",
)
internal abstract class KiteConfigDiagnosticTaskBase : DefaultTask() {

    init {
        group = "kiteconfig"
        outputs.upToDateWhen { false }
        iosTargetNames.convention(emptyList())
        plistConflictPolicy.convention(PlistConflictPolicy.FAIL)
        infoPlistExplicit.convention(true)
        pbxprojExplicit.convention(true)
        androidEmitMonochrome.convention(false)
        androidManifestPaths.convention(emptyList())
        androidResPaths.convention(emptyList())
        androidApplicationProjects.convention(emptyList())
        detectedAndroidApplicationProjects.convention(emptyList())
        colorEnabled.convention(false)
        agpOnClasspath.convention(false)
        agpRequired.convention(false)
        kgpRequired.convention(true)
        propagateDesktop.convention(false)
        composeOnClasspath.convention(false)
        composeRequired.convention(false)
        desktopApplicationProjects.convention(emptyList())
        detectedDesktopApplicationProjects.convention(emptyList())
        desktopDeriveUpgradeUuid.convention(false)
        iosDebugConfigurations.convention(emptyList())
        propagateIosDebugLogo.convention(false)
    }

    @get:Internal abstract val propagateAppName: Property<Boolean>
    @get:Internal abstract val appName: Property<String>
    @get:Internal abstract val propagateBundleId: Property<Boolean>
    @get:Internal abstract val iosBundleId: Property<String>
    @get:Internal abstract val propagateVersion: Property<Boolean>
    @get:Internal abstract val versionName: Property<String>
    /** Presentation only, so it never affects up-to-date checks. */
    @get:Internal abstract val colorEnabled: Property<Boolean>
    @get:Internal abstract val hasVersionCodeOverride: Property<Boolean>
    @get:Internal abstract val resolvedVersionCode: Property<Int>
    @get:Internal abstract val propagateLocaleList: Property<Boolean>
    @get:Internal abstract val locales: ListProperty<String>
    @get:Internal abstract val filterAndroidResources: Property<Boolean>
    @get:Internal abstract val syncIos: Property<Boolean>
    @get:Internal abstract val sanitizeIosProject: Property<Boolean>
    @get:Internal abstract val propagateLogo: Property<Boolean>
    @get:Internal abstract val cleanupLegacyLogoArtifacts: Property<Boolean>
    @get:Internal abstract val iosMarketingVersion: Property<String>
    @get:Internal abstract val iosBuildNumber: Property<String>
    @get:Internal abstract val usesNonExemptEncryption: Property<Boolean>
    @get:Internal abstract val proMotion120Hz: Property<Boolean>
    @get:Internal abstract val plistConflictPolicy: Property<PlistConflictPolicy>
    @get:Internal abstract val iosTargetNames: ListProperty<String>
    @get:Internal abstract val androidApplicationProjects: ListProperty<String>
    @get:Internal abstract val detectedAndroidApplicationProjects: ListProperty<String>

    @get:Internal abstract val manifestFile: RegularFileProperty
    @get:Internal abstract val androidManifestPaths: ListProperty<String>
    @get:Internal abstract val infoPlistFile: RegularFileProperty
    @get:Internal abstract val infoPlistExplicit: Property<Boolean>
    @get:Internal abstract val pbxprojExplicit: Property<Boolean>
    @get:Internal abstract val pbxprojFile: RegularFileProperty
    @get:Internal abstract val appiconsetDir: DirectoryProperty
    @get:Internal abstract val androidResDir: DirectoryProperty
    @get:Internal abstract val androidResPaths: ListProperty<String>
    @get:Internal abstract val projectRootDir: DirectoryProperty
    @get:Internal abstract val androidEmitMonochrome: Property<Boolean>
    @get:Internal abstract val androidLogoInputFingerprint: Property<String>
    @get:Internal abstract val iosLogoInputFingerprint: Property<String>
    @get:Internal abstract val iosDeploymentTarget: Property<String>

    @get:Internal abstract val agpOnClasspath: Property<Boolean>
    @get:Internal abstract val agpRequired: Property<Boolean>
    @get:Internal abstract val activeAgpVersion: Property<String>
    @get:Internal abstract val kgpOnClasspath: Property<Boolean>
    @get:Internal abstract val kgpRequired: Property<Boolean>
    @get:Internal abstract val activeKgpVersion: Property<String>

    @get:Internal abstract val propagateDesktop: Property<Boolean>
    @get:Internal abstract val desktopIconsExplicit: Property<Boolean>
    @get:Internal abstract val composeOnClasspath: Property<Boolean>
    @get:Internal abstract val composeRequired: Property<Boolean>
    @get:Internal abstract val activeComposeVersion: Property<String>
    @get:Internal abstract val desktopApplicationProjects: ListProperty<String>
    @get:Internal abstract val detectedDesktopApplicationProjects: ListProperty<String>
    @get:Internal abstract val appId: Property<String>
    @get:Internal abstract val desktopBundleId: Property<String>
    @get:Internal abstract val desktopLinuxPackageName: Property<String>
    @get:Internal abstract val desktopDeriveUpgradeUuid: Property<Boolean>
    @get:Internal abstract val splashAndroid: Property<Boolean>
    @get:Internal abstract val splashDesktop: Property<Boolean>
    @get:Internal abstract val splashIosArmed: Property<Boolean>
    @get:Internal abstract val splashIos: Property<Boolean>
    @get:Internal abstract val splashThemeSet: Property<Boolean>
    @get:Internal abstract val androidManifestTheme: Property<String>
    @get:Internal abstract val versionGuardsIgnored: Property<Boolean>
    @get:Internal abstract val autoRewrites: Property<Boolean>
    @get:Internal abstract val iosDebugConfigurations: ListProperty<String>
    @get:Internal abstract val iosDebugBundleId: Property<String>
    @get:Internal abstract val iosDebugAppName: Property<String>
    @get:Internal abstract val iosDebugAppIconName: Property<String>
    @get:Internal abstract val propagateIosDebugLogo: Property<Boolean>
    @get:Internal abstract val iosDebugAppiconsetDir: DirectoryProperty
    @get:Internal abstract val iosDebugLogoInputFingerprint: Property<String>

    /** Whatever the shared model validator refused, or empty when it is happy. */
    @get:Internal abstract val modelFindings: org.gradle.api.provider.ListProperty<String>

    internal fun diagnosticFindings(): List<KiteConfigDiagnostic> {
        val resolutionFindings = mutableListOf<KiteConfigDiagnostic>()

        fun <T> resolve(id: String, name: String, fallback: T, value: () -> T): T =
            runCatching(value).getOrElse { failure ->
                resolutionFindings += KiteConfigDiagnostic(
                    id,
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Configuration provider '$name'",
                    "Could not resolve $name: ${diagnosticExceptionSummary(failure)}",
                    "Fix the provider or DSL value so it can be resolved during task execution.",
                )
                fallback
            }

        val context = KiteConfigDiagnosticContext(
            propagateAppName = resolve("KTCNFG901", "appName flow (skip/only)", false) { propagateAppName.getOrElse(false) },
            appName = resolve<String?>("KTCNFG902", "appName", null) { appName.orNull },
            propagateBundleId = resolve("KTCNFG921", "id flow (skip/only)", false) { propagateBundleId.getOrElse(false) },
            iosBundleId = resolve<String?>("KTCNFG922", "iosBundleId", null) { iosBundleId.orNull },
            propagateVersion = resolve("KTCNFG903", "version flow (skip/only)", false) { propagateVersion.getOrElse(false) },
            versionName = resolve<String?>("KTCNFG904", "version", null) { versionName.orNull },
            hasVersionCodeOverride = resolve("KTCNFG905", "version { android { pin } }", false) { hasVersionCodeOverride.getOrElse(false) },
            resolvedVersionCode = resolve<Int?>("KTCNFG952", "versionCode", null) { resolvedVersionCode.orNull },
            propagateLocaleList = resolve("KTCNFG906", "locales flow (skip/only)", false) { propagateLocaleList.getOrElse(false) },
            locales = resolve("KTCNFG907", "locales", emptyList()) { locales.getOrElse(emptyList()) },
            filterAndroidResources = resolve("KTCNFG938", "android { locales { filterResources } }", false) {
                filterAndroidResources.getOrElse(false)
            },
            syncIos = resolve("KTCNFG908", "ios { rewrite }", false) { syncIos.getOrElse(false) },
            sanitizeIosProject = resolve("KTCNFG918", "ios { infoPlist }", false) { sanitizeIosProject.getOrElse(false) },
            propagateLogo = resolve("KTCNFG917", "logo { }", false) { propagateLogo.getOrElse(false) },
            cleanupLegacyLogoArtifacts = resolve("KTCNFG939", "logo { foreground }", false) {
                cleanupLegacyLogoArtifacts.getOrElse(false)
            },
            iosMarketingVersion = resolve<String?>("KTCNFG919", "ios { marketingVersion }", null) { iosMarketingVersion.orNull },
            iosBuildNumber = resolve<String?>("KTCNFG920", "version { ios { pin } }", null) { iosBuildNumber.orNull },
            iosDeploymentTarget = resolve<String?>("KTCNFG940", "iosDeploymentTarget", null) {
                iosDeploymentTarget.orNull
            },
            usesNonExemptEncryption = resolve<Boolean?>("KTCNFG923", "usesNonExemptEncryption", null) { usesNonExemptEncryption.orNull },
            proMotion120Hz = resolve<Boolean?>("KTCNFG924", "proMotion120Hz", null) { proMotion120Hz.orNull },
            plistConflictPolicy = resolve("KTCNFG925", "plistConflictPolicy", PlistConflictPolicy.FAIL) {
                plistConflictPolicy.getOrElse(PlistConflictPolicy.FAIL)
            },
            iosTargetNames = resolve("KTCNFG909", "iosTargetNames", emptyList()) { iosTargetNames.getOrElse(emptyList()) },
            androidApplicationProjects = resolve("KTCNFG932", "modules { androidApps }", emptyList()) {
                androidApplicationProjects.getOrElse(emptyList())
            },
            detectedAndroidApplicationProjects = resolve(
                "KTCNFG933",
                "detectedAndroidApplicationProjects",
                emptyList(),
            ) { detectedAndroidApplicationProjects.getOrElse(emptyList()) },
            manifestFile = resolve<java.io.File?>("KTCNFG910", "manifestFile", null) { manifestFile.asFile.orNull },
            androidManifestFiles = resolve("KTCNFG928", "androidManifestPaths", emptyList()) {
                androidManifestPaths.getOrElse(emptyList()).map { java.io.File(it) }
            },
            infoPlistFile = resolve<java.io.File?>("KTCNFG911", "infoPlistFile", null) { infoPlistFile.asFile.orNull },
            infoPlistExplicit = infoPlistExplicit.getOrElse(true),
            pbxprojExplicit = pbxprojExplicit.getOrElse(true),
            pbxprojFile = resolve<java.io.File?>("KTCNFG912", "pbxprojFile", null) { pbxprojFile.asFile.orNull },
            appiconsetDir = resolve<java.io.File?>("KTCNFG913", "appiconsetDir", null) { appiconsetDir.asFile.orNull },
            androidResDir = resolve<java.io.File?>("KTCNFG914", "androidResDir", null) { androidResDir.asFile.orNull },
            androidResDirs = resolve("KTCNFG929", "androidResPaths", emptyList()) {
                androidResPaths.getOrElse(emptyList()).map { java.io.File(it) }
            },
            projectRootDir = resolve<java.io.File?>("KTCNFG926", "projectRootDir", null) { projectRootDir.asFile.orNull },
            androidEmitMonochrome = resolve("KTCNFG927", "androidEmitMonochrome", false) {
                androidEmitMonochrome.getOrElse(false)
            },
            androidLogoInputFingerprint = resolve<String?>("KTCNFG930", "androidLogoInputFingerprint", null) {
                androidLogoInputFingerprint.orNull
            },
            iosLogoInputFingerprint = resolve<String?>("KTCNFG931", "iosLogoInputFingerprint", null) {
                iosLogoInputFingerprint.orNull
            },
            agpOnClasspath = resolve("KTCNFG934", "agpOnClasspath", false) { agpOnClasspath.getOrElse(false) },
            agpRequired = resolve("KTCNFG935", "agpRequired", false) { agpRequired.getOrElse(false) },
            activeAgpVersion = resolve<String?>("KTCNFG936", "activeAgpVersion", null) { activeAgpVersion.orNull },
            kgpOnClasspath = resolve("KTCNFG915", "kgpOnClasspath", false) { kgpOnClasspath.getOrElse(false) },
            kgpRequired = resolve("KTCNFG916", "kgpRequired", true) { kgpRequired.getOrElse(true) },
            activeKgpVersion = resolve<String?>("KTCNFG937", "activeKgpVersion", null) { activeKgpVersion.orNull },
            propagateDesktop = resolve("KTCNFG941", "desktop { }", false) { propagateDesktop.getOrElse(false) },
            desktopIconsExplicit = resolve<Boolean?>("KTCNFG942", "desktop { icons }", null) { desktopIconsExplicit.orNull },
            composeOnClasspath = resolve("KTCNFG943", "composeOnClasspath", false) { composeOnClasspath.getOrElse(false) },
            composeRequired = resolve("KTCNFG944", "composeRequired", false) { composeRequired.getOrElse(false) },
            activeComposeVersion = resolve<String?>("KTCNFG945", "activeComposeVersion", null) { activeComposeVersion.orNull },
            desktopApplicationProjects = resolve("KTCNFG946", "modules { desktopApps }", emptyList()) {
                desktopApplicationProjects.getOrElse(emptyList())
            },
            detectedDesktopApplicationProjects = resolve(
                "KTCNFG947",
                "detectedDesktopApplicationProjects",
                emptyList(),
            ) { detectedDesktopApplicationProjects.getOrElse(emptyList()) },
            appId = resolve<String?>("KTCNFG948", "appId", null) { appId.orNull },
            desktopBundleId = resolve<String?>("KTCNFG949", "desktopBundleId", null) { desktopBundleId.orNull },
            desktopLinuxPackageName = resolve<String?>("KTCNFG950", "desktop { linuxPackageName }", null) {
                desktopLinuxPackageName.orNull
            },
            desktopDeriveUpgradeUuid = resolve("KTCNFG951", "desktop { deriveUpgradeUuid }", false) {
                desktopDeriveUpgradeUuid.getOrElse(false)
            },
            splashAndroid = resolve("KTCNFG960", "splash { }", false) { splashAndroid.getOrElse(false) },
            splashDesktop = resolve("KTCNFG961", "splash { }", false) { splashDesktop.getOrElse(false) },
            splashIosArmed = resolve("KTCNFG962", "splash { rewrite }", false) { splashIosArmed.getOrElse(false) },
            splashIos = resolve("KTCNFG963", "splash { rewrite }", false) { splashIos.getOrElse(false) },
            splashThemeSet = resolve("KTCNFG964", "splash { android { theme } }", false) { splashThemeSet.getOrElse(false) },
            androidManifestTheme = resolve<String?>("KTCNFG965", "the manifest application theme", null) {
                androidManifestTheme.orNull
            },
            versionGuardsIgnored = resolve("KTCNFG966", "ignoreVersionGuards", false) {
                versionGuardsIgnored.getOrElse(false)
            },
            modelFindings = resolve("KTCNFG968", "model validation", emptyList()) {
                modelFindings.getOrElse(emptyList())
            },
            autoRewrites = resolve("KTCNFG967", "autoApply", false) {
                autoRewrites.getOrElse(false)
            },
            iosDebugConfigurations = resolve("KTCNFG969", "ios { debug { configurations } }", emptyList()) {
                iosDebugConfigurations.getOrElse(emptyList())
            },
            iosDebugBundleId = resolve<String?>("KTCNFG970", "the debug bundle id", null) { iosDebugBundleId.orNull },
            iosDebugAppName = resolve<String?>("KTCNFG971", "debug { appName }", null) { iosDebugAppName.orNull },
            iosDebugAppIconName = resolve<String?>("KTCNFG972", "the debug AppIcon name", null) { iosDebugAppIconName.orNull },
            propagateIosDebugLogo = resolve("KTCNFG973", "debug { logo }", false) { propagateIosDebugLogo.getOrElse(false) },
            iosDebugAppiconsetDir = resolve<java.io.File?>("KTCNFG974", "the debug appiconset", null) {
                iosDebugAppiconsetDir.asFile.orNull
            },
            iosDebugLogoInputFingerprint = resolve<String?>("KTCNFG975", "the debug logo fingerprint", null) {
                iosDebugLogoInputFingerprint.orNull
            },
        )

        val evaluated = runCatching { KiteConfigDiagnosticEngine.evaluate(context) }.getOrElse { failure ->
            listOf(
                KiteConfigDiagnostic(
                    "KTCNFG999",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Diagnostic engine",
                    "Unexpected diagnostic failure: ${diagnosticExceptionSummary(failure)}",
                    "Report this as a kiteconfig bug with --stacktrace output.",
                ),
            )
        }
        return resolutionFindings + evaluated
    }
}

/**
 * Resilient human-readable setup diagnostic. Every supported check is attempted
 * and reported with a stable ID. This task never fails merely because findings
 * contain errors; use [KiteConfigCheckTask] for CI enforcement.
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
 * Colour is added when a real terminal is attached; `NO_COLOR`, `TERM=dumb`, and
 * `--console=plain` each turn it off, and `-Pkiteconfig.color=true|false` forces it.
 */
@DisableCachingByDefault(because = "Reads mutable source-tree state and always reports current diagnostics.")
internal abstract class KiteConfigDoctorTask : KiteConfigDiagnosticTaskBase() {

    init {
        description = "Diagnose kiteconfig end-to-end without modifying files or failing on findings."
    }

    @TaskAction
    fun diagnose() {
        val findings = diagnosticFindings()
        logger.lifecycle(
            renderDiagnosticConsole(
                "Doctor report",
                findings,
                KiteConfigConsole(colorEnabled.getOrElse(false)),
            ),
        )
    }
}

internal fun renderDiagnosticConsole(
    heading: String,
    findings: List<KiteConfigDiagnostic>,
    console: KiteConfigConsole = KiteConfigConsole(colored = false),
): String = buildString {
    appendLine(console.paint("[kiteConfig] $heading", KiteConfigStyle.HEADING))
    findings.forEach { finding ->
        val (status, style) = when (finding.severity) {
            KiteConfigDiagnosticSeverity.PASS -> "PASS" to KiteConfigStyle.PASS
            KiteConfigDiagnosticSeverity.SKIPPED -> "SKIP" to KiteConfigStyle.SKIP
            KiteConfigDiagnosticSeverity.WARNING -> "WARN" to KiteConfigStyle.WARN
            KiteConfigDiagnosticSeverity.ERROR -> "FAIL" to KiteConfigStyle.FAIL
        }
        // One span for the whole line: a reset between the tag and the id would
        // break both grep and a consumer asserting on "[FAIL] KTCNFG021".
        val line = buildString {
            append("  [").append(status).append("] ")
            append(diagnosticSafeText(finding.id)).append(' ')
            append(diagnosticSafeText(finding.title)).append(": ")
            append(diagnosticSafeText(finding.detail))
        }
        appendLine(console.paint(line, style))
        finding.remediation?.let {
            appendLine(console.paint("         Fix: " + diagnosticSafeText(it), KiteConfigStyle.MUTED))
        }
    }
    val errors = findings.count { it.severity == KiteConfigDiagnosticSeverity.ERROR }
    val warnings = findings.count { it.severity == KiteConfigDiagnosticSeverity.WARNING }
    val summary = "  Summary: $errors error(s), $warnings warning(s), ${findings.size} total finding(s)."
    val summaryStyle = when {
        errors > 0 -> KiteConfigStyle.FAIL
        warnings > 0 -> KiteConfigStyle.WARN
        else -> KiteConfigStyle.PASS
    }
    append(console.paint(summary, summaryStyle))
}

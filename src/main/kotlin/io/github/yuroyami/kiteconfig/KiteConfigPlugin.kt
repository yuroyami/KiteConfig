@file:Suppress("DEPRECATION")

package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.buildNumberProperty
import io.github.yuroyami.kiteconfig.core.deriveLinuxPackageName
import io.github.yuroyami.kiteconfig.core.deriveUpgradeUuid
import io.github.yuroyami.kiteconfig.core.detectComposeResourceLocales
import io.github.yuroyami.kiteconfig.core.interopOptIns
import io.github.yuroyami.kiteconfig.core.invalidWorkerPackageReason
import io.github.yuroyami.kiteconfig.core.iosAppIconCatalogName
import io.github.yuroyami.kiteconfig.core.isValidKotlinIdentifier
import io.github.yuroyami.kiteconfig.core.requireSwiftModuleIdentifier
import io.github.yuroyami.kiteconfig.core.validateAndroidApplicationId
import io.github.yuroyami.kiteconfig.core.validateAppName
import io.github.yuroyami.kiteconfig.core.validateAppleBuildNumber
import io.github.yuroyami.kiteconfig.core.validateAppleBundleId
import io.github.yuroyami.kiteconfig.core.validateAppleMarketingVersion
import io.github.yuroyami.kiteconfig.core.validateJavaVersion
import io.github.yuroyami.kiteconfig.core.validateLogoBackgroundColorHex
import io.github.yuroyami.kiteconfig.core.validateLogoSafeZoneRatio
import io.github.yuroyami.kiteconfig.core.validateNdkVersion
import io.github.yuroyami.kiteconfig.core.validateOptInMarker
import io.github.yuroyami.kiteconfig.core.validatePublishedBuildNumber
import io.github.yuroyami.kiteconfig.core.validatePublishedVersionCode
import io.github.yuroyami.kiteconfig.core.validateSdkLevels
import io.github.yuroyami.kiteconfig.core.validateVersionCode
import io.github.yuroyami.kiteconfig.core.validateVersionName
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.provider.HasConfigurableValue
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsSubTargetContainerDsl

/**
 * Whether the typed peer-plugin adapters may run for this consumer.
 *
 * [supported] answers "is this version on the tested matrix". [ignoreGuards] is
 * the user's explicit decision to run anyway. Every adapter branch asks this one
 * function, because a branch that consults [supported] alone leaves its
 * integration silently off while the console reports that the typed
 * integrations stayed active.
 */
internal fun typedIntegrationsActive(supported: Boolean, ignoreGuards: Boolean): Boolean =
    supported || ignoreGuards

/**
 * Root aggregation plugin for the `kiteConfig` application model.
 *
 * Applying the plugin configures only provider-backed Android/KMP adapters and
 * registers read-only diagnostics plus explicitly invoked migration/install tasks.
 * It does not mutate Xcode, plist, Swift, Podfile, or launcher-icon source files
 * during ordinary compilation. Destructive capabilities default off, require
 * unambiguous project/target selectors, validate containment, and fail closed.
 *
 * The supported Gradle floor is [MIN_GRADLE], and the implementation bytecode is
 * Java 17. KGP-typed integrations require KGP to be declared in the root plugin
 * classloader; requested features fail with guidance when that contract is not met.
 */
public class KiteConfigPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        if (target != target.rootProject) {
            throw GradleException(
                "io.github.yuroyami.kiteconfig must be applied to the root project. " +
                        "Apply it in the root build.gradle.kts, not in a submodule."
            )
        }
        if (GradleVersion.current() < GradleVersion.version(MIN_GRADLE)) {
            throw GradleException(
                "kiteConfig requires Gradle $MIN_GRADLE or newer; current Gradle is " +
                    "${GradleVersion.current().version}. Upgrade the wrapper before applying the plugin."
            )
        }
        // Resolve compatibility before the first typed peer-plugin call. An
        // unsupported runtime remains observational when no related capability is
        // requested, but its adapter classes are never touched speculatively.
        val activeKgpVersion = if (KGP_ON_CLASSPATH) runtimeKgpVersion() else null
        val activeAgpVersion = if (AGP_ON_CLASSPATH) runtimeAgpVersion() else null
        val kgpAdaptersUsable = activeKgpVersion?.let(::isSupportedKgpVersion) == true
        val agpAdaptersUsable = activeAgpVersion?.let(::isSupportedAgpVersion) == true
        val agpTested = agpAdaptersUsable
        val kgpTested = kgpAdaptersUsable
        val useAgp8ClassicAdapter = activeAgpVersion
            ?.let(::parseToolVersion)
            ?.major == 8

        val reportRun = ReportInvocation(target)
        val configureOnDemand = target.gradle.startParameter.isConfigureOnDemand

        /**
         * Runs [wire] once the script can no longer change ignoreVersionGuards. A plugin on the
         * root project is applied before the kiteConfig block, so with an untested version the
         * wiring waits for the end of the root script. That is still ahead of the afterEvaluate
         * hooks of the other plugins.
         */
        fun onceGuardsAreKnown(project: Project, tested: Boolean, wire: () -> Unit) {
            if (tested || project != target || target.state.executed) {
                wire()
            } else {
                target.gradle.afterProject { if (this == target) wire() }
            }
        }

        val ext = target.extensions.create<KiteConfigExtension>("kiteConfig")
        ext.defaultIosInfoPlist.set(target.layout.projectDirectory.file("iosApp/iosApp/Info.plist"))
        ext.defaultIosPbxproj.set(
            target.layout.projectDirectory.file("iosApp/iosApp.xcodeproj/project.pbxproj"),
        )

        // Nested DSL blocks. Gradle can't decorate an abstract property of a
        // non-managed type on KiteConfigExtension, so we create them explicitly and
        // expose them via getters on the parent.
        val extAware = ext as ExtensionAware
        extAware.extensions.create<KiteConfigModulesExtension>("modules").apply {
            androidApps.convention(emptyList())
            desktopApps.convention(emptyList())
        }

        extAware.extensions.create<KiteVersionScope>("versionScope")
        extAware.extensions.create<KiteJvmScope>("jvmScope")
        extAware.extensions.create<KiteLocalesScope>("localesScope")
        extAware.extensions.create<KiteSplashScope>("splash")
        val androidExtension = extAware.extensions.create<KiteConfigAndroidExtension>("android")
        val iosExtension = extAware.extensions.create<KiteConfigIosExtension>("ios")
        (iosExtension as ExtensionAware).extensions.create<KiteInfoPlistScope>("infoPlist")
        iosExtension.xcodeTargets.convention(emptyList())
        extAware.extensions.create<KiteLogoScope>("logo")
        extAware.extensions.create<KiteConfigNativeOptInsExtension>("optIns").apply {
            builtIns.convention(true)
            markers.convention(emptyList())
            projects.convention(emptyList())
        }
        val webExtension = extAware.extensions.create<KiteConfigWebExtension>("web")
        (webExtension as ExtensionAware).extensions.create<KiteConfigIoWorkerExtension>("ioWorker").apply {
            targets.convention(emptyList())
            projects.convention(emptyList())
        }
        extAware.extensions.create<KiteConfigBuildConfigExtension>("buildConfig").apply {
            packageName.convention(KiteConfigExtension.DEFAULT_GENERATED_PACKAGE)
            className.convention("KiteBuildConfig")
            includeIdentity.convention(true)
            allowBuildCache.convention(false)
            fields.convention(emptyList())
        }
        val desktopExtension = extAware.extensions.create<KiteConfigDesktopExtension>("desktop")

        // Every platform block carries the same identity details, so the shared
        // facts and their per-platform differences read the same way everywhere.
        listOf(androidExtension, iosExtension, desktopExtension).forEach { platform ->
            (platform as ExtensionAware).extensions.create<KiteAppNameScope>("appNameDetails")
            platform.extensions.create<KiteAppIdScope>("appIdDetails")
            platform.extensions.create<KitePlatformVersionScope>("versionDetails")
            if (platform is KiteConfigAndroidExtension) {
                platform.extensions.create<KiteAndroidLocalesScope>("localesDetails")
            } else {
                platform.extensions.create<KiteLocalesScope>("localesDetails")
            }
            // A convention rather than orElse: a ListProperty is always present, so
            // this is what lets an explicitly empty list mean "no locales here"
            // instead of silently inheriting the shared one.
            platform.localesDetails.tags.convention(ext.effectiveLocales)
            if (platform !is KiteConfigIosExtension) {
                platform.extensions.create<KiteJvmScope>("jvmDetails")
            }
            if (platform is KiteConfigDesktopExtension) {
                platform.extensions.create<KiteDesktopLogoScope>("logoDetails")
            } else {
                platform.extensions.create<KiteLogoScope>("logoDetails")
            }
            if (platform is KiteConfigAndroidExtension) {
                platform.extensions.create<KiteAndroidSplashScope>("splashDetails")
            } else {
                platform.extensions.create<KiteSplashScope>("splashDetails")
            }
        }

        // The debug topic: one root block, plus a corner on each platform that has a debug build.
        val rootDebug = extAware.extensions.create<KiteDebugScope>("debug")
        val androidDebug = (androidExtension as ExtensionAware).extensions.create<KiteAndroidDebugScope>("debugDetails")
        androidDebug.buildTypes.convention(listOf("debug"))
        val iosDebug = (iosExtension as ExtensionAware).extensions.create<KiteIosDebugScope>("debugDetails")
        iosDebug.configurations.convention(listOf("Debug"))
        listOf(rootDebug, androidDebug, iosDebug).forEach { scope ->
            (scope as ExtensionAware).extensions.create<KiteAppNameScope>("appNameDetails")
            scope.extensions.create<KiteAppIdScope>("appIdDetails")
            scope.extensions.create<KiteLogoScope>("logoDetails")
        }
        // The debug catalog is the release catalog's sibling, named after it.
        ext.iosDebugAppIconDirectory.set(
            target.layout.dir(
                ext.effectiveIosAppIconDirectory.map { catalog ->
                    val release = catalog.asFile
                    release.parentFile.resolve(release.name.removeSuffix(".appiconset") + "-Debug.appiconset")
                },
            ),
        )

        // Resolve console colour once. Tasks receive only the Boolean, which keeps
        // them configuration-cache safe and stops every task action re-detecting.
        val colorSupported = target.provider {
            resolveColorSupport(
                explicit = target.providers.gradleProperty("kiteconfig.color").orNull
                    ?.let { strictBooleanProperty("kiteconfig.color", it) },
                noColorEnv = target.providers.environmentVariable("NO_COLOR").orNull,
                term = target.providers.environmentVariable("TERM").orNull,
                console = ConsoleMode.of(target.gradle.startParameter.consoleOutput.name),
            )
        }

        // Command-line mirrors: an invocation-level override always wins over
        // whatever the build script says, since their whole point is a CI run
        // overriding a checked-in build without editing it.
        // Validated eagerly, not through a lazy map: only some tasks read these,
        // so a lazy parse would accept "-Pkiteconfig.backups=treu" on one invocation
        // and silently drop backups on the next. A protection switch has to reject
        // a value it does not understand the moment it is supplied.
        target.providers.gradleProperty("kiteconfig.dryRun").orNull
            ?.let { ext.dryRunOverride.set(strictBooleanProperty("kiteconfig.dryRun", it)) }
        target.providers.gradleProperty("kiteconfig.backups").orNull
            ?.let { ext.backupsOverride.set(strictBooleanProperty("kiteconfig.backups", it)) }

        ext.defaultIosAppIconDirectory.set(
            target.layout.projectDirectory.dir("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset"),
        )
        ext.ios.apply {

            podfile.convention(target.layout.projectDirectory.file("iosApp/Podfile"))

            appDirectory.convention(target.layout.projectDirectory.dir("iosApp"))
            appIconDirectory.convention(ext.defaultIosAppIconDirectory)
        }
        // An empty list that a build script declared is an answer. This one is not.
        var localeDetectionHadNoModule = false
        // Auto-detect locales from the selected Compose resources directory's values-* children.
        ext.localesScope.tags.convention(target.provider {
            autoDetectLocales(target, ext) { localeDetectionHadNoModule = true }
        })

        // Keep the public DSL input immutable after root evaluation while still
        // allowing the plugin to resolve a uniquely detected application later.
        // Tasks consume this internal sink, never a mutable public property.
        val resolvedAndroidAppDirectory = target.objects.directoryProperty()
        // Whether the Android output sink is a real, chosen application module.
        // Defaults to false so an unresolved sink refuses to install rather than
        // quietly filling the root project with launcher resources nothing packages.
        val androidOutputApproved = target.objects.property(Boolean::class.java).convention(false)

        registerSanitizeIosTask(target, ext)
        registerSyncIosTask(target, ext)
        registerSyncIosLogoTask(target, ext)
        registerSyncIosDebugLogoTask(target, ext)
        registerSyncAndroidLogoTask(target, ext, resolvedAndroidAppDirectory, androidOutputApproved)
        registerCleanupLegacyLogoTask(target, ext, resolvedAndroidAppDirectory, androidOutputApproved)
        // One verb. kiteApply applies every selected platform's plan; the
        // per-platform tasks apply one, which is what an ordinary Android build
        // depends on so it can never drag iOS source edits along with it.
        target.tasks.register("kiteApplyAndroid") {
            group = "kiteconfig"
            description = "Applies the Android source changes: launcher icons and their ownership."
            // The logo task takes over the old icons in the same batch. A second task that removes
            // them could still run after the logo task failed.
            dependsOn("kiteInternalAndroidLogo")
        }
        target.tasks.register("kiteApplyIos") {
            group = "kiteconfig"
            description = "Applies the iOS source changes: Xcode settings, plist, catalog, launch screen."
            dependsOn("kiteInternalIosConfig", "kiteInternalPlistClean", "kiteInternalIosLogo", "kiteInternalIosDebugLogo")
        }
        target.tasks.register("kiteApply") {
            group = "kiteconfig"
            description = "Applies the configured source changes for every selected platform."
            dependsOn("kiteApplyAndroid", "kiteApplyIos")
        }
        wireAutomaticApplication(target, ext)
        val verifyTask = registerVerifyTask(target, ext, colorSupported)
        // Filled in once every project is evaluated. The report tasks read it later than that.
        var census = KiteProjectCensus()
        val kgpTypesUsable = { typedIntegrationsActive(kgpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get()) }
        var projectFindings = emptyList<String>()
        val diagnosticInputs = target.provider {
            resolveDiagnosticInputs(
                ext = ext,
                projectRootDir = target.projectDir,
                buildFile = target.buildFile,
                census = census,
                plugins = peerPlugins(),
                modelFindings = { (collectModelFindings(ext) + projectFindings).distinct() },
            )
        }
        registerDoctorTask(target, diagnosticInputs, colorSupported)
        registerCheckTask(target, diagnosticInputs, colorSupported)
        val planTask = registerPlanTask(target, colorSupported)

        target.afterEvaluate {
            // Freeze the authoritative root model before any subproject build
            // script can mutate it. Diagnostic-only invocations lock without
            // realizing values so their tasks can report provider failures.
            if (reportRun.active) {
                disallowModelChanges(ext)
                return@afterEvaluate
            }
            // Rethrown as it stands: the cause chain carries which provider failed,
            // and a build that loses it says only that a property could not be read.
            collectModelFailures(ext).firstOrNull()?.let { failure ->
                if (!reportRun.hold(failure)) throw failure
                disallowModelChanges(ext)
                return@afterEvaluate
            }
            finalizeModel(ext)
            warnAboutDisabledIoWorker(target, ext)
        }

        val detectedAndroidApplications = linkedSetOf<String>()
        val detectedAndroidProjects = linkedSetOf<String>()
        val detectedKmpProjects = linkedSetOf<String>()
        val detectedKotlinJvmProjects = linkedSetOf<String>()
        val kmpAndroidProjectsWithoutComponents = linkedSetOf<String>()
        val androidProjectsWithoutSharedClassloader = linkedSetOf<String>()
        val kmpProjectsWithoutSharedClassloader = linkedSetOf<String>()
        val detectedComposeProjects = linkedSetOf<String>()
        val appliedJvmLevels = linkedMapOf<Project, String>()
        target.allprojects {
            val consumerProject = this
            // Registered while the ROOT project is still evaluating, which is what puts
            // it ahead of the afterEvaluate the Compose plugin registers when this
            // subproject applies it. Gradle runs afterEvaluate callbacks in registration
            // order, and Compose reads its plain `var` identity fields inside its own
            // callback, so second place means every desktop identity write is ignored.
            // Moving this inside plugins.withId("org.jetbrains.compose") would do exactly
            // that: withId fires after Compose's apply() has already returned. Leave it here.
            consumerProject.afterEvaluate {
                // Compose DSL signatures mention Kotlin Gradle plugin types, so Compose
                // being visible is not on its own enough to make these calls safe.
                if (!COMPOSE_ON_CLASSPATH || !KGP_ON_CLASSPATH) return@afterEvaluate
                if (!ext.effectiveDesktopEnabled.get()) return@afterEvaluate
                DesktopWiring.write(consumerProject, ext, reportRun.active)
                DesktopWiring.wireDesktopSplash(consumerProject, ext, reportRun.active)
            }
            plugins.withId("org.jetbrains.compose") {
                detectedComposeProjects += consumerProject.path
            }
            // The Android wiring runs on the diagnostic invocations too, unlike the KGP
            // wiring below: AGP validates its DSL on every invocation, so a consumer whose
            // compileSdk lives only in kiteConfig { } would fail configuration before the
            // diagnostic task could report anything. The adapters guard each value group
            // themselves on resilient runs and skip a failing provider instead of aborting.
            plugins.withId("com.android.application") {
                detectedAndroidApplications += consumerProject.path
                detectedAndroidProjects += consumerProject.path
                val resilient = reportRun.active
                onceGuardsAreKnown(consumerProject, agpTested) {
                    if (typedIntegrationsActive(agpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                        if (useAgp8ClassicAdapter) {
                            Agp8ClassicAndroidWiringBridge.wireApplication(consumerProject, ext, resilient)
                        } else {
                            ClassicAndroidWiring.wireApplication(consumerProject, ext, resilient)
                        }
                        wireAndroidSplash(consumerProject, ext, resilient)
                        wireAndroidManifestOverlay(consumerProject, ext, resilient)
                        wireAndroidDebugIcons(consumerProject, ext, resilient)
                    } else if (!AGP_ON_CLASSPATH) {
                        androidProjectsWithoutSharedClassloader += consumerProject.path
                    }
                }
            }
            plugins.withId("com.android.library") {
                detectedAndroidProjects += consumerProject.path
                val resilient = reportRun.active
                onceGuardsAreKnown(consumerProject, agpTested) {
                    if (typedIntegrationsActive(agpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                        if (useAgp8ClassicAdapter) {
                            Agp8ClassicAndroidWiringBridge.wireLibrary(consumerProject, ext, resilient)
                        } else {
                            ClassicAndroidWiring.wireLibrary(consumerProject, ext, resilient)
                        }
                    } else if (!AGP_ON_CLASSPATH) {
                        androidProjectsWithoutSharedClassloader += consumerProject.path
                    }
                }
            }
            // AGP's KMP-native Android library plugin (com.android.kotlin.multiplatform.library)
            // exposes a different extension type than the classic com.android.library, so it needs
            // its own wiring. Common for the shared module in modern KMP setups (composeApp/shared).
            plugins.withId("com.android.kotlin.multiplatform.library") {
                detectedAndroidProjects += consumerProject.path
                val resilient = reportRun.active
                onceGuardsAreKnown(consumerProject, agpTested) {
                    if (typedIntegrationsActive(agpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                        if (!KmpAndroidLibraryWiring.apply(consumerProject, ext, resilient)) {
                            kmpAndroidProjectsWithoutComponents += consumerProject.path
                        }
                    } else if (!AGP_ON_CLASSPATH) {
                        androidProjectsWithoutSharedClassloader += consumerProject.path
                    }
                }
            }
            plugins.withId("org.jetbrains.kotlin.multiplatform") {
                detectedKmpProjects += consumerProject.path
                // KGP is compileOnly: when the consumer declares kotlin("multiplatform")
                // only in a subproject's plugins block, KGP lands in a sibling
                // classloader kiteconfig can't see, and merely CALLING a method whose
                // body references KGP types throws NoClassDefFoundError. Guard here
                // (outside any KGP-typed method) and degrade with guidance.
                onceGuardsAreKnown(consumerProject, kgpTested) {
                    if (reportRun.active) {
                        // Diagnostic/report tasks resolve provider failures themselves;
                        // do not let peer-plugin adapters pre-empt those reports.
                    } else if (typedIntegrationsActive(kgpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                        propagateInteropOptIns(consumerProject, ext)
                        // withId fires during the subproject's `plugins {}` block, BEFORE its
                        // `kotlin { js() … }` body runs. The targets container is still empty
                        // there. wireWebIoWorker snapshots targets (unlike the lazy matching{}
                        // hooks above), so defer it to afterEvaluate.
                        consumerProject.afterEvaluate {
                            applyJvmLevels(consumerProject, ext, appliedJvmLevels)
                            // The generated sources wait for projectsEvaluated: they go to the shared
                            // module, which may only be known there when it comes from detection.
                            // Configure on demand calls that hook after it resolved the task
                            // dependencies, so there the module has to be named and is wired now.
                            if (configureOnDemand) {
                                requireNamedSharedProject(ext)
                                wireWebIoWorker(consumerProject, ext)
                                wireBuildConfig(consumerProject, ext)
                            }
                        }
                    } else if (!KGP_ON_CLASSPATH) {
                        kmpProjectsWithoutSharedClassloader += consumerProject.path
                    }
                }
            }
            // Android modules get the toolchain here, whatever Kotlin plugin they use. AGP 9
            // built-in Kotlin applies no Kotlin plugin id, and AGP reads the toolchain before
            // afterEvaluate, so the value is a lazy convention set now.
            ANDROID_APP_OR_LIBRARY_IDS.forEach { pluginId ->
                plugins.withId(pluginId) {
                    if (!reportRun.active) {
                        JavaToolchainWiring.apply(
                            consumerProject,
                            consumerProject.provider { moduleToolchain(consumerProject, ext) },
                        )
                        // Built-in Kotlin has no plugin id of its own, so the hooks below miss it.
                        consumerProject.afterEvaluate {
                            if (KGP_ON_CLASSPATH && KOTLIN_PLUGIN_IDS.none(consumerProject.plugins::hasPlugin) &&
                                typedIntegrationsActive(agpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())
                            ) {
                                applyJvmLevels(consumerProject, ext, appliedJvmLevels)
                            }
                        }
                    }
                }
            }
            listOf("org.jetbrains.kotlin.android", "org.jetbrains.kotlin.jvm").forEach { pluginId ->
                plugins.withId(pluginId) {
                    detectedKotlinJvmProjects += consumerProject.path
                    onceGuardsAreKnown(consumerProject, kgpTested) {
                        if (reportRun.active) {
                            // See the KMP branch above.
                        } else if (typedIntegrationsActive(kgpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                            consumerProject.afterEvaluate {
                                applyJvmLevels(consumerProject, ext, appliedJvmLevels)
                            }
                        } else if (!KGP_ON_CLASSPATH) {
                            kmpProjectsWithoutSharedClassloader += consumerProject.path
                        }
                    }
                }
            }
        }

        reportRun.onProjectsEvaluated {
            // The KMP census is complete here, so a sole candidate becomes the shared
            // module. Pure bookkeeping, safe ahead of the diagnostic early-return; the
            // orElse chain keeps any explicit choice in front of it.
            detectedKmpProjects.singleOrNull()?.let { ext.detectedSharedProject.set(it) }
            ext.detectedSharedProject.finalizeValue()
            val diagnosticSelection = runCatching { ext.effectiveAndroidApps.get() }.getOrDefault(emptyList())
            val diagnosticApplications = diagnosticSelection.ifEmpty { detectedAndroidApplications.toList() }
            val detectedDirectories = diagnosticApplications.mapNotNull { path ->
                target.findProject(path)?.layout?.projectDirectory?.asFile
            }
            val explicitAndroidDirectory =
                runCatching { ext.effectiveAndroidAppDirectory.orNull?.asFile }.getOrNull()
            val androidAppFound = detectedAndroidApplications.isNotEmpty() || diagnosticSelection.isNotEmpty() ||
                explicitAndroidDirectory != null
            // A project that configure on demand left out can still be an application.
            if (androidAppFound || !configureOnDemand) ext.androidAppFound.set(androidAppFound)
            val manifestDirectories = detectedDirectories.ifEmpty {
                listOfNotNull(explicitAndroidDirectory)
            }
            val resourceDirectories = listOfNotNull(explicitAndroidDirectory).ifEmpty {
                detectedDirectories
            }
            verifyTask.configure {
                androidApplicationProjects.set(diagnosticApplications)
                androidAppDirectories.set(manifestDirectories.map { it.path })
            }
            // Read-only reflection, safe to run ahead of the resilient-diagnostic early
            // return below: doctor/check need the desktop-app census regardless of
            // whether this invocation is resilient. Computed once here and reused by
            // every later census read in this block, guarded the same way every time:
            // a duplicated, unguarded copy of this filter is what caused the
            // NoClassDefFoundError crash this comment used to sit next to.
            val detectedDesktopApplications = if (COMPOSE_ON_CLASSPATH) {
                detectedComposeProjects.filter { path -> target.findProject(path)?.let(DesktopWiring::isDesktopApp) == true }
            } else {
                emptyList()
            }
            val selectedDesktopApplications = runCatching { ext.effectiveDesktopApps.get() }.getOrDefault(emptyList())
            val desktopReceivers = detectedDesktopApplications
                .filter { selectedDesktopApplications.isEmpty() || it in selectedDesktopApplications }
            val desktopPackaging = desktopReceivers.mapNotNull { path ->
                target.findProject(path)?.let(DesktopWiring::packaging)
            }
            census = KiteProjectCensus(
                androidApplications = detectedAndroidApplications.toList(),
                androidProjects = detectedAndroidProjects.toList(),
                kmpProjects = detectedKmpProjects.toList(),
                kotlinJvmProjects = detectedKotlinJvmProjects.toList(),
                composeProjects = detectedComposeProjects.toList(),
                desktopApplications = detectedDesktopApplications,
                desktopFormats = desktopPackaging.takeIf { it.isNotEmpty() && it.size == desktopReceivers.size }
                    ?.flatMapTo(linkedSetOf()) { it.formats },
                desktopLinuxPackageNames = desktopPackaging.mapNotNull { it.linuxPackageName },
                kmpAndroidProjectsWithoutComponents = kmpAndroidProjectsWithoutComponents.toList(),
                androidProjectsWithoutSharedClassloader = androidProjectsWithoutSharedClassloader.toList(),
                kmpProjectsWithoutSharedClassloader = kmpProjectsWithoutSharedClassloader.toList(),
                androidAppDirectories = manifestDirectories,
                androidIconDirectories = resourceDirectories,
            )
            configurePlanTask(
                root = target,
                ext = ext,
                planTask = planTask,
                detectedApplications = detectedAndroidApplications.toList(),
                androidResourceDirectories = resourceDirectories.map { it.resolve("src/main/res") },
                diagnosticInputs = diagnosticInputs,
            )
            runCatching {
                if (ext.canonicalLocales.get().isEmpty() && localeDetectionHadNoModule) {
                    warnAboutUnreadLocales(target, ext, detectedKmpProjects)
                }
            }
            if (reportRun.active) {
                // The rules a build would stop on, collected for the report instead of thrown.
                projectFindings = collectProjectFailures(target, ext, census, kgpTypesUsable)
                    .map(::diagnosticExceptionSummary)
                return@onProjectsEvaluated
            }
            appliedJvmLevels.forEach(::reportReplacedJvmTarget)
            // Locales resolve from the shared module, so they only become knowable
            // once the census above has run. Lock the list here rather than on
            // first read: a build script that reads it earlier would otherwise
            // freeze an empty list for the whole build.
            //
            // This sits below the resilient bail-out on purpose. Finalizing forces
            // the detection convention, which can throw, and kiteDoctor exists to
            // report a broken model rather than die inside configuration.
            // A platform list falls back to the shared list, so it settles at the same moment.
            ext.localeTagLists.forEach { it.finalizeValue() }
            val projectFailures = collectProjectFailures(target, ext, census, kgpTypesUsable)
            // An alias that runs only report tasks goes on after a failure, and reports all of them.
            projectFindings = projectFailures.map(::diagnosticExceptionSummary)
            projectFailures.firstOrNull()?.let { throw it }

            val selectedApplications = if (needsAndroidApplicationSelection(ext) || ext.effectiveAndroidLogoInstall.get()) {
                ext.effectiveAndroidApps.get()
            } else {
                emptyList()
            }
            val resolvedApplicationPath = selectedApplications.singleOrNull()
                ?: detectedAndroidApplications.singleOrNull()
            // Fall back to the root directory rather than guessing a folder name:
            // 3.0 detects the application project instead of assuming "androidApp".
            val detectedDirectory = resolvedApplicationPath
                ?.let(target::findProject)
                ?.layout
                ?.projectDirectory
                ?: target.layout.projectDirectory
            resolvedAndroidAppDirectory.set(ext.effectiveAndroidAppDirectory.orElse(detectedDirectory))
            resolvedAndroidAppDirectory.finalizeValue()
            // The root directory is only a legitimate sink when the root really is the
            // Android application, or when the build named a directory outright.
            androidOutputApproved.set(
                ext.effectiveAndroidAppDirectory.isPresent ||
                    resolvedApplicationPath != null ||
                    target.plugins.hasPlugin("com.android.application"),
            )
            androidOutputApproved.finalizeValue()

            if (ext.effectiveIgnoreVersionGuards.get()) {
                val offMatrix = buildList {
                    activeAgpVersion?.takeIf { !isSupportedAgpVersion(it) }?.let { add("AGP $it") }
                    activeKgpVersion?.takeIf { !isSupportedKgpVersion(it) }?.let { add("KGP $it") }
                    if (COMPOSE_ON_CLASSPATH) {
                        runtimeComposeVersion()?.takeIf { !isSupportedComposeVersion(it) }?.let { add("Compose $it") }
                    }
                }
                if (offMatrix.isNotEmpty()) {
                    target.logger.warn(
                        "[kiteConfig] ignoreVersionGuards is on: " + offMatrix.joinToString() +
                            " is outside the tested range. Typed integrations stay active; " +
                            "breakage on these versions is expected to be yours to keep.",
                    )
                }
            }
            // Shared-scoped generation, wired once the shared module is settled. Each
            // function still self-selects (web can name projects beyond the shared one),
            // so simply offer every detected KMP project.
            if (typedIntegrationsActive(kgpAdaptersUsable, ext.effectiveIgnoreVersionGuards.get())) {
                detectedKmpProjects.forEach { path ->
                    target.findProject(path)?.let { kmpProject ->
                        wireWebIoWorker(kmpProject, ext)
                        wireBuildConfig(kmpProject, ext)
                    }
                }
            }
        }
    }

    // --- Native interop opt-in propagation ----------------------------------

    /**
     * Add the interop opt-in markers to every Kotlin/Native compilation, so
     * cinterop / Obj-C call sites don't each need an `@OptIn`. Scoped to native
     * targets, where the markers resolve. Elsewhere they are absent and harmless.
     */
    private fun propagateInteropOptIns(project: Project, ext: KiteConfigExtension) {
        val kmp = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
        val markers = project.provider {
            val selectedProjects = ext.effectiveNativeOptInProjects.get().ifEmpty {
                listOfNotNull(ext.effectiveSharedProjectPath.orNull)
            }
            if (ext.effectiveNativeOptInsEnabled.get() && project.path in selectedProjects) {
                interopOptIns(ext.effectiveNativeOptInMarkers.get(), ext.effectiveNativeOptInBuiltIns.get())
            } else {
                emptyList()
            }
        }
        kmp.targets.matching { it.platformType == KotlinPlatformType.native }.configureEach {
            compilations.configureEach {
                compileTaskProvider.configure {
                    compilerOptions.optIn.addAll(markers)
                }
            }
        }
    }

    // --- Configure on demand ------------------------------------------------

    /** Without every project configured, nothing can detect the module that gets generated sources. */
    private fun requireNamedSharedProject(ext: KiteConfigExtension) {
        if (ext.modules.shared.isPresent) return
        val feature = when {
            ext.effectiveBuildConfigEnabled.get() -> "buildConfig { }"
            ext.effectiveIoWorkerEnabled.get() && ext.effectiveIoWorkerProjects.get().isEmpty() -> "web { ioWorker { } }"
            else -> return
        }
        throw GradleException(
            "kiteConfig { $feature } cannot detect the shared module with configure on demand, because Gradle " +
                "does not configure every project. Name it with modules { shared = \":shared\" }, or turn " +
                "configure on demand off.",
        )
    }

    // --- Web IO worker generation -------------------------------------------

    /**
     * Generate the inline Web Worker offload helper into each explicitly selected
     * Kotlin/JS target source set when
     * `kiteConfig { web { ioWorker { enabled = true } } }`. wasmJs and non-JS selectors
     * are rejected.
     */
    private fun wireWebIoWorker(project: Project, ext: KiteConfigExtension) {
        if (!ext.effectiveIoWorkerEnabled.get()) return
        // Configure on demand has two moments that can wire a module.
        if (project.tasks.names.any { it.startsWith("kiteInternalIoWorker") }) return
        val selectedProjects = ext.effectiveIoWorkerProjects.get().ifEmpty {
            listOfNotNull(ext.effectiveSharedProjectPath.orNull)
        }
        if (project.path !in selectedProjects) return
        val kmp = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
        // Derive the source set + compile task from each js target's ACTUAL name,
        // so a custom-named target (`js("web")` → webMain / compileKotlinWeb) is
        // wired too, instead of silently no-op'ing on a hardcoded `js()` name.
        ioWorkerTargetNames(project, ext).forEach { name ->
            val capital = name.replaceFirstChar { it.uppercase() }
            val genDir = project.layout.buildDirectory.dir("generated/kiteconfig/${name}Main/kotlin")
            val genTask = project.tasks.register<GenerateIoWorkerTask>("kiteInternalIoWorker$capital") {
                workerPackage.set(ext.effectiveIoWorkerPackage)
                outputDir.set(genDir)
                dryRun.set(ext.effectiveDryRun)
            }
            // srcDir(taskProvider.flatMap { output }) carries the task dependency to
            // EVERY consumer of the source set (compile, sourcesJar, dokka, IDE
            // import), not just a name-matched compile task.
            kmp.sourceSets.matching { it.name == "${name}Main" }.configureEach {
                kotlin.srcDir(genTask.flatMap { it.outputDir })
            }
        }
    }

    /**
     * The Kotlin/JS browser targets of [project] that get the worker. Throws when the selection is
     * not one a build can use. It returns names, because a KGP type in a signature here would stop
     * Gradle from loading this plugin when KGP is absent.
     */
    private fun ioWorkerTargetNames(project: Project, ext: KiteConfigExtension): List<String> {
        val kmp = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return emptyList()
        val requestedNames = ext.effectiveIoWorkerTargets.get()
        if (requestedNames.isEmpty()) {
            throw GradleException(
                "kiteConfig web worker generation is enabled for ${project.path}, but no browser target " +
                    "was selected. Add web { ioWorker { targets(\"js\") } } with the exact Kotlin/JS " +
                    "browser target name. Browser capability is never inferred."
            )
        }
        if (requestedNames.any { it.isBlank() } || requestedNames.distinct().size != requestedNames.size) {
            throw GradleException(
                "kiteConfig { web { ioWorker { targets } } } must contain unique, non-blank target names."
            )
        }
        val allTargetsByName = kmp.targets.associateBy { it.targetName }
        val invalidTargets = requestedNames.filter { allTargetsByName[it]?.platformType != KotlinPlatformType.js }
        if (invalidTargets.isNotEmpty()) {
            throw GradleException(
                "kiteConfig { web { ioWorker { targets } } } named ${invalidTargets.joinToString()} in " +
                    "${project.path}, which are not Kotlin/JS targets. wasmJs is unsupported."
            )
        }
        val jsTargets = requestedNames.map { allTargetsByName.getValue(it) }

        // The helper needs Worker, Blob, and object URLs, none of which exist in
        // Node. Naming a Node-only target used to generate code that compiled and
        // then failed at runtime, which is the worst place to find out.
        // Only inline operations here, and only String afterwards. A lambda over a
        // KGP type becomes a synthetic method whose signature names that type, and
        // Gradle then cannot decorate this plugin at all when KGP is absent.
        val nodeOnly = jsTargets
            .filter { (it as? KotlinJsSubTargetContainerDsl)?.isBrowserConfigured == false }
            .map { it.targetName }
        if (nodeOnly.isNotEmpty()) {
            throw GradleException(
                "kiteConfig { web { ioWorker { targets } } } named ${nodeOnly.joinToString()} in " +
                    "${project.path}, which declare nodejs() and not browser(). The generated helper " +
                    "needs the browser Worker and Blob APIs. Add browser() to that target, or name a " +
                    "target that has it."
            )
        }

        return requestedNames
    }

    // --- Runtime build-config generation ------------------------------------

    /**
     * Generate the runtime build-config object into the shared
     * module's `commonMain`. Scoped to the resolved shared project path,
     * KGP-guarded by the caller, and called once every project is evaluated, because
     * the shared module can come from detection.
     */
    private fun wireBuildConfig(project: Project, ext: KiteConfigExtension) {
        val cfg = ext.buildConfig
        if (!ext.effectiveBuildConfigEnabled.get()) return
        if ("kiteInternalBuildConfig" in project.tasks.names) return
        if (!ext.effectiveSharedProjectPath.isPresent || project.path != ext.effectiveSharedProjectPath.get()) return
        val kmp = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return

        val genDir = project.layout.buildDirectory.dir("generated/kiteconfig/commonMain/kotlin")
        val genTask = project.tasks.register<GenerateBuildConfigTask>("kiteInternalBuildConfig") {
            packageName.set(cfg.packageName)
            className.set(cfg.className)
            includeIdentity.set(cfg.includeIdentity)
            allowBuildCache.set(cfg.allowBuildCache)
            appName.set(ext.effectiveAppName.orElse(""))
            versionName.set(ext.effectiveVersion.orElse(""))
            versionCode.set(ext.effectiveAndroidVersionCode.orElse(0))
            androidApplicationId.set(ext.androidApplicationId.orElse(""))
            iosBundleId.set(ext.iosBundleId.orElse(""))
            locales.set(ext.canonicalLocales)
            identityInputs.set(project.provider {
                if (!cfg.includeIdentity.get()) {
                    emptyList()
                } else {
                    listOf(
                        ext.effectiveAppName.orNull.orEmpty(),
                        ext.effectiveVersion.orNull.orEmpty(),
                        ext.effectiveAndroidVersionCode.orNull?.toString().orEmpty(),
                        ext.androidApplicationId.orNull.orEmpty(),
                        ext.iosBundleId.orNull.orEmpty(),
                    ) + ext.canonicalLocales.get()
                }
            })
            customFields.set(cfg.fields)
            outputDir.set(genDir)
            dryRun.set(ext.effectiveDryRun)
        }
        kmp.sourceSets.matching { it.name == "commonMain" }.configureEach {
            kotlin.srcDir(genTask.flatMap { it.outputDir })
        }
    }

    // --- Locale auto-detection ----------------------------------------------

    private fun autoDetectLocales(root: Project, ext: KiteConfigExtension, onNoModule: () -> Unit): List<String> {
        val composeRes = when {
            ext.effectiveComposeResources.isPresent -> ext.effectiveComposeResources.get().asFile
            ext.effectiveSharedProjectPath.isPresent -> {
                val sharedProject = root.findProject(ext.effectiveSharedProjectPath.get()) ?: return emptyList()
                sharedProject.projectDir.resolve("src/commonMain/composeResources")
            }
            else -> {
                onNoModule()
                return emptyList()
            }
        }
        return detectComposeResourceLocales(composeRes)
    }

    /** Several KMP modules leave locale detection without a module to read, which looks like no locales at all. */
    private fun warnAboutUnreadLocales(root: Project, ext: KiteConfigExtension, kmpProjects: Set<String>) {
        if (kmpProjects.size < 2 || !ext.localesFlowsAnywhere().get()) return
        val translated = kmpProjects.filter { path ->
            val module = root.findProject(path) ?: return@filter false
            detectComposeResourceLocales(module.projectDir.resolve("src/commonMain/composeResources")).isNotEmpty()
        }
        if (translated.isEmpty()) return
        root.logger.warn(
            "[kiteConfig] No locales were detected: ${kmpProjects.size} modules apply Kotlin Multiplatform, so none " +
                "is read. ${translated.joinToString()} has translated Compose resources. Name the module with " +
                "modules { shared = \"${translated.first()}\" }, or list the languages with locales { tags }.",
        )
    }

    // --- Task registration --------------------------------------------------

    private fun registerSanitizeIosTask(
        root: Project,
        ext: KiteConfigExtension,
    ): TaskProvider<SanitizeIosProjectTask> =
        root.tasks.register<SanitizeIosProjectTask>("kiteInternalPlistClean") {
            val runCondition = KiteOperationPlanner.enabled(ext, KiteOperation.IOS_PLIST)
            onlyIf { runCondition.get() }
            // kiteInternalIosConfig plans the same plist keys. This task plans after that one
            // has written, so it reads the new file and has nothing left to change.
            mustRunAfter("kiteInternalIosConfig")
            projectRootDir.set(root.layout.projectDirectory)
            infoPlistFile.set(ext.effectiveIosInfoPlist)
            infoPlistExplicit.set(ext.effectiveIosInfoPlistExplicit)
            pbxprojFile.set(ext.effectiveIosPbxproj)
            targetNames.set(ext.effectiveIosTargets)
            propagateAppName.set(ext.effectiveAppNameFor(KitePlatform.IOS).map { ext.appNameFlowsTo(KitePlatform.IOS).get() }.orElse(false))
            propagateMarketingVersion.set(
                ext.effectiveIosMarketingVersion.map { ext.versionFlowsTo(KitePlatform.IOS).get() }.orElse(false)
            )
            propagateBuildNumber.set(
                ext.effectiveIosBuildNumber.map { ext.versionFlowsTo(KitePlatform.IOS).get() }.orElse(false)
            )
            usesNonExemptEncryption.set(ext.effectiveNonExemptEncryption)
            proMotion120Hz.set(ext.effectiveProMotion)
            locales.set(ext.canonicalLocalesFor(KitePlatform.IOS))
            propagateLocaleList.set(
                ext.canonicalLocalesFor(KitePlatform.IOS).map { it.isNotEmpty() && ext.localesFlowsTo(KitePlatform.IOS).get() },
            )
            dryRun.set(ext.effectiveDryRun)
            backup.set(ext.effectiveBackups)
        }

    private fun registerSyncIosTask(
        root: Project,
        ext: KiteConfigExtension,
    ): TaskProvider<SyncIosConfigTask> =
        root.tasks.register<SyncIosConfigTask>("kiteInternalIosConfig") {
            val runCondition = KiteOperationPlanner.enabled(ext, KiteOperation.IOS_PROJECT)
            onlyIf { runCondition.get() }
            projectRootDir.set(root.layout.projectDirectory)
            pbxprojFile.set(ext.effectiveIosPbxproj)
            infoPlistFile.set(ext.effectiveIosInfoPlist)
            infoPlistExplicit.set(ext.effectiveIosInfoPlistExplicit)
            pbxprojExplicit.set(ext.effectiveIosPbxprojExplicit)
            podfile.set(ext.effectiveIosPodfile)
            iosAppDir.set(ext.effectiveIosAppDirectory)
            appiconsetDir.set(ext.effectiveIosAppIconDirectory)
            marketingVersion.set(ext.deliveredVersion(KitePlatform.IOS))
            buildNumber.set(ext.deliveredBuildNumber(KitePlatform.IOS))
            appName.set(ext.deliveredAppName(KitePlatform.IOS))
            bundleId.set(ext.iosBundleId)
            locales.set(ext.deliveredLocales(KitePlatform.IOS))
            targetNames.set(ext.effectiveIosTargets)
            iosSharedModuleName.set(ext.effectiveIosSharedModuleName)
            iosPreviousSharedModuleName.set(ext.effectiveIosPreviousSharedModuleName)
            debugConfigurationNames.set(ext.effectiveIosDebugConfigurations)
            debugBundleId.set(
                ext.effectiveDebugAppIdFor(KitePlatform.IOS).map { id -> id.takeIf { ext.debugAppIdFlowsTo(KitePlatform.IOS).get() } },
            )
            debugAppName.set(
                ext.effectiveDebugAppNameFor(KitePlatform.IOS).map { name -> name.takeIf { ext.debugAppNameFlowsTo(KitePlatform.IOS).get() } },
            )
            debugAppIconName.set(
                ext.iosDebugAppIconDirectory.map { dir ->
                    if (ext.debugLogoFlowsTo(KitePlatform.IOS).get()) iosAppIconCatalogName(dir.asFile.name) else null
                },
            )
            propagateVersion.set(ext.versionFlowsTo(KitePlatform.IOS))
            propagateAppName.set(ext.effectiveAppNameFor(KitePlatform.IOS).map { ext.appNameFlowsTo(KitePlatform.IOS).get() }.orElse(false))
            propagateBundleId.set(ext.iosBundleId.map { ext.appIdFlowsTo(KitePlatform.IOS).get() }.orElse(false))
            propagateLocaleList.set(
                ext.canonicalLocalesFor(KitePlatform.IOS).map { it.isNotEmpty() && ext.localesFlowsTo(KitePlatform.IOS).get() }
            )
            propagateSharedModule.set(ext.effectivePropagateSharedModule)
            propagateLogo.set(ext.effectiveIosLogoInstall)
            splashEnabled.set(ext.effectiveIosSplash)
            splashColor.set(ext.effectiveSplashColorFor(KitePlatform.IOS))
            splashDarkColor.set(ext.effectiveSplashDarkColorFor(KitePlatform.IOS))
            splashImage.set(ext.effectiveSplashImageFor(KitePlatform.IOS))
            splashDarkImage.set(ext.effectiveSplashDarkImageFor(KitePlatform.IOS))
            sanitizeSourcePlist.set(ext.effectiveSanitizeIosProject)
            usesNonExemptEncryption.set(ext.effectiveNonExemptEncryption)
            proMotion120Hz.set(ext.effectiveProMotion)
            dryRun.set(ext.effectiveDryRun)
            backup.set(ext.effectiveBackups)
        }

    private fun registerSyncIosLogoTask(
        root: Project,
        ext: KiteConfigExtension,
    ): TaskProvider<SyncIosLogoTask> =
        root.tasks.register<SyncIosLogoTask>("kiteInternalIosLogo") {
            val runCondition = KiteOperationPlanner.enabled(ext, KiteOperation.IOS_APP_ICON)
            val noProject = ext.effectiveIosLogoInstall.zip(ext.iosAppFound) { wanted, found -> wanted && !found }
            onlyIf {
                if (noProject.get()) {
                    logger.lifecycle(
                        "[kiteConfig] iOS icon skipped: there is no Xcode project and no asset catalog at the default " +
                            "paths. Set ios { pbxproj } or ios { appIconDirectory } if yours is elsewhere.",
                    )
                }
                runCondition.get()
            }
            foregroundPng.set(ext.effectiveLogoForegroundFor(KitePlatform.IOS))
            projectRootDir.set(root.layout.projectDirectory)
            backgroundPng.fileProvider(ext.effectiveLogoBackgroundImageFor(KitePlatform.IOS))
            backgroundColorHex.set(ext.effectiveLogoBackgroundColorFor(KitePlatform.IOS))
            foregroundScale.set(ext.effectiveLogoScaleFor(KitePlatform.IOS))
            overlayPng.set(ext.effectiveLogoOverlayFor(KitePlatform.IOS))
            appiconsetDir.set(ext.effectiveIosAppIconDirectory)
            pbxprojFile.set(ext.effectiveIosPbxproj)
            targetNames.set(ext.effectiveIosTargets)
            outputFiles.from(ext.effectiveIosAppIconDirectory.map { dir -> SyncIosLogoTask.OUTPUT_FILE_NAMES.map { dir.file(it) } })
            dryRun.set(ext.effectiveDryRun)
            backup.set(ext.effectiveBackups)
        }

    /**
     * The debug catalog installer: the release task class pointed at the sibling
     * catalog, with an install switch that takes the catalog back out when off.
     */
    private fun registerSyncIosDebugLogoTask(
        root: Project,
        ext: KiteConfigExtension,
    ): TaskProvider<SyncIosLogoTask> =
        root.tasks.register<SyncIosLogoTask>("kiteInternalIosDebugLogo") {
            val installCondition = KiteOperationPlanner.enabled(ext, KiteOperation.IOS_DEBUG_APP_ICON)
            val removalCondition = KiteOperationPlanner.enabled(ext, KiteOperation.IOS_DEBUG_APP_ICON_REMOVAL)
            onlyIf { installCondition.get() || removalCondition.get() }
            description = "Composite the debug icon into the iOS AppIcon-Debug.appiconset, or remove it when off."
            debugVariant.set(true)
            install.set(installCondition)
            foregroundPng.set(ext.effectiveDebugLogoForegroundFor(KitePlatform.IOS))
            projectRootDir.set(root.layout.projectDirectory)
            backgroundPng.fileProvider(ext.effectiveDebugLogoBackgroundImageFor(KitePlatform.IOS))
            backgroundColorHex.set(ext.effectiveDebugLogoBackgroundColorFor(KitePlatform.IOS))
            foregroundScale.set(ext.effectiveDebugLogoScaleFor(KitePlatform.IOS))
            overlayPng.set(ext.effectiveDebugLogoOverlayFor(KitePlatform.IOS))
            appiconsetDir.set(ext.iosDebugAppIconDirectory)
            pbxprojFile.set(ext.effectiveIosPbxproj)
            targetNames.set(ext.effectiveIosTargets)
            outputFiles.from(ext.iosDebugAppIconDirectory.map { dir -> SyncIosLogoTask.OUTPUT_FILE_NAMES.map { dir.file(it) } })
            dryRun.set(ext.effectiveDryRun)
            backup.set(ext.effectiveBackups)
        }

    private fun registerSyncAndroidLogoTask(
        root: Project,
        ext: KiteConfigExtension,
        resolvedAndroidAppDirectory: org.gradle.api.file.DirectoryProperty,
        androidOutputApproved: Provider<Boolean>,
    ): TaskProvider<SyncAndroidLogoTask> =
        root.tasks.register<SyncAndroidLogoTask>("kiteInternalAndroidLogo") {
            val runCondition = KiteOperationPlanner.enabled(ext, KiteOperation.ANDROID_LAUNCHER_ICON)
            val noApplication = ext.effectiveAndroidLogoInstall
                .zip(ext.androidAppFound.orElse(true)) { wanted, found -> wanted && !found }
            onlyIf {
                if (noApplication.get()) {
                    logger.lifecycle(
                        "[kiteConfig] Android icon skipped: no project applies com.android.application. " +
                            "Name the directory with modules { androidAppDirectory } if there is one.",
                    )
                }
                runCondition.get()
            }
            foregroundPng.set(ext.effectiveLogoForegroundFor(KitePlatform.ANDROID))
            projectRootDir.set(root.layout.projectDirectory)
            backgroundPng.fileProvider(ext.effectiveLogoBackgroundImageFor(KitePlatform.ANDROID))
            backgroundColorHex.set(ext.effectiveLogoBackgroundColorFor(KitePlatform.ANDROID))
            safeZoneRatio.set(ext.effectiveLogoSafeZone)
            overlayPng.set(ext.effectiveLogoOverlayFor(KitePlatform.ANDROID))
            emitMonochrome.set(ext.android.compileSdk.map { it >= 33 }.orElse(false))
            backup.set(ext.effectiveBackups)
            outputSinkApproved.set(androidOutputApproved)
            dryRun.set(ext.effectiveDryRun)
            // Resolve lazily: androidAppModule may not be set yet at register time.
            val resDir = resolvedAndroidAppDirectory.dir("src/main/res")
            androidResDir.set(resDir)
            outputFiles.from(resDir.map { dir -> SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS.map { dir.file(it) } })
        }

    private fun registerCleanupLegacyLogoTask(
        root: Project,
        ext: KiteConfigExtension,
        resolvedAndroidAppDirectory: org.gradle.api.file.DirectoryProperty,
        androidOutputApproved: Provider<Boolean>,
    ): TaskProvider<CleanupLegacyAppLogoArtifactsTask> =
        root.tasks.register<CleanupLegacyAppLogoArtifactsTask>("kiteInternalLegacyIconCleanup") {
            val runCondition = KiteOperationPlanner.enabled(ext, KiteOperation.ANDROID_LEGACY_ICONS)
            onlyIf { runCondition.get() }
            // Both tasks take the Android logo ownership lock. A fixed order keeps each run the same.
            mustRunAfter("kiteInternalAndroidLogo")
            projectRootDir.set(root.layout.projectDirectory)
            dryRun.set(ext.effectiveDryRun)
            outputSinkApproved.set(androidOutputApproved)
            androidResDir.set(resolvedAndroidAppDirectory.dir("src/main/res"))
        }

    private fun registerVerifyTask(
        root: Project,
        ext: KiteConfigExtension,
        colorSupported: Provider<Boolean>,
    ): TaskProvider<KiteConfigVerifyTask> =
        root.tasks.register<KiteConfigVerifyTask>("kiteVerify") {
            colorEnabled.set(colorSupported)
            projectRootDir.set(root.layout.projectDirectory)
            appName.set(ext.effectiveAppName)
            versionName.set(ext.effectiveVersion)
            platformValues.set(root.provider { platformDifferences(ext) })
            versionCode.set(root.resilientValue { ext.effectiveAndroidVersionCode.orNull })
            androidApplicationId.set(ext.androidApplicationId)
            iosBundleId.set(ext.iosBundleId)
            locales.set(ext.canonicalLocales)
            iosSharedModuleName.set(ext.effectiveIosSharedModuleName)
            pbxprojFile.set(ext.effectiveIosPbxproj)
            infoPlistFile.set(ext.effectiveIosInfoPlist)
            podfile.set(ext.effectiveIosPodfile)
            compileSdk.set(ext.android.compileSdk)
            minSdk.set(ext.android.minSdk)
            targetSdk.set(ext.android.targetSdk)
            ndkVersion.set(ext.android.ndk)
            javaVersion.set(ext.effectiveJvmTarget)
            propagateInteropOptIns.set(ext.effectiveNativeOptInsEnabled)
            generateIoWorker.set(ext.effectiveIoWorkerEnabled)
            logoForeground.set(ext.declared(ext.effectiveLogoForeground))
            logoBackground.set(ext.declared(ext.effectiveLogoBackground))
            logoBackgroundColor.set(ext.effectiveLogoBackgroundColor)
            desktopBundleId.set(root.resilientValue { ext.desktopBundleId.orNull })
            desktopBuildNumber.set(root.resilientValue { ext.effectiveDesktopBuildNumber.orNull })
            // Mirrors the KTCNFG087 PASS gate exactly, so verify and doctor never show
            // conflicting states for the same inputs: desktop enabled, derivation
            // opted in, bundle-id propagation on, and an appId to derive from.
            desktopUpgradeCode.set(root.resilientValue {
                if (ext.effectiveDesktopEnabled.get() &&
                    ext.desktop.deriveUpgradeUuid.getOrElse(false) &&
                    ext.appIdReaches(KitePlatform.DESKTOP)
                ) {
                    deriveUpgradeUuid(ext.upgradeUuidSeed.get())
                } else {
                    null
                }
            })
            // Mirrors the KTCNFG086 gate: an explicit override always wins, otherwise
            // the derived slug, so a release engineer sees exactly what will apply.
            desktopLinuxPackageName.set(root.resilientValue {
                if (ext.effectiveDesktopEnabled.get() &&
                    ext.appNameFlowsTo(KitePlatform.DESKTOP).get() &&
                    ext.effectiveAppNameFor(KitePlatform.DESKTOP).isPresent
                ) {
                    ext.desktop.linuxPackageName.orNull ?: deriveLinuxPackageName(ext.effectiveAppNameFor(KitePlatform.DESKTOP).get())
                } else {
                    null
                }
            })
            desktopIcons.set(ext.effectiveDesktopIcons)
            debugAndroidAppName.set(ext.debugAppNameOverrideFor(KitePlatform.ANDROID))
            debugIosAppName.set(ext.debugAppNameOverrideFor(KitePlatform.IOS))
            debugAndroidApplicationId.set(root.resilientValue { ext.debugAppIdOverrideFor(KitePlatform.ANDROID).orNull })
            debugIosBundleId.set(root.resilientValue { ext.debugAppIdOverrideFor(KitePlatform.IOS).orNull })
            debugAndroidIcon.set(root.resilientValue { ext.debugLogoFlowsTo(KitePlatform.ANDROID).orNull })
            debugIosIcon.set(root.resilientValue { ext.debugLogoFlowsTo(KitePlatform.IOS).orNull })
        }

    /** What a platform receives where it differs from the shared value, plus the iOS build number. */
    private fun platformDifferences(ext: KiteConfigExtension): Map<String, String> = buildMap {
        fun read(value: Provider<String>) = runCatching { value.orNull }.getOrNull()
        val sharedName = read(ext.effectiveAppName)
        val sharedVersion = read(ext.effectiveVersion)
        val sharedLocales = runCatching { ext.canonicalLocales.get() }.getOrDefault(emptyList())
        KitePlatform.entries.forEach { platform ->
            val label = platform.name.lowercase()
            read(ext.deliveredAppName(platform))?.takeIf { it != sharedName }?.let { put("appName ($label)", it) }
            read(ext.deliveredVersion(platform))?.takeIf { it != sharedVersion }?.let { put("version ($label)", it) }
            if (platform == KitePlatform.IOS) {
                read(ext.deliveredBuildNumber(platform))?.let { put("buildNumber ($label)", it) }
            }
            runCatching { ext.deliveredLocales(platform).get() }.getOrDefault(emptyList())
                .takeIf { it.isNotEmpty() && it != sharedLocales }
                ?.let { put("locales ($label)", it.joinToString()) }
        }
    }

    private fun registerDoctorTask(
        root: Project,
        resolvedInputs: Provider<KiteConfigDiagnosticInputs>,
        colorSupported: Provider<Boolean>,
    ): TaskProvider<KiteConfigDoctorTask> =
        root.tasks.register<KiteConfigDoctorTask>("kiteDoctor") {
            colorEnabled.set(colorSupported)
            diagnosticInputs.set(resolvedInputs)
        }

    private fun registerCheckTask(
        root: Project,
        resolvedInputs: Provider<KiteConfigDiagnosticInputs>,
        colorSupported: Provider<Boolean>,
    ): TaskProvider<KiteConfigCheckTask> =
        root.tasks.register<KiteConfigCheckTask>("kiteCheck") {
            colorEnabled.set(colorSupported)
            diagnosticInputs.set(resolvedInputs)
        }

    private fun registerPlanTask(
        root: Project,
        colorSupported: Provider<Boolean>,
    ): TaskProvider<KiteConfigPlanTask> =
        root.tasks.register<KiteConfigPlanTask>("kitePlan") {
            colorEnabled.set(colorSupported)
        }

    private fun configurePlanTask(
        root: Project,
        ext: KiteConfigExtension,
        planTask: TaskProvider<KiteConfigPlanTask>,
        detectedApplications: List<String>,
        androidResourceDirectories: List<java.io.File>,
        diagnosticInputs: Provider<KiteConfigDiagnosticInputs>,
    ) {
        val plan = root.provider {
            KiteOperationPlanner.derive(root, ext, detectedApplications, androidResourceDirectories)
        }
        planTask.configure {
            operations.set(plan.map { derived -> derived.operations.map { it.description } })
            notes.set(
                plan.map { derived ->
                    derived.operations.map { "${it.description}: ${derived.reasons.getValue(it)}" }
                },
            )
            mutationPaths.set(plan.map { it.paths })
            selectedTargets.set(plan.map { it.targets })
            policies.set(plan.map { it.policies })
            pendingInputs.set(
                plan.zip(diagnosticInputs) { derived, inputs -> resolvePendingInputs(ext, derived.operations, inputs.context) },
            )
        }
    }

    /**
     * Hooks automatic application onto each platform's ordinary build.
     *
     * Android app `preBuild` pulls the Android plan; the iOS framework link and
     * embed tasks pull the iOS plan. Kotlin IDE import also pulls the iOS plan,
     * before Xcode loads its project. Android builds stay platform-scoped and do
     * not edit iOS source files.
     *
     * Gates stay lazy, so a project that never sets `autoApply` adds no
     * dependency at all.
     */
    private fun wireAutomaticApplication(root: Project, ext: KiteConfigExtension) {
        // A plugin on the root project can create these tasks before the kiteConfig block runs, so
        // the switch is read when Gradle builds the task graph.
        fun applyWhen(task: String, switch: Provider<Boolean>) = root.provider {
            if (switch.get()) listOf(root.tasks.named(task)) else emptyList<Any>()
        }
        root.allprojects(Action {
            tasks.matching { it.name == "preBuild" }.configureEach(Action {
                dependsOn(applyWhen("kiteApplyAndroid", ext.effectiveAutoRewriteLogo))
            })
            tasks.matching(::isIosBuildEntry).configureEach(Action {
                dependsOn(applyWhen("kiteApplyIos", ext.effectiveAutoRewriteXcode))
            })
        })
    }

    /** The tasks that the IDE and Xcode start, and the link tasks behind every iOS framework. */
    private fun isIosBuildEntry(task: Task): Boolean {
        val name = task.name
        return name == "prepareKotlinIdeaImport" ||
            name == "embedSwiftExportForXcode" ||
            (name.startsWith("embedAndSign") && name.endsWith("AppleFrameworkForXcode")) ||
            (name.startsWith("link") && name.contains("Framework") && name.contains("Ios")) ||
            // A target can have any name, so the type of the task decides when it can be read.
            (KGP_ON_CLASSPATH && NativeLinkTasks.linksIosFramework(task))
    }

    /** Targets or a package without `enabled = true` generate nothing, so say it once. */
    private fun warnAboutDisabledIoWorker(root: Project, ext: KiteConfigExtension) {
        val worker = ext.web.ioWorker
        val configured = worker.targets.get().isNotEmpty() || worker.projects.get().isNotEmpty() ||
            worker.packageName.isPresent
        if (configured && !ext.effectiveIoWorkerEnabled.get()) {
            root.logger.warn(
                "[kiteConfig] web { ioWorker { } } is configured but not enabled, so no worker is generated. " +
                    "Add enabled = true to the block.",
            )
        }
    }

    /**
     * The platform whose `jvm { }` values [project] takes: Android for a module with an
     * Android plugin, desktop for a Compose desktop application, otherwise none (the shared values).
     */
    private fun jvmPlatformOf(project: Project): KitePlatform? = when {
        ANDROID_PLUGIN_IDS.any(project.plugins::hasPlugin) -> KitePlatform.ANDROID
        COMPOSE_ON_CLASSPATH && project.plugins.hasPlugin("org.jetbrains.compose") &&
            runCatching { DesktopWiring.isDesktopApp(project) }.getOrDefault(false) -> KitePlatform.DESKTOP
        else -> null
    }

    /** Applies the bytecode level and the toolchain that [project] gets. Only called with KGP loadable. */
    private fun applyJvmLevels(project: Project, ext: KiteConfigExtension, appliedLevels: MutableMap<Project, String>) {
        // Two plugin hooks can fire for one module, so the levels are applied once.
        val extra = project.extensions.extraProperties
        if (extra.has(JVM_LEVELS_APPLIED)) return
        extra.set(JVM_LEVELS_APPLIED, true)

        val platform = jvmPlatformOf(project)
        val target = platform?.let(ext::effectiveJvmTargetFor) ?: ext.effectiveJvmTarget
        val mixed = platform == KitePlatform.ANDROID && hasJvmTargets(project)
        target.orNull?.let { javaVersion ->
            val level = javaVersionString(validateJavaVersion(javaVersion))
            appliedLevels[project] = level
            KotlinJvmTargetWiring.apply(project, level, exceptJvmTargets = mixed)
        }
        // The JVM targets of a module with an Android target use the desktop level.
        if (mixed) {
            ext.effectiveJvmTargetFor(KitePlatform.DESKTOP).orNull?.let { desktopVersion ->
                KotlinJvmTargetWiring.applyToJvmTargets(project, javaVersionString(validateJavaVersion(desktopVersion)))
            }
        }
        // An Android application or library got its toolchain when its plugin was applied.
        if (ANDROID_APP_OR_LIBRARY_IDS.none(project.plugins::hasPlugin)) {
            moduleToolchain(project, ext)?.let { JavaToolchainWiring.apply(project, project.provider { it }) }
        }
    }

    /** True for a Kotlin Multiplatform module that declares a JVM target. */
    private fun hasJvmTargets(project: Project): Boolean =
        KGP_ON_CLASSPATH && project.plugins.hasPlugin("org.jetbrains.kotlin.multiplatform") &&
            KotlinJvmTargetWiring.hasJvmTargets(project)

    /**
     * The JDK [project] gets. A module has one Java toolchain, so with an Android target and JVM
     * targets it takes the newer of the two; a newer JDK builds older bytecode.
     */
    private fun moduleToolchain(project: Project, ext: KiteConfigExtension): Int? {
        val platform = jvmPlatformOf(project)
        val own = (platform?.let(ext::effectiveJvmToolchainFor) ?: ext.effectiveJvmToolchain).orNull
        if (platform != KitePlatform.ANDROID || !hasJvmTargets(project)) return own
        return listOfNotNull(own, ext.effectiveJvmToolchainFor(KitePlatform.DESKTOP).orNull).maxOrNull()
    }

    /**
     * Names the `jvmTarget` that the build replaced in the `kotlin { }` block of [project].
     *
     * Called once every project is evaluated: reading a level settles the toolchain, and a
     * module can still choose one until then. Kotlin's own defaults are not a declaration.
     */
    private fun reportReplacedJvmTarget(project: Project, level: String) {
        val declared = KotlinJvmTargetWiring.moduleLevel(project) ?: return
        val defaults = listOfNotNull(
            "1.8",
            org.gradle.api.JavaVersion.current().toString(),
            JavaToolchainWiring.level(project)?.let(::javaVersionString),
        )
        if (declared in defaults) return
        ConfigDriftLog(project).apply { observe("kotlin jvmTarget", declared, level) }.report()
    }

    private fun javaVersionString(level: Int): String = org.gradle.api.JavaVersion.toVersion(level).toString()

    private fun <T : Any> Project.resilientValue(compute: () -> T?): Provider<T> {
        @Suppress("UNCHECKED_CAST")
        return provider { runCatching(compute).getOrNull() } as Provider<T>
    }

    private fun peerPlugins() = KitePeerPlugins(
        agpOnClasspath = AGP_ON_CLASSPATH,
        agpVersion = if (AGP_ON_CLASSPATH) runtimeAgpVersion() else null,
        kgpOnClasspath = KGP_ON_CLASSPATH,
        kgpVersion = if (KGP_ON_CLASSPATH) runtimeKgpVersion() else null,
        composeOnClasspath = COMPOSE_ON_CLASSPATH,
        composeVersion = if (COMPOSE_ON_CLASSPATH) runtimeComposeVersion() else null,
    )

    /**
     * Every rule the model has to satisfy, collected rather than thrown.
     *
     * One layer, two renderings: an ordinary build fails on the first finding,
     * and the diagnostics report all of them. They used to be separate code, so
     * kiteCheck could pass a configuration that a build refused.
     */
    internal fun collectModelFailures(ext: KiteConfigExtension): List<Throwable> {
        val findings = mutableListOf<Throwable>()
        fun check(rule: () -> Unit) {
            runCatching(rule).exceptionOrNull()?.let(findings::add)
        }
        // Which rules apply. These read providers too, so they run inside the rule that asks.
        fun buildConfigIdentity() = ext.effectiveBuildConfigEnabled.get() && ext.buildConfig.includeIdentity.get()
        fun usesAppName() = ext.appNameFlowsAnywhere().get() || buildConfigIdentity()
        fun usesVersion() = ext.effectivePropagateVersion.get() || buildConfigIdentity()
        fun usesLocaleModel() =
            ext.localesFlowsAnywhere().get() || ext.effectiveFilterAndroidResources.get() || buildConfigIdentity()
        fun usesSharedSelection() = ext.effectiveBuildConfigEnabled.get() || ext.effectiveNativeOptInsEnabled.get() ||
            ext.effectiveIoWorkerEnabled.get() || usesLocaleModel()
        fun usesAndroidApplicationSelection() =
            ext.effectiveAndroidLogoInstall.get() || needsAndroidApplicationSelection(ext)

        check {
            ext.android.compileSdkMinor.orNull?.let { minor ->
                if (minor < 0 || !ext.android.compileSdk.isPresent) {
                    throw GradleException(
                        "kiteConfig { android { compileSdkMinor } } is the minor level of compileSdk, so it needs " +
                            "compileSdk and a value of 0 or more. Write compileSdk = 36 and compileSdkMinor = 1 for API 36.1.",
                    )
                }
            }
        }
        check {
            if (usesAppName()) ext.effectiveAppName.orNull?.let(::validateAppName)
        }
        check {
            // A platform can show its own name, so each one gets the same check.
            KitePlatform.entries.filter(ext::appNameReaches).forEach { platform ->
                validateAppName(ext.effectiveAppNameFor(platform).get())
            }
        }
        check {
            if (usesVersion()) {
                ext.effectiveVersion.orNull?.let(::validateVersionName)
                // A platform can show its own version, so each one gets the same check.
                listOf(KitePlatform.ANDROID, KitePlatform.IOS, KitePlatform.DESKTOP).forEach { platform ->
                    ext.effectiveVersionFor(platform).orNull?.let(::validateVersionName)
                }
            }
        }
        check {
            if ((ext.versionFlowsTo(KitePlatform.ANDROID).get() || buildConfigIdentity()) &&
                ext.effectiveVersion.isPresent && !ext.effectiveAndroidVersionCode.isPresent
            ) {
                ext.effectiveAndroidVersionCode.get()
            }
        }
        check {
            // Each store's rule belongs to the platform that has it. Checking both
            // whenever an identifier reached anywhere meant an iOS-only identifier
            // still had to satisfy Android, which rejects a hyphen that Apple allows.
            // The gate comes first: asking whether the code is present evaluates
            // the scheme, and a version nobody asked to encode must never be run
            // through it.
            if (ext.versionFlowsTo(KitePlatform.ANDROID).get() || buildConfigIdentity()) {
                ext.effectiveAndroidVersionCode.orNull?.let(::validateVersionCode)
            }
        }
        check {
            if (ext.appIdFlowsTo(KitePlatform.ANDROID).get() || buildConfigIdentity()) {
                ext.androidApplicationId.orNull?.let(::validateAndroidApplicationId)
            }
        }
        check {
            if (ext.appIdFlowsTo(KitePlatform.IOS).get() || buildConfigIdentity()) {
                ext.iosBundleId.orNull?.let(::validateAppleBundleId)
            }
        }
        check {
            if (ext.versionFlowsTo(KitePlatform.IOS).get()) {
                ext.effectiveIosMarketingVersion.orNull?.let(::validateAppleMarketingVersion)
            }
        }
        check {
            if (ext.versionFlowsTo(KitePlatform.IOS).get()) {
                ext.effectiveIosBuildNumber.orNull?.let(::validateAppleBuildNumber)
            }
        }
        check {
            if (ext.versionFlowsTo(KitePlatform.IOS).get()) {
                ext.ios.versionDetails.publishedBuildNumber.orNull?.let { published ->
                    validatePublishedBuildNumber(ext.effectiveIosBuildNumber.orNull, published)
                }
            }
        }
        check {
            if (usesSharedSelection()) {
                ext.effectiveSharedProjectPath.orNull?.let {
                    validateGradleProjectPath(it, "modules { shared }")
                }
            }
        }
        check {
            if (usesAndroidApplicationSelection()) {
                val selectedApplications = ext.effectiveAndroidApps.get()
                selectedApplications.forEach { validateGradleProjectPath(it, "modules { androidApps }") }
                if (selectedApplications.distinct().size != selectedApplications.size) {
                    throw GradleException("kiteConfig { modules { androidApps } } contains duplicate project paths.")
                }
            }
        }
        check {
            if (ext.effectiveSyncIos.get()) {
                val iosTargetNames = ext.effectiveIosTargets.get()
                if (iosTargetNames.distinct().size != iosTargetNames.size ||
                    iosTargetNames.any { it.isBlank() || it.any(Char::isISOControl) }
                ) {
                    throw GradleException("kiteConfig { ios { xcodeTargets } } must contain unique, non-blank names without controls.")
                }
            }
        }
        check {
            if (ext.effectiveSyncIos.get()) {
                val iosTargetNames = ext.effectiveIosTargets.get()
                if (iosTargetNames.size > 1 && ext.appIdReaches(KitePlatform.IOS)) {
                    throw GradleException(
                        "kiteConfig refuses to assign one Apple bundle identifier to multiple application targets " +
                            "(${iosTargetNames.joinToString()}). Select one target, or stop the id flowing to iOS " +
                            "with ios { appId { enabled = false } }."
                    )
                }
            }
        }
        ext.declaredJvmValues.forEach { (property, value) ->
            check { value.orNull?.let { validateJavaVersion(it, property) } }
        }
        check {
            if (ext.effectiveNativeOptInsEnabled.get()) {
                val interopProjects = ext.effectiveNativeOptInProjects.get()
                ext.effectiveNativeOptInMarkers.get().forEach(::validateOptInMarker)
                interopProjects.forEach { validateGradleProjectPath(it, "optIns { projects }") }
                if (interopProjects.distinct().size != interopProjects.size) {
                    throw GradleException("kiteConfig { optIns { projects } } contains duplicate project paths.")
                }
            }
        }
        check {
            if (ext.effectiveIoWorkerEnabled.get()) {
                val webProjects = ext.effectiveIoWorkerProjects.get()
                webProjects.forEach { validateGradleProjectPath(it, "web { ioWorker { projects } }") }
                if (webProjects.distinct().size != webProjects.size) {
                    throw GradleException("kiteConfig { web { ioWorker { projects } } } contains duplicate project paths.")
                }
            }
        }
        check {
            // A malformed value would otherwise appear as a confusing compile error
            // inside the generated file.
            if (ext.effectiveIoWorkerEnabled.get()) {
                val pkg = ext.effectiveIoWorkerPackage.get()
                invalidWorkerPackageReason(pkg)?.let {
                    throw GradleException("kiteConfig { web { ioWorker { packageName } } } \"$pkg\" $it")
                }
            }
        }
        check {
            if (ext.effectiveBuildConfigEnabled.get()) {
                val pkg = ext.buildConfig.packageName.get()
                invalidWorkerPackageReason(pkg)?.let {
                    throw GradleException("kiteConfig { buildConfig { packageName } } \"$pkg\" $it")
                }
            }
        }
        check {
            if (ext.effectiveBuildConfigEnabled.get()) {
                val cls = ext.buildConfig.className.get()
                if (!isValidKotlinIdentifier(cls)) {
                    throw GradleException(
                        "kiteConfig { buildConfig { className } } \"$cls\" is not a valid Kotlin identifier."
                    )
                }
            }
        }
        // The locale and shared-project checks need the project census: see collectProjectFailures.
        check {
            if (ext.effectiveBuildConfigEnabled.get() && ext.buildConfig.includeIdentity.get()) {
                val missing = buildList {
                    if (!ext.effectiveAppName.isPresent) add("appName")
                    if (!ext.effectiveVersion.isPresent) add("version")
                    if (!ext.effectiveAndroidVersionCode.isPresent) add("version or ${buildNumberProperty("android")}")
                    if (!ext.androidApplicationId.isPresent || !ext.iosBundleId.isPresent) add("appId")
                }
                if (missing.isNotEmpty()) {
                    throw GradleException(
                        "kiteConfig buildConfig.includeIdentity requires a complete identity; missing " +
                            missing.joinToString() + ". Set includeIdentity=false for fields-only generation."
                    )
                }
            }
        }
        check {
            if (ext.effectiveSyncIos.get() && ext.effectivePropagateSharedModule.get()) {
                if (!ext.effectiveIosSharedModuleName.isPresent || !ext.effectiveIosPreviousSharedModuleName.isPresent) {
                    throw GradleException(
                        "kiteConfig shared-module migration needs both names. Call " +
                            "ios { renameSharedModule(from = \"old\", to = \"new\") }. " +
                            "Automatic Pod/Swift rename inference is disabled."
                    )
                }
                runCatching {
                    requireSwiftModuleIdentifier(ext.effectiveIosSharedModuleName.get(), "renameSharedModule(to)")
                    requireSwiftModuleIdentifier(ext.effectiveIosPreviousSharedModuleName.get(), "renameSharedModule(from)")
                }.getOrElse { failure ->
                    throw GradleException(failure.message ?: "Invalid iOS shared-module migration identifier", failure)
                }
            }
        }
        // Debug builds. An identifier equal to the release one could not
        // install beside it, which is the whole point of the topic.
        for (platform in listOf(KitePlatform.ANDROID, KitePlatform.IOS)) {
            val label = platform.name.lowercase()
            check {
                if (ext.debugAppIdRequestedFor(platform).get() && !ext.effectiveAppIdFor(platform).isPresent) {
                    throw GradleException(
                        "kiteConfig { debug { appId } } on $label needs the shared appId, because a debug " +
                            "identifier is a variation of the release one.",
                    )
                }
                if (ext.debugAppIdFlowsTo(platform).get()) {
                    val debugId = ext.effectiveDebugAppIdFor(platform).get()
                    if (platform == KitePlatform.ANDROID) validateAndroidApplicationId(debugId) else validateAppleBundleId(debugId)
                    if (debugId == ext.effectiveAppIdFor(platform).get()) {
                        throw GradleException(
                            "kiteConfig { debug { appId } } resolves to the release identifier on $label " +
                                "($debugId), so the two builds could not be installed side by side. " +
                                "Give the debug build a suffix, for example appId { suffix = \".debug\" }.",
                        )
                    }
                }
            }
            check {
                if (ext.debugAppNameFlowsTo(platform).get()) {
                    val debugName = ext.effectiveDebugAppNameFor(platform).get()
                    if (debugName.isBlank() || debugName.length > 255 || debugName.any(Char::isISOControl)) {
                        throw GradleException(
                            "kiteConfig { debug { appName } } must be non-blank, at most 255 characters, " +
                                "and contain no controls.",
                        )
                    }
                }
            }
            check {
                if (ext.debugLogoFlowsTo(platform).get()) {
                    if (!ext.effectiveDebugLogoForegroundFor(platform).isPresent) {
                        throw GradleException(
                            "kiteConfig { debug { logo } } has no foreground on $label. Set logo { foreground } " +
                                "at the root, or debug { logo { foreground } }.",
                        )
                    }
                    if (!ext.effectiveDebugLogoBackgroundFor(platform).isPresent) {
                        throw GradleException(
                            "kiteConfig { debug { logo } } has no background on $label. Set " +
                                "background = color(\"#RRGGBB\") or background = image(file(\"...\")).",
                        )
                    }
                    ext.effectiveDebugLogoBackgroundColorFor(platform).orNull?.let(::validateLogoBackgroundColorHex)
                    ext.effectiveDebugLogoScaleFor(platform).orNull?.let(::validateLogoSafeZoneRatio)
                }
            }
        }
        check {
            val debugBuildTypes = ext.effectiveAndroidDebugBuildTypes.get()
            if (debugBuildTypes.isEmpty() || debugBuildTypes.distinct().size != debugBuildTypes.size ||
                debugBuildTypes.any { it.isBlank() || it.any(Char::isISOControl) }
            ) {
                throw GradleException(
                    "kiteConfig { android { debug { buildTypes } } } must contain unique, non-blank names without controls.",
                )
            }
        }
        check {
            val debugConfigurations = ext.effectiveIosDebugConfigurations.get()
            if (debugConfigurations.isEmpty() || debugConfigurations.distinct().size != debugConfigurations.size ||
                debugConfigurations.any { it.isBlank() || it.any(Char::isISOControl) }
            ) {
                throw GradleException(
                    "kiteConfig { ios { debug { configurations } } } must contain unique, non-blank names without controls.",
                )
            }
        }
        check {
            // Safe-zone ratio sanity.
            if (ext.effectiveAndroidLogoInstall.get() && ext.effectiveLogoSafeZone.isPresent) {
                validateLogoSafeZoneRatio(ext.effectiveLogoSafeZone.get())
            }
        }
        check {
            // Each platform that installs the icon needs a foreground and a background of its
            // own or a shared one. Desktop checks its art when a desktop application takes it.
            listOf(KitePlatform.ANDROID, KitePlatform.IOS)
                .filter { ext.logoFlowsTo(it).get() }
                .forEach { requireLogoArt(ext, it) }
        }
        // Legacy takeover is validated as part of the Android installer's
        // transaction. The standalone cleanup task remains available for an
        // explicitly requested one-shot recovery workflow.
        return findings
    }

    /**
     * Every rule that needs to know which projects exist, collected rather than thrown.
     *
     * The second half of [collectModelFailures]: a build stops on the first finding, and the
     * diagnostics report all of them. It runs once every project is evaluated.
     */
    private fun collectProjectFailures(
        root: Project,
        ext: KiteConfigExtension,
        census: KiteProjectCensus,
        kgpTypesUsable: () -> Boolean,
    ): List<Throwable> {
        val findings = mutableListOf<Throwable>()
        fun check(rule: () -> Unit) {
            runCatching(rule).exceptionOrNull()?.let(findings::add)
        }
        val onDemand = root.gradle.startParameter.isConfigureOnDemand

        /** The [selected] projects that miss a plugin. One that on-demand left out is not known, so it passes. */
        fun withoutPlugin(selected: List<String>, applying: List<String>): Set<String> =
            (selected.toSet() - applying.toSet()).filterTo(linkedSetOf()) { path ->
                !onDemand || root.findProject(path)?.state?.executed != false
            }

        // --- Android values
        if (census.androidProjects.isNotEmpty()) {
            check {
                validateSdkLevels(
                    ext.android.compileSdk.orNull,
                    ext.android.minSdk.orNull,
                    ext.android.targetSdk.orNull,
                )
            }
            check { ext.android.ndk.orNull?.let(::validateNdkVersion) }
        }
        check {
            if (census.androidApplications.isNotEmpty() && ext.versionFlowsTo(KitePlatform.ANDROID).get()) {
                ext.android.versionDetails.publishedBuildNumber.orNull?.let { published ->
                    validatePublishedVersionCode(ext.effectiveAndroidVersionCode.orNull, published)
                }
            }
        }
        check {
            if (census.desktopApplications.isNotEmpty() && ext.versionFlowsTo(KitePlatform.DESKTOP).get()) {
                ext.desktop.versionDetails.publishedBuildNumber.orNull?.let { published ->
                    validatePublishedBuildNumber(ext.effectiveDesktopBuildNumber.orNull, published, platform = "desktop")
                }
            }
        }

        // --- Android application selection
        check {
            val needsApplicationSelection = needsAndroidApplicationSelection(ext)
            val installsLogo = ext.effectiveAndroidLogoInstall.get()
            val selectedApplications = if (needsApplicationSelection || installsLogo) {
                ext.effectiveAndroidApps.get()
            } else {
                emptyList()
            }
            if (selectedApplications.isEmpty() && census.androidApplications.size > 1 && needsApplicationSelection) {
                throw GradleException(
                    "kiteConfig found multiple Android application projects while app-scoped values are enabled: " +
                        "${census.androidApplications.joinToString()}. Select the intended targets " +
                        "explicitly with modules { androidApps(\":app\") }."
                )
            }
            requireKnownProjects(root, selectedApplications, "modules { androidApps }")
            val unknown = withoutPlugin(selectedApplications, census.androidApplications)
            if (unknown.isNotEmpty()) {
                throw GradleException(
                    "kiteConfig { modules { androidApps } } contains project paths that do not " +
                        "apply com.android.application: ${unknown.sorted().joinToString()}."
                )
            }
            if (selectedApplications.size > 1 && ext.appIdReaches(KitePlatform.ANDROID)) {
                throw GradleException(
                    "kiteConfig refuses to assign one Android applicationId to multiple selected apps " +
                        "(${selectedApplications.joinToString()}). Select one app, or set " +
                        "android { appId { enabled = false } } and give each app module its own identifier."
                )
            }
            val effectiveApplications = selectedApplications.ifEmpty { census.androidApplications }
            if (installsLogo && effectiveApplications.size > 1) {
                throw GradleException(
                    "kiteConfig Android logo installation has one output sink but resolved multiple " +
                        "Android application projects: ${effectiveApplications.joinToString()}. " +
                        "Select exactly one with modules { androidApps(\":app\") }."
                )
            }
        }

        // --- Peer plugins
        check {
            if (needsKgpIntegration(ext, census) && census.kmpProjectsWithoutSharedClassloader.isNotEmpty()) {
                throw GradleException(
                    "kiteConfig cannot configure requested KMP integrations in " +
                        "${census.kmpProjectsWithoutSharedClassloader.joinToString()}: Kotlin Gradle plugin " +
                        "classes are isolated in a sibling classloader. Declare " +
                        "kotlin(\"multiplatform\") (apply false) in the root plugins block so KGP and " +
                        "kiteconfig share a classloader. No requested integration was silently skipped."
                )
            }
        }
        check {
            if (needsAndroidIntegration(ext, census) && census.androidProjectsWithoutSharedClassloader.isNotEmpty()) {
                throw GradleException(
                    "kiteConfig cannot configure requested Android integrations in " +
                        "${census.androidProjectsWithoutSharedClassloader.joinToString()}: AGP classes are " +
                        "isolated in a sibling classloader. Declare the Android plugin versions with " +
                        "apply false in the root plugins block. No requested Android value was silently skipped."
                )
            }
        }
        check {
            if (needsAndroidIntegration(ext, census) && AGP_ON_CLASSPATH) {
                val agpVersion = runtimeAgpVersion()
                    ?: throw GradleException(
                        "[KITECONFIG-COMPAT-001] Could not determine the active Android Gradle plugin version. " +
                            "Supported AGP range is 8.5.2 through 9.5.x."
                    )
                if (!isSupportedAgpVersion(agpVersion) && !ext.effectiveIgnoreVersionGuards.get()) {
                    throw GradleException(
                        "[KITECONFIG-COMPAT-002] Unsupported Android Gradle plugin $agpVersion; " +
                            "this kiteconfig build supports AGP 8.5.2 through 9.5.x. " +
                            "Set kiteConfig { ignoreVersionGuards = true } to proceed anyway."
                    )
                }
            }
        }
        check {
            val needsKmpAndroidSdk = ext.effectiveApplySdkLevels.get() &&
                (ext.android.compileSdk.isPresent || ext.android.minSdk.isPresent)
            if (needsKmpAndroidSdk && census.kmpAndroidProjectsWithoutComponents.isNotEmpty()) {
                throw GradleException(
                    "[KITECONFIG-COMPAT-005] The KMP Android components extension was unavailable in " +
                        census.kmpAndroidProjectsWithoutComponents.joinToString() +
                        "; compileSdk/minSdk were not silently skipped. Verify the supported AGP/KGP plugin shape."
                )
            }
        }
        check {
            if (needsKgpIntegration(ext, census) && KGP_ON_CLASSPATH) {
                val kgpVersion = runtimeKgpVersion()
                    ?: throw GradleException(
                        "[KITECONFIG-COMPAT-003] Could not determine the active Kotlin Gradle plugin version. " +
                            "This kiteconfig build supports KGP 2.4.x and 2.5.x."
                    )
                if (!isSupportedKgpVersion(kgpVersion) && !ext.effectiveIgnoreVersionGuards.get()) {
                    throw GradleException(
                        "[KITECONFIG-COMPAT-004] Unsupported Kotlin Gradle plugin $kgpVersion; " +
                            "this kiteconfig build supports KGP 2.4.x and 2.5.x. " +
                            "Set kiteConfig { ignoreVersionGuards = true } to proceed anyway."
                    )
                }
            }
        }

        // --- Desktop
        check {
            // Compose applied directly to root breaks the root-before-subproject ordering
            // guarantee every other desktop write below depends on.
            if (ext.effectiveDesktopEnabled.get() &&
                root.plugins.hasPlugin("org.jetbrains.compose") &&
                COMPOSE_ON_CLASSPATH && DesktopWiring.isDesktopApp(root)
            ) {
                throw GradleException(
                    "kiteConfig cannot propagate desktop identity when org.jetbrains.compose is applied to the root " +
                        "project and the root project is itself the desktop app. Ordering against Compose is only " +
                        "guaranteed for subprojects. Declare Compose at the root with `apply false` and move the " +
                        "application into its own module.",
                )
            }
        }
        check {
            // Desktop selection needs the whole project census, so it lands here rather
            // than in the per-project afterEvaluate that writes the identity values.
            if (ext.effectiveDesktopEnabled.get() && census.composeProjects.isNotEmpty()) {
                if (!COMPOSE_ON_CLASSPATH || !KGP_ON_CLASSPATH) {
                    throw GradleException(
                        "[KITECONFIG-COMPAT-007] kiteConfig cannot configure requested desktop values in " +
                            "${census.composeProjects.joinToString()}: Compose Gradle plugin classes are " +
                            "isolated in a sibling classloader. Declare org.jetbrains.compose and " +
                            "kotlin(\"multiplatform\") with apply false in the root plugins block so Compose " +
                            "and kiteconfig share a classloader. No requested desktop value was silently skipped."
                    )
                }
                // The same gate as the AGP and Kotlin values above: no desktop value is set
                // through a Compose version that KiteConfig was not tested with.
                unsupportedComposeMessage(runtimeComposeVersion(), ext.effectiveIgnoreVersionGuards.get())
                    ?.let { throw GradleException(it) }
                val selectedDesktopApps = ext.effectiveDesktopApps.get()
                selectedDesktopApps.forEach { validateGradleProjectPath(it, "modules { desktopApps }") }
                if (selectedDesktopApps.distinct().size != selectedDesktopApps.size) {
                    throw GradleException("kiteConfig { modules { desktopApps } } contains duplicate project paths.")
                }
                if (selectedDesktopApps.isEmpty()) {
                    if (census.desktopApplications.size > 1) {
                        throw GradleException(
                            "kiteConfig found multiple Compose Desktop application projects while desktop " +
                                "values are enabled: ${census.desktopApplications.joinToString()}. Select the " +
                                "intended targets explicitly with modules { desktopApps(\":desktopApp\") }."
                        )
                    }
                } else {
                    requireKnownProjects(root, selectedDesktopApps, "modules { desktopApps }")
                    val unknown = withoutPlugin(selectedDesktopApps, census.composeProjects)
                    if (unknown.isNotEmpty()) {
                        throw GradleException(
                            "kiteConfig { modules { desktopApps } } contains project paths that do not apply " +
                                "org.jetbrains.compose: ${unknown.sorted().joinToString()}."
                        )
                    }
                    // Whether a selected path is genuinely a desktop app is checked in
                    // DesktopWiring.write() itself, before that path's own afterEvaluate ever
                    // touches desktop.application: by the time this project census runs, every
                    // explicitly selected project has already been written and its initialization
                    // flags would read APPLICATION regardless, so the check cannot live here.
                }
            }
        }

        check {
            // The build checks this art where it registers the icon task, which a report run skips.
            val selected = ext.effectiveDesktopApps.get()
            val receivesIcon = census.desktopApplications.any { selected.isEmpty() || it in selected }
            if (receivesIcon && ext.effectiveDesktopIcons.get()) requireLogoArt(ext, KitePlatform.DESKTOP)
        }

        // --- The shared module
        val selectedSharedProject = runCatching { ext.effectiveSharedProjectPath.orNull }.getOrNull()
        check {
            if (ext.effectiveBuildConfigEnabled.get() && selectedSharedProject == null) {
                throw GradleException(
                    when (census.kmpProjects.size) {
                        0 -> "kiteConfig buildConfig is enabled but no shared project is selected, and no " +
                            "project applying org.jetbrains.kotlin.multiplatform was detected. Set " +
                            "modules { shared = \":shared\" }."
                        else -> "kiteConfig buildConfig is enabled but no shared project is selected, and " +
                            "${census.kmpProjects.size} projects apply org.jetbrains.kotlin.multiplatform: " +
                            "${census.kmpProjects.sorted().joinToString()}. Pick one with modules { shared }."
                    }
                )
            }
        }
        check {
            if (ext.effectiveBuildConfigEnabled.get() && selectedSharedProject != null &&
                selectedSharedProject !in census.kmpProjects
            ) {
                requireKnownProjects(root, listOf(selectedSharedProject), "modules { shared }")
                if (withoutPlugin(listOf(selectedSharedProject), census.kmpProjects).isNotEmpty()) {
                    throw GradleException(
                        "kiteConfig buildConfig project '$selectedSharedProject' does not apply " +
                            "org.jetbrains.kotlin.multiplatform."
                    )
                }
            }
        }
        check {
            if (ext.effectiveFilterAndroidResources.get() && ext.canonicalLocalesFor(KitePlatform.ANDROID).get().isEmpty()) {
                throw GradleException(
                    "kiteConfig { android { locales { filterResources } } } requires at least one locale. " +
                        "Configure locales explicitly or add a supported values-<locale> resource directory."
                )
            }
        }
        check {
            if (ext.effectiveNativeOptInsEnabled.get()) {
                val interopProjects = ext.effectiveNativeOptInProjects.get().ifEmpty {
                    listOfNotNull(selectedSharedProject)
                }
                if (interopProjects.isEmpty()) {
                    throw GradleException(
                        "kiteConfig interop opt-ins need an explicit KMP scope. Set " +
                            "optIns { projects(\":shared\") } or modules { shared = \":shared\" }."
                    )
                }
                requireKnownProjects(root, interopProjects, "optIns { projects } or modules { shared }")
                val invalid = withoutPlugin(interopProjects, census.kmpProjects)
                if (invalid.isNotEmpty()) {
                    throw GradleException(
                        "kiteConfig interop project selector(s) do not apply Kotlin Multiplatform: " +
                            invalid.sorted().joinToString()
                    )
                }
            }
        }
        check {
            if (ext.effectiveIoWorkerEnabled.get()) {
                val webProjects = ext.effectiveIoWorkerProjects.get()
                val effectiveWebProjects = webProjects.ifEmpty {
                    listOfNotNull(selectedSharedProject)
                }
                if (effectiveWebProjects.isEmpty()) {
                    throw GradleException(
                        "kiteConfig web worker generation needs an explicit KMP project. Set " +
                            "web { ioWorker { projects(\":shared\") } } or modules { shared = \":shared\" }."
                    )
                }
                requireKnownProjects(root, effectiveWebProjects, "web { ioWorker { projects } } or modules { shared }")
                val invalid = withoutPlugin(effectiveWebProjects, census.kmpProjects)
                if (invalid.isNotEmpty()) {
                    throw GradleException(
                        "kiteConfig web project selector(s) do not apply Kotlin Multiplatform: " +
                            invalid.sorted().joinToString()
                    )
                }
                // The targets are KGP types, so they are read only when those types can be used.
                if (kgpTypesUsable()) {
                    effectiveWebProjects.mapNotNull(root::findProject).forEach { ioWorkerTargetNames(it, ext) }
                }
            }
        }
        return findings
    }

    /** The same failures, rendered for a report rather than thrown. */
    internal fun collectModelFindings(ext: KiteConfigExtension): List<String> =
        collectModelFailures(ext).map(::diagnosticExceptionSummary).distinct()

    /**
     * Freeze every validated DSL input before subprojects can observe it.
     *
     * `locales` alone is not value-frozen here: its convention walks the shared
     * module's compose resources, and when the shared module comes from sole-KMP
     * detection it is only known at projectsEvaluated, after this freeze runs.
     * Freezing the value here, or on first read, would lock an empty list before
     * detection could speak. Mutation is still blocked; projectsEvaluated
     * finalizes the value once it is knowable.
     */
    private fun finalizeModel(ext: KiteConfigExtension) {
        modelValues(ext).forEach { value ->
            if (ext.localeTagLists.any { it === value }) {
                // Not finalizeValueOnRead: an early reader would pin an empty list
                // before locale detection runs. disallowChanges still blocks any
                // late mutation; projectsEvaluated finalizes the value itself.
                value.disallowChanges()
            } else if (value is org.gradle.api.file.RegularFileProperty) {
                // A file can be the output of a task. A finalized property forgets that task,
                // and then nothing makes the file before it is read.
                value.disallowChanges()
            } else {
                value.finalizeValue()
            }
        }
    }

    /** Prevent late mutation without realizing provider-backed diagnostic values. */
    private fun disallowModelChanges(ext: KiteConfigExtension) {
        modelValues(ext).forEach { it.disallowChanges() }
    }

    /**
     * Every configurable input behind the DSL, new and pre-3.0 alike.
     *
     * Derived `effective*` views are deliberately absent: they are read-only
     * providers over these values, so locking the sources locks the views too.
     */
    @OptIn(DiscouragedKiteApi::class)
    internal fun modelValues(ext: KiteConfigExtension): List<HasConfigurableValue> =
        listOf(
            ext.appName, ext.version, ext.appId,
            ext.jvmScope.target, ext.jvmScope.toolchain,
            ext.android.jvmDetails.target, ext.android.jvmDetails.toolchain,
            ext.desktop.jvmDetails.target, ext.desktop.jvmDetails.toolchain,
            ext.dryRun, ext.backups, ext.ignoreVersionGuards,
            ext.logoConfigured,
            ext.buildConfig.enabled, ext.optIns.enabled, ext.web.ioWorker.enabled,
            ext.skipped, ext.allowed,
        ) + listOf(
            ext.localesScope.tags, ext.localesScope.enabled,
            ext.logo.foreground, ext.logo.background, ext.logo.foregroundScale, ext.logo.overlay,
            ext.logo.enabled,
            ext.splash.enabled,
            ext.splash.image, ext.splash.backgroundColor,
            ext.splash.dark.image, ext.splash.dark.backgroundColor, ext.splash.dark.enabled,
            ext.android.androidSplash.theme,
            ext.modules.shared, ext.modules.androidApps,
            ext.modules.androidAppDirectory, ext.modules.composeResources,
        ) + listOf(
            ext.android.compileSdk, ext.android.compileSdkMinor, ext.android.minSdk,
            ext.android.targetSdk, ext.android.ndk,
            ext.versionScope.scheme, ext.versionScope.rebuild,
            ext.android.androidLocales.filterResources,
        ) + KitePlatform.entries.flatMap { platform ->
            val block = ext.platformExtension(platform)
            listOf(
                block.appName, block.appId,
                block.appNameDetails.enabled,
                block.appIdDetails.suffix, block.appIdDetails.enabled,
                block.version,
                block.versionDetails.scheme, block.versionDetails.rebuild,
                block.versionDetails.buildNumber, block.versionDetails.publishedBuildNumber,
                block.versionDetails.enabled,
                block.localesDetails.tags, block.localesDetails.enabled,
                block.logoDetails.foreground, block.logoDetails.background,
                block.logoDetails.foregroundScale, block.logoDetails.overlay, block.logoDetails.enabled,
                block.splashDetails.enabled, block.splashDetails.image,
                block.splashDetails.backgroundColor,
                block.splashDetails.dark.image, block.splashDetails.dark.backgroundColor,
                block.splashDetails.dark.enabled,
                block.autoApply,
            )
        } + listOf(
            ext.ios.pbxproj, ext.ios.podfile,
            ext.ios.appDirectory, ext.ios.appIconDirectory,
        ) + listOf(
            ext.ios.infoPlist.path, ext.ios.infoPlist.nonExemptEncryption,
            ext.ios.infoPlist.proMotion, ext.ios.xcodeTargets,
            ext.ios.previousSharedModuleName, ext.ios.newSharedModuleName,
        ) + listOf(
            ext.autoApply, ext.desktop.desktopLogo.roundMac,
            ext.optIns.builtIns, ext.optIns.markers, ext.optIns.projects,
        ) + listOf(
            ext.web.ioWorker.targets, ext.web.ioWorker.projects, ext.web.ioWorker.packageName,
            ext.buildConfig.packageName, ext.buildConfig.className,
            ext.buildConfig.includeIdentity, ext.buildConfig.allowBuildCache, ext.buildConfig.fields,
        ) + listOf(
            ext.desktop.linuxPackageName,
            ext.desktop.deriveUpgradeUuid, ext.modules.desktopApps,
        ) + debugModelValues(ext.debug) +
            debugModelValues(ext.android.androidDebug) + listOf(ext.android.androidDebug.buildTypes) +
            debugModelValues(ext.ios.iosDebug) + listOf(ext.ios.iosDebug.configurations)

    private fun debugModelValues(scope: KiteDebugScope): List<HasConfigurableValue> = listOf(
        scope.appName, scope.appId,
        scope.appNameDetails.enabled,
        scope.appIdDetails.suffix, scope.appIdDetails.enabled,
        scope.logoDetails.foreground, scope.logoDetails.background,
        scope.logoDetails.foregroundScale, scope.logoDetails.overlay, scope.logoDetails.enabled,
    )

    public companion object {
        private const val MIN_GRADLE = "8.5"
        private val KOTLIN_PLUGIN_IDS = listOf(
            "org.jetbrains.kotlin.android",
            "org.jetbrains.kotlin.jvm",
            "org.jetbrains.kotlin.multiplatform",
        )
        private val ANDROID_APP_OR_LIBRARY_IDS = listOf("com.android.application", "com.android.library")
        private const val JVM_LEVELS_APPLIED = "io.github.yuroyami.kiteconfig.jvmLevelsApplied"
        private val ANDROID_PLUGIN_IDS = listOf(
            "com.android.application",
            "com.android.library",
            "com.android.kotlin.multiplatform.library",
        )

        /**
         * Whether the (compileOnly) Kotlin Gradle plugin classes are loadable from
         * kiteconfig's own classloader. False when the consumer declares
         * kotlin("multiplatform") only in a subproject, which puts KGP in a sibling
         * classloader. Calling into KGP-typed methods would then throw
         * NoClassDefFoundError, so those features are guarded on this.
         */
        internal val KGP_ON_CLASSPATH: Boolean = try {
            Class.forName(
                "org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension",
                false,
                KiteConfigPlugin::class.java.classLoader,
            )
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }

        /**
         * Whether the (compileOnly) Compose Gradle plugin classes are loadable from
         * kiteconfig's own classloader. False when the consumer declares
         * org.jetbrains.compose only in a subproject, which puts it in a sibling
         * classloader.
         */
        internal val COMPOSE_ON_CLASSPATH: Boolean = try {
            Class.forName(
                "org.jetbrains.compose.desktop.DesktopExtension",
                false,
                KiteConfigPlugin::class.java.classLoader,
            )
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }

        internal val AGP_ON_CLASSPATH: Boolean = try {
            Class.forName(
                "com.android.build.api.variant.ApplicationAndroidComponentsExtension",
                false,
                KiteConfigPlugin::class.java.classLoader,
            )
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }

        private fun runtimeKgpVersion(): String? = runCatching {
            Class.forName(
                "org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension",
                false,
                KiteConfigPlugin::class.java.classLoader,
            ).`package`.implementationVersion
        }.getOrNull()

        /**
         * The published `compose-gradle-plugin` jar carries no `Implementation-Version`
         * manifest entry, so `Package.implementationVersion` (the mechanism AGP and KGP
         * use above) always reads null here. Compose instead bakes its version into a
         * `const val` on this generated object, which reflection reads as a plain
         * static field with no instance required.
         */
        private fun runtimeComposeVersion(): String? = runCatching {
            Class.forName(
                "org.jetbrains.compose.ComposeBuildConfig",
                false,
                KiteConfigPlugin::class.java.classLoader,
            ).getField("composeGradlePluginVersion").get(null) as? String
        }.getOrNull()

        private fun runtimeAgpVersion(): String? = runCatching {
            val versionClass = Class.forName(
                "com.android.build.api.AndroidPluginVersion",
                false,
                KiteConfigPlugin::class.java.classLoader,
            )
            val current = versionClass.getMethod("getCurrent").invoke(null)
            versionClass.getMethod("getVersion").invoke(current)?.toString()
        }.getOrNull()
    }
}

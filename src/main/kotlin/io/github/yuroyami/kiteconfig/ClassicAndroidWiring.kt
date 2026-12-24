package io.github.yuroyami.kiteconfig

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import io.github.yuroyami.kiteconfig.core.androidLocaleFilters
import io.github.yuroyami.kiteconfig.core.validateJavaVersion
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register

/**
 * Wiring for the classic AGP plugins: `com.android.application` and
 * `com.android.library`.
 *
 * Kept in its **own class** on purpose (same reason as [KmpAndroidLibraryWiring]):
 * the AGP DSL types appear in the `finalizeDsl { }` lambdas, which puts them into
 * synthetic method descriptors. Were those on [KiteConfigPlugin] itself, Gradle would
 * fail to *decorate* the plugin whenever AGP is absent from the classpath (the
 * iOS-only functional tests).
 *
 * **Authority:** the wiring runs inside AGP's `finalizeDsl` hook, i.e. AFTER the
 * module's own `android { }` block, so a value declared in `kiteConfig { }` overrides a
 * module-local `applicationId` / `versionName` / `compileSdk` — and supplies the
 * value outright when the module declares nothing, because `finalizeDsl` runs
 * before AGP validates its DSL. This matches the KMP-native library path
 * ([KmpAndroidLibraryWiring]) and makes the single source of truth authoritative
 * for every Android module shape. Leave a field unset in `kiteConfig { }` to keep
 * whatever the module declares.
 *
 * The wiring also runs on the diagnostic invocations (`kiteVerify`,
 * `kiteDoctor`, `kiteCheck`, `kitePlan`): AGP validates its DSL on
 * every invocation, so a consumer that declares `compileSdk` only in
 * `kiteConfig { }` needs the wiring alive there too. On those runs each value
 * group goes through [wireValueGroup], which skips a failing provider so the
 * diagnostic can report it as a finding instead of dying in configuration.
 *
 * When a module still declares a value KiteConfig replaces with something
 * different, [ConfigDriftLog] says so once per project: that declaration is dead
 * code wearing a misleading face value.
 */
internal object ClassicAndroidWiring {

    fun wireApplication(project: Project, ext: KiteConfigExtension, resilient: Boolean) {
        val components = project.extensions
            .findByType(ApplicationAndroidComponentsExtension::class.java) ?: return
        // The Android plugin sets an NDK version of its own, which is no declaration.
        val defaultNdk = project.extensions.findByType(ApplicationExtension::class.java)?.ndkVersion
        components.finalizeDsl { android ->
            val dc = android.defaultConfig
            val drift = ConfigDriftLog(project)

            // Fails closed: when the selection cannot resolve on a diagnostic run,
            // no app-scoped value is written anywhere.
            var receivesAppScopedValues = false
            project.wireValueGroup(resilient, "the application selection") {
                val selectedApplications = ext.effectiveAndroidApps.get()
                receivesAppScopedValues =
                    selectedApplications.isEmpty() || project.path in selectedApplications
            }

            if (receivesAppScopedValues) {
                project.wireValueGroup(resilient, "applicationId") {
                    if (ext.appIdReaches(KitePlatform.ANDROID)) {
                        val applied = ext.androidApplicationId.get()
                        drift.observe("applicationId", dc.applicationId, applied)
                        dc.applicationId = applied
                    }
                }
                project.wireValueGroup(resilient, "the version values") {
                    if (ext.versionFlowsTo(KitePlatform.ANDROID).get()) {
                        // versionName and versionCode are independent. A lone
                        // versionCodeOverride still increments the build number.
                        val platformVersion = ext.effectiveVersionFor(KitePlatform.ANDROID)
                        if (platformVersion.isPresent) {
                            val applied = platformVersion.get()
                            drift.observe("versionName", dc.versionName, applied)
                            dc.versionName = applied
                        }
                        ext.effectiveAndroidVersionCode.orNull?.let { applied ->
                            drift.observe("versionCode", dc.versionCode, applied)
                            dc.versionCode = applied
                        }
                    }
                }
                project.wireValueGroup(resilient, "the appName placeholder") {
                    if (ext.appNameFlowsTo(KitePlatform.ANDROID).get() && ext.effectiveAppNameFor(KitePlatform.ANDROID).isPresent) {
                        val applied = ext.effectiveAppNameFor(KitePlatform.ANDROID).get()
                        drift.observe("manifestPlaceholders.appName", dc.manifestPlaceholders["appName"], applied)
                        dc.manifestPlaceholders["appName"] = applied
                    }
                }
                project.wireValueGroup(resilient, "the debug build types") {
                    val debugIdFlows = ext.debugAppIdFlowsTo(KitePlatform.ANDROID).get()
                    val debugNameFlows = ext.debugAppNameFlowsTo(KitePlatform.ANDROID).get()
                    // Every debug value names build types, so a wrong name fails here even
                    // when only the icon reaches Android.
                    val debugIconFlows = ext.debugLogoFlowsTo(KitePlatform.ANDROID).get()
                    if (debugIdFlows || debugNameFlows || debugIconFlows) {
                        val suffix = if (debugIdFlows && !ext.debugAppIdIsExactFor(KitePlatform.ANDROID).get()) {
                            ext.debugAppIdSuffixFor(KitePlatform.ANDROID).get()
                        } else {
                            null
                        }
                        val debugName = if (debugNameFlows) ext.effectiveDebugAppNameFor(KitePlatform.ANDROID).get() else null
                        ext.effectiveAndroidDebugBuildTypes.get().forEach { name ->
                            val buildType = android.buildTypes.findByName(name) ?: throw GradleException(
                                "[kiteConfig] android { debug { buildTypes } } names '$name', but ${project.path} " +
                                    "declares no such build type.",
                            )
                            suffix?.let {
                                drift.observe("buildTypes.$name.applicationIdSuffix", buildType.applicationIdSuffix, it)
                                buildType.applicationIdSuffix = it
                            }
                            debugName?.let {
                                val declared = buildType.manifestPlaceholders["appName"]
                                drift.observe("buildTypes.$name.manifestPlaceholders.appName", declared, it)
                                buildType.manifestPlaceholders["appName"] = it
                            }
                        }
                    }
                }
                project.wireValueGroup(resilient, "the locale filters") {
                    if (ext.effectiveFilterAndroidResources.get()) {
                        // AGP settles its resource configuration here, which is before
                        // the project census that discovers a sole shared module. So
                        // discovery can genuinely have no answer yet, and the message
                        // has to name the two ways to give it one rather than say the
                        // list came out empty.
                        val l = androidLocaleFilters(ext.canonicalLocalesFor(KitePlatform.ANDROID).get())
                        require(l.isNotEmpty()) {
                            "[kiteConfig] android { locales { filterResources } } needs the locale list " +
                                "before Android settles its resources, and nothing has answered yet. " +
                                "Name the languages with locales { tags = listOf(\"en\", \"fr\") }, or name " +
                                "the module that holds the Compose resources with " +
                                "modules { shared = \":shared\" }."
                        }
                        android.androidResources.localeFilters.clear()
                        android.androidResources.localeFilters.addAll(l)
                    }
                }
            }
            project.wireValueGroup(resilient, "the SDK levels") {
                if (ext.effectiveApplySdkLevels.get()) {
                    val sdk = ext.android
                    applyCompileSdk(android, sdk, drift)
                    if (sdk.ndk.isPresent) {
                        val applied = sdk.ndk.get()
                        if (android.ndkVersion != defaultNdk) drift.observe("ndkVersion", android.ndkVersion, applied)
                        android.ndkVersion = applied
                    }
                    if (sdk.minSdk.isPresent) {
                        val applied = sdk.minSdk.get()
                        drift.observe("minSdk", dc.minSdk, applied)
                        dc.minSdk = applied
                    }
                    if (sdk.targetSdk.isPresent) {
                        val applied = sdk.targetSdk.get()
                        drift.observe("targetSdk", dc.targetSdk, applied)
                        dc.targetSdk = applied
                    }
                }
            }
            project.wireValueGroup(resilient, "the Java compatibility level") {
                val level = ext.effectiveJvmTargetFor(KitePlatform.ANDROID)
                if (level.isPresent) {
                    applyJavaLevel(android, JavaVersion.toVersion(validateJavaVersion(level.get())), drift)
                }
            }
            drift.report()
            if (receivesAppScopedValues) {
                project.wireValueGroup(resilient, "the product flavor check") {
                    val flavors = android.productFlavors.flatMap { flavor ->
                        listOf(
                            Triple("${flavor.name}.applicationId", flavor.applicationId, dc.applicationId)
                                .takeIf { ext.appIdReaches(KitePlatform.ANDROID) },
                            Triple("${flavor.name}.versionName", flavor.versionName, dc.versionName)
                                .takeIf { ext.versionFlowsTo(KitePlatform.ANDROID).get() },
                            Triple("${flavor.name}.versionCode", flavor.versionCode, dc.versionCode)
                                .takeIf { ext.versionFlowsTo(KitePlatform.ANDROID).get() },
                        )
                    }
                    reportFlavorValues(project, flavors.filterNotNull())
                }
            }
        }

        // An exact debug identifier is a variant property: the DSL only knows suffixes.
        components.onVariants { variant ->
            project.wireValueGroup(resilient, "the debug applicationId") {
                val selectedApplications = ext.effectiveAndroidApps.get()
                val selectedHere = selectedApplications.isEmpty() || project.path in selectedApplications
                val debugVariant = variant.buildType?.let { it in ext.effectiveAndroidDebugBuildTypes.get() } == true
                if (selectedHere && debugVariant &&
                    ext.debugAppIdFlowsTo(KitePlatform.ANDROID).get() &&
                    ext.debugAppIdIsExactFor(KitePlatform.ANDROID).get()
                ) {
                    variant.applicationId.set(ext.effectiveDebugAppIdFor(KitePlatform.ANDROID))
                }
            }
        }
    }

    fun wireLibrary(project: Project, ext: KiteConfigExtension, resilient: Boolean) {
        val components = project.extensions
            .findByType(LibraryAndroidComponentsExtension::class.java) ?: return
        val defaultNdk = project.extensions.findByType(LibraryExtension::class.java)?.ndkVersion
        components.finalizeDsl { android ->
            val dc = android.defaultConfig
            val drift = ConfigDriftLog(project)
            project.wireValueGroup(resilient, "the SDK levels") {
                if (ext.effectiveApplySdkLevels.get()) {
                    val sdk = ext.android
                    applyCompileSdk(android, sdk, drift)
                    if (sdk.ndk.isPresent) {
                        val applied = sdk.ndk.get()
                        if (android.ndkVersion != defaultNdk) drift.observe("ndkVersion", android.ndkVersion, applied)
                        android.ndkVersion = applied
                    }
                    if (sdk.minSdk.isPresent) {
                        val applied = sdk.minSdk.get()
                        drift.observe("minSdk", dc.minSdk, applied)
                        dc.minSdk = applied
                    }
                    // Library modules have no targetSdk (AGP removed it).
                }
            }
            project.wireValueGroup(resilient, "the Java compatibility level") {
                val level = ext.effectiveJvmTargetFor(KitePlatform.ANDROID)
                if (level.isPresent) {
                    applyJavaLevel(android, JavaVersion.toVersion(validateJavaVersion(level.get())), drift)
                }
            }
            drift.report()
        }
    }

    /** A module on a minor level of the same API level keeps it, unless the model names a minor level. */
    private fun applyCompileSdk(android: CommonExtension, sdk: KiteConfigAndroidExtension, drift: ConfigDriftLog) {
        val level = sdk.compileSdk.orNull ?: return
        val minor = sdk.compileSdkMinor.orNull
        if (android.compileSdk == level && (minor == null || minor == android.compileSdkMinor)) return
        drift.observe("compileSdk", sdkLabel(android.compileSdk, android.compileSdkMinor), sdkLabel(level, minor))
        android.compileSdk { version = if (minor == null) release(level) else release(level) { minorApiLevel = minor } }
    }

    private fun applyJavaLevel(android: CommonExtension, level: JavaVersion, drift: ConfigDriftLog) {
        val options = android.compileOptions
        for (name in listOf("sourceCompatibility", "targetCompatibility")) {
            drift.observe("compileOptions.$name", declaredJavaLevel(options, name), level)
        }
        options.sourceCompatibility = level
        options.targetCompatibility = level
    }
}

// -------------------------------------------------------------------- Splash

/**
 * Wires the Android splash onto one `com.android.application` module: the
 * generator task, its output as a generated res dir, and the `kiteSplashTheme`
 * manifest placeholder. Everything is gated on `splash { }` flowing to Android.
 *
 * Lives beside [ClassicAndroidWiring] for the reason its KDoc states: the AGP DSL
 * types stay in this file's descriptors and out of [KiteConfigPlugin]. Pass
 * `resilient = true` on the diagnostic invocations, as the value wiring does, so
 * an unresolvable provider is reported instead of killing configuration.
 */
internal fun wireAndroidSplash(project: Project, ext: KiteConfigExtension, resilient: Boolean = false) {
    val components = project.extensions
        .findByType(ApplicationAndroidComponentsExtension::class.java) ?: return

    // Registered, not realized. Gradle only configures a task something asks for,
    // so a failing provider behind a splash that is off never runs.
    val splashTask = project.tasks.register<GenerateAndroidSplashTask>("kiteInternalAndroidSplash") {
        image.set(ext.effectiveSplashImageFor(KitePlatform.ANDROID))
        darkImage.set(ext.effectiveSplashDarkImageFor(KitePlatform.ANDROID))
        backgroundColor.set(ext.effectiveSplashColorFor(KitePlatform.ANDROID))
        darkBackgroundColor.set(ext.effectiveSplashDarkColorFor(KitePlatform.ANDROID))
        theme.set(ext.effectiveSplashAndroidTheme)
        outputDir.set(project.layout.buildDirectory.dir("generated/kiteconfig/splash-res"))
    }

    // Fails closed: when the gate cannot resolve on a diagnostic run, nothing is
    // wired. The app selection is part of it because the splash is an app-scoped
    // value, exactly like appName.
    fun splashFlowsHere(): Boolean {
        var flows = false
        project.wireValueGroup(resilient, "the Android splash selection") {
            val selectedApplications = ext.effectiveAndroidApps.get()
            val selectedHere = selectedApplications.isEmpty() || project.path in selectedApplications
            flows = selectedHere && ext.effectiveAndroidSplash.get()
        }
        return flows
    }

    components.finalizeDsl { android ->
        if (!splashFlowsHere()) return@finalizeDsl
        project.wireValueGroup(resilient, "the kiteSplashTheme placeholder") {
            // Kept for manifests written against 1.0.0, which still carry
            // android:theme="${'$'}{kiteSplashTheme}". New projects need no such line:
            // the generated manifest overlay supplies android:theme itself.
            //
            // The lambda form on purpose: AGP 9 narrowed the `defaultConfig` GETTER
            // descriptor, so reading the property would break on the AGP 8 floor the
            // way the value wiring does. Passing a lambda keeps one binary call for
            // both AGP lines, which is why this needs no floor adapter.
            android.defaultConfig {
                manifestPlaceholders["kiteSplashTheme"] = "@style/$ANDROID_SPLASH_STYLE"
            }
        }
    }

    components.onVariants { variant ->
        if (!splashFlowsHere()) return@onVariants
        project.wireValueGroup(resilient, "the generated splash resources") {
            // The variant Sources API, not sourceSets.res.srcDir(provider): AGP 9
            // rejects a Provider on the legacy source-set API outright, because it
            // cannot tell generated output from files a person edits.
            variant.sources.res?.addGeneratedSourceDirectory(splashTask) { it.outputDir }
        }
    }
}

// --------------------------------------------------------------- Debug icons

/**
 * Wires the Android debug launcher icons onto one `com.android.application`
 * module: the generator task, and its output as a generated res dir on the
 * debug build types only. Gated on `debug { logo { } }` reaching Android.
 *
 * Lives beside [wireAndroidSplash] for the same reason: the AGP types stay out
 * of [KiteConfigPlugin].
 */
internal fun wireAndroidDebugIcons(project: Project, ext: KiteConfigExtension, resilient: Boolean = false) {
    val components = project.extensions
        .findByType(ApplicationAndroidComponentsExtension::class.java) ?: return

    // Registered, not realized: only a variant that takes it configures it.
    val iconsTask = project.tasks.register<GenerateAndroidDebugIconsTask>("kiteInternalAndroidDebugIcons") {
        foreground.set(ext.effectiveDebugLogoForegroundFor(KitePlatform.ANDROID))
        background.fileProvider(ext.effectiveDebugLogoBackgroundImageFor(KitePlatform.ANDROID))
        backgroundColor.set(ext.effectiveDebugLogoBackgroundColorFor(KitePlatform.ANDROID))
        overlay.set(ext.effectiveDebugLogoOverlayFor(KitePlatform.ANDROID))
        safeZoneRatio.set(
            ext.effectiveDebugLogoScaleFor(KitePlatform.ANDROID).orElse(KiteConfigExtension.DEFAULT_ANDROID_SAFE_ZONE),
        )
        emitMonochrome.set(ext.android.compileSdk.map { it >= 33 }.orElse(false))
        outputDir.set(project.layout.buildDirectory.dir("generated/kiteconfig/debug-icons-res"))
    }

    components.onVariants { variant ->
        // Fails closed: when the gate cannot resolve on a diagnostic run, nothing
        // is attached and the variant keeps the installed release icons.
        var flows = false
        project.wireValueGroup(resilient, "the Android debug icon selection") {
            val selectedApplications = ext.effectiveAndroidApps.get()
            val selectedHere = selectedApplications.isEmpty() || project.path in selectedApplications
            flows = selectedHere && ext.debugLogoFlowsTo(KitePlatform.ANDROID).get() &&
                variant.buildType?.let { it in ext.effectiveAndroidDebugBuildTypes.get() } == true
        }
        if (flows) {
            project.wireValueGroup(resilient, "the generated debug icons") {
                variant.sources.res?.addGeneratedSourceDirectory(iconsTask) { it.outputDir }
            }
        }
    }
}

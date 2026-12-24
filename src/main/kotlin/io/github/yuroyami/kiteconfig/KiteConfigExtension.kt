@file:Suppress("DEPRECATION")

package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.PlistConflictPolicy
import io.github.yuroyami.kiteconfig.core.canonicalizeLocales
import io.github.yuroyami.kiteconfig.core.validateAppleBundleId
import org.gradle.api.Action
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider

/**
 * The single source of truth for your app's identity. Apply to the **root** project.
 *
 * ## The law
 *
 * 1. **Facts always flow.** A declared fact reaches every platform found, on every
 *    build, in memory or as files under `build/`. Declaring it is the consent.
 *    `skip()` and `only()` beside the fact are the only flow control.
 * 2. **Only `kiteApply` and [autoApply] change YOUR files.** An ordinary build
 *    leaves the source tree alone unless [autoApply] is on. [dryRun] and [backups]
 *    always apply.
 * 3. **One topic, one block.** Platform corners nest inside topics. Platform
 *    blocks hold only platform-exclusive things.
 *
 * Three lines are a complete setup:
 *
 * ```kotlin
 * kiteConfig {
 *     appName = "Jetzy"
 *     appId   = "com.example.jetzy"
 *     version = "1.4.0"
 * }
 * ```
 *
 * Locales auto-detect from Compose resources, the shared module and the app
 * modules are detected too. Everything else below is optional.
 *
 * ## The full surface
 *
 * ```kotlin
 * kiteConfig {
 *     appName = "Jetzy"
 *     appId   = "com.example.jetzy"
 *
 *     jvm {
 *         toolchain = 21             // build with this JDK
 *         target = 17                // Java and Kotlin bytecode level together
 *     }
 *
 *     version = "1.4.0"
 *     version {
 *         // scheme { v -> "..." }       // optional: your own build-number scheme
 *         rebuild = 0                    // re-upload the same version to a store
 *     }
 *
 *     locales { tags = listOf("en", "ar", "fr") }  // omit to detect them
 *
 *     logo {
 *         foreground = file("art/logo-fg.png")
 *         background = color("#0B0B0F")  // or image(file("art/bg.png"))
 *         foregroundScale = 0.75         // optional, per renderer default
 *     }
 *
 *     splash {
 *         enabled = true                 // off until you say this
 *         dark { backgroundColor = "#000000" }
 *     }
 *
 *     debug {                            // what the debug build changes
 *         appId { suffix = ".debug" }
 *         appName = "Jetzy Dev"
 *         logo { overlay = file("art/debug-ribbon.png") }
 *     }
 *
 *     optIns {
 *         add("kotlinx.cinterop.ExperimentalForeignApi")
 *     }
 *
 *     android {
 *         appId { suffix = ".android" }  // applicationId = appId + suffix
 *         version {
 *             rebuild = 1                        // this platform's counter
 *             publishedBuildNumber = "1001003090" // new numbers must beat it
 *         }
 *         locales { filterResources = true }  // drop res outside the list
 *         splash { theme = "AppTheme" }       // the theme the splash inherits
 *         sdk(min = 26, target = 36, compile = 36)
 *     }
 *
 *     ios {
 *         appName = "Jetzy Lite"         // only this platform differs
 *         infoPlist { proMotion = true }
 *         // xcodeTargets("iosApp")      // only with several app targets
 *     }
 *
 *     desktop {
 *         appId { suffix = ".desktop" }
 *         linuxPackageName = "jetzy"
 *     }
 *
 *     web { ioWorker { enabled = true; targets("js") } }
 *
 *     buildConfig {                      // presence generates into build/
 *         packageName = "com.example.jetzy"
 *         stringField("API_HOST", "api.jetzy.app")
 *     }
 *
 *     modules { shared = ":shared" }     // only when detection guesses wrong
 *
 *     autoApply = true                   // ordinary builds apply the changes
 *     dryRun  = false
 *     backups = true
 *     // ignoreVersionGuards = true  // off the tested AGP/KGP/Compose matrix, on your own head
 * }
 * ```
 *
 * ## What you can inject where
 *
 * | You can inject | Works in | Meaning |
 * |---|---|---|
 * | `skip(p...)` / `only(p...)` | root | which platforms get the shared values |
 * | `appName` / `appId` | `android`, `ios`, `desktop` | that platform's own value |
 * | `appId { suffix }` | `android`, `ios`, `desktop` | appended to the shared `appId` |
 * | `version` / `version { }` | `android`, `ios`, `desktop` | that platform's version and numbering |
 * | `rebuild`, `buildNumber`, `publishedBuildNumber` | `version` in a platform block | counter, exact number, guard floor |
 * | `dark { }` | `splash` | dark-mode variant |
 * | `debug { }` | root, `android`, `ios` | what the debug build changes: `appId`, `appName`, `logo { }` |
 * | typed `*Field(...)` | `buildConfig` | generated constants |
 *
 * ## Tasks
 *
 * `kiteCheck`, `kiteDoctor`, `kiteVerify`, and `kitePlan` are read-only and
 * always safe. `kiteApply` applies the configured source changes for every
 * selected platform; `kiteApplyAndroid` and `kiteApplyIos` apply one. With
 * `autoApply = true` an ordinary build runs the plan for the platform it is
 * building. Kotlin IDE import also applies the iOS plan so Xcode sees changes
 * before its next build. CLI overrides: `-Pkiteconfig.dryRun=true`,
 * `-Pkiteconfig.backups=false`.
 *
 * ## Read-back
 *
 * This extension implements [KiteConfigValues], so every resolved value is
 * readable from any build file in the project:
 *
 * ```kotlin
 * import io.github.yuroyami.kiteconfig.kiteConfig
 *
 * versionCode = kiteConfig.versionCode.get()
 * ```
 *
 * That view is read-only and covers version, identity, locales, the shared
 * module path, and the Android SDK levels. See [KiteConfigValues] for the full
 * list and for the two values that resolve later than the rest.
 *
 * @see KiteAppNameScope for name overrides and flow.
 * @see KiteIdScope for identity suffix corners.
 * @see KiteVersionScope for the formula and version corners.
 * @see KiteLocalesScope for the pinned list and the Android res filter.
 * @see KiteConfigLogoExtension for icon art.
 * @see KiteSplashScope for launch-screen art on all three platforms.
 * @see VersionCodeScheme for the build-number formula input.
 */
@KiteDsl
public abstract class KiteConfigExtension : KiteFlowScope(), KiteConfigValues {

    // ---------------------------------------------------------------- Identity

    /**
     * The display name users see on their home screen.
     *
     * Android receives it as `android:label` through a generated manifest that
     * AGP merges over your own, so your `AndroidManifest.xml` needs no edit. The
     * explicit Apple sync tasks use it for `PRODUCT_NAME`, `CFBundleName`, and
     * `CFBundleDisplayName`.
     */
    abstract override val appName: Property<String>

    /**
     * The reverse-DNS identifier shared by every platform.
     *
     * A platform appends to it with `android { appId { suffix } }`, or replaces
     * it outright with `ios { appId = "..." }`.
     */
    abstract override val appId: Property<String>

    /** The platform block that holds this platform's differences and native settings. */
    internal fun platformExtension(p: KitePlatform): KitePlatformExtension = when (p) {
        KitePlatform.ANDROID -> android
        KitePlatform.IOS -> ios
        KitePlatform.DESKTOP -> desktop
    }

    internal fun effectiveAppNameFor(p: KitePlatform): Provider<String> =
        platformExtension(p).appName.orElse(appName)

    /** A platform's own identifier, otherwise the shared base plus that platform's suffix. */
    internal fun effectiveAppIdFor(p: KitePlatform): Provider<String> {
        val platform = platformExtension(p)
        return platform.appId.orElse(
            appId.zip(platform.appIdDetails.suffix.orElse("")) { base, suffix -> base + suffix },
        )
    }

    /** True when [p] has a name and receives it. */
    internal fun appNameReaches(p: KitePlatform): Boolean =
        appNameFlowsTo(p).get() && effectiveAppNameFor(p).isPresent

    /** True when [p] has an identifier, its own or the shared one, and receives it. */
    internal fun appIdReaches(p: KitePlatform): Boolean =
        appIdFlowsTo(p).get() && effectiveAppIdFor(p).isPresent

    /**
     * The identifier the Windows upgrade code comes from. The shared one wins, so the code of
     * a published app does not change when desktop gets a suffix.
     */
    internal val upgradeUuidSeed: Provider<String>
        get() = appId.orElse(effectiveAppIdFor(KitePlatform.DESKTOP))

    /**
     * The values that Android application modules receive, one question each. The project
     * selection, the validation and the diagnostics all read this list, so they agree.
     */
    internal val androidAppValueGates: List<() -> Boolean>
        get() = listOf(
            { appNameReaches(KitePlatform.ANDROID) },
            { appIdReaches(KitePlatform.ANDROID) },
            {
                versionFlowsTo(KitePlatform.ANDROID).get() &&
                    (effectiveVersionFor(KitePlatform.ANDROID).isPresent || effectiveAndroidVersionCode.isPresent)
            },
            { effectiveFilterAndroidResources.get() },
        )

    /** Everything that needs the Android Gradle plugin classes, on applications and libraries. */
    internal val androidIntegrationGates: List<() -> Boolean>
        get() = androidAppValueGates + listOf<() -> Boolean>(
            { debugAppIdFlowsTo(KitePlatform.ANDROID).get() },
            { debugAppNameFlowsTo(KitePlatform.ANDROID).get() },
            { debugLogoFlowsTo(KitePlatform.ANDROID).get() },
            { effectiveAndroidSplash.get() },
            { effectiveApplySdkLevels.get() },
            { effectiveJvmTargetFor(KitePlatform.ANDROID).isPresent },
            { effectiveJvmToolchainFor(KitePlatform.ANDROID).isPresent },
        )

    // ------------------------------------------------------------------ Splash

    /** The splash topic. Off until `splash { enabled = true }`. */
    public fun splash(action: Action<in KiteSplashScope>): Unit = action.execute(splash)

    internal val splash: KiteSplashScope
        get() = nested()

    /**
     * True only when the root selected [p] AND that platform's own gate says so.
     *
     * `flatMap`, not `zip`: `zip` resolves both sides before deciding, so an
     * excluded platform's own providers would still be read, and a provider that
     * throws would take down a build that had already excluded it.
     */
    private fun gated(p: KitePlatform, delivered: () -> Provider<Boolean>): Provider<Boolean> =
        flowsTo(p).flatMap { selected -> if (selected) delivered() else providers.provider { false } }

    /** Turned on for [p] when that platform, or the root, asked for a launch screen. */
    internal fun splashEnabledFor(p: KitePlatform): Provider<Boolean> =
        platformExtension(p).splashDetails.enabled.orElse(splash.enabled).orElse(false)

    internal fun splashFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) { splashEnabledFor(p) }

    /** Splash art for [p]: its own, the shared one, otherwise that platform's logo. */
    internal fun effectiveSplashImageFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        platformExtension(p).splashDetails.image
            .orElse(splash.image)
            .orElse(effectiveLogoForegroundFor(p))

    /** The plate for [p]. A logo with an image background supplies no color. */
    internal fun effectiveSplashColorFor(p: KitePlatform): Provider<String> =
        platformExtension(p).splashDetails.backgroundColor
            .orElse(splash.backgroundColor)
            .orElse(effectiveLogoBackgroundColorFor(p))

    /** Dark resources are produced once a dark value exists, unless a platform declines. */
    internal fun splashDarkEnabledFor(p: KitePlatform): Provider<Boolean> {
        val declared = effectiveSplashDarkImageFor(p).map { true }
            .orElse(effectiveSplashDarkColorFor(p).map { true })
            .orElse(false)
        return platformExtension(p).splashDetails.dark.enabled
            .orElse(splash.dark.enabled)
            .orElse(declared)
    }

    internal fun effectiveSplashDarkImageFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        platformExtension(p).splashDetails.dark.image.orElse(splash.dark.image)

    internal fun effectiveSplashDarkColorFor(p: KitePlatform): Provider<String> =
        platformExtension(p).splashDetails.dark.backgroundColor.orElse(splash.dark.backgroundColor)

    internal val effectiveSplashImage: Provider<org.gradle.api.file.RegularFile>
        get() = effectiveSplashImageFor(KitePlatform.ANDROID)

    internal val effectiveSplashColor: Provider<String>
        get() = effectiveSplashColorFor(KitePlatform.ANDROID)

    internal val effectiveSplashDarkImage: Provider<org.gradle.api.file.RegularFile>
        get() = effectiveSplashDarkImageFor(KitePlatform.ANDROID)

    internal val effectiveSplashDarkColor: Provider<String>
        get() = effectiveSplashDarkColorFor(KitePlatform.ANDROID)

    internal val effectiveSplashAndroidTheme: Provider<String>
        get() = android.androidSplash.theme

    internal val effectiveAndroidSplash: Provider<Boolean>
        get() = splashFlowsTo(KitePlatform.ANDROID)

    internal val effectiveDesktopSplash: Provider<Boolean>
        get() = splashFlowsTo(KitePlatform.DESKTOP)

    internal val effectiveIosSplash: Provider<Boolean>
        get() = splashFlowsTo(KitePlatform.IOS)

    internal fun appNameFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) { platformExtension(p).appNameDetails.enabled.orElse(true) }

    internal fun appIdFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) { platformExtension(p).appIdDetails.enabled.orElse(true) }

    /**
     * The release version you show to users, as `x.y.z`.
     *
     * Android uses it for `versionName`, Apple for the marketing version, and
     * the build-number formula derives every store counter from it.
     */
    abstract override val version: Property<String>

    /** The JVM topic: the toolchain that builds and the bytecode level it emits. */
    public fun jvm(action: Action<in KiteJvmScope>): Unit = action.execute(jvmScope)

    internal val jvmScope: KiteJvmScope
        get() = nested()

    /** The bytecode level [p] compiles to, its own if it set one. */
    internal fun effectiveJvmTargetFor(p: KitePlatform): Provider<Int> = when (p) {
        KitePlatform.ANDROID -> android.jvmDetails.target.orElse(jvmScope.target)
        KitePlatform.DESKTOP -> desktop.jvmDetails.target.orElse(jvmScope.target)
        KitePlatform.IOS -> jvmScope.target
    }

    /** The JDK [p] builds with, its own if it set one. */
    internal fun effectiveJvmToolchainFor(p: KitePlatform): Provider<Int> = when (p) {
        KitePlatform.ANDROID -> android.jvmDetails.toolchain.orElse(jvmScope.toolchain)
        KitePlatform.DESKTOP -> desktop.jvmDetails.toolchain.orElse(jvmScope.toolchain)
        KitePlatform.IOS -> jvmScope.toolchain
    }

    /** The shared bytecode level, readable from any build file. */
    override val jvmTarget: Provider<Int>
        get() = jvmScope.target

    /** The shared JDK selection, readable from any build file. */
    override val jvmToolchain: Provider<Int>
        get() = jvmScope.toolchain

    // ---------------------------------------------------------- Build numbers


    // ----------------------------------------------------------------- Safety

    /**
     * Make the explicit source-changing tasks report what they would do and
     * write nothing.
     *
     * Default: `false`. Override per invocation with `-Pkiteconfig.dryRun=true`.
     * Generated Kotlin ignores this, because it is a build input rather than a
     * change to your source tree.
     */
    public abstract val dryRun: Property<Boolean>

    /**
     * Apply the configured source changes as part of an ordinary build.
     *
     * Default: `false`, and then nothing touches your own files until you run
     * `kiteApply`. Turning it on is the single opt-in: KiteConfig works out
     * which changes each platform needs and makes them.
     *
     * It does not turn optional features on. A splash still needs
     * `splash { enabled = true }`.
     */
    public abstract val autoApply: Property<Boolean>

    /**
     * Treat AGP, KGP, and Compose versions outside the tested range as supported.
     *
     * Default: `false`. The guards exist because only that range is exercised by
     * this release's tests; switching this on trades that proof for one loud
     * warning and keeps every typed integration active on your versions.
     *
     * Requires `@file:OptIn(io.github.yuroyami.kiteconfig.DiscouragedKiteApi::class)`
     * in the build script.
     */
    @DiscouragedKiteApi
    public abstract val ignoreVersionGuards: Property<Boolean>

    /**
     * Keep a first-contact recovery copy before rewriting a file.
     *
     * Default: `true`. Override with `-Pkiteconfig.backups=false`. Android legacy
     * icon takeover always records its own recovery data regardless of this.
     */
    public abstract val backups: Property<Boolean>

    // ----------------------------------------------------------------- Blocks

    /** Where your modules live. Configure with `kiteConfig { modules { } }`. */
    public val modules: KiteConfigModulesExtension
        get() = nested()

    /** Tell KiteConfig where the shared and Android application projects are. */
    public fun modules(action: Action<in KiteConfigModulesExtension>): Unit = action.execute(modules)

    /** Android-only settings. Configure with `kiteConfig { android { } }`. */
    public val android: KiteConfigAndroidExtension
        get() = nested()

    /** Configure SDK levels, the Android id suffix, and the Play re-upload dial. */
    public fun android(action: Action<in KiteConfigAndroidExtension>): Unit = action.execute(android)

    /** Apple-only settings. Configure with `kiteConfig { ios { } }`. */
    public val ios: KiteConfigIosExtension
        get() = nested()

    /** Configure the Apple bundle suffix, build number, paths, and source sync. */
    public fun ios(action: Action<in KiteConfigIosExtension>): Unit = action.execute(ios)

    /**
     * App icon art. Configure with `kiteConfig { logo { } }`.
     *
     * The topic is on as soon as [KiteLogoScope.foreground] is set.
     */
    public val logo: KiteLogoScope
        get() = nested()

    /** Point KiteConfig at your foreground and background art. */
    public fun logo(action: Action<in KiteLogoScope>) {
        logoConfigured.set(true)
        action.execute(logo)
    }

    /** The art [p] uses, its own if it set some. */
    internal fun effectiveLogoForegroundFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        platformExtension(p).logoDetails.foreground.orElse(logo.foreground)

    internal fun effectiveLogoBackgroundFor(p: KitePlatform): Provider<LogoBackground> =
        platformExtension(p).logoDetails.background.orElse(logo.background)

    /** The background image, absent when the background is a color or unset. */
    internal fun effectiveLogoBackgroundImageFor(p: KitePlatform): Provider<java.io.File> =
        effectiveLogoBackgroundFor(p).map { (it as? LogoBackground.Image)?.file }

    /** The background color, absent when the background is an image or unset. */
    internal fun effectiveLogoBackgroundColorFor(p: KitePlatform): Provider<String> =
        effectiveLogoBackgroundFor(p).map { (it as? LogoBackground.Color)?.hex }

    /** How much of the canvas [p] gives the mark, when the build asked for a ratio. */
    internal fun effectiveLogoScaleFor(p: KitePlatform): Provider<Double> =
        platformExtension(p).logoDetails.foregroundScale.orElse(logo.foregroundScale)

    /** The overlay [p] draws over its mark, its own if it set one. */
    internal fun effectiveLogoOverlayFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        platformExtension(p).logoDetails.overlay.orElse(logo.overlay)

    /**
     * The topic is on for [p] once art exists. The platform switch wins, then the root
     * switch. The root switch can only turn the topic off: without art there is nothing to install.
     */
    internal fun logoFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) {
            platformExtension(p).logoDetails.enabled.orElse(
                logoDeclaredFor(p).zip(logo.enabled.orElse(true)) { declared, on -> declared && on },
            )
        }

    /** [p] has art: its own foreground, or the shared one. */
    private fun logoDeclaredFor(p: KitePlatform): Provider<Boolean> =
        effectiveLogoForegroundFor(p).map { true }.orElse(false)

    /** The shared plate color, absent when the shared background is an image. */
    internal val rootLogoBackgroundColor: Provider<String>
        get() = logo.background.map { (it as? LogoBackground.Color)?.hex }

    /** Art was configured somewhere, which is what turns the topic on. */
    internal val logoDeclared: Provider<Boolean>
        get() = logo.foreground.map { true }.orElse(false)

    // ------------------------------------------------------------------- Debug

    /** The debug topic: what the debug build changes. Off until a value is set. */
    public fun debug(action: Action<in KiteDebugScope>): Unit = action.execute(debug)

    internal val debug: KiteDebugScope
        get() = nested()

    /** The platform's own debug corner. Desktop has no debug build. */
    internal fun debugCornerFor(p: KitePlatform): KiteDebugScope? = when (p) {
        KitePlatform.ANDROID -> android.androidDebug
        KitePlatform.IOS -> ios.iosDebug
        KitePlatform.DESKTOP -> null
    }

    private fun <T : Any> absent(): Provider<T> {
        @Suppress("UNCHECKED_CAST")
        return providers.provider { null } as Provider<T>
    }

    private fun no(): Provider<Boolean> = providers.provider { false }

    /** The debug name for [p], absent when none was declared. */
    internal fun debugAppNameOverrideFor(p: KitePlatform): Provider<String> {
        val corner = debugCornerFor(p) ?: return absent()
        return corner.appName.orElse(debug.appName)
    }

    /** The name the debug build of [p] shows: its own, else the release name. */
    internal fun effectiveDebugAppNameFor(p: KitePlatform): Provider<String> =
        debugAppNameOverrideFor(p).orElse(effectiveAppNameFor(p))

    internal fun debugAppNameFlowsTo(p: KitePlatform): Provider<Boolean> {
        val corner = debugCornerFor(p) ?: return no()
        return appNameFlowsTo(p).flatMap { on ->
            if (!on) {
                no()
            } else {
                corner.appNameDetails.enabled.orElse(debug.appNameDetails.enabled).orElse(true)
                    .zip(debugAppNameOverrideFor(p).map { true }.orElse(false)) { enabled, declared -> enabled && declared }
            }
        }
    }

    /** The debug suffix for [p], absent when none was declared. */
    internal fun debugAppIdSuffixFor(p: KitePlatform): Provider<String> {
        val corner = debugCornerFor(p) ?: return absent()
        return corner.appIdDetails.suffix.orElse(debug.appIdDetails.suffix)
    }

    /** True when the debug identifier was given exactly rather than as a suffix. */
    internal fun debugAppIdIsExactFor(p: KitePlatform): Provider<Boolean> {
        val corner = debugCornerFor(p) ?: return no()
        return corner.appId.orElse(debug.appId).map { true }.orElse(false)
    }

    /** The debug identifier for [p], absent when none was declared or a suffix has no base. */
    internal fun debugAppIdOverrideFor(p: KitePlatform): Provider<String> {
        val corner = debugCornerFor(p) ?: return absent()
        return corner.appId.orElse(debug.appId).orElse(
            effectiveAppIdFor(p).zip(debugAppIdSuffixFor(p)) { base, suffix -> base + suffix },
        )
    }

    /** The identifier the debug build of [p] gets: its own, else the release identifier. */
    internal fun effectiveDebugAppIdFor(p: KitePlatform): Provider<String> =
        debugAppIdOverrideFor(p).orElse(effectiveAppIdFor(p))

    /** A debug identifier was asked for on [p], exact or as a suffix, with delivery on. */
    internal fun debugAppIdRequestedFor(p: KitePlatform): Provider<Boolean> {
        val corner = debugCornerFor(p) ?: return no()
        return appIdFlowsTo(p).flatMap { on ->
            if (!on) {
                no()
            } else {
                val declared = debugAppIdIsExactFor(p)
                    .zip(debugAppIdSuffixFor(p).map { true }.orElse(false)) { exact, suffix -> exact || suffix }
                corner.appIdDetails.enabled.orElse(debug.appIdDetails.enabled).orElse(true)
                    .zip(declared) { enabled, asked -> enabled && asked }
            }
        }
    }

    internal fun debugAppIdFlowsTo(p: KitePlatform): Provider<Boolean> =
        debugAppIdRequestedFor(p).flatMap { asked ->
            if (!asked) no() else debugAppIdOverrideFor(p).map { true }.orElse(false)
        }

    /** One debug logo leaf: the platform corner, then the root debug block, then the release value. */
    private fun <T : Any> debugLogoLeafFor(
        p: KitePlatform,
        release: Provider<T>,
        leaf: (KiteLogoScope) -> Provider<T>,
    ): Provider<T> {
        val corner = debugCornerFor(p) ?: return release
        return leaf(corner.logoDetails).orElse(leaf(debug.logoDetails)).orElse(release)
    }

    internal fun effectiveDebugLogoForegroundFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        debugLogoLeafFor(p, effectiveLogoForegroundFor(p)) { it.foreground }

    internal fun effectiveDebugLogoBackgroundFor(p: KitePlatform): Provider<LogoBackground> =
        debugLogoLeafFor(p, effectiveLogoBackgroundFor(p)) { it.background }

    internal fun effectiveDebugLogoBackgroundImageFor(p: KitePlatform): Provider<java.io.File> =
        effectiveDebugLogoBackgroundFor(p).map { (it as? LogoBackground.Image)?.file }

    internal fun effectiveDebugLogoBackgroundColorFor(p: KitePlatform): Provider<String> =
        effectiveDebugLogoBackgroundFor(p).map { (it as? LogoBackground.Color)?.hex }

    internal fun effectiveDebugLogoScaleFor(p: KitePlatform): Provider<Double> =
        debugLogoLeafFor(p, effectiveLogoScaleFor(p)) { it.foregroundScale }

    internal fun effectiveDebugLogoOverlayFor(p: KitePlatform): Provider<org.gradle.api.file.RegularFile> =
        debugLogoLeafFor(p, effectiveLogoOverlayFor(p)) { it.overlay }

    /** A debug icon exists for [p] once any debug logo leaf is set, in its corner or at the root. */
    internal fun debugLogoDeclaredFor(p: KitePlatform): Provider<Boolean> {
        val corner = debugCornerFor(p) ?: return no()
        fun declared(scope: KiteLogoScope): Provider<Boolean> =
            scope.foreground.map { true }
                .orElse(scope.background.map { true })
                .orElse(scope.foregroundScale.map { true })
                .orElse(scope.overlay.map { true })
                .orElse(false)
        return declared(corner.logoDetails).zip(declared(debug.logoDetails)) { a, b -> a || b }
    }

    /** The debug icon reaches [p] when the release icon does and a debug leaf exists, unless switched off. */
    internal fun debugLogoFlowsTo(p: KitePlatform): Provider<Boolean> {
        val corner = debugCornerFor(p) ?: return no()
        return logoFlowsTo(p).flatMap { on ->
            if (!on) no() else corner.logoDetails.enabled.orElse(debug.logoDetails.enabled).orElse(debugLogoDeclaredFor(p))
        }
    }

    internal val effectiveAndroidDebugBuildTypes: Provider<List<String>>
        get() = android.androidDebug.buildTypes

    internal val effectiveIosDebugConfigurations: Provider<List<String>>
        get() = ios.iosDebug.configurations

    /**
     * Kotlin/Native interop opt-in markers. Configure with
     * `kiteConfig { optIns { } }`.
     */
    public val optIns: KiteConfigNativeOptInsExtension
        get() = nested()

    /** Add opt-in markers to the selected Kotlin/Native compilations. */
    public fun optIns(action: Action<in KiteConfigNativeOptInsExtension>) {
        action.execute(optIns)
    }

    /** Browser Kotlin/JS helpers. Configure with `kiteConfig { web { } }`. */
    public val web: KiteConfigWebExtension
        get() = nested()

    /** Configure optional browser Kotlin/JS source generation. */
    public fun web(action: Action<in KiteConfigWebExtension>): Unit = action.execute(web)

    /**
     * Generated runtime constants for `commonMain`. Configure with
     * `kiteConfig { buildConfig { } }`.
     *
     * Generation turns on when the block declares a field or sets `enabled = true`.
     */
    public val buildConfig: KiteConfigBuildConfigExtension
        get() = nested()

    /** Generate a Kotlin object of public runtime configuration. */
    public fun buildConfig(action: Action<in KiteConfigBuildConfigExtension>) {
        action.execute(buildConfig)
    }

    /**
     * Compose Desktop settings. Configure with `kiteConfig { desktop { } }`.
     *
     * The app identity reaches every Compose desktop application without this block.
     * Use the block to change desktop values. `skip(desktop)` turns the propagation off.
     */
    public val desktop: KiteConfigDesktopExtension
        get() = nested()

    /** Apply app identity, versions, and installer values to Compose Desktop. */
    public fun desktop(action: Action<in KiteConfigDesktopExtension>) {
        action.execute(desktop)
    }

    private fun <T : Any> objectsProvider(value: T): Provider<T> = providers.provider { value }

    /** Gradle's provider factory, injected for the constant providers above. */
    @get:javax.inject.Inject
    protected abstract val providers: org.gradle.api.provider.ProviderFactory

    private inline fun <reified T : Any> nested(): T =
        (this as ExtensionAware).extensions.getByType(T::class.java)

    // ------------------------------------------------------ Derived, read-only

    /** Android application id: the effective [appId] for Android. */
    override val androidApplicationId: Provider<String>
        get() = effectiveAppIdFor(KitePlatform.ANDROID)

    /** Apple bundle id: the effective [appId] for iOS. */
    override val iosBundleId: Provider<String>
        get() = effectiveAppIdFor(KitePlatform.IOS)

    /**
     * Desktop bundle id: the effective [appId] for desktop.
     *
     * Reading it fails the build when the result is not a valid reverse-DNS
     * identifier.
     */
    override val desktopBundleId: Provider<String>
        get() = effectiveAppIdFor(KitePlatform.DESKTOP).map(::validateAppleBundleId)

    /** The identifier [platform] receives, suffix or exact override applied. */
    override fun appIdFor(platform: KitePlatform): Provider<String> =
        effectiveAppIdFor(platform)

    /** The resolved Android `versionCode` for this build. */
    override val versionCode: Provider<Int>
        get() = effectiveAndroidVersionCode

    /** Normalized, de-duplicated locale tags. */
    override val canonicalLocales: Provider<List<String>>
        get() = effectiveLocales.map(::canonicalizeLocales)

    /** The selected shared KMP project path. */
    override val resolvedSharedProjectPath: Provider<String>
        get() = effectiveSharedProjectPath

    /** The resolved Apple build number, `CFBundleVersion`. */
    override val iosBuildNumber: Provider<String>
        get() = effectiveIosBuildNumber

    /** The resolved Apple marketing version, `CFBundleShortVersionString`. */
    override val iosMarketingVersion: Provider<String>
        get() = effectiveIosMarketingVersion

    /** The resolved desktop build number. */
    override val desktopBuildNumber: Provider<String>
        get() = effectiveDesktopBuildNumber

    /** The app name as [platform] receives it, corner overrides applied. */
    override fun appNameFor(platform: KitePlatform): Provider<String> =
        effectiveAppNameFor(platform)

    /** The version [platform] shows. See [KiteConfigValues.versionFor]. */
    override fun versionFor(platform: KitePlatform): Provider<String> =
        effectiveVersionFor(platform)

    /** The locale tags of [platform]. See [KiteConfigValues.localesFor]. */
    override fun localesFor(platform: KitePlatform): Provider<List<String>> =
        canonicalLocalesFor(platform)

    /** The Java release level of [platform]. See [KiteConfigValues.jvmTargetFor]. */
    override fun jvmTargetFor(platform: KitePlatform): Provider<Int> =
        effectiveJvmTargetFor(platform)

    /** The JDK of [platform]. See [KiteConfigValues.jvmToolchainFor]. */
    override fun jvmToolchainFor(platform: KitePlatform): Provider<Int> =
        effectiveJvmToolchainFor(platform)

    /** The identifier the debug build of [platform] gets. See [KiteConfigValues.debugAppIdFor]. */
    override fun debugAppIdFor(platform: KitePlatform): Provider<String> =
        effectiveDebugAppIdFor(platform)

    /** The name the debug build of [platform] shows. See [KiteConfigValues.debugAppNameFor]. */
    override fun debugAppNameFor(platform: KitePlatform): Provider<String> =
        effectiveDebugAppNameFor(platform)

    /** Lowest Android API level the app runs on. */
    override val minSdk: Provider<Int>
        get() = android.minSdk

    /** Android API level the app targets. */
    override val targetSdk: Provider<Int>
        get() = android.targetSdk

    /** Android API level the app compiles against. */
    override val compileSdk: Provider<Int>
        get() = android.compileSdk

    /** Pinned Android NDK version, in Android's `major.minor.build` form. */
    override val ndk: Provider<String>
        get() = android.ndk

    // ============================================================ INTERNAL MODEL
    // The engine reads these, never the public properties, so that a value set
    // through a 3.0 block and the same value set through a deprecated 2.x
    // property resolve identically.

    /** `-Pkiteconfig.dryRun=true|false`, bound by the plugin. Wins over [dryRun] when present. */
    internal abstract val dryRunOverride: Property<Boolean>

    /** `-Pkiteconfig.backups=true|false`, bound by the plugin. Wins over [backups] when present. */
    internal abstract val backupsOverride: Property<Boolean>

    internal abstract val logoConfigured: Property<Boolean>

    internal val effectiveAppName: Provider<String>
        get() = appName

    internal val effectiveVersion: Provider<String>
        get() = version

    internal val effectiveJvmTarget: Provider<Int>
        get() = jvmScope.target

    internal val effectiveJvmToolchain: Provider<Int>
        get() = jvmScope.toolchain

    /** Every `jvm { }` value with the place it was written, for validation and the guards. */
    internal val declaredJvmValues: List<Pair<String, Provider<Int>>>
        get() = listOf(
            "jvm { target }" to jvmScope.target,
            "jvm { toolchain }" to jvmScope.toolchain,
            "android { jvm { target } }" to android.jvmDetails.target,
            "android { jvm { toolchain } }" to android.jvmDetails.toolchain,
            "desktop { jvm { target } }" to desktop.jvmDetails.target,
            "desktop { jvm { toolchain } }" to desktop.jvmDetails.toolchain,
        )

    /** True when any `jvm { }` value is set, at the root or in a platform block. */
    internal val anyJvmValueDeclared: Boolean
        get() = declaredJvmValues.any { it.second.isPresent }

    /** The locales topic: the tag list every platform starts from. */
    public fun locales(action: Action<in KiteLocalesScope>): Unit = action.execute(localesScope)

    internal val localesScope: KiteLocalesScope
        get() = nested()

    internal fun localesFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) { platformExtension(p).localesDetails.enabled.orElse(localesScope.enabled).orElse(true) }

    /** The tags [p] ships: its own list if it declared one, otherwise the shared list. */
    internal fun effectiveLocalesFor(p: KitePlatform): Provider<List<String>> =
        platformExtension(p).localesDetails.tags

    /** [effectiveLocalesFor], normalized and de-duplicated. */
    internal fun canonicalLocalesFor(p: KitePlatform): Provider<List<String>> =
        effectiveLocalesFor(p).map(::canonicalizeLocales)

    /** Every locale list of the model: the shared one and one per platform block. */
    internal val localeTagLists: List<org.gradle.api.provider.ListProperty<String>>
        get() = listOf(localesScope.tags) +
            listOf(KitePlatform.ANDROID, KitePlatform.IOS, KitePlatform.DESKTOP)
                .map { platformExtension(it).localesDetails.tags }

    private fun anywhere(gate: (KitePlatform) -> Provider<Boolean>): Provider<Boolean> =
        gate(KitePlatform.ANDROID).zip(gate(KitePlatform.IOS)) { a, i -> a || i }
            .zip(gate(KitePlatform.DESKTOP)) { x, d -> x || d }

    internal fun appNameFlowsAnywhere(): Provider<Boolean> = anywhere(::appNameFlowsTo)
    internal fun appIdFlowsAnywhere(): Provider<Boolean> = anywhere(::appIdFlowsTo)
    internal fun localesFlowsAnywhere(): Provider<Boolean> = anywhere(::localesFlowsTo)

    internal val effectiveLocales: Provider<List<String>>
        get() = localesScope.tags

    /**
     * Whether [p] applies its source changes as part of an ordinary build.
     *
     * A platform inherits the shared switch and can disagree with it.
     */
    internal fun effectiveAutoApplyFor(p: KitePlatform): Provider<Boolean> =
        platformExtension(p).autoApply.orElse(autoApply).orElse(false)

    internal val effectiveAutoRewriteLogo: Provider<Boolean>
        get() = effectiveAutoApplyFor(KitePlatform.ANDROID)
            .zip(logoFlowsTo(KitePlatform.ANDROID)) { auto, on -> auto && on }

    internal val effectiveAutoRewriteXcode: Provider<Boolean>
        get() = effectiveAutoApplyFor(KitePlatform.IOS)
            .zip(effectiveSyncIos) { auto, on -> auto && on }

    internal val effectiveIgnoreVersionGuards: Provider<Boolean>
        @OptIn(DiscouragedKiteApi::class)
        get() = ignoreVersionGuards.orElse(false)

    internal val effectiveDryRun: Provider<Boolean>
        get() = dryRunOverride.orElse(dryRun).orElse(false)

    internal val effectiveBackups: Provider<Boolean>
        get() = backupsOverride.orElse(backups).orElse(true)

    // --- structure ---

    /**
     * Detection result, set by the plugin at projectsEvaluated when exactly one
     * project applies Kotlin Multiplatform. Last in the chain: an explicit choice,
     * 3.0 or 2.x, always beats what discovery found.
     */
    internal abstract val detectedSharedProject: Property<String>

    internal val effectiveSharedProjectPath: Provider<String>
        get() = modules.shared.orElse(detectedSharedProject)

    /**
     * Whether the launcher icons have a module to go to. The plugin sets it once every project
     * is evaluated. Until then the answer is yes, so nothing is skipped on a guess.
     */
    internal abstract val androidAppFound: Property<Boolean>

    /**
     * Whether the iOS icons have a project to go to: the Xcode project or the asset catalog
     * exists, or the build script named one of their paths.
     */
    internal val iosAppFound: Provider<Boolean>
        get() = effectiveIosAppIconDirectory
            .zip(defaultIosAppIconDirectory) { icons, default ->
                icons != default || icons.asFile.parentFile.isDirectory
            }
            .zip(effectiveIosPbxproj) { found, project -> found || project.asFile.exists() }
            .zip(effectiveIosPbxprojExplicit) { found, named -> found || named }
            .zip(effectiveIosInfoPlistExplicit) { found, named -> found || named }

    internal abstract val defaultIosAppIconDirectory: DirectoryProperty

    internal val effectiveComposeResources: Provider<org.gradle.api.file.Directory>
        get() = modules.composeResources

    internal val effectiveAndroidApps: Provider<List<String>>
        get() = modules.androidApps


    internal val effectiveAndroidAppDirectory: Provider<org.gradle.api.file.Directory>
        get() = modules.androidAppDirectory

    // --- apply gates ---

    internal val effectivePropagateVersion: Provider<Boolean>
        get() = versionFlowsTo(KitePlatform.ANDROID)
            .zip(versionFlowsTo(KitePlatform.IOS)) { a, i -> a || i }
            .zip(versionFlowsTo(KitePlatform.DESKTOP)) { s0, d -> s0 || d }

    internal val effectiveApplySdkLevels: Provider<Boolean>
        get() = android.minSdk.map { true }
            .orElse(android.targetSdk.map { true })
            .orElse(android.compileSdk.map { true })
            .orElse(android.ndk.map { true })
            .orElse(false)

    internal val effectiveFilterAndroidResources: Provider<Boolean>
        get() = android.androidLocales.filterResources.orElse(false)

    // --- version numbers ---

    /** Details for [version]: the shared scheme and rebuild counter. */
    public fun version(action: Action<in KiteVersionScope>): Unit = action.execute(versionScope)

    internal val versionScope: KiteVersionScope
        get() = nested()

    internal fun versionFlowsTo(p: KitePlatform): Provider<Boolean> =
        gated(p) { platformExtension(p).versionDetails.enabled.orElse(true) }

    /** The release version [p] shows, its own if it set one. */
    internal fun effectiveVersionFor(p: KitePlatform): Provider<String> =
        platformExtension(p).version.orElse(version)

    private fun effectiveRebuildFor(p: KitePlatform): Provider<Int> =
        platformExtension(p).versionDetails.rebuild.orElse(versionScope.rebuild).orElse(0)

    private fun effectiveSchemeFor(p: KitePlatform): Provider<VersionCodeScheme> =
        platformExtension(p).versionDetails.scheme
            .orElse(versionScope.scheme)
            .orElse(VersionSchemes.DEFAULT)

    /** The build number [p] receives: its own exact value, otherwise the scheme's answer. */
    internal fun effectiveBuildNumberFor(p: KitePlatform): Provider<String> =
        platformExtension(p).versionDetails.buildNumber.orElse(
            effectiveVersionFor(p).zip(
                effectiveRebuildFor(p).zip(effectiveSchemeFor(p)) { rebuild, scheme -> rebuild to scheme },
            ) { version, (rebuild, scheme) ->
                computeBuildNumber(scheme, version, rebuild, p.name.lowercase())
            },
        )

    internal val effectiveAndroidVersionCode: Provider<Int>
        get() = effectiveBuildNumberFor(KitePlatform.ANDROID).map(::androidVersionCodeFrom)

    /** True only when Android was given an exact number, so no scheme was consulted. */
    internal val effectiveHasExplicitVersionCode: Provider<Boolean>
        get() = android.versionDetails.buildNumber.map { true }.orElse(false)

    internal val effectiveIosBuildNumber: Provider<String>
        get() = effectiveBuildNumberFor(KitePlatform.IOS)

    internal val effectiveIosMarketingVersion: Provider<String>
        get() = effectiveVersionFor(KitePlatform.IOS)

    // --- ios ---

    internal val effectiveIosPbxproj: Provider<org.gradle.api.file.RegularFile>
        get() = ios.pbxproj.orElse(defaultIosPbxproj)

    /** True when the build script chose the project path rather than taking the default. */
    internal val effectiveIosPbxprojExplicit: Provider<Boolean>
        get() = ios.pbxproj.map { true }.orElse(false)

    internal abstract val defaultIosPbxproj: org.gradle.api.file.RegularFileProperty

    /** The catalog that holds the debug icon, `AppIcon-Debug.appiconset` beside the release catalog. */
    internal abstract val iosDebugAppIconDirectory: DirectoryProperty

    internal val effectiveIosPodfile: Provider<org.gradle.api.file.RegularFile>
        get() = ios.podfile

    /**
     * Where the source plist lives.
     *
     * The default is resolved here rather than as a convention on the property,
     * because a convention answers for an unset property and then nothing can
     * tell a chosen path from a defaulted one.
     */
    internal val effectiveIosInfoPlist: Provider<org.gradle.api.file.RegularFile>
        get() = ios.infoPlist.path.orElse(defaultIosInfoPlist)

    /** True when the build script chose the plist path rather than taking the default. */
    internal val effectiveIosInfoPlistExplicit: Provider<Boolean>
        get() = ios.infoPlist.path.map { true }.orElse(false)

    internal abstract val defaultIosInfoPlist: org.gradle.api.file.RegularFileProperty

    internal val effectiveIosAppDirectory: Provider<org.gradle.api.file.Directory>
        get() = ios.appDirectory

    internal val effectiveIosAppIconDirectory: Provider<org.gradle.api.file.Directory>
        get() = ios.appIconDirectory

    /**
     * iOS source work exists whenever iOS is selected.
     *
     * There is no arming block any more: the plan is derived from what you
     * declared, and `autoApply` or `kiteApply` decides who runs it.
     */
    internal val effectiveSyncIos: Provider<Boolean>
        get() = flowsTo(KitePlatform.IOS)

    /**
     * The plist is maintained when there is a managed key or fact to write.
     *
     * "Reaches iOS" is not enough on its own: a delivery gate is open by
     * default, so the value also has to exist before there is anything to write.
     */
    internal val effectiveSanitizeIosProject: Provider<Boolean> get() {
        fun declared(gate: Provider<Boolean>, value: Provider<*>): Provider<Boolean> =
            gate.zip(value.map { true }.orElse(false)) { reaches, exists -> reaches && exists }

        return declared(appNameFlowsTo(KitePlatform.IOS), effectiveAppNameFor(KitePlatform.IOS))
            .zip(declared(versionFlowsTo(KitePlatform.IOS), effectiveVersionFor(KitePlatform.IOS))) { name, version -> name || version }
            .zip(ios.infoPlist.nonExemptEncryption.map { true }.orElse(false)) { a, b -> a || b }
            .zip(ios.infoPlist.proMotion.map { true }.orElse(false)) { a, b -> a || b }
            .zip(flowsTo(KitePlatform.IOS)) { needed, selected -> needed && selected }
    }

    internal val effectiveIosTargets: Provider<List<String>>
        get() = ios.xcodeTargets

    /**
     * Managed keys carry the value you declared.
     *
     * The root block is the source of truth for the keys KiteConfig owns, which
     * is the whole point of the plugin. Every other key in the file is left
     * alone.
     */
    internal val effectivePlistConflictPolicy: Provider<PlistConflictPolicy>
        get() = objectsProvider(PlistConflictPolicy.REPLACE)

    internal val effectiveNonExemptEncryption: Provider<Boolean>
        get() = ios.infoPlist.nonExemptEncryption

    internal val effectiveProMotion: Provider<Boolean>
        get() = ios.infoPlist.proMotion

    internal val effectiveIosSharedModuleName: Provider<String>
        get() = ios.newSharedModuleName

    internal val effectiveIosPreviousSharedModuleName: Provider<String>
        get() = ios.previousSharedModuleName

    internal val effectivePropagateSharedModule: Provider<Boolean>
        get() = ios.newSharedModuleName.map { true }.orElse(false)

    // --- logo ---

    /** Art exists and reaches at least one platform that installs it into source. */
    internal val effectiveLogoRewriteArmed: Provider<Boolean>
        get() = effectiveAndroidLogoInstall
            .zip(effectiveIosLogoInstall) { android, ios -> android || ios }

    /**
     * Whether Android installs the icon into its own source tree.
     *
     * Each installer asks about its own platform. Asking whether the topic is on
     * *anywhere* is what let `logo { only(android) }` still write the iOS
     * catalog, and excluding Android still write Android's.
     */
    internal val effectiveAndroidLogoInstall: Provider<Boolean>
        get() = logoFlowsTo(KitePlatform.ANDROID)

    /** Whether iOS installs the icon into its own asset catalog. */
    internal val effectiveIosLogoInstall: Provider<Boolean>
        get() = logoFlowsTo(KitePlatform.IOS)

    internal val effectivePropagateLogo: Provider<Boolean>
        get() = effectiveLogoRewriteArmed

    internal val effectiveLogoForeground: Provider<org.gradle.api.file.RegularFile>
        get() = logo.foreground

    internal val effectiveLogoBackground: Provider<java.io.File>
        get() = effectiveLogoBackgroundImageFor(KitePlatform.ANDROID)

    internal val effectiveLogoBackgroundColor: Provider<String>
        get() = effectiveLogoBackgroundColorFor(KitePlatform.ANDROID)

    /** Android's adaptive safe zone: the shared scale when set, else Android's own ratio. */
    internal val effectiveLogoSafeZone: Provider<Double>
        get() = effectiveLogoScaleFor(KitePlatform.ANDROID).orElse(DEFAULT_ANDROID_SAFE_ZONE)

    /**
     * Installing a launcher icon means claiming the paths it occupies.
     *
     * There is no separate opt-in: the files are copied into
     * `.kiteconfig/recovery` first and recorded, so adoption is recoverable.
     */
    internal val effectiveTakeOverLegacyIcons: Provider<Boolean>
        get() = effectiveAndroidLogoInstall

    // --- native opt-ins ---

    /**
     * On once a marker exists, whichever way it was added.
     *
     * Activation used to depend on calling the block, so configuring the same
     * object directly, which a convention plugin does, generated nothing and
     * said nothing.
     */
    internal val effectiveNativeOptInsEnabled: Provider<Boolean>
        get() = optIns.enabled.orElse(optIns.markers.map { it.isNotEmpty() }).orElse(false)

    internal val effectiveNativeOptInBuiltIns: Provider<Boolean>
        get() = optIns.builtIns.orElse(true)

    internal val effectiveNativeOptInMarkers: Provider<List<String>>
        get() = optIns.markers

    internal val effectiveNativeOptInProjects: Provider<List<String>>
        get() = optIns.projects

    // --- web ---

    /** Off until asked for: naming targets or a package is configuration, not a request. */
    internal val effectiveIoWorkerEnabled: Provider<Boolean>
        get() = web.ioWorker.enabled.orElse(false)

    internal val effectiveIoWorkerTargets: Provider<List<String>>
        get() = web.ioWorker.targets

    internal val effectiveIoWorkerProjects: Provider<List<String>>
        get() = web.ioWorker.projects

    internal val effectiveIoWorkerPackage: Provider<String>
        get() = web.ioWorker.packageName.orElse(DEFAULT_GENERATED_PACKAGE)

    // --- build config ---

    /** On once a field exists, whichever way it was declared. See [effectiveNativeOptInsEnabled]. */
    internal val effectiveBuildConfigEnabled: Provider<Boolean>
        get() = buildConfig.enabled.orElse(buildConfig.fields.map { it.isNotEmpty() }).orElse(false)

    // --- desktop ---

    // Desktop identity flows automatically; module presence gates the wiring.
    internal val effectiveDesktopEnabled: Provider<Boolean>
        get() = flowsTo(KitePlatform.DESKTOP)

    /** No 2.x fallback chain: `desktop { }` has no deprecated predecessor. */
    internal val effectiveDesktopApps: Provider<List<String>>
        get() = modules.desktopApps

    internal val effectiveDesktopBuildNumber: Provider<String>
        get() = effectiveBuildNumberFor(KitePlatform.DESKTOP)

    // Logo art flowing to desktop: presence of art, not an armed rewrite.
    internal val effectiveDesktopIcons: Provider<Boolean>
        get() = logoFlowsTo(KitePlatform.DESKTOP)

    internal companion object {
        internal const val DEFAULT_ANDROID_SAFE_ZONE: Double = 66.0 / 108.0
        internal const val DEFAULT_GENERATED_PACKAGE: String = "kiteconfig.generated"
    }
}

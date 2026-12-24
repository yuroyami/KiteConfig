<div class="kite-hero" markdown>

# KiteConfig

One place to declare a Kotlin Multiplatform app's identity: name, version, bundle
ID, locales and SDK levels. KiteConfig propagates it to the Android, Xcode and
Kotlin files that each normally keep their own copy.

<div class="kite-hero-actions" markdown>
[Get started](#the-shortest-setup-that-does-something){ .kite-primary }
[API reference](api/)
[Plugin Portal](https://plugins.gradle.org/plugin/io.github.yuroyami.kiteconfig)
[GitHub](https://github.com/yuroyami/KiteConfig)
</div>

</div>

A typical Kotlin Multiplatform repo records its app name and version in four
places:

- the Android module's `defaultConfig`
- the Xcode project's build settings
- the source `Info.plist`
- whatever constant the shared Kotlin code reads

Nothing keeps those four copies in agreement, so eventually they stop matching.

## The shortest setup that does something

In the **root** `build.gradle.kts`:

```kotlin
plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    id("com.android.application") version "9.5.3" apply false
    id("io.github.yuroyami.kiteconfig") version "3.3.0"
}

kiteConfig {
    appName = "Jetzy"
    appId   = "com.example.jetzy"
    version = "1.4.0"
    autoApply = true

    android {
        sdk(min = 26, target = 36, compile = 36)
    }
}
```

Then:

```bash
./gradlew kiteVerify
```

That prints the resolved model and writes nothing. Run it again whenever a value
is not where you expected it.

!!! warning "Two required preconditions"
    **The plugin goes on the root project.** Applying it in a submodule throws
    immediately, because it aggregates across `allprojects` from the root.

    **Add `apply false` to the Kotlin and Android plugin lines.** KiteConfig
    integrates with typed classes from KGP (the Kotlin Gradle plugin) and AGP
    (the Android Gradle plugin). Those integrations run only when KiteConfig can
    load the plugin classes from its own classloader. Declare
    `kotlin("multiplatform")` only inside a subproject and Gradle loads KGP with
    a different classloader. KiteConfig cannot read the plugin classes from there.

## One switch

**Gradle configuration is automatic and continuous.** On every build, KiteConfig
applies the Android identity and SDK levels, aligns the Java and Kotlin bytecode
levels, and generates Kotlin under `build/`. This happens inside AGP's
`finalizeDsl` hook, which runs after a module's own `android { }` block, so a
value set in `kiteConfig { }` replaces the same value set in the module.

**Changes to files you commit are what `autoApply` decides.**
`project.pbxproj`, `Info.plist`, `Podfile`, Swift imports and launcher icons are
yours. With `autoApply = true`, an ordinary build applies the ones your
configuration needs. With it off, nothing touches them until you run
`./gradlew kiteApply`.

With iOS automatic application enabled, Android Studio and IntelliJ Gradle sync
also applies the iOS plan through Kotlin's IDE import task. Sync after changing
KiteConfig so Xcode reads the new version, build number and assets before its
next build. Opening Xcode alone does not run Gradle. For changes made outside
the Gradle IDE, run `./gradlew kiteApplyIos` before archiving.

There is nothing else to authorize. A feature is on when you gave it what it
needs: set `logo { foreground }` and the icons are installed, on every platform
that is still selected. A feature that needs nothing from you, like the launch
screen, asks for `enabled = true`.

Every source change goes through the same rails: containment, ownership
receipts, checksums, a recovery copy on first contact, staged writes, and
rollback. Nothing is written until everything has been rendered and checked.

Run `./gradlew kitePlan` first. It lists the paths an apply may touch and the
changes it would still make, and writes nothing. `dryRun = true` does the same for the tasks themselves.

## Where things live

<div class="kite-cards" markdown>

<a class="kite-card" href="https://github.com/yuroyami/KiteConfig#readme">
<strong>README</strong>
<span>The full guide: the whole surface, the task table, and how to upgrade.</span>
</a>

<a class="kite-card" href="api/">
<strong>API reference</strong>
<span>Every extension property and task type, generated from source.</span>
</a>

<a class="kite-card" href="https://github.com/yuroyami/KiteConfig/blob/main/FEATURES.md">
<strong>FEATURES.md</strong>
<span>Behavior reference: what each switch does, and every default value.</span>
</a>

<a class="kite-card" href="https://github.com/yuroyami/KiteConfig/blob/main/CHANGELOG.md">
<strong>Changelog</strong>
<span>Release history, including the upgrade from 1.0.0.</span>
</a>

</div>

## Reading values back

Everything KiteConfig resolves is readable from any build file in the project,
not just the root. One import, then use it:

```kotlin
import io.github.yuroyami.kiteconfig.kiteConfig

android {
    defaultConfig {
        versionCode = kiteConfig.versionCode.get()
    }
}
```

| Group | Values |
| --- | --- |
| Version | `version`, `versionFor(platform)`, `versionCode`, `iosBuildNumber`, `iosMarketingVersion`, `desktopBuildNumber` |
| Identity | `appName`, `appNameFor(platform)`, `appId`, `appIdFor(platform)`, `androidApplicationId`, `iosBundleId`, `desktopBundleId` |
| Build | `canonicalLocales`, `localesFor(platform)`, `jvmTarget`, `jvmTargetFor(platform)`, `jvmToolchain`, `jvmToolchainFor(platform)`, `resolvedSharedProjectPath`, `minSdk`, `targetSdk`, `compileSdk`, `ndk` |

Every one is a lazy `Provider`, so wiring one into another task's property costs
nothing at configuration time:

```kotlin
someOtherTask.someProperty.set(kiteConfig.androidApplicationId)
```

These accessors supply no defaults and never return null. A value the root build
file never set has no value at all, and reading it stops the build. That is on
purpose: quietly falling back to something like `?: 24` would put a second copy
of that number in the consumer, which is the duplication this plugin exists to
remove.

Reading across projects means this is not compatible with Gradle Isolated
Projects. Neither is the rest of the plugin.

### When values resolve

Most values are settled before any subproject build file runs, so reading them
eagerly during configuration is safe:

```kotlin
versionCode = kiteConfig.versionCode.get()
```

Two resolve later, because they depend on inspecting every project first:

| Value | Reading it eagerly |
| --- | --- |
| `canonicalLocales` | returns an empty list, unless you set `locales { tags }` |
| `resolvedSharedProjectPath` | has no value, unless `modules { shared }` is declared |

Neither affects what the build itself uses; the cost is only to the caller that
asked too early. Wire them into a task instead and let them resolve at execution
time:

```kotlin
someTask.localeList.set(kiteConfig.canonicalLocales)
```

## Compatibility

Gradle 8.5 and newer, AGP 8.5.2 through 9.5.x, KGP 2.4.x and 2.5.x, Compose 1.11 through
1.14.x, on a JDK 17 or 21 daemon.

A dedicated `agpCompatibilityTest` builds real consumer projects on Gradle 8.5,
8.9, 8.14.4 and 9.9.3, against AGP 8.5.2, 9.0.1, 9.2.1 and 9.5.3, with KGP 2.4.0 and
2.5.0, and against Compose 1.11.1 and 1.14.0-alpha01. `wizardBuildTest` builds the APK, the
iOS framework and the desktop package of one project with the four-line setup, on macOS.
KGP 2.5.x needs Gradle 8.14 or newer. In a module that applies both plugins, KGP 2.5.x
also needs AGP 8.8.2 or newer. The Kotlin plugin stops such a build with its own message.
Each plugin also has its own Gradle range, so not every combination inside these ranges
builds. CI runs Gradle on JDK 21 on Linux, macOS and Windows. The plugin is compiled and
tested with a JDK 25 toolchain, and `agpCompatibilityTest` runs its consumer builds on
JDK 21. One more Linux job builds the plugin with Gradle on JDK 17 and applies it in a
build on JDK 17. That job skips the tests.
The plugin is compiled against the JDK 17 API. Each build runs twice.
CI then checks that the second run reuses the configuration cache entry, and
that no tracked file changed.

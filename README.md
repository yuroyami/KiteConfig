<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/readme/hero-dark.svg">
    <img src="art/readme/hero-light.svg" width="100%" alt="KiteConfig, a plugin for Gradle and the Kotlin Toolchain. One config block for your KMP app, to unify app name, app id, version number and code, logo, etc. A stamp has one handle and four pads, for Android, Apple, Windows and Linux. Its bar carries a kiteConfig block with the name, the version and the logo of an app. One press puts them on an Android phone, an iPhone, a desktop and a laptop. The Gradle plugin id is io.github.yuroyami.kiteconfig, version 3.4.0.">
  </picture>
</p>

<p align="center">
  KiteConfig is a build plugin for <b><a href="#setup-with-gradle">Gradle</a></b> and the <b><a href="#setup-with-the-kotlin-toolchain">Kotlin Toolchain</a></b>.<br>
  You get one config block for your Kotlin Multiplatform (KMP) app. It unifies the app name, app id,
  version number and code, logo, launch screen, languages and SDK levels on Android, iOS and desktop.
</p>

<p align="center">
  The Gradle plugin does all of this. The Kotlin Toolchain plugin does <a href="toolchain/README.md#what-the-plugin-can-and-cannot-do">a part of it</a>.
</p>

<p align="center">
  <sub>AI tools wrote much of the code, tests and documentation in this project, under the direction
  and review of its author.</sub>
</p>

<p align="center">
  <a href="https://plugins.gradle.org/plugin/io.github.yuroyami.kiteconfig"><img src="https://img.shields.io/gradle-plugin-portal/v/io.github.yuroyami.kiteconfig?label=plugin%20portal" alt="Gradle Plugin Portal"></a>
  <a href="https://github.com/yuroyami/KiteConfig/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/yuroyami/KiteConfig/ci.yml?branch=main&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License: Apache-2.0"></a>
</p>

<p align="center">
  <b><a href="https://yuroyami.github.io/KiteConfig/">Documentation</a></b> · <a href="docs/settings.md">Every setting</a> · <a href="docs/questions.md">Questions</a> · <a href="CHANGELOG.md">Changelog</a>
</p>

## Setup with Gradle

Apply the plugin in the **root** `build.gradle.kts` only:

```kotlin
plugins {
    id("io.github.yuroyami.kiteconfig") version "3.4.0"
}

kiteConfig {
    appName = "Toast"
    appId   = "com.example.toast"
    version = "1.4.0"
    autoApply = true
}
```

That is a complete setup. KiteConfig finds your shared module and your app modules by itself.

Your Kotlin and Android plugins also need a line in the root file, with `apply false`.
[The setup guide](docs/index.md#the-shortest-setup-that-does-something) shows it.

> [!NOTE]
> With `autoApply = true`, a build also changes files that you commit, such as the Xcode project.
> Leave it off, and they change only when you run `./gradlew kiteApply`.

## Setup with the Kotlin Toolchain

A project that builds with `./kotlin` uses a block in `module.yaml`:

```yaml
plugins:
  kiteconfig:
    enabled: true
    appName: Toast
    appId: com.example.toast
    version: 1.4.0
```

This plugin writes the ids, the version and the build number into the Xcode project.
It also checks the Android settings and generates `KiteBuildConfig`.
[Its guide](toolchain/README.md) has the setup, and a [table of what it lacks](toolchain/README.md#what-the-plugin-can-and-cannot-do).

## What the Gradle plugin can set

| You write | What it changes |
| --- | --- |
| `appName`, `appId`, `version` | The name, the id and the version on every platform. The build number comes from the version. |
| `logo { }` | The app icons of Android, iOS and the desktop, from one PNG and a background color. |
| `splash { }` | The launch screen, with an optional dark version. |
| `debug { }` | Another id, name and icon for the debug build, so it installs next to the store app. |
| `locales { }` | The languages of the app. The default is the languages of your Compose resources. |
| `buildConfig { }` | A Kotlin object with your constants, for shared code. |
| `android { sdk() }`, `jvm { }` | The SDK levels and the Java level. |

[Every setting](docs/settings.md) shows all of them in one block, with the defaults.

## Change one platform

A platform block holds only what is different there:

```kotlin
kiteConfig {
    appName = "Toast"
    version = "1.4.0"

    ios { appName = "Toast Lite" }
    android { version { rebuild = 1 } }   // a second upload of 1.4.0
}
```

The order of the lines does not matter.

## Install debug and release side by side

```kotlin
kiteConfig {
    appName = "Toast"
    appId   = "com.example.toast"

    debug {
        appId { suffix = ".debug" }
        appName = "Toast Dev"
    }
}
```

[Debug builds](docs/debug-builds.md) also covers a second icon.

## Read a value in another build file

```kotlin
import io.github.yuroyami.kiteconfig.kiteConfig

val code = kiteConfig.versionCode.get()
```

[Reading values back](docs/reading-values.md) lists the values.

## Commands

| Command | What it does |
| --- | --- |
| `./gradlew kiteVerify` | Prints the values that KiteConfig uses. |
| `./gradlew kitePlan` | Lists the changes that an apply would make. It writes nothing. |
| `./gradlew kiteApply` | Makes the changes. |
| `./gradlew kiteDoctor` | Looks for problems in the setup. |

The first time KiteConfig changes a file of yours, it keeps a copy under `.kiteconfig/recovery`.
[How changes are applied](docs/applying-changes.md) has the rules, and the lines for your `.gitignore`.

## Good to know

- It needs Gradle 8.5 or newer. [Compatibility](docs/index.md#compatibility) lists the Android, Kotlin and Compose versions.
- After you change an iOS value, sync the project in the IDE or run `./gradlew kiteApplyIos`. Xcode uses the new value in its next build.
- The icon must be a PNG. SVG files do not work.
- KiteConfig does not sign your app or upload it to a store.
- Do you come from version 1 or 2? Read [Upgrading](docs/upgrading.md).

## License

Apache-2.0. See [LICENSE](LICENSE).

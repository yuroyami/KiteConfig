# Reading values back

Everything KiteConfig resolved is readable from any build file, not just the
root. One import, then use it:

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
| Identity | `appName`, `appNameFor(platform)`, `appId`, `appIdFor(platform)`, `debugAppNameFor(platform)`, `debugAppIdFor(platform)`, `androidApplicationId`, `iosBundleId`, `desktopBundleId` |
| Build | `canonicalLocales`, `localesFor(platform)`, `jvmTarget`, `jvmTargetFor(platform)`, `jvmToolchain`, `jvmToolchainFor(platform)`, `resolvedSharedProjectPath`, `minSdk`, `targetSdk`, `compileSdk`, `ndk` |

`platform` is a `KitePlatform`: `ANDROID`, `IOS` or `DESKTOP`. `version`, `canonicalLocales`,
`jvmTarget` and `jvmToolchain` are the shared values, so use the lookup when a
platform block sets its own. The two `debug`
lookups give the value of the debug build, which is the release value wherever
`debug { }` sets nothing. Desktop has no debug build, so it always gets the
release value.

Every one is a lazy `Provider`, so wiring one into another task's property costs
nothing at configuration time:

```kotlin
someOtherTask.someProperty.set(kiteConfig.androidApplicationId)
```

## Values you never declared

These accessors supply no defaults and never return null. A value the root build
file never set has no value at all, and reading it stops the build:

```kotlin
kiteConfig.version.get()   // declared     -> the value
                           // not declared -> throws
```

That is on purpose. Reading a value you never declared is a mistake in the build
file, and quietly falling back to something like `?: 24` would put a second copy
of that number in the consumer, which is the duplication this plugin exists to
remove.

## When values resolve

Most values are settled before any subproject build file runs, so reading them
eagerly during configuration is safe. Two resolve later, because they depend on
inspecting every project first:

| Value | Reading it eagerly |
| --- | --- |
| `canonicalLocales` | returns an empty list, unless you set `locales { tags }` |
| `resolvedSharedProjectPath` | has no value, unless `modules { shared }` is declared |

Wire them into a task instead and let them resolve at execution time:

```kotlin
someTask.localeList.set(kiteConfig.canonicalLocales)
```

## Using it inside a task

Capture the provider **inside** the task configuration block, not at script level:

```kotlin
tasks.register("printId") {
    val appId = kiteConfig.androidApplicationId   // inside the block
    doLast { println(appId.get()) }
}
```

A script-level `val` makes the `doLast` lambda capture the build script object,
which the configuration cache cannot serialize. This is a general Gradle rule,
not specific to KiteConfig, but it is the first thing people hit.

## Limits

Configure the plugin in the root build file and read it everywhere else. The
view is read-only, and the model is frozen before subprojects are evaluated, so
what you read is what the build uses.

Reading across projects means this is not compatible with Gradle Isolated
Projects. Neither is the rest of the plugin.

# Every setting

Every property, function, and block that exists, in one place. Lines marked
`default` show what you get by leaving them out.

```kotlin
import io.github.yuroyami.kiteconfig.VersionSchemes

kiteConfig {

    // ───────────────────────── Shared facts ─────────────────────────
    appName = "Jetzy"
    appId   = "com.example.jetzy"
    version = "1.4.0"                 // any String or Provider<String>

    // ──────────────────── Apply source edits automatically ───────────
    autoApply = true                  // default false

    // ───────────────────── Shared details, all optional ──────────────
    version {
        scheme(VersionSchemes.DEFAULT)  // default. Or: scheme { v -> "..." }
        rebuild = 0                     // default
    }

    locales {
        tags = listOf("en", "ar", "fr") // default: detected from Compose resources
    }

    logo {                              // on as soon as foreground is set
        foreground = file("art/logo.png")
        background = color("#102A43")   // or image(file("art/logo-bg.png"))
        foregroundScale = 0.75          // default: each renderer's native ratio
        overlay = file("art/badge.png") // drawn over the mark, same size and position; optional
    }

    splash {                            // off until enabled = true
        enabled = true
        image = file("art/splash.png")          // default: logo.foreground
        backgroundColor = "#101014"             // default: the logo's color background
        dark {                                  // on as soon as one dark value is set
            image = file("art/splash-dark.png") // default: the light image
            backgroundColor = "#000000"
        }
    }

    debug {                             // each value is off until you set it
        appId { suffix = ".debug" }     // release id + suffix, on Android and iOS
        appName = "Jetzy Dev"
        logo { overlay = file("art/debug-ribbon.png") }   // unset leaves follow the release icon
    }

    jvm {
        toolchain = 21                  // default: whatever the module declares
        target = 17                     // default: whatever the module declares
    }

    buildConfig {                       // on as soon as a field is declared
        packageName = "com.example.jetzy"   // default: kiteconfig.generated
        className = "AppInfo"               // default: KiteBuildConfig
        includeIdentity = true              // default
        allowBuildCache = false             // default
        stringField("API_HOST", "api.jetzy.app")
        intField("MAX_RETRIES", 3)
        // longField, booleanField, doubleField, each also taking a Provider
    }

    optIns {                            // on as soon as a marker is added
        add("kotlinx.cinterop.ExperimentalForeignApi")
        builtIns = true                 // default
        // projects(":shared")          // default: modules { shared }
    }

    // ───────── Platform blocks: differences and native settings ──────
    android {
        appName = "Jetzy Droid"
        appId { suffix = ".android" }   // applicationId = appId + suffix
        version {
            rebuild = 1
            publishedBuildNumber = "1001003999"   // new codes must beat it
            // buildNumber = "123"      // exact versionCode, scheme skipped
        }
        locales { filterResources = true }    // drop res folders outside the list
        logo { foregroundScale = 0.61 }
        splash { theme = "AppTheme" }         // your app theme
        debug {
            appId { suffix = ".dev" }   // this platform's debug id differs
            buildTypes("debug")         // default: the build types that count as debug
        }
        sdk(min = 26, target = 36, compile = 36)   // any subset
        ndk = "27.1.12297006"
        jvm { target = 17 }
        // autoApply = false            // this platform only: manual kiteApply
    }

    ios {
        appId = "com.example.jetzy.ios" // exact. Or appId { suffix = ".ios" }
        version = "1.4.0"               // the marketing version shown in the store
        version {
            rebuild = 2
            // buildNumber = "42"       // exact CFBundleVersion, scheme skipped
            publishedBuildNumber = "1001003992"
        }
        locales { tags = listOf("en", "fr") }  // replaces the shared list here
        splash { enabled = false }              // light only: splash { dark { enabled = false } }
        debug {
            appName = "Jetzy (Xcode)"
            configurations("Debug")     // default: the configurations that count as debug
        }
        infoPlist {
            path = file("iosApp/iosApp/Info.plist")   // default: INFOPLIST_FILE of the Xcode target
            proMotion = true                          // default: key left alone
            nonExemptEncryption = false               // default: key left alone
        }
        // xcodeTargets("iosApp")       // only when several app targets exist
        pbxproj = file("iosApp/iosApp.xcodeproj/project.pbxproj")           // default
        podfile = file("iosApp/Podfile")                                      // default
        appDirectory = file("iosApp")                                         // default
        appIconDirectory = file("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset") // default
        // renameSharedModule(from = "shared", to = "Shared")  // one-time migration
    }

    desktop {
        appName = "Jetzy Desktop"
        logo {
            roundMac = true             // default
            foregroundScale = 0.85
        }
        jvm { target = 17 }
        linuxPackageName = "jetzy"      // default: derived from appName
        deriveUpgradeUuid = true        // default false: stable Windows MSI upgrade id
    }

    web {
        ioWorker {                      // off until enabled = true
            enabled = true
            targets("js")               // required: at least one browser target
            packageName = "com.example.jetzy.generated"
        }
    }

    // ───────────── Root selection, plumbing, safety ──────────────────
    only(android, ios)                  // default: every platform found
    skip(desktop)                       // exclusion wins over everything

    // modules {                        // only when detection guesses wrong
    //     shared = ":shared"
    //     androidApps(":androidApp")
    //     desktopApps(":desktopApp")
    //     composeResources = file("shared/src/commonMain/composeResources")
    // }

    dryRun  = false                     // default. Also -Pkiteconfig.dryRun=true
    backups = true                      // default. Also -Pkiteconfig.backups=false
    // ignoreVersionGuards = true       // needs @file:OptIn(DiscouragedKiteApi::class)
}
```

The values above are examples, not recommendations.

## How values resolve

The closest value wins: the platform block, then the root, then the built-in
default. Nothing is copied when a block opens, so this does what it looks like
no matter which line comes first:

```kotlin
kiteConfig {
    ios { version { rebuild = 2 } }
    version { rebuild = 1 }    // Android and desktop get 1. iOS keeps 2.
}
```

Every block is scoped to itself. `android { skip(ios) }` does not compile, and
neither does `ios { jvm { } }`, because iOS has no JVM.

To stop one value reaching one platform, turn its delivery off there:

```kotlin
ios { appName { enabled = false } }   // iOS keeps whatever name it has
```

The value stays readable. Only the write stops. To remove a platform
altogether, use `skip()` at the root, which nothing can argue with.

## Build numbers

`version` is what users see. The build number is derived from it:

```kotlin
version = "1.4.0"                     // 1.4.0 becomes 1001004000
android { version { rebuild = 1 } }   // and 1001004001 on the next upload
```

The scheme returns text, because the stores disagree about what a build number
looks like. Android reads it as the one whole number Google Play wants. Apple
compares it by numeric component, so a dotted build number works there:

```kotlin
ios {
    version { scheme { v -> "${v.major}.${v.minor}.${v.patch * 10 + v.rebuild}" } }
}
```

`publishedBuildNumber` is the highest number you have already shipped on that
platform. The next one has to beat it, or the build stops before release.
Nothing contacts a store; this is a value you keep yourself.

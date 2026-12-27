# Upgrading

## From 2.x to 3.0.0

The DSL and the values you read back did not change. Only the exception type
did: a failure from a KiteConfig rule now throws `KiteConfigException`, which
is a `RuntimeException`, instead of `GradleException`. The build fails with the
same message. If your build logic catches `GradleException` around a
KiteConfig value, catch `RuntimeException` instead.

## From 1.0.0 to 2.0.0

2.0.0 renames a lot. Old names do not compile, so nothing changes behaviour
silently.

| 1.0.0 | 2.0.0 |
| --- | --- |
| `id = "x"` | `appId = "x"` |
| `id("x") { android { suffix = ".a" } }` | `android { appId { suffix = ".a" } }` |
| `appName("x") { ios("y") }` | `ios { appName = "y" }` |
| `version("x") { formula { } }` | `version { scheme { } }` |
| `version("x") { android { reupload = 1 } }` | `android { version { rebuild = 1 } }` |
| `android { pin = 123 }` | `android { version { buildNumber = "123" } }` |
| `android { shipped = 1001003090 }` | `android { version { publishedBuildNumber = "1001003090" } }` |
| `ios { marketingVersion = "1.4" }` | `ios { version = "1.4.0" }`, or `ios { version = "1.4"; version { buildNumber = "7" } }` |
| `locales { pin("en") }` | `locales { tags = listOf("en") }` |
| `locales { filterAndroidRes = true }` | `android { locales { filterResources = true } }` |
| `logo { background = file(...) }` | `logo { background = image(file(...)) }` |
| `logo { backgroundColor = "#..." }` | `logo { background = color("#...") }` |
| `logo { android { safeZone = 0.6 } }` | `android { logo { foregroundScale = 0.6 } }` |
| `logo { desktop { roundMac = true } }` | `desktop { logo { roundMac = true } }` |
| `splash { }` turned it on | `splash { enabled = true }` |
| `splash { android { theme = "T" } }` | `android { splash { theme = "T" } }` |
| `jvmTarget = 21` | `jvm { target = 21 }` |
| `<topic> { skip(ios) }` | `ios { <topic> { enabled = false } }` |
| every `rewrite { }` block | `autoApply = true`, or run `kiteApply` |
| `rewrite { auto = true }` | `autoApply = true` |
| `logo { rewrite { replaceOld = true } }` | nothing: adoption is automatic and backed up |
| `ios { rewrite { targets("iosApp") } }` | `ios { xcodeTargets("iosApp") }` |
| `ios { rewrite { cleanPlist = true } }` | nothing: plist keys follow the facts |
| `ios { rewrite { onConflict = ... } }` | nothing: managed keys carry your value |
| `ios { rewrite { proMotion = true } }` | `ios { infoPlist { proMotion = true } }` |
| `ios { infoPlist = file(...) }` | `ios { infoPlist { path = file(...) } }` |
| `ios { rewrite { renameSharedModule(a, b) } }` | `ios { renameSharedModule(a, b) }` |
| `./gradlew kiteRewriteLogo`, `kiteRewriteXcode` | `./gradlew kiteApply` |
| `kiteConfig.id` | `kiteConfig.appId` |
| `ios { deploymentTarget = "15.0" }` | nothing: read from your Xcode project |
| `android:label="${appName}"` in your manifest | nothing: delete the line |
| `android:theme="${kiteSplashTheme}"` in your manifest | nothing: delete the line |

Four things change meaning, not just spelling:

- A project with `logo { }` and no `rewrite { }` used to get desktop icons only.
  With `autoApply = true` it now also installs the Android and iOS icons.
  Without it, nothing changes until you run `kiteApply`.
- An empty `splash { }` used to turn the launch screen on. It no longer does.
- Android gets the app label and the splash theme from a manifest KiteConfig
  generates and AGP merges over yours. Both hand-written lines can go. If you
  keep them, they still work, and `kiteDoctor` tells you which of your own
  manifest values is being replaced.
- `VersionCodeScheme.compute` returns `String` instead of `Int`. A scheme that
  returns an integer needs `.toString()`. The default scheme produces exactly
  the same digits as before, so a published app keeps its numbering.

`only()` with no arguments used to mean "everywhere". It is now an error.

## Name and version history

This plugin has had three names. It shipped as `kmp-ssot` at 0.1.0, became
KiteSSOT, and is now KiteConfig. The `KTCNFG` diagnostic prefix replaced an
older `KMPS` prefix left over from the first name.

KiteSSOT published its last release as 4.2.0, under the plugin id
`io.github.yuroyami.kitessot`. KiteConfig started again at 1.0.0, so a 4.x
version is older than every KiteConfig release. 2.0.0 is the DSL reshape
described above, and 3.0.0 adds the plugin for the Kotlin Toolchain.

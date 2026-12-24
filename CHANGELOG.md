# Changelog

All notable changes to this project are documented here. Format loosely follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions track the
Gradle Plugin Portal releases.

## 3.4.0

### Added

- `versionFor`, `localesFor`, `jvmTargetFor` and `jvmToolchainFor` read back the
  value of one platform.
- `android { compileSdkMinor }` sets a minor SDK level on AGP 9.
- `version { scheme }`, `ios { xcodeTargets }`, `ios { previousSharedModuleName }`
  and `ios { newSharedModuleName }` can be set as properties.
- A Groovy script can write `sdk(26, 36)` and `foregroundScale 0.75`.

### Changed

- KiteConfig supports the Compose Gradle plugin 1.11.0 through 1.14.x, alpha
  versions included. The upper limit was 1.13.x. The plugin compiles against
  1.14.0-alpha01.
- The Kotlin Toolchain plugin module needs Kotlin Toolchain 0.15.0 or newer.
  Before, the minimum was 0.14.1. The install script stops on an older
  toolchain. Run `./kotlin update` before you install.
- The iOS rewrite adds a setting that the application target does not state:
  the name, the bundle id, the marketing version, the build number and the icon
  catalog. It writes them into the target of the Xcode project, where they win
  over `Config.xcconfig`. Before, the rewrite stopped with "is missing required"
  and changed nothing.
- The bundles inside the iOS app follow it. Extensions, App Clips and watch apps
  get the same versions, and their bundle ids move with the app id, also for
  `debug { appId }`. Before, they kept the old values without a warning, and Xcode
  refused the build. An id with another prefix gives a warning.
- KiteConfig edits the `Info.plist` that `INFOPLIST_FILE` of the Xcode target names.
  Before, it looked only at `iosApp/iosApp/Info.plist`. It warns when
  `ios { infoPlist { path } }` is a file that Xcode does not read.
- `splash { enabled }`, `infoPlist { proMotion }` and `infoPlist { nonExemptEncryption }`
  fail when the Xcode project has no source `Info.plist`, and the message says what to
  do. Before, the assets were installed and nothing showed them. A project without
  an iOS app gets a warning, and no `iosApp` folder.
- `renameSharedModule` lists every pod and Swift line that still names the old module,
  with its file and line. Before, those lines stayed without a sign.
- The iOS deployment target is checked by the iOS tasks and by `kiteCheck`, no longer
  by every build.
- An Xcode project file larger than 16 MB is refused with a clear message. Before, a
  file up to 64 MB was accepted and could fill the memory of Gradle.
- `kiteCheck` asks for one new `kiteApply` of the iOS icon, because the receipt now
  also records `foregroundScale`.
- `kiteApply` leaves out a platform that the project does not have. Without an
  Xcode project, an asset catalog or an iOS path that you set, it skips the iOS
  icons and creates no `iosApp` folder. Without an Android application it skips
  the Android icons. It prints one line for each. Before, it created the folder
  or failed.
- `only()` without a platform stops the build. Before, it selected every
  platform.
- A module selector that names a project outside the build fails with a list of
  the real projects.
- With configure on demand, `buildConfig` and `web { ioWorker }` need the shared
  module by name in `modules { shared }`. The build stops with that message.
  Before, it used an old generated file or none.
- The warning about replaced module values also names the NDK version, the
  `appName` placeholder, the source and target compatibility of `compileOptions`,
  and the `jvmTarget` of the module's `kotlin { }` block. A second warning names
  product flavor values that win over `kiteConfig { }`.
- A Kotlin module of AGP 9 with built-in Kotlin gets `android { jvm { target } }`
  for Kotlin too, even when the module sets its own `jvmTarget`.
- `android { jvm { } }` no longer changes the JVM targets of a Kotlin
  Multiplatform module. They use the shared or the desktop level, or their own.
- A root task that only depends on report tasks, for example `ci` with
  `dependsOn("kiteCheck")`, is configured as an ordinary build. A name on the
  command line decides what a report run is.
- When the logo reaches Android and no manifest of the module names an icon, the
  build sets `android:icon` and `android:roundIcon` to the installed icons.
- `KTCNFG094` and `KTCNFG095` are advice about when changes are applied, so they
  pass now. `KTCNFG095` appears only when the Xcode project exists. An aligned
  project can pass `kiteCheck --fail-on-warnings`. Before, a project with iOS
  never could.
- `KTCNFG080`, `KTCNFG081` and `KTCNFG084` to `KTCNFG087` are skipped when the
  project has no Compose Desktop application. `KTCNFG085` and `KTCNFG086` read
  the installer formats: an error when the project builds a format that refuses
  the value, a pass when it builds none, and a warning when the formats cannot be
  read. A version over the Windows limits was always a warning before.
- A Linux package name that jpackage refuses for a `.deb` file stops the build,
  for a derived name and for `desktop { linuxPackageName }`. Before, `packageDeb`
  failed at release time.
- `kiteCheck` reports every broken rule in one run, one `KTCNFG100` finding for
  each. Before, it stopped at the first one.
- `KTCNFG050` warns when your own version scheme gives a later version no higher
  number.
- The report tasks print color only with `--console=rich` or
  `-Pkiteconfig.color=true`. The Gradle daemon cannot see a terminal, so the old
  automatic mode never worked.
- `KTCNFG001` is skipped when no Android application exists. Before, it warned.
- Text backups of `project.pbxproj`, `Info.plist`, the `Podfile` and Swift files
  go to `.kiteconfig/recovery/text`. Before, they were written beside the file,
  where an Xcode folder could copy them into the app. A `.kiteconfig.bak` file
  that exists already stays the only backup of its file. The Toolchain plugin
  does the same.
- The icon dry run lists what will really change: files to add, replace, remove
  and take over. It prints no line for an unchanged file, and it fails with the
  same error as the real run.
- An unchanged Android logo is no longer decoded, rendered or logged again. An
  unchanged iOS icon is no longer logged.
- `kiteApplyAndroid` no longer runs `kiteInternalLegacyIconCleanup`. The logo
  task takes over the old icons itself. The cleanup task still exists, and it
  does nothing until the new icons are installed.
- With `backups = false` the icon installers replace existing icon files without
  a copy. Before, iOS refused and Android made copies anyway.
- The guides show one `.gitignore` block for recovery copies, lock files and old
  backup files.
- Generated icons have new pixels, so an icon that an older version installed is
  out of date once. `kiteDoctor` and `kiteCheck` report it with `KTCNFG031`,
  `KTCNFG022` or `KTCNFG025`. Run `kiteApply` once. The installer replaces the old
  files, and it still refuses files that you edited.
- With `roundMac` on, which is the default, the macOS icon has the transparent
  border of Apple's icon grid: a square of 824 px in a canvas of 1024 px. Before,
  the icon filled the canvas and looked too big in the Dock. With
  `roundMac = false` your art still fills the canvas.
- Android 12 splash art that reaches into the corners is drawn smaller, so the
  round mask of the system hides none of it. Art that fits keeps its size.
- `buildConfig { packageName }` and `web { ioWorker { packageName } }` refuse
  `kotlin` and `kotlin.*`, and every segment made only of underscores. Field and
  class names made only of underscores are refused too. Before, the generated
  file did not compile.
- Kotlin Toolchain plugin: an `appId` that neither Android nor Apple accepts stops the build. Before, the generated object got the bad value.
- Each release has one checksum list with plain file names. `shasum -a 256 -c artifact-checksums.sha256` works in the folder that holds the downloads.

### Fixed

- `kiteApply`, `kiteApplyIos` and `autoApply` work on projects made by the Kotlin
  Multiplatform wizard. Before, every such project was refused, because the
  wizard keeps the name, the id and the versions in `Config.xcconfig`.
- A setting in the Xcode project that already holds the right value is left as
  it is written. New values use the spelling of Xcode: `PRODUCT_NAME = Demo` and
  `"AppIcon-Debug"`. Before, each apply after a save in Xcode changed those lines
  back. New regions go to the end of `knownRegions`, and the order of the others
  stays.
- An iOS apply no longer warns about `INFOPLIST_KEY_CFBundleDisplayName` and
  `INFOPLIST_KEY_CFBundleName`, which most projects do not need. Messages name the
  target and the build configuration. Before, they gave an offset in the file.
- A new iOS app name also updates `TEST_HOST` of the unit test targets. Before,
  those tests could not start.
- A dollar sign in an iOS app name is written as `$$`. Before, `A$AP` became `A` in
  the app. A name with `/`, or with `.` at the start, is refused for iOS. It still
  works on Android.
- A setting with a condition, such as `PRODUCT_BUNDLE_IDENTIFIER[sdk=iphoneos*]`,
  gives a warning when it hides the new value.
- `ios { splash { } }` and `desktop { splash { } }` reach their own platform. Before,
  iOS and desktop used the values of `android { splash { } }`, and a splash declared
  only for iOS failed.
- `splash { dark { enabled = false } }` turns the dark launch screen off, for all
  platforms or for one. Before, nothing read this switch.
- `Info.plist` is updated also when the name or the version is set only in `ios { }`, or
  when only locales are set.
- An edit of `Info.plist` changes only the keys of KiteConfig. Before, a plist with
  `<string></string>`, Windows line ends, an emoji or other normal spelling was refused.
- Turning the iOS splash off removes its entries from `Info.plist` and its empty folders
  from the asset catalog.
- A Gradle plugin that brings Xerces, Xalan or Saxon no longer breaks the plist work.
- `kiteCheck` reports an iOS icon that was installed with another `foregroundScale`.
- iOS accepts a version with one or two parts, such as `1.4`, when you set the build
  number yourself.
- An edit in Xcode no longer discards the configuration cache of every Gradle build.
- `autoApply` also runs for `embedSwiftExportForXcode`, and for iOS targets with a
  custom name.
- `renameSharedModule` accepts Swift files with regex literals such as `/"/` and with
  quotes inside a string interpolation. It skips files that do not name the module. An
  error names the file and the line.
- A request that starts a report task by an alias, an abbreviation or with an
  option no longer builds an artifact with half of the values, and the plugin no
  longer resolves task dependencies during configuration.
- `appId`, `appName`, `version` or `logo` set only in a platform block reaches
  that platform and is validated there. Before, several of them needed the root
  value too.
- A rule for one platform no longer stops a build that turned the value off on
  that platform.
- An Android value that cannot be applied because the Android plugin is not
  visible always stops the build. Before, a debug value, a splash or a value of
  the `android { }` block was dropped without a message.
- `autoApply` works when a plugin creates `preBuild` or `prepareKotlinIdeaImport`
  before the `kiteConfig` block runs, for example with the app in the root
  project.
- `ignoreVersionGuards` works for an Android or Kotlin plugin in the root
  project.
- A classic Android library module with JVM targets gets the newer of the Android
  and the desktop toolchain.
- `compile = 36` keeps the minor SDK level of a module on 36.1.
- `modules { }` selectors accept every project name that Gradle accepts.
- `locales { enabled }` cannot change after the model is read.
- The build prints a warning when several Kotlin Multiplatform modules leave
  locale discovery without a module to read.
- `kiteCheck` and `kiteDoctor` compare each platform with its own name, version,
  identifier, locales and logo. Before, they compared with the shared value, so a
  project with a platform override failed right after `kiteApply`.
- `kiteCheck` runs the rules that need the projects of the build too: published
  build numbers, SDK levels, NDK, module selection, `buildConfig`, `optIns` and the
  web worker. Before, it passed configurations that the build refused.
- `KTCNFG092` finds a hand-written `android:theme` in a detected Android module.
  Before, it only looked when `modules { androidAppDirectory }` was set.
- `kitePlan` lists the changes an apply would still make under "Planned changes",
  and prints `[nothing to change]` for an applied project. Before, it always
  printed `[not calculated]`.
- `kiteVerify` prints the name, version, build number and locales of each platform
  that differs from the shared value.
- Every SARIF result has a location, so code scanning shows it. A finding without
  a file points at the root build script. A Windows path inside the project is
  relative, whatever the case of the drive letter.
- Error messages, reports and the API reference name settings that exist, for
  example `android { splash { theme } }` and `android { logo { foregroundScale } }`.
- A file is replaced in one atomic step. Before, the old file was moved away
  first. A failed second move could delete `project.pbxproj` or `Info.plist`, and
  a killed build could leave the path empty while the next run reported success.
- A rewrite puts back an original that a stopped run of version 3.3.0 or older
  left hidden, and `kiteDoctor` reports it.
- A stopped icon update no longer blocks every later run. A cancelled build now
  finishes the batch it is in, and after a kill the same task can run again.
- `kiteApplyAndroid --continue` no longer removes the launcher icons when the logo
  task fails.
- XML and JSON files that git checked out with CRLF line ends no longer count as
  edited by hand.
- The refusal of a changed icon names the receipt and gives a safe way out. A
  receipt with merge conflict markers is reported as such.
- The dry run of a text change shows every changed line. Before, edits far apart
  were cut off after 40 lines.
- `logo { foreground }`, `logo { overlay }` and the splash images can be the output
  of another task. That task then runs first. Before, every build failed with a
  circular reference error.
- A `.DS_Store`, `Thumbs.db` or `desktop.ini` file in a generated folder no longer
  stops the build.
- Installed files, receipts and backups get normal file modes instead of
  owner-only ones, and a replaced file keeps its mode.
- Small icons keep thin lines and smooth edges. Every size now averages all the
  pixels of your art. Before, a large logo broke into dots at 16 to 48 px.
- Round Android icons and rounded macOS icons have smooth edges.
- A background of any size reaches all edges of the icon. Before, sizes such as
  1500 or 2500 px left a white or transparent line on two sides.
- Gray PNG files with transparency keep their gray. Before, they came out too light.
- An embedded color profile is converted to sRGB, for example Display P3.
- Large 16-bit PNG files render in the default heap of 512 MB, and faster.
- The generated web worker file compiles in explicit API mode and with warnings
  as errors.
- A web worker job may end with a semicolon or a line comment. A job error
  carries its message in Firefox and Safari too.
- A generated build config compiles when its class is named like a Kotlin type,
  for example `Int`, or when a field named `Int` or `Long` stands beside a
  minimum value.
- `android { locales { filterResources } }` keeps the folders `values-iw`,
  `values-in` and `values-ji` for `he`, `id` and `yi`. Before, Hebrew, Indonesian
  and Yiddish text was missing from the APK.
- Kotlin Toolchain plugin: errors about locales, the version, the build number and `buildConfig` name the setting in `module.yaml`. Before, they named the Gradle DSL.
- Kotlin Toolchain plugin: `kiteSyncIos` trims the version, as the generated object does.
- `install-kiteconfig.sh` puts the earlier `./kiteconfig` back when the install stops halfway, and refuses a pre-release toolchain that is older than the minimum.
- Release workflow: a re-run of the failed jobs finds the staged candidate, and a server error no longer counts as "not published".

## 3.3.0

### Changed

- `jvm { toolchain }` is a default now. A module that sets its own Java
  toolchain keeps it. Before, KiteConfig replaced it. When the toolchain cannot
  be set, the build prints a warning. Before, the message was at `info` level.
- A Kotlin Multiplatform module with an Android target and JVM targets builds
  each target at the level of its platform. The JVM targets use
  `desktop { jvm { target } }`. The module takes the newer of the two
  toolchains. Before, every target used the Android level.

### Fixed

- The root `logo { enabled = false }` and `locales { enabled = false }` turn the
  topic off on every platform. A platform switch still wins. Before, the plugin
  did not read the root switches. The root logo switch cannot turn on a logo
  that has no art.
- `jvm { toolchain }` reaches every Android application and library module:
  with the built-in Kotlin support of AGP 9, with the Kotlin Android plugin, or
  without Kotlin. AGP reads the toolchain early, so the value was often too late
  or never set. The 3.2.0 entry said that `android { jvm { } }` reaches every
  supported AGP version. That was true for `target` only.
- The Android logo task and the legacy icon cleanup task wait for each other.
  Before, one build could fail with `OverlappingFileLockException`. The cleanup
  task also runs after the logo task now.
- A JVM value set only in a platform block, or a root `toolchain` alone, is
  validated early and triggers the classloader checks. The error names the
  property that holds the bad value. Before, only the root `target` was
  checked, and the error always named `jvm { target }`.
- Removing the iOS splash catalog or the iOS debug icon runs the same path checks
  as the install. A file edited by hand now stops the removal before any file is
  deleted. Before, the files checked before it were already gone.
- An Apple build number accepts the ASCII digits 0 to 9 only. Before, Arabic-Indic
  and other Unicode digits passed.
- The source rewrite lock is opened without following symlinks, and a Windows
  junction inside a rewrite path is refused.
- The `knownRegions` rewrite keeps the line ending of the project file and
  compares region names without case. The spelling already in the file wins.

## 3.2.0

### Changed

- KiteConfig supports the Kotlin Gradle plugin 2.4.x and 2.5.x. The upper limit
  was 2.4.x, so the build stopped with `KITECONFIG-COMPAT-004` on Kotlin 2.5.0.
  Kotlin 2.5.x needs Gradle 8.14 or newer.
- The plugin compiles against the Kotlin Gradle plugin 2.5.0, AGP 9.5.3 and
  the Compose Gradle plugin 1.13.0. The real consumer fixtures use AGP 9.5.3
  on Gradle 9.9.3, with Kotlin 2.4.0 and Kotlin 2.5.0. The AGP 8.5.2 floor
  fixtures did not change.
- The Kotlin Toolchain plugin module and its samples use Kotlin Toolchain
  0.14.1 and Kotlin 2.5.0.
- The build uses Gradle 9.9.3, JUnit 6.2.0-M1, Dokka 2.3.0 and CycloneDX 3.6.1.
- An unsupported Compose Gradle plugin version stops the desktop wiring with
  `KITECONFIG-COMPAT-008`. Before, only `kiteDoctor` reported it. The supported
  range is 1.11.0 to 1.13.x, and `ignoreVersionGuards` turns the stop off.
- The docs site is built from the release tag, so it describes the latest release.
- The install steps of the Kotlin Toolchain plugin download the install script of
  a release and check its SHA-256 before the run. Each release publishes the
  script and its SHA-256 as release files.

### Added

- `kiteCheck` has two command line options: `--format=JSON` or `--format=SARIF`,
  and `--fail-on-warnings`.
- Kotlin Toolchain plugin: `buildConfig.includeIdentity: false` leaves the app
  name, the version, the ids and the locales out of the generated object.
- Kotlin Toolchain plugin: the install script checks the Kotlin Toolchain version
  of the project before it changes a file.

### Deprecated

- `PlistConflictPolicy`. No member of the `kiteConfig` block selects a policy.
  KiteConfig always replaces the `Info.plist` keys that it manages.

### Fixed

- `kiteApply` no longer stops in a project that has no source `Info.plist` at
  the default path. `kiteDoctor` and `kiteCheck` skip a missing `Info.plist` or
  Xcode project at the default path too, and report it only when the build
  script names the path.
- `android { version }` and `desktop { version }` set the version name of that
  platform. Before, they changed only its build number.
- `ios { locales { tags } }` and `android { locales { tags } }` reach their
  platform. Before, the plugin stored the list and did not read it.
- `android { jvm { } }` and `desktop { jvm { } }` reach their platform on every
  supported AGP version.
- A logo that only one platform block declares is installed on that platform.
- `web { ioWorker }` with targets or a package, but without `enabled = true`,
  prints a warning, because it generates nothing.
- Two source rewrites in one Gradle daemon wait for each other. Before, the
  second one could fail with `OverlappingFileLockException`.
- The Xcode project rewrite writes a bundle id or a region with a hyphen in
  quotes, as Xcode does. A save in Xcode and a sync no longer change the same
  line back and forth.
- The error for a shared project without the Kotlin Multiplatform plugin names
  the project.
- The docs, the KDoc and the task messages name only DSL members that exist.
- Kotlin Toolchain plugin: the `kiteIos` check passes when Xcode spells the same
  value another way.
- Kotlin Toolchain plugin: `ios.targets` accepts one target name. Several names
  gave every target the same bundle id.
- Kotlin Toolchain plugin: the generated object checks the app name, the version
  and the ids with the rules of the Gradle plugin.
- Kotlin Toolchain plugin: `kiteSyncIos` keeps its lock file in `.kiteconfig/`
  of the module, not in a `build/` folder of the module.
- Kotlin Toolchain plugin: the install script replaces only a folder that it
  installed before, and it swaps the new folder in one step.
- The docs describe how two modules of one app share one generated
  `KiteBuildConfig` in a Kotlin Toolchain project.

## 3.1.0

### Changed

- KiteConfig supports AGP 8.5.2 through 9.5.x. The upper limit was 9.3.x, so
  the build stopped with `KITECONFIG-COMPAT-002` on AGP 9.4 and 9.5.
- KiteConfig supports Compose 1.11.0 through 1.13.x. The upper limit was
  1.12.x, so `kiteDoctor` reported Compose 1.13 as unsupported.
- The plugin compiles against AGP 9.5.0 and Compose 1.13.0-beta01. The real
  consumer fixtures use AGP 9.5.0 on Gradle 9.9.0-rc-1. The AGP 8.5.2 floor
  fixtures did not change.
- The build uses Gradle 9.9.0-rc-1, JUnit 6.1.3, plugin-publish 2.2.1,
  Dokka 2.3.0-Beta and CycloneDX 3.5.1.

### Fixed

- The README said that an unsupported AGP or Kotlin version turns features off.
  The build stops instead, and the README now says so.

## 3.0.1

### Added

- `toolchain/install-kiteconfig.sh` installs or updates the Kotlin Toolchain
  plugin module in a project with one command. See
  [toolchain/README.md](toolchain/README.md).

### Fixed

- The Kotlin Toolchain plugin module set no Kotlin version, so Kotlin Toolchain
  0.13.0 compiled it with its default, Kotlin 2.4.20. The module now sets
  Kotlin 2.4.21, the version that KiteConfig is built with.
- An Xcode project with object IDs shorter than 24 characters failed the
  `kiteIos` check with a parse error, such as
  `pbxproj objects dictionary contains malformed entry`. Hand-made projects can
  have such IDs. KiteConfig now reads any object ID that Xcode reads without
  quotes. The Gradle plugin shares this code and gets the same fix.

To update a Kotlin Toolchain project, run the install script again.

## 3.0.0

### Added

- A plugin for the Kotlin Toolchain (`./kotlin`, `project.yaml` and
  `module.yaml`) in `toolchain/kiteconfig/`. It generates `KiteBuildConfig`,
  writes the Xcode project with `./kotlin do kiteSyncIos`, and adds the
  `kiteIos` and `kiteAndroid` checks to `./kotlin check`. It gives the same
  build numbers as the Gradle plugin. See
  [toolchain/README.md](toolchain/README.md).

### Changed

- The rules that do not need Gradle (validation, version codes, the source
  generators, file safety, image rendering, and the Xcode project, plist and
  Swift rewrites) moved into `kiteconfig-core`. The core ships inside the
  plugin jar, so the plugin still declares no dependencies. Its classes are in
  `io.github.yuroyami.kiteconfig.core` and are marked `@InternalKiteCoreApi`.
  Do not use them from build logic.
- A failure from one of these rules now throws `KiteConfigException` (a
  `RuntimeException`) instead of `GradleException`. The build fails with the
  same message. If your build logic catches `GradleException` around a
  KiteConfig value, catch `RuntimeException` instead.
- The plugin is built with Kotlin 2.4.21.

The public Gradle API did not change.

## 2.1.0

### Added

- `debug { }`: a debug build can have its own app id, name and icon, so it
  installs next to the released app instead of replacing it. Android reads it
  for the `debug` build type, iOS for the `Debug` configuration. Each value is
  looked up like everything else: `android { debug { } }` or
  `ios { debug { } }` first, then the root `debug { }`, then the platform's
  release value.

  ```kotlin
  kiteConfig {
      appId = "com.example.jetzy"
      debug {
          appId { suffix = ".debug" }
          appName = "Jetzy Dev"
          logo { background = color("#B00020") }
      }
  }
  ```

  Android gets `applicationIdSuffix` (or an exact id through the Variant API),
  its own label, and launcher icons generated into `build/` and attached to
  the debug variants only. iOS gets its own `PRODUCT_BUNDLE_IDENTIFIER`,
  `PRODUCT_NAME` and `ASSETCATALOG_COMPILER_APPICON_NAME` in the `Debug`
  configuration of the target you already have, plus an
  `AppIcon-Debug.appiconset` that is installed and removed under the usual
  receipts. No new scheme and no new target.
  `android { debug { buildTypes(...) } }` and
  `ios { debug { configurations(...) } }` name which build types and
  configurations count as debug.
- `logo { overlay }`: a PNG drawn over the mark, at the same size and
  position, on every platform. Use it to add a debug ribbon.
- `kiteConfig.debugAppIdFor(platform)` and `kiteConfig.debugAppNameFor(platform)`
  read the debug values back from any build file.
- `kiteVerify` prints a "Debug builds" section, `kitePlan` lists the debug
  catalog install and its removal, and `KTCNFG025` checks the debug catalog
  the way `KTCNFG022` checks the release one.

### Changed

- `kiteApplyIos` also installs, or takes back out, `AppIcon-Debug.appiconset`.
- `KTCNFG021` knows which configuration carries the debug identity, so a
  correctly applied project passes `kiteCheck`.
- The `KTCNFG022` hint now names `kiteApplyIos`, the task that installs the
  catalog, instead of `kiteApplyAndroid`.

## 2.0.1

### Fixed

- With iOS automatic application enabled, Android Studio / IntelliJ Gradle sync
  now applies the iOS plan before Xcode opens its project. Version, build-number
  and asset changes no longer wait until an iOS build has already started. The
  hook respects platform exclusions and iOS `autoApply` overrides; ordinary
  Android builds still apply only Android changes.

- `kiteDoctor` reported iOS project drift (`KTCNFG021`) for settings that already
  held the right value. It listed every setting it would write, and it treated
  `PRODUCT_NAME = Jetzy;` and `PRODUCT_NAME = "Jetzy";` as different. It now
  compares values: a project that differs only in quotes, or in the order of
  `knownRegions`, passes with a note, and the error names only the settings whose
  value differs. `kiteCheck` no longer fails a CI run over this.
- After writing the Xcode project, `kiteApplyIos` now prints `changed=` and
  `reformatted=` settings separately instead of one `keys=` list.

## 2.0.0

The DSL reshape. Every value still gets written once, but where you write it,
and who applies it, both changed. Old names do not compile, so nothing changes
behaviour quietly.

A complete setup is now four lines:

```kotlin
kiteConfig {
    appName = "Jetzy"
    appId   = "com.example.jetzy"
    version = "1.4.0"
    autoApply = true
}
```

### One switch instead of four permission blocks

`autoApply = true` is the only opt-in for changing files you commit. With it on,
an ordinary build applies what each platform needs. With it off, nothing touches
them until you run `kiteApply`.

That replaces every `rewrite { }` block, the `auto` flag inside each one, and the
task names that went with them. `kiteApply` applies every selected platform;
`kiteApplyAndroid` and `kiteApplyIos` apply one, so an Android build can never
drag iOS source edits along with it.

Three settings disappeared rather than moved:

- `replaceOld`, because installing an icon means claiming the paths it occupies.
  The files are copied to `.kiteconfig/recovery` first and recorded, so adoption
  is recoverable without a separate flag.
- `cleanPlist`, because the plist is maintained when there is a fact to write.
- `onConflict`, because the root block is the source of truth for the keys
  KiteConfig owns, and it leaves every other key in the file alone.

### Platform differences live in platform blocks

A topic used to scatter itself across corners. Everything about one platform is
now in that platform's block, and the shared value sits at the root:

```kotlin
kiteConfig {
    appName = "Jetzy"
    appId   = "com.example.jetzy"
    android { appId { suffix = ".android" } }
    ios     { appName = "Jetzy Lite" }
}
```

Nothing is copied when a block opens, so a shared value written after a platform
block still loses to it. Declaration order never decides anything.

To stop one value reaching one platform, turn its delivery off there:
`ios { appName { enabled = false } }`. The value stays readable; only the write
stops. Topic-level `skip` and `only` are gone. Root `skip` and `only` remain, and
`only()` with no arguments is now an error rather than meaning "everywhere".

### Renames

- `id` is `appId`, and so is `kiteConfig.id` in the read-back view.
- `formula` is `scheme`, `reupload` is `rebuild`, `pin` is `buildNumber`,
  `shipped` is `publishedBuildNumber`, and they live in the platform's own
  `version { }` block.
- The iOS marketing version is just that platform's `version`.
- `locales { pin(...) }` is `locales { tags = listOf(...) }`, and the Android
  resource filter is `android { locales { filterResources } }`.
- `logo { android { safeZone } }` is `foregroundScale`, shared and overridable
  per platform, and it reaches every icon renderer rather than Android alone.
- The logo background is one value: `color("#...")` or `image(file(...))`.
- `jvmTarget` is `jvm { target }`, beside `jvm { toolchain }`.
- iOS plist facts are `ios { infoPlist { } }`; target selection is
  `ios { xcodeTargets(...) }`; `renameSharedModule` moved up beside them.
- `ios { deploymentTarget }` is gone. KiteConfig reads
  `IPHONEOS_DEPLOYMENT_TARGET` from your Xcode project instead of asking you to
  restate it, and the check that needed it still runs.

### Build numbers are text

`VersionCodeScheme.compute` returns a `String`. The stores disagree about what a
build number looks like: Android reads it as the one whole number Google Play
wants, and Apple compares it by numeric component, so a dotted build number
finally works there. A scheme that returns an integer needs `.toString()`.

`VersionSchemes.DEFAULT` produces exactly the digits it always did, so an app
already on a store keeps its numbering. Publication baselines live in the
platform that published them, because no two stores share a history.

### The launch screen is an explicit choice

`splash { }` used to turn it on for Android and desktop. A launch screen is a
visible change to somebody's app, so artwork, colors, a dark variant and an
empty block all leave it off. `splash { enabled = true }` turns it on.

A root `false` is an inheritable default rather than a ban: a platform can still
ask for one the root left off. Root exclusion is the one thing a platform cannot
argue with.

### The public API is only what you can write

The plugin compiles in Kotlin's explicit API mode now, so every public
declaration states its visibility. The generator and diagnostic task types, and
the Android adapter's input holder, are internal: nothing in a build script
could usefully name them, and keeping them public meant owing compatibility for
machinery. The published API listing dropped by roughly half and now holds the
extensions, the scopes, the enums, the read-back view, and the version-scheme
types.

If you referenced one of those task types directly, address the task by name
instead: `tasks.named("kiteInternalBuildConfig")`.

### Generated fields can all be lazy

`stringField` was the only helper that took a `Provider`. `intField`,
`longField`, `booleanField` and `doubleField` now take one too, with the same
rule: give it a fallback, because an absent provider fails the build naming the
field instead of emptying the whole set.

### iOS finally offers the languages you list

`locales { tags = listOf("en", "fr") }` used to reach iOS as `knownRegions` in
the Xcode project. That list never leaves the project file, and a Compose app
has no `.lproj` directories for the system to find, so iOS offered nothing.

The tags now go into `Info.plist` as `CFBundleLocalizations`, which is what iOS
actually reads. `knownRegions` is still written, because Xcode uses it for
projects that do have localized variant groups.

### Your manifest needs no KiteConfig lines

Android used to need two hand-written lines before the app name or the launch
screen could reach the built app:

```xml
<application android:label="${appName}" android:theme="${kiteSplashTheme}">
```

Both are gone. KiteConfig writes its own small manifest and lets AGP merge it
over yours, so a fresh Android project needs no edit at all. Keeping the old
lines is harmless; they still resolve. `kiteDoctor` now points out a manifest
value of your own that the merge replaces, instead of asking you to add a line.

### Fixed

- **An excluded platform's own values are never read.** Every platform gate
  resolved both sides before deciding, so `skip(desktop)` still queried the
  desktop block. A provider that threw took down a build that had already
  excluded the platform it belonged to.
- **The Android splash resources reach an AGP 9 build.** They were added through
  the old source-set API, which AGP 9 refuses for generated output, so any
  project with the splash on failed to configure.
- **A quoted brace or semicolon in the Xcode project is a value, not syntax.**
  A build setting whose whole value was one reserved character closed a
  dictionary that was never opened, so an app named `}` wrote a file the next
  run refused to parse.
- **The iOS splash installs through the ownership machinery.** A hand-made
  `KiteSplashImage.png` used to be replaced with no recovery copy even with
  backups on, a dark image removed from the configuration stayed on disk, and
  the assets were installed after the plist was already committed, so art that
  would not decode left the plist naming a file that was never written.
- **Each logo installer asks about its own platform.** Excluding one platform
  used to leave both installers running, because they asked whether the topic was
  on anywhere.
- **The bytecode level reaches both compilers.** It only ever reached Kotlin, so
  a module holding Java sources compiled them at the toolchain's own level and
  failed on inconsistent JVM targets, naming neither half.
- **`kiteCheck` refuses what an ordinary build refuses.** It returned before the
  model validation, so a configuration could pass CI and fail on every
  developer's machine.
- **Each identifier is checked against the store that has the rule.** An
  iOS-only identifier used to have to satisfy Android's, which rejects a hyphen
  Apple accepts.
- **A dark-only splash color is referenced.** It was written into the night
  resources and nothing pointed at it, so the dark plate never appeared.
- **`ignoreVersionGuards` reaches every adapter.** The KMP-native Android branch
  ignored it while the console reported that the typed integrations stayed
  active.
- **Nested blocks stay in their own scope.** `android { skip(ios) }` called the
  root's skip and excluded iOS everywhere; it no longer compiles.
- **Generated features activate from content.** Configuring the extension object
  directly, which is what a convention plugin does, generated nothing and said
  nothing.
- **The compatibility check is serializable.** It passed all nine fixtures and
  then failed storing its configuration cache entry, so the command CONTRIBUTING
  documents could not be run as documented.

## 1.0.0

The plugin is now KiteConfig. The previous name, KiteSSOT, published its last
release as 4.2.0 and stays on the Gradle Plugin Portal under the old coordinate.
The version resets here because the DSL surface has reached a stable form that
is not planned to change.

### Renames

- Plugin id `io.github.yuroyami.kitessot` is now `io.github.yuroyami.kiteconfig`.
- The `kiteSsot { }` block is now `kiteConfig { }`.
- Gradle properties `-Pkitessot.dryRun`, `.backups`, and `.color` are now
  `-Pkiteconfig.*`, and the release inputs are `-PkiteConfig.version` and
  `-PkiteConfig.releaseTag`.
- Diagnostic codes keep their numbers behind a new prefix, so `KMPS021` is now
  `KTCNFG021`. The AGP compatibility codes move the same way, so
  `KITESSOT-COMPAT-001` is now `KITECONFIG-COMPAT-001`.
- The generated class is now `kiteconfig.generated.KiteBuildConfig`, which no
  longer collides with the `BuildConfig` that AGP generates. Its generated
  constants are now `KITE_CONFIG_*`.

### Reading values back

`kiteConfig` reads everything the plugin resolved, from any build file:

```kotlin
import io.github.yuroyami.kiteconfig.kiteConfig

versionCode = kiteConfig.versionCode.get()
```

Eighteen values are exposed, covering version, identity, locales, the shared
module path, and the Android SDK levels. Every one is a lazy `Provider`. None
supplies a default: reading a value the root build file never declared stops the
build instead of substituting one.

The deprecated `kiteSsot` cross-project accessor is removed. It handed back the
mutable model, and writes through it already failed against the frozen model.

## 4.2.0

Identical to 4.1.1 in code. The 4.1.1 pipeline uploaded the plugin to the
Gradle Plugin Portal, then a rerun tripped on the duplicate upload and the
GitHub release and GitHub Packages steps never ran. Portal versions cannot be
replaced, so 4.2.0 republishes the same code through the full pipeline.

## 4.1.1

The pbxproj reader now accepts non-hex object ids. Xcode generates 24 hex
digits but only requires unique 24-character tokens, and external generators
and hand edits use the full alphanumeric alphabet. Such projects previously
failed the whole parse (KMPS021 reported zero PBXProject objects) and could
never run `kiteRewriteXcode`.

## 4.1.0

Added `rewrite { auto = true }` on the logo and Xcode rewrites, behind
`@DiscouragedKiteApi`: the armed rewrite rides ordinary builds (Android
`preBuild`, iOS framework link/embed) instead of waiting for an explicit
`kiteRewrite*` run. `kiteDoctor` warns while it is on (`KMPS094`).

## 4.0.0

### The splash topic

Added `ignoreVersionGuards`: a root fact that treats AGP, KGP, and Compose
versions outside the tested range as supported. Typed integrations stay active,
the hard compatibility failures step aside, and doctor findings soften from
error to warning with one loud console warning naming the off-matrix versions.
The switch is marked `@DiscouragedKiteApi`, a `@RequiresOptIn` marker: a build
script must declare `@file:OptIn(io.github.yuroyami.kitessot.DiscouragedKiteApi::class)`
before it compiles.

`splash { }` delivers a launch screen from one block: Android themed splash
generated into `build/` (native Android 12 attributes, `values-v31` only, one
manifest placeholder line, doctor-checked), a desktop JVM `-splash:` image wired
into Compose packaging, and an armed iOS delivery (`UILaunchScreen` plus asset
catalog entries) riding `kiteRewriteXcode`. Art defaults to `logo { }`, a
`dark { }` variant covers dark mode, and `skip()` / `only()` work as everywhere.
Diagnostics: KMPS090 to KMPS093.

### The topic reshape

One law now covers the whole DSL: facts always flow (`skip()` / `only()` are the
only flow control), `rewrite { }` is the only word that acts on source files,
and every topic lives in exactly one block.

Renames and moves, hard break with no deprecation bridge:

- `appId` is `id`; `scheme { }` is `formula { }` inside `version("x") { }`.
- `rebuild` is `reupload`; version pins are `pin`; published baselines are
  `shipped`; all three live in `version { android/ios/desktop { } }` corners.
- Platform id suffixes live in `id("base") { android/ios/desktop { suffix } }`.
- `filterResourcesToLocales` is `locales { filterAndroidRes }`.
- `androidSafeZone` and `roundMacOsIcon` are `logo { android { safeZone } }` and
  `logo { desktop { roundMac } }`.
- `takeOverLegacyIcons` is `logo { rewrite { replaceOld } }`.
- `ios { sync { } }` is `ios { rewrite { } }`; `sanitizePlist` is `cleanPlist`.
- `nativeOptIns { }` is `optIns { }`.
- `propagate { }`, every `enabled` flag, and the whole deprecated 2.x layer are
  removed.
- Desktop identity flows automatically when a Compose Desktop app module
  exists.
- Tasks: `kiteCheck`, `kiteDoctor`, `kiteVerify`, `kitePlan`,
  `kiteRewriteLogo`, `kiteRewriteXcode`; generators are `kiteInternal*`.


## [3.1.0]

### Added
- **A Compose Desktop app no longer keeps its own separate identity.** A KMP
  repo already had Android and iOS covered, but its desktop package (macOS
  `.dmg`/`.pkg`, Windows `.msi`/`.exe`, Linux `.deb`/`.rpm`/AppImage) held its
  name, version, and bundle ID in the Compose `nativeDistributions` block,
  invisible to the SSOT. The new `desktop { }` block extends the same root
  `appName`, `version`, and `appId` there, and folds its build number into
  the same `scheme` the other two platforms already share. Propagation is
  automatic and continuous, like `buildConfig { }`, not a manual
  authorization gate like `logo { }`. It also gets the same offline
  `publishedBuildNumber` release guard `ios { }` already had.
- **Installer icons no longer need their own hand-maintained files.** Without
  this, a desktop app shipped Compose's placeholder icon, or someone
  maintained a `.icns`, `.ico`, and `.png` by hand, separate from the
  `logo { }` art already driving the Android and Apple icons.
  `generateKiteSsotDesktopIcons` now renders all three from that same art
  straight into `build/`, and desktop packaging picks them up with no
  `dependsOn` to write.
- **A Windows MSI can now upgrade an install instead of sitting beside it.**
  jpackage derives the MSI upgrade code from the app name unless
  `windows.upgradeUuid` is set, so renaming the app silently breaks in-place
  upgrades for everyone already installed. `desktop { deriveUpgradeUuid }`
  derives a stable UUIDv5 from `appId` instead, so the identity, not the
  name, decides the code. Turning this on for an app already shipped changes
  its upgrade code once, on that release, so existing installs will not
  upgrade in place; enable it before your first release if you can.
  KiteSSOT also now rejects a `version` over the
  Windows MSI/EXE limits (255, 255, 65535) before jpackage does, and
  validates the resolved macOS, Windows, and Linux identifiers up front.

## [3.0.2]

### Fixed
- **The diagnostic tasks no longer crash a consumer that declares its Android
  values only in `kiteSsot { }`.** `kiteSsotVerify`, `kiteSsotDoctor`,
  `kiteSsotCheck`, and `kiteSsotPlan` used to skip the Android wiring so a
  broken model could still be reported. But AGP validates its DSL on every
  invocation, so a module with no `compileSdk` of its own failed configuration
  with AGP's "does not specify `compileSdk`" before the diagnostic could say a
  word: the guard caused the exact failure it existed to survive. The wiring
  now always runs. On a diagnostic invocation each value group is applied
  best-effort: a throwing provider is skipped and logged at info, because the
  diagnostic re-resolves the same providers and reports the failure as a
  finding, while every group that does resolve keeps AGP's validation green.
  An SSOT-only consumer can now run every task, not just builds.

### Added
- **The release pipeline can actually publish again.** Dokka 2.0.0 renders a
  `<code>` span inside a KDoc markdown table by calling `toString()` on its page
  model node, so the emitted CSS class carried a JVM identity hash that changed
  on every run. The javadoc jar, and the `.module` metadata recording its
  checksum, therefore differed between two builds of the same commit, and the
  publish job compares its independently rebuilt signed candidate against the
  staged unsigned one. Every release since the KDoc gained tables failed that
  comparison before reaching the Portal. The generated HTML is now normalized
  before it is packaged, so the jar is byte-identical across builds.

- **A drift warning when a module declares a value the SSOT replaces.** The
  wiring always won silently: `compileSdk = 33` in a module while the SSOT
  says `37` builds with 37 and the module file keeps lying. Each configuring
  Android project now logs one warning naming every replaced declaration
  (`applicationId`, `versionName`, `versionCode`, `compileSdk`, `minSdk`,
  `targetSdk`) so the dead lines get deleted instead of trusted. Identical
  wording on the AGP 9 adapter, the AGP 8 adapter, and the KMP-native library
  adapter; equal values stay silent.

## [3.0.1]

An external audit reviewed the 3.0.0 source. These are the
safety-critical findings from it, with the reported behaviour reproduced as a
failing test first in every case.

### Fixed
- **`-Pkitessot.dryRun` and `-Pkitessot.backups` no longer accept a typo as
  `false`.** Both went through `String.toBoolean()`, which answers `true` only
  for `"true"`, so `-Pkitessot.dryRun=treu` turned a requested preview into a
  real source rewrite, and `-Pkitessot.backups=treu` silently switched backups
  off. Both now accept exactly `true` or `false` and fail the build otherwise.
  Validation happens when the flag is supplied rather than when it is read:
  only some tasks read `backups`, so a lazy parse accepted the typo on one
  invocation and dropped protection on the next. `-Pkitessot.color` uses the
  same parser.
- **The Android logo dry-run previews its deletions.** It listed the files it
  would write, then returned before the legacy and colliding-icon takeover set
  was assembled, so the destructive half of the operation being approved was
  invisible. Preview and transaction now read one shared list.
- **Android logo installation fails closed when no application module is
  found.** The output directory fell back to the root project, so a discovery
  or configuration mistake wrote launcher resources into the repository root,
  where nothing packages them. `kiteSsotSyncAndroidLogo` and
  `kiteSsotCleanupLegacyAppLogoArtifacts` now refuse to run unless the sink is
  a real Android application module or a directory the build named outright.

### Added
- **`modules { shared }` is now truly auto-detected.** 3.0.0 documented the
  detection but never implemented it: the wiring ran per-project, before the
  build could know how many projects apply Kotlin Multiplatform. Resolution now
  happens once every project is evaluated, when that census is complete. One
  KMP project makes it the shared module; zero or several with a shared-scoped
  feature enabled fail with the candidate list and the one line that ends the
  ambiguity. Locale auto-detection rides on it, so the three-line setup from
  the 3.0.0 notes now really does discover locales on its own. An explicit
  `modules { shared }` still beats detection.

### Changed
- **The API reference is scannable.** Every public DSL block, task, and type now
  carries a table of what it actually does: which module types receive each
  Android SDK setting, which of the two Apple version fields must change on a
  re-upload, which task each authorization block unlocks, what happens on a
  plist conflict, and the safety rails shared by every source-writing task.
  Cross-links (`@see`) and documented failure conditions (`@throws`) were added
  alongside them. 28 tables across 22 reference pages, all verified in the
  generated Dokka HTML.
- The logo block no longer claims it renders "every Apple AppIcon slot". It
  writes one `AppIcon-1024.png` plus a single-image universal `Contents.json`,
  which is what Xcode 14 and newer expand from. The old wording described a
  per-slot set the task has never produced.

## [3.0.0]

The DSL is reshaped. The engine, the safety charter, and every task name are
unchanged: ordinary builds still never touch your source, and the mutation
tasks are still explicit-only, fail-closed, backed up, and dry-runnable.

### The shape

Shared facts stay at the root. Anything Android-only or Apple-only moved into
`android { }` or `ios { }`. Feature blocks switch themselves on by being
configured, so the second flag is gone. The root went from 40 properties to 7.

```kotlin
kiteSsot {
    appName = "Jetzy"
    version = "1.4.0"
    appId   = "com.example.jetzy"
}
```

That is a complete setup for identity propagation, and the Android application
project is detected. Shared-scoped features (`buildConfig`, `nativeOptIns`,
`web`, and locale auto-detection) additionally need `modules { shared }`, which
is not detected: the shared project has to be known while KMP source sets are
still being wired, which is earlier than the point where "exactly one KMP
project" can be established.

### Added
- `scheme { v -> ... }` at the root: one build-number formula for **both**
  platforms. It reads `v.major`, `v.minor`, `v.patch`, `v.rebuild` and returns
  an `Int`. Android uses it for `versionCode`, Apple for
  `CURRENT_PROJECT_VERSION`.
- `android { rebuild = 1 }` and `ios { rebuild = 3 }`: the re-upload dial.
  Play Console keeps every uploaded `versionCode` forever, even when you
  discard the release draft, and TestFlight refuses a reused build number.
  Bump `rebuild` instead of faking a patch release.
- `ios { publishedBuildNumber }`: an offline TestFlight monotonicity guard,
  matching the existing `android { publishedVersionCode }`.
- `modules { }`, `propagate { }`, `logo { }`, `nativeOptIns { }`, and
  `ios { sync { } }` blocks.
- `ios { sync { renameSharedModule(from, to) } }` replaces a flag plus two
  properties with one call.
- Colour in the reports. `kiteSsotVerify`, `kiteSsotDoctor`, `kiteSsotCheck`, and
  `kiteSsotPlan` colour their output by severity, so failures stand out instead
  of sitting in a wall of identical grey lines. Colour is off unless a real
  terminal is attached, and `NO_COLOR`, `TERM=dumb`, and Gradle's `--console=plain`
  each disable it. Force either way with `-Pkitessot.color=true|false`.

### Changed
- **The derived `versionCode` formula.** It is now
  `1 | major(3) | minor(3) | patch(2) | rebuild(1)`, so every version owns ten
  codes. `1.4.0` still resolves to `1001004000`, but `1.4.1` moves from
  `1001004001` to `1001004010`. Every new code is **larger** than the code the
  old formula produced for the same version, so Play monotonicity survives the
  change. `patch` is now capped at 99 and `rebuild` at 9; going over fails the
  build with a message that prints the pre-3.0 formula as a one-line
  `scheme { }`.
- **iOS build numbers are written by default.** 2.x only wrote
  `CURRENT_PROJECT_VERSION` when `iosBuildNumber` was set. It now follows the
  scheme like Android does. The write still only happens inside an explicitly
  invoked sync task.
- The Apple build-number validator no longer caps the first component at four
  digits. That limit was KiteSSOT being cautious, not App Store enforcement,
  and it blocked the shared scheme.
- The AGP 8 adapter now receives an already-resolved snapshot instead of the
  extension, so both AGP lines share exactly one resolution path.
- `kiteSsotDoctor` reports the `versionCode` the build will really use,
  including a custom `scheme { }`, instead of recomputing it.
- Report layout. Key/value rows now share one computed column per section, rather
  than four hand-counted widths that never lined up. Paths inside the project
  print relative to it, so a finding no longer runs off the right of the terminal.
  A finding's `Fix:` moved onto its own indented line.
- Runtime messages now name 3.0 properties. Dozens still said things like
  `appLogoPngForeground` or `Configure iosAppiconsetPath`, the latter naming a
  property 3.0 removed outright, which sent readers looking for something that
  no longer exists. A test now scans every message for retired names, so a
  rename cannot leave stale advice behind again.

### Fixed
- `buildConfig { stringField(name, provider) }` given a provider with no value
  (a bare `providers.gradleProperty("x")` with no `-Px` passed) now fails
  naming the field, and says to add `orElse(...)` or pass a plain String.
  Gradle voids an entire `ListProperty` when one added provider is absent, so
  this used to surface as `customFields doesn't have a configured value` on
  `generateKiteSsotBuildConfig`, pointing nowhere near the field that caused it.

### Deprecated
Every pre-3.0 **root** property still works and still feeds the same model, now
with a deprecation warning naming its replacement. They are removed in 4.0.
Highlights: `versionName` to `version`, `bundleIdBase` to `appId`,
`javaVersion` to `jvmTarget`, `backupBeforeRewrite` to `backups`,
`propagateLogo` to configuring `logo { }`, `syncIos` to configuring
`ios { sync { } }`.

### Removed
- The pre-2.0 properties, which carried a deprecation warning for a full major:
  `sharedModule`, `oldSharedModuleName`, `androidAppModule`, `iosProjectPath`,
  `iosPodfilePath`, `iosInfoPlistPath`, `iosAppDir`, `iosAppiconsetPath`.
- Properties **inside** the nested blocks moved without a bridge, because you
  are already editing that block when you meet them:
  `ios { targetNames }` to `ios { sync { targets(...) } }`,
  `ios { plistConflictPolicy }` to `ios { sync { onConflict } }`,
  `ios { usesNonExemptEncryption }` and `ios { proMotion120Hz }` into
  `sync { }`, `android { ndkVersion }` to `android { ndk }`, and the four
  `web { }` worker properties into `web { ioWorker { } }`.

## [2.0.3]

### Changed
- Widened the supported Android Gradle plugin range from `8.5.2..9.2.x` to
  `8.5.2..9.3.x`, so the latest stable AGP release is accepted. The plugin now
  compiles against AGP 9.3.1, and the real consumer fixtures exercise AGP 9.3.1
  for the classic and KMP-native adapters (the AGP 8.5.2 floor fixtures are
  unchanged).

## [2.0.2]

### Fixed
- Resilient-diagnostic detection no longer looks up requested tasks in the
  `TaskContainer` nor walks their dependencies. Those lookups ran from
  `plugins.withId` callbacks, while a module's `plugins { }` block was still
  executing, and AGP 9.2's KMP-native library plugin registers its compilation
  tasks at apply time, so the lookup realized the requested compile task and
  observed the module's compile classpaths before its build script body had run.
  Real-world KMP modules then failed configuration with "Cannot mutate the
  dependencies of configuration ... after the configuration's child
  configuration ... was resolved" (and `jvmToolchain { }` writes with "The value
  for property 'languageVersion' is final"), with the failure appearing only
  when the affected module's own Android/JVM tasks were requested directly.
  Task-based detection (the aggregate-alias dependency walk) is now restricted
  to unqualified requests resolved against the root project's task container,
  guarded by the non-realizing `names` view; subproject-qualified invocations
  use plain name matching only.

## [2.0.1]

### Changed
- Widened the supported Android Gradle plugin range from `8.5.2..9.1.x` to
  `8.5.2..9.2.x`. The plugin now compiles against AGP 9.2.1, and the real
  consumer fixtures exercise AGP 9.2.1 for the classic and KMP-native adapters
  (the AGP 8.5.2 floor fixtures are unchanged).
- Compile against Kotlin Gradle plugin 2.4.10 (supported KGP range stays
  `2.4.x`).

## [2.0.0]

### Renamed
- **kmp-ssot is now KiteSSOT**, joining the Kite family of Kotlin Multiplatform
  libraries. Nothing about the charter changed: one root-applied single source
  of truth for app identity, propagated to Android and iOS.
  Migration from 1.x:
  - Plugin id: `io.github.yuroyami.kmpssot` → `io.github.yuroyami.kitessot`
  - DSL block: `kmpSsot { }` → `kiteSsot { }`
  - Task prefix and group: `kmpSsot*` / `kmp-ssot` → `kiteSsot*` / `kitessot`
  - Version properties: `kmpSsot.version` / `kmpSsot.releaseTag` →
    `kiteSsot.version` / `kiteSsot.releaseTag`
  - Maven artifact: `io.github.yuroyami:kmp-ssot` → `io.github.yuroyami:kitessot`
  - Repository: `github.com/yuroyami/kmp-ssot` → `github.com/yuroyami/KiteSSOT`
  - Backup suffix written next to rewritten iOS/Android sources:
    `.kmpssot.bak` → `.kitessot.bak`
  The 1.x line stays published and resolvable under the old id; it will receive
  no further releases.

### Breaking changes
- **Source mutation is explicit-only.** Ordinary Android/KMP/iOS build and link
  tasks no longer depend on launcher-icon, Xcode, plist, Podfile, or Swift
  migration tasks. `syncIos`, `sanitizeIosProject`, `propagateLogo`,
  `propagateSharedModule`, `propagateInteropOptIns`, and Android locale filtering
  now default off. The individual migration tasks are consistently prefixed:
  `kiteSsotSanitizeIosProject`, `kiteSsotSyncIosConfig`, `kiteSsotSyncIosLogo`,
  `kiteSsotSyncAndroidLogo`, and `kiteSsotCleanupLegacyAppLogoArtifacts`.
  The former broad `kiteSsotSync*` aggregate tasks are removed so each reviewed
  text or asset transaction is invoked within its own ownership/rollback domain.
- **Ambiguity now fails closed.** Android applications use exact
  `androidApplicationProjects`; KMP generators/compiler policy use
  `sharedProjectPath`, `interopProjectPaths`, and `web.projectPaths`; browser
  generation also requires exact `web.browserTargetNames`; iOS rewrites use
  `ios.targetNames` or auto-select only a sole application target. pbxproj
  rewriting no longer falls back to every build configuration.
- **Release numbers are platform-correct and independent.** Derived Android
  codes now require exactly `x.y.z` with `0..999` segments and no leading zeroes,
  preserving fixed-width monotonic ordering. Explicit codes are range-checked.
  Apple now uses independent `iosMarketingVersion` and `iosBuildNumber` instead
  of reusing Android's version code.
- **Shared-module reference migration is never inferred.** Set both
  `iosPreviousSharedModuleName` and `iosSharedModuleName`; the plugin no longer
  guesses the old CocoaPod from a Podfile. The previous
  `oldSharedModuleName`/`sharedModule` pair remains a compatibility fallback.
- **Locales have one canonical model.** Inputs are canonicalized and
  de-duplicated as BCP-47 before platform rendering. Android resource filtering
  is a separate `filterAndroidResources=false` opt-in and no longer prunes
  library resources.
- **BuildConfig cache storage defaults off.** Set
  `buildConfig.allowBuildCache=true` only for public client configuration and
  trusted caches.
- **Cross-project mutable access is deprecated.** Configure the root `kiteSsot {}`
  model during root evaluation; the compatibility `Project.kiteSsot` accessor is
  frozen afterward and remains unavailable to Isolated Projects.

### Added
- **Typed scope and path APIs:** `sharedProjectPath`,
  `iosSharedModuleName`, `iosPreviousSharedModuleName`,
  `androidApplicationProjects`, `interopProjectPaths`, `web.projectPaths`,
  `web.browserTargetNames`, `ios.targetNames`, `ios.deploymentTarget`,
  `composeResourcesDirectory`, `androidAppDirectory`, and typed Apple
  file/directory properties. The deployment target is a compatibility assertion,
  not an Xcode-setting writer.
- **Release guardrails:** `android.publishedVersionCode` verifies the next
  resolved Android code is greater than an explicit offline store baseline;
  runtime compatibility guards enforce Gradle 8.5+, KGP 2.4.x, and AGP
  8.5.2 through 9.1.x when their typed integrations are requested. Untested AGP/KGP
  prereleases are rejected rather than treated as their eventual stable release.
- **Signed, attestable publication staging:** release CI creates and verifies the
  complete PGP-signed Maven publication (implementation, marker, POMs, Gradle
  metadata, and signatures) before remote publishing. Checksums and GitHub
  provenance cover that staged repository plus both CycloneDX SBOM formats.
- **Strict diagnostics:** `kiteSsotCheck` shares the resilient doctor engine,
  writes deterministic JSON or SARIF, and fails after report creation on errors
  (or warnings when configured). Findings have stable `KMPSnnn` IDs, retain
  duplicate/invalid Android and iOS selectors, and report unsupported active
  AGP/KGP versions when an enabled integration requires them.
- **Read-only mutation planning:** `kiteSsotPlan` reports enabled operations,
  selectors, source paths, policies, and available change summaries without
  executing an installer.
- **Output provenance:** generated source, Android icons, and Apple AppIcon files
  use checksum ownership manifests and locks. Unknown or modified content is
  never deleted or overwritten.
- **Reversible logo takeover:** legacy/colliding Android icons and unowned
  first-contact installer targets are fully backed up with SHA-256 provenance
  before removal and restored if the batch fails.
- Android 13 adaptive-icon wrappers include a monochrome layer when
  `compileSdk >= 33`.
- **Release engineering hardening:** CI covers Gradle 8.5 and the current wrapper
  on JDK 17/21 across Linux, macOS, and Windows with configuration-cache reuse
  and a no-source-mutation assertion. Publishing derives the artifact version
  from an exact matching tag, validates changelog metadata, runs the real AGP
  matrix, and uploads an immutable unsigned candidate from an unprivileged job.
  The protected job restages and signs it, verifies byte-identical Maven
  payloads plus one detached signature per payload, then publishes and attests
  the complete repository. CycloneDX SBOMs describe the published runtime
  surface instead of the build/test toolchain. Checked-in dependency locks,
  SHA-256 dependency verification metadata, API validation, wrapper checksum
  verification, complete POM metadata, and snapshot-safe local versions are on.
  Configuration-cache reuse is verified before secret-bearing signing and
  publication steps, which run explicitly uncached in single-use daemons.

### Fixed
- **Generated browser worker hardening.** The protocol uses `{id, payload}` and
  `{id, ok, result|error}` envelopes; results/errors normalize safely; browser
  APIs are checked; object URLs are revoked; creation/posting errors surface;
  and success, failure, timeout, or coroutine cancellation terminates the
  single-shot worker. Node.js and wasm targets are rejected rather than receiving
  browser-only source.
- **BuildConfig source injection is closed.** The public typed field methods and
  legacy transport are parsed through a restricted literal grammar; invalid or
  duplicate identifiers, identity collisions, arbitrary Kotlin fragments, and
  non-finite numbers fail before generation. Field count/string/transport sizes
  are bounded, integer extrema receive compilable canonical literals, and
  identity inputs disappear when `includeIdentity=false`.
- **Apple rewrites are transactional and target-scoped.** Malformed/ambiguous
  pbxproj graphs, missing expected settings, unsafe paths, symlinks, concurrent
  changes, duplicate plist keys, unsafe XML, and non-lossless plist baselines
  abort without partial writes. The plist budget is measured as 4 MiB of UTF-8,
  and Swift import migration masks extended multiline regex literals as well as
  comments/strings. Multi-file commit failures trigger rollback.
- **Concurrent edits fail closed.** Text and owned-output commits verify the
  exact bytes and ownership snapshots used to create their plans immediately
  before mutation; rollback touches only paths the current transaction changed.
- **pbxproj parsing validates the project graph.** The root dictionary,
  `objects`, `rootObject`, `PBXProject`, target configuration lists, and
  `knownRegions` must be structurally unique and syntactically complete. Garbage
  tokens and malformed duplicate entries are rejected instead of filtered.
- **Logo installers no longer pretend source-tree outputs are cache artifacts.**
  They are non-cacheable installers that validate current ownership, paths, PNG
  bounds, collisions, backup state, and orphan state on every invocation.
- **Installer namespaces and diagnostics are ownership-aware.** Apple AppIcon
  manifests/backups are keyed by the catalog's project-relative identity, so
  same-named catalogs cannot collide; Android and Apple checks verify the exact
  expected manifest, file set, and checksums for every selected application.
- **Classic AGP compatibility is tested against published consumers.** A
  floor-compiled package-private adapter preserves AGP 8 binary compatibility,
  while the AGP 9 implementation uses current typed APIs. Application selectors
  gate only app-scoped values; compatible SDK/JVM policy still reaches other
  applications and libraries. AGP 8 locale replacement preserves unrelated
  density, ABI, and other legacy resource configurations, including the
  locale-shaped `car` UI-mode token; the `car` locale is emitted as `b+car`.
- **Root-project and classloader coverage.** Root modules participate in project
  discovery; missing AGP/KGP visibility now fails requested features with the
  exact root `plugins { ... apply false }` remedy instead of warning and
  continuing.
- **Validation is comprehensive:** application/bundle IDs, Apple versions,
  project/relative paths, SDK relationships, NDK syntax, Java levels, opt-in
  markers, bounded locale tags/lists, selector duplicates, and logo configuration
  fail with actionable messages.
- **Locale discovery is qualifier-safe.** Only exact locale-only Compose resource
  directories are auto-detected; direct BCP-47 and mixed/non-locale qualifier
  names can no longer be misread as a script or variant.
- **Integration contracts are explicit in the public docs.** Native opt-in
  selectors are distinguished from the root-global Kotlin/JVM alignment applied
  by `javaVersion`; branding docs now state the Android manifest and Xcode
  app-icon catalog selections required to consume installed assets; and plist
  task KDoc describes its conditional, independently gated entries.
- **Branding consumption is now release-checkable.** Diagnostics verify that the
  selected Android manifest consumes `ic_launcher`/`ic_launcher_round`; the iOS
  source transaction aligns an existing `ASSETCATALOG_COMPILER_APPICON_NAME`
  assignment with `iosAppIconDirectory` and fails closed instead of guessing when
  that setting is absent.

## [1.7.0]

The entries below describe the behavior shipped by that historical release.
The Unreleased section above intentionally supersedes several of these contracts.

### Fixed
- **pbxproj rewrites are now target-scoped**: identity keys (`PRODUCT_NAME`,
  `PRODUCT_BUNDLE_IDENTIFIER`, `MARKETING_VERSION`, `CURRENT_PROJECT_VERSION`,
  `INFOPLIST_KEY_*`) are rewritten only inside the **application target's** build
  configurations, so unit-test targets and app extensions keep their own names and
  distinct bundle ids. Previously every target was overwritten with the app's
  values, breaking test-bundle linkage and producing App-Store-rejectable
  extension bundle ids. Falls back to a global rewrite (with a warning) when no
  application target is found.
- **`GenerateIoWorkerTask` is now cacheable**: the plugin previously failed its
  own `validatePlugins` (the task carried no cacheability annotation).
- **Java-17 bytecode**: the plugin is compiled on JDK 21 but emits Java-17
  bytecode, so a consumer whose Gradle daemon runs on JDK 17 can load it (it was
  shipping Java-21 bytecode against a documented "JDK 17+").
- **`versionCodeOverride` without `versionName`** now writes the Android
  `versionCode` and iOS `CURRENT_PROJECT_VERSION`. It was a silent no-op on both
  platforms.
- **Shared-module auto-detect refuses to guess** when a Podfile has more than one
  local dev-pod, instead of renaming the first (possibly wrong) pod and rewriting
  its Swift imports. Set `oldSharedModuleName` to proceed.
- **Android launcher-icon template collisions**: the sync warns about template
  `ic_launcher.webp` (and friends) that collide with the generated `.png` and fail
  the AAPT2 merge; `cleanupLegacyAppLogoArtifacts` now removes them.
- **iOS `Contents.json` is backed up** before the app-icon sync overwrites it, and
  orphaned icon PNGs the new catalog no longer references are flagged.
- **Region-qualified locales map to the Apple form** for `knownRegions`
  (`pt-rBR` → `pt-BR`, `b+sr+Latn` → `sr-Latn`), and non-locale `values-*` dirs
  (`night`, `v26`, `land`) are excluded from auto-detection.
- **Non-CocoaPods iOS projects sync from Gradle**: the iOS sync now hooks plain
  `linkReleaseFrameworkIos*` / `assemble*XCFramework` tasks, not just `linkPod*`.
- Changing `web { ioWorkerPackage }` no longer leaves a stale generated file
  (duplicate `kmpSsotOffload`); the generated Blob worker revokes its object URL;
  `ioWorkerPackage` rejects Kotlin hard-keyword segments; plist inserts no longer
  leave a blank line; `writeAtomically` sweeps stale temp files; root-only
  enforcement throws a `GradleException`; logo validation is gated on
  `propagateLogo`.

### Added
- **Runtime `buildConfig` codegen**: `kmpSsot { buildConfig { enabled = true } }`
  generates a typed constants object into the shared module's `commonMain`,
  readable from every KMP source set with no `expect/actual`. This is a single-plugin
  **buildKonfig replacement** for the common case. The object carries the identity
  SSOT (appName, versionName, versionCode, androidApplicationId, iosBundleId,
  locales) plus your own `stringField` / `intField` / `longField` / `booleanField`
  / `doubleField` declarations (each also accepts a `Provider<String>` for lazy
  non-secret configuration). Generated constants are compiled into consumer
  artifacts and therefore must never contain secrets. The object name is
  configurable via `className` (default `BuildConfig`), the package via
  `packageName`, and identity inclusion via `includeIdentity`. Default off.
  Deliberately flat: no per-flavor or per-target value overlays.
- **`kmpSsotDoctor`**: a read-only end-to-end setup diagnostic (manifest
  placeholder, Info.plist SSOT refs, pbxproj application target, appiconset, icon
  collisions, locale sanity, versionCode derivability, KGP visibility).
- **Aggregate tasks**: `kmpSsotSync`, `kmpSsotSyncIos`, `kmpSsotSyncAndroid`.
- **Kotlin `jvmTarget`** is set alongside `javaVersion`, eliminating the
  "Inconsistent JVM-target compatibility" error.
- `kmpSsotVerify` now also reports the Android SDK levels, `javaVersion`, the
  interop/web toggles, and the logo configuration.

### Changed (behaviour)
- **Classic Android modules are now SSOT-authoritative.** `com.android.application`
  and `com.android.library` wiring moved to AGP's `finalizeDsl`, so a value in
  `kmpSsot { }` overrides a module-local `applicationId` / `versionName` /
  `compileSdk`, matching the KMP-native library path. Leave a field unset in
  `kmpSsot { }` to keep the module's own value. (Previously module-local values
  won for these two plugins.)
- **Application locale propagation uses AGP 9 `androidResources.localeFilters`**
  with a runtime fallback to the deprecated `resourceConfigurations` for AGP 8.

## [1.6.0]

### Added
- **Interop opt-in propagation**: `kmpSsot { propagateInteropOptIns = true }`
  (default on) adds the cinterop / Obj-C opt-in markers
  (`kotlinx.cinterop.ExperimentalForeignApi`,
  `kotlin.experimental.ExperimentalObjCName`,
  `kotlin.experimental.ExperimentalNativeApi`) to **every Kotlin/Native
  compilation**, so call sites no longer each need an `@OptIn`. Scoped to native
  targets, where the markers resolve. Add your own with
  `kmpSsot { extraOptIns.add("…") }`.
- **Web Worker IO generation**: `kmpSsot { web { generateIoWorker = true } }`
  (default off) generates an inline Blob-Worker offload helper
  (`suspend fun kmpSsotOffload(jobJs, payload): String`) into a plugin-owned
  generated `jsMain` source dir (`build/generated/kmpssot/jsMain/kotlin`, wired
  onto the `jsMain` source set, never your hand-authored tree). Closes the "no
  `Dispatchers.IO` on the web target" gap by packaging the runtime-worker pattern.
  Generated code depends only on `kotlinx-coroutines-core`. Configure the package
  with `web { ioWorkerPackage = "…" }` (default `kmpssot.generated`). **JS target
  only** in this release. A wasmJs-only module is logged and skipped. Pairs with
  the `io.github.yuroyami:kitecore` runtime library (`KiteWorker`, `ioDispatcher()`).

### Notes
- The plugin now compiles against the full `kotlin-gradle-plugin` (`compileOnly`)
  in addition to `-api`, for the concrete `KotlinMultiplatformExtension` used by
  both new injectors. No change to what consumers ship.
- Both KGP-touching features are guarded on KGP being visible to kmp-ssot's own
  classloader. If `kotlin("multiplatform")` is declared only inside a subproject,
  KGP lands in a sibling classloader and the features degrade to a warning with
  guidance (declare it `apply false` in the ROOT plugins block) instead of
  crashing the build with `NoClassDefFoundError`.
- Worker generation is wired at `afterEvaluate` (targets don't exist yet when
  the KMP plugin applies), and the generated dir is attached via the task's
  declared output, so compile, sourcesJar, dokka and IDE import all depend on
  generation automatically. Covered by a GradleRunner functional test that
  applies real KGP with a `js()` target end-to-end.

## [1.5.0]

### Added
- **KMP-native Android library support**: the `kmpSsot { android { … } }` SDK
  block now also propagates `compileSdk`/`minSdk` to modules using AGP's
  `com.android.kotlin.multiplatform.library` plugin (the Android target of a
  Kotlin Multiplatform module: `kotlin { androidLibrary { } }`), not just the
  classic `com.android.library`. This is the standard shared-module shape under
  AGP 9, where `com.android.library` + `org.jetbrains.kotlin.multiplatform` is no
  longer allowed. Previously such modules were silently skipped.

### Notes
- The KMP library DSL exposes no `targetSdk` (libraries never had one) nor
  `ndkVersion`, so those are skipped for these modules even when set (logged at
  `info`); `targetSdk`/`ndkVersion` still apply to application and classic
  library modules. Locale propagation is unchanged: the application module owns
  the locale list.
- Wiring goes through the components extension's `finalizeDsl` hook, so a value
  set in `kmpSsot { android { } }` wins over a `compileSdk` declared in the
  module itself.

## [1.4.0]

### Added
- **`kmpSsot { android { … } }` block**: propagate `compileSdk`, `minSdk`,
  `targetSdk`, and `ndkVersion` to every Android module (application + library).
  All optional; gated by the new `propagateAndroidSdk` toggle (default true).
  `targetSdk` is applied to application modules only (libraries have none).
- **`versionCodeOverride`**: set an explicit Android `versionCode` instead of
  deriving it from `versionName`. Required for non-`x.y.z` version strings.
- **`oldSharedModuleName`**: explicitly name the previous shared-module name
  for the rename SSOT, for projects where the Podfile `pod`/path can't be
  auto-detected (pod name ≠ directory name, nested paths).
- **`dryRun` toggle**: when true, every file-rewriting task logs the change it
  *would* make and writes nothing. Preview edits before committing to them.
- **`backupBeforeRewrite` toggle** (default true): user-owned files (pbxproj,
  Info.plist, Podfile, Swift) are copied to `<file>.kmpssot.bak` before the
  first real rewrite, so a mis-detected edit is always recoverable.
- **`kmpSsotVerify` task**: prints the resolved SSOT values and which iOS
  target files exist. Modifies nothing.
- **Tests**: unit tests for versionCode derivation, hex-colour parsing,
  pbxproj rewrites, the plist sanitizer, and the shared-module rewrites, plus a
  GradleRunner functional test. **CI** (GitHub Actions) now builds, tests, and
  runs `validatePlugins` on every push/PR; a tag-triggered workflow publishes.
- **LICENSE** (Apache-2.0) and POM licence metadata. **Version catalog**
  (`gradle/libs.versions.toml`).

### Fixed
- **Build crash on `$`/`\` in identity values**: app name, version, or bundle
  id containing `$` (e.g. `"Cost$ Money"`) no longer throws
  `IllegalArgumentException: Illegal group reference` during the pbxproj
  rewrite. Replacements are now treated as literals.
- **versionCode crash/overflow**: a non-numeric or 4+-segment `versionName`
  (`1.2.3-rc1`, `2.0.0.1`, segment > 999) used to throw a raw
  `NumberFormatException` or silently overflow `Int`. It now fails fast at
  configuration with a clear message, or you set `versionCodeOverride`.
- **Distorted icons from non-square sources**: foreground and background
  layers are now aspect-fit (FG *contained*, BG *cover*) instead of stretched
  to a square. A non-square source is letterboxed/cropped, never squashed.
- **Duplicate plist keys**: the Info.plist sanitizer is now a real XML parser.
  A key whose value is a `<dict>`/`<array>`/CDATA/`<integer>` is correctly seen
  as present (the old regex inserted a second key).
- **Cross-platform colour mismatch**: a semi-transparent
  `appLogoBackgroundColor` (e.g. `#80FF0000`) is now flattened over white on
  **both** Android and iOS, with a warning, so the two platforms match.
- **Silent locale drop**: a missing `knownRegions` block in the pbxproj now
  logs a warning instead of silently discarding the locale list.
- **safeZoneRatio out of range**: values ≤ 0 (blank foreground) or > 2 now
  fail validation at configuration instead of producing a broken icon.
- **Swift import over-match**: `import shared.Submodule` / `import sharedKit`
  are no longer rewritten by the shared-module rename; only exact whole-module
  imports are.

### Changed (behaviour)
- **`javaVersion` no longer defaults to 21.** It is now applied only when you
  set it explicitly, so the plugin stops silently overriding a module's own
  `compileOptions`. Set `kmpSsot { javaVersion = 21 }` to restore the old
  behaviour.
- **Image tasks are now properly cacheable/incremental** (`@InputFile` /
  `@OutputFiles`), so the launcher icons are no longer decoded and re-encoded on
  every build, only when the source PNGs, color, or ratio actually change.
- Removed the stale "iOS launcher name" manual `INFOPLIST_KEY_CFBundleName`
  patch advice from the README. `PRODUCT_NAME` propagation covers it.

### Known limitations
- Cross-project configuration (the root plugin reaching into each Android
  module) is **not** compatible with Gradle's Isolated Projects feature. This is
  inherent to the root-applied, zero-per-module-boilerplate design. Standard
  builds and the configuration cache are unaffected.
- iOS pbxproj keys are still rewritten in **every** target/build-config section.
  Multi-target projects needing divergent values should set the relevant
  `propagate*` toggle to false. An xcconfig-include strategy is on the roadmap.

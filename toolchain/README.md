# KiteConfig for the Kotlin Toolchain

The Kotlin Toolchain is the `./kotlin` command line tool that builds a project from `project.yaml` and `module.yaml` files (it was called Amper before).
This folder holds a KiteConfig plugin for it.
The plugin reads one `plugins: kiteconfig:` block in a `module.yaml` and does three things:

- It generates the `KiteBuildConfig` object for the module.
- It writes the version, the build number, the bundle id and the known regions into an Xcode project.
- It checks that the Android settings of the module agree with the block.

The Gradle plugin and this plugin share the same code for these jobs.
So a version gives the same build number in both.

## What the plugin can and cannot do

The table has one row for each feature of the Gradle plugin.
"Has" means that this plugin does the same job. "Partly" means a smaller job. "Lacks" means that you use the Gradle plugin for it, or do it by hand.

| Feature of the Gradle plugin | This plugin | Notes |
|---|---|---|
| Version and default build number | Has | The same code computes the build number. |
| Exact build number | Has | Set `buildNumber`. |
| Custom build number schemes | Lacks | Only the default layout and an exact `buildNumber`. |
| Generated `KiteBuildConfig` object | Partly | `String` fields only. |
| Xcode project: version, build number, bundle id | Has | `./kotlin do kiteSyncIos` writes them. |
| Locales in the Xcode project | Partly | Writes `knownRegions` only. You add `CFBundleLocalizations` to `Info.plist` yourself. |
| Locale discovery from the resources | Lacks | Write the list in `locales`. |
| Android locale filter | Lacks | |
| Android `applicationId`, `versionCode`, `versionName` | Partly | A Toolchain plugin cannot change module settings. You write the values, and the `kiteAndroid` check compares them with the block. |
| Android SDK levels, NDK version and JVM levels | Lacks | Set them under `settings:` in `module.yaml`. |
| Android manifest overlay for the app name | Lacks | Set the label in your `AndroidManifest.xml`. |
| A version or a locale list for one platform only | Lacks | Only the app id has a setting for each platform. |
| Debug variants (name, id suffix, icons) | Lacks | |
| `Info.plist` changes | Lacks | |
| Shared-module rename in the Xcode project | Lacks | |
| App icons and launch screens | Lacks | |
| Desktop packaging | Lacks | |
| Browser Web Worker helper | Lacks | |
| Kotlin/Native compiler opt-ins | Lacks | Set them under `settings: kotlin:` in `module.yaml`. |
| `autoApply` | Lacks | The Xcode project changes only when you run `./kotlin do kiteSyncIos`. |
| `kiteDoctor` and reports | Lacks | The `kiteIos` and `kiteAndroid` checks report a difference. |

The plugin also cannot be loaded from a repository.
The Toolchain loads plugins only from modules inside the project.
So the plugin module lives in your project, and `install-kiteconfig.sh` copies it there and keeps it up to date.

## Add the plugin to a project

This needs KiteConfig 3.0.0 or newer, and a project on Kotlin Toolchain 0.15.0 or newer.

1. Open a terminal in the folder that holds `project.yaml`.
2. Download the install script of the latest release and its checksum:

   ```bash
   curl -fsSLO https://github.com/yuroyami/KiteConfig/releases/latest/download/install-kiteconfig.sh
   ```

   ```bash
   curl -fsSLO https://github.com/yuroyami/KiteConfig/releases/latest/download/install-kiteconfig.sh.sha256
   ```

3. Check the download. The command prints `install-kiteconfig.sh: OK`:

   ```bash
   shasum -a 256 -c install-kiteconfig.sh.sha256
   ```

4. Read the script. It installs build logic into your project.
5. Run the script:

   ```bash
   bash install-kiteconfig.sh
   ```

   The script installs the plugin module of the latest release in `./kiteconfig`.
   To install one release, run `bash install-kiteconfig.sh 3.3.0`.

6. Add the module to `project.yaml`, under both `modules` and `plugins`.
   The script prints these lines when they are missing:

   ```yaml
   modules:
     - kiteconfig
     - shared

   plugins:
     - ./kiteconfig
   ```

7. Enable the plugin in each module that needs it, as shown in the next section.
8. Commit the `kiteconfig/` folder with your project.

### Update the plugin

Run the install script again.
It replaces `./kiteconfig` with the plugin module of the new release.
Do not edit the files in `./kiteconfig`, because the next update replaces them.

### What the script does

- It downloads the source archive of the release from GitHub.
- It copies the plugin module (`toolchain/kiteconfig/`, without its tests) into `./kiteconfig`.
- It points `kiteconfig/module.yaml` at the released KiteConfig jar on the Gradle Plugin Portal.
- It replaces `./kiteconfig` only when an earlier run of the script made that folder. It knows the folder by the first line of `kiteconfig/module.yaml`.
  It refuses a folder that you copied by hand. Move that folder away first.

The script needs `bash`, `curl` and `tar`. On Windows, run it in Git Bash.

Each release from 3.2.0 on publishes the script and its SHA-256 as release files.
To get the script of one release, replace `latest/download` in the two addresses with `download/v<version>`.
For an older release, download the script from the tag: `https://raw.githubusercontent.com/yuroyami/KiteConfig/v<version>/toolchain/install-kiteconfig.sh`.

## The settings block

```yaml
plugins:
  kiteconfig:
    enabled: true
    appName: Jetzy
    version: 4.1.1
    rebuild: 1                 # default 0
    appId: com.example.jetzy   # androidApplicationId and iosBundleId fall back to it
    locales: [ en, pt-BR ]
    buildConfig:
      fields:
        API_URL: https://example.com/api
```

| Setting | Default | Meaning |
|---|---|---|
| `appName` | none | The app name in `KiteBuildConfig.appName`. |
| `version` | none | The marketing version, three plain numbers such as `4.1.1`. |
| `rebuild` | `0` | A counter for rebuilds of the same version, from 0 to 9. |
| `buildNumber` | unset | An exact build number. When set, it replaces the default layout. |
| `appId` | unset | The app id for every platform that has no id of its own. |
| `androidApplicationId` | `appId` | The Android application id. |
| `iosBundleId` | `appId` | The iOS bundle id. |
| `locales` | `[]` | BCP 47 locale tags, such as `en` or `pt-BR`. |
| `buildConfig.enabled` | `true` | Whether the module gets the generated object. |
| `buildConfig.includeIdentity` | `true` | Whether the object holds the app name, the version, the ids and the locales. |
| `buildConfig.packageName` | `kiteconfig.generated` | The package of the generated object. |
| `buildConfig.className` | `KiteBuildConfig` | The name of the generated object. |
| `buildConfig.fields` | `{}` | Extra `String` constants, by name. |
| `ios.xcodeProject` | unset | The `.xcodeproj` folder, relative to the module folder. |
| `ios.targets` | `[]` | The application target to update, as a list with one name. Empty means the only application target. A project with several application targets needs the name. |
| `android.checkSettings` | `false` | Whether `./kotlin check` compares the Android settings with this block. |

The default build number is `1MMMmmmppr`: major, minor and patch, then the rebuild digit.
For example, `4.1.1` with `rebuild: 1` gives `1004001011`.
Set `buildNumber` when your version does not fit this layout.

To share one block between modules, put it in a module template (a `*.module-template.yaml` file) and list that file under `apply:` in each `module.yaml`.
Keep `ios:` out of a shared template. `ios.xcodeProject` is relative to the folder of each module, so the `kiteIos` check fails in a module that does not hold the Xcode project.

### More than one module with the plugin

Each module that enables the plugin gets its own `KiteBuildConfig`.
Two modules of one app must not both generate it, or the Android build stops with `Duplicate class kiteconfig.generated.KiteBuildConfig`.
Generate the object in one module, usually the shared library.
In every other module that depends on it, turn the object off:

```yaml
plugins:
  kiteconfig:
    enabled: true
    appName: Jetzy
    version: 4.1.1
    appId: com.example.jetzy
    buildConfig:
      enabled: false           # the shared module generates KiteBuildConfig
    android:
      checkSettings: true
```

The `sample` and `sample-android` modules in the `toolchain/` folder of the KiteConfig repository use this setup.

## The generated object

The plugin writes `KiteBuildConfig` into the build folder and adds it to the module sources.
It has these values: `appName`, `versionName`, `versionCode`, `androidApplicationId`, `iosBundleId`, `locales`, and one `String` for each entry of `buildConfig.fields`.

These values need both ids and a whole-number build number.
Set `appId`, or set both `androidApplicationId` and `iosBundleId`.
A module that has only one id, or a build number such as `1.2.3`, sets `buildConfig.includeIdentity: false`.
The object then holds only the entries of `buildConfig.fields`.

```kotlin
import kiteconfig.generated.KiteBuildConfig

fun banner(): String = "${KiteBuildConfig.appName} ${KiteBuildConfig.versionName}"
```

Do not put secrets in the generated object. The values go into the compiled app.

## The Xcode project

Set `ios.xcodeProject`, then run this command:

```bash
./kotlin do kiteSyncIos
```

The command writes `MARKETING_VERSION`, `CURRENT_PROJECT_VERSION`, `PRODUCT_BUNDLE_IDENTIFIER` and the known regions into `project.pbxproj`.
It keeps a backup of the first version in `.kiteconfig/recovery/text/` in the module.
Version 3.3.0 and older wrote the backup next to the file, as `project.pbxproj.kiteconfig.bak`. If that file exists, it stays the only backup.
It also creates a lock file in `.kiteconfig/`.
Add these lines to your `.gitignore`:

```gitignore
**/.kiteconfig/recovery/
**/.kiteconfig/**/*.lock
*.kiteconfig.bak
```

Commit the changed `project.pbxproj`.

### Add the locales to Info.plist yourself

Warning: the plugin writes the locales only into `knownRegions` of the Xcode project. It does not change `Info.plist`.

A Compose app has no `.lproj` folders. For such an app, iOS reads the languages from the `CFBundleLocalizations` key of `Info.plist`.
Without that key, iOS sees no languages.
Add the key to the `Info.plist` of the app, with one `string` for each tag in `locales`:

```xml
<key>CFBundleLocalizations</key>
<array>
    <string>en</string>
    <string>pt-BR</string>
</array>
```

Change this list each time you change `locales`. No check compares the two.

The `kiteIos` check runs in `./kotlin check`.
It fails when the file does not match the block and tells you to run `./kotlin do kiteSyncIos`.
The check never writes.

## The Android settings

Set `android.checkSettings: true` in an `android/app` module.
When the app depends on a module that generates `KiteBuildConfig`, also set `buildConfig.enabled: false` in the app module (see "More than one module with the plugin").
Then `./kotlin check` runs the `kiteAndroid` check.
When a value does not match, the check fails and prints the lines to write:

```text
settings: android: in module.yaml does not match plugins: kiteconfig. Write these lines:
settings:
  android:
    versionCode: 1004001011
Found: versionCode: 1.
```

The check is off by default because the Toolchain does not tell a plugin whether a module is an app or a library.

## Commands and checks

| Name | Run it with | What it does |
|---|---|---|
| `kiteSyncIos` | `./kotlin do kiteSyncIos` | Writes the block into the Xcode project. |
| `kiteIos` | `./kotlin check` | Fails when the Xcode project does not match the block. |
| `kiteAndroid` | `./kotlin check` | Fails when the Android settings do not match the block. |

## Work on the plugin in this repository

This directory is a Toolchain project with the plugin and two sample modules.
`sample` is a library with an Xcode project. `sample-android` is an Android app that depends on `sample`.

1. Run `./stage-local-jar.sh`. It builds the Gradle plugin jar as `0.0.0-dev` and installs it into `~/.m2`.
2. Run `./kotlin test -m kiteconfig`.
3. Run `./kotlin check`.

Run `./stage-local-jar.sh` again after each change to `kiteconfig-core`.

### The install script

Keep two lines of `kiteconfig/module.yaml` exactly as they are, with their two-space indent: the `- mavenLocal` repository and the `- io.github.yuroyami:kiteconfig:0.0.0-dev` dependency.
The install script replaces exactly these two lines, and it refuses a `module.yaml` without them.

`install-test/` is a new project for the install script.
CI copies it out of the checkout, runs `install-kiteconfig.sh` in it, and runs its tests against the latest release.
CI also runs the script on the plugin module of the checkout.
So a `module.yaml` change that the script does not know fails CI before the next release.

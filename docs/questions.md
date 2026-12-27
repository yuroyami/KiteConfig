# Common questions

- **When is a value applied?** Every build, to every platform in your project,
  unless you excluded it or turned that topic's delivery off there.
- **Does opening a block do something?** No. A feature is on when you gave it
  what it needs, or when you wrote `enabled = true`.
- **What does dryRun cover?** The source changes. Files generated into `build/`
  ignore it, because your build needs them and they are safe to delete.
- **I set an iOS value and nothing changed.** Either `autoApply` is off, so run
  `./gradlew kiteApply`, or Xcode had already read the files. See
  [When iOS changes take effect](applying-changes.md#when-ios-changes-take-effect).
- **Why did my desktop app get icons I never asked for?** You set
  `logo { foreground }` and a desktop app exists. Write
  `desktop { logo { enabled = false } }` to stop that.
- **My debug build replaced the app I installed from the store.** Give it its
  own id: `debug { appId { suffix = ".debug" } }`. See [Debug builds](debug-builds.md).
- **My AGP, Kotlin or Compose version is unsupported.** When KiteConfig has values to
  set in that plugin, the build stops with `KITECONFIG-COMPAT-002` (AGP),
  `KITECONFIG-COMPAT-004` (Kotlin) or `KITECONFIG-COMPAT-008` (Compose). Move to a
  [supported version](index.md#compatibility). Or set
  `ignoreVersionGuards = true`, with its `@OptIn` line, to continue at your own
  risk.

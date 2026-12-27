# Contributing

Thank you for improving KiteConfig. Open an issue before you change the public API
or the behavior. That way we agree on platform scope, defaults, compatibility and
migration before anyone writes code.

## Development baseline

- Use the checked-in Gradle wrapper and a supported JDK.
- Keep the integrations with AGP (the Android Gradle plugin) and KGP (the Kotlin
  Gradle plugin) `compileOnly`. Real consumer fixtures prove that the plugin
  loads AGP and KGP correctly.
- Preserve unrelated working-tree changes. Never commit generated credentials,
  signing material, local SDK paths, recovery files or build output.
- A public API change needs accurate KDoc, updates to `docs/settings.md`,
  FEATURES and CHANGELOG, and a deliberate change to the checked-in Kotlin ABI baseline. The
  ABI is the binary shape of the public API.
- Code that needs no Gradle type lives in `kiteconfig-core`, in the package
  `io.github.yuroyami.kiteconfig.core`. It holds the platform rules and file
  formats: validation, images and icons, the Xcode project, plist and Swift
  rewrites, file safety and the source generators. The plugin jar includes the
  core classes, so the core has no published artifact of its own.
- Keep the core free of Gradle types. Its build has no Gradle API on the
  classpath, so a Gradle import fails to compile.
- Run one test class with its project path: `./gradlew :test --tests "<class>"`
  for the plugin, `./gradlew :kiteconfig-core:test --tests "<class>"` for the
  core.

Run focused tests while you iterate, then run the full local check that CI runs:

```shell
./gradlew test agpCompatibilityTest validatePlugins \
  --configuration-cache --configuration-cache-problems=fail
./gradlew checkKotlinAbi
```

On macOS, also run `./gradlew wizardBuildTest`. It builds the APK, the iOS
framework and the desktop package of one project with the four-line setup. The
first run downloads the Kotlin/Native compiler. CI runs it on the macOS job.

Run that same configuration-cache command twice when you change the plugin
lifecycle, or when you change how tasks depend on each other. Confirm that the
second run reuses the cache.

A release or build change must also regenerate these, wherever they apply:

- the dependency locks
- the verification metadata
- the SBOMs, which are the machine-readable lists of the build's dependencies
- the POMs
- the publication artifacts

Review each regenerated file before you commit it.

## Safety requirements

Every source-tree mutation must meet all nine conditions below:

- **Opt-in.** It runs only when the user turns it on.
- **Target-selected.** It changes only the files the configuration names.
- **Bounded.** It stays inside the directory it was given.
- **No-follow.** It does not follow symlinks out of that directory.
- **Fully planned before it writes.** It computes the whole plan first, then
  writes.
- **Safe for files it does not recognize.** It must leave them alone.
- **Recoverable.** It must write durable recovery and provenance records wherever
  it takes ownership of a file.
- **Reversible.** It must roll back without overwriting a newer edit made outside
  the build.
- **Legible.** It must produce dry-run or diagnostic output that a reader can act
  on.

Add tests for malformed input, ambiguous input, races and rollback. Also test
idempotence: running the task twice must give the same result. Do not test only
the case where everything works.

## Releases

Only the owner releases. The publish workflow (`.github/workflows/publish.yml`)
starts when a tag `v<version>` reaches GitHub. Two ways create that tag, and both
work.

Before either way, on `main`:

1. Rename `## Unreleased` in `CHANGELOG.md` to `## <version>`. The workflow stops
   without this heading.
2. Change the version in the setup snippets of `README.md`, `docs/index.md` and
   `toolchain/README.md`.
3. Push, and wait for a green CI run of that commit.

Then start the release in one of these ways:

- **Publish a GitHub release.** Create the release `v<version>` on the GitHub
  release page, with its notes, and publish it. GitHub creates the tag. The
  workflow uploads the jars, the signatures, the checksums and the SBOMs to that
  release and keeps your notes.
- **Push the tag.** Run `git tag v<version>` and `git push origin v<version>`.
  The workflow creates the release. It takes the notes from
  `.github/release-notes/v<version>.md` when that file exists.

The workflow first reads the CI run of the tagged commit. It stops when that run
failed, still runs, or does not exist. So do not add `[skip ci]` to the release
commit.

The workflow publishes to GitHub Packages first and to the Gradle Plugin Portal
after that. A version on the Plugin Portal cannot be removed.

The last job installs the new release with `toolchain/install-kiteconfig.sh` in a
small Kotlin Toolchain project and runs its tests. The release is already public
at that point. When this job fails, fix the cause and release a patch version.

CI runs the release-only build steps on each commit of `main` as a dry run
(`.github/scripts/release-dry-run.sh`): the SBOM, the release check and the
staging of the Maven files. It uploads nothing. Run the same script on your
machine after you change a dependency, because the SBOM task resolves files that
`gradle/verification-metadata.xml` must list.

When a run fails, fix the cause and run the failed jobs again. Each publish step
skips when its result already exists, so a second run finishes the release. Do
not delete the tag or the release.

The docs site is built from the release tag, not from `main`. The Docs workflow
(`.github/workflows/docs.yml`) starts when the publish workflow ends without a
failure. To publish a docs fix between two releases, start the Docs workflow by
hand and name `main` as the revision.

A release that you publish on GitHub is the latest release at once.
`toolchain/install-kiteconfig.sh` installs the latest release, so it cannot
install the new version until the Plugin Portal step ends.

## Pull requests

Keep commits reviewable, and explain the outcome for the developer using the
plugin. Complete the pull request template with the exact commands you ran and
the compatibility environments you tested.

Do not update the ABI, the locks or the verification metadata just to make a
failing check pass. First work out why each of those files changed.

# How changes are applied

`autoApply = true` is the one switch. With it on, an ordinary build applies
everything KiteConfig needs to change, including the files you commit. Leave it
off and nothing touches your own files until you run `./gradlew kiteApply`.

A Gradle sync in Android Studio or IntelliJ IDEA counts as a build here. With
`autoApply` on, the sync applies the iOS changes through the IDE import task of
the Kotlin plugin. Sync after you change the block, and Xcode reads the new
version, build number and assets in its next build. Opening Xcode does not run Gradle. If you change the
block outside the IDE, run `./gradlew kiteApplyIos` before you archive.

## Tasks

All in the `kiteconfig` group. Nothing attaches to `build` or `check`.

| Task | Writes | What it does |
| --- | --- | --- |
| `kiteVerify` | nothing | Prints the resolved model |
| `kiteDoctor` | nothing | Diagnoses the setup; never fails the build |
| `kitePlan` | nothing | Lists what an apply may touch, and the changes it would still make |
| `kiteCheck` | `build/` | The same findings as JSON or SARIF; fails on errors |
| `kiteApply` | source | Applies the changes for every selected platform |
| `kiteApplyAndroid`, `kiteApplyIos` | source | Applies one platform's changes |
| `kiteInternal*` | `build/` or source | Generators and installers, wired for you |

With `autoApply = true`, an ordinary build runs the plan for the platform it is
building. An Android build never applies iOS changes.

Run `./gradlew kitePlan` before your first apply. It lists the operations, the
paths they may touch, and under "Planned changes" what is still to do. After an
apply that part says `[nothing to change]`. The task writes nothing.

The report tasks print plain text. Add `--console=rich` or
`-Pkiteconfig.color=true` for color.

## Safety

Every source change goes through the same rails:

- **Ownership receipts.** Each installer records the files it created, with a
  checksum, under `.kiteconfig/`. A file whose checksum still matches may be
  replaced. Anything else is left alone and reported. The message names the
  receipt and says how to go on, for example after a `git checkout` that
  changed the icons but not the receipt.
- **Recovery copies.** The first time KiteConfig claims a path you already had,
  your file is copied to `.kiteconfig/recovery` before anything is written.
- **Atomic files.** Each new file is written beside its target and replaces it in
  one step, so a path always holds the old or the new file. A file that changed
  since planning aborts the write and is reported.
- **Stopped runs.** A failed run puts back what it changed. If the process is
  killed, some files can be new and some old. Run the same task again to finish.
- **Prepared, then committed.** Everything is rendered and checked before the
  first byte is written, so bad art cannot leave metadata pointing at a file
  that was never installed.

`dryRun = true` prints the plan and writes nothing. `backups = false` turns off
the durable recovery copies. The files in your project are then replaced
without a copy, so commit them first. Both have CLI twins that win for one invocation:
`-Pkiteconfig.dryRun=true`, `-Pkiteconfig.backups=false`.

**Commit the `.kiteconfig/` receipts.** They are small, plain text, and they
travel with the files they describe. Without them a fresh clone has the
generated icons but no proof of where they came from. Ignore the recovery
copies and the lock files. The last line is for the backups that versions up to
3.3.0 wrote beside your files:

```gitignore
**/.kiteconfig/recovery/
**/.kiteconfig/**/*.lock
*.kiteconfig.bak
```

## When iOS changes take effect

Android and desktop use new values in the same build, because Gradle sets them
before compilation. iOS is different. Xcode reads `project.pbxproj`,
`Info.plist`, and the asset catalog when it starts a build, and the KMP
framework is built by Gradle inside that Xcode build. Anything written at that
point is picked up by the next Xcode build, not the current one.

So:

- Any Gradle-driven build applies the iOS changes first, and they are in place.
- A build started from Xcode applies them during the framework phase, so the
  **following** Xcode build is correct. `kiteDoctor` says so.

Run `./gradlew kiteApply` once after changing an iOS value if you drive builds
from Xcode.

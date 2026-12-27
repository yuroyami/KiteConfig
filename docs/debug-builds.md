# Debug builds

The debug build is the one Android Studio and Xcode install while you work.
With the same id as the release build, it collides with the store app. On iOS
it replaces the store app. On Android it refuses to install until you
uninstall the store app, because the signing keys differ. Give the debug build
its own id and both stay installed. Give it its own name and icon and you can
tell them apart:

```kotlin
kiteConfig {
    appName = "Jetzy"
    appId   = "com.example.jetzy"
    logo {
        foreground = file("art/logo.png")
        background = color("#102A43")
    }
    debug {
        appId { suffix = ".debug" }               // com.example.jetzy.debug
        appName = "Jetzy Dev"
        logo { background = color("#B00020") }   // same mark, red plate
    }
}
```

`debug { }` follows the same rules as everything else. Each value is looked up
on its own: the platform's `debug { }` first, then the root `debug { }`, then
that platform's release value. Each value is on once you set it, and only on
platforms where the matching release value is applied. An empty block does
nothing. Desktop has no debug build, so `desktop { }` has no `debug { }`.

| You write | Android gets | iOS gets |
| --- | --- | --- |
| `appId { suffix }` or `appId` | `applicationIdSuffix` on the `debug` build type, or an exact id on those variants | `PRODUCT_BUNDLE_IDENTIFIER` in the `Debug` configuration |
| `appName` | the label of the `debug` variants | `PRODUCT_NAME` in the `Debug` configuration |
| `logo { }` | launcher icons generated into `build/`, used by the `debug` variants only | `AppIcon-Debug.appiconset` next to the release catalog, used by the `Debug` configuration |

Three ways to change the debug icon:

- `debug { logo { background = color("#B00020") } }` keeps the mark and swaps the plate.
- `debug { logo { overlay = file("art/ribbon.png") } }` draws a PNG over the mark. Use the same width and height as your foreground, transparent everywhere except the ribbon. A PNG of a different shape is centered, so a corner ribbon would move.
- `debug { logo { foreground = file("art/logo-dev.png") } }` swaps the mark.

iOS needs no new scheme and no new target. Xcode's Run action builds `Debug`
and Archive builds `Release`, and the values differ per configuration inside
the target you already have. If your project names things differently, say so:
`ios { debug { configurations("Staging") } }` or
`android { debug { buildTypes("debug", "staging") } }`.

What a new id does not do for you: register the debug bundle id for push
notifications or app groups, add the debug package to `google-services.json`,
or list it in your deep-link files. Automatic signing in Xcode registers the
new App ID by itself.

On iOS the name is written as `PRODUCT_NAME`, which also renames the app bundle
and the Swift module. This is true for the release name and for the debug name.
KiteConfig updates `TEST_HOST` of your unit test targets. If a test target uses
`@testable import`, set `PRODUCT_MODULE_NAME` in the app target so the module
keeps one name.

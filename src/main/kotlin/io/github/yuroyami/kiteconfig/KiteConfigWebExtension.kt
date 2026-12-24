package io.github.yuroyami.kiteconfig

import org.gradle.api.Action
import org.gradle.api.plugins.ExtensionAware

/**
 * Browser Kotlin/JS options, inside `kiteConfig { web { ... } }`.
 *
 * ```kotlin
 * kiteConfig {
 *     web {
 *         ioWorker {
 *             enabled = true
 *             targets("js")
 *         }
 *     }
 * }
 * ```
 *
 * Web here means the browser and nothing else. Node.js-only targets and wasmJs
 * are out of scope, and none of this is `Dispatchers.IO`.
 *
 * The block itself holds no settings. It is the address where browser features
 * live, and [ioWorker] is the only tenant today.
 *
 * | Target kind | Supported |
 * |---|---|
 * | Kotlin/JS with `browser()` | yes |
 * | Kotlin/JS with `nodejs()` only | no, the generated code needs `Blob` and `Worker` |
 * | `wasmJs` | no |
 *
 * @see KiteConfigIoWorkerExtension for the only feature this block currently holds.
 */
@KiteDsl
public abstract class KiteConfigWebExtension {

    /**
     * The generated Web Worker helper. Configure it with
     * `kiteConfig { web { ioWorker { ... } } }`.
     */
    public val ioWorker: KiteConfigIoWorkerExtension
        get() = (this as ExtensionAware).extensions.getByType(KiteConfigIoWorkerExtension::class.java)

    /** Configure the nested worker helper model. Set `enabled = true` in it to turn it on. */
    public fun ioWorker(action: Action<in KiteConfigIoWorkerExtension>) {
        action.execute(ioWorker)
    }
}

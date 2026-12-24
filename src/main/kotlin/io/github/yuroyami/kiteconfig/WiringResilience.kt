package io.github.yuroyami.kiteconfig

import org.gradle.api.JavaVersion
import org.gradle.api.Project

/**
 * Runs one group of resolved values inside an AGP `finalizeDsl` callback.
 *
 * On a normal build a resolution failure aborts configuration, exactly as it
 * always did. On a resilient diagnostic invocation (`kiteVerify`,
 * `kiteDoctor`, `kiteCheck`, `kitePlan`) the failure is logged and
 * the group is skipped instead: those tasks resolve the same providers
 * themselves and report the problem as a finding, and aborting configuration
 * here would kill the very task that explains what is wrong. Every group that
 * does resolve cleanly is still applied, so AGP's own DSL validation (a module
 * without `compileSdk`, desugaring without a minimum SDK) keeps passing on
 * diagnostic runs when those values live only in `kiteConfig { }`.
 */
internal fun Project.wireValueGroup(resilient: Boolean, group: String, write: () -> Unit) {
    if (!resilient) return write()
    try {
        write()
    } catch (failure: Exception) {
        logger.info("[kiteConfig] $path: $group not applied on this diagnostic invocation: ${failure.message}")
    }
}

/**
 * Collects module declarations that the single source of truth is about to
 * replace with a different value, and reports them as one warning per project.
 *
 * A replaced declaration is dead code with a misleading face value: the build
 * uses the resolved value while the module file still shows the old one. One line
 * names every such value so the declarations can be deleted. The AGP 8 adapter
 * (`Agp8ClassicAndroidWiring`) emits the same line; keep the wording in sync.
 */
internal class ConfigDriftLog(private val project: Project) {

    private val replaced = mutableListOf<String>()

    /** Records [dslName] when the module declared [declared] and KiteConfig applies a different [applied]. */
    fun observe(dslName: String, declared: Any?, applied: Any?) {
        if (declared != null && declared != applied) replaced += "$dslName $declared -> $applied"
    }

    /** Writes the one warning, when there is something to say. */
    fun report() {
        if (replaced.isEmpty()) return
        project.logger.warn(
            "[kiteConfig] ${project.path} declares values the single source of truth replaces: " +
                "${replaced.joinToString()}. Delete these module declarations; the kiteConfig { } block owns them."
        )
    }
}

/**
 * The `sourceCompatibility` or `targetCompatibility` that a module wrote in `compileOptions`,
 * or null when it wrote none.
 *
 * The getters of the Android plugin throw until it finalized the levels, so this reads the
 * private field behind them. It only names a replaced value in a warning: a plugin version
 * without that field gives null, and the build goes on. The AGP 8 adapter calls it too.
 */
internal fun declaredJavaLevel(compileOptions: Any, name: String): JavaVersion? = runCatching {
    generateSequence<Class<*>>(compileOptions.javaClass) { it.superclass }
        .flatMap { it.declaredFields.asSequence() }
        .firstOrNull { it.name == "_$name" }
        ?.apply { isAccessible = true }
        ?.get(compileOptions) as? JavaVersion
}.getOrNull()

/** An API level as the Android documentation writes it, `36` or `36.1`. Null when there is none. */
internal fun sdkLabel(level: Int?, minor: Int?): String? =
    level?.let { if (minor == null || minor == 0) "$it" else "$it.$minor" }

/**
 * Warns about product flavor values that win over the applied ones. [values] holds the name,
 * the flavor's value and the applied value. The Android plugin puts a flavor above the default
 * config, and a flavor often differs on purpose, so nothing is replaced.
 *
 * The AGP 8 adapter calls it too.
 */
internal fun reportFlavorValues(project: Project, values: List<Triple<String, Any?, Any?>>) {
    val winning = values.filter { (_, flavor, applied) -> flavor != null && flavor != applied }
    if (winning.isEmpty()) return
    project.logger.warn(
        "[kiteConfig] ${project.path} has product flavors that win over the kiteConfig { } values: " +
            "${winning.joinToString { (name, flavor, applied) -> "$name $flavor instead of $applied" }}. " +
            "Delete a flavor value that is not meant to differ.",
    )
}

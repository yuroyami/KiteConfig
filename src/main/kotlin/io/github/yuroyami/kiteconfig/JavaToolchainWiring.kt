package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.validateJavaVersion
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.jvm.toolchain.JavaLanguageVersion

/**
 * Applies `kiteConfig { jvm { toolchain } }` to one project.
 *
 * It uses no Kotlin Gradle plugin type, so it also runs on an Android module whose
 * Kotlin plugin is missing or outside the supported versions.
 */
internal object JavaToolchainWiring {
    /** The JDK major version that [project] compiles with, when it has a toolchain. */
    fun level(project: Project): Int? = project.extensions.findByType(JavaPluginExtension::class.java)
        ?.toolchain?.languageVersion?.orNull?.asInt()

    /**
     * Selects the JDK that compiles this project and runs its host tests.
     *
     * Applied through the Java extension, which Kotlin's own toolchain support
     * reads as well, so one call covers both compilers. The value is a convention:
     * a module that sets its own toolchain keeps it.
     *
     * [majorVersion] is read lazily. AGP reads the toolchain before `afterEvaluate`, so
     * Android modules call this when their plugin is applied.
     */
    fun apply(project: Project, majorVersion: Provider<Int>) {
        val java = project.extensions.findByType(JavaPluginExtension::class.java) ?: return
        val requested = majorVersion.map { JavaLanguageVersion.of(validateJavaVersion(it, "jvm { toolchain }")) }
        runCatching { java.toolchain.languageVersion.convention(requested) }
            .onFailure {
                project.logger.warn(
                    "[kiteConfig] ${project.path} keeps its own Java toolchain; " +
                        "kiteConfig { jvm { toolchain } } was not applied here: ${it.message}",
                )
            }
    }
}

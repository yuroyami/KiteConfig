package io.github.yuroyami.kiteconfig

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinJvmCompilation
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Applies `kiteConfig { jvm { } }` to one project.
 *
 * The bytecode level goes to **both** compilers. Setting only Kotlin's is what
 * used to break any module holding Java sources as well: Java kept compiling to
 * the toolchain's own level and the build died on "Inconsistent JVM-target
 * compatibility", which is the error this setting exists to prevent.
 *
 * Isolated in its own class (like [KmpAndroidLibraryWiring]) so the KGP task
 * type used in the `configureEach` lambda never enters a caller's method
 * descriptor. Only invoked behind [KiteConfigPlugin.KGP_ON_CLASSPATH], so the
 * KGP class is always loadable when this runs.
 */
internal object KotlinJvmTargetWiring {

    /**
     * [javaVersionString] is the `JavaVersion.toString()` form: "1.8", "17", "21".
     *
     * On Android modules the Java level written here matches the `compileOptions`
     * that the Android wiring sets, so both paths agree.
     */
    fun apply(project: Project, javaVersionString: String) {
        val target = JvmTarget.fromTarget(javaVersionString)
        project.tasks.withType(KotlinCompile::class.java).configureEach {
            compilerOptions.jvmTarget.set(target)
        }
        val java = JavaVersion.toVersion(javaVersionString).toString()
        project.tasks.withType(JavaCompile::class.java).configureEach {
            sourceCompatibility = java
            targetCompatibility = java
        }
    }

    /** True when [project] is a KMP module that declares at least one JVM target. */
    fun hasJvmTargets(project: Project): Boolean =
        project.extensions.findByType(KotlinMultiplatformExtension::class.java)
            ?.targets?.withType(KotlinJvmTarget::class.java)?.isNotEmpty() == true

    /**
     * Sets [javaVersionString] on the JVM targets of a KMP module, after [apply] set
     * the Android level on every Kotlin compile task. Configure actions run in the
     * order they were added, so this one wins on the JVM target tasks.
     */
    fun applyToJvmTargets(project: Project, javaVersionString: String) {
        val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
        val target = JvmTarget.fromTarget(javaVersionString)
        val java = JavaVersion.toVersion(javaVersionString).toString()
        kotlin.targets.withType(KotlinJvmTarget::class.java).configureEach {
            compilations.configureEach {
                compileTaskProvider.configure {
                    (compilerOptions as? KotlinJvmCompilerOptions)?.jvmTarget?.set(target)
                }
                (this as? KotlinJvmCompilation)?.compileJavaTaskProvider?.configure {
                    sourceCompatibility = java
                    targetCompatibility = java
                }
            }
        }
    }
}

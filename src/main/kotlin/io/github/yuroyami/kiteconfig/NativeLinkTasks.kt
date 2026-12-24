package io.github.yuroyami.kiteconfig

import org.gradle.api.Task
import org.jetbrains.kotlin.gradle.plugin.mpp.Framework
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink
import org.jetbrains.kotlin.konan.target.Family

/**
 * Reads the Kotlin/Native link tasks.
 *
 * Isolated in its own class (like [KotlinJvmTargetWiring]), because it names KGP types. Only
 * invoked behind [KiteConfigPlugin.KGP_ON_CLASSPATH].
 */
internal object NativeLinkTasks {

    /** True when [task] links a framework for an iOS device or simulator. */
    fun linksIosFramework(task: Task): Boolean {
        val binary = (task as? KotlinNativeLink)?.binary as? Framework ?: return false
        return binary.target.konanTarget.family == Family.IOS
    }
}

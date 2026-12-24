package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import org.gradle.api.GradleException
import org.gradle.api.Project

/** What Gradle itself refuses in a project name. */
private const val FORBIDDEN_IN_PROJECT_NAME = "/\\<>\"?*|"
private const val MAX_GRADLE_PROJECT_PATH_CHARS = 1_024
private const val MAX_LISTED_PROJECTS = 20

private fun isGradleProjectPath(value: String): Boolean {
    if (value.length > MAX_GRADLE_PROJECT_PATH_CHARS || !value.startsWith(":")) return false
    if (value == ":") return true
    return value.drop(1).split(':').all { name ->
        name.isNotBlank() && name.none { it in FORBIDDEN_IN_PROJECT_NAME || it.isISOControl() }
    }
}

/** Fails when [paths] names a project that this build does not have, and lists the ones it has. */
internal fun requireKnownProjects(root: Project, paths: List<String>, property: String) {
    val unknown = paths.filter { root.findProject(it) == null }
    if (unknown.isEmpty()) return
    val known = root.allprojects.map { it.path }.sorted()
    val listed = known.take(MAX_LISTED_PROJECTS).joinToString() +
        if (known.size > MAX_LISTED_PROJECTS) " and ${known.size - MAX_LISTED_PROJECTS} more" else ""
    throw GradleException(
        "kiteConfig { $property } names ${unknown.joinToString { diagnosticSafeText(it, 256) }}, " +
            "which this build does not include. Its projects are: $listed.",
    )
}

internal fun validateGradleProjectPath(value: String, property: String): String {
    if (!isGradleProjectPath(value)) {
        throw GradleException(
            "kiteConfig { $property } \"${diagnosticSafeText(value, 256)}\" is not a valid absolute " +
                "Gradle project path (for example :shared).",
        )
    }
    return value
}

/**
 * Parse a `-P` switch that guards destructive work.
 *
 * `String.toBoolean()` answers `false` for everything that is not `"true"`, so
 * `-Pkiteconfig.dryRun=treu` would quietly turn a requested preview into a real
 * source rewrite, and `-Pkiteconfig.backups=treu` would turn backups off. A flag
 * whose whole job is protection has to refuse what it does not understand.
 */
internal fun strictBooleanProperty(property: String, raw: String): Boolean =
    when (raw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> throw GradleException(
            "kiteConfig -P$property must be exactly 'true' or 'false'; got '$raw'. " +
                "This switch guards source mutation, so an unrecognised value is refused " +
                "instead of being treated as 'false'.",
        )
    }

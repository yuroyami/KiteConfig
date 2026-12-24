package io.github.yuroyami.kiteconfig.core

/** Dot-separated Kotlin identifiers. */
private val PACKAGE_NAME_RE = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*""")
private const val MAX_KOTLIN_PACKAGE_CHARS = 512

/** Kotlin hard keywords: invalid as a package segment (the generated file wouldn't compile). */
internal val KOTLIN_HARD_KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface",
    "is", "null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias",
    "typeof", "val", "var", "when", "while",
)

/**
 * Why [pkg] is unusable as the generated worker's Kotlin package, or null if it is
 * fine. Rejects non-identifier shapes, reserved segments and the `kotlin` package. Each would make
 * the generated `KiteConfigIoWorker.kt` fail to compile with a confusing error far from
 * its cause. Returned as a sentence fragment the caller prefixes with the DSL path.
 */
@InternalKiteCoreApi
public fun invalidWorkerPackageReason(pkg: String): String? {
    if (pkg.length > MAX_KOTLIN_PACKAGE_CHARS) {
        return "exceeds the $MAX_KOTLIN_PACKAGE_CHARS-character generated-package limit."
    }
    if (!PACKAGE_NAME_RE.matches(pkg)) {
        return "is not a valid Kotlin package name. Use dot-separated identifiers, e.g. \"com.acme.app.generated\"."
    }
    val keyword = pkg.split('.').firstOrNull { it in KOTLIN_HARD_KEYWORDS }
    if (keyword != null) {
        return "segment \"$keyword\" is a Kotlin hard keyword, so the generated file would not compile. " +
            "Rename that segment (e.g. \"${keyword}_\")."
    }
    val underscores = pkg.split('.').firstOrNull { segment -> segment.all { it == '_' } }
    if (underscores != null) {
        return "contains the reserved underscore-only segment \"$underscores\", so the generated file would not compile."
    }
    if (pkg.substringBefore('.') == "kotlin") {
        return "starts with \"kotlin\", which only the Kotlin standard library may use. Pick a package of your own."
    }
    return null
}

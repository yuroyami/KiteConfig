package io.github.yuroyami.kiteconfig

import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.abort

/**
 * Returns [found], a part of the Android SDK that a fixture needs.
 *
 * When [found] is null, the test fails on CI and is skipped on a developer machine. A
 * skipped fixture keeps a CI job green, so a runner image that loses the SDK would hide
 * the only tests that run real Android builds.
 */
internal fun <T : Any> requireOnCi(
    found: T?,
    what: String,
    ci: Boolean = System.getenv("CI").equals("true", ignoreCase = true),
): T {
    if (found != null) return found
    if (ci) fail<Nothing>("$what is missing, and CI must not skip this test. Check ANDROID_HOME of the runner.")
    abort<Nothing>("$what is missing on this host")
    error("unreachable")
}

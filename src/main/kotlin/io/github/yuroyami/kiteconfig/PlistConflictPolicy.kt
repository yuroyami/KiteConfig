package io.github.yuroyami.kiteconfig

/**
 * A policy for an `Info.plist` key whose value differs from the value of the build script.
 *
 * No member of the `kiteConfig` block selects a policy, so this type has no effect.
 * KiteConfig always replaces the keys that it manages and leaves every other key alone.
 */
@Deprecated("No member of the kiteConfig block selects a policy. KiteConfig always replaces the keys that it manages.")
public enum class PlistConflictPolicy {
    /** Stop and leave the file as it is. */
    FAIL,
    /** Keep the value of the file and report a warning. */
    KEEP,
    /** Replace the value of the file with the value of the build script. */
    REPLACE,
}

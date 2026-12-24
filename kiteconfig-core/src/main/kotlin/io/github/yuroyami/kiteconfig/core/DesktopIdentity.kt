package io.github.yuroyami.kiteconfig.core

import java.security.MessageDigest

/**
 * The fixed namespace for derived Windows upgrade codes.
 *
 * This is a published contract, not an implementation detail. Changing it would
 * change every upgrade code KiteConfig has ever derived, which breaks MSI upgrades
 * for already-installed users.
 */
internal const val KITECONFIG_UPGRADE_UUID_NAMESPACE = "6b0f4c1e-6d4a-5a2f-9c3d-1f6b2a8e7d40"

private val WINDOWS_FORMATS = setOf("Msi", "Exe")
private val LINUX_SLUG_INVALID = Regex("[^a-z0-9+.-]")

private const val MIN_LINUX_PACKAGE_NAME_CHARS = 2

/** The rule jpackage has for a .deb name. It is stricter than Debian, which also takes a leading digit. */
private val JPACKAGE_DEB_NAME = Regex("[a-z][a-z0-9+.-]+")

/**
 * Reject a version the enabled installers cannot accept, before Compose sees it.
 *
 * Windows is the only real failure mode. `version` is always a strict `x.y.z`,
 * so the Debian, RPM and macOS rules can never fail on it.
 */
@InternalKiteCoreApi
public fun validateDesktopPackageVersion(version: String, targetFormats: Set<String>): String {
    if (targetFormats.none { it in WINDOWS_FORMATS }) return version
    val parts = version.split('.')
    // An absent component is 0, but a present one that will not parse fails
    // closed. Treating "1.abc.0" as "1.0.0" would let it through the cap.
    val major = parts.getOrNull(0)?.toIntOrNull()
    val minor = if (parts.size > 1) parts[1].toIntOrNull() else 0
    val build = if (parts.size > 2) parts[2].toIntOrNull() else 0
    if (major == null || minor == null || build == null ||
        major > 255 || minor > 255 || build > 65_535
    ) {
        throw KiteConfigException(
            "kiteConfig { version } is \"${diagnosticSafeText(version, 64)}\", which Windows installers " +
                "reject. MSI and EXE accept MAJOR.MINOR.BUILD with limits 255, 255 and 65535. " +
                "Either lower the component, or drop Msi and Exe from targetFormats.",
        )
    }
    return version
}

/**
 * Reject a Linux package name that jpackage cannot build a .deb file with.
 *
 * Only a .deb file has this rule. jpackage takes a leading digit in the name of an .rpm file.
 */
@InternalKiteCoreApi
public fun validateLinuxPackageName(name: String): String {
    if (!JPACKAGE_DEB_NAME.matches(name)) {
        throw KiteConfigException(
            "The Linux package name \"${diagnosticSafeText(name, 64)}\" does not work for a .deb file. jpackage " +
                "needs a lowercase letter first, at least two characters, and only lowercase letters, digits, " +
                "plus, dot and hyphen. Set kiteConfig { desktop { linuxPackageName } } to such a name.",
        )
    }
    return name
}

/**
 * Turn an app name into a Linux package name.
 *
 * The result can start with a digit. For a .deb file, check it with [validateLinuxPackageName] too.
 */
@InternalKiteCoreApi
public fun deriveLinuxPackageName(appName: String): String {
    val slug = LINUX_SLUG_INVALID.replace(appName.lowercase(), "-").trim('-')
    if (slug.length < MIN_LINUX_PACKAGE_NAME_CHARS || !slug.first().isLetterOrDigit()) {
        throw KiteConfigException(
            "kiteConfig cannot derive a Linux package name from appName " +
                "\"${diagnosticSafeText(appName, 64)}\". Too few of its characters are allowed there: a name " +
                "needs at least $MIN_LINUX_PACKAGE_NAME_CHARS letters or digits from the Latin alphabet. " +
                "Set it yourself with desktop { linuxPackageName }.",
        )
    }
    return slug
}

/** Derive a stable UUIDv5 upgrade code from the application identifier. */
@InternalKiteCoreApi
public fun deriveUpgradeUuid(appId: String): String {
    val namespace = KITECONFIG_UPGRADE_UUID_NAMESPACE.replace("-", "")
    val namespaceBytes = ByteArray(16) { index ->
        namespace.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
    val digest = MessageDigest.getInstance("SHA-1").apply {
        update(namespaceBytes)
        update(appId.toByteArray(Charsets.UTF_8))
    }.digest()
    digest[6] = ((digest[6].toInt() and 0x0f) or 0x50).toByte()
    digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = digest.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
        "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
}

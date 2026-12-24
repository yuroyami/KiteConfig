package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.PlistArrayEntry
import io.github.yuroyami.kiteconfig.core.PlistBoolEntry
import io.github.yuroyami.kiteconfig.core.PlistSanitizeResult
import io.github.yuroyami.kiteconfig.core.PlistStringEntry
import io.github.yuroyami.kiteconfig.core.iosInfoPlistSettings
import io.github.yuroyami.kiteconfig.core.readUtf8SnapshotStrict
import io.github.yuroyami.kiteconfig.core.sanitizeInfoPlist
import java.io.File

/** What KiteConfig keeps in a source Info.plist. Both tasks and the diagnostics read it from here. */
internal data class IosPlistFacts(
    val appName: Boolean = false,
    val marketingVersion: Boolean = false,
    val buildNumber: Boolean = false,
    val locales: List<String> = emptyList(),
    val usesNonExemptEncryption: Boolean? = null,
    val proMotion120Hz: Boolean? = null,
) {
    val isEmpty: Boolean get() = this == IosPlistFacts()

    /** The settings that can reach the app only through a source plist. */
    val plistOnlySettings: List<String>
        get() = listOfNotNull(
            "ios { infoPlist { nonExemptEncryption } }".takeIf { usesNonExemptEncryption != null },
            "ios { infoPlist { proMotion } }".takeIf { proMotion120Hz != null },
        )

    /** Plans the keys for these facts in [text]. */
    fun applyTo(text: String): PlistSanitizeResult = sanitizeInfoPlist(
        text,
        stringEntries = buildList {
            if (appName) {
                add(PlistStringEntry("CFBundleDisplayName", "\$(PRODUCT_NAME)"))
                add(PlistStringEntry("CFBundleName", "\$(PRODUCT_NAME)"))
            }
            if (marketingVersion) add(PlistStringEntry("CFBundleShortVersionString", "\$(MARKETING_VERSION)"))
            if (buildNumber) add(PlistStringEntry("CFBundleVersion", "\$(CURRENT_PROJECT_VERSION)"))
        },
        boolEntries = buildList {
            usesNonExemptEncryption?.let { add(PlistBoolEntry("ITSAppUsesNonExemptEncryption", it)) }
            proMotion120Hz?.let { add(PlistBoolEntry("CADisableMinimumFrameDurationOnPhone", it)) }
        },
        // CFBundleLocalizations is the key that makes iOS offer the languages.
        // knownRegions in the project file is Xcode's own bookkeeping and never
        // reaches the built app, so the project file alone delivered nothing for a
        // Compose app, whose resources are not .lproj directories.
        arrayEntries = if (locales.isEmpty()) emptyList() else listOf(PlistArrayEntry("CFBundleLocalizations", locales)),
    )
}

/** The source plist to maintain. [namedByXcode] is set when the Xcode target reads another file. */
internal data class IosInfoPlistChoice(val file: File, val namedByXcode: File? = null)

/**
 * Finds the source plist that the app is built with.
 *
 * A path from the build script wins. Otherwise `INFOPLIST_FILE` of the application target says
 * which file Xcode reads, and [configured] is the default for a project that does not say.
 */
internal fun chooseIosInfoPlist(
    configured: File,
    explicit: Boolean,
    pbxproj: File?,
    targetNames: Collection<String>,
): IosInfoPlistChoice {
    val project = pbxproj?.takeIf(File::isFile) ?: return IosInfoPlistChoice(configured)
    // A project file that cannot be read is reported by the step that rewrites it.
    val settings = runCatching {
        iosInfoPlistSettings(readUtf8SnapshotStrict(project).text, targetNames.toSet())
    }.getOrDefault(emptySet())
    val sourceRoot = project.absoluteFile.parentFile?.parentFile ?: return IosInfoPlistChoice(configured)
    val named = settings.map { xcodeSourcePath(sourceRoot, it) ?: return IosInfoPlistChoice(configured) }
        .distinct()
    if (named.isEmpty() || configured.absoluteFile.normalize() in named) return IosInfoPlistChoice(configured)
    if (explicit) return IosInfoPlistChoice(configured, named.first())
    // Configurations with a plist each give no single answer.
    return IosInfoPlistChoice(named.singleOrNull() ?: configured)
}

private val SOURCE_ROOT_PREFIX = Regex("""^\$[({](SRCROOT|SOURCE_ROOT|PROJECT_DIR)[)}]/""")

/** Resolves a path setting, or null when it needs a build setting that only Xcode knows. */
private fun xcodeSourcePath(sourceRoot: File, value: String): File? {
    val path = value.replace(SOURCE_ROOT_PREFIX, "")
    if ('$' in path) return null
    return sourceRoot.resolve(path).normalize()
}

/** Tells the reader how to give a setting that needs a source plist one. */
internal fun missingInfoPlistMessage(file: File, settings: List<String>): String =
    "${settings.joinToString()} needs a source Info.plist, and there is none at ${file.path}. " +
        "Either set ios { infoPlist { path } } to the plist of the app, or add a small source plist " +
        "and name it in INFOPLIST_FILE of the Xcode target."

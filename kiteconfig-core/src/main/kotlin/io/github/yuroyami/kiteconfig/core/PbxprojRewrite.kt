package io.github.yuroyami.kiteconfig.core

/**
 * Result of an in-memory pbxproj rewrite. Errors mean [text] is the original byte-for-byte.
 *
 * [changedSettings] are the keys whose value changes or that are new in the file.
 * A setting that already holds its value is left as it is written.
 */
@InternalKiteCoreApi
public data class PbxprojResult(
    val text: String,
    val warnings: List<String>,
    val errors: List<String> = emptyList(),
    val selectedTargets: List<String> = emptyList(),
    val changedSettings: Set<String> = emptySet(),
)

/** Values one named build configuration gets instead of the target-wide ones. Null keeps the target-wide value. */
@InternalKiteCoreApi
public data class PbxConfigurationOverride(
    val appName: String? = null,
    val bundleId: String? = null,
    val appIconName: String? = null,
)

/** An optional setting is updated where it exists and never added. */
private data class SettingRewrite(val key: String, val value: String, val required: Boolean = true) {
    val literal: String get() = "$key = ${pbxXcodeLiteral(value)};"
}

private data class TextReplacement(val range: IntRange, val text: String)

private fun pbxQuoted(value: String): String {
    require(value.none { it.code < 0x20 || it == '\u007f' }) { "control characters are not valid in pbxproj strings" }
    return buildString(value.length + 2) {
        append('"')
        value.forEach { c ->
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> append(c)
            }
        }
        append('"')
    }
}

/** The characters Xcode's own parser accepts in a value written without quotes. */
internal val PBX_UNQUOTED = Regex("[A-Za-z0-9_$/:.-]+")

/** What Xcode itself leaves without quotes. It quotes a value with any other character, such as a hyphen. */
private val XCODE_UNQUOTED = Regex("[A-Za-z0-9_$/.]+")

/** [value] spelled the way Xcode saves it, so a save in Xcode does not change the line again. */
private fun pbxXcodeLiteral(value: String): String =
    if (XCODE_UNQUOTED.matches(value)) value else pbxQuoted(value)

/**
 * The value [literal] stands for, with its quotes and escapes removed.
 * Null when Xcode could read it differently: an escape other than `\\` or `\"`, or an
 * unquoted character outside [PBX_UNQUOTED].
 */
private fun pbxScalarValue(literal: String): String? {
    if (!literal.startsWith('"')) return literal.takeIf(PBX_UNQUOTED::matches)
    if (literal.length < 2 || !literal.endsWith('"')) return null
    val body = literal.substring(1, literal.length - 1)
    val out = StringBuilder(body.length)
    var i = 0
    while (i < body.length) {
        val c = body[i++]
        when {
            c != '\\' -> out.append(c)
            i < body.length && (body[i] == '\\' || body[i] == '"') -> out.append(body[i++])
            else -> return null
        }
    }
    return out.toString()
}

private fun validateIosAppIconName(value: String): String {
    require(value.length in 1..128) {
        "ios { appIconDirectory } must name a 1..128 character .appiconset catalog"
    }
    require(value.none { it.isISOControl() || it == '/' || it == '\\' }) {
        "ios { appIconDirectory } catalog name must not contain controls or path separators"
    }
    return value
}

/** Derive the Xcode asset-catalog build-setting value from one directory name. */
@InternalKiteCoreApi
public fun iosAppIconCatalogName(directoryName: String): String {
    require(directoryName.endsWith(".appiconset") && directoryName != ".appiconset") {
        "ios { appIconDirectory } must point to a named .appiconset directory"
    }
    return validateIosAppIconName(directoryName.removeSuffix(".appiconset"))
}

private fun validatePbxInputs(
    marketingVersion: String?,
    buildNumber: String?,
    appName: String?,
    bundleId: String?,
    appIconName: String?,
    configurationOverrides: Map<String, PbxConfigurationOverride>,
): List<String> = buildList {
    fun validate(value: String?, check: (String) -> String) {
        if (value == null) return
        runCatching { check(value) }.exceptionOrNull()?.let { failure ->
            add(failure.message?.let { diagnosticSafeText(it) } ?: "invalid pbxproj migration input")
        }
    }

    validate(marketingVersion, ::validateAppleMarketingVersion)
    validate(buildNumber, ::validateAppleBuildNumber)
    validate(appName, ::validateAppName)
    validate(bundleId, ::validateAppleBundleId)
    validate(appIconName, ::validateIosAppIconName)
    configurationOverrides.forEach { (configuration, override) ->
        if (configuration.isBlank() || configuration.any(Char::isISOControl)) {
            add("build configuration names must be non-blank and free of control characters")
        }
        validate(override.appName, ::validateAppName)
        validate(override.bundleId, ::validateAppleBundleId)
        validate(override.appIconName, ::validateIosAppIconName)
    }
}

/**
 * Pure fail-closed pbxproj migration.
 *
 * Build settings are changed only inside configurations belonging to an explicitly
 * selected application target, or the sole application target when [targetNames] is
 * empty. Missing objects, duplicates, and malformed or ambiguous structure produce
 * errors and return [original] unchanged. There is no global fallback.
 *
 * A setting that a selected configuration does not state is added to it. New projects
 * keep their name, id and versions in an `.xcconfig` file, and a value in the target
 * wins over that file. The two `INFOPLIST_KEY_` names are only updated where they exist.
 *
 * [configurationOverrides] give the configurations they name their own values,
 * such as `Debug`. Naming a configuration the target does not have is an error.
 */
@InternalKiteCoreApi
public fun rewritePbxproj(
    original: String,
    marketingVersion: String?,
    buildNumber: String?,
    appName: String?,
    bundleId: String?,
    locales: List<String>?,
    targetNames: Set<String> = emptySet(),
    appIconName: String? = null,
    configurationOverrides: Map<String, PbxConfigurationOverride> = emptyMap(),
    analysisFactory: (String) -> PbxprojAnalysis = ::analyzePbxproj,
): PbxprojResult {
    val warnings = mutableListOf<String>()
    val errors = validatePbxInputs(marketingVersion, buildNumber, appName, bundleId, appIconName, configurationOverrides)
        .toMutableList()
    val changedKeys = linkedSetOf<String>()
    val replacements = mutableListOf<TextReplacement>()
    val analysis by lazy(LazyThreadSafetyMode.NONE) { analysisFactory(original) }
    if (errors.isEmpty()) {
        // Diagnostics must validate the project graph even when no setting is
        // currently configured for mutation. Keeping this on the same opaque
        // analysis still guarantees exactly one parse per rewrite invocation.
        errors += analysis.structuralErrors()
    }

    // One builder serves the target-wide values and each override, so an override
    // cannot spell a setting differently from the rest of the target.
    fun settingRewrites(override: PbxConfigurationOverride?): List<SettingRewrite> = buildList {
        if (marketingVersion != null) add(SettingRewrite("MARKETING_VERSION", marketingVersion))
        if (buildNumber != null) add(SettingRewrite("CURRENT_PROJECT_VERSION", buildNumber))
        (override?.appName ?: appName)?.let { name ->
            add(SettingRewrite("PRODUCT_NAME", name))
            // A project with a source Info.plist does not need these two.
            add(SettingRewrite("INFOPLIST_KEY_CFBundleDisplayName", name, required = false))
            add(SettingRewrite("INFOPLIST_KEY_CFBundleName", name, required = false))
        }
        (override?.bundleId ?: bundleId)?.let { add(SettingRewrite("PRODUCT_BUNDLE_IDENTIFIER", it)) }
        (override?.appIconName ?: appIconName)?.let { add(SettingRewrite("ASSETCATALOG_COMPILER_APPICON_NAME", it)) }
    }

    /** Plans one setting that exists once. The same value in another spelling stays as it is. */
    fun planSetting(rewrite: SettingRewrite, location: PbxSettingLocation) {
        if (location.scalarValue(original) == rewrite.value) return
        replacements += TextReplacement(location.assignmentRange, rewrite.literal)
        changedKeys += rewrite.key
    }

    /** Plans [rewrites] for one configuration: changes what exists and adds the required settings that do not. */
    fun planSettings(rewrites: List<SettingRewrite>, settings: PbxBuildSettings, label: String) {
        val missing = mutableListOf<SettingRewrite>()
        rewrites.forEach { rewrite ->
            val matches = settings.named(rewrite.key)
            when {
                matches.size == 1 -> planSetting(rewrite, matches.single())
                matches.size > 1 -> errors += "$label has ${matches.size} ${rewrite.key} assignments"
                rewrite.required -> missing += rewrite
            }
        }
        if (missing.isEmpty()) return
        replacements += insertionsFor(original, settings, missing.associate { it.key to it.literal })
        changedKeys += missing.map { it.key }
    }

    var selectedTargets = emptyList<String>()
    if (errors.isEmpty() && (settingRewrites(null).isNotEmpty() || configurationOverrides.isNotEmpty())) {
        val scope = analysis.resolveApplicationBuildConfigSpans(targetNames)
        errors += scope.errors
        selectedTargets = scope.targetNames
        if (errors.isEmpty() && configurationOverrides.isNotEmpty()) {
            val present = scope.configurationNames.values.toSet()
            val missing = configurationOverrides.keys.filterNot { it in present }
            if (missing.isNotEmpty()) {
                errors += "selected application target(s) have no build configuration named " +
                    missing.joinToString { "'$it'" } +
                    "; ios { debug { configurations(...) } } must name configurations that exist"
            }
        }
        if (errors.isEmpty()) {
            val located = analysis.locateBuildSettings(scope.spans)
            errors += located.errors
            if (errors.isEmpty()) {
                for ((configSpan, settings) in located.byConfig) {
                    val override = scope.configurationNames[configSpan]?.let(configurationOverrides::get)
                    planSettings(settingRewrites(override), settings, scope.label(configSpan))
                }
            }
        }
    }

    if (locales != null && errors.isEmpty()) {
        val desired = runCatching { canonicalizeLocales(locales) }.getOrElse {
            errors += (it.message ?: "invalid iOS locale list")
            emptyList()
        }
        if (errors.isEmpty() && desired.isNotEmpty()) {
            val (lists, parseErrors) = analysis.locatePbxLists("knownRegions")
            errors += parseErrors
            when (lists.size) {
                0 -> errors += "pbxproj has no structurally valid knownRegions list; locale metadata was not changed"
                1 -> regionReplacement(original, lists.single(), desired)?.let {
                    replacements += it
                    changedKeys += "knownRegions"
                }
                else -> errors += "pbxproj has ${lists.size} knownRegions lists; refusing an ambiguous project-level rewrite"
            }
        }
    }

    if (errors.isNotEmpty()) {
        return PbxprojResult(original, warnings, errors.distinct(), selectedTargets, emptySet())
    }

    // An insertion is an empty range. It sorts before an edit that starts at the same offset.
    val ordered = replacements.sortedWith(compareBy({ it.range.first }, { it.range.last }))
    if (ordered.zipWithNext().any { (a, b) -> a.range.last >= b.range.first }) {
        return PbxprojResult(original, warnings, listOf("internal rewrite plan contained overlapping pbxproj edits"), selectedTargets)
    }
    var updated = original
    ordered.asReversed().forEach { replacement ->
        updated = updated.replaceRange(replacement.range, replacement.text)
    }
    return PbxprojResult(updated, warnings.distinct(), emptyList(), selectedTargets, changedKeys)
}

/** Null when Xcode could read the assignment differently. An escape in the key could spell another key. */
private fun PbxSettingLocation.scalarValue(text: String): String? {
    val value = valueRange ?: return null
    if ('\\' in text.substring(assignmentRange.first, value.first)) return null
    return pbxScalarValue(text.substring(value))
}

private fun insertAt(offset: Int, text: String): TextReplacement = TextReplacement(offset until offset, text)

private fun newlineOf(text: String): String = if ("\r\n" in text) "\r\n" else "\n"

/** The white space before [offset] when nothing else is on its line, or null. */
private fun indentBefore(text: String, offset: Int): String? {
    val lineStart = text.lastIndexOf('\n', offset - 1) + 1
    return text.substring(lineStart, offset).takeIf { indent -> indent.all { it == ' ' || it == '\t' } }
}

/**
 * Adds [literals], by key, to one `buildSettings` dictionary.
 *
 * Xcode sorts these keys, so each one goes before the first key that sorts after it.
 * New lines copy the indentation of their neighbour, and a dictionary on one line stays on one line.
 */
private fun insertionsFor(
    text: String,
    settings: PbxBuildSettings,
    literals: Map<String, String>,
): List<TextReplacement> {
    val newline = newlineOf(text)
    val byNext = literals.keys.sorted().groupBy { key -> settings.assignments.firstOrNull { it.key > key } }
    return byNext.map { (next, keys) ->
        val lines = keys.map(literals::getValue)
        val last = settings.assignments.lastOrNull()
        when {
            next != null -> {
                val start = next.assignmentRange.first
                val separator = indentBefore(text, start)?.let { newline + it } ?: " "
                insertAt(start, lines.joinToString("") { it + separator })
            }
            last != null -> {
                val separator = indentBefore(text, last.assignmentRange.first)?.let { newline + it } ?: " "
                insertAt(last.assignmentRange.last + 1, lines.joinToString("") { separator + it })
            }
            else -> {
                val closeIndent = indentBefore(text, settings.closeBrace)
                val separator = closeIndent?.let { "$newline$it\t" } ?: " "
                val tail = if (settings.closeBrace == settings.openBrace + 1) " " else ""
                insertAt(settings.openBrace + 1, lines.joinToString("") { separator + it } + tail)
            }
        }
    }
}

/** The edit that adds the [desired] regions which [location] lacks, or null when it has them all. */
private fun regionReplacement(text: String, location: PbxListLocation, desired: List<String>): TextReplacement? {
    // Region names compare without case. The spelling already in the file wins.
    val merged = mutableListOf<String>()
    (location.values + "Base" + desired).forEach { region ->
        if (merged.none { it.equals(region, ignoreCase = true) }) merged += region
    }
    val current = text.substring(location.assignmentRange)
    // An escape or an odd spelling may hide another region, so such a list is written again as a whole.
    val unclear = '\\' in current || location.values.any { !PBX_UNQUOTED.matches(it) }
    if (location.values.isEmpty() || unclear) {
        val newline = newlineOf(text)
        val lineStart = text.lastIndexOf('\n', location.assignmentRange.first - 1) + 1
        val baseIndent = text.substring(lineStart, location.assignmentRange.first).takeWhile { it == ' ' || it == '\t' }
        val entryIndent = baseIndent + "\t"
        val replacement = merged.joinToString(
            separator = ",$newline$entryIndent",
            prefix = "knownRegions = ($newline$entryIndent",
            postfix = ",$newline$baseIndent);",
        ) { region -> pbxXcodeLiteral(region) }
        return if (replacement == current) null else TextReplacement(location.assignmentRange, replacement)
    }
    val added = merged.filterNot { region -> location.values.any { it.equals(region, ignoreCase = true) } }
    if (added.isEmpty()) return null
    val lastValue = location.valueRanges.last()
    val separator = indentBefore(text, lastValue.first)?.let { newlineOf(text) + it } ?: " "
    val comma = location.trailingComma
    return if (comma != null) {
        insertAt(comma + 1, added.joinToString("") { separator + pbxXcodeLiteral(it) + "," })
    } else {
        insertAt(lastValue.last + 1, added.joinToString("") { "," + separator + pbxXcodeLiteral(it) })
    }
}

package io.github.yuroyami.kiteconfig.core

@InternalKiteCoreApi
public data class PlistStringEntry(val name: String, val value: String)
@InternalKiteCoreApi
public data class PlistBoolEntry(val name: String, val value: Boolean)

/** A key whose value is an array of strings, such as `CFBundleLocalizations`. */
@InternalKiteCoreApi
public data class PlistArrayEntry(val name: String, val values: List<String>)

@InternalKiteCoreApi
public data class PlistSanitizeResult(
    /** New plist text, or null when nothing changed or the plan failed. */
    val text: String?,
    val inserted: List<String>,
    val overwritten: List<String>,
    val warnings: List<String>,
    val errors: List<String> = emptyList(),
)

/**
 * Plans the managed keys of an XML Info.plist.
 *
 * A key that is missing is added at the end of the root dictionary. A key with another value gets
 * the value of the build script. Everything else in the file stays byte for byte as it is.
 * A malformed dictionary, a duplicate key or unsafe XML gives errors and no text.
 *
 * Binary/OpenStep plists are intentionally rejected by this pure migration path;
 * callers should configure generated plist/build settings instead of converting
 * a user-owned file implicitly.
 */
@InternalKiteCoreApi
public fun sanitizeInfoPlist(
    xml: String,
    stringEntries: List<PlistStringEntry>,
    boolEntries: List<PlistBoolEntry>,
    arrayEntries: List<PlistArrayEntry> = emptyList(),
): PlistSanitizeResult {
    val requested = stringEntries.map { it.name to PlistValue.Text(it.value) } +
        boolEntries.map { it.name to PlistValue.Flag(it.value) } +
        arrayEntries.map { it.name to PlistValue.Texts(it.values) }
    if (requested.isEmpty()) return PlistSanitizeResult(null, emptyList(), emptyList(), emptyList())
    val duplicateRequests = requested.groupingBy { it.first }.eachCount().filterValues { it > 1 }.keys
    if (duplicateRequests.isNotEmpty()) return plistFailure("duplicate requested plist key(s): ${duplicateRequests.joinToString()}")

    val opened = PlistDocument.open(xml)
    val document = opened.document ?: return PlistSanitizeResult(null, emptyList(), emptyList(), emptyList(), opened.errors)
    val inserted = mutableListOf<String>()
    val overwritten = mutableListOf<String>()
    document.setEntries(document.root, requested, inserted, overwritten)
    return plistResult(xml, document, inserted, overwritten, emptyList())
}

/** Gives each of [requested] its value in [dictionary] and records which keys were added and which replaced. */
internal fun PlistDocument.setEntries(
    dictionary: PlistDictionary,
    requested: List<Pair<String, PlistValue>>,
    inserted: MutableList<String>,
    overwritten: MutableList<String>,
    prefix: String = "",
) {
    val missing = requested.filter { (name, value) ->
        val entry = dictionary.entries[name] ?: return@filter true
        if (!entry.value.holds(value)) {
            replaceValue(entry, value)
            overwritten += prefix + name
        }
        false
    }
    append(dictionary, missing)
    inserted += missing.map { prefix + it.first }
}

internal fun PlistElement.holds(value: PlistValue): Boolean = when (value) {
    is PlistValue.Text -> tag == "string" && text == value.value
    is PlistValue.Flag -> tag == value.value.toString()
    is PlistValue.Texts -> tag == "array" && children.all { it.tag == "string" } && children.map { it.text } == value.values
    is PlistValue.Dictionary -> false
}

internal fun plistResult(
    xml: String,
    document: PlistDocument,
    inserted: List<String>,
    overwritten: List<String>,
    warnings: List<String>,
): PlistSanitizeResult {
    val text = document.result().takeIf { it != xml } ?: return PlistSanitizeResult(null, emptyList(), emptyList(), warnings)
    // The edited text goes through the same checks again, so a wrong edit is never written.
    val check = PlistDocument.open(text)
    if (check.errors.isNotEmpty()) return PlistSanitizeResult(null, emptyList(), emptyList(), warnings, check.errors)
    return PlistSanitizeResult(text, inserted, overwritten, warnings)
}

internal fun plistFailure(message: String) =
    PlistSanitizeResult(null, emptyList(), emptyList(), emptyList(), listOf(message))

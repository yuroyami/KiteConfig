package io.github.yuroyami.kiteconfig.core

/**
 * Small, fail-closed OpenStep reader for the subset of `project.pbxproj` needed by
 * the legacy in-place migration task. It tokenizes strings and comments before it
 * follows object references; setting-looking text in either can therefore never be
 * treated as project structure.
 *
 * This is deliberately not advertised as a complete pbxproj parser. Unsupported or
 * ambiguous structure is returned as an error and callers must leave the file
 * untouched. Parse uncertainty never broadens a rewrite.
 */

// Xcode generates 24 hex digits, but it reads any unquoted string as an object id.
// Hand-made projects and other generators use shorter ids and other characters.
private val PBX_ID = PBX_UNQUOTED

private enum class TokenKind { ATOM, STRING, SYMBOL }

private data class Token(
    val kind: TokenKind,
    val value: String,
    val start: Int,
    val endExclusive: Int,
) {
    val range: IntRange get() = start until endExclusive
}

/**
 * True when this token is the punctuation [symbol] itself.
 *
 * A quoted scalar can carry the same text: `PRODUCT_NAME = "}";` lexes to a
 * string whose value is `}`. Comparing only the value let such a value close a
 * dictionary that was never opened, so every structural branch asks this
 * instead.
 */
private fun Token?.isSymbol(symbol: String): Boolean =
    this != null && kind == TokenKind.SYMBOL && value == symbol

private data class LexResult(val tokens: List<Token>, val error: String? = null)

private fun lexPbx(text: String): LexResult {
    val out = ArrayList<Token>()
    var i = 0
    while (i < text.length) {
        when {
            text[i].isWhitespace() -> i++
            text.startsWith("//", i) -> {
                i = text.indexOf('\n', i + 2).let { if (it < 0) text.length else it + 1 }
            }
            text.startsWith("/*", i) -> {
                val close = text.indexOf("*/", i + 2)
                if (close < 0) return LexResult(out, "unterminated /* ... */ comment at offset $i")
                i = close + 2
            }
            text[i] == '"' -> {
                val start = i++
                val value = StringBuilder()
                var closed = false
                while (i < text.length) {
                    when (val c = text[i++]) {
                        '\\' -> {
                            if (i >= text.length) break
                            value.append(text[i++])
                        }
                        '"' -> {
                            closed = true
                            break
                        }
                        else -> value.append(c)
                    }
                }
                if (!closed) return LexResult(out, "unterminated quoted string at offset $start")
                out += Token(TokenKind.STRING, value.toString(), start, i)
            }
            text[i] in "{}()=;," -> {
                out += Token(TokenKind.SYMBOL, text[i].toString(), i, i + 1)
                i++
            }
            else -> {
                val start = i
                while (i < text.length &&
                    !text[i].isWhitespace() &&
                    text[i] !in "{}()=;,\"" &&
                    !text.startsWith("//", i) &&
                    !text.startsWith("/*", i)
                ) {
                    i++
                }
                if (i == start) return LexResult(out, "unsupported token at offset $i")
                out += Token(TokenKind.ATOM, text.substring(start, i), start, i)
            }
        }
    }
    return LexResult(out)
}

private data class Assignment(
    val name: String,
    val tokens: List<Token>,
    val range: IntRange,
)

private data class AssignmentParseResult(
    val assignments: List<Assignment>,
    val errors: List<String>,
)

/** Parse every assignment in one dictionary body (braces excluded), or fail closed. */
private fun parseAssignments(tokens: List<Token>, context: String): AssignmentParseResult {
    val out = ArrayList<Assignment>()
    val errors = mutableListOf<String>()
    var i = 0
    while (i < tokens.size) {
        if (tokens[i].kind == TokenKind.SYMBOL || !tokens.getOrNull(i + 1).isSymbol("=")) {
            errors += "$context contains an unexpected token '${tokens[i].value}' at offset ${tokens[i].start}"
            break
        }
        val start = i
        var j = i + 2
        var braces = 0
        var parens = 0
        var malformed = false
        while (j < tokens.size) {
            val token = tokens[j]
            if (token.kind == TokenKind.SYMBOL) {
                when (token.value) {
                    "{" -> braces++
                    "}" -> if (braces == 0) malformed = true else braces--
                    "(" -> parens++
                    ")" -> if (parens == 0) malformed = true else parens--
                    ";" -> if (braces == 0 && parens == 0) break
                }
            }
            if (malformed) break
            j++
        }
        if (malformed || j >= tokens.size || braces != 0 || parens != 0) {
            errors += "$context has a malformed or unterminated '${tokens[start].value}' assignment"
            break
        }
        val value = tokens.subList(start + 2, j)
        val structurallyValid = when {
            value.size == 1 -> value.single().kind != TokenKind.SYMBOL
            value.firstOrNull().isSymbol("{") && value.lastOrNull().isSymbol("}") -> true
            value.firstOrNull().isSymbol("(") && value.lastOrNull().isSymbol(")") -> true
            else -> false
        }
        if (!structurallyValid) {
            errors += "$context has an invalid value for '${tokens[start].value}'"
            break
        }
        out += Assignment(
            name = tokens[start].value,
            tokens = value,
            range = tokens[start].start..tokens[j].endExclusive - 1,
        )
        i = j + 1
    }
    return AssignmentParseResult(out, errors)
}

private fun Assignment.scalar(): String? = tokens.singleOrNull()?.value

private data class FlatListResult(val values: List<String>, val error: String? = null)

private fun parseFlatList(tokens: List<Token>, context: String, valuePattern: Regex? = null): FlatListResult {
    if (!tokens.firstOrNull().isSymbol("(") || !tokens.lastOrNull().isSymbol(")")) {
        return FlatListResult(emptyList(), "$context is not a list")
    }
    val inner = tokens.drop(1).dropLast(1)
    if (inner.isEmpty()) return FlatListResult(emptyList())
    val values = mutableListOf<String>()
    var expectsValue = true
    inner.forEach { token ->
        if (expectsValue) {
            if (token.kind == TokenKind.SYMBOL || (valuePattern != null && !valuePattern.matches(token.value))) {
                return FlatListResult(emptyList(), "$context contains invalid list token '${token.value}'")
            }
            values += token.value
            expectsValue = false
        } else {
            if (!token.isSymbol(",")) {
                return FlatListResult(emptyList(), "$context is missing a comma before '${token.value}'")
            }
            expectsValue = true
        }
    }
    // A final comma is valid OpenStep syntax; ending with a value is valid too.
    return FlatListResult(values)
}

private data class PbxObject(
    val id: String,
    val span: IntRange,
    val assignments: List<Assignment>,
)

private data class ObjectGraph(
    val objects: Map<String, PbxObject>,
    val rootProjectId: String?,
    val errors: List<String>,
)

private fun objectGraph(text: String): ObjectGraph {
    val lexed = lexPbx(text)
    lexed.error?.let { return ObjectGraph(emptyMap(), null, listOf("pbxproj parse error: $it")) }
    val t = lexed.tokens
    if (t.size < 2 || !t.first().isSymbol("{") || !t.last().isSymbol("}")) {
        return ObjectGraph(emptyMap(), null, listOf("pbxproj root must be exactly one dictionary"))
    }
    var rootDepth = 0
    var rootClose = -1
    t.forEachIndexed { index, token ->
        if (token.kind != TokenKind.SYMBOL) return@forEachIndexed
        when (token.value) {
            "{" -> rootDepth++
            "}" -> {
                rootDepth--
                if (rootDepth == 0 && rootClose < 0) rootClose = index
            }
        }
    }
    if (rootDepth != 0 || rootClose != t.lastIndex) {
        return ObjectGraph(emptyMap(), null, listOf("pbxproj root dictionary is unbalanced or has trailing structure"))
    }

    val rootParsed = parseAssignments(t.subList(1, t.lastIndex), "pbxproj root dictionary")
    if (rootParsed.errors.isNotEmpty()) return ObjectGraph(emptyMap(), null, rootParsed.errors)
    val rootAssignments = rootParsed.assignments
    val objectsAssignments = rootAssignments.filter { it.name == "objects" }
    if (objectsAssignments.size != 1) {
        return ObjectGraph(
            emptyMap(),
            null,
            listOf("pbxproj must contain exactly one direct objects dictionary; found ${objectsAssignments.size}"),
        )
    }
    val objectsTokens = objectsAssignments.single().tokens
    if (!objectsTokens.firstOrNull().isSymbol("{") || !objectsTokens.lastOrNull().isSymbol("}")) {
        return ObjectGraph(emptyMap(), null, listOf("pbxproj objects value is not a dictionary"))
    }
    val rootObjectAssignments = rootAssignments.filter { it.name == "rootObject" }
    val rootProjectId = rootObjectAssignments.singleOrNull()?.scalar()
    if (rootProjectId == null || !PBX_ID.matches(rootProjectId)) {
        return ObjectGraph(emptyMap(), null, listOf("pbxproj must contain exactly one valid direct rootObject reference"))
    }

    val objectBody = objectsTokens.drop(1).dropLast(1)
    val objects = LinkedHashMap<String, PbxObject>()
    val errors = mutableListOf<String>()
    var i = 0
    while (i < objectBody.size) {
        val id = objectBody[i].value
        if (objectBody[i].kind != TokenKind.ATOM || !PBX_ID.matches(id) ||
            !objectBody.getOrNull(i + 1).isSymbol("=") || !objectBody.getOrNull(i + 2).isSymbol("{")
        ) {
            errors += "pbxproj objects dictionary contains malformed entry at offset ${objectBody[i].start}"
            break
        }
        val objectOpen = i + 2
        var depth = 1
        var objectClose = objectOpen + 1
        while (objectClose < objectBody.size && depth > 0) {
            val token = objectBody[objectClose]
            if (token.kind == TokenKind.SYMBOL) {
                when (token.value) {
                    "{" -> depth++
                    "}" -> depth--
                }
            }
            objectClose++
        }
        if (depth != 0) {
            errors += "object $id has an unbalanced body"
            break
        }
        val closeToken = objectClose - 1
        if (!objectBody.getOrNull(objectClose).isSymbol(";")) {
            errors += "object $id is not terminated by a semicolon"
            break
        }
        val parsed = parseAssignments(
            objectBody.subList(objectOpen + 1, closeToken),
            "pbxproj object $id",
        )
        errors += parsed.errors
        val obj = PbxObject(
            id = id,
            span = objectBody[i].start..objectBody[objectClose].endExclusive - 1,
            assignments = parsed.assignments,
        )
        if (objects.put(id, obj) != null) errors += "duplicate pbxproj object id $id"
        i = objectClose + 1
    }
    val projectObjects = objects.values.filter {
        it.assignments.singleOrNull { assignment -> assignment.name == "isa" }?.scalar() == "PBXProject"
    }
    when {
        projectObjects.size != 1 -> errors += "pbxproj must contain exactly one PBXProject object; found ${projectObjects.size}"
        projectObjects.single().id != rootProjectId -> errors +=
            "pbxproj rootObject $rootProjectId does not reference the unique PBXProject ${projectObjects.single().id}"
    }
    return ObjectGraph(objects, rootProjectId, errors)
}

/**
 * Opaque, immutable view of one parsed pbxproj.
 *
 * A rewrite can use this view for target resolution, build-setting lookup, and
 * project metadata without tokenizing or rebuilding the object graph again.
 * The graph types remain private so callers cannot bypass the fail-closed
 * structural checks.
 */
@InternalKiteCoreApi
public class PbxprojAnalysis private constructor(private val graph: ObjectGraph) {
    /** Structural parse/graph errors discovered while creating this immutable analysis. */
    internal fun structuralErrors(): List<String> = graph.errors

    internal fun resolveApplicationBuildConfigSpans(
        requestedTargetNames: Set<String> = emptySet(),
    ): PbxTargetScopeResult = resolveApplicationBuildConfigSpansFromGraph(graph, requestedTargetNames)

    internal fun locateBuildSettings(configSpans: List<IntRange>): PbxSettingsResult =
        locateBuildSettingsFromGraph(graph, configSpans)

    internal fun locatePbxLists(key: String): Pair<List<PbxListLocation>, List<String>> =
        locatePbxListsFromGraph(graph, key)

    internal fun projectBuildConfigSpans(): List<IntRange> = projectBuildConfigSpansFromGraph(graph)

    internal companion object {
        internal fun parse(text: String): PbxprojAnalysis = PbxprojAnalysis(objectGraph(text))
    }
}

internal fun analyzePbxproj(text: String): PbxprojAnalysis = PbxprojAnalysis.parse(text)

internal data class PbxTargetScopeResult(
    val spans: List<IntRange>,
    val targetNames: List<String>,
    val errors: List<String>,
    /** Each selected configuration's `name`, by span. A configuration without one is absent. */
    val configurationNames: Map<IntRange, String> = emptyMap(),
    /** The target each selected configuration belongs to, by span. */
    val owners: Map<IntRange, String> = emptyMap(),
) {
    /** Names one configuration in a message, such as `target 'iosApp', configuration 'Debug'`. */
    fun label(span: IntRange): String =
        "target '${owners[span]}', configuration '${configurationNames[span] ?: "<unnamed>"}'"
}

/**
 * Resolve build configurations for selected application targets.
 *
 * With no [requestedTargetNames], exactly one application target must exist. With
 * names, each requested name must identify exactly one application target. This
 * makes multi-app mutation an explicit choice rather than an accidental fan-out.
 */
internal fun resolveApplicationBuildConfigSpans(
    text: String,
    requestedTargetNames: Set<String> = emptySet(),
): PbxTargetScopeResult = analyzePbxproj(text).resolveApplicationBuildConfigSpans(requestedTargetNames)

private fun resolveApplicationBuildConfigSpansFromGraph(
    graph: ObjectGraph,
    requestedTargetNames: Set<String>,
): PbxTargetScopeResult {
    if (graph.errors.isNotEmpty()) return PbxTargetScopeResult(emptyList(), emptyList(), graph.errors)

    val appTargets = graph.objects.values.filter { obj ->
        obj.assignments.singleOrNull { it.name == "isa" }?.scalar() == "PBXNativeTarget" &&
            obj.assignments.singleOrNull { it.name == "productType" }?.scalar() == "com.apple.product-type.application"
    }
    val named = appTargets.map { obj ->
        obj to (obj.assignments.singleOrNull { it.name == "name" }?.scalar() ?: "<unnamed:${obj.id}>")
    }

    val errors = mutableListOf<String>()
    val selected = if (requestedTargetNames.isEmpty()) {
        when (named.size) {
            0 -> {
                errors += "pbxproj has no application target; no build settings were changed"
                emptyList()
            }
            1 -> named
            else -> {
                errors += "pbxproj has multiple application targets (" +
                    named.joinToString { it.second } +
                    "); name one with ios { xcodeTargets(...) }"
                emptyList()
            }
        }
    } else {
        requestedTargetNames.mapNotNull { requested ->
            val matches = named.filter { it.second == requested }
            when (matches.size) {
                1 -> matches.single()
                0 -> { errors += "selected iOS target '$requested' is not an application target in the pbxproj"; null }
                else -> { errors += "selected iOS target '$requested' is ambiguous (${matches.size} matches)"; null }
            }
        }
    }
    if (errors.isNotEmpty()) return PbxTargetScopeResult(emptyList(), emptyList(), errors)

    val configSpans = mutableListOf<IntRange>()
    val configurationNames = linkedMapOf<IntRange, String>()
    val owners = linkedMapOf<IntRange, String>()
    for ((target, targetName) in selected) {
        val listRefs = target.assignments.filter { it.name == "buildConfigurationList" }
        val listId = listRefs.singleOrNull()?.scalar()
        if (listId == null || !PBX_ID.matches(listId)) {
            errors += "application target '$targetName' does not have exactly one valid buildConfigurationList reference"
            continue
        }
        val list = graph.objects[listId]
        if (list == null || list.assignments.singleOrNull { it.name == "isa" }?.scalar() != "XCConfigurationList") {
            errors += "application target '$targetName' references missing/invalid XCConfigurationList $listId"
            continue
        }
        val configsAssignments = list.assignments.filter { it.name == "buildConfigurations" }
        val value = configsAssignments.singleOrNull()?.tokens
        if (value == null) {
            errors += "application target '$targetName' has an invalid buildConfigurations list"
            continue
        }
        val parsedIds = parseFlatList(value, "application target '$targetName' buildConfigurations", PBX_ID)
        if (parsedIds.error != null) {
            errors += parsedIds.error
            continue
        }
        val ids = parsedIds.values
        if (ids.isEmpty() || ids.size != ids.distinct().size) {
            errors += "application target '$targetName' has an empty or duplicate buildConfigurations list"
            continue
        }
        ids.forEach { id ->
            val config = graph.objects[id]
            if (config == null || config.assignments.singleOrNull { it.name == "isa" }?.scalar() != "XCBuildConfiguration") {
                errors += "application target '$targetName' references missing/invalid XCBuildConfiguration $id"
            } else {
                configSpans += config.span
                owners.putIfAbsent(config.span, targetName)
                config.assignments.singleOrNull { it.name == "name" }?.scalar()?.let { configurationNames[config.span] = it }
            }
        }
    }
    if (errors.isNotEmpty()) return PbxTargetScopeResult(emptyList(), emptyList(), errors)
    return PbxTargetScopeResult(
        configSpans.distinct().sortedBy { it.first },
        selected.map { it.second },
        emptyList(),
        configurationNames,
        owners,
    )
}

/**
 * The PBXProject's own build configurations.
 *
 * Xcode writes most project-wide settings here and lets targets inherit them,
 * so a setting a target never overrides is only readable at this level.
 */
private fun projectBuildConfigSpansFromGraph(graph: ObjectGraph): List<IntRange> {
    if (graph.errors.isNotEmpty()) return emptyList()
    val project = graph.objects[graph.rootProjectId] ?: return emptyList()
    val listId = project.assignments.filter { it.name == "buildConfigurationList" }
        .singleOrNull()?.scalar()
        ?.takeIf(PBX_ID::matches)
        ?: return emptyList()
    val list = graph.objects[listId]?.takeIf {
        it.assignments.singleOrNull { assignment -> assignment.name == "isa" }?.scalar() == "XCConfigurationList"
    } ?: return emptyList()
    val tokens = list.assignments.filter { it.name == "buildConfigurations" }.singleOrNull()?.tokens
        ?: return emptyList()
    val parsed = parseFlatList(tokens, "PBXProject buildConfigurations", PBX_ID)
    if (parsed.error != null) return emptyList()
    return parsed.values.mapNotNull { id ->
        graph.objects[id]
            ?.takeIf { it.assignments.singleOrNull { a -> a.name == "isa" }?.scalar() == "XCBuildConfiguration" }
            ?.span
    }
}

/** [valueRange] covers only the value, when it is one word or quoted string. It is null for a list or dictionary. */
internal data class PbxSettingLocation(val key: String, val assignmentRange: IntRange, val valueRange: IntRange?)

/** One `buildSettings` dictionary: the offsets of its braces and its direct assignments in file order. */
internal data class PbxBuildSettings(
    val openBrace: Int,
    val closeBrace: Int,
    val assignments: List<PbxSettingLocation>,
) {
    fun named(key: String): List<PbxSettingLocation> = assignments.filter { it.key == key }
}

internal data class PbxSettingsResult(
    val byConfig: Map<IntRange, PbxBuildSettings>,
    val errors: List<String>,
)

private fun locateBuildSettingsFromGraph(
    graph: ObjectGraph,
    configSpans: List<IntRange>,
): PbxSettingsResult {
    if (graph.errors.isNotEmpty()) return PbxSettingsResult(emptyMap(), graph.errors)
    val configs = configSpans.mapNotNull { span -> graph.objects.values.singleOrNull { it.span == span } }
    if (configs.size != configSpans.size) return PbxSettingsResult(emptyMap(), listOf("selected build configuration spans could not be resolved exactly"))

    val errors = mutableListOf<String>()
    val result = LinkedHashMap<IntRange, PbxBuildSettings>()
    for (config in configs) {
        val buildSettings = config.assignments.filter { it.name == "buildSettings" }
        val tokens = buildSettings.singleOrNull()?.tokens
        if (tokens == null || !tokens.firstOrNull().isSymbol("{") || !tokens.lastOrNull().isSymbol("}")) {
            errors += "XCBuildConfiguration ${config.id} does not contain exactly one buildSettings dictionary"
            continue
        }
        val parsed = parseAssignments(
            tokens.drop(1).dropLast(1),
            "XCBuildConfiguration ${config.id} buildSettings",
        )
        errors += parsed.errors
        result[config.span] = PbxBuildSettings(
            openBrace = tokens.first().start,
            closeBrace = tokens.last().start,
            assignments = parsed.assignments.map { PbxSettingLocation(it.name, it.range, it.tokens.singleOrNull()?.range) },
        )
    }
    return PbxSettingsResult(result, errors)
}

/** [valueRanges] match [values] by index. [trailingComma] is the offset of a comma after the last value. */
internal data class PbxListLocation(
    val assignmentRange: IntRange,
    val values: List<String>,
    val valueRanges: List<IntRange>,
    val trailingComma: Int?,
)

/** Find one direct list-valued assignment on the root PBXProject object. */
private fun locatePbxListsFromGraph(
    graph: ObjectGraph,
    key: String,
): Pair<List<PbxListLocation>, List<String>> {
    if (graph.errors.isNotEmpty()) return emptyList<PbxListLocation>() to graph.errors
    val project = graph.rootProjectId?.let(graph.objects::get)
        ?: return emptyList<PbxListLocation>() to listOf("pbxproj root PBXProject could not be resolved")
    val assignments = project.assignments.filter { it.name == key }
    if (assignments.size > 1) {
        return emptyList<PbxListLocation>() to listOf(
            "root PBXProject contains ${assignments.size} direct $key assignments",
        )
    }
    val assignment = assignments.singleOrNull() ?: return emptyList<PbxListLocation>() to emptyList()
    val parsed = parseFlatList(assignment.tokens, "root PBXProject $key")
    parsed.error?.let { return emptyList<PbxListLocation>() to listOf(it) }
    val inner = assignment.tokens.drop(1).dropLast(1)
    val location = PbxListLocation(
        assignmentRange = assignment.range,
        values = parsed.values,
        valueRanges = inner.filterNot { it.isSymbol(",") }.map { it.range },
        trailingComma = inner.lastOrNull()?.takeIf { it.isSymbol(",") }?.start,
    )
    return listOf(location) to emptyList()
}

/**
 * The lowest `IPHONEOS_DEPLOYMENT_TARGET` across the selected application
 * target's build configurations, or null when the project does not say.
 *
 * The project already carries this. Asking the reader to restate it in
 * `kiteConfig { }` only creates a second copy that can disagree with the first.
 *
 * The lowest one wins: an icon catalog has to work on the oldest OS the app
 * still ships to, so a Debug configuration on a newer floor proves nothing.
 */
@InternalKiteCoreApi
public fun iosDeploymentTargetFrom(text: String, targets: Set<String> = emptySet()): String? {
    val analysis = analyzePbxproj(text)
    if (analysis.structuralErrors().isNotEmpty()) return null

    fun lowestIn(spans: List<IntRange>): String? {
        if (spans.isEmpty()) return null
        val located = analysis.locateBuildSettings(spans)
        if (located.errors.isNotEmpty()) return null
        return located.byConfig.values
            .mapNotNull { settings -> settings.named(IPHONEOS_DEPLOYMENT_TARGET).singleOrNull() }
            .mapNotNull { location -> deploymentTargetValue(text, location.assignmentRange) }
            .minWithOrNull { left, right -> compareAppleVersions(left, right) }
    }

    // The target wins when it overrides. Otherwise the project level is what
    // Xcode itself would use, which is where most projects declare it.
    return lowestIn(analysis.resolveApplicationBuildConfigSpans(targets).spans)
        ?: lowestIn(analysis.projectBuildConfigSpans())
}

private const val IPHONEOS_DEPLOYMENT_TARGET = "IPHONEOS_DEPLOYMENT_TARGET"

/** Reads the right-hand side of a `KEY = VALUE;` assignment, unquoted. */
private fun deploymentTargetValue(text: String, range: IntRange): String? = text
    .substring(range)
    .substringAfter('=', missingDelimiterValue = "")
    .trim()
    .removeSuffix(";")
    .trim()
    .trim('"')
    .takeIf { it.isNotBlank() && APPLE_VERSION.matches(it) }

private val APPLE_VERSION = Regex("""\d{1,9}(\.\d{1,9}){0,2}""")

/** Component-wise ordering, so 9.0 sorts below 12.0 rather than above it. */
private fun compareAppleVersions(left: String, right: String): Int {
    fun parts(value: String) = value.split('.').map { it.toLongOrNull() ?: 0L }
    val a = parts(left)
    val b = parts(right)
    for (index in 0 until maxOf(a.size, b.size)) {
        val comparison = (a.getOrElse(index) { 0L }).compareTo(b.getOrElse(index) { 0L })
        if (comparison != 0) return comparison
    }
    return 0
}

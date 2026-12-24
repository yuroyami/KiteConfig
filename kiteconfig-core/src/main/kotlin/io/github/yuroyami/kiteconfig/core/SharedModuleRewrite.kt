package io.github.yuroyami.kiteconfig.core

/** Pure helpers for the explicit, one-shot shared-module migration. */

private val POD_LINE = Regex(
    """(?m)^([ \t]*pod[ \t]+)(['"])([^'"\r\n]+)(['"])([ \t]*,[ \t]*(?::path[ \t]*=>|path[ \t]*:)[ \t]*)(['"])(\.\./(?:[^'"\r\n]*/)?)([^/'"\r\n]+)(['"])([ \t]*(?:#[^\r\n]*)?)$"""
)

private data class PodDeclaration(
    val match: MatchResult,
    val name: String,
    val pathTail: String,
) {
    val hasBalancedQuotes: Boolean
        get() = match.groupValues[2] == match.groupValues[4] && match.groupValues[6] == match.groupValues[9]
}

/** A place that still names the old module after a rewrite. [line] counts from 1. */
@InternalKiteCoreApi
public data class ModuleReference(val line: Int, val text: String)

@InternalKiteCoreApi
public data class PodfileRewriteResult(
    val matchingCount: Int,
    val text: String,
    val leftovers: List<ModuleReference> = emptyList(),
)

private fun lineNumber(text: String, offset: Int): Int = text.substring(0, offset).count { it == '\n' } + 1

private fun referenceAt(text: String, offset: Int): ModuleReference {
    val start = text.lastIndexOf('\n', offset - 1) + 1
    val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
    return ModuleReference(lineNumber(text, start), diagnosticSafeText(text.substring(start, end).trim(), 160))
}

private fun podDeclarations(text: String, executableLineStarts: Set<Int>): List<PodDeclaration> =
    POD_LINE.findAll(text)
        .filter { it.range.first in executableLineStarts }
        .map { match -> PodDeclaration(match, match.groupValues[3], match.groupValues[8]) }
        .filter { it.hasBalancedQuotes }
        .toList()

@InternalKiteCoreApi
public fun planPodfileRewrite(text: String, oldName: String, newName: String): PodfileRewriteResult {
    if (!text.contains(oldName, ignoreCase = true)) return PodfileRewriteResult(0, text)
    val executableLineStarts = rubyExecutableLineStarts(text)
    val declarations = podDeclarations(text, executableLineStarts)
    val matching = declarations.filter { it.name == oldName && it.pathTail == oldName }
    var updated = text
    matching.asReversed().forEach { declaration ->
        val match = declaration.match
        val replacement = match.groupValues[1] + match.groupValues[2] + newName + match.groupValues[4] +
            match.groupValues[5] + match.groupValues[6] + match.groupValues[7] + newName +
            match.groupValues[9] + match.groupValues[10]
        updated = updated.replaceRange(match.range, replacement)
    }
    // A replacement changes no line break, so a line keeps its number.
    return PodfileRewriteResult(matching.size, updated, podLeftovers(updated, oldName, newName))
}

private val POD_STATEMENT = Regex("""(?m)^[ \t]*pod\b(?:[^\r\n]*,[ \t]*\r?\n)*[^\r\n]*""")
private val RUBY_STRING = Regex("""(['"])([^'"\r\n]*)\1""")

/** The pod statements that still name the old pod, for example because they have options. */
private fun podLeftovers(text: String, oldName: String, newName: String): List<ModuleReference> {
    val executableLineStarts = rubyExecutableLineStarts(text)
    return POD_STATEMENT.findAll(text)
        .filter { it.range.first in executableLineStarts }
        .filter { statement ->
            RUBY_STRING.findAll(statement.value).any { string ->
                val name = string.groupValues[2].trimEnd('/').substringAfterLast('/')
                name.equals(oldName, ignoreCase = true) && name != newName
            }
        }
        .map { referenceAt(text, it.range.first) }
        .toList()
}

private data class RubyHeredoc(val delimiter: String, val allowsIndent: Boolean)

private data class RubyLiteral(
    val opening: Char?,
    val closing: Char,
    var depth: Int = 1,
    val regex: Boolean = false,
    var inRegexClass: Boolean = false,
)

/**
 * Returns starts of Ruby lines that begin in executable code. Pod declarations
 * are accepted only on those lines, so declaration-looking text in multiline
 * strings, percent literals, regex literals, heredocs, embedded documentation,
 * and the data section is never rewritten. Malformed open regions fail closed.
 */
private fun rubyExecutableLineStarts(text: String): Set<Int> {
    val executable = linkedSetOf<Int>()
    val pendingHeredocs = ArrayDeque<RubyHeredoc>()
    var heredoc: RubyHeredoc? = null
    var literal: RubyLiteral? = null
    var embeddedDocumentation = false
    var dataSection = false
    var lineStart = 0
    var openedAt = 0

    while (lineStart <= text.length) {
        val newline = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val lineEnd = if (newline > lineStart && text[newline - 1] == '\r') newline - 1 else newline
        val line = text.substring(lineStart, lineEnd)
        if (literal == null && heredoc == null && !embeddedDocumentation) openedAt = lineStart

        when {
            dataSection -> Unit
            embeddedDocumentation -> {
                if (line.startsWith("=end") && line.drop(4).all(Char::isWhitespace)) {
                    embeddedDocumentation = false
                }
            }
            heredoc != null -> {
                val active = heredoc
                val candidate = if (active.allowsIndent) line.trimStart() else line
                if (candidate == active.delimiter) heredoc = pendingHeredocs.removeFirstOrNull()
            }
            literal == null && line.startsWith("=begin") && line.drop(6).let { it.isEmpty() || it.first().isWhitespace() } -> {
                embeddedDocumentation = true
            }
            literal == null && line == "__END__" -> dataSection = true
            else -> {
                if (literal == null) executable += lineStart
                literal = scanRubyLine(line, literal, pendingHeredocs)
                if (literal == null && pendingHeredocs.isNotEmpty()) {
                    heredoc = pendingHeredocs.removeFirst()
                }
            }
        }

        if (newline == text.length) break
        lineStart = newline + 1
    }

    require(!embeddedDocumentation) { "line ${lineNumber(text, openedAt)}: Podfile contains an unterminated =begin/=end documentation block" }
    require(literal == null) { "line ${lineNumber(text, openedAt)}: Podfile contains an unterminated quoted or delimited literal" }
    require(heredoc == null && pendingHeredocs.isEmpty()) { "line ${lineNumber(text, openedAt)}: Podfile contains an unterminated heredoc" }
    return executable
}

private fun scanRubyLine(
    line: String,
    initialLiteral: RubyLiteral?,
    pendingHeredocs: ArrayDeque<RubyHeredoc>,
): RubyLiteral? {
    var literal = initialLiteral
    var i = 0
    var lastNonWhitespaceIndex = -1
    var lastWordStart = -1
    var lastWordEnd = -1
    var activeWordStart = -1
    var previousRawCharacterWasWord = false
    val lineLastNonWhitespaceIndex = line.indexOfLast { !it.isWhitespace() }

    fun observeCodeCharacter(index: Int) {
        val character = line[index]
        val isWord = character.isLetterOrDigit() || character == '_'
        when {
            character.isWhitespace() -> previousRawCharacterWasWord = false
            isWord -> {
                if (!previousRawCharacterWasWord) activeWordStart = index
                lastWordStart = activeWordStart
                lastWordEnd = index + 1
                lastNonWhitespaceIndex = index
                previousRawCharacterWasWord = true
            }
            else -> {
                lastWordStart = -1
                lastWordEnd = -1
                activeWordStart = -1
                lastNonWhitespaceIndex = index
                previousRawCharacterWasWord = false
            }
        }
    }

    fun previousWordIsRegexPrefix(): Boolean {
        if (lastWordStart < 0 || lastWordEnd < 0 || lastWordEnd != lastNonWhitespaceIndex + 1) return false
        val length = lastWordEnd - lastWordStart
        return RUBY_REGEX_PREFIX_KEYWORDS.any { keyword ->
            keyword.length == length && line.regionMatches(lastWordStart, keyword, 0, length)
        }
    }

    while (i < line.length) {
        val active = literal
        if (active != null) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length -> i += 2
                active.regex && c == '[' && !active.inRegexClass -> {
                    active.inRegexClass = true
                    i++
                }
                active.regex && c == ']' && active.inRegexClass -> {
                    active.inRegexClass = false
                    i++
                }
                active.regex && active.inRegexClass -> i++
                active.opening != null && c == active.opening -> {
                    active.depth++
                    i++
                }
                c == active.closing -> {
                    active.depth--
                    if (active.depth == 0) observeCodeCharacter(i)
                    i++
                    if (active.depth == 0) literal = null
                }
                else -> i++
            }
            continue
        }

        when (val c = line[i]) {
            '#' -> break
            '\'', '"', '`' -> {
                observeCodeCharacter(i)
                literal = RubyLiteral(null, c)
                i++
            }
            '<' -> {
                val heredocMatch = RUBY_HEREDOC.find(line, i)
                    ?.takeIf { it.range.first == i }
                if (heredocMatch == null) {
                    observeCodeCharacter(i)
                    i++
                } else {
                    val delimiter = heredocMatch.groupValues[3].ifEmpty { heredocMatch.groupValues[4] }
                    pendingHeredocs += RubyHeredoc(
                        delimiter = delimiter,
                        allowsIndent = heredocMatch.groupValues[1].isNotEmpty(),
                    )
                    (i..heredocMatch.range.last).forEach(::observeCodeCharacter)
                    i = heredocMatch.range.last + 1
                }
            }
            '%' -> {
                val typeOffset = if (line.getOrNull(i + 1) in RUBY_PERCENT_TYPES) 1 else 0
                val delimiterIndex = i + 1 + typeOffset
                val opening = line.getOrNull(delimiterIndex)
                if (opening == null || opening.isLetterOrDigit() || opening.isWhitespace()) {
                    observeCodeCharacter(i)
                    i++
                } else {
                    val closing = RUBY_DELIMITER_PAIRS[opening] ?: opening
                    literal = RubyLiteral(opening.takeIf { it in RUBY_DELIMITER_PAIRS }, closing)
                    (i..delimiterIndex).forEach(::observeCodeCharacter)
                    i = delimiterIndex + 1
                }
            }
            '/' -> {
                val previous = line.getOrNull(lastNonWhitespaceIndex)
                if (
                    previous == null || previous in RUBY_REGEX_PREFIXES ||
                    previousWordIsRegexPrefix() || i == lineLastNonWhitespaceIndex
                ) {
                    literal = RubyLiteral(null, '/', regex = true)
                }
                observeCodeCharacter(i)
                i++
            }
            else -> {
                observeCodeCharacter(i)
                i++
            }
        }
    }
    return literal
}

private val RUBY_HEREDOC = Regex("""<<([-~]?)(?:(['\"`])([A-Za-z_][A-Za-z0-9_]*)\2|([A-Za-z_][A-Za-z0-9_]*))""")
private val RUBY_PERCENT_TYPES = setOf('q', 'Q', 'w', 'W', 'i', 'I', 'x', 'r', 's')
private val RUBY_DELIMITER_PAIRS = mapOf('(' to ')', '[' to ']', '{' to '}', '<' to '>')
private val RUBY_REGEX_PREFIXES = "=([{!,:;?~&|+-*%^<>"
private val RUBY_REGEX_PREFIX_KEYWORDS = setOf(
    "and", "case", "do", "elsif", "if", "in", "not", "or", "return", "then",
    "unless", "until", "when", "while", "yield",
)
private val SWIFT_MODULE_IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

@InternalKiteCoreApi
public fun requireSwiftModuleIdentifier(value: String, label: String = "module name") {
    require(value.length <= 255 && SWIFT_MODULE_IDENTIFIER.matches(value)) {
        "$label '${diagnosticSafeText(value, 255)}' is not a valid bounded Swift module identifier"
    }
}

/** The Swift source after the rewrite, and the lines that still name the old module. */
@InternalKiteCoreApi
public data class SwiftRewriteResult(val text: String, val leftovers: List<ModuleReference>)

/**
 * Rewrite exact plain `import OldModule` statements that occur in Swift code.
 *
 * Text inside comments, strings and regex literals is never changed. Another form that names the
 * module, such as an import with an attribute, `canImport` or a qualified type, is reported in
 * [SwiftRewriteResult.leftovers]. A file without any of these forms is not scanned at all.
 */
@InternalKiteCoreApi
public fun planSwiftRewrite(text: String, oldName: String, newName: String): SwiftRewriteResult {
    requireSwiftModuleIdentifier(oldName, "old shared module name")
    requireSwiftModuleIdentifier(newName, "new shared module name")
    val name = Regex.escape(oldName)
    val plainImport = Regex("(?m)^([ \\t]*import[ \\t]+)$name([ \\t]*)$")
    // A variable can have the name of the module, so only a name with a type after it counts.
    val otherForm = Regex(
        "(?m)\\bimport[ \\t]+(?:[a-z]+[ \\t]+)?$name\\b|\\bcanImport[ \\t]*\\([ \\t]*$name\\b|(?<![\\w.])$name\\.[A-Z]",
    )
    if (!plainImport.containsMatchIn(text) && !otherForm.containsMatchIn(text)) {
        return SwiftRewriteResult(text, emptyList())
    }
    val codeMask = swiftCodeMask(text)
    var updated = text
    var updatedMask = codeMask
    plainImport.findAll(codeMask).toList().asReversed().forEach { match ->
        val start = match.range.first + match.groupValues[1].length
        updated = updated.replaceRange(start, start + oldName.length, newName)
        updatedMask = updatedMask.replaceRange(start, start + oldName.length, newName)
    }
    val leftovers = otherForm.findAll(updatedMask).map { referenceAt(updated, it.range.first) }.distinct().toList()
    return SwiftRewriteResult(updated, leftovers)
}

/** A literal, a comment or an interpolation that is open at some point of the scan. */
private sealed class SwiftRegion(val start: Int) {
    class Comment(start: Int, var depth: Int = 1) : SwiftRegion(start)
    class Text(start: Int, hashes: Int, val multiline: Boolean) : SwiftRegion(start) {
        val closing = "\"".repeat(if (multiline) 3 else 1) + "#".repeat(hashes)
        val escape = "\\" + "#".repeat(hashes)
    }
    class Pattern(start: Int, hashes: Int) : SwiftRegion(start) {
        val closing = "/" + "#".repeat(hashes)
    }
    /** The code between the parentheses of a string interpolation. */
    class Interpolation(start: Int, var parentheses: Int = 1) : SwiftRegion(start)
}

/** Same length/newlines as [text]; non-code characters are replaced with spaces. */
private fun swiftCodeMask(text: String): String {
    val mask = text.toCharArray()
    val regions = ArrayDeque<SwiftRegion>()
    var i = 0

    fun hide(count: Int) {
        repeat(count) {
            if (i < text.length) {
                if (mask[i] != '\n' && mask[i] != '\r') mask[i] = ' '
                i++
            }
        }
    }
    fun unterminated(region: SwiftRegion): Nothing {
        val what = when (region) {
            is SwiftRegion.Comment -> "block comment"
            is SwiftRegion.Text -> "string literal"
            is SwiftRegion.Pattern -> "extended regex literal"
            is SwiftRegion.Interpolation -> "string interpolation"
        }
        throw IllegalArgumentException("line ${lineNumber(text, region.start)}: Swift source contains an unterminated $what")
    }

    while (i < text.length) {
        val region = regions.lastOrNull()
        when (region) {
            is SwiftRegion.Comment -> {
                when {
                    text.startsWith("/*", i) -> { region.depth++; hide(2) }
                    text.startsWith("*/", i) -> { region.depth--; hide(2) }
                    else -> hide(1)
                }
                if (region.depth == 0) regions.removeLast()
                continue
            }
            is SwiftRegion.Text -> {
                when {
                    text.startsWith(region.escape + "(", i) -> {
                        regions += SwiftRegion.Interpolation(i)
                        hide(region.escape.length + 1)
                    }
                    // A Swift escape consumes the next character. The first quote in \""" / \#"""#
                    // is escaped and therefore cannot begin the closing delimiter.
                    text.startsWith(region.escape, i) -> hide(region.escape.length + 1)
                    text.startsWith(region.closing, i) -> { hide(region.closing.length); regions.removeLast() }
                    !region.multiline && text[i] == '\n' -> unterminated(region)
                    else -> hide(1)
                }
                continue
            }
            is SwiftRegion.Pattern -> {
                when {
                    text[i] == '\\' -> hide(2)
                    text.startsWith(region.closing, i) -> { hide(region.closing.length); regions.removeLast() }
                    else -> hide(1)
                }
                continue
            }
            else -> Unit
        }

        if (region is SwiftRegion.Interpolation) {
            if (text[i] == '(') region.parentheses++
            if (text[i] == ')' && --region.parentheses == 0) {
                hide(1)
                regions.removeLast()
                continue
            }
        }
        var next = i
        while (next < text.length && text[next] == '#') next++
        val hashes = next - i
        when {
            text.startsWith("//", i) -> while (i < text.length && text[i] != '\n' && text[i] != '\r') hide(1)
            text.startsWith("/*", i) -> { regions += SwiftRegion.Comment(i); hide(2) }
            text.startsWith("\"", next) -> {
                requireBoundedHashes(hashes)
                val multiline = text.startsWith("\"\"\"", next)
                regions += SwiftRegion.Text(i, hashes, multiline)
                hide(hashes + if (multiline) 3 else 1)
            }
            hashes > 0 && text.startsWith("/", next) -> {
                requireBoundedHashes(hashes)
                regions += SwiftRegion.Pattern(i, hashes)
                hide(hashes + 1)
            }
            text[i] == '/' -> bareRegexLength(text, mask, i)?.let(::hide) ?: i++
            else -> i += maxOf(1, hashes)
        }
    }
    regions.lastOrNull()?.let(::unterminated)
    return String(mask)
}

private fun requireBoundedHashes(hashes: Int) = require(hashes <= MAX_SWIFT_EXTENDED_LITERAL_HASHES) {
    "Swift extended literal delimiters with more than $MAX_SWIFT_EXTENDED_LITERAL_HASHES hashes " +
        "are outside this migration parser's bounded grammar"
}

/**
 * The length of the `/regex/` literal at [start], or null when the slash is an operator.
 *
 * Swift has the same question. The slash opens a literal when no value stands before it, the next
 * character is no space, and the line has a closing slash.
 */
private fun bareRegexLength(text: String, mask: CharArray, start: Int): Int? {
    val following = text.getOrNull(start + 1) ?: return null
    if (following.isWhitespace() || following == ')' || following == ',') return null
    var before = start - 1
    while (before >= 0 && (mask[before] == ' ' || mask[before] == '\t')) before--
    val previous = if (before < 0) '\n' else mask[before]
    // A string or a comment is hidden, so its last character is read from the source.
    if (before < start - 1 && text[start - 1].let { it == '"' || it == '#' }) return null
    if (previous.isLetterOrDigit() || previous == '_') {
        var wordStart = before
        while (wordStart > 0 && (mask[wordStart - 1].isLetterOrDigit() || mask[wordStart - 1] == '_')) wordStart--
        if (String(mask, wordStart, before - wordStart + 1) !in SWIFT_REGEX_PREFIX_KEYWORDS) return null
    } else if (previous in ")]}\"`" ) {
        return null
    }
    var i = start + 1
    while (i < text.length && text[i] != '\n' && text[i] != '\r') {
        when (text[i]) {
            '\\' -> i++
            '/' -> return i - start + 1
        }
        i++
    }
    return null
}

private val SWIFT_REGEX_PREFIX_KEYWORDS =
    setOf("await", "case", "else", "if", "in", "is", "return", "throw", "try", "where", "while", "yield")

private const val MAX_SWIFT_EXTENDED_LITERAL_HASHES = 256

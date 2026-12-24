package io.github.yuroyami.kiteconfig.core

import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

private const val MAX_PLIST_BYTES = 4 * 1024 * 1024
private const val ROOT_PATH = "root dictionary"
private val PLIST_VALUE_TAGS = setOf("array", "data", "date", "dict", "false", "integer", "real", "string", "true")

/**
 * An XML reader that resolves no DTD and no external entity.
 *
 * It always comes from the JDK. The plain factory lookup finds Xerces when another plugin
 * brings it, and Xerces refuses these settings.
 */
@InternalKiteCoreApi
public fun hardenedXmlBuilder(namespaceAware: Boolean = false): DocumentBuilder {
    val factory = DocumentBuilderFactory.newDefaultInstance().apply {
        isNamespaceAware = namespaceAware
        isValidating = false
        isXIncludeAware = false
        isExpandEntityReferences = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }
    return factory.newDocumentBuilder().apply {
        setEntityResolver { _, _ -> InputSource(StringReader("")) }
        // The default handler prints to stderr. The exception carries the same text.
        setErrorHandler(DefaultHandler())
    }
}

/** One element with its place in the source text. [content] is null for a tag that closes itself. */
internal class PlistElement(val tag: String, val start: Int) {
    var endExclusive: Int = start
    var content: IntRange? = null
    var text: String = ""
    val children: MutableList<PlistElement> = mutableListOf()
}

/** One key of a dictionary, with its value. */
internal class PlistEntry(val key: PlistElement, val value: PlistElement)

/** The keys of one dictionary in file order. Any entry in [errors] means that nothing may be changed. */
internal class PlistDictionary(
    val element: PlistElement,
    val entries: Map<String, PlistEntry>,
    val errors: List<String>,
)

/** A value to write. The layout comes from its place in the file. */
internal sealed interface PlistValue {
    data class Text(val value: String) : PlistValue
    data class Flag(val value: Boolean) : PlistValue
    data class Texts(val values: List<String>) : PlistValue
    data class Dictionary(val entries: List<Pair<String, PlistValue>>) : PlistValue
}

/**
 * One XML property list that is edited in its original text.
 *
 * The hardened JDK reader checks that the file is well formed. A small scanner then finds the
 * position of each element, so an edit touches only the keys it names. Line ends, comments,
 * entities and every other spelling stay as they are.
 */
internal class PlistDocument private constructor(private val text: String, val root: PlistDictionary) {
    private val edits = mutableListOf<Pair<IntRange, String>>()
    private val newline = if ("\r\n" in text) "\r\n" else "\n"

    /** The source text with every planned edit. */
    fun result(): String {
        var updated = text
        edits.sortedByDescending { it.first.first }.forEach { (range, replacement) ->
            updated = updated.replaceRange(range, replacement)
        }
        return updated
    }

    fun replaceValue(entry: PlistEntry, value: PlistValue) {
        val range = entry.value.start until entry.value.endExclusive
        edits += range to render(value, indentBefore(entry.key.start) ?: indentBefore(entry.value.start))
    }

    /** Adds [entries] after the last key of [dictionary]. A file on one line stays on one line. */
    fun append(dictionary: PlistDictionary, entries: List<Pair<String, PlistValue>>) {
        if (entries.isEmpty()) return
        val element = dictionary.element
        val content = element.content
        val firstKey = dictionary.entries.values.firstOrNull()?.key
        if (firstKey == null) {
            val outer = if ('\n' in text) lineIndent(element.start) else null
            // The keys of the root dictionary are the first level, whatever the indentation of <dict>.
            val inner = outer?.let { if (element === root.element) it + "\t" else it + unitOf(it) }
            val body = entries.joinToString("") { (name, value) -> renderEntry(name, value, inner) } +
                (outer?.let { newline + it } ?: "")
            // A comment in an otherwise empty dictionary stays in front of the new keys.
            val kept = content?.let { text.substring(it).trimEnd() }.orEmpty()
            edits += (element.start until element.endExclusive) to "<dict>$kept$body</dict>"
            return
        }
        var end = content!!.last + 1
        while (text[end - 1].isWhitespace()) end--
        val indent = indentBefore(firstKey.start)
        edits += (end until end) to entries.joinToString("") { (name, value) -> renderEntry(name, value, indent) }
    }

    /** Removes [entry] and the white space before it. */
    fun remove(entry: PlistEntry) {
        var start = entry.key.start
        while (text[start - 1].isWhitespace()) start--
        edits += (start until entry.value.endExclusive) to ""
    }

    private fun renderEntry(name: String, value: PlistValue, indent: String?): String {
        val separator = indent?.let { newline + it }.orEmpty()
        return "$separator<key>${escape(name)}</key>$separator${render(value, indent)}"
    }

    /** [indent] is the indentation of the line that the value starts on, or null for no line breaks. */
    private fun render(value: PlistValue, indent: String?): String = when (value) {
        is PlistValue.Text -> "<string>${escape(value.value)}</string>"
        is PlistValue.Flag -> if (value.value) "<true/>" else "<false/>"
        is PlistValue.Texts -> {
            val inner = indent?.let { newline + it + unitOf(it) }.orEmpty()
            value.values.joinToString("", "<array>", (indent?.let { newline + it }.orEmpty()) + "</array>") {
                "$inner<string>${escape(it)}</string>"
            }
        }
        is PlistValue.Dictionary -> value.entries.joinToString(
            "", "<dict>", (indent?.let { newline + it }.orEmpty()) + "</dict>",
        ) { (name, inner) -> renderEntry(name, inner, indent?.let { it + unitOf(it) }) }
    }

    /** One more level of indentation: a tab, or the spaces that the file already uses. */
    private fun unitOf(indent: String): String {
        val rootIndent = root.entries.values.firstOrNull()?.let { indentBefore(it.key.start) }.orEmpty()
        return when {
            rootIndent.isNotEmpty() && '\t' !in rootIndent -> rootIndent
            indent.isNotEmpty() && '\t' !in indent -> "    "
            else -> "\t"
        }
    }

    /** The white space before [offset] when nothing else is on its line, or null. */
    private fun indentBefore(offset: Int): String? {
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        if (lineStart == 0) return null
        return text.substring(lineStart, offset).takeIf { it.isBlank() }
    }

    private fun lineIndent(offset: Int): String =
        text.substring(text.lastIndexOf('\n', offset - 1) + 1).takeWhile { it == ' ' || it == '\t' }

    /** Either a [document] or the [errors] that explain why the file cannot be edited. */
    class Opened(val document: PlistDocument?, val errors: List<String>)

    companion object {
        fun open(xml: String): Opened {
            fun refuse(message: String) = Opened(null, listOf(message))
            // The first check rejects an oversized ASCII file before an encoded copy is allocated.
            if (xml.length > MAX_PLIST_BYTES || xml.toByteArray(Charsets.UTF_8).size > MAX_PLIST_BYTES) {
                return refuse("Info.plist exceeds the 4 MiB UTF-8 in-place migration limit")
            }
            if (!xml.trimStart().startsWith("<")) {
                return refuse("Info.plist is not an XML property list; binary/OpenStep plists are unsupported by this migration")
            }
            if (containsInternalSubset(xml) || Regex("<!ENTITY\\b", RegexOption.IGNORE_CASE).containsMatchIn(xml)) {
                return refuse("Info.plist contains an internal DTD subset/entity declaration; refusing unsafe XML")
            }
            runCatching { hardenedXmlBuilder().parse(InputSource(StringReader(xml))) }.onFailure {
                return refuse(it.message ?: "Info.plist XML parser setup failed")
            }
            val plist = scanElements(xml)
            if (plist?.tag != "plist") return refuse("Info.plist root element must be <plist>")
            val dict = plist.children.singleOrNull()?.takeIf { it.tag == "dict" }
                ?: return refuse("Info.plist must contain exactly one root <dict>")
            val root = readDictionary(dict, ROOT_PATH)
            return Opened(PlistDocument(xml, root).takeIf { root.errors.isEmpty() }, root.errors)
        }

        /** Reads the keys of [dict]. [path] names the dictionary in a message. */
        fun readDictionary(dict: PlistElement, path: String): PlistDictionary {
            val elements = dict.children
            val entries = LinkedHashMap<String, PlistEntry>()
            val errors = mutableListOf<String>()
            if (elements.size % 2 != 0) errors += "Info.plist $path has an unpaired key/value element"
            var i = 0
            while (i < elements.size) {
                val key = elements[i]
                if (key.tag != "key") {
                    errors += "Info.plist $path expected <key> but found <${key.tag}> at element ${i + 1}"
                    i++
                    continue
                }
                if (key.children.isNotEmpty()) {
                    errors += "Info.plist $path <key> at element ${i + 1} must contain text only"
                }
                // Key text is data, not formatting. Trimming would alias a padded key
                // onto the managed one and change the wrong entry.
                val name = key.text
                if (name.isBlank()) errors += "Info.plist $path contains a blank key"
                val safeName = plistDiagnosticText(name)
                val value = elements.getOrNull(i + 1)
                if (value == null || value.tag == "key") {
                    errors += "Info.plist key '$safeName' has no following value element"
                    i++
                    continue
                }
                when {
                    value.tag !in PLIST_VALUE_TAGS ->
                        errors += "Info.plist key '$safeName' has unsupported <${value.tag}> value"
                    value.tag == "string" && value.children.isNotEmpty() ->
                        errors += "Info.plist key '$safeName' has a <string> value containing nested elements"
                    value.tag in setOf("true", "false") && (value.children.isNotEmpty() || value.text.isNotEmpty()) ->
                        errors += "Info.plist key '$safeName' has a non-empty <${value.tag}> value"
                }
                if (entries.put(name, PlistEntry(key, value)) != null) {
                    errors += if (path == ROOT_PATH) {
                        "Info.plist contains duplicate root key '$safeName'"
                    } else {
                        "Info.plist $path contains duplicate key '$safeName'"
                    }
                }
                i += 2
            }
            return PlistDictionary(dict, entries, errors.distinct())
        }

        private fun escape(value: String): String =
            value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}

/** Keep malformed source content from flooding logs/reports or emitting controls. */
internal fun plistDiagnosticText(value: String, maximumChars: Int = 160): String {
    val abbreviated = if (value.length > maximumChars) value.take(maximumChars) + "…" else value
    return buildString(abbreviated.length) {
        abbreviated.forEach { character ->
            when (character) {
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.isISOControl()) {
                    append("\\u%04X".format(character.code))
                } else {
                    append(character)
                }
            }
        }
    }
}

private fun containsInternalSubset(xml: String): Boolean {
    val start = xml.indexOf("<!DOCTYPE", ignoreCase = true)
    if (start < 0) return false
    var quote: Char? = null
    var i = start + 9
    while (i < xml.length) {
        val c = xml[i]
        if (quote != null) {
            if (c == quote) quote = null
        } else when (c) {
            '\'', '"' -> quote = c
            '[' -> return true
            '>' -> return false
        }
        i++
    }
    return true // unterminated declaration is malformed; fail before parser work
}

/**
 * Finds every element of [xml] with its position and returns the outermost one.
 *
 * The JDK reader has already accepted the text, so tags are balanced and every
 * comment, section and quoted attribute is closed.
 */
private fun scanElements(xml: String): PlistElement? {
    var outermost: PlistElement? = null
    val open = ArrayDeque<PlistElement>()
    val texts = ArrayDeque<StringBuilder>()
    var i = 0
    while (i < xml.length) {
        when {
            xml[i] != '<' -> {
                val end = xml.indexOf('<', i).let { if (it < 0) xml.length else it }
                texts.lastOrNull()?.append(decodeEntities(normalizeLineEnds(xml.substring(i, end))))
                i = end
            }
            xml.startsWith("<!--", i) -> i = xml.indexOf("-->", i + 4) + 3
            xml.startsWith("<![CDATA[", i) -> {
                val end = xml.indexOf("]]>", i)
                texts.lastOrNull()?.append(normalizeLineEnds(xml.substring(i + 9, end)))
                i = end + 3
            }
            xml.startsWith("<?", i) -> i = xml.indexOf("?>", i) + 2
            xml.startsWith("<!", i) -> i = tagEnd(xml, i)
            xml.startsWith("</", i) -> {
                val end = tagEnd(xml, i)
                val element = open.removeLast()
                element.content = element.content!!.first until i
                element.text = texts.removeLast().toString()
                element.endExclusive = end
                i = end
            }
            else -> {
                val end = tagEnd(xml, i)
                val name = xml.substring(i + 1, end).takeWhile { !it.isWhitespace() && it != '/' && it != '>' }
                val element = PlistElement(name, i)
                open.lastOrNull()?.children?.add(element)
                if (outermost == null) outermost = element
                element.endExclusive = end
                if (xml[end - 2] != '/') {
                    element.content = end until end
                    open += element
                    texts += StringBuilder()
                }
                i = end
            }
        }
    }
    return outermost
}

/** The offset after the `>` that closes the tag at [start]. A `>` inside a quoted attribute does not count. */
private fun tagEnd(xml: String, start: Int): Int {
    var quote: Char? = null
    var i = start
    while (true) {
        val c = xml[i++]
        when {
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == '>' -> return i
        }
    }
}

/** An XML reader hands every line end over as one line feed. */
private fun normalizeLineEnds(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

private val XML_ENTITY = Regex("&(#x[0-9A-Fa-f]+|#[0-9]+|[a-z]+);")

private fun decodeEntities(text: String): String {
    if ('&' !in text) return text
    return XML_ENTITY.replace(text) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toInt(16) else name.drop(1).toInt()
                String(Character.toChars(code))
            }
        }
    }
}

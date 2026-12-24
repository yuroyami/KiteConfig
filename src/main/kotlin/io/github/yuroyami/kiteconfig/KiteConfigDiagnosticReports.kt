package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import java.io.File
import java.net.URI
import java.util.Locale

internal object KiteConfigDiagnosticReports {
    fun json(findings: List<KiteConfigDiagnostic>): String = buildString {
        append("{\n  \"schemaVersion\": 1,\n  \"summary\": {")
        KiteConfigDiagnosticSeverity.entries.forEachIndexed { index, severity ->
            if (index > 0) append(',')
            append("\n    \"").append(severity.name).append("\": ")
                .append(findings.count { it.severity == severity })
        }
        append("\n  },\n  \"findings\": [")
        findings.forEachIndexed { index, finding ->
            if (index > 0) append(',')
            append("\n    {\"id\": ").append(jsonString(finding.id))
            append(", \"severity\": ").append(jsonString(finding.severity.name))
            append(", \"title\": ").append(jsonString(finding.title))
            append(", \"detail\": ").append(jsonString(finding.detail))
            finding.remediation?.let { append(", \"remediation\": ").append(jsonString(it)) }
            finding.location?.let { append(", \"location\": ").append(jsonString(it)) }
            finding.expected?.let { append(", \"expected\": ").append(jsonString(it)) }
            finding.actual?.let { append(", \"actual\": ").append(jsonString(it)) }
            append('}')
        }
        append("\n  ]\n}\n")
    }

    /**
     * SARIF 2.1.0. Code scanning shows a result only when it has a location, so a finding without
     * a file of its own points at the first line of [buildFile], the root build script.
     */
    fun sarif(
        findings: List<KiteConfigDiagnostic>,
        projectRoot: File? = null,
        buildFile: File? = null,
    ): String = buildString {
        val rules = findings.distinctBy { it.id }.sortedBy { it.id }
        append("{\n  \"version\": \"2.1.0\",\n  \"\$schema\": ")
        append(jsonString("https://json.schemastore.org/sarif-2.1.0.json"))
        append(",\n  \"runs\": [{\n    \"tool\": {\"driver\": {\"name\": \"kiteconfig\", \"rules\": [")
        rules.forEachIndexed { index, rule ->
            if (index > 0) append(',')
            append("\n      {\"id\": ").append(jsonString(rule.id))
            append(", \"shortDescription\": {\"text\": ").append(jsonString(rule.title)).append('}')
            append('}')
        }
        append("\n    ]}},\n    \"results\": [")
        findings.filter { it.severity == KiteConfigDiagnosticSeverity.WARNING || it.severity == KiteConfigDiagnosticSeverity.ERROR }
            .forEachIndexed { index, finding ->
                if (index > 0) append(',')
                val level = if (finding.severity == KiteConfigDiagnosticSeverity.ERROR) "error" else "warning"
                val message = finding.remediation?.let { "${finding.detail} Fix: $it" } ?: finding.detail
                append("\n      {\"ruleId\": ").append(jsonString(finding.id))
                append(", \"level\": ").append(jsonString(level))
                append(", \"message\": {\"text\": ").append(jsonString(message)).append('}')
                (finding.location ?: buildFile?.path)?.let { location ->
                    append(", \"locations\": [{\"physicalLocation\": {\"artifactLocation\": {\"uri\": ")
                    append(jsonString(sarifArtifactUri(location, projectRoot?.path))).append('}')
                    if (finding.location == null) append(", \"region\": {\"startLine\": 1}")
                    append("}}]")
                }
                append('}')
            }
        append("\n    ]\n  }]\n}\n")
    }
}

private val WINDOWS_DRIVE = Regex("^[A-Za-z]:/")

/**
 * The URI of [location], relative to [projectRoot] when it lies inside.
 *
 * This works on text and not on `Path`, so a Windows path gives the same answer on every system.
 * Windows does not tell upper case from lower case, so a path with a drive letter ignores case.
 */
internal fun sarifArtifactUri(location: String, projectRoot: String?): String {
    val path = normalizedSlashes(location)
    val root = projectRoot?.let(::normalizedSlashes)?.trimEnd('/')
    val windows = WINDOWS_DRIVE.containsMatchIn(path)
    return runCatching {
        when {
            root != null && path.equals(root, ignoreCase = windows) -> "."
            root != null && path.startsWith("$root/", ignoreCase = windows) ->
                URI(null, null, path.substring(root.length + 1), null).toASCIIString()
            windows -> URI("file", "", "/$path", null).toASCIIString()
            path.startsWith("/") -> URI("file", "", path, null).toASCIIString()
            else -> URI(null, null, path, null).toASCIIString()
        }
    }.getOrElse {
        URI(null, null, diagnosticSafeText(path), null).toASCIIString()
    }
}

/** Forward slashes, with `.` and `..` segments resolved. */
private fun normalizedSlashes(path: String): String {
    val slashed = path.replace('\\', '/')
    val kept = ArrayDeque<String>()
    slashed.split('/').forEachIndexed { index, segment ->
        when {
            segment == "." || (segment.isEmpty() && index > 0) -> Unit
            segment == ".." && kept.isNotEmpty() && kept.last() != ".." && kept.last().isNotEmpty() -> kept.removeLast()
            else -> kept.addLast(segment)
        }
    }
    return kept.joinToString("/")
}

private fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    value.forEach { character ->
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (
                character.code < 0x20 || character.code in 0xD800..0xDFFF ||
                character == '\u2028' || character == '\u2029'
            ) {
                append("\\u").append(character.code.toString(16).padStart(4, '0').lowercase(Locale.ROOT))
            } else {
                append(character)
            }
        }
    }
    append('"')
}

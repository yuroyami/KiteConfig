package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.diagnosticSafeText
import org.gradle.api.DefaultTask
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Shared, read-only input wiring and resilient evaluation engine for the human
 * doctor and strict machine-readable check tasks. Filesystem, provider, and
 * parser failures become stable ERROR findings instead of escaping evaluation;
 * each concrete task decides whether those findings gate the build.
 */
@DisableCachingByDefault(
    because = "Reads mutable source-tree state; concrete diagnostic tasks must report the current checkout.",
)
internal abstract class KiteConfigDiagnosticTaskBase : DefaultTask() {

    init {
        group = "kiteconfig"
        outputs.upToDateWhen { false }
        colorEnabled.convention(false)
    }

    /** Presentation only, so it never affects up-to-date checks. */
    @get:Internal abstract val colorEnabled: Property<Boolean>

    /** Every value the checks read, resolved in one place. See [resolveDiagnosticInputs]. */
    @get:Internal abstract val diagnosticInputs: Property<KiteConfigDiagnosticInputs>

    internal fun diagnosticFindings(): List<KiteConfigDiagnostic> {
        val resolved = diagnosticInputs.get()
        val evaluated = runCatching { KiteConfigDiagnosticEngine.evaluate(resolved.context) }.getOrElse { failure ->
            listOf(
                KiteConfigDiagnostic(
                    "KTCNFG999",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Diagnostic engine",
                    "Unexpected diagnostic failure: ${diagnosticExceptionSummary(failure)}",
                    "Report this as a kiteconfig bug with --stacktrace output.",
                ),
            )
        }
        return resolved.resolutionFindings + evaluated
    }
}

/**
 * Resilient human-readable setup diagnostic. Every supported check is attempted
 * and reported with a stable ID. This task never fails merely because findings
 * contain errors; use [KiteConfigCheckTask] for CI enforcement.
 *
 * ## The four read-only tasks
 *
 * | Task | Answers | Fails the build |
 * |---|---|---|
 * | `kiteVerify` | which values did KiteConfig resolve? | no |
 * | `kiteDoctor` | what is wrong with my setup? | no |
 * | `kiteCheck` | the same, for CI | yes, on ERROR findings |
 * | `kitePlan` | what would the mutation tasks write? | no |
 *
 * None of the four writes to your source tree, and none of them needs `dryRun`.
 * Colour needs `--console=rich` or `-Pkiteconfig.color=true`, because the Gradle daemon
 * cannot tell whether a terminal is attached. `NO_COLOR` and `TERM=dumb` turn it off.
 */
@DisableCachingByDefault(because = "Reads mutable source-tree state and always reports current diagnostics.")
internal abstract class KiteConfigDoctorTask : KiteConfigDiagnosticTaskBase() {

    init {
        description = "Diagnose kiteconfig end-to-end without modifying files or failing on findings."
    }

    @TaskAction
    fun diagnose() {
        val findings = diagnosticFindings()
        logger.lifecycle(
            renderDiagnosticConsole(
                "Doctor report",
                findings,
                KiteConfigConsole(colorEnabled.getOrElse(false)),
            ),
        )
    }
}

internal fun renderDiagnosticConsole(
    heading: String,
    findings: List<KiteConfigDiagnostic>,
    console: KiteConfigConsole = KiteConfigConsole(colored = false),
): String = buildString {
    appendLine(console.paint("[kiteConfig] $heading", KiteConfigStyle.HEADING))
    findings.forEach { finding ->
        val (status, style) = when (finding.severity) {
            KiteConfigDiagnosticSeverity.PASS -> "PASS" to KiteConfigStyle.PASS
            KiteConfigDiagnosticSeverity.SKIPPED -> "SKIP" to KiteConfigStyle.SKIP
            KiteConfigDiagnosticSeverity.WARNING -> "WARN" to KiteConfigStyle.WARN
            KiteConfigDiagnosticSeverity.ERROR -> "FAIL" to KiteConfigStyle.FAIL
        }
        // One span for the whole line: a reset between the tag and the id would
        // break both grep and a consumer asserting on "[FAIL] KTCNFG021".
        val line = buildString {
            append("  [").append(status).append("] ")
            append(diagnosticSafeText(finding.id)).append(' ')
            append(diagnosticSafeText(finding.title)).append(": ")
            append(diagnosticSafeText(finding.detail))
        }
        appendLine(console.paint(line, style))
        finding.remediation?.let {
            appendLine(console.paint("         Fix: " + diagnosticSafeText(it), KiteConfigStyle.MUTED))
        }
    }
    val errors = findings.count { it.severity == KiteConfigDiagnosticSeverity.ERROR }
    val warnings = findings.count { it.severity == KiteConfigDiagnosticSeverity.WARNING }
    val summary = "  Summary: $errors error(s), $warnings warning(s), ${findings.size} total finding(s)."
    val summaryStyle = when {
        errors > 0 -> KiteConfigStyle.FAIL
        warnings > 0 -> KiteConfigStyle.WARN
        else -> KiteConfigStyle.PASS
    }
    append(console.paint(summary, summaryStyle))
}

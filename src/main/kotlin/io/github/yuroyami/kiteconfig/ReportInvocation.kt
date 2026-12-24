package io.github.yuroyami.kiteconfig

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task

/** The read-only tasks that report a broken model instead of failing on it. */
internal val REPORT_TASKS: Set<String> = setOf("kiteVerify", "kiteDoctor", "kiteCheck", "kitePlan")

/** Options of the report tasks that take a value, which the command line may give as a separate word. */
internal val REPORT_OPTIONS_WITH_VALUE: Set<String> = setOf("--format")

/**
 * Whether this build only runs the report tasks.
 *
 * Such a run leaves out the validation and most of the wiring, so the task can report
 * a broken model. A build that makes something must never run that way.
 *
 * The answer comes from the words on the command line. Task dependencies are not known
 * while projects are configured: to read them realizes tasks and resolves configurations
 * that the build scripts still have to change, and later scripts can add more.
 *
 * A task of your own that only depends on report tasks counts as a normal build. When the
 * model is broken, [hold] keeps the failure until the task graph is known. The build then
 * continues if the graph holds report tasks only, and otherwise fails with that failure.
 */
internal class ReportInvocation(private val root: Project) {

    private val requested: List<String> =
        requestedTaskNames(root.gradle.startParameter.taskNames)

    private var answeredYes = false
    private var heldFailure: Throwable? = null
    private var graphChecked = false

    init {
        root.gradle.taskGraph.whenReady { checkGraph(allTasks) }
    }

    /** True when the model must not stop this build, because a report task will name the problem. */
    val active: Boolean
        get() {
            if (heldFailure != null) return true
            val yes = requested.isNotEmpty() && requested.all { rootTaskName(it) in REPORT_TASKS }
            if (yes) answeredYes = true
            return yes
        }

    /**
     * Keeps [failure] for later when the requested tasks could be aliases of the report
     * tasks. Returns false when the caller has to throw it now.
     */
    fun hold(failure: Throwable): Boolean {
        if (heldFailure != null) return true
        if (graphChecked || !requestsOnlyPossibleAliases()) return false
        heldFailure = failure
        root.logger.warn(
            "[kiteConfig] The configuration is not valid: ${failure.message}\n" +
                "The build continues only if it runs nothing but the KiteConfig report tasks.",
        )
        return true
    }

    /** Runs [action] when every project is evaluated, and keeps its failure if [hold] accepts it. */
    fun onProjectsEvaluated(action: () -> Unit) {
        root.gradle.projectsEvaluated {
            try {
                action()
            } catch (failure: Exception) {
                if (!hold(failure)) throw failure
            }
        }
    }

    private fun checkGraph(tasks: List<Task>) {
        graphChecked = true
        // A task without actions only groups other tasks, so it makes nothing.
        val others = tasks.filter { !isReportTask(it) && it.actions.isNotEmpty() }
        heldFailure?.let { failure ->
            if (others.isNotEmpty() || tasks.none(::isReportTask)) throw failure
            return
        }
        if (answeredYes && others.isNotEmpty()) {
            throw GradleException(
                "[kiteConfig] ${requested.joinToString()} also runs other tasks here " +
                    "(${others.take(MAX_LISTED).joinToString { it.path }}). A build that names only KiteConfig " +
                    "report tasks does not apply the kiteConfig { } values, so those tasks would use wrong ones. " +
                    "Remove the dependency from the report task, or name the other tasks on the command line too.",
            )
        }
    }

    private fun isReportTask(task: Task): Boolean =
        task is KiteConfigDiagnosticTaskBase || task is KiteConfigVerifyTask || task is KiteConfigPlanTask

    /**
     * True when each requested name is a report task or a plain root task. The schema gives
     * the type of a task without realizing it.
     */
    private fun requestsOnlyPossibleAliases(): Boolean {
        val plainTasks = root.tasks.collectionSchema.elements
            .filter { it.publicType.concreteClass == DefaultTask::class.java || it.publicType.concreteClass == Task::class.java }
            .mapTo(mutableSetOf()) { it.name }
        return requested.isNotEmpty() && requested.all { name ->
            rootTaskName(name)?.let { it in REPORT_TASKS || it in plainTasks } == true
        }
    }

    /** The root task that [request] names, exactly or as an abbreviation. Null when no single task fits. */
    private fun rootTaskName(request: String): String? {
        val name = request.removePrefix(":")
        if (name.isEmpty() || ':' in name) return null
        return matchTaskName(name, root.tasks.names + REPORT_TASKS)
    }

    private companion object {
        private const val MAX_LISTED = 5
    }
}

/** The task names in the arguments of a build, without the options and the values of the options. */
internal fun requestedTaskNames(arguments: List<String>): List<String> = buildList {
    var isValue = false
    arguments.forEach { argument ->
        when {
            isValue -> isValue = false
            argument.startsWith("--") -> isValue = argument in REPORT_OPTIONS_WITH_VALUE
            else -> add(argument)
        }
    }
}

/**
 * Finds the one name in [names] that Gradle would run for [request], such as `kDoc` for
 * `kiteDoctor`. An exact name wins. Null when nothing or more than one name matches.
 */
internal fun matchTaskName(request: String, names: Set<String>): String? {
    if (request in names) return request
    // Each capital letter starts a new word, and each word may be cut short.
    val pattern = request.withIndex().joinToString("", postfix = ".*") { (index, char) ->
        (if (index > 0 && char.isUpperCase()) "[\\p{Ll}\\d]*" else "") + Regex.escape(char.toString())
    }
    val matches = names.filter(Regex(pattern)::matches)
        .ifEmpty { names.filter(Regex(pattern, RegexOption.IGNORE_CASE)::matches) }
    return matches.singleOrNull()
}

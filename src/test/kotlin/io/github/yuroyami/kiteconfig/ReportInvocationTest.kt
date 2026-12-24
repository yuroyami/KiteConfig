package io.github.yuroyami.kiteconfig

import org.gradle.api.tasks.options.Option
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A report task runs on a broken model. Every other build is fully configured or fails, and
 * the plugin finds out which one it is without realizing a task.
 */
class ReportInvocationTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        File(projectDir, path).also { it.parentFile.mkdirs() }.writeText(content.trimIndent())
    }

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")

    private val repositories = """
        dependencyResolutionManagement { repositories { mavenCentral() } }
        rootProject.name = "fixture"
    """.trimIndent()

    private val identity = """
        appName = "Demo"
        version = "1.0.0"
        appId = "com.example.demo"
    """.trimIndent()

    /** The major version in the header of a class file: 61 is Java 17. */
    private fun classFileVersion(path: String): Int =
        File(projectDir, path).readBytes().let { (it[6].toInt() and 0xFF shl 8) or (it[7].toInt() and 0xFF) }

    @Test
    fun `the option words of a report task are not task names`() {
        assertEquals(listOf("kiteCheck"), requestedTaskNames(listOf("kiteCheck", "--format=SARIF")))
        assertEquals(listOf("kiteCheck"), requestedTaskNames(listOf("kiteCheck", "--format", "SARIF")))
        assertEquals(
            listOf("kiteCheck", "assemble"),
            requestedTaskNames(listOf("kiteCheck", "--fail-on-warnings", "--rerun", "assemble")),
        )
    }

    /** A new option with a value has to join the list, or its value reads as a task name. */
    @Test
    fun `every report option with a value is known`() {
        val withValue = listOf(KiteConfigCheckTask::class.java, KiteConfigDoctorTask::class.java,
            KiteConfigVerifyTask::class.java, KiteConfigPlanTask::class.java)
            .flatMap { it.methods.toList() }
            .filter { it.isAnnotationPresent(Option::class.java) }
            .filterNot { "java.lang.Boolean" in it.genericReturnType.typeName }
            .mapTo(mutableSetOf()) { "--" + it.getAnnotation(Option::class.java).option }

        assertEquals(REPORT_OPTIONS_WITH_VALUE, withValue)
    }

    @Test
    fun `an abbreviated task name resolves like Gradle resolves it`() {
        val names = setOf("kiteDoctor", "kiteCheck", "kiteApply", "kiteApplyIos", "help")
        assertEquals("kiteDoctor", matchTaskName("kiteDoc", names))
        assertEquals("kiteDoctor", matchTaskName("kD", names))
        assertEquals("kiteApply", matchTaskName("kiteApply", names))
        assertEquals("kiteCheck", matchTaskName("kitec", names))
        assertEquals(null, matchTaskName("kA", names))
        assertEquals(null, matchTaskName("assemble", names))
    }

    @Test
    fun `a report task with options still reports a broken model`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { appName = "Demo"; appId = "x"; version = "banana"; jvm { target = 5 } }
            """,
        )
        val reports = File(projectDir, "build/reports/kiteconfig")
        val cases = listOf(
            listOf("--format=SARIF") to "diagnostics.sarif",
            listOf("--format", "SARIF") to "diagnostics.sarif",
            listOf("--fail-on-warnings") to "diagnostics.json",
            listOf("--rerun") to "diagnostics.json",
        )
        cases.forEach { (options, report) ->
            reports.deleteRecursively()
            val result = runner("kiteCheck", *options.toTypedArray()).buildAndFail()
            val file = reports.resolve(report)
            assertTrue(file.isFile, "$options\n${result.output}")
            assertTrue("KTCNFG100" in file.readText(), "$options\n${file.readText()}")
        }
    }

    @Test
    fun `a Kotlin JVM root project compiles`() {
        write("settings.gradle.kts", repositories)
        write(
            "build.gradle.kts",
            """
            plugins {
                id("io.github.yuroyami.kiteconfig")
                id("org.jetbrains.kotlin.jvm")
            }
            kiteConfig {
                $identity
                jvm { target = 17 }
            }
            kotlin { jvmToolchain(21) }
            """,
        )
        write("src/main/kotlin/Demo.kt", "class Demo")

        runner("compileTestKotlin", "compileKotlin").build()

        assertEquals(61, classFileVersion("build/classes/kotlin/main/Demo.class"))
    }

    @Test
    fun `a Kotlin Multiplatform root project compiles`() {
        write("settings.gradle.kts", repositories)
        write(
            "build.gradle.kts",
            """
            plugins {
                id("io.github.yuroyami.kiteconfig")
                id("org.jetbrains.kotlin.multiplatform")
            }
            kiteConfig { $identity }
            kotlin { jvm() }
            """,
        )
        write("src/commonMain/kotlin/Demo.kt", "class Demo")

        runner("compileKotlinJvm").build()

        assertTrue(File(projectDir, "build/classes/kotlin/jvm/main/Demo.class").isFile)
    }

    private fun writeAggregateFixture(root: String, module: String = "") {
        write("settings.gradle.kts", "$repositories\ninclude(\":lib\")")
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                $identity
                jvm { target = 17 }
            }
            """.trimIndent() + "\n" + root,
        )
        write(
            "lib/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.jvm") }
            kotlin { jvmToolchain(21) }
            tasks.register<Zip>("dist") { from(tasks.named("compileKotlin")) }
            """.trimIndent() + "\n" + module,
        )
        write("lib/src/main/kotlin/Demo.kt", "class Demo")
    }

    @Test
    fun `an aggregate root task that collects module tasks leaves the modules alone`() {
        writeAggregateFixture(
            "tasks.register(\"testAll\") { dependsOn(subprojects.map { p -> p.tasks.matching { it.name == \"test\" } }) }",
        )

        runner("testAll").build()

        assertEquals(61, classFileVersion("lib/build/classes/kotlin/main/Demo.class"))
    }

    @Test
    fun `an alias that also builds an artifact applies every value`() {
        writeAggregateFixture(
            root = """
                tasks.register("ci") {
                    dependsOn("kiteVerify")
                    dependsOn(subprojects.map { p -> p.tasks.matching { it.name == "dist" } })
                }
                tasks.register("late") { dependsOn("kiteVerify") }
            """.trimIndent(),
            module = "rootProject.tasks.named(\"late\") { dependsOn(tasks.named(\"classes\")) }",
        )

        listOf("ci", "late").forEach { alias ->
            File(projectDir, "lib/build").deleteRecursively()
            runner(alias).build()
            assertEquals(61, classFileVersion("lib/build/classes/kotlin/main/Demo.class"), alias)
        }
    }

    @Test
    fun `an alias that also builds an artifact fails on a broken model`() {
        writeAggregateFixture(
            """
            kiteConfig { ios { xcodeTargets("A", "A") } }
            tasks.register("ci") {
                dependsOn("kiteVerify")
                dependsOn(subprojects.map { p -> p.tasks.matching { it.name == "dist" } })
            }
            tasks.register("reports") { dependsOn("kiteVerify") }
            """.trimIndent(),
        )

        val failure = runner("ci").buildAndFail()
        assertTrue("must contain unique, non-blank names" in failure.output, failure.output)
        assertFalse(File(projectDir, "lib/build/classes").exists(), "the broken build compiled the module")

        val reports = runner("reports").build()
        assertTrue("Resolved single source of truth" in reports.output, reports.output)
    }

    /** The report run skips the wiring, so no other task may join it. */
    @Test
    fun `a report task that depends on a module task is refused`() {
        writeAggregateFixture("tasks.named(\"kiteVerify\") { dependsOn(\":lib:compileKotlin\") }")

        val failure = runner("kiteVerify").buildAndFail()

        assertTrue(":lib:compileKotlin" in failure.output, failure.output)
        assertFalse(File(projectDir, "lib/build/classes").exists(), failure.output)
        runner("kiteVerify", ":lib:compileKotlin").build()
        assertEquals(61, classFileVersion("lib/build/classes/kotlin/main/Demo.class"))
    }
}

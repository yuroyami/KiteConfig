package io.github.yuroyami.kiteconfig

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** What the plugin does depends on what the build holds, and that is known at different moments. */
class WiringTimingTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        File(projectDir, path).also { it.parentFile.mkdirs() }.writeText(content.trimIndent())
    }

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")

    private fun writeArt() {
        File(projectDir, "art").mkdirs()
        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "PNG", File(projectDir, "art/logo.png"))
    }

    private val logo = "logo { foreground = file(\"art/logo.png\"); background = color(\"#102A43\") }"

    private fun settings(includes: String = "") = write(
        "settings.gradle.kts",
        """
        dependencyResolutionManagement { repositories { mavenCentral() } }
        rootProject.name = "fixture"
        $includes
        """,
    )

    // ---- automatic application

    @Test
    fun `automatic application works for a task that exists before the kiteConfig block`() {
        writeArt()
        settings()
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            tasks.register("preBuild").get()
            tasks.register("prepareKotlinIdeaImport").get()
            kiteConfig {
                autoApply = true
                modules { androidAppDirectory = file("androidApp") }
                $logo
            }
            """,
        )

        val result = runner("preBuild", "--configuration-cache").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":kiteInternalAndroidLogo")?.outcome, result.output)
        assertEquals(null, result.task(":kiteApplyIos"), result.output)
        val dryRun = runner("prepareKotlinIdeaImport", "--dry-run").build()
        assertTrue(":kiteApplyIos SKIPPED" in dryRun.output, dryRun.output)
    }

    @Test
    fun `no task is added without automatic application`() {
        settings()
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            tasks.register("preBuild")
            """,
        )
        val result = runner("preBuild").build()
        assertEquals(listOf(":preBuild"), result.tasks.map { it.path })
    }

    // ---- platforms the project does not have

    @Test
    fun `a project without iOS gets no iosApp folder`() {
        writeArt()
        settings()
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory = file("androidApp") }
                $logo
            }
            """,
        )

        val result = runner("kiteApply").build()
        assertTrue("iOS icon skipped" in result.output, result.output)
        assertFalse(File(projectDir, "iosApp").exists())
        assertTrue(File(projectDir, "androidApp/src/main/res/mipmap-hdpi").isDirectory)
        val plan = runner("kitePlan").build()
        assertFalse("install the Apple AppIcon assets" in plan.output, plan.output)
    }

    @Test
    fun `a project without an Android application is applied without it`() {
        writeArt()
        settings()
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { ios { appIconDirectory = file("apple/Icons.xcassets/AppIcon.appiconset") }; $logo }
            """,
        )

        val result = runner("kiteApply").build()
        assertTrue("Android icon skipped" in result.output, result.output)
        assertEquals(TaskOutcome.SKIPPED, result.task(":kiteInternalAndroidLogo")?.outcome)
        // The path was named by hand, so its folder does not have to exist.
        assertTrue(File(projectDir, "apple/Icons.xcassets/AppIcon.appiconset/AppIcon-1024.png").isFile)
    }

    // ---- several Kotlin Multiplatform modules

    @Test
    fun `locales that no module was read for are reported`() {
        settings("include(\":a\", \":b\")")
        fun build(model: String) = write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig { appName = "A"; $model }
            """,
        )
        listOf("a", "b").forEach { write("$it/build.gradle.kts", "plugins { id(\"org.jetbrains.kotlin.multiplatform\") }\nkotlin { jvm() }") }
        write("b/src/commonMain/composeResources/values-fr/strings.xml", "<resources/>")

        build("")
        val warned = runner("help").build().output
        assertTrue("No locales were detected: 2 modules" in warned && "modules { shared = \":b\" }" in warned, warned)

        build("modules { shared = \":b\" }")
        assertFalse("No locales were detected" in runner("help").build().output)
        build("locales { tags = emptyList<String>() }")
        assertFalse("No locales were detected" in runner("help").build().output)
    }

    // ---- configure on demand

    private fun writeGeneratedConfigFixture(modules: String) {
        settings("include(\":shared\", \":app\", \":other\")")
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("org.jetbrains.kotlin.jvm") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                version = providers.gradleProperty("v").get()
                $modules
                buildConfig { enabled = true; packageName = "demo"; includeIdentity = true }
                appName = "Demo"
                appId = "com.example.demo"
            }
            """,
        )
        write("shared/build.gradle.kts", "plugins { id(\"org.jetbrains.kotlin.multiplatform\") }\nkotlin { jvm() }")
        write("other/build.gradle.kts", "")
        write(
            "app/build.gradle.kts",
            "plugins { id(\"org.jetbrains.kotlin.jvm\") }\ndependencies { implementation(project(\":shared\")) }",
        )
        write("app/src/main/kotlin/Main.kt", "val generated = demo.KiteBuildConfig")
    }

    @Test
    fun `the generated config is current with configure on demand`() {
        writeGeneratedConfigFixture("modules { shared = \":shared\" }")
        fun generated() = File(projectDir, "shared/build/generated/kiteconfig").walkTopDown()
            .single { it.extension == "kt" }.readText()

        runner(":app:compileKotlin", "--configure-on-demand", "-Pv=1.0.0").build()
        assertTrue("\"1.0.0\"" in generated(), generated())
        runner(":app:compileKotlin", "--configure-on-demand", "-Pv=2.0.0").build()
        assertTrue("\"2.0.0\"" in generated(), generated())

        // A module that the request leaves out is not called a module without the plugin.
        runner(":other:help", "--configure-on-demand", "-Pv=2.0.0").build()
    }

    @Test
    fun `configure on demand asks for the shared module by name`() {
        writeGeneratedConfigFixture("")
        val failure = runner(":app:compileKotlin", "--configure-on-demand", "-Pv=1.0.0").buildAndFail()
        assertTrue("Name it with modules { shared = \":shared\" }" in failure.output, failure.output)
        runner(":app:compileKotlin", "-Pv=1.0.0").build()
    }

    // ---- replaced declarations

    @Test
    fun `a replaced jvmTarget is reported and a default is not`() {
        settings("include(\":own\", \":plain\", \":chained\")")
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig { jvm { target = 17 } }
            """,
        )
        write(
            "own/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.jvm") }
            kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 } }
            """,
        )
        write("plain/build.gradle.kts", "plugins { id(\"org.jetbrains.kotlin.jvm\") }")
        write(
            "chained/build.gradle.kts",
            "plugins { id(\"org.jetbrains.kotlin.jvm\") }\njava { toolchain { languageVersion = JavaLanguageVersion.of(21) } }",
        )

        val output = runner("help").build().output
        assertTrue(
            ":own declares values the single source of truth replaces: kotlin jvmTarget 11 -> 17." in output,
            output,
        )
        assertFalse(":plain declares values" in output, output)
        assertFalse(":chained declares values" in output, output)
    }
}

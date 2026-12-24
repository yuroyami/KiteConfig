package io.github.yuroyami.kiteconfig

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Doctor coverage for the splash prerequisites: the app theme and the manifest it is declared in. */
class SplashDoctorFunctionalTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        file.writeText(content)
    }

    private fun run(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")
        .build()

    @Test
    fun `doctor flags a missing theme corner, then a manifest theme the overlay replaces`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "androidApp/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application/></manifest>",
        )
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory = file("androidApp") }
                logo { background.set(color("#102A43")) }
                splash { enabled = true }
            }
            """.trimIndent(),
        )

        val missingTheme = run("kiteDoctor")
        assertTrue(missingTheme.output.contains("[FAIL] KTCNFG091"), missingTheme.output)

        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory = file("androidApp") }
                logo { background.set(color("#102A43")) }
                splash { enabled = true }
                android { splash { theme.set("AppTheme") } }
            }
            """.trimIndent(),
        )

        // Nothing left for the reader to add: the overlay carries the theme.
        val bareManifest = run("kiteDoctor")
        assertTrue(bareManifest.output.contains("[PASS] KTCNFG092"), bareManifest.output)

        write(
            "androidApp/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<application android:theme=\"@style/Theme.HandWritten\"/></manifest>",
        )

        val overridden = run("kiteDoctor")
        assertTrue(overridden.output.contains("[WARN] KTCNFG092"), overridden.output)
        assertTrue(overridden.output.contains("@style/Theme.HandWritten"), overridden.output)

        write(
            "androidApp/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<application android:theme=\"\${kiteSplashTheme}\"/></manifest>",
        )

        val healthy = run("kiteDoctor")
        assertTrue(healthy.output.contains("[PASS] KTCNFG090"), healthy.output)
        assertTrue(healthy.output.contains("[PASS] KTCNFG092"), healthy.output)
    }

    /** The usual project names no directory, so the check has to find the module on its own. */
    @Test
    fun `doctor reads the manifest theme of a detected Android module`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"\ninclude(\":app\")")
        write(
            "buildSrc/build.gradle.kts",
            "plugins { java }\ndependencies { implementation(gradleApi()) }",
        )
        write(
            "buildSrc/src/main/java/fixture/FakeAndroidApplicationPlugin.java",
            """
            package fixture;
            import org.gradle.api.Plugin;
            import org.gradle.api.Project;
            public final class FakeAndroidApplicationPlugin implements Plugin<Project> {
                @Override public void apply(Project project) { }
            }
            """.trimIndent(),
        )
        write(
            "buildSrc/src/main/resources/META-INF/gradle-plugins/com.android.application.properties",
            "implementation-class=fixture.FakeAndroidApplicationPlugin\n",
        )
        write("app/build.gradle.kts", "plugins { id(\"com.android.application\") }")
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<application android:theme=\"@style/Theme.HandWritten\"/></manifest>",
        )
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo { background.set(color("#102A43")) }
                splash { enabled = true }
                android { splash { theme.set("AppTheme") } }
            }
            """.trimIndent(),
        )

        val doctor = run("kiteDoctor").output

        assertTrue(doctor.contains("[WARN] KTCNFG092"), doctor)
        assertTrue(doctor.contains("@style/Theme.HandWritten"), doctor)
    }

    @Test
    fun `an enabled splash reports its per-platform state`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo { background.set(color("#102A43")) }
                splash { enabled = true }
                desktop { splash { enabled = false } }
                android { splash { theme.set("AppTheme") } }
            }
            """.trimIndent(),
        )

        val result = run("kiteDoctor")
        assertTrue(result.output.contains("KTCNFG093"), result.output)
    }
}

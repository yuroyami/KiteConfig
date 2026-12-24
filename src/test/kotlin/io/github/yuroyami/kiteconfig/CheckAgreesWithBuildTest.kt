package io.github.yuroyami.kiteconfig

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** kiteCheck passes exactly when the project is right, and kitePlan is empty exactly then too. */
class CheckAgreesWithBuildTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text.trimIndent()) }
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")

    private fun writeRoot(body: String) {
        write("settings.gradle.kts", """rootProject.name = "agree"""")
        write("build.gradle.kts", "plugins { id(\"io.github.yuroyami.kiteconfig\") }\nkiteConfig {\n$body\n}")
    }

    /** An Xcode project and a source plist, neither of which carries the configured values yet. */
    private fun writeIosProject() {
        val fixture = checkNotNull(
            javaClass.getResourceAsStream("/fixtures/AlignedApp.xcodeproj/project.pbxproj"),
        ).bufferedReader().use { it.readText() }
        projectDir.resolve("iosApp/iosApp.xcodeproj/project.pbxproj").apply { parentFile.mkdirs(); writeText(fixture) }
        write(
            "iosApp/iosApp/Info.plist",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>CFBundleIdentifier</key>
                <string>${'$'}(PRODUCT_BUNDLE_IDENTIFIER)</string>
            </dict>
            </plist>
            """,
        )
    }

    private val perPlatformValues = """
        appName = "Demo"
        version = "1.4.0"
        appId = "com.example.demo"
        locales { tags = listOf("en", "fr") }
        ios {
            appName = "DemoIos"
            version = "2.0.0"
            appId = "com.example.ios"
            locales { tags = listOf("en", "de") }
        }
        android { appName = "DemoDroid"; version = "3.0.0" }
    """

    private fun output(vararg arguments: String): String = runner(*arguments).build().output

    /** The bullets under "Planned changes". */
    private fun plannedChanges(plan: String): List<String> = plan.lines()
        .dropWhile { it.trim() != "Planned changes" }.drop(1)
        .takeWhile { it.startsWith("    - ") }
        .map { it.removePrefix("    - ") }

    @Test
    fun `after an apply every check passes with the values of each platform, and the plan is empty`() {
        writeRoot(perPlatformValues)
        writeIosProject()

        val before = output("kiteDoctor")
        assertTrue(before.contains("[FAIL] KTCNFG011"), before)
        assertTrue(before.contains("[FAIL] KTCNFG021"), before)
        val pending = plannedChanges(output("kitePlan"))
        assertTrue(pending.any { it.startsWith("iosApp/iosApp/Info.plist: insert") }, pending.toString())
        assertTrue(pending.any { it.startsWith("iosApp/iosApp.xcodeproj/project.pbxproj: change") }, pending.toString())

        runner("kiteApply").build()

        val project = projectDir.resolve("iosApp/iosApp.xcodeproj/project.pbxproj").readText()
        listOf("DemoIos", "2.0.0", "com.example.ios").forEach { assertTrue(project.contains(it), it) }
        // A strict check on an aligned project passes too: advice is not a warning.
        val strict = output("kiteCheck", "--fail-on-warnings")
        assertTrue(strict.contains("[PASS] KTCNFG011"), strict)
        assertTrue(strict.contains("[PASS] KTCNFG021"), strict)
        assertEquals(listOf("[nothing to change]"), plannedChanges(output("kitePlan")))
    }

    /** One changed value at a time. Every one of these used to leave kiteCheck red after a clean apply. */
    @Test
    fun `kiteCheck passes after kiteApply for every platform override`() {
        writeIosProject()
        write(
            "androidApp/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:icon="@mipmap/ic_launcher" android:roundIcon="@mipmap/ic_launcher_round" />
            </manifest>
            """,
        )
        projectDir.resolve("androidApp/src/main/res").mkdirs()
        projectDir.resolve("art").mkdirs()
        ImageIO.write(BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB), "PNG", projectDir.resolve("art/fg.png"))
        ImageIO.write(BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB), "PNG", projectDir.resolve("art/other.png"))

        val failures = listOf(
            "",
            "ios { appName = \"Demo iOS\" }",
            "ios { locales { tags = listOf(\"en\", \"de\") } }",
            "ios { appName { enabled = false } }",
            "ios { appId { enabled = false } }",
            "ios { version { enabled = false } }",
            "ios { locales { enabled = false } }",
            "ios { logo { foreground = file(\"art/other.png\") } }",
            "ios { logo { background = color(\"#445566\") } }",
            "ios { logo { enabled = false } }",
            "android { logo { foreground = file(\"art/other.png\") } }",
            "android { logo { enabled = false } }",
        ).mapNotNull { override ->
            writeRoot(
                """
                appName = "Demo"
                version = "1.4.0"
                appId = "com.example.demo"
                modules { androidAppDirectory = file("androidApp") }
                locales { tags = listOf("en", "fr") }
                logo { foreground = file("art/fg.png"); background = color("#112233") }
                $override
                """,
            )
            runner("kiteApply").build()
            val check = runner("kiteCheck").run()
            check.output.lines().filter { it.contains("[FAIL]") }.takeIf { it.isNotEmpty() }?.let { "$override -> $it" }
        }

        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun `a configuration the build refuses is refused by kiteCheck too`() {
        val accepted = listOf(
            "appName = \"Demo\"\nversion = \"1.4.0\"\nios { version { publishedBuildNumber = \"2000000000\" } }" to "published baseline",
            "buildConfig { stringField(\"A\", \"b\"); includeIdentity = false }" to "no shared project is selected",
            "buildConfig { stringField(\"A\", \"b\"); includeIdentity = false; className = \"1Bad\" }" to "not a valid Kotlin identifier",
            "buildConfig { stringField(\"A\", \"b\"); includeIdentity = false; packageName = \"1.bad\" }" to "buildConfig { packageName }",
            "web { ioWorker { enabled = true; targets(\"js\"); packageName = \"1.bad\" } }" to "ioWorker { packageName }",
        ).filterNot { (body, message) ->
            writeRoot(body)
            val build = runner("help").buildAndFail().output
            val check = runner("kiteCheck").run().output
            val firstRule = build.lines().first { it.startsWith("> ") || it.startsWith("kiteConfig ") }.removePrefix("> ")
            check.contains("[FAIL] KTCNFG100") && check.contains(message) && check.contains(firstRule.take(60))
        }

        assertEquals(emptyList<Any>(), accepted)
    }

    @Test
    fun `an app without a desktop module needs no legal Linux name or macOS identifier`() {
        writeRoot(
            """
            appName = "\u5929\u6c17"
            version = "1.4.0"
            appId = "com.example.my_app"
            skip(ios)
            """,
        )

        runner("help").build()
        val check = output("kiteCheck")
        assertTrue(check.contains("[SKIP] KTCNFG084"), check)
        assertTrue(check.contains("[SKIP] KTCNFG086"), check)
    }

    @Test
    fun `the plan covers the icons and the launch screen until they are installed`() {
        writeRoot(
            """
            appName = "Demo"
            version = "1.4.0"
            appId = "com.example.demo"
            skip(android, desktop)
            logo { foreground = file("art/fg.png"); background = color("#102A43") }
            splash { enabled = true }
            """,
        )
        writeIosProject()
        projectDir.resolve("art").mkdirs()
        ImageIO.write(BufferedImage(1024, 1024, BufferedImage.TYPE_INT_ARGB), "PNG", projectDir.resolve("art/fg.png"))

        val pending = plannedChanges(output("kitePlan"))
        assertTrue(pending.any { it.endsWith("install the app icon") }, pending.toString())
        assertTrue(pending.any { it.endsWith("install the launch screen color and image") }, pending.toString())

        runner("kiteApplyIos").build()
        assertEquals(listOf("[nothing to change]"), plannedChanges(output("kitePlan")))

        // Another color is a change again, and the plan says where.
        writeRoot(projectDir.resolve("build.gradle.kts").readText().substringAfter("kiteConfig {\n").substringBeforeLast("\n}").replace("#102A43", "#FF0000"))
        val changed = plannedChanges(output("kitePlan"))
        assertEquals(2, changed.size, changed.toString())
    }

    @Test
    fun `every broken model value is a finding of its own`() {
        writeRoot(
            """
            appName = "Demo"
            appId = "not an id"
            version = "1.4.0"
            jvm { target = 3 }
            android { debug { buildTypes = listOf("debug", "debug") } }
            """,
        )

        val report = runner("kiteCheck").buildAndFail().output
        val findings = report.lines().filter { it.contains("[FAIL] KTCNFG100") }

        assertTrue(findings.size >= 3, report)
        assertTrue(findings.any { it.contains("buildTypes") }, report)
        assertTrue(findings.any { it.contains("jvm") }, report)
    }

    @Test
    fun `a rule about the projects of the build fails kiteCheck as it fails the build`() {
        writeRoot(
            """
            optIns { add("kotlinx.cinterop.ExperimentalForeignApi") }
            web { ioWorker { enabled = true; targets("js") } }
            """,
        )
        val optIns = "interop opt-ins need an explicit KMP scope"

        assertTrue(runner("help").buildAndFail().output.contains(optIns))
        val check = runner("kiteCheck").buildAndFail().output
        assertTrue(check.contains(optIns), check)
        // The build stops at the first one. The report has both.
        assertTrue(check.contains("web worker generation needs an explicit KMP project"), check)
    }

    @Test
    fun `every SARIF result has a location, so code scanning shows it`() {
        writeRoot(
            """
            logo { background = color("#102A43") }
            splash { enabled = true }
            """,
        )

        val check = runner("kiteCheck", "--format=SARIF").buildAndFail().output
        assertTrue(check.contains("[FAIL] KTCNFG091"), check)

        val sarif = projectDir.resolve("build/reports/kiteconfig/diagnostics.sarif").readText()
        val results = sarif.lines().filter { it.contains("\"ruleId\"") }
        assertTrue(results.isNotEmpty(), sarif)
        assertTrue(results.all { it.contains("\"locations\"") }, sarif)
        assertTrue(sarif.contains("\"uri\": \"build.gradle.kts\""), sarif)
    }

    @Test
    fun `kiteVerify prints the value of each platform that differs`() {
        writeRoot(perPlatformValues)

        val report = output("kiteVerify")

        listOf(
            "appName \\(ios\\) += DemoIos",
            "appName \\(android\\) += DemoDroid",
            "version \\(ios\\) += 2.0.0",
            "version \\(android\\) += 3.0.0",
            "buildNumber \\(ios\\) += 1002000000",
            "iosBundleId += com.example.ios",
            "locales \\(ios\\) += en, de",
        ).forEach { assertTrue(Regex(it).containsMatchIn(report), "$it\n$report") }
        // A platform that uses the shared value gets no line of its own.
        assertFalse(report.contains("(desktop)"), report)
    }

    @Test
    fun `the report tasks work from the configuration cache`() {
        writeRoot(perPlatformValues)
        writeIosProject()

        val arguments = arrayOf("kiteDoctor", "kitePlan", "kiteVerify", "--configuration-cache")
        runner(*arguments).build()
        val second = runner(*arguments).build().output

        assertTrue(second.contains("Reusing configuration cache"), second)
        assertTrue(second.contains("[FAIL] KTCNFG021"), second)
        assertTrue(plannedChanges(second).any { it.contains("project.pbxproj: change") }, second)
    }
}

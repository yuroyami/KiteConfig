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

/** What the source installers do with files that were there before them, in real builds. */
class SourceInstallSafetyTest {
    @TempDir
    lateinit var projectDir: File

    private val res get() = projectDir.resolve("app/src/main/res")
    private val iosIcons get() = projectDir.resolve("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset")
    private val androidReceipt get() = projectDir.resolve("app/src/main/.kiteconfig/android-logo-owned-files-v1")
    private val recovery get() = projectDir.resolve(".kiteconfig/recovery")

    private fun write(path: String, text: String): File =
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text) }

    private fun writeArt(path: String) {
        val file = projectDir.resolve(path).apply { parentFile.mkdirs() }
        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "PNG", file)
    }

    private fun writeProject(logo: String = "foreground = file(\"art/fg.png\")", extra: String = "", script: String = "") {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            |plugins { id("io.github.yuroyami.kiteconfig") }
            |$script
            |kiteConfig {
            |    modules { androidAppDirectory.set(layout.projectDirectory.dir("app")) }
            |    logo {
            |        $logo
            |        background = color("#101014")
            |    }
            |    $extra
            |}
            """.trimMargin(),
        )
        writeArt("art/fg.png")
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")

    private fun run(vararg arguments: String): String = runner(*arguments).build().output

    private fun treeOf(directory: File): Map<String, String> = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).invariantSeparatorsPath to it.readBytes().contentHashCode().toString() }

    @Test
    fun `with continue a failed logo task leaves the launcher icons alone`() {
        writeProject(logo = "foreground = file(\"art/typo.png\")")
        write("app/src/main/res/mipmap-hdpi/ic_launcher.png", "my icon")
        write("app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml", "<mine/>")
        val before = treeOf(res)

        val output = runner("kiteApplyAndroid", "--continue").buildAndFail().output

        assertTrue(output.contains("points to a missing file"), output)
        assertEquals(before, treeOf(res))
    }

    @Test
    fun `the cleanup task alone never removes an icon that has no replacement`() {
        writeProject()
        write("app/src/main/res/mipmap-hdpi/ic_launcher.png", "my icon")
        write("app/src/main/res/mipmap-hdpi/ic_launcher.webp", "my other icon")
        val before = treeOf(res)

        val output = run("kiteInternalLegacyIconCleanup")

        assertEquals(before, treeOf(res))
        assertTrue(output.contains("No logo artifact was removed"), output)
    }

    @Test
    fun `without backups both platforms install over template icons and keep no copy`() {
        writeProject()
        write("app/src/main/res/mipmap-hdpi/ic_launcher.png", "template")
        write("app/src/main/res/mipmap-hdpi/ic_launcher.webp", "template")
        write("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json", "{}")

        run("kiteInternalAndroidLogo", "kiteInternalIosLogo", "-Pkiteconfig.backups=false")

        assertTrue(res.resolve("mipmap-hdpi/ic_launcher.png").length() > 20)
        assertFalse(res.resolve("mipmap-hdpi/ic_launcher.webp").exists())
        assertTrue(iosIcons.resolve("Contents.json").readText().contains("AppIcon-1024.png"))
        assertFalse(recovery.exists(), "a recovery copy was written with backups off")
    }

    @Test
    fun `the icon dry run names only real changes and fails where the real run fails`() {
        writeProject()
        write("app/src/main/res/mipmap-hdpi/ic_launcher.png", "template")
        write("app/src/main/res/mipmap-hdpi/ic_launcher.webp", "template")
        write("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json", "{}")
        val tasks = arrayOf("kiteInternalAndroidLogo", "kiteInternalIosLogo")
        val dry = "-Pkiteconfig.dryRun=true"
        val before = treeOf(projectDir.resolve("app")) + treeOf(projectDir.resolve("iosApp"))

        val first = run(*tasks, dry)
        assertTrue(first.contains("would write Android logo: mipmap-hdpi/ic_launcher.png (replaces your file, backed up)"), first)
        assertTrue(first.contains("would take over Android logo (backed up, then removed): mipmap-hdpi/ic_launcher.webp"), first)
        assertTrue(first.contains("would write iOS AppIcon file: Contents.json (replaces your file, backed up)"), first)
        assertEquals(before, treeOf(projectDir.resolve("app")) + treeOf(projectDir.resolve("iosApp")))

        run(*tasks)
        val repeated = run(*tasks, dry)
        assertFalse(repeated.contains("would "), repeated)

        res.resolve("mipmap-hdpi/ic_launcher.png").writeText("edited by hand")
        val refused = runner("kiteInternalAndroidLogo", dry).buildAndFail().output
        assertTrue(refused.contains("Refusing to replace modified generated output"), refused)
        assertTrue(refused.contains(androidReceipt.name), refused)
    }

    @Test
    fun `an unchanged logo writes nothing and says nothing`() {
        writeProject()
        val tasks = arrayOf("kiteInternalAndroidLogo", "kiteInternalIosLogo")
        assertTrue(run(*tasks).contains("Android logo synced"))

        // Another machine can compress the same pixels to other bytes. The receipt then lists those.
        val icon = res.resolve("mipmap-hdpi/ic_launcher.png")
        val oldHash = OwnedHash.of(icon)
        icon.appendBytes(byteArrayOf(0))
        androidReceipt.writeText(androidReceipt.readText().replace(oldHash, OwnedHash.of(icon)))
        val before = treeOf(projectDir.resolve("app")) + treeOf(projectDir.resolve("iosApp"))

        val output = run(*tasks)

        assertFalse(output.contains("synced"), output)
        assertEquals(before, treeOf(projectDir.resolve("app")) + treeOf(projectDir.resolve("iosApp")))
    }

    /** Checksums the way the receipt writes them. */
    private object OwnedHash {
        fun of(file: File): String = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    @Test
    fun `a logo made by another task is built first and then installed`() {
        writeProject(
            logo = "foreground.set(makeArt.flatMap { it.out })",
            extra = "debug { logo { overlay.set(makeArt.flatMap { it.out }) } }",
            script = """
                abstract class MakeArt : DefaultTask() {
                    @get:OutputFile abstract val out: RegularFileProperty
                    @TaskAction fun make() {
                        val image = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                        javax.imageio.ImageIO.write(image, "PNG", out.get().asFile)
                    }
                }
                val makeArt = tasks.register<MakeArt>("makeArt") { out.set(layout.buildDirectory.file("art/logo.png")) }
            """.trimIndent(),
        )
        iosIcons.parentFile.mkdirs()
        run("help")

        val result = runner("kiteInternalAndroidLogo", "kiteInternalIosLogo", "--configuration-cache").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":makeArt")?.outcome, result.output)
        assertTrue(res.resolve("mipmap-hdpi/ic_launcher.png").isFile)
        assertTrue(iosIcons.resolve("AppIcon-1024.png").isFile)
        run("kitePlan", "kiteVerify")
        assertTrue(run("kiteDoctor").contains("[PASS] KTCNFG031"))
    }

    // ------------------------------------------------------------- Xcode files

    private val plist = """
        |<?xml version="1.0" encoding="UTF-8"?>
        |<plist version="1.0">
        |<dict>
        |	<key>CFBundleShortVersionString</key>
        |	<string>0.0.1</string>
        |</dict>
        |</plist>
        |
    """.trimMargin()

    private fun writeIosProject() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.0.0"
                appId = "com.example.demo"
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `apply puts back a plist that a stopped older run left hidden`() {
        writeIosProject()
        val target = projectDir.resolve("iosApp/iosApp/Info.plist")
        val parked = write("iosApp/iosApp/.Info.plist.kiteconfig-current-42.tmp", plist)

        val doctor = runner("kiteDoctor").run().output
        assertTrue(doctor.contains(parked.name), doctor)

        val output = run("kiteApplyIos")

        assertTrue(output.contains("The original was put back"), output)
        assertTrue(target.readText().contains("<key>CFBundleShortVersionString</key>"), target.readText())
    }

    @Test
    fun `a rewrite adds no file to the app source folder`() {
        writeIosProject()
        val target = write("iosApp/iosApp/Info.plist", plist)

        run("kiteApplyIos")

        assertTrue(target.readText() != plist, "the plist was not rewritten")
        assertEquals(listOf(target.name), target.parentFile.list()!!.toList())
        assertEquals(plist, recovery.resolve("text/iosApp/iosApp/Info.plist.kiteconfig.bak").readText())
        val plan = run("kitePlan")
        assertTrue(plan.contains("Info.plist.kiteconfig.bak"), plan)
    }

    // ------------------------------------------------------------- documents

    @Test
    fun `every guide has the same ignore rules and they match the files that are not for git`() {
        val block = Regex("```gitignore\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
        val rules = listOf("docs/applying-changes.md", "FEATURES.md", "toolchain/README.md").map { document ->
            block.findAll(File(document).readText().replace("\r\n", "\n")).map { it.groupValues[1] }.single { "kiteconfig" in it }
        }
        assertEquals(1, rules.toSet().size, rules.toString())

        write(".gitignore", rules.first())
        git("init", "-q")
        val ignored = listOf(
            ".kiteconfig/recovery/android-logo/removal-provenance.tsv",
            ".kiteconfig/rewrite.lock",
            "app/src/main/.kiteconfig/android-logo-owned-files-v1.lock",
            "iosApp/iosApp/.kiteconfig/ios-appicon-1/owned-files-v1.lock",
            "iosApp/iosApp/Info.plist.kiteconfig.bak",
        )
        val committed = listOf(
            "app/src/main/.kiteconfig/android-logo-owned-files-v1",
            "iosApp/iosApp/.kiteconfig/ios-appicon-1/owned-files-v1",
        )
        (ignored + committed).forEach { write(it, "x") }

        val untracked = git("ls-files", "--others", "--exclude-standard").lines().filter(String::isNotBlank)
        assertEquals((committed + ".gitignore").sorted(), untracked.sorted())
    }

    private fun git(vararg arguments: String): String {
        val process = ProcessBuilder("git", *arguments).directory(projectDir).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        return output
    }
}

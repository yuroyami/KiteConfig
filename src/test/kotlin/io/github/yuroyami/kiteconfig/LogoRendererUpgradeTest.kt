package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import io.github.yuroyami.kiteconfig.core.logoInputFingerprintForFiles
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Icons that an older renderer installed are replaced once, without a refusal. */
class LogoRendererUpgradeTest {

    @TempDir
    lateinit var projectDir: File

    private val color = "#B00020"

    private fun art(): File = projectDir.resolve("art/fg.png").apply {
        parentFile.mkdirs()
        ImageIO.write(BufferedImage(600, 600, BufferedImage.TYPE_INT_ARGB), "PNG", this)
    }

    private val res get() = projectDir.resolve("app/src/main/res")
    private val androidReceipt get() = projectDir.resolve("app/src/main/.kiteconfig/android-logo-owned-files-v1")
    private val catalog get() = projectDir.resolve("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset")
    private val catalogOwner get() = SyncIosLogoTask.catalogIdentity(projectDir, catalog)
    private val iosReceipt get() = projectDir.resolve("iosApp/iosApp/.kiteconfig/$catalogOwner/owned-files-v1")

    private fun androidFingerprint(version: String, art: File) = logoInputFingerprintForFiles(
        version, art, null, color, mapOf("emitMonochrome" to "true", "safeZoneRatio" to "0.6"),
    )

    /** What the installer of an older version left behind: other bytes, and a receipt that vouches for them. */
    private fun oldInstall(root: File, receipt: File, owner: String, paths: List<String>, fingerprint: String) =
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = root,
            manifestFile = receipt,
            projectRoot = projectDir,
            owner = owner,
            files = paths.associateWith { "old $it".toByteArray() },
            inputFingerprint = fingerprint,
        )

    private fun problems(root: File, receipt: File, owner: String, paths: List<String>, fingerprint: String) =
        OwnedOutputSafety.inspectInstalledFiles(root, receipt, projectDir, owner, paths, fingerprint)

    private fun androidTask(art: File): SyncAndroidLogoTask {
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        return project.tasks.register("androidLogo", SyncAndroidLogoTask::class.java).get().apply {
            projectRootDir.set(projectDir)
            foregroundPng.set(art)
            backgroundColorHex.set(color)
            safeZoneRatio.set(0.6)
            emitMonochrome.set(true)
            dryRun.set(false)
            outputSinkApproved.set(true)
            androidResDir.set(res)
        }
    }

    @Test
    fun `an unchanged Android install of the old renderer is upgraded in one run`() {
        val art = art()
        val paths = SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS
        val current = androidFingerprint(SyncAndroidLogoTask.RENDERER_FINGERPRINT_VERSION, art)
        oldInstall(res, androidReceipt, "android-logo", paths, androidFingerprint("android-logo-renderer-v1", art))
        assertEquals(
            listOf("installed outputs were produced from different logo inputs or renderer policy"),
            problems(res, androidReceipt, "android-logo", paths, current),
        )

        androidTask(art).sync()

        assertEquals(emptyList<String>(), problems(res, androidReceipt, "android-logo", paths, current))
        assertEquals(432, ImageIO.read(res.resolve("mipmap-xxxhdpi/ic_launcher_foreground.png")).width)
    }

    @Test
    fun `an unchanged iOS install of the old renderer is upgraded in one run`() {
        val art = art()
        val paths = SyncIosLogoTask.OUTPUT_FILE_NAMES
        val old = logoInputFingerprintForFiles("ios-appicon-renderer-v1", art, null, color)
        oldInstall(catalog, iosReceipt, catalogOwner, paths, old)

        ProjectBuilder.builder().withProjectDir(projectDir).build()
            .tasks.register("iosLogo", SyncIosLogoTask::class.java).get().apply {
                projectRootDir.set(projectDir)
                foregroundPng.set(art)
                backgroundColorHex.set(color)
                appiconsetDir.set(catalog)
                dryRun.set(false)
                backup.set(false)
            }.sync()

        val remaining = problems(catalog, iosReceipt, catalogOwner, paths, old)
        assertEquals(
            listOf("installed outputs were produced from different logo inputs or renderer policy"),
            remaining,
            "the receipt still names the old renderer, or a file was not replaced",
        )
        assertEquals(1024, ImageIO.read(catalog.resolve("AppIcon-1024.png")).width)
    }

    @Test
    fun `an icon that was edited by hand is still refused`() {
        val art = art()
        val paths = SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS
        oldInstall(res, androidReceipt, "android-logo", paths, androidFingerprint("android-logo-renderer-v1", art))
        val edited = res.resolve("mipmap-mdpi/ic_launcher.png").apply { writeText("mine") }

        val failure = assertThrows(Exception::class.java) { androidTask(art).sync() }

        assertTrue(failure.message.orEmpty().contains("ic_launcher.png"), failure.message)
        assertEquals("mine", edited.readText())
    }

    @Test
    fun `large art keeps its shape and its place`() {
        val file = projectDir.resolve("art/wide.png").apply {
            parentFile.mkdirs()
            ImageIO.write(BufferedImage(4096, 2048, BufferedImage.TYPE_INT_RGB), "PNG", this)
        }

        androidTask(file).sync()

        val foreground = ImageIO.read(res.resolve("mipmap-xxxhdpi/ic_launcher_foreground.png"))
        // 259 px wide and half as high inside a safe zone of 0.6 of 432 px.
        assertEquals(0, foreground.getRGB(216, 148) ushr 24)
        assertEquals(255, foreground.getRGB(216, 152) ushr 24)
        assertEquals(255, foreground.getRGB(90, 216) ushr 24)
    }
}

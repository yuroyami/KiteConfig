package io.github.yuroyami.kiteconfig

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AndroidManifestOverlayTest {

    @TempDir
    lateinit var moduleDir: File

    private fun write(path: String, content: String) {
        File(moduleDir, path).also { it.parentFile.mkdirs() }.writeText(content)
    }

    private fun overlay(): String {
        val project = ProjectBuilder.builder().withProjectDir(moduleDir).build()
        val out = File(moduleDir, "build/overlay.xml")
        project.tasks.register("overlay", GenerateAndroidManifestOverlayTask::class.java).get().apply {
            launcherIcons.from(project.fileTree("src/main/res"))
            moduleManifests.from(project.fileTree("src") { include("*/AndroidManifest.xml") })
            outputFile.set(out)
            generate()
        }
        return out.readText()
    }

    private val round = "android:roundIcon=\"@mipmap/ic_launcher_round\""
    private val icon = "android:icon=\"@mipmap/ic_launcher\""

    @Test
    fun `an installed icon is referenced`() {
        write("src/main/AndroidManifest.xml", "<manifest><application/></manifest>")
        assertFalse("<application" in overlay(), "a missing resource must not be referenced")

        write("src/main/res/mipmap-hdpi/ic_launcher.png", "")
        val square = overlay()
        assertTrue(icon in square && round !in square, square)
        assertTrue("tools:replace=\"android:icon\"" in square, square)

        write("src/main/res/mipmap-hdpi/ic_launcher_round.png", "")
        assertTrue(round in overlay())
    }

    @Test
    fun `an icon that the module names is kept`() {
        write("src/main/AndroidManifest.xml", "<manifest><application/></manifest>")
        write("src/free/AndroidManifest.xml", "<manifest><application android:icon=\"@drawable/own\"/></manifest>")
        write("src/main/res/mipmap-hdpi/ic_launcher.png", "")
        assertFalse(icon in overlay())
    }

    @Test
    fun `a module with its manifest elsewhere is left alone`() {
        write("src/main/res/mipmap-hdpi/ic_launcher.png", "")
        assertFalse(icon in overlay())
    }
}

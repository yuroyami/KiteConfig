package io.github.yuroyami.kiteconfig

import java.io.File
import java.util.zip.ZipFile
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/**
 * Builds a project in the shape of the Kotlin Multiplatform wizard, with the four-line setup of
 * the README, for Android, iOS and desktop in one Gradle run.
 *
 * The modules state no name, id or version, so every value in the outputs comes from KiteConfig.
 */
@Tag("wizard-build")
class WizardBuildTest {
    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, text: String) {
        projectDir.resolve(path).apply { parentFile.mkdirs(); writeText(text.trimIndent()) }
    }

    private fun fixture(path: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$path")) { "fixture $path is missing" }
            .bufferedReader().use { it.readText() }

    @Test
    @EnabledOnOs(OS.MAC)
    fun `the four-line setup builds an APK, an iOS framework and a desktop package`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeProject(sdk)

        GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.4")
            .withArguments(
                "--stacktrace",
                ":androidApp:assembleDebug",
                ":shared:linkDebugFrameworkIosSimulatorArm64",
                ":desktopApp:packageDistributionForCurrentOS",
            )
            .forwardOutput()
            .build()

        val apk = projectDir.resolve("androidApp/build/outputs/apk/debug/androidApp-debug.apk")
        ZipFile(apk).use { assertTrue(it.getEntry("classes.dex") != null, "no code in $apk") }
        val manifest = projectDir
            .resolve("androidApp/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
            .readText()
        listOf(
            "package=\"com.example.jetzy\"",
            "android:versionName=\"1.4.0\"",
            "android:versionCode=\"1001004000\"",
            "android:label=\"Jetzy\"",
        ).forEach { assertTrue(it in manifest, "$it\n$manifest") }

        val framework = projectDir.resolve("shared/build/bin/iosSimulatorArm64/debugFramework/Shared.framework")
        assertTrue(framework.resolve("Shared").length() > 0, "no framework at $framework")

        val packages = projectDir.resolve("desktopApp/build/compose/binaries/main/dmg").list().orEmpty().toList()
        assertTrue("Jetzy-1.4.0.dmg" in packages, packages.toString())
    }

    private fun writeProject(sdk: File) {
        publishPluginFixture(projectDir)
        write("local.properties", "sdk.dir=${sdk.path}")
        write("gradle.properties", "org.gradle.jvmargs=-Xmx2g\nandroid.useAndroidX=true\nkotlin.daemon.jvmargs=-Xmx2g")
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file("plugin-repository")) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement { repositories { google(); mavenCentral() } }
            rootProject.name = "Wizard"
            include(":androidApp", ":desktopApp", ":shared")
            """,
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("com.android.application") version "9.5.3" apply false
                id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
                kotlin("multiplatform") version "2.5.0" apply false
                kotlin("jvm") version "2.5.0" apply false
                id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
                id("org.jetbrains.compose") version "1.14.0-alpha01" apply false
                id("io.github.yuroyami.kiteconfig") version "test-fixture"
            }
            kiteConfig {
                appName = "Jetzy"
                appId   = "com.example.jetzy"
                version = "1.4.0"
                autoApply = true
            }
            """,
        )
        write(
            "shared/build.gradle.kts",
            """
            plugins {
                kotlin("multiplatform")
                id("com.android.kotlin.multiplatform.library")
            }
            kotlin {
                android {
                    namespace = "com.example.jetzy.shared"
                    compileSdk = 36
                    minSdk = 24
                }
                listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
                    target.binaries.framework {
                        baseName = "Shared"
                        isStatic = true
                    }
                }
                jvm()
            }
            """,
        )
        write("shared/src/commonMain/kotlin/Greeting.kt", "package com.example.jetzy\n\nfun greeting(): String = \"Hello\"\n")
        write(
            "androidApp/build.gradle.kts",
            """
            plugins { id("com.android.application") }
            android {
                namespace = "com.example.jetzy.app"
                compileSdk = 36
                defaultConfig {
                    minSdk = 24
                    targetSdk = 36
                }
            }
            dependencies { implementation(project(":shared")) }
            """,
        )
        write(
            "androidApp/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application>
                    <activity android:name=".MainActivity" android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN" />
                            <category android:name="android.intent.category.LAUNCHER" />
                        </intent-filter>
                    </activity>
                </application>
            </manifest>
            """,
        )
        write(
            "androidApp/src/main/kotlin/MainActivity.kt",
            """
            package com.example.jetzy.app

            import android.app.Activity
            import android.os.Bundle
            import com.example.jetzy.greeting

            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    title = greeting()
                }
            }
            """,
        )
        write(
            "desktopApp/build.gradle.kts",
            """
            import org.jetbrains.compose.desktop.application.dsl.TargetFormat

            plugins {
                kotlin("jvm")
                id("org.jetbrains.kotlin.plugin.compose")
                id("org.jetbrains.compose")
            }
            dependencies {
                implementation(project(":shared"))
                implementation(compose.desktop.currentOs)
            }
            compose.desktop {
                application {
                    mainClass = "com.example.jetzy.MainKt"
                    nativeDistributions { targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb) }
                }
            }
            """,
        )
        write(
            "desktopApp/src/main/kotlin/main.kt",
            """
            package com.example.jetzy

            import androidx.compose.foundation.text.BasicText
            import androidx.compose.ui.window.Window
            import androidx.compose.ui.window.application

            fun main() = application {
                Window(onCloseRequest = ::exitApplication, title = "Jetzy") { BasicText(greeting()) }
            }
            """,
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", fixture("WizardApp.xcodeproj/project.pbxproj"))
        write("iosApp/Configuration/Config.xcconfig", fixture("WizardApp/Configuration/Config.xcconfig"))
        write("iosApp/iosApp/Info.plist", fixture("WizardApp/iosApp/Info.plist"))
    }
}

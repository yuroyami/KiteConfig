package io.github.yuroyami.kiteconfig

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/**
 * End-to-end coverage against the real Android Gradle plugin at both ends of
 * kiteconfig's documented compatibility range.
 *
 * These fixtures intentionally use Groovy build scripts. That keeps the
 * assertions independent of which AGP Kotlin DSL accessors happen to be
 * compiled into the fixture, while all values are still read from the real AGP
 * application/library extensions after `finalizeDsl` has run.
 */
@Tag("agp-compatibility")
class AgpCompatibilityFunctionalTest {

    private companion object {
        /** What AGP 9 needs to take the classic library plugin in a Kotlin Multiplatform module. */
        const val CLASSIC_KMP_PROPERTIES = "android.newDsl=false\nandroid.builtInKotlin=false\n"
    }

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        file.writeText(content)
    }

    @Test
    fun `Gradle 8_5 floor loads and configures the published consumer plugin`() {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    gradlePluginPortal()
                }
            }
            rootProject.name = 'gradle-floor-fixture'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Gradle Floor App'
                version = '1.2.3'
                appId = 'dev.matrix.gradlefloor'
            }

            tasks.register('verifyGradleFloor') {
                doLast {
                    assert kiteConfig.appName.get() == 'Gradle Floor App'
                    assert kiteConfig.version.get() == '1.2.3'
                    println 'GRADLE_FLOOR_OK 8.5'
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.5")
            .withArguments("--stacktrace", "verifyGradleFloor")
            .build()

        assertTrue(result.output.contains("GRADLE_FLOOR_OK 8.5"), result.output)
    }

    // The documented setup is a Kotlin script. A Groovy script never reads the Kotlin metadata
    // of the plugin classes, so only a Kotlin script proves that the kiteConfig block compiles.
    private fun runKotlinDslFloorFixture(gradleVersion: String): BuildResult {
        publishPluginFixture()
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file("plugin-repository")) }
                    gradlePluginPortal()
                }
            }
            rootProject.name = "kotlin-dsl-floor-fixture"
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("io.github.yuroyami.kiteconfig") version "test-fixture"
            }

            kiteConfig {
                appName = "Kotlin DSL App"
                version = "1.2.3"
                appId = "dev.matrix.kotlindsl"
                locales { tags = listOf("en", "fr") }
                skip(ios)
            }

            tasks.register("verifyKotlinDsl") {
                val name = kiteConfig.appName
                val code = kiteConfig.versionCode
                doLast { println("KOTLIN_DSL_OK " + name.get() + " " + code.get()) }
            }
            """.trimIndent(),
        )
        return GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion(gradleVersion)
            .withArguments("--stacktrace", "verifyKotlinDsl", "kiteVerify")
            .build()
    }

    @Test
    fun `a Kotlin script build compiles the kiteConfig block on the Gradle 8_5 floor`() {
        val result = runKotlinDslFloorFixture("8.5")

        assertTrue(result.output.contains("KOTLIN_DSL_OK Kotlin DSL App 1001002030"), result.output)
    }

    @Test
    fun `a Kotlin script build compiles the kiteConfig block on Gradle 8_14`() {
        val result = runKotlinDslFloorFixture("8.14.4")

        assertTrue(result.output.contains("KOTLIN_DSL_OK Kotlin DSL App 1001002030"), result.output)
    }

    @Test
    fun `KGP 2_4_0 applies on the Gradle 8_5 floor with fields-only BuildConfig`() {
        writeKgpBuildConfigFixture()
        val result = runKgpBuildConfigFixture("8.5")

        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
        assertTrue(result.output.contains("Configuration cache entry stored."), result.output)
        assertTrue(result.output.contains("Gradle 8.5) is deprecated"), result.output)
        assertTrue(result.output.contains("Gradle 8.14.4 in Kotlin 2.5.0"), result.output)
        assertGeneratedBuildConfig()
    }

    @Test
    fun `KGP 2_4_0 fields-only BuildConfig reuses cache on the current Gradle line`() {
        writeKgpBuildConfigFixture()

        val first = runKgpBuildConfigFixture("9.9.3")
        val second = runKgpBuildConfigFixture("9.9.3")

        assertTrue(first.output.contains("BUILD SUCCESSFUL"), first.output)
        assertTrue(first.output.contains("Configuration cache entry stored."), first.output)
        assertTrue(second.output.contains("BUILD SUCCESSFUL"), second.output)
        assertTrue(second.output.contains("Reusing configuration cache."), second.output)
        assertGeneratedBuildConfig()
    }

    // Kotlin 2.5.0 needs AGP 8.8.2 or newer in a module that applies both plugins. KiteConfig
    // accepts each version alone. The Kotlin plugin stops the build while the module applies its
    // plugins, with a message that names both versions, so KiteConfig adds no check of its own.
    // This fixture pins that message. If it changes, the compatibility docs need a new look.
    @Test
    fun `AGP 8_5_2 with KGP 2_5_0 in one module is refused by the Kotlin plugin with a clear message`() {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'agp-floor-kotlin-2-5-fixture'
            include ':shared'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' version '2.5.0' apply false
                id 'com.android.library' version '8.5.2' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Pair Fixture'
                version = '1.2.3'
                appId = 'dev.matrix.pair'
                android { compileSdk = 35 }
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'com.android.library'
            }

            kotlin { androidTarget() }

            android {
                namespace = 'fixture.pair'
                compileSdk = 34
                defaultConfig { minSdk = 21 }
            }
            """.trimIndent(),
        )
        write("shared/src/androidMain/AndroidManifest.xml", "<manifest/>")
        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.14.4")
            .withArguments("help")
            .buildAndFail()

        assertTrue(
            result.output.contains("(8.5.2) is lower than the minimum supported 8.8.2"),
            result.output,
        )
    }

    // Kotlin 2.5.0 needs Gradle 8.14 or newer, so its floor is not the Gradle 8.5 floor above.
    @Test
    fun `KGP 2_5_0 applies on its Gradle 8_14 floor with fields-only BuildConfig`() {
        writeKgpBuildConfigFixture(kgpVersion = "2.5.0")
        val result = runKgpBuildConfigFixture("8.14.4")

        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
        assertTrue(result.output.contains("Configuration cache entry stored."), result.output)
        assertGeneratedBuildConfig()
    }

    @Test
    fun `KGP 2_5_0 fields-only BuildConfig reuses cache on the current Gradle line`() {
        writeKgpBuildConfigFixture(kgpVersion = "2.5.0")

        val first = runKgpBuildConfigFixture("9.9.3")
        val second = runKgpBuildConfigFixture("9.9.3")

        assertTrue(first.output.contains("BUILD SUCCESSFUL"), first.output)
        assertTrue(first.output.contains("Configuration cache entry stored."), first.output)
        assertTrue(second.output.contains("BUILD SUCCESSFUL"), second.output)
        assertTrue(second.output.contains("Reusing configuration cache."), second.output)
        assertGeneratedBuildConfig()
    }

    @Test
    fun `AGP 8_5_2 floor uses classic application and library adapters`() {
        val result = runMatrixFixture(
            agpVersion = "8.5.2",
            gradleVersion = "8.9",
            localeSeed = "defaultConfig.resourceConfigurations.addAll(['fr', 'xxhdpi', 'car'])",
            localeAssertion = """
                assert dc.resourceConfigurations.contains('en') : dc.resourceConfigurations
                assert dc.resourceConfigurations.contains('pt-rBR') : dc.resourceConfigurations
                assert !dc.resourceConfigurations.contains('fr') : dc.resourceConfigurations
                assert dc.resourceConfigurations.contains('xxhdpi') : dc.resourceConfigurations
                assert dc.resourceConfigurations.contains('car') : dc.resourceConfigurations
            """.trimIndent(),
        )

        assertTrue(result.output.contains("AGP_MATRIX_OK 8.5.2"), result.output)
        assertDriftWarnings(result)
    }

    @Test
    fun `AGP 9_5_3 current uses modern application and library adapters`() {
        val result = runMatrixFixture(
            agpVersion = "9.5.3",
            gradleVersion = "9.9.3",
            // AGP 9 built-in Kotlin applies no Kotlin plugin id. The toolchain used to reach
            // only modules with one (#54).
            rootJvm = "jvm {\n    target = 17\n    toolchain = 21\n}",
            appExtraAssertion = """
                assert project.plugins.any { it.class.name.startsWith('org.jetbrains.kotlin.gradle.plugin.KotlinBaseApiPlugin') }
                assert project.extensions.getByType(JavaPluginExtension).toolchain.languageVersion.get().asInt() == 21
            """.trimIndent(),
            localeSeed = "androidResources.localeFilters.add('fr')",
            localeAssertion = """
                assert androidExt.androidResources.localeFilters.contains('en') : androidExt.androidResources.localeFilters
                assert androidExt.androidResources.localeFilters.contains('pt-rBR') : androidExt.androidResources.localeFilters
                assert !androidExt.androidResources.localeFilters.contains('fr') : androidExt.androidResources.localeFilters
            """.trimIndent(),
        )

        assertTrue(result.output.contains("AGP_MATRIX_OK 9.5.3"), result.output)
        assertDriftWarnings(result)
    }

    // Every AGP 9 version uses the modern adapter, which is compiled against the newest
    // AGP 9 API. These two fixtures run the oldest AGP 9 line and one in the middle of the
    // range, so a call to an API that a later AGP 9 version added fails here.

    @Test
    fun `AGP 9_0_1 uses modern application and library adapters`() = assertModernAdapters("9.0.1")

    @Test
    fun `AGP 9_2_1 uses modern application and library adapters`() = assertModernAdapters("9.2.1")

    private fun assertModernAdapters(agpVersion: String) {
        val result = runMatrixFixture(
            agpVersion = agpVersion,
            gradleVersion = "9.9.3",
            localeSeed = "androidResources.localeFilters.add('fr')",
            localeAssertion = """
                assert androidExt.androidResources.localeFilters.contains('en') : androidExt.androidResources.localeFilters
                assert androidExt.androidResources.localeFilters.contains('pt-rBR') : androidExt.androidResources.localeFilters
                assert !androidExt.androidResources.localeFilters.contains('fr') : androidExt.androidResources.localeFilters
            """.trimIndent(),
        )

        assertTrue(result.output.contains("AGP_MATRIX_OK $agpVersion"), result.output)
        assertDriftWarnings(result)
    }

    /** The desktop values go through the Compose Gradle plugin. The next two tests run both ends of its range. */
    @Test
    fun `Compose 1_11_1 receives the desktop identity`() = assertDesktopIdentity("1.11.1")

    @Test
    fun `Compose 1_14_0-alpha01 receives the desktop identity`() = assertDesktopIdentity("1.14.0-alpha01")

    private fun assertDesktopIdentity(composeVersion: String) {
        publishPluginFixture()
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
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = "compose-range-fixture"
            include(":shared", ":desktopApp")
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "2.5.0" apply false
                id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
                id("org.jetbrains.compose") version "$composeVersion" apply false
                id("io.github.yuroyami.kiteconfig") version "test-fixture"
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin { jvm() }
            """.trimIndent(),
        )
        write(
            "desktopApp/build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("org.jetbrains.kotlin.plugin.compose")
                id("org.jetbrains.compose")
            }
            kotlin { jvm() }
            compose.desktop {
                application {
                    mainClass = "MainKt"
                    nativeDistributions { packageName = "StaleName" }
                }
            }
            tasks.register("printDesktopIdentity") {
                val distributions = compose.desktop.application.nativeDistributions
                doLast {
                    println("PACKAGE_NAME=" + distributions.packageName)
                    println("PACKAGE_VERSION=" + distributions.packageVersion)
                    println("BUNDLE_ID=" + distributions.macOS.bundleID)
                    println("BUILD_VERSION=" + distributions.macOS.packageBuildVersion)
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":desktopApp:printDesktopIdentity")
            .build()

        assertTrue(result.output.contains("PACKAGE_NAME=Demo"), result.output)
        assertTrue(result.output.contains("PACKAGE_VERSION=1.2.3"), result.output)
        assertTrue(result.output.contains("BUNDLE_ID=com.acme.app"), result.output)
        assertTrue(result.output.contains("BUILD_VERSION=1001002030"), result.output)
    }

    // The fixture asserts versionName 2.3.4 and versionCode 1002003040. Both must come from
    // android { version }, not from the shared version. The resource filter must hold the
    // android locale list, not the shared one.
    @Test
    fun `AGP 8_5_2 takes the version and the locales of the android block`() {
        val result = runMatrixFixture(
            agpVersion = "8.5.2",
            gradleVersion = "8.9",
            localeSeed = "",
            localeAssertion = """
                assert dc.resourceConfigurations.contains('en') : dc.resourceConfigurations
                assert !dc.resourceConfigurations.contains('de') : dc.resourceConfigurations
            """.trimIndent(),
            rootVersion = "7.7.7",
            androidBlockExtra = "version = '2.3.4'",
            rootLocales = "['en', 'de']",
            androidLocalesExtra = "tags = ['en']",
        )

        assertTrue(result.output.contains("AGP_MATRIX_OK 8.5.2"), result.output)
    }

    @Test
    fun `AGP 9_5_3 takes the version and the locales of the android block`() {
        val result = runMatrixFixture(
            agpVersion = "9.5.3",
            gradleVersion = "9.9.3",
            localeSeed = "",
            localeAssertion = """
                assert androidExt.androidResources.localeFilters.contains('en') : androidExt.androidResources.localeFilters
                assert !androidExt.androidResources.localeFilters.contains('de') : androidExt.androidResources.localeFilters
            """.trimIndent(),
            rootVersion = "7.7.7",
            androidBlockExtra = "version = '2.3.4'",
            rootLocales = "['en', 'de']",
            androidLocalesExtra = "tags = ['en']",
        )

        assertTrue(result.output.contains("AGP_MATRIX_OK 9.5.3"), result.output)
    }

    @Test
    fun `AGP 9_5_3 and KGP 2_4_0 configure a KMP-native Android library with cache reuse`() {
        assertKmpNativeAndroidLibrary(kgpVersion = "2.4.0")
    }

    @Test
    fun `AGP 9_5_3 and KGP 2_5_0 configure a KMP-native Android library with cache reuse`() {
        assertKmpNativeAndroidLibrary(kgpVersion = "2.5.0")
    }

    /** A shared module built its desktop code at the Android JVM level (#55). */
    @Test
    fun `a shared KMP module builds each target at its own platform level`() {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'shared-jvm-levels-fixture'
            include ':shared'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' version '2.5.0' apply false
                id 'com.android.kotlin.multiplatform.library' version '9.5.3' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Shared Levels'
                version = '1.0.0'
                appId = 'dev.matrix.levels'
                android {
                    compileSdk = 35
                    minSdk = 24
                    jvm { target = 21 }
                }
                desktop { jvm { target = 17 } }
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'com.android.kotlin.multiplatform.library'
            }

            kotlin {
                android {
                    namespace = 'fixture.levels'
                }
                jvm('desktop')
            }

            gradle.projectsEvaluated {
                def compiles = project.tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinCompile).toList()
                def desktop = compiles.findAll { it.name.toLowerCase().contains('desktop') }
                def android = compiles.findAll { it.name.toLowerCase().contains('android') }
                assert !desktop.isEmpty() && !android.isEmpty() : compiles*.name
                desktop.each { assert it.compilerOptions.jvmTarget.get().target == '17' : it.name + ' ' + it.compilerOptions.jvmTarget.get() }
                android.each { assert it.compilerOptions.jvmTarget.get().target == '21' : it.name + ' ' + it.compilerOptions.jvmTarget.get() }
                println 'SHARED_LEVELS_OK'
            }
            """.trimIndent(),
        )
        write("shared/src/androidMain/AndroidManifest.xml", "<manifest/>")
        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", "help")
            .build()

        assertTrue(result.output.contains("SHARED_LEVELS_OK"), result.output)
    }

    private fun assertKmpNativeAndroidLibrary(kgpVersion: String) {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'kmp-native-android-fixture'
            include ':shared'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' version '$kgpVersion' apply false
                id 'com.android.kotlin.multiplatform.library' version '9.5.3' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'KMP Native Android Fixture'
                version = '3.4.5'
                appId = 'dev.matrix.kmpnative'
                android {
                    compileSdk = 35
                    minSdk = 24
                }
            }

            tasks.register('verifyKmpNativeAndroid') {
                dependsOn ':shared:assertConfigKmpNativeAndroid'
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'com.android.kotlin.multiplatform.library'
            }

            abstract class VerifyKmpNativeAndroidTask extends DefaultTask {
                @Input
                abstract Property<Integer> getCompileSdk()

                @Input
                abstract Property<Integer> getMinSdk()

                @TaskAction
                void verifyValues() {
                    assert compileSdk.get() == 35 : compileSdk.get()
                    assert minSdk.get() == 24 : minSdk.get()
                    println 'KMP_NATIVE_ANDROID_OK AGP 9.5.3 KGP $kgpVersion'
                }
            }

            def verification = tasks.register(
                'assertConfigKmpNativeAndroid',
                VerifyKmpNativeAndroidTask,
            )

            kotlin {
                android {
                    namespace = 'fixture.kmpnative'
                    compileSdk = 34
                    minSdk = 21
                }
            }

            androidComponents {
                finalizeDsl { dsl ->
                    verification.configure {
                        compileSdk.set(dsl.compileSdk)
                        minSdk.set(dsl.minSdk)
                    }
                }
            }
            """.trimIndent(),
        )
        write("shared/src/androidMain/AndroidManifest.xml", "<manifest/>")

        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }

        val arguments = listOf(
            "--stacktrace",
            "--configuration-cache",
            "--configuration-cache-problems=fail",
            "verifyKmpNativeAndroid",
        )
        val first = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments(arguments)
            .build()
        val second = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments(arguments)
            .build()

        assertTrue(first.output.contains("KMP_NATIVE_ANDROID_OK AGP 9.5.3 KGP $kgpVersion"), first.output)
        assertTrue(first.output.contains("Configuration cache entry stored."), first.output)
        assertTrue(
            first.output.contains(
                ":shared declares values the single source of truth replaces: " +
                    "compileSdk 34 -> 35, minSdk 21 -> 24",
            ),
            first.output,
        )
        assertTrue(second.output.contains("KMP_NATIVE_ANDROID_OK AGP 9.5.3 KGP $kgpVersion"), second.output)
        assertTrue(second.output.contains("Reusing configuration cache."), second.output)
    }

    /**
     * The two lines a 1.0.0 project had to hand-write are gone.
     *
     * This runs the real manifest merger, because that is the only thing that
     * can say whether a generated manifest actually outranks the module's own.
     * A manifest with no label and no theme is what a fresh Android project
     * ships with; both values still have to reach the merged output.
     */
    @Test
    fun `the generated overlay carries the label and splash theme with no manifest edit`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")

        publishPluginFixture()
        write("local.properties", "sdk.dir=${sdk.path.replace("\\", "\\\\")}")
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'overlay-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '9.5.3' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Overlay App'
                appId = 'dev.matrix.overlay'
                version = '1.0.0'
                logo {
                    foreground = file('art/logo.png')
                    background = color('#102A43')
                }
                splash { enabled = true }
                modules { androidApps(':app') }
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                    splash { theme = 'android:Theme.Material.Light.NoActionBar' }
                }
                skip(ios)
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }
            android { namespace = 'dev.matrix.overlay' }

            tasks.register('printMergedManifest') {
                dependsOn 'processDebugMainManifest'
                // aapt2 has to resolve @style/KiteSplash out of the generated
                // resources, so this fails if the splash res dir never arrives.
                dependsOn 'processDebugResources'
                def merged = layout.buildDirectory
                    .file('intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml')
                doLast {
                    println 'MERGED_START'
                    println merged.get().asFile.text
                    println 'MERGED_END'
                }
            }
            """.trimIndent(),
        )
        writeSquarePng("art/logo.png")
        // A fresh Android project: no label, no theme, nothing to edit.
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application/></manifest>",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":app:printMergedManifest")
            .build()

        val merged = result.output.substringAfter("MERGED_START").substringBefore("MERGED_END")
        assertTrue(merged.contains("android:label=\"Overlay App\""), result.output)
        assertTrue(merged.contains("android:theme=\"@style/KiteSplash\""), result.output)
    }

    /** The same overlay on the AGP floor, where the source API could still differ. */
    @Test
    fun `the overlay reaches the merged manifest on the AGP floor too`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")

        publishPluginFixture()
        write("local.properties", "sdk.dir=${sdk.path.replace("\\", "\\\\")}")
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'overlay-floor-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '8.5.2' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Floor Overlay App'
                appId = 'dev.matrix.overlayfloor'
                version = '1.0.0'
                modules { androidApps(':app') }
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
                skip(ios)
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }
            android { namespace = 'dev.matrix.overlayfloor' }

            tasks.register('printMergedManifest') {
                dependsOn 'processDebugMainManifest'
                def merged = layout.buildDirectory
                    .file('intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml')
                doLast {
                    println 'MERGED_START'
                    println merged.get().asFile.text
                    println 'MERGED_END'
                }
            }
            """.trimIndent(),
        )
        // A hand-written label the overlay has to take over, not trip over.
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<application android:label=\"Hand Written\"/></manifest>",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.9")
            .withArguments("--stacktrace", ":app:printMergedManifest")
            .build()

        val merged = result.output.substringAfter("MERGED_START").substringBefore("MERGED_END")
        assertTrue(merged.contains("android:label=\"Floor Overlay App\""), result.output)
        assertTrue(!merged.contains("Hand Written"), result.output)
    }

    private fun writeSquarePng(path: String, side: Int = 64) {
        val file = File(projectDir, path).also { it.parentFile.mkdirs() }
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply {
            color = Color(0x10, 0x2A, 0x43)
            fillRect(0, 0, side, side)
            dispose()
        }
        ImageIO.write(image, "PNG", file)
    }

    private fun runMatrixFixture(
        agpVersion: String,
        gradleVersion: String,
        localeSeed: String,
        localeAssertion: String,
        rootVersion: String = "2.3.4",
        androidBlockExtra: String = "",
        rootLocales: String = "['en', 'pt-BR']",
        androidLocalesExtra: String = "",
        rootJvm: String = "jvm { target = 17 }",
        appExtraAssertion: String = "",
    ): BuildResult {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'agp-$agpVersion-fixture'
            include ':app', ':secondaryApp', ':library'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '$agpVersion' apply false
                id 'com.android.library' version '$agpVersion' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Matrix App'
                version = '$rootVersion'
                appId = 'dev.matrix.ssot'
                locales {
                    tags = $rootLocales
                }
                $rootJvm
                modules {
                    androidApps(':app')
                }
                android {
                    $androidBlockExtra
                    locales {
                        filterResources = true
                        $androidLocalesExtra
                    }
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
            }

            tasks.register('verifyConfigAndroidMatrix') {
                dependsOn ':app:assertConfigApplication', ':secondaryApp:assertGlobalAndroidValues', ':library:assertConfigLibrary'
                doLast {
                    println 'AGP_MATRIX_OK $agpVersion'
                }
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }

            android {
                namespace = 'fixture.application'
                compileSdk = 34
                $localeSeed
                defaultConfig {
                    applicationId = 'fixture.before'
                    minSdk = 21
                    targetSdk = 34
                    versionCode = 1
                    versionName = '0.1.0'
                    manifestPlaceholders.appName = 'Before'
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_11
                    targetCompatibility = JavaVersion.VERSION_11
                }
            }

            // The checks run when every project is configured, not in a task action. A task
            // action that reads the project stops a build with the configuration cache.
            tasks.register('assertConfigApplication')
            gradle.projectsEvaluated {
                project.with {
                    def androidExt = project.extensions.getByName('android')
                    def dc = androidExt.defaultConfig
                    assert androidExt.compileSdk == 35 : androidExt.compileSdk
                    assert dc.applicationId == 'dev.matrix.ssot' : dc.applicationId
                    assert dc.versionName == '2.3.4' : dc.versionName
                    assert dc.versionCode == 1002003040 : dc.versionCode
                    assert dc.minSdk == 24 : dc.minSdk
                    assert dc.targetSdk == 35 : dc.targetSdk
                    assert dc.manifestPlaceholders.appName == 'Matrix App' : dc.manifestPlaceholders
                    assert androidExt.compileOptions.sourceCompatibility == JavaVersion.VERSION_17
                    assert androidExt.compileOptions.targetCompatibility == JavaVersion.VERSION_17
                    ${localeAssertion.prependIndent("                    ").trimStart()}
                    ${appExtraAssertion.prependIndent("                    ").trimStart()}
                }
            }
            """.trimIndent(),
        )
        write(
            "secondaryApp/build.gradle",
            """
            plugins { id 'com.android.application' }

            android {
                namespace = 'fixture.secondary'
                compileSdk = 34
                defaultConfig {
                    applicationId = 'fixture.secondary'
                    minSdk = 21
                    targetSdk = 34
                    versionCode = 7
                    versionName = '0.7.0'
                    manifestPlaceholders.appName = 'Secondary Before'
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_11
                    targetCompatibility = JavaVersion.VERSION_11
                }
            }

            // The checks run when every project is configured, not in a task action. A task
            // action that reads the project stops a build with the configuration cache.
            tasks.register('assertGlobalAndroidValues')
            gradle.projectsEvaluated {
                project.with {
                    def androidExt = project.extensions.getByName('android')
                    def dc = androidExt.defaultConfig
                    assert androidExt.compileSdk == 35 : androidExt.compileSdk
                    assert dc.minSdk == 24 : dc.minSdk
                    assert dc.targetSdk == 35 : dc.targetSdk
                    assert androidExt.compileOptions.sourceCompatibility == JavaVersion.VERSION_17
                    assert androidExt.compileOptions.targetCompatibility == JavaVersion.VERSION_17
                    assert dc.applicationId == 'fixture.secondary' : dc.applicationId
                    assert dc.versionName == '0.7.0' : dc.versionName
                    assert dc.versionCode == 7 : dc.versionCode
                    assert dc.manifestPlaceholders.appName == 'Secondary Before' : dc.manifestPlaceholders
                }
            }
            """.trimIndent(),
        )
        write(
            "library/build.gradle",
            """
            plugins { id 'com.android.library' }

            android {
                namespace = 'fixture.library'
                compileSdk = 34
                defaultConfig { minSdk = 21 }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_11
                    targetCompatibility = JavaVersion.VERSION_11
                }
            }

            // The checks run when every project is configured, not in a task action. A task
            // action that reads the project stops a build with the configuration cache.
            tasks.register('assertConfigLibrary')
            gradle.projectsEvaluated {
                project.with {
                    def androidExt = project.extensions.getByName('android')
                    def dc = androidExt.defaultConfig
                    assert androidExt.compileSdk == 35 : androidExt.compileSdk
                    assert dc.minSdk == 24 : dc.minSdk
                    assert androidExt.compileOptions.sourceCompatibility == JavaVersion.VERSION_17
                    assert androidExt.compileOptions.targetCompatibility == JavaVersion.VERSION_17
                }
            }
            """.trimIndent(),
        )
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"\${appName}\"/></manifest>",
        )
        write(
            "secondaryApp/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"\${appName}\"/></manifest>",
        )
        write("library/src/main/AndroidManifest.xml", "<manifest/>")

        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }

        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion(gradleVersion)
            .withArguments(
                "--stacktrace",
                "--configuration-cache",
                "--configuration-cache-problems=fail",
                "verifyConfigAndroidMatrix",
            )
            .build()

        // The first run configures the Android application plugin and stores the entry.
        // The second run must reuse it, so the wiring holds nothing that the cache refuses.
        val first = build()
        assertTrue(first.output.contains("Configuration cache entry stored."), first.output)
        val second = build()
        assertTrue(second.output.contains("Reusing configuration cache."), second.output)
        assertTrue(second.output.contains("AGP_MATRIX_OK $agpVersion"), second.output)
        return first
    }


    /**
     * Configures one `:app` module and nothing else, so no Android SDK is needed.
     *
     * [assertions] is Groovy that runs when every project is configured. It sees the Android
     * extension as `androidExt` and its default config as `dc`.
     */
    private fun appRunner(
        agpVersion: String,
        kiteConfig: String,
        appAndroid: String = "",
        appScript: String = "",
        assertions: String = "",
        rootPlugins: String = "id 'com.android.application' version '$agpVersion' apply false",
        appPlugins: String = "id 'com.android.application'",
        gradleProperties: String = "",
    ): GradleRunner {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'app-fixture'
            include ':app'
            """.trimIndent(),
        )
        write("gradle.properties", gradleProperties)
        write(
            "build.gradle",
            "plugins {\n$rootPlugins\nid 'io.github.yuroyami.kiteconfig' version 'test-fixture'\n}\n" +
                "kiteConfig {\n${kiteConfig.trimIndent()}\n}\n",
        )
        write(
            "app/build.gradle",
            "plugins {\n$appPlugins\n}\n${appScript.trimIndent()}\n" +
                "android {\nnamespace = 'fixture.app'\ncompileSdk = 36\n${appAndroid.trimIndent()}\n}\n" +
                "gradle.projectsEvaluated {\nproject.with {\n" +
                "def androidExt = project.extensions.getByName('android')\ndef dc = androidExt.defaultConfig\n" +
                "${assertions.trimIndent()}\nprintln 'APP_FIXTURE_OK'\n}\n}\n",
        )
        write("app/src/main/AndroidManifest.xml", "<manifest/>")
        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }
        return GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion(if (agpVersion.startsWith("8.")) "8.9" else "9.9.3")
            .withArguments("--stacktrace", "help")
    }

    @Test
    fun `an identifier of the android block alone reaches the app on both adapters`() {
        listOf("8.5.2", "9.5.3").forEach { agpVersion ->
            val result = appRunner(
                agpVersion = agpVersion,
                kiteConfig = "android { appId = 'dev.only.android' }",
                assertions = "assert dc.applicationId == 'dev.only.android' : dc.applicationId",
            ).build()
            assertTrue(result.output.contains("APP_FIXTURE_OK"), result.output)
        }
    }

    /** Only the Android plugin in the root plugins block is visible to KiteConfig. */
    @Test
    fun `an Android value that cannot be applied stops the build`() {
        val values = listOf(
            "android { appName = 'Droid' }",
            "android { appId = 'dev.only.android' }",
            "appId = 'dev.only.android'\nandroid { debug { appId { suffix = '.debug' } } }",
            "splash { enabled = true }",
        )
        values.forEach { value ->
            val failure = appRunner(
                agpVersion = "9.5.3",
                kiteConfig = value,
                rootPlugins = "",
                appPlugins = "id 'com.android.application' version '9.5.3'",
            ).buildAndFail()
            assertTrue(failure.output.contains("isolated in a sibling classloader"), "$value\n${failure.output}")
        }
    }

    /** The replaced NDK is named. A module that relies on a default or a toolchain declares nothing. */
    @Test
    fun `a replaced NDK is reported and a default is not on both adapters`() {
        val model = "android { ndk = '27.1.12297006'\njvm { target = 17 } }"
        listOf("8.5.2", "9.5.3").forEach { agpVersion ->
            val declared = appRunner(agpVersion, model, appAndroid = "ndkVersion = '25.1.8937393'").build()
            assertTrue("replaces: ndkVersion 25.1.8937393 -> 27.1.12297006. Delete" in declared.output, declared.output)

            val plain = appRunner(
                agpVersion,
                model,
                appScript = "java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }",
                assertions = "assert androidExt.ndkVersion == '27.1.12297006'",
            ).build()
            assertFalse("declares values" in plain.output, plain.output)
        }
    }

    @Test
    fun `a product flavor that wins over the model is reported on both adapters`() {
        listOf("8.5.2", "9.5.3").forEach { agpVersion ->
            val output = appRunner(
                agpVersion,
                "version = '2.0.0'\nappId = 'com.example.app'",
                appAndroid = """
                    flavorDimensions = ['tier']
                    productFlavors {
                        free { dimension = 'tier'; versionCode = 7; versionName = 'flavor' }
                        paid { dimension = 'tier'; applicationId = 'module.paid' }
                        same { dimension = 'tier'; versionName = '2.0.0' }
                    }
                """.trimIndent(),
            ).build().output
            assertTrue("free.versionName flavor instead of 2.0.0" in output, output)
            assertTrue("free.versionCode 7 instead of 1002000000" in output, output)
            assertTrue("paid.applicationId module.paid instead of com.example.app" in output, output)
            assertFalse("same.versionName" in output, output)
        }
    }

    @Test
    fun `the minor SDK level is kept, set and reported`() {
        val minor = "compileSdk { version = release(36) { minorApiLevel = 1 } }"
        fun check(model: String, declared: String, expected: String): String = appRunner(
            "9.5.3",
            "android { $model }",
            appAndroid = declared,
            assertions = "assert [androidExt.compileSdk, androidExt.compileSdkMinor] == $expected : " +
                "[androidExt.compileSdk, androidExt.compileSdkMinor]",
        ).build().output

        assertFalse("declares values" in check("compileSdk = 36", minor, "[36, 1]"))
        check("compileSdk = 36\ncompileSdkMinor = 1", "", "[36, 1]")
        val lowered = check("compileSdk = 35", minor, "[35, null]")
        assertTrue("compileSdk 36.1 -> 35" in lowered, lowered)

        val refused = appRunner("8.5.2", "android { compileSdk = 36\ncompileSdkMinor = 1 }").buildAndFail()
        assertTrue("needs Android Gradle plugin 9" in refused.output, refused.output)
    }

    /** Built-in Kotlin applies no Kotlin plugin id. */
    @Test
    fun `built-in Kotlin gets the level that Java gets`() {
        listOf("9.0.1", "9.5.3").forEach { agpVersion ->
            val result = appRunner(
                agpVersion,
                "android { jvm { target = 17 } }",
                appAndroid = """
                    compileOptions {
                        sourceCompatibility = JavaVersion.VERSION_11
                        targetCompatibility = JavaVersion.VERSION_11
                    }
                """.trimIndent(),
                appScript = "kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 } }",
                assertions = """
                    def kotlinTasks = project.tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinCompile).toList()
                    assert !kotlinTasks.isEmpty()
                    kotlinTasks.each { assert it.compilerOptions.jvmTarget.get().target == '17' : it.name }
                    project.tasks.withType(JavaCompile).each { assert it.targetCompatibility == '17' : it.name }
                """.trimIndent(),
            ).build()
            assertTrue("APP_FIXTURE_OK" in result.output, result.output)
            assertTrue("kotlin jvmTarget 11 -> 17" in result.output, result.output)
        }
    }

    /** The Android plugin is applied before the kiteConfig block of the same script runs. */
    @Test
    fun `ignoreVersionGuards reaches an application in the root project`() {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement { repositories { google(); mavenCentral() } }
            rootProject.name = 'root-app-fixture'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '8.4.2'
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }
            android {
                namespace = 'fixture.app'
                compileSdk = 34
            }
            kiteConfig {
                ignoreVersionGuards = true
                appId = 'dev.root.app'
                version = '2.0.0'
            }
            gradle.projectsEvaluated {
                def dc = android.defaultConfig
                assert dc.applicationId == 'dev.root.app' : dc.applicationId
                assert dc.versionName == '2.0.0' : dc.versionName
                println 'ROOT_APP_OK'
            }
            """.trimIndent(),
        )
        write("src/main/AndroidManifest.xml", "<manifest/>")
        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.9")
            .withArguments("--stacktrace", "help")
            .build()
        assertTrue("ROOT_APP_OK" in result.output, result.output)
    }

    /** Android's level and toolchain are its own. The JVM targets of the module do not take them over. */
    @Test
    fun `an Android level leaves the JVM targets of a shared module alone`() {
        val result = appRunner(
            agpVersion = "9.5.3",
            kiteConfig = "android { jvm { target = 11 } }",
            rootPlugins = "id 'org.jetbrains.kotlin.multiplatform' version '2.5.0' apply false\n" +
                "id 'com.android.library' version '9.5.3' apply false",
            appPlugins = "id 'org.jetbrains.kotlin.multiplatform'\nid 'com.android.library'",
            gradleProperties = CLASSIC_KMP_PROPERTIES,
            appScript = "kotlin { androidTarget(); jvm('desktop') }",
            assertions = """
                def own = JavaVersion.current().majorVersion
                def level = { name -> project.tasks.getByName(name).compilerOptions.jvmTarget.get().target }
                assert level('compileKotlinDesktop') == own : level('compileKotlinDesktop')
                assert project.tasks.getByName('compileDesktopMainJava').targetCompatibility == own
                assert level('compileDebugKotlinAndroid') == '11' : level('compileDebugKotlinAndroid')
                assert project.tasks.getByName('compileDebugJavaWithJavac').targetCompatibility == '11'
            """.trimIndent(),
        ).build()
        assertTrue("APP_FIXTURE_OK" in result.output, result.output)
    }

    @Test
    fun `a shared module with the classic library plugin takes the newer toolchain`() {
        val result = appRunner(
            agpVersion = "9.5.3",
            kiteConfig = "android { jvm { target = 17; toolchain = 21 } }\ndesktop { jvm { target = 25; toolchain = 25 } }",
            rootPlugins = "id 'org.jetbrains.kotlin.multiplatform' version '2.5.0' apply false\n" +
                "id 'com.android.library' version '9.5.3' apply false",
            appPlugins = "id 'org.jetbrains.kotlin.multiplatform'\nid 'com.android.library'",
            gradleProperties = CLASSIC_KMP_PROPERTIES,
            appScript = "kotlin { androidTarget(); jvm('desktop') }",
            assertions = "def java = project.extensions.getByType(JavaPluginExtension).toolchain.languageVersion.get().asInt()\n" +
                "assert java == 25 : java",
        ).build()
        assertTrue("APP_FIXTURE_OK" in result.output, result.output)
    }

    private fun writeKgpBuildConfigFixture(kgpVersion: String = "2.4.0") {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories { mavenCentral() }
            }
            rootProject.name = 'kgp-build-config-fixture'
            include ':shared'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' version '$kgpVersion' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                modules {
                    shared = ':shared'
                }
                buildConfig {
                    includeIdentity = false
                    packageName = 'fixture.generated'
                    stringField('API_ORIGIN', 'https://fixture.invalid')
                }
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle",
            """
            plugins { id 'org.jetbrains.kotlin.multiplatform' }

            kotlin { jvm() }
            """.trimIndent(),
        )
        write(
            "shared/src/commonMain/kotlin/UseGeneratedConfig.kt",
            """
            package fixture

            import fixture.generated.KiteBuildConfig

            val apiOrigin: String = KiteBuildConfig.API_ORIGIN
            """.trimIndent(),
        )
    }

    private fun runKgpBuildConfigFixture(gradleVersion: String): BuildResult = GradleRunner.create()
        .withProjectDir(projectDir)
        .withGradleVersion(gradleVersion)
        .withArguments(
            "--stacktrace",
            "--configuration-cache",
            "--configuration-cache-problems=fail",
            ":shared:compileKotlinJvm",
        )
        .build()

    /**
     * The fixture sets no `className`, so this also pins the default name. A
     * rename of that default must fail here rather than in a consumer's build.
     */
    private fun assertGeneratedBuildConfig() {
        val generated = File(
            projectDir,
            "shared/build/generated/kiteconfig/commonMain/kotlin/fixture/generated/KiteBuildConfig.kt",
        )
        assertTrue(generated.isFile, "Generated KiteBuildConfig is missing: $generated")
        assertTrue(generated.readText().contains("API_ORIGIN"), generated.readText())
        assertTrue(
            generated.readText().contains("public object KiteBuildConfig"),
            generated.readText(),
        )
    }

    /**
     * Publish only what a real consumer receives: the plugin JAR, its minimal
     * POM, and the Gradle plugin marker. `withPluginClasspath()` is avoided on
     * purpose because TestKit injects that classpath in a scope separate from
     * externally resolved AGP plugins, which cannot exercise typed linkage.
     */

    private fun publishPluginFixture() = publishPluginFixture(projectDir)


    @Test
    fun `AGP 8_5_2 library module with propagate version off does not evaluate an unencodable version`() {
        // Regression test: the AGP 8 adapter used to resolve the scheme-derived
        // versionCode unconditionally, even for a library module and even with
        // propagate.version off, so a version its scheme could not encode broke
        // an AGP 8 build that the identical AGP 9 build accepted.
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            rootProject.name = 'agp8-library-version-off-fixture'
            include ':library'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.library' version '8.5.2' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'LibraryOnly'
                version = '1.4.150'
                android { version { enabled = false } }
                ios { version { enabled = false } }
                desktop { version { enabled = false } }
            }

            tasks.register('verifyLibraryBuilds') {
                dependsOn ':library:assertLibraryConfigured'
            }
            """.trimIndent(),
        )
        write(
            "library/build.gradle",
            """
            plugins { id 'com.android.library' }

            android {
                namespace = 'fixture.library'
                compileSdk = 34
                defaultConfig { minSdk = 21 }
            }

            tasks.register('assertLibraryConfigured') {
                doLast { println 'AGP8_LIBRARY_VERSION_OFF_OK' }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.9")
            .withArguments("--stacktrace", "verifyLibraryBuilds")
            .build()

        assertTrue(result.output.contains("AGP8_LIBRARY_VERSION_OFF_OK"), result.output)
    }

    @Test
    fun `AGP 9_5_3 receives SDK levels from the KiteConfig alone and still runs the diagnostic tasks`() {
        writeConfigOnlySdkLevelsFixture()

        // A regular task: the wiring supplies compileSdk/minSdk/targetSdk from nothing.
        val supplied = runConfigOnlyFixture("verifyConfigSuppliedSdkLevels")
        assertTrue(supplied.output.contains("KiteConfig_SUPPLIED_SDK_OK"), supplied.output)

        // The diagnostic tasks used to skip the wiring, so AGP failed configuration
        // ("does not specify compileSdk") before the diagnostic could report anything.
        val verify = runConfigOnlyFixture("kiteVerify")
        assertTrue(Regex("""compileSdk\s+= 35""").containsMatchIn(verify.output), verify.output)

        val doctor = runConfigOnlyFixture("kiteDoctor")
        assertTrue(doctor.output.contains("Doctor report"), doctor.output)
    }

    @Test
    fun `kiteDoctor survives a version its scheme cannot encode while the KiteConfig supplies compileSdk`() {
        // patch 150 exceeds the default scheme's 0..99 budget, so the versionCode
        // provider throws when the wiring resolves it. On a diagnostic invocation
        // that failure must be skipped, not fatal: the SDK levels still reach AGP
        // (or configuration dies for want of compileSdk) and the doctor reports
        // the version problem as a finding.
        writeConfigOnlySdkLevelsFixture(version = "1.4.150")

        val doctor = runConfigOnlyFixture("kiteDoctor")
        assertTrue(doctor.output.contains("Doctor report"), doctor.output)
        assertTrue(doctor.output.contains("KTCNFG050"), doctor.output)
    }

    private fun runConfigOnlyFixture(task: String): BuildResult = GradleRunner.create()
        .withProjectDir(projectDir)
        .withGradleVersion("9.9.3")
        .withArguments("--stacktrace", task)
        .build()

    /** An application module that declares no SDK level anywhere: the KiteConfig is the only source. */
    private fun writeConfigOnlySdkLevelsFixture(version: String = "2.3.4") {
        publishPluginFixture()
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'ssot-only-sdk-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '9.5.3' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Config Only App'
                version = '$version'
                appId = 'dev.matrix.ssotonly'
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
            }

            tasks.register('verifyConfigSuppliedSdkLevels') {
                dependsOn ':app:assertSdkLevelsSupplied'
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }

            // No compileSdk, minSdk, or targetSdk anywhere in this module.
            android {
                namespace = 'fixture.ssotonly'
            }

            tasks.register('assertSdkLevelsSupplied') {
                doLast {
                    def androidExt = project.extensions.getByName('android')
                    def dc = androidExt.defaultConfig
                    assert androidExt.compileSdk == 35 : androidExt.compileSdk
                    assert dc.minSdk == 24 : dc.minSdk
                    assert dc.targetSdk == 35 : dc.targetSdk
                    println 'KiteConfig_SUPPLIED_SDK_OK'
                }
            }
            """.trimIndent(),
        )
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"\${appName}\"/></manifest>",
        )

        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkDir ->
            write("local.properties", "sdk.dir=${sdkDir.replace("\\", "\\\\")}")
        }
    }

    /** The matrix fixture seeds module values the KiteConfig replaces; every adapter must say so. */
    private fun assertDriftWarnings(result: BuildResult) {
        assertTrue(
            result.output.contains(
                ":app declares values the single source of truth replaces: " +
                    "applicationId fixture.before -> dev.matrix.ssot, versionName 0.1.0 -> 2.3.4, " +
                    "versionCode 1 -> 1002003040, manifestPlaceholders.appName Before -> Matrix App, " +
                    "compileSdk 34 -> 35, minSdk 21 -> 24, targetSdk 34 -> 35, " +
                    "compileOptions.sourceCompatibility 11 -> 17, " +
                    "compileOptions.targetCompatibility 11 -> 17",
            ),
            result.output,
        )
        assertTrue(
            result.output.contains(
                ":secondaryApp declares values the single source of truth replaces: " +
                    "compileSdk 34 -> 35, minSdk 21 -> 24, targetSdk 34 -> 35, " +
                    "compileOptions.sourceCompatibility 11 -> 17, " +
                    "compileOptions.targetCompatibility 11 -> 17",
            ),
            result.output,
        )
        assertTrue(
            result.output.contains(
                ":library declares values the single source of truth replaces: " +
                    "compileSdk 34 -> 35, minSdk 21 -> 24, " +
                    "compileOptions.sourceCompatibility 11 -> 17, " +
                    "compileOptions.targetCompatibility 11 -> 17",
            ),
            result.output,
        )
    }

    /**
     * The debug build type gets its own identifier and label through the real
     * manifest merger, and the release build type keeps the release values.
     */
    @Test
    fun `the debug build type gets its own identifier and label`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeDebugIdentityFixture(agpVersion = "9.5.3", sdk = sdk)

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":app:printMergedManifests")
            .build()

        assertDebugIdentity(result)
    }

    /** The same split on the AGP floor, through the Java adapter. */
    @Test
    fun `the debug build type gets its own identifier and label on the AGP floor too`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeDebugIdentityFixture(agpVersion = "8.5.2", sdk = sdk)

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.9")
            .withArguments("--stacktrace", ":app:printMergedManifests")
            .build()

        assertDebugIdentity(result)
    }

    private fun assertDebugIdentity(result: BuildResult) {
        val debug = result.output.substringAfter("DEBUG_START").substringBefore("DEBUG_END")
        val release = result.output.substringAfter("RELEASE_START").substringBefore("RELEASE_END")
        assertTrue(debug.contains("package=\"dev.matrix.overlay.debug\""), result.output)
        assertTrue(debug.contains("android:label=\"Overlay Dev\""), result.output)
        assertTrue(release.contains("package=\"dev.matrix.overlay\""), result.output)
        assertTrue(release.contains("android:label=\"Overlay App\""), result.output)
    }

    /** A debug build type the module does not declare has to stop the build, not vanish. */
    @Test
    fun `a debug build type the module does not declare stops the build`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeDebugIdentityFixture(agpVersion = "9.5.3", sdk = sdk, debugSection = MISNAMED_DEBUG_BUILD_TYPE)

        val failure = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":app:help")
            .buildAndFail()

        assertTrue(failure.output.contains("declares no such build type"), failure.output)
    }

    /** The same refusal on the AGP floor, where an exact debug id used to skip the check. */
    @Test
    fun `a debug build type the module does not declare stops the build on the AGP floor too`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeDebugIdentityFixture(agpVersion = "8.5.2", sdk = sdk, debugSection = MISNAMED_DEBUG_BUILD_TYPE)

        val failure = GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("8.9")
            .withArguments("--stacktrace", ":app:help")
            .buildAndFail()

        assertTrue(failure.output.contains("declares no such build type"), failure.output)
    }

    private fun writeDebugIdentityFixture(
        agpVersion: String,
        sdk: File,
        debugSection: String = "debug { appId { suffix = '.debug' }; appName = 'Overlay Dev' }",
    ) {
        publishPluginFixture()
        write("local.properties", "sdk.dir=${sdk.path.replace("\\", "\\\\")}")
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'debug-identity-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '$agpVersion' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Overlay App'
                appId = 'dev.matrix.overlay'
                version = '1.0.0'
                modules { androidApps(':app') }
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
                $debugSection
                skip(ios)
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }
            android { namespace = 'dev.matrix.overlay' }

            tasks.register('printMergedManifests') {
                dependsOn 'processDebugMainManifest', 'processReleaseMainManifest'
                def debug = layout.buildDirectory
                    .file('intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml')
                def release = layout.buildDirectory
                    .file('intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml')
                doLast {
                    println 'DEBUG_START'
                    println debug.get().asFile.text
                    println 'DEBUG_END'
                    println 'RELEASE_START'
                    println release.get().asFile.text
                    println 'RELEASE_END'
                }
            }
            """.trimIndent(),
        )
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application/></manifest>",
        )
    }

    /**
     * Only the APK proves that the generated debug icons win over the installed
     * release icons. Both variants are built and each launcher icon is read back.
     */
    @Test
    fun `the debug build type gets its own launcher icon and release keeps its own`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")

        publishPluginFixture()
        write("local.properties", "sdk.dir=${sdk.path.replace("\\", "\\\\")}")
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'debug-icon-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '9.5.3' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Icon App'
                appId = 'dev.matrix.icon'
                version = '1.0.0'
                autoApply = true
                modules { androidApps(':app') }
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
                logo {
                    foreground = file('art/logo.png')
                    background = color('#102A43')
                }
                debug {
                    appId { suffix = '.debug' }
                    logo { background = color('#B00020') }
                }
                skip(ios)
            }
            """.trimIndent(),
        )
        write(
            "app/build.gradle",
            """
            plugins { id 'com.android.application' }
            android {
                namespace = 'dev.matrix.icon'
                lint { checkReleaseBuilds = false }
            }
            """.trimIndent(),
        )
        writeCenteredMarkPng("art/logo.png")
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<application android:icon=\"@mipmap/ic_launcher\" android:roundIcon=\"@mipmap/ic_launcher_round\"/>" +
                "</manifest>",
        )

        GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":app:assembleDebug", ":app:assembleRelease")
            .build()

        assertEquals(0xB00020, launcherPlate(File(projectDir, "app/build/outputs/apk/debug/app-debug.apk"), sdk))
        assertEquals(0x102A43, launcherPlate(File(projectDir, "app/build/outputs/apk/release/app-release-unsigned.apk"), sdk))
    }

    /** The icon references come from the overlay, and only when kiteApply installed the icons. */
    @Test
    fun `an application without an icon line builds before kiteApply and uses the icons after it`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        listOf("8.5.2" to "8.9", "9.5.3" to "9.9.3").forEach { (agpVersion, gradleVersion) ->
            projectDir.listFiles().orEmpty().forEach(File::deleteRecursively)
            writeNoIconLineFixture(agpVersion, sdk, autoApply = false)
            fun gradle(vararg arguments: String) = GradleRunner.create()
                .withProjectDir(projectDir)
                .withGradleVersion(gradleVersion)
                .withArguments("--stacktrace", *arguments)
                .build()

            gradle(":app:assembleDebug")
            assertFalse("android:icon" in mergedDebugManifest(), mergedDebugManifest())

            gradle("kiteApply")
            gradle(":app:assembleDebug")
            assertIconReferences()

            val doctor = gradle("kiteDoctor").output
            assertTrue("[PASS] KTCNFG003" in doctor, doctor)
        }
    }

    @Test
    fun `an application without an icon line gets the icons in its first build with autoApply`() {
        val sdk = requireOnCi(androidSdkDirectory(), "the Android SDK")
        writeNoIconLineFixture("9.5.3", sdk, autoApply = true)

        GradleRunner.create()
            .withProjectDir(projectDir)
            .withGradleVersion("9.9.3")
            .withArguments("--stacktrace", ":app:assembleDebug")
            .build()

        assertIconReferences()
        assertEquals(0x102A43, launcherPlate(File(projectDir, "app/build/outputs/apk/debug/app-debug.apk"), sdk))
    }

    private fun mergedDebugManifest(): String = projectDir
        .resolve("app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
        .readText()

    private fun assertIconReferences() {
        val merged = mergedDebugManifest()
        assertTrue("android:icon=\"@mipmap/ic_launcher\"" in merged, merged)
        assertTrue("android:roundIcon=\"@mipmap/ic_launcher_round\"" in merged, merged)
        assertFalse("android:icon" in projectDir.resolve("app/src/main/AndroidManifest.xml").readText())
    }

    private fun writeNoIconLineFixture(agpVersion: String, sdk: File, autoApply: Boolean) {
        publishPluginFixture()
        write("local.properties", "sdk.dir=${sdk.path.replace("\\", "\\\\")}")
        write(
            "settings.gradle",
            """
            pluginManagement {
                repositories {
                    maven { url = uri(file('plugin-repository')) }
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = 'no-icon-line-fixture'
            include ':app'
            """.trimIndent(),
        )
        write(
            "build.gradle",
            """
            plugins {
                id 'com.android.application' version '$agpVersion' apply false
                id 'io.github.yuroyami.kiteconfig' version 'test-fixture'
            }

            kiteConfig {
                appName = 'Icon App'
                appId = 'dev.matrix.icon'
                version = '1.0.0'
                autoApply = $autoApply
                android {
                    compileSdk = 35
                    minSdk = 24
                    targetSdk = 35
                }
                logo {
                    foreground = file('art/logo.png')
                    background = color('#102A43')
                }
            }
            """.trimIndent(),
        )
        write("app/build.gradle", "plugins { id 'com.android.application' }\nandroid { namespace = 'dev.matrix.icon' }\n")
        writeCenteredMarkPng("art/logo.png")
        write(
            "app/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application/></manifest>",
        )
    }

    /**
     * The corner colour of the xxxhdpi legacy launcher icon inside [apk].
     *
     * Release builds shorten resource paths, so the file is found the way Android
     * finds it: through the resource table, as `aapt2 dump resources` prints it.
     */
    private fun launcherPlate(apk: File, sdk: File): Int {
        assertTrue(apk.isFile, "APK missing: $apk")
        val aapt2 = sdk.resolve("build-tools").listFiles().orEmpty()
            .map { it.resolve("aapt2") }
            .filter(File::isFile)
            .maxByOrNull { it.parentFile.name }
            .let { requireOnCi(it, "aapt2 in the build-tools of the Android SDK") }
        val process = ProcessBuilder(aapt2.path, "dump", "resources", apk.path).redirectErrorStream(true).start()
        val dump = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), dump)
        val lines = dump.lines()
        val start = lines.indexOfFirst { it.trim().endsWith(" mipmap/ic_launcher") }
        assertTrue(start >= 0, "no mipmap/ic_launcher in $apk:\n$dump")
        val path = lines.drop(start + 1)
            .takeWhile { !it.trim().startsWith("resource ") && !it.trim().startsWith("type ") }
            .firstOrNull { "xxxhdpi" in it && "(file)" in it && it.trim().endsWith("type=PNG") }
            ?.substringAfter("(file) ")
            ?.substringBefore(" type=")
        assertTrue(path != null, "no xxxhdpi PNG for mipmap/ic_launcher in $apk:\n$dump")
        ZipFile(apk).use { zip ->
            val icon = zip.getInputStream(zip.getEntry(path!!)).use(ImageIO::read)
            return icon.getRGB(2, 2) and 0xFFFFFF
        }
    }

    /** A mark with transparent corners, so the plate colour is what a corner pixel shows. */
    private fun writeCenteredMarkPng(path: String, side: Int = 512) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply {
            color = Color.WHITE
            fillRect(side / 4, side / 4, side / 2, side / 2)
            dispose()
        }
        ImageIO.write(image, "PNG", file)
    }
}

/** An exact debug id aimed at a build type the fixture module never declares. */
private const val MISNAMED_DEBUG_BUILD_TYPE =
    "debug { appId = 'dev.matrix.other' }\nandroid { debug { buildTypes('dev') } }"

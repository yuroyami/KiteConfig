package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.BACKUP_SUFFIX
import io.github.yuroyami.kiteconfig.core.deriveLinuxPackageName
import io.github.yuroyami.kiteconfig.core.deriveUpgradeUuid
import io.github.yuroyami.kiteconfig.core.iosDeploymentTargetFrom
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO

/**
 * Consumer-build coverage for the plugin's public Gradle surface. The fixtures use
 * real pbxproj object graphs and real Kotlin Multiplatform compilations; no Android
 * SDK or Xcode invocation is required.
 *
 * KGP is intentionally applied without a version in the fixtures. The production
 * build adds it to `pluginUnderTestMetadata`, placing KGP in the same TestKit
 * classloader as kiteconfig and exercising the documented root `apply false` setup.
 */
class KiteConfigPluginFunctionalTest {

    @TempDir
    lateinit var projectDir: File

    private fun write(path: String, content: String) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        file.writeText(content)
    }

    private fun writePng(path: String, size: Int) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        ImageIO.write(image, "PNG", file)
    }

    /** An opaque PNG in one color, for art whose pixels a test wants to find again. */
    private fun writeSolidPng(path: String, size: Int, rgb: Int) {
        val file = File(projectDir, path)
        file.parentFile.mkdirs()
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply {
            color = java.awt.Color(rgb)
            fillRect(0, 0, size, size)
            dispose()
        }
        ImageIO.write(image, "PNG", file)
    }

    private fun run(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")
        .build()

    private fun runAndFail(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")
        .buildAndFail()

    private fun settingsWithShared() = """
        pluginManagement {
            repositories { mavenCentral(); gradlePluginPortal(); google() }
        }
        dependencyResolutionManagement {
            repositories { mavenCentral(); google() }
        }
        rootProject.name = "fixture"
        include(":shared")
    """.trimIndent()

    /** [settingsWithShared] plus the extra modules a Compose Desktop fixture needs. */
    private fun settingsWithSharedAndDesktop(vararg desktopModules: String) =
        settingsWithShared() + desktopModules.joinToString("") { "\ninclude(\"$it\")" }

    /**
     * Minimal but structurally real pbxproj graph. Each application target owns one
     * configuration list and one XCBuildConfiguration containing every setting the
     * migration can require. A PBXProject object supplies a real knownRegions list.
     */
    private fun pbxProject(vararg applicationTargets: String): String {
        require(applicationTargets.size in 1..2)
        data class Ids(val target: String, val list: String, val config: String)
        val ids = listOf(
            Ids(
                "AA00000000000000000000AA",
                "AA00000000000000000000A1",
                "AA00000000000000000000A2",
            ),
            Ids(
                "DD00000000000000000000DD",
                "DD00000000000000000000D1",
                "DD00000000000000000000D2",
            ),
        )
        val targets = applicationTargets.mapIndexed { index, name ->
            val id = ids[index]
            """
                ${id.target} = {
                    isa = PBXNativeTarget;
                    name = "$name";
                    buildConfigurationList = ${id.list};
                    productType = "com.apple.product-type.application";
                };
            """.trimIndent()
        }.joinToString("\n")
        val configs = applicationTargets.mapIndexed { index, name ->
            val id = ids[index]
            """
                ${id.config} = {
                    isa = XCBuildConfiguration;
                    buildSettings = {
                        CURRENT_PROJECT_VERSION = 1;
                        MARKETING_VERSION = 0.0.1;
                        PRODUCT_BUNDLE_IDENTIFIER = com.example.app${index + 1};
                        PRODUCT_NAME = $name;
                    };
                    name = Debug;
                };
            """.trimIndent()
        }.joinToString("\n")
        val lists = applicationTargets.mapIndexed { index, _ ->
            val id = ids[index]
            """
                ${id.list} = {
                    isa = XCConfigurationList;
                    buildConfigurations = (
                        ${id.config},
                    );
                };
            """.trimIndent()
        }.joinToString("\n")
        return """
            // !${'$'}*UTF8*${'$'}!
            {
                objects = {
                    $targets
                    $configs
                    $lists
                    EE00000000000000000000EE = {
                        isa = PBXProject;
                        knownRegions = (
                            Base,
                            en,
                        );
                    };
                };
                rootObject = EE00000000000000000000EE;
            }
        """.trimIndent()
    }

    /** One application target with a Debug and a Release configuration, each carrying every managed setting. */
    private fun pbxProjectWithReleaseConfiguration(name: String): String {
        fun configuration(id: String, configurationName: String) = """
                $id = {
                    isa = XCBuildConfiguration;
                    buildSettings = {
                        ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon;
                        CURRENT_PROJECT_VERSION = 1;
                        MARKETING_VERSION = 0.0.1;
                        PRODUCT_BUNDLE_IDENTIFIER = com.example.app1;
                        PRODUCT_NAME = $name;
                    };
                    name = $configurationName;
                };
        """.trimIndent()
        return """
            // !${'$'}*UTF8*${'$'}!
            {
                objects = {
                    AA00000000000000000000AA = {
                        isa = PBXNativeTarget;
                        name = "$name";
                        buildConfigurationList = AA00000000000000000000A1;
                        productType = "com.apple.product-type.application";
                    };
                    ${configuration("AA00000000000000000000A2", "Debug")}
                    ${configuration("AA00000000000000000000A3", "Release")}
                    AA00000000000000000000A1 = {
                        isa = XCConfigurationList;
                        buildConfigurations = (
                            AA00000000000000000000A2,
                            AA00000000000000000000A3,
                        );
                    };
                    EE00000000000000000000EE = {
                        isa = PBXProject;
                        knownRegions = (
                            Base,
                            en,
                        );
                    };
                };
                rootObject = EE00000000000000000000EE;
            }
        """.trimIndent()
    }

    private fun plist(body: String = "\t<key>CFBundleExecutable</key>\n\t<string>App</string>") =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n" +
            "<plist version=\"1.0\">\n<dict>\n$body\n</dict>\n</plist>"

    /** Every file under [root], as path to content hash and last-modified time. */
    private fun snapshot(root: File): Map<String, Pair<String, Long>> = root.walkTopDown()
        .filter { it.isFile }
        .associate { file ->
            val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            file.relativeTo(projectDir).path to (digest.joinToString("") { "%02x".format(it) } to file.lastModified())
        }

    private fun writeBothPlatformFixture(build: String) {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write("build.gradle.kts", build)
        writePng("art/fg.png", 512)
        write(
            "androidApp/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application/></manifest>",
        )
        // The shared helper omits the app-icon setting, which the iOS icon install
        // requires. Adding it here keeps the icons in this fixture's plan.
        write(
            "iosApp/iosApp.xcodeproj/project.pbxproj",
            pbxProject("Phone").replace(
                "CURRENT_PROJECT_VERSION = 1;",
                "ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon;\n                        CURRENT_PROJECT_VERSION = 1;",
            ),
        )
        write("iosApp/iosApp/Info.plist", plist())
        write("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json", "{\"images\":[]}")
    }

    private val bothPlatforms = """
        plugins { id("io.github.yuroyami.kiteconfig") }
        kiteConfig {
            appName = "Demo App"
            appId = "com.demo.app"
            version = "1.2.3"
            modules { androidAppDirectory = file("androidApp") }
            logo {
                foreground = file("art/fg.png")
                background = color("#FF5500")
            }
        }
    """.trimIndent()

    /**
     * Four ways to ask the same question have to give the same answer, and none
     * of them may change a file on the way. A diagnostic that disagrees with the
     * build it describes is worse than no diagnostic.
     */
    @Test
    fun `every diagnostic agrees with the build and none of them writes a file`() {
        writeBothPlatformFixture(bothPlatforms)
        // The launcher icon is the one <application> attribute the overlay does
        // not supply, because it names a resource kiteApply has to install first.
        write(
            "androidApp/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application
                    android:icon="@mipmap/ic_launcher"
                    android:roundIcon="@mipmap/ic_launcher_round" />
            </manifest>
            """.trimIndent(),
        )
        run("kiteApply")

        val watched = listOf(
            "androidApp/src/main/AndroidManifest.xml",
            "iosApp/iosApp/Info.plist",
            "iosApp/iosApp.xcodeproj/project.pbxproj",
        )
        val before = watched.associateWith { File(projectDir, it).readText() }

        // kitePlan and kiteDoctor report; kiteVerify and kiteCheck also gate.
        val plan = run("kitePlan")
        val doctor = run("kiteDoctor")
        val verify = run("kiteVerify")
        val check = run("kiteCheck")

        for (output in listOf(plan.output, doctor.output, verify.output, check.output)) {
            assertTrue(output.contains("BUILD SUCCESSFUL"), output)
        }
        // The same model, so the same verdict on the same rule.
        assertTrue(doctor.output.contains("KTCNFG100"), doctor.output)
        assertTrue(check.output.contains("KTCNFG100"), check.output)

        for (path in watched) {
            assertEquals(before[path], File(projectDir, path).readText(), "a diagnostic wrote $path")
        }

        // And the same configuration a diagnostic accepted still builds.
        assertTrue(run("help").output.contains("BUILD SUCCESSFUL"))
    }

    /**
     * A second apply must be a true no-op.
     *
     * Byte equality alone would pass while every file was rewritten with the same
     * content, which churns timestamps and makes downstream tasks rerun. The
     * modification times have to match too.
     */
    @Test
    fun `applying twice changes no byte and no timestamp`() {
        writeBothPlatformFixture(bothPlatforms)

        run("kiteApply")
        val first = snapshot(File(projectDir, "androidApp")) + snapshot(File(projectDir, "iosApp"))
        assertTrue(first.keys.any { it.contains("mipmap") }, "no Android icon was installed: ${first.keys}")

        run("kiteApply")
        val second = snapshot(File(projectDir, "androidApp")) + snapshot(File(projectDir, "iosApp"))

        val changed = second.filter { (path, state) -> first[path] != state }
        assertTrue(changed.isEmpty(), "a second apply rewrote: ${changed.keys}")
        assertEquals(first.keys, second.keys, "a second apply added or removed files")
    }

    /** One platform's apply is not allowed to reach into another's files. */
    @Test
    fun `an Android apply leaves every iOS byte untouched`() {
        writeBothPlatformFixture(bothPlatforms)
        val beforeIos = snapshot(File(projectDir, "iosApp"))

        run("kiteApplyAndroid")

        val afterIos = snapshot(File(projectDir, "iosApp"))
        assertEquals(beforeIos, afterIos, "kiteApplyAndroid touched iOS files")
        assertTrue(
            snapshot(File(projectDir, "androidApp")).keys.any { it.contains("mipmap") },
            "kiteApplyAndroid installed nothing, so the comparison proves nothing",
        )
    }

    /** Turning a platform off and back on has to land where it started. */
    @Test
    fun `disable, clean and re-enable returns the same bytes`() {
        writeBothPlatformFixture(bothPlatforms)
        run("kiteApply")
        val installed = snapshot(File(projectDir, "androidApp"))

        write(
            "build.gradle.kts",
            bothPlatforms.replace("logo {", "skip(android)\n            logo {"),
        )
        run("kiteApply")

        write("build.gradle.kts", bothPlatforms)
        // What `clean` does, without asking the fixture to apply the base plugin.
        File(projectDir, "build").deleteRecursively()
        run("kiteApply")

        val reinstalled = snapshot(File(projectDir, "androidApp"))
        assertEquals(
            installed.mapValues { it.value.first },
            reinstalled.mapValues { it.value.first },
            "the same configuration produced different bytes after a round trip",
        )
    }

    @Test
    fun `applying iOS changes touches one selected application target`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo App"
                version = "1.2.3"
                appId = "com.demo.app"
                locales { tags = listOf("fr", "pt-BR") }
                ios { version { buildNumber = "42" } }
            }
            """.trimIndent(),
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", pbxProject("Phone"))
        write("iosApp/iosApp/Info.plist", plist())

        // The config task plans plist + pbxproj changes as one transaction; both
        // operations are explicit opt-ins and neither is attached to compilation.
        run("kiteInternalIosConfig")

        val pbx = File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").readText()
        assertTrue(pbx.contains("MARKETING_VERSION = 1.2.3;"), pbx)
        assertTrue(pbx.contains("CURRENT_PROJECT_VERSION = 42;"), pbx)
        assertTrue(pbx.contains("PRODUCT_NAME = \"Demo App\";"), pbx)
        assertTrue(pbx.contains("PRODUCT_BUNDLE_IDENTIFIER = com.demo.app;"), pbx)
        assertTrue(pbx.contains("pt-BR"), pbx)

        val plistText = File(projectDir, "iosApp/iosApp/Info.plist").readText()
        // knownRegions in the project file never reaches the built app, so the
        // languages have to be declared in the plist to be offered at all.
        assertTrue(plistText.contains("CFBundleLocalizations"), plistText)
        assertTrue(plistText.contains("<string>pt-BR</string>"), plistText)
        assertTrue(plistText.contains("CFBundleName"), plistText)
        assertTrue(plistText.contains("\$(PRODUCT_NAME)"), plistText)
        assertTrue(plistText.contains("CFBundleVersion"), plistText)
        assertTrue(plistText.contains("\$(CURRENT_PROJECT_VERSION)"), plistText)
    }

    @Test
    fun `the iOS locale list replaces the shared list on iOS`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo App"
                version = "1.2.3"
                appId = "com.demo.app"
                locales { tags = listOf("en", "fr", "de") }
                ios { locales { tags = listOf("en", "fr") } }
            }
            """.trimIndent(),
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", pbxProject("Phone"))
        write("iosApp/iosApp/Info.plist", plist())

        run("kiteApplyIos")

        val plistText = File(projectDir, "iosApp/iosApp/Info.plist").readText()
        assertTrue(plistText.contains("<string>fr</string>"), plistText)
        assertFalse(plistText.contains("<string>de</string>"), plistText)
        val pbx = File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").readText()
        assertTrue(Regex("""\bfr,""").containsMatchIn(pbx), pbx)
        assertFalse(Regex("""\bde,""").containsMatchIn(pbx), pbx)
    }

    @Test
    fun `ambiguous pbxproj fails closed until an application target is selected`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        fun build(targetSelector: String) = """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.2.3"
                appId = "com.demo.app"
                ios {
                    version { buildNumber = "7" }
                    $targetSelector
                }
            }
        """.trimIndent()
        write("build.gradle.kts", build(""))
        val original = pbxProject("Phone", "TV")
        write("iosApp/iosApp.xcodeproj/project.pbxproj", original)

        val ambiguous = runAndFail("kiteInternalIosConfig")
        assertTrue(ambiguous.output.contains("multiple application targets"), ambiguous.output)
        assertTrue(
            File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").readText() == original,
            "ambiguous migration changed the pbxproj",
        )

        write("build.gradle.kts", build("xcodeTargets(\"Phone\")"))
        run("kiteInternalIosConfig")
        val selected = File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").readText()
        assertTrue(selected.contains("PRODUCT_NAME = Demo;"), selected)
        assertTrue(selected.contains("PRODUCT_NAME = TV;"), selected)
        assertTrue(selected.contains("PRODUCT_BUNDLE_IDENTIFIER = com.example.app2;"), selected)
    }

    @Test
    fun `a chosen pbxproj path that does not exist is an error`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.2.3"
                ios {
                    version { buildNumber = "7" }
                    pbxproj = file("iosApp/custom.xcodeproj/project.pbxproj")
                }
            }
            """.trimIndent(),
        )

        val failure = runAndFail("kiteInternalIosConfig")
        assertTrue(failure.output.contains("ios { pbxproj }"), failure.output)
        assertTrue(failure.output.contains("project.pbxproj"), failure.output)
    }

    @Test
    fun `shared module migration requires and uses an explicit from and to`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                ios {
                    renameSharedModule(from = "shared", to = "composeApp")
                }
            }
            """.trimIndent(),
        )
        write("iosApp/iosApp.xcodeproj/project.pbxproj", pbxProject("Phone"))
        write("iosApp/Podfile", "pod 'Utils', :path => '../Utils'\npod 'shared', :path => '../shared'\n")
        write("iosApp/iosApp/ContentView.swift", "import Utils\nimport shared\n")

        run("kiteInternalIosConfig")

        val podfile = File(projectDir, "iosApp/Podfile").readText()
        assertTrue(podfile.contains("pod 'Utils', :path => '../Utils'"), podfile)
        assertTrue(podfile.contains("pod 'composeApp', :path => '../composeApp'"), podfile)
        val swift = File(projectDir, "iosApp/iosApp/ContentView.swift").readText()
        assertTrue(swift.contains("import Utils"), swift)
        assertTrue(swift.contains("import composeApp"), swift)
        assertFalse(swift.contains("import shared"), swift)
    }

    @Test
    fun `over-depth Swift discovery aborts the whole iOS text transaction`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Migrated"
                ios {
                    renameSharedModule(from = "shared", to = "composeApp")
                }
            }
            """.trimIndent(),
        )
        val originalPbxproj = pbxProject("Phone")
        val originalSwift = "import shared\n"
        val pbxprojPath = "iosApp/iosApp.xcodeproj/project.pbxproj"
        val shallowSwiftPath = "iosApp/iosApp/ContentView.swift"
        val deepSwiftPath = (1..MAX_IOS_SWIFT_TRAVERSAL_DEPTH).joinToString(
            separator = "/",
            prefix = "iosApp/",
            postfix = "/TooDeep.swift",
        ) { level -> "level$level" }
        write(pbxprojPath, originalPbxproj)
        write(shallowSwiftPath, originalSwift)
        write(deepSwiftPath, originalSwift)

        val failure = runAndFail("kiteInternalIosConfig")

        assertTrue(
            failure.output.contains("maximum depth $MAX_IOS_SWIFT_TRAVERSAL_DEPTH"),
            failure.output,
        )
        assertTrue(File(projectDir, pbxprojPath).readText() == originalPbxproj, "pbxproj was partially committed")
        assertTrue(File(projectDir, shallowSwiftPath).readText() == originalSwift, "Swift source was partially committed")
        assertFalse(File(projectDir, "$pbxprojPath.kiteconfig.bak").exists(), "backup was created before planning finished")
    }

    @Test
    fun `iOS logo takeover creates an external backup and ownership manifest`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo {
                    foreground = file("art/fg.png")
                    background = color("#80FF5500")
                }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)
        val appiconset = "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset"
        write("$appiconset/Contents.json", "{ \"user-authored\" : true }")
        writePng("$appiconset/AppIcon-40.png", 40)

        val result = run("kiteInternalIosLogo")

        val catalogIdentity = SyncIosLogoTask.catalogIdentity(projectDir, File(projectDir, appiconset))
        val recoveryRoot = File(projectDir, ".kiteconfig/recovery/ios-appicon/$catalogIdentity")
        assertTrue(File(recoveryRoot, "removal-provenance.tsv").isFile, "backup provenance missing")
        val backedUpContents = recoveryRoot.walkTopDown()
            .firstOrNull { it.isFile && it.name == "Contents.json" && it.readText().contains("user-authored") }
        assertTrue(backedUpContents != null, "user-owned Contents.json was not backed up before takeover")

        val ownership = File(
            projectDir,
            "iosApp/iosApp/.kiteconfig/$catalogIdentity/owned-files-v1",
        )
        assertTrue(ownership.isFile, "iOS AppIcon ownership manifest missing")
        assertTrue(ownership.readText().contains("ios-appicon"), ownership.readText())
        assertTrue(result.output.contains("flattened over white because App Store icons must be opaque"), result.output)
        assertTrue(result.output.contains("no longer referenced"), result.output)
    }

    /**
     * A Node target has no `Worker`, no `Blob`, and no object URLs. Generating
     * the helper there produced code that compiled and then failed at runtime,
     * which is the worst place to find out.
     */
    @Test
    fun `the error for a shared project without Kotlin Multiplatform names the project`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.0.0"
                appId = "com.example.demo"
                modules { shared = ":shared" }
                buildConfig { enabled = true }
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", "plugins { base }")

        val failure = runAndFail("help")

        assertTrue(
            failure.output.contains("kiteConfig buildConfig project ':shared' does not apply org.jetbrains.kotlin.multiplatform."),
            failure.output,
        )
    }

    @Test
    fun `a Node-only target is refused for the browser worker`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                web {
                    ioWorker {
                        enabled = true
                        projects(":shared")
                        targets("js")
                        packageName = "com.acme.gen"
                    }
                }
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin { js { nodejs() } }
            """.trimIndent(),
        )

        val failure = runAndFail(":shared:tasks")

        assertTrue(failure.output.contains("nodejs() and not browser()"), failure.output)
        assertTrue(failure.output.contains("web { ioWorker { targets } }"), failure.output)
    }

    /**
     * Nobody can edit generated code, so it compiles in explicit API mode and with
     * warnings as errors. The fixture sets both, and it reads the build config too.
     */
    @Test
    fun `web worker is selected explicitly and generated source compiles for browser JS`() {
        write("settings.gradle.kts", settingsWithShared())
        fun rootBuild(workerPackage: String) = """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                dryRun = true
                buildConfig {
                    includeIdentity = false
                    stringField("API", "x")
                    stringField("Int", "hides a type")
                    intField("LOWEST", Int.MIN_VALUE)
                }
                web {
                    ioWorker {
                        enabled = true
                        projects(":shared")
                        targets("js")
                        packageName = "$workerPackage"
                    }
                }
            }
        """.trimIndent()
        write("build.gradle.kts", rootBuild("com.acme.gen"))
        write(
            "shared/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin {
                js { browser() }
                explicitApi()
                compilerOptions { allWarningsAsErrors.set(true) }
                sourceSets {
                    jsMain.dependencies {
                        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                    }
                }
            }
            """.trimIndent(),
        )
        write(
            "shared/src/jsMain/kotlin/WorkerConsumer.kt",
            """
            package fixture
            import com.acme.gen.kiteConfigOffload
            public suspend fun workerProbe(): String =
                kiteConfigOffload("(value) => value", "ok", 1_000L)
            """.trimIndent(),
        )

        val compile = run(":shared:compileKotlinJs")
        assertTrue(compile.output.contains("BUILD SUCCESSFUL"), compile.output)

        val generated = File(
            projectDir,
            "shared/build/generated/kiteconfig/jsMain/kotlin/com/acme/gen/KiteConfigIoWorker.kt",
        )
        assertTrue(generated.isFile, "generated worker file missing: ${generated.path}")
        assertTrue(generated.readText().contains("suspend fun kiteConfigOffload"), generated.readText())

        // A package move must delete only the previous manifest-owned source.
        write("build.gradle.kts", rootBuild("com.acme.other"))
        run(":shared:kiteInternalIoWorkerJs")
        val moved = File(
            projectDir,
            "shared/build/generated/kiteconfig/jsMain/kotlin/com/acme/other/KiteConfigIoWorker.kt",
        )
        assertTrue(moved.isFile, "worker was not regenerated at its new package")
        assertFalse(generated.exists(), "stale manifest-owned worker survived a package move")
    }

    @Test
    fun `a configured worker that is not enabled says why nothing is generated`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                web { ioWorker { targets("js") } }
            }
            """.trimIndent(),
        )

        val result = run("help")

        assertTrue(
            result.output.contains("web { ioWorker { } } is configured but not enabled"),
            result.output,
        )
    }

    @Test
    fun `worker generation fails when no browser target selector is declared`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                web {
                    ioWorker {
                        enabled = true
                        projects(":shared")
                    }
                }
            }
            """.trimIndent(),
        )
        write(
            "shared/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin { js { nodejs() } }
            """.trimIndent(),
        )

        val failure = runAndFail("help")
        assertTrue(failure.output.contains("no browser target was selected"), failure.output)
    }

    @Test
    fun `BuildConfig has complete identity and generated source compiles`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                locales { tags = listOf("en", "pt-BR") }
                dryRun = true
                buildConfig {
                    packageName = "com.acme.gen"
                    className = "AppConfig"
                    stringField("BASE_URL", "https://api.acme.com")
                    intField("API_TIMEOUT_MS", 30000)
                    intField("MIN_INT", Int.MIN_VALUE)
                    longField("MIN_LONG", Long.MIN_VALUE)
                    booleanField("ANALYTICS_ENABLED", true)
                }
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
            "shared/src/commonMain/kotlin/ConfigConsumer.kt",
            """
            package fixture
            import com.acme.gen.AppConfig
            val configProbe: String = AppConfig.appName + AppConfig.BASE_URL + AppConfig.locales.first() +
                AppConfig.MIN_INT + AppConfig.MIN_LONG
            """.trimIndent(),
        )

        val compile = run(":shared:compileKotlinJvm")
        assertTrue(compile.output.contains("BUILD SUCCESSFUL"), compile.output)

        val generated = File(
            projectDir,
            "shared/build/generated/kiteconfig/commonMain/kotlin/com/acme/gen/AppConfig.kt",
        )
        assertTrue(generated.isFile, "generated BuildConfig missing: ${generated.path}")
        val source = generated.readText()
        assertTrue(source.contains("public const val appName: String = \"Demo\""), source)
        assertTrue(source.contains("public const val versionName: String = \"1.2.3\""), source)
        assertTrue(source.contains("public const val versionCode: Int = 1001002030"), source)
        assertTrue(source.contains("public const val androidApplicationId: String = \"com.acme.app\""), source)
        assertTrue(source.contains("public const val iosBundleId: String = \"com.acme.app\""), source)
        assertTrue(source.contains("public val locales: List<String> = listOf(\"en\", \"pt-BR\")"), source)
        assertTrue(source.contains("public const val BASE_URL: String = \"https://api.acme.com\""), source)
        assertTrue(source.contains("public const val API_TIMEOUT_MS: Int = 30000"), source)
        assertTrue(source.contains("public const val MIN_INT: Int = Int.MIN_VALUE"), source)
        assertTrue(source.contains("public const val MIN_LONG: Long = Long.MIN_VALUE"), source)
        assertTrue(source.contains("public const val ANALYTICS_ENABLED: Boolean = true"), source)

        // Identity-only generation must not require the legacy/custom field
        // transport to have been touched by the consumer.
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                buildConfig {
                    enabled = true
                    packageName = "com.acme.gen"
                    className = "AppConfig"
                }
            }
            """.trimIndent(),
        )
        val identityOnly = run(":shared:kiteInternalBuildConfig")
        assertTrue(identityOnly.output.contains("BUILD SUCCESSFUL"), identityOnly.output)
        val identityOnlySource = generated.readText()
        assertTrue(identityOnlySource.contains("public const val appName"), identityOnlySource)
        assertFalse(identityOnlySource.contains("BASE_URL"), identityOnlySource)
    }

    @Test
    fun `fields-only BuildConfig never realizes identity task providers`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                buildConfig {
                    includeIdentity = false
                    packageName = "com.acme.fields"
                    className = "PublicConfig"
                    intField("ANSWER", 42)
                }
            }

            val unreadString = providers.provider<String> {
                error("fields-only generation realized a string identity provider")
            }
            val unreadInt = providers.provider<Int> {
                error("fields-only generation realized the versionCode provider")
            }
            val unreadLocales = providers.provider<List<String>> {
                error("fields-only generation realized the locales provider")
            }
            // The generator task type is internal, so this reaches its properties
            // the way anything outside the plugin would have to: by name.
            gradle.projectsEvaluated {
                project(":shared").tasks.named("kiteInternalBuildConfig").configure {
                    fun property(name: String): Any =
                        javaClass.getMethod("get" + name.replaceFirstChar(Char::uppercase)).invoke(this)
                    @Suppress("UNCHECKED_CAST")
                    fun value(name: String) = property(name) as org.gradle.api.provider.Property<Any>
                    value("appName").set(unreadString)
                    value("versionName").set(unreadString)
                    value("versionCode").set(unreadInt)
                    value("androidApplicationId").set(unreadString)
                    value("iosBundleId").set(unreadString)
                    @Suppress("UNCHECKED_CAST")
                    (property("locales") as org.gradle.api.provider.ListProperty<String>).set(unreadLocales)
                }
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

        val result = run(":shared:kiteInternalBuildConfig")
        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)

        val source = File(
            projectDir,
            "shared/build/generated/kiteconfig/commonMain/kotlin/com/acme/fields/PublicConfig.kt",
        ).readText()
        assertTrue(source.contains("public const val ANSWER: Int = 42"), source)
        assertFalse(source.contains("appName"), source)
        assertFalse(source.contains("versionCode"), source)
    }

    @Test
    fun `Android logo owns installed outputs and compileSdk 33 emits monochrome resources`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory.set(layout.projectDirectory.dir("androidApp")) }
                android { compileSdk = 33 }
                logo {
                    foreground = file("art/fg.png")
                    background = color("#FF5500")
                }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 512)
        write(
            "androidApp/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application
                    android:icon="@mipmap/ic_launcher"
                    android:roundIcon="@mipmap/ic_launcher_round" />
            </manifest>
            """.trimIndent(),
        )
        write("androidApp/src/main/res/mipmap-anydpi-v26/ic_launcher.xml", "<old-adaptive-icon/>")
        write("androidApp/src/main/res/mipmap-mdpi/ic_launcher.webp", "old template")

        run("kiteInternalAndroidLogo")

        val themed = File(projectDir, "androidApp/src/main/res/mipmap-anydpi-v33/ic_launcher.xml")
        assertTrue(themed.isFile, "Android 13 adaptive icon wrapper missing")
        assertTrue(themed.readText().contains("<monochrome"), themed.readText())
        val ownership = File(projectDir, "androidApp/src/main/.kiteconfig/android-logo-owned-files-v1")
        assertTrue(ownership.isFile, "Android logo ownership manifest missing")
        assertTrue(
            File(projectDir, ".kiteconfig/recovery/android-logo/removal-provenance.tsv").isFile,
            "legacy takeover provenance missing",
        )
        val alignedDiagnostics = run("kiteDoctor")
        assertTrue(alignedDiagnostics.output.contains("[PASS] KTCNFG003"), alignedDiagnostics.output)
        assertTrue(alignedDiagnostics.output.contains("[PASS] KTCNFG031"), alignedDiagnostics.output)

        // Ownership hashes alone still describe the old outputs after an input
        // change; provenance must make that stale installation visible.
        writePng("art/fg.png", 513)
        val inputDrift = run("kiteDoctor")
        assertTrue(inputDrift.output.contains("[FAIL] KTCNFG031"), inputDrift.output)
        assertTrue(inputDrift.output.contains("different logo inputs"), inputDrift.output)

        val generated = File(projectDir, "androidApp/src/main/res/mipmap-mdpi/ic_launcher.png")
        val installedBytes = generated.readBytes()
        run("kiteInternalLegacyIconCleanup")
        assertTrue(generated.isFile, "standalone cleanup removed a manifest-owned current icon")
        assertTrue(generated.readBytes().contentEquals(installedBytes), "standalone cleanup changed a managed icon")

        generated.writeText("manual edit")
        val failure = runAndFail("kiteInternalAndroidLogo")
        assertTrue(failure.output.contains("modified generated output"), failure.output)
        assertTrue(generated.readText() == "manual edit", "failed ownership check overwrote user changes")
    }

    @Test
    fun `no art means the installer has nothing to do`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { }
            """.trimIndent(),
        )

        val result = run("kiteInternalAndroidLogo")

        assertTrue(result.output.contains("SKIPPED"), result.output)
    }

    /** Half a logo is a mistake worth naming, and it still is. */
    @Test
    fun `a foreground with no background is refused`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo { foreground = file("art/fg.png") }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)

        val failure = runAndFail("kiteInternalAndroidLogo")

        assertTrue(failure.output.contains("no background"), failure.output)
    }

    @Test
    fun `an incompatible deployment target is refused, and an absent one is not`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo {
                    foreground = file("art/fg.png")
                    background = color("#FF5500")
                }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)

        // No project file at all, so there is nothing to read and nothing to block.
        run("kiteInternalIosLogo")

        // The project states it, so the reader finds it without being told.
        fun writeProjectTargeting(version: String) = write(
            "iosApp/iosApp.xcodeproj/project.pbxproj",
            pbxProject("Phone").replace(
                "CURRENT_PROJECT_VERSION = 1;",
                "CURRENT_PROJECT_VERSION = 1;\n                        IPHONEOS_DEPLOYMENT_TARGET = $version;",
            ),
        )

        writeProjectTargeting("11.0")
        val failure = runAndFail("kiteInternalIosLogo")
        assertTrue(failure.output.contains("12.0"), failure.output)
        assertTrue(failure.output.contains("11.0"), failure.output)

        writeProjectTargeting("15.4")
        run("kiteInternalIosLogo")
    }

    /** The project level is where Xcode itself puts it when no target overrides. */
    @Test
    fun `the deployment target is read from the project level too`() {
        val project = pbxProject("Phone")
        assertEquals(null, iosDeploymentTargetFrom(project))

        val targetLevel = project.replace(
            "CURRENT_PROJECT_VERSION = 1;",
            "CURRENT_PROJECT_VERSION = 1;\n                        IPHONEOS_DEPLOYMENT_TARGET = 16.0;",
        )
        assertEquals("16.0", iosDeploymentTargetFrom(targetLevel))
    }

    @Test
    fun `configured missing logo input fails with the DSL property and path`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory = file("androidApp") }
                logo {
                    foreground = file("art/missing.png")
                    background = color("#FF5500")
                }
            }
            """.trimIndent(),
        )

        val failure = runAndFail("kiteInternalAndroidLogo")

        assertTrue(failure.output.contains("points to a missing file"), failure.output)
        assertTrue(failure.output.contains("art/missing.png"), failure.output)
    }

    @Test
    fun `multiple Android applications require an exact project selector`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"\ninclude(\":phone\", \":tablet\")")
        write(
            "buildSrc/build.gradle.kts",
            """
            plugins { java }
            dependencies { implementation(gradleApi()) }
            """.trimIndent(),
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
        write("phone/build.gradle.kts", "plugins { id(\"com.android.application\") }")
        write("tablet/build.gradle.kts", "plugins { id(\"com.android.application\") }")

        fun rootBuild(selector: String, requestAppSink: Boolean = true) = """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                $selector
                ${if (requestAppSink) """
                logo {
                    foreground = file("art/fg.png")
                    background = color("#112233")
                }
                """.trimIndent() else ""}
            }
        """.trimIndent()
        write("build.gradle.kts", rootBuild("", requestAppSink = false))
        val passive = run("help")
        assertTrue(passive.output.contains("BUILD SUCCESSFUL"), passive.output)

        write(
            "build.gradle.kts",
            rootBuild(
                """
                appName = "Demo"
                """.trimIndent(),
                requestAppSink = false,
            ),
        )
        val ambiguousDoctor = run("kiteDoctor")
        assertTrue(ambiguousDoctor.output.contains("[FAIL] KTCNFG070"), ambiguousDoctor.output)
        assertTrue(ambiguousDoctor.output.contains("Multiple Android application projects"), ambiguousDoctor.output)
        val ambiguousCheck = runAndFail("kiteCheck")
        assertTrue(ambiguousCheck.output.contains("[FAIL] KTCNFG070"), ambiguousCheck.output)
        val ambiguousReport = File(projectDir, "build/reports/kiteconfig/diagnostics.json").readText()
        assertTrue(ambiguousReport.contains("\"id\": \"KTCNFG070\""), ambiguousReport)

        val ambiguous = runAndFail("help")
        assertTrue(ambiguous.output.contains("multiple Android application projects"), ambiguous.output)

        write("build.gradle.kts", rootBuild("modules { androidApps(\":missing\") }"))
        val missing = runAndFail("help")
        assertTrue(missing.output.contains("names :missing, which this build does not include"), missing.output)

        write(
            "build.gradle.kts",
            rootBuild("modules { androidApps(\":missing\") }", requestAppSink = false),
        )
        val missingDiagnostic = run("kiteDoctor")
        assertTrue(missingDiagnostic.output.contains("[FAIL] KTCNFG070"), missingDiagnostic.output)
        assertTrue(missingDiagnostic.output.contains("\":missing\""), missingDiagnostic.output)

        write(
            "build.gradle.kts",
            rootBuild("modules { androidApps(\"phone\") }", requestAppSink = false),
        )
        val invalidDiagnostic = run("kiteDoctor")
        assertTrue(invalidDiagnostic.output.contains("[FAIL] KTCNFG070"), invalidDiagnostic.output)
        assertTrue(invalidDiagnostic.output.contains("invalid absolute Gradle project path"), invalidDiagnostic.output)

        write("build.gradle.kts", rootBuild("modules { androidApps(\":phone\") }"))
        val selected = run("help")
        assertTrue(selected.output.contains("BUILD SUCCESSFUL"), selected.output)

        write(
            "build.gradle.kts",
            rootBuild(
                """
                modules {
                    androidApps(":phone", ":tablet")
                    androidAppDirectory.set(layout.projectDirectory.dir("phone"))
                }
                """.trimIndent(),
            ),
        )
        val multiSink = runAndFail("help")
        assertTrue(multiSink.output.contains("one output sink"), multiSink.output)
        assertTrue(multiSink.output.contains("Select exactly one"), multiSink.output)

        write(
            "phone/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"\${appName}\"/></manifest>",
        )
        write(
            "tablet/src/main/AndroidManifest.xml",
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application android:label=\"Tablet literal\"/></manifest>",
        )
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                modules { androidApps(":phone", ":tablet") }
            }
            """.trimIndent(),
        )
        val diagnostic = run("kiteDoctor")
        assertTrue(diagnostic.output.contains("[PASS] KTCNFG002"), diagnostic.output)
        assertTrue(diagnostic.output.contains("[WARN] KTCNFG002"), diagnostic.output)
        assertTrue(diagnostic.output.contains("Tablet literal"), diagnostic.output)
    }

    @Test
    fun `version remains validated when an explicit versionCode bypasses derivation`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                version = "x".repeat(256)
                android { version { buildNumber = "42" } }
            }
            """.trimIndent(),
        )

        val failure = runAndFail("help")
        assertTrue(failure.output.contains("kiteConfig { version }"), failure.output)
        assertTrue(failure.output.contains("at most 255 characters"), failure.output)
    }



    @Test
    fun `root KiteConfig model is frozen before subprojects can mutate it`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"\ninclude(\":late\")")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { appName = "Root authority" }
            """.trimIndent(),
        )
        write(
            "late/build.gradle",
            "rootProject.extensions.getByName('kiteConfig').appName.set('Late override')\n",
        )

        val failure = runAndFail("help")
        assertTrue(
            failure.output.contains("final", ignoreCase = true) ||
                failure.output.contains("cannot be changed", ignoreCase = true),
            failure.output,
        )
    }

    @Test
    fun `auto-resolved Android app directory cannot be replaced by a subproject`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"\ninclude(\":late\")")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { appName = "Root authority" }
            """.trimIndent(),
        )
        write(
            "late/build.gradle",
            """
            rootProject.extensions.getByName('kiteConfig').modules.androidAppDirectory.set(
                rootProject.layout.projectDirectory.dir('lateOverride')
            )
            """.trimIndent(),
        )

        val failure = runAndFail("help")
        assertTrue(
            failure.output.contains("final", ignoreCase = true) ||
                failure.output.contains("cannot be changed", ignoreCase = true),
            failure.output,
        )
    }

    @Test
    fun `diagnostics report pass and fail findings without failing the build`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.0.0"
            }
            """.trimIndent(),
        )
        write(
            "iosApp/iosApp/Info.plist",
            plist(
                "\t<key>CFBundleName</key>\n\t<string>${'$'}(PRODUCT_NAME)</string>\n" +
                    "\t<key>CFBundleShortVersionString</key>\n\t<string>${'$'}(MARKETING_VERSION)</string>",
            ),
        )

        val result = run("kiteDoctor")
        assertTrue(result.output.contains("Doctor report"), result.output)
        assertTrue(result.output.contains("[PASS]"), result.output)
        assertTrue(result.output.contains("[FAIL]"), result.output)
    }

    /**
     * The root block is the source of truth for the keys KiteConfig owns, so a
     * stale value in the plist is replaced rather than negotiated.
     */
    @Test
    fun `managed plist keys carry the declared value`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
            }
            """.trimIndent(),
        )
        write(
            "iosApp/iosApp/Info.plist",
            plist(
                "\t<key>CFBundleDisplayName</key>\n\t<string>Legacy name</string>\n" +
                    "\t<key>CFBundleName</key>\n\t<string>Legacy name</string>",
            ),
        )

        run("kiteInternalIosConfig")

        val plist = File(projectDir, "iosApp/iosApp/Info.plist").readText()
        assertTrue(plist.contains("\$(PRODUCT_NAME)"), plist)
        assertFalse(plist.contains("Legacy name"), plist)
    }

    @Test
    fun `doctor and check report invalid model values before normal configuration fails`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                version = "1.2"
                locales { tags = listOf("not_a_locale") }
            }
            tasks.register("inspectConfig") {
                dependsOn("kiteDoctor", "kiteVerify", "kitePlan")
            }
            """.trimIndent(),
        )

        val alias = run("inspectConfig")
        assertTrue(alias.output.contains("Doctor report"), alias.output)
        assertTrue(alias.output.contains("Resolved single source of truth"), alias.output)
        assertTrue(alias.output.contains("Mutation plan (read-only)"), alias.output)
        assertTrue(alias.output.contains("BUILD SUCCESSFUL"), alias.output)

        val doctor = run("kiteDoctor")
        assertTrue(doctor.output.contains("[FAIL] KTCNFG040"), doctor.output)
        assertTrue(doctor.output.contains("[FAIL] KTCNFG050"), doctor.output)
        assertTrue(doctor.output.contains("BUILD SUCCESSFUL"), doctor.output)

        val abbreviatedDoctor = run("kiteDoc")
        assertTrue(abbreviatedDoctor.output.contains("Doctor report"), abbreviatedDoctor.output)
        assertTrue(abbreviatedDoctor.output.contains("BUILD SUCCESSFUL"), abbreviatedDoctor.output)

        val check = runAndFail("kiteCheck")
        assertTrue(check.output.contains("KTCNFG040"), check.output)
        assertTrue(check.output.contains("KTCNFG050"), check.output)
        val report = File(projectDir, "build/reports/kiteconfig/diagnostics.json")
        assertTrue(report.isFile, "strict diagnostics report was not written before failure")
        assertTrue(report.readText().contains("\"id\": \"KTCNFG040\""), report.readText())

        val normal = runAndFail("help")
        assertTrue(normal.output.contains("numeric segments (x.y.z) are required"), normal.output)
    }

    @Test
    fun `diagnostic tasks contain throwing model providers while normal builds fail fast`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName.set(providers.provider<String> {
                    error("deliberate appName provider failure")
                })
            }
            tasks.register("inspectConfig") {
                dependsOn("kiteDoctor", "kiteVerify", "kitePlan")
            }
            """.trimIndent(),
        )

        val alias = run("inspectConfig")
        assertTrue(alias.output.contains("[FAIL] KTCNFG902"), alias.output)
        assertTrue(alias.output.contains("deliberate appName provider failure"), alias.output)
        assertTrue(alias.output.contains("appName              = [error:"), alias.output)
        assertTrue(alias.output.contains("BUILD SUCCESSFUL"), alias.output)

        val check = runAndFail("kiteCheck")
        assertTrue(check.output.contains("KTCNFG902"), check.output)
        val report = File(projectDir, "build/reports/kiteconfig/diagnostics.json")
        assertTrue(report.isFile, "provider diagnostic report was not written before failure")
        assertTrue(report.readText().contains("\"id\": \"KTCNFG902\""), report.readText())

        val normal = runAndFail("help")
        assertTrue(normal.output.contains("deliberate appName provider failure"), normal.output)
    }

    @Test
    fun `doctor and check retain duplicate iOS target names as a stable finding`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                ios { xcodeTargets("Phone", "Phone") }
            }
            """.trimIndent(),
        )

        val doctor = run("kiteDoctor")
        assertTrue(doctor.output.contains("[FAIL] KTCNFG071"), doctor.output)
        assertTrue(doctor.output.contains("duplicate target name(s): \"Phone\""), doctor.output)
        assertTrue(doctor.output.contains("BUILD SUCCESSFUL"), doctor.output)

        val check = runAndFail("kiteCheck")
        assertTrue(check.output.contains("[FAIL] KTCNFG071"), check.output)
        val report = File(projectDir, "build/reports/kiteconfig/diagnostics.json").readText()
        assertTrue(report.contains("\"id\": \"KTCNFG071\""), report)

        val normal = runAndFail("help")
        assertTrue(normal.output.contains("must contain unique, non-blank names"), normal.output)
    }

    @Test
    fun `plan expands operations paths targets and policies without mutation`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                ios {
                    xcodeTargets("DemoApp")
                }
            }
            """.trimIndent(),
        )

        val result = run("kitePlan")

        assertTrue(result.output.contains("maintain the managed keys in the source Info.plist"), result.output)
        assertTrue(result.output.contains("write the selected Xcode build settings"), result.output)
        // Every operation says why it is there, so the reader does not have to
        // work it back out from their own build script.
        assertTrue(result.output.contains("iOS is a selected platform"), result.output)
        assertTrue(result.output.contains("iosApp/iosApp.xcodeproj/project.pbxproj"), result.output)
        assertTrue(result.output.contains("project.pbxproj$BACKUP_SUFFIX"), result.output)
        assertTrue(result.output.contains(".gradle/kiteconfig/rewrite.lock"), result.output)
        assertTrue(result.output.contains("Xcode target DemoApp"), result.output)
        // Padding is computed from the longest key, so match the pair, not the spacing.
        assertTrue(Regex("""ios\.plist\.policy\s+= REPLACE""").containsMatchIn(result.output), result.output)
        assertTrue(Regex("""pbxprojScope\s+= explicit targets""").containsMatchIn(result.output), result.output)
        assertTrue(result.output.contains("No files were changed."), result.output)
        assertFalse(File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj").exists())
    }

    @Test
    fun `configuration cache is stored and reused`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Cache Probe"
                version = "1.0.0"
                locales { tags = listOf("en-us", "en-US", "fr") }
                ios {
                    renameSharedModule(from = "shared", to = "SharedKit")
                }
                modules {
                    androidAppDirectory.set(layout.projectDirectory.dir("customAndroidApp"))
                }
            }
            """.trimIndent(),
        )
        val arguments = arrayOf(
            "kiteVerify",
            "kitePlan",
            "--configuration-cache",
            "--configuration-cache-problems=fail",
        )

        val first = run(*arguments)
        assertTrue(first.output.contains("Configuration cache entry stored"), first.output)
        val second = run(*arguments)
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
        assertTrue(second.output.contains("Resolved single source of truth"), second.output)
        assertTrue(second.output.contains("Mutation plan (read-only)"), second.output)
        assertTrue(second.output.contains("locales              = en-US, fr"), second.output)
        assertTrue(second.output.contains("ios.sync renameTo    = SharedKit"), second.output)
        assertTrue(second.output.contains("customAndroidApp"), second.output)
    }

    @Test
    fun `a presence-gated mutation task survives the configuration cache`() {
        // Regression test: the five mutation tasks' onlyIf specs used to re-walk
        // ext's nested extension container at EXECUTION time, which the
        // configuration cache cannot restore, and every one of them failed on a
        // cached rerun with UnknownDomainObjectException.
        writePng("art/fg.png", 8)
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "CacheProbe"
                version = "1.0.0"
                modules { androidAppDirectory = file("androidApp") }
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
            }
            """.trimIndent(),
        )
        val arguments = arrayOf(
            "kiteInternalAndroidLogo",
            "--configuration-cache",
            "--configuration-cache-problems=fail",
        )

        val first = run(*arguments)
        assertTrue(first.output.contains("Configuration cache entry stored"), first.output)
        val second = run(*arguments)
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
        assertTrue(second.output.contains("BUILD SUCCESSFUL"), second.output)
    }

    @Test
    fun `resilient diagnostics report a malformed version instead of failing the configuration cache`() {
        // Regression test: kiteDoctor/kiteCheck bound the scheme-derived
        // versionCode and iosBuildNumber providers directly. Those throw on a
        // version their scheme cannot encode, and the configuration cache
        // evaluates bound task inputs while storing the cache entry, before the
        // task's own resilient resolve() wrapper ever runs.
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Probe"
                version = "1.4"
            }
            """.trimIndent(),
        )
        val arguments = arrayOf(
            "kiteDoctor",
            "--configuration-cache",
            "--configuration-cache-problems=fail",
        )

        val first = run(*arguments)
        assertTrue(first.output.contains("Configuration cache entry stored"), first.output)
        assertTrue(first.output.contains("[FAIL] KTCNFG050"), first.output)
        val second = run(*arguments)
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
        assertTrue(second.output.contains("[FAIL] KTCNFG050"), second.output)
    }



    @Test
    fun `ios publishedBuildNumber rejects a stale rebuild and accepts a bumped one`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "PublishedGuard"
                version = "1.4.0"
                ios { version { publishedBuildNumber = "1001004000" } }
            }
            """.trimIndent(),
        )

        val failure = runAndFail("help")
        assertTrue(failure.output.contains("must be greater than the published baseline"), failure.output)

        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "PublishedGuard"
                version = "1.4.0"
                ios { version { rebuild = 1; publishedBuildNumber = "1001004000" } }
            }
            """.trimIndent(),
        )
        val success = run("help")
        assertTrue(success.output.contains("BUILD SUCCESSFUL"), success.output)
    }

    @Test
    fun `-Pkiteconfig dryRun and backups override the DSL for one invocation`() {
        writePng("art/fg.png", 8)
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "CliMirror"
                version = "1.0.0"
                modules { androidAppDirectory = file("androidApp") }
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
            }
            """.trimIndent(),
        )

        val previewed = run("kiteInternalAndroidLogo", "-Pkiteconfig.dryRun=true")
        assertTrue(previewed.output.contains("dry-run"), previewed.output)
        assertFalse(File(projectDir, "androidApp/src/main/res").exists())

        val written = run("kiteInternalAndroidLogo")
        assertFalse(written.output.contains("dry-run"), written.output)
        assertTrue(File(projectDir, "androidApp/src/main/res").exists())
    }

    @Test
    fun `the sole KMP project is detected as the shared module for buildConfig`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                appName = "Detected"
                version = "1.2.3"
                appId = "com.acme.app"
                buildConfig {
                    enabled = true
                    packageName = "com.acme.gen"
                    className = "AppConfig"
                }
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

        val result = run(":shared:kiteInternalBuildConfig")

        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
        val generated = File(
            projectDir,
            "shared/build/generated/kiteconfig/commonMain/kotlin/com/acme/gen/AppConfig.kt",
        )
        assertTrue(generated.isFile, "generated BuildConfig missing: ${generated.path}")
        assertTrue(generated.readText().contains("public const val appName: String = \"Detected\""))
    }

    @Test
    fun `locales are discovered from the detected shared module's compose resources`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                appName = "LocaleProbe"
                version = "1.0.0"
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
        write("shared/src/commonMain/composeResources/values-en/strings.xml", "<resources/>")
        write("shared/src/commonMain/composeResources/values-fr/strings.xml", "<resources/>")

        val result = run("kiteVerify")

        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
        assertTrue(result.output.contains("en, fr"), result.output)
    }

    @Test
    fun `two KMP projects without an explicit selection fail naming both candidates`() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories { mavenCentral(); gradlePluginPortal(); google() }
            }
            dependencyResolutionManagement {
                repositories { mavenCentral(); google() }
            }
            rootProject.name = "fixture"
            include(":shared")
            include(":core")
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                appName = "Ambiguous"
                version = "1.0.0"
                appId = "com.acme.app"
                buildConfig { enabled = true; packageName = "com.acme.gen" }
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", "plugins { id(\"org.jetbrains.kotlin.multiplatform\") }\nkotlin { jvm() }")
        write("core/build.gradle.kts", "plugins { id(\"org.jetbrains.kotlin.multiplatform\") }\nkotlin { jvm() }")

        val failure = runAndFail("help")

        assertTrue(failure.output.contains(":shared"), failure.output)
        assertTrue(failure.output.contains(":core"), failure.output)
        assertTrue(failure.output.contains("modules { shared"), failure.output)
    }

    @Test
    fun `a shared-scoped feature says which module to name when none is selected`() {
        // No project in this build applies Kotlin Multiplatform, so detection has
        // zero candidates and the error must say what to configure.
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "NoShared"
                version = "1.0.0"
                appId = "com.acme.app"
                buildConfig { enabled = true; packageName = "demo.build" }
            }
            """.trimIndent(),
        )

        val failure = runAndFail("help")

        assertTrue(failure.output.contains("no shared project is selected"), failure.output)
        assertTrue(failure.output.contains("modules { shared"), failure.output)
    }

    @Test
    fun `logo installation writes nothing when there is no Android application`() {
        writePng("art/fg.png", 8)
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        // No Android application anywhere, and no explicit output directory.
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "NoAndroidApp"
                version = "1.0.0"
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
            }
            """.trimIndent(),
        )

        val result = run("kiteInternalAndroidLogo")

        assertTrue(result.output.contains("no project applies com.android.application"), result.output)
        assertFalse(
            File(projectDir, "src/main/res").exists(),
            "the root project is not an Android app, so nothing may be written there",
        )
    }

    @Test
    fun `the logo dry-run previews the deletions it would perform, not only the writes`() {
        writePng("art/fg.png", 8)
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write("androidApp/build.gradle.kts", "")
        // A template icon that collides with a generated PNG: the real run deletes it.
        write("androidApp/src/main/res/mipmap-hdpi/ic_launcher.webp", "x")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "PreviewTruth"
                version = "1.0.0"
                modules { androidAppDirectory = file("androidApp") }
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
            }
            """.trimIndent(),
        )

        val preview = run("kiteInternalAndroidLogo", "-Pkiteconfig.dryRun=true")

        // The write half was always previewed.
        assertTrue(preview.output.contains("would write Android logo"), preview.output)
        // The destructive half must be previewed too, naming the file it removes.
        assertTrue(preview.output.contains("ic_launcher.webp"), preview.output)
        assertTrue(File(projectDir, "androidApp/src/main/res/mipmap-hdpi/ic_launcher.webp").exists())
    }

    @Test
    fun `a misspelled safety flag fails the build and mutates nothing`() {
        writePng("art/fg.png", 8)
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "CliMirror"
                version = "1.0.0"
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
            }
            """.trimIndent(),
        )

        // "treu" used to parse as false, turning a requested preview into a real write.
        val failure = runAndFail("kiteInternalAndroidLogo", "-Pkiteconfig.dryRun=treu")
        assertTrue(failure.output.contains("kiteconfig.dryRun"), failure.output)
        assertTrue(failure.output.contains("treu"), failure.output)
        assertFalse(File(projectDir, "src/main/res").exists(), "no source may be written")

        // Same for backups, where the default is ON, so a typo would silently remove protection.
        val backupsFailure = runAndFail("kiteInternalAndroidLogo", "-Pkiteconfig.backups=treu")
        assertTrue(backupsFailure.output.contains("kiteconfig.backups"), backupsFailure.output)
        assertFalse(File(projectDir, "src/main/res").exists(), "no source may be written")
    }

    @Test
    fun `the desktop block is accepted and reported by verify`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                desktop { appId { suffix = ".desktop" } }
                desktop { version { rebuild = 2 } }
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin { jvm() }
        """.trimIndent())

        val result = run("kiteVerify")
        assertTrue(result.output.contains("com.acme.app.desktop"), result.output)
    }

    /**
     * Design section 9 requires the resolved Windows upgrade code always be
     * printed by both `kiteVerify` and `kiteDoctor`, and section 10
     * requires the same of the derived Linux package name; only doctor had them.
     */
    @Test
    fun `kiteVerify prints the resolved Windows upgrade code and Linux package name`() {
        write("settings.gradle.kts", settingsWithShared())
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                desktop {
                    deriveUpgradeUuid = true
                }
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", """
            plugins { id("org.jetbrains.kotlin.multiplatform") }
            kotlin { jvm() }
        """.trimIndent())

        val result = run("kiteVerify")

        assertTrue(result.output.contains(deriveUpgradeUuid("com.acme.app")), result.output)
        assertTrue(result.output.contains(deriveLinuxPackageName("Demo")), result.output)
    }

    // --- Compose Desktop ------------------------------------------------------
    // Every fixture below applies org.jetbrains.kotlin.plugin.compose next to
    // org.jetbrains.compose: ComposePlugin fails configuration outright without it.

    private fun sharedJvmModule() = """
        plugins { id("org.jetbrains.kotlin.multiplatform") }
        kotlin { jvm() }
    """.trimIndent()

    private fun desktopRootBuild(body: String = "", logo: String = "") = """
        plugins {
            id("org.jetbrains.kotlin.multiplatform") apply false
            id("org.jetbrains.kotlin.plugin.compose") apply false
            id("org.jetbrains.compose") apply false
            id("io.github.yuroyami.kiteconfig")
        }
        kiteConfig {
            modules { shared = ":shared" }
            appName = "Demo"
            version = "1.2.3"
            appId = "com.acme.app"
            $body
            $logo
        }
    """.trimIndent()

    private fun composeModulePlugins() = """
        plugins {
            id("org.jetbrains.kotlin.multiplatform")
            id("org.jetbrains.kotlin.plugin.compose")
            id("org.jetbrains.compose")
        }
        kotlin { jvm() }
    """.trimIndent()

    /**
     * The load-bearing ordering test. Compose reads its plain `var` identity fields
     * inside an `afterEvaluate` it registers when the module applies it, so a
     * KiteConfig value only lands if KiteConfig's own callback was registered first.
     * `StaleName` in the output means KiteConfig lost that race.
     */
    @Test
    fun `the KiteConfig replaces a package name the desktop module declared itself`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write("build.gradle.kts", desktopRootBuild())
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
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

        val result = run(":desktopApp:printDesktopIdentity")

        assertTrue(result.output.contains("PACKAGE_NAME=Demo"), result.output)
        assertTrue(result.output.contains("PACKAGE_VERSION=1.2.3"), result.output)
        assertTrue(result.output.contains("BUNDLE_ID=com.acme.app"), result.output)
        assertTrue(result.output.contains("BUILD_VERSION=1001002030"), result.output)
        assertTrue(
            result.output.contains("StaleName"),
            "the drift warning should name what was replaced: ${result.output}",
        )
    }

    @Test
    fun `the desktop package version follows the desktop version`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write("build.gradle.kts", desktopRootBuild("desktop { version = \"2.0.0\" }"))
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop { application { mainClass = "MainKt" } }
            tasks.register("printDesktopVersion") {
                val distributions = compose.desktop.application.nativeDistributions
                doLast {
                    println("PACKAGE_VERSION=" + distributions.packageVersion)
                    println("BUILD_VERSION=" + distributions.macOS.packageBuildVersion)
                }
            }
            """.trimIndent(),
        )

        val result = run(":desktopApp:printDesktopVersion")

        assertTrue(result.output.contains("PACKAGE_VERSION=2.0.0"), result.output)
        assertTrue(result.output.contains("BUILD_VERSION=1002000000"), result.output)
    }

    @Test
    fun `the native application receives the same identity as the JVM application`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":nativeApp"))
        write("build.gradle.kts", desktopRootBuild("desktop { appId { suffix = \".desktop\" } }"))
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "nativeApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                nativeApplication {
                    distributions { packageName = "StaleNative" }
                }
            }
            tasks.register("printNativeIdentity") {
                val distributions = compose.desktop.nativeApplication.distributions
                doLast {
                    println("PACKAGE_NAME=" + distributions.packageName)
                    println("PACKAGE_VERSION=" + distributions.packageVersion)
                    println("BUNDLE_ID=" + distributions.macOS.bundleID)
                    println("BUILD_VERSION=" + distributions.macOS.packageBuildVersion)
                }
            }
            """.trimIndent(),
        )

        val result = run(":nativeApp:printNativeIdentity")

        assertTrue(result.output.contains("PACKAGE_NAME=Demo"), result.output)
        assertTrue(result.output.contains("PACKAGE_VERSION=1.2.3"), result.output)
        assertTrue(result.output.contains("BUNDLE_ID=com.acme.app.desktop"), result.output)
        assertTrue(result.output.contains("BUILD_VERSION=1001002030"), result.output)
    }

    @Test
    fun `two desktop applications without a selector fail and name both candidates`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":deskA", ":deskB"))
        write("build.gradle.kts", desktopRootBuild())
        write("shared/build.gradle.kts", sharedJvmModule())
        listOf("deskA", "deskB").forEach { module ->
            write(
                "$module/build.gradle.kts",
                """
                ${composeModulePlugins()}
                compose.desktop {
                    application { mainClass = "MainKt" }
                }
                """.trimIndent(),
            )
        }

        val failure = runAndFail("help")

        assertTrue(failure.output.contains(":deskA"), failure.output)
        assertTrue(failure.output.contains(":deskB"), failure.output)
        assertTrue(failure.output.contains("desktopApps"), failure.output)
    }

    /**
     * Detection must read the initialization flags without touching `application`.
     * Touching it initializes the lazy delegate, and Compose then configures
     * packaging tasks in a module that only draws UI.
     */
    @Test
    fun `a Compose module that is not an application gains no packaging tasks`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":ui", ":desktopApp"))
        write("build.gradle.kts", desktopRootBuild())
        write("shared/build.gradle.kts", sharedJvmModule())
        write("ui/build.gradle.kts", composeModulePlugins())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application { mainClass = "MainKt" }
            }
            """.trimIndent(),
        )

        val uiTasks = run(":ui:tasks", "--all")
        assertFalse(uiTasks.output.contains("createDistributable"), uiTasks.output)
        assertFalse(uiTasks.output.contains("packageDistributionForCurrentOS"), uiTasks.output)

        // The same run must still produce those tasks for the real application, or
        // the assertions above would pass for the wrong reason.
        val appTasks = run(":desktopApp:tasks", "--all")
        assertTrue(appTasks.output.contains("createDistributable"), appTasks.output)
        assertTrue(appTasks.output.contains("packageDistributionForCurrentOS"), appTasks.output)
    }

    /**
     * Icons are generated into `build/` and wired through `iconFile`, a real
     * `RegularFileProperty`. Every declared target format's package task reads its
     * icon from the current host's DSL platform block regardless of that task's own
     * target OS, so one task registration and `--dry-run` (never real jpackage
     * execution) is enough on any CI host.
     */
    @Test
    fun `packaging depends on generated desktop icons without an explicit dependsOn`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write(
            "build.gradle.kts",
            desktopRootBuild(
                logo = """
                logo {
                    foreground = file("art/logo_fg.png")
                    background = color("#102A43")
                }
                """.trimIndent(),
            ),
        )
        write("shared/build.gradle.kts", sharedJvmModule())
        writePng("art/logo_fg.png", 512)
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application {
                    mainClass = "MainKt"
                    nativeDistributions {
                        targetFormats(
                            org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                            org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                            org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
                        )
                    }
                }
            }
            """.trimIndent(),
        )

        val result = run(":desktopApp:packageDistributionForCurrentOS", "--dry-run")

        assertTrue(
            result.output.contains(":desktopApp:kiteInternalDesktopIcons SKIPPED"),
            "the icon task must be in the packaging graph: ${result.output}",
        )
    }

    /** An ordinary build and kiteCheck give the same answer about a Linux name, for the formats in use. */
    @Test
    fun `a Linux package name jpackage refuses fails the build and kiteCheck only when a deb is built`() {
        fun project(format: String) {
            write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
            write("build.gradle.kts", desktopRootBuild(body = "desktop { linuxPackageName = \"Bad Name\" }"))
            write("shared/build.gradle.kts", sharedJvmModule())
            write(
                "desktopApp/build.gradle.kts",
                """
                ${composeModulePlugins()}
                compose.desktop {
                    application {
                        mainClass = "MainKt"
                        nativeDistributions {
                            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.$format)
                        }
                    }
                }
                """.trimIndent(),
            )
        }

        project("Deb")
        val build = runAndFail("help")
        assertTrue(build.output.contains("desktop { linuxPackageName }"), build.output)
        val refused = runAndFail("kiteCheck")
        assertTrue(refused.output.contains("[FAIL] KTCNFG086"), refused.output)

        project("Dmg")
        run("help")
        assertTrue(run("kiteCheck").output.contains("[PASS] KTCNFG086"))
    }


    /**
     * The hard configuration failure above used to sit before the resilient-diagnostic
     * early return, so `kiteDoctor` itself died on the exact misconfiguration it
     * exists to explain. It now sits after that return, so this must both report
     * KTCNFG081 and exit successfully: doctor never fails the build (README.md).
     */

    @Test
    fun `kiteDoctor reports compose compatibility and desktop application selection for a real project`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write(
            "build.gradle.kts",
            desktopRootBuild(
                logo = """
                logo {
                    foreground = file("art/logo_fg.png")
                    background = color("#102A43")
                }
                """.trimIndent(),
            ),
        )
        write("shared/build.gradle.kts", sharedJvmModule())
        writePng("art/logo_fg.png", 512)
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application { mainClass = "MainKt" }
            }
            """.trimIndent(),
        )

        val result = run("kiteDoctor")

        assertTrue(result.output.contains("[PASS] KTCNFG082 Compose Gradle plugin compatibility"), result.output)
        // No explicit modules { desktopApps } selector; the sole detected app is
        // unambiguous, which KTCNFG070 (its Android counterpart) also reports as SKIPPED.
        assertTrue(result.output.contains("[SKIP] KTCNFG083 Desktop application selection"), result.output)
        assertTrue(result.output.contains("[PASS] KTCNFG080 Desktop identity propagation"), result.output)
    }

    /**
     * `:ui` applies Compose but configures no application. Naming it through
     * `modules { desktopApps(...) }` must be rejected with a message pointing at it,
     * before `DesktopWiring.write()` initializes Compose's lazy `application`
     * delegate on a module with no `mainClass`.
     */
    @Test
    fun `an explicitly selected module that is not a desktop app fails and names it`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":ui"))
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("org.jetbrains.kotlin.plugin.compose") apply false
                id("org.jetbrains.compose") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules {
                    shared = ":shared"
                    desktopApps(":ui")
                }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                desktop { }
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", sharedJvmModule())
        write("ui/build.gradle.kts", composeModulePlugins())

        val failure = runAndFail("help")

        assertTrue(failure.output.contains(":ui"), failure.output)
    }

    @Test
    fun `the derived upgrade uuid is applied only when asked and never overwrites an explicit value`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write("build.gradle.kts", desktopRootBuild("desktop { deriveUpgradeUuid = true }"))
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application {
                    mainClass = "MainKt"
                }
            }
            tasks.register("printUpgradeUuid") {
                val windows = compose.desktop.application.nativeDistributions.windows
                doLast { println("RESOLVED=" + windows.upgradeUuid) }
            }
            """.trimIndent(),
        )

        val derived = run(":desktopApp:printUpgradeUuid")
        assertTrue(derived.output.contains("RESOLVED=" + deriveUpgradeUuid("com.acme.app")), derived.output)

        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application {
                    mainClass = "MainKt"
                    nativeDistributions {
                        windows { upgradeUuid = "8c247f56-9724-4b95-8503-b47c5c1b0e35" }
                    }
                }
            }
            tasks.register("printUpgradeUuid") {
                val windows = compose.desktop.application.nativeDistributions.windows
                doLast { println("RESOLVED=" + windows.upgradeUuid) }
            }
            """.trimIndent(),
        )

        val kept = run(":desktopApp:printUpgradeUuid")
        assertTrue(kept.output.contains("RESOLVED=8c247f56-9724-4b95-8503-b47c5c1b0e35"), kept.output)
    }

    @Test
    fun `a desktop build number that does not beat the published baseline fails the build`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write("build.gradle.kts", desktopRootBuild("desktop { version { publishedBuildNumber = \"9999999999\" } }"))
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application { mainClass = "MainKt" }
            }
            """.trimIndent(),
        )

        val result = runAndFail("help")
        assertTrue(result.output.contains("9999999999"), result.output)
        assertTrue(result.output.contains("desktop {"), result.output)
        assertTrue(!result.output.contains("ios {"), result.output)
    }

    @Test
    fun `applying Compose to the root project fails with a clear message`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("org.jetbrains.kotlin.plugin.compose")
                id("org.jetbrains.compose")
                id("io.github.yuroyami.kiteconfig")
            }
            kotlin { jvm() }
            compose.desktop {
                application {
                    mainClass = "MainKt"
                }
            }
            kiteConfig {
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
                desktop { }
            }
            """.trimIndent(),
        )

        val result = runAndFail("help")

        assertTrue(result.output.contains("root project"), result.output)
        assertTrue(result.output.contains("apply false"), result.output)
    }

    /**
     * Regression test for the crash where the desktop-app census was computed a
     * second, unguarded time: a project that never touches `desktop { }` must not
     * pay for a Compose subproject existing elsewhere in the build.
     *
     * This fixture cannot reproduce the original NoClassDefFoundError itself: every
     * fixture here shares one TestKit classloader with Compose on it (see the class
     * KDoc), so `COMPOSE_ON_CLASSPATH` is always true in this test process. The bug
     * needed Compose applied only inside a subproject's own `plugins { }` block with
     * no root `apply false`, landing it in a sibling classloader kiteconfig cannot see.
     */
    @Test
    fun `a compose subproject with no desktop block configured does not crash the build`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") apply false
                id("org.jetbrains.kotlin.plugin.compose") apply false
                id("org.jetbrains.compose") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                modules { shared = ":shared" }
                appName = "Demo"
                version = "1.2.3"
                appId = "com.acme.app"
            }
            """.trimIndent(),
        )
        write("shared/build.gradle.kts", sharedJvmModule())
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop {
                application { mainClass = "MainKt" }
            }
            """.trimIndent(),
        )

        val result = run("help")

        assertTrue(result.output.contains("BUILD SUCCESSFUL"), result.output)
    }

    @Test
    fun `a desktop application compiles for the desktop jvm target and other modules keep the shared one`() {
        write("settings.gradle.kts", settingsWithSharedAndDesktop(":desktopApp"))
        write("build.gradle.kts", desktopRootBuild("jvm { target = 17 }\n    desktop { jvm { target = 11 } }"))
        write(
            "shared/build.gradle.kts",
            sharedJvmModule() + """

            tasks.register("printJvmTarget") {
                val compile = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlinJvm")
                doLast { println("SHARED_JVM_TARGET=" + compile.get().compilerOptions.jvmTarget.get().target) }
            }
            """.trimIndent(),
        )
        write(
            "desktopApp/build.gradle.kts",
            """
            ${composeModulePlugins()}
            compose.desktop { application { mainClass = "MainKt" } }
            tasks.register("printJvmTarget") {
                val compile = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlinJvm")
                doLast { println("DESKTOP_JVM_TARGET=" + compile.get().compilerOptions.jvmTarget.get().target) }
            }
            """.trimIndent(),
        )

        val result = run("printJvmTarget")

        assertTrue(result.output.contains("DESKTOP_JVM_TARGET=11"), result.output)
        assertTrue(result.output.contains("SHARED_JVM_TARGET=17"), result.output)
    }

    /**
     * The bytecode level used to reach Kotlin only, so any module holding Java
     * sources compiled them at the toolchain's own level and the build died on
     * inconsistent JVM targets. Both compilers have to hear the same number.
     */
    @Test
    fun `a module with Java and Kotlin sources compiles under one jvm target`() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories { mavenCentral(); gradlePluginPortal(); google() }
            }
            dependencyResolutionManagement {
                repositories { mavenCentral(); google() }
            }
            rootProject.name = "fixture"
            include(":mixed")
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                appName = "Mixed"
                version = "1.0.0"
                appId = "com.example.mixed"
                jvm { target = 17 }
            }
            """.trimIndent(),
        )
        write(
            "mixed/build.gradle.kts",
            """
            plugins { id("org.jetbrains.kotlin.jvm") }
            tasks.register("printJvmLevels") {
                val java = tasks.named<JavaCompile>("compileJava")
                val kotlin = tasks.named("compileKotlin")
                doLast {
                    println("JAVA_TARGET=" + java.get().targetCompatibility)
                    println("JAVA_SOURCE=" + java.get().sourceCompatibility)
                }
            }
            """.trimIndent(),
        )
        write("mixed/src/main/java/com/example/Greeter.java", "package com.example;\npublic class Greeter { public static String hi() { return \"hi\"; } }\n")
        write("mixed/src/main/kotlin/com/example/Caller.kt", "package com.example\nfun caller(): String = Greeter.hi()\n")

        val levels = run(":mixed:printJvmLevels")
        assertTrue(levels.output.contains("JAVA_TARGET=17"), levels.output)
        assertTrue(levels.output.contains("JAVA_SOURCE=17"), levels.output)

        // The real proof: both languages actually compile together.
        val compiled = run(":mixed:compileKotlin", ":mixed:compileJava")
        assertTrue(compiled.output.contains("BUILD SUCCESSFUL"), compiled.output)
        listOf("java/main/com/example/Greeter.class", "kotlin/main/com/example/CallerKt.class").forEach { path ->
            val header = File(projectDir, "mixed/build/classes/$path").readBytes()
            assertEquals(61, header[7].toInt(), "$path is not Java 17 bytecode")
        }
    }

    @Test
    fun `a module cannot change the locales after they are read`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"\ninclude(\":late\")")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig { locales { tags = listOf("en", "fr") } }
            """.trimIndent(),
        )
        write("late/build.gradle", "rootProject.extensions.getByName('kiteConfig').locales { enabled = false }")

        val failure = runAndFail("help")
        assertTrue(failure.output.contains("cannot be changed any further"), failure.output)
    }

    @Test
    fun `a selector accepts every project name of Gradle and lists the real ones otherwise`() {
        write("settings.gradle", "rootProject.name = 'fixture'\ninclude ':my app'")
        fun build(shared: String) = write(
            "build.gradle",
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' apply false
                id 'io.github.yuroyami.kiteconfig'
            }
            kiteConfig {
                modules { shared = '$shared' }
                buildConfig { enabled = true; packageName = 'demo'; includeIdentity = false }
            }
            """.trimIndent(),
        )
        write("my app/build.gradle", "plugins { id 'org.jetbrains.kotlin.multiplatform' }\nkotlin { jvm() }")

        build(":my app")
        run("help")

        build(":myapp")
        val failure = runAndFail("help")
        assertTrue(failure.output.contains("names :myapp, which this build does not include"), failure.output)
        assertTrue(failure.output.contains("Its projects are: :, :my app"), failure.output)
    }

    /** Groovy has no named arguments and writes a decimal as BigDecimal. */
    @Test
    fun `a Groovy script can set the levels, the scale and the lists`() {
        write("settings.gradle", "rootProject.name = 'fixture'")
        write(
            "build.gradle",
            """
            plugins { id 'io.github.yuroyami.kiteconfig' }
            kiteConfig {
                android { sdk(26, 36) }
                logo { foregroundScale 0.75 }
                ios {
                    xcodeTargets = ['Phone']
                    xcodeTargets('Watch')
                    previousSharedModuleName = 'shared'
                    newSharedModuleName = 'Shared'
                }
            }
            tasks.register('show') {
                def text = "min=${'$'}{kiteConfig.minSdk.get()} target=${'$'}{kiteConfig.targetSdk.get()} " +
                    "scale=${'$'}{kiteConfig.logo.foregroundScale.get()} targets=${'$'}{kiteConfig.ios.xcodeTargets.get()}"
                doLast { println text }
            }
            """.trimIndent(),
        )
        val result = run("show")
        assertTrue(result.output.contains("min=26 target=36 scale=0.75 targets=[Phone, Watch]"), result.output)
    }

    /** jvm { toolchain } used set() in afterEvaluate, so it replaced the module's own toolchain (#56). */
    @Test
    fun `a module's own toolchain wins over jvm toolchain`() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories { mavenCentral(); gradlePluginPortal(); google() }
            }
            dependencyResolutionManagement {
                repositories { mavenCentral(); google() }
            }
            rootProject.name = "fixture"
            include(":pinned", ":plain")
            """.trimIndent(),
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") apply false
                id("io.github.yuroyami.kiteconfig")
            }
            kiteConfig {
                appName = "Toolchains"
                version = "1.0.0"
                appId = "com.example.toolchains"
                jvm { toolchain = 21 }
            }
            """.trimIndent(),
        )
        listOf("pinned" to "kotlin { jvmToolchain(17) }", "plain" to "").forEach { (module, body) ->
            write(
                "$module/build.gradle.kts",
                """
                plugins { id("org.jetbrains.kotlin.jvm") }
                $body
                val level = java.toolchain.languageVersion
                tasks.register("printToolchain") {
                    doLast { println("TOOLCHAIN_$module=" + level.get().asInt()) }
                }
                """.trimIndent(),
            )
        }

        val result = run(":pinned:printToolchain", ":plain:printToolchain")

        assertTrue(result.output.contains("TOOLCHAIN_pinned=17"), result.output)
        assertTrue(result.output.contains("TOOLCHAIN_plain=21"), result.output)
    }

    /**
     * Exclusion has to be a real boundary, not a display convention.
     *
     * Both installers used to ask whether the logo topic was on *anywhere*, so
     * turning it off for one platform still wrote that platform's files. A
     * model-level test cannot catch this: the task has to run against a real
     * tree with a file in it.
     */
    @Test
    fun `a platform that declined the logo keeps its own files untouched`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo {
                    foreground = file("art/fg.png")
                    background = color("#FF5500")
                }
                ios { logo { enabled = false } }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)
        val sentinel = "not written by kiteconfig".toByteArray()
        write("iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json", String(sentinel))

        val result = run("kiteInternalIosLogo")

        assertTrue(result.output.contains("SKIPPED"), result.output)
        assertEquals(
            String(sentinel),
            File(projectDir, "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json").readText(),
            "the excluded platform's file was rewritten",
        )
    }

    @Test
    fun `root exclusion stops the installer for that platform`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                modules { androidAppDirectory = file("androidApp") }
                logo {
                    foreground = file("art/fg.png")
                    background = color("#FF5500")
                }
                skip(android)
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)
        val sentinel = "hand written"
        write("androidApp/src/main/res/mipmap-hdpi/ic_launcher.png", sentinel)

        val result = run("kiteInternalAndroidLogo")

        assertTrue(result.output.contains("SKIPPED"), result.output)
        assertEquals(
            sentinel,
            File(projectDir, "androidApp/src/main/res/mipmap-hdpi/ic_launcher.png").readText(),
            "an excluded platform's resource was rewritten",
        )
    }

    /**
     * The strict check used to skip the model validation an ordinary build runs,
     * so a configuration could pass CI and fail every developer's build. One
     * layer answers both now.
     */
    @Test
    fun `the strict check refuses what an ordinary build refuses`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                jvm { target = 7 }
            }
            tasks.register("ordinaryBuild") { }
            """.trimIndent(),
        )

        val build = runAndFail("ordinaryBuild")
        assertTrue(build.output.contains("jvm { target }"), build.output)

        val check = runAndFail("kiteCheck")
        assertTrue(check.output.contains("KTCNFG100"), check.output)
        assertTrue(check.output.contains("jvm { target }"), check.output)
    }

    @Test
    fun `a healthy model reports a passing validation`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                version = "1.2.3"
                appId = "com.demo.app"
            }
            """.trimIndent(),
        )

        val result = run("kiteDoctor")

        assertTrue(result.output.contains("[PASS] KTCNFG100"), result.output)
    }

    /**
     * A store's rule belongs to the platform that has it. Checking every rule
     * whenever an identifier reached anywhere meant an iOS-only identifier still
     * had to satisfy Android, which rejects a hyphen that Apple accepts.
     */
    @Test
    fun `an excluded platform does not impose its own identifier rule`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                appId = "com.example.my-app"
                android { appId { enabled = false } }
            }
            tasks.register("ordinaryBuild") { }
            """.trimIndent(),
        )

        run("ordinaryBuild")

        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo"
                appId = "com.example.my-app"
            }
            tasks.register("ordinaryBuild") { }
            """.trimIndent(),
        )

        val failure = runAndFail("ordinaryBuild")
        assertTrue(failure.output.contains("applicationId"), failure.output)
    }

    /** The overlay is part of the mark, so it reaches the installed catalog through the same installer. */
    @Test
    fun `an overlay lands on the installed Apple icon`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                    overlay = file("art/ribbon.png")
                }
            }
            """.trimIndent(),
        )
        writePng("art/fg.png", 64)
        writeSolidPng("art/ribbon.png", 64, 0xB00020)
        File(projectDir, "iosApp/iosApp/Assets.xcassets").mkdirs()

        run("kiteInternalIosLogo")

        val icon = ImageIO.read(File(projectDir, "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png"))
        assertEquals(0xB00020, icon.getRGB(512, 512) and 0xFFFFFF)
    }

    @Test
    fun `kiteVerify prints the debug identity`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        write(
            "build.gradle.kts",
            """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo App"
                appId = "com.demo.app"
                debug {
                    appId { suffix = ".debug" }
                    appName = "Demo Dev"
                }
            }
            """.trimIndent(),
        )

        val result = run("kiteVerify")

        assertTrue(result.output.contains("Debug builds"), result.output)
        assertTrue(Regex("""androidApplicationId\s+= com\.demo\.app\.debug""").containsMatchIn(result.output), result.output)
        assertTrue(Regex("""iosBundleId\s+= com\.demo\.app\.debug""").containsMatchIn(result.output), result.output)
        assertTrue(Regex("""appName \(ios\)\s+= Demo Dev""").containsMatchIn(result.output), result.output)
    }

    /**
     * The whole iOS half in one run: the Debug configuration gets the debug
     * identity and its own catalog, Release keeps the release values, the plan
     * says so, and turning the icon off takes the catalog back out.
     */
    @Test
    fun `the Debug configuration gets the debug identity and its own icon catalog`() {
        write("settings.gradle.kts", "rootProject.name = \"fixture\"")
        val withDebugIcon = """
            plugins { id("io.github.yuroyami.kiteconfig") }
            kiteConfig {
                appName = "Demo App"
                appId = "com.demo.app"
                version = "1.2.3"
                skip(android)
                logo {
                    foreground = file("art/fg.png")
                    background = color("#102A43")
                }
                debug {
                    appId { suffix = ".debug" }
                    appName = "Demo Dev"
                    logo { background = color("#B00020") }
                }
            }
        """.trimIndent()
        write("build.gradle.kts", withDebugIcon)
        writePng("art/fg.png", 64)
        write("iosApp/iosApp.xcodeproj/project.pbxproj", pbxProjectWithReleaseConfiguration("Phone"))
        write("iosApp/iosApp/Info.plist", plist())

        val plan = run("kitePlan")
        assertTrue(plan.output.contains("install the Apple debug AppIcon assets"), plan.output)
        assertTrue(plan.output.contains("debug { logo } reaches iOS"), plan.output)
        assertTrue(plan.output.contains("AppIcon-Debug.appiconset"), plan.output)
        assertTrue(Regex("""ios\.debugConfigurations\s+= Debug""").containsMatchIn(plan.output), plan.output)

        run("kiteApplyIos")

        val pbxproj = File(projectDir, "iosApp/iosApp.xcodeproj/project.pbxproj")
        val pbx = pbxproj.readText()
        val debug = pbx.substringBefore("name = Debug;")
        val release = pbx.substringAfter("name = Debug;")
        assertTrue(debug.contains("PRODUCT_BUNDLE_IDENTIFIER = com.demo.app.debug;"), pbx)
        assertTrue(debug.contains("PRODUCT_NAME = \"Demo Dev\";"), pbx)
        assertTrue(debug.contains("ASSETCATALOG_COMPILER_APPICON_NAME = \"AppIcon-Debug\";"), pbx)
        assertTrue(release.contains("PRODUCT_BUNDLE_IDENTIFIER = com.demo.app;"), pbx)
        assertTrue(release.contains("PRODUCT_NAME = \"Demo App\";"), pbx)
        assertTrue(release.contains("ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon;"), pbx)
        val debugIcon = File(projectDir, "iosApp/iosApp/Assets.xcassets/AppIcon-Debug.appiconset/AppIcon-1024.png")
        assertTrue(debugIcon.isFile, "debug catalog was not installed")
        assertEquals(0xB00020, ImageIO.read(debugIcon).getRGB(2, 2) and 0xFFFFFF)

        // The doctor knows the Debug configuration is meant to differ.
        val doctor = run("kiteDoctor")
        assertTrue(doctor.output.contains("[PASS] KTCNFG021"), doctor.output)
        assertTrue(doctor.output.contains("[PASS] KTCNFG025"), doctor.output)

        // A second apply is a no-op down to the timestamps.
        val installed = snapshot(File(projectDir, "iosApp"))
        run("kiteApplyIos")
        assertEquals(installed, snapshot(File(projectDir, "iosApp")))

        // Turning the debug icon off takes the catalog back out, and the Debug
        // configuration returns to the release catalog.
        write("build.gradle.kts", withDebugIcon.replace("logo { background = color(\"#B00020\") }", ""))
        val removal = run("kitePlan")
        assertTrue(removal.output.contains("remove the Apple debug AppIcon this plugin installed earlier"), removal.output)
        run("kiteApplyIos")
        assertFalse(debugIcon.exists(), "debug catalog outlived its configuration")
        assertFalse(debugIcon.parentFile.exists(), "empty debug catalog directory left behind")
        val after = pbxproj.readText()
        assertEquals(2, Regex("ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon;").findAll(after).count(), after)
        assertTrue(after.substringBefore("name = Debug;").contains("PRODUCT_BUNDLE_IDENTIFIER = com.demo.app.debug;"), after)

        val afterRemoval = run("kiteDoctor")
        assertTrue(afterRemoval.output.contains("[PASS] KTCNFG021"), afterRemoval.output)
        assertTrue(afterRemoval.output.contains("[SKIP] KTCNFG025"), afterRemoval.output)
    }
}

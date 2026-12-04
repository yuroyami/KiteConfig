package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.KiteConfigException
import io.github.yuroyami.kiteconfig.core.OwnedOutputSafety
import io.github.yuroyami.kiteconfig.core.PbxConfigurationOverride
import io.github.yuroyami.kiteconfig.core.PlistConflictPolicy
import io.github.yuroyami.kiteconfig.core.deriveUpgradeUuid
import io.github.yuroyami.kiteconfig.core.rewritePbxproj
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class KiteConfigDiagnosticsTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `a core failure keeps its own class name in the summary`() {
        assertEquals("KiteConfigException: bad path", diagnosticExceptionSummary(KiteConfigException("bad path")))
    }

    @Test
    fun `malformed pbxproj is a stable fail-closed finding`() {
        val pbxproj = tempDir.resolve("project.pbxproj").apply { writeText("not an OpenStep project") }

        val findings = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, pbxprojFile = pbxproj),
        )

        val scope = findings.single { it.id == "KTCNFG021" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, scope.severity)
        assertTrue(scope.detail.contains("root must be exactly one dictionary"), scope.detail)
        assertTrue(scope.remediation!!.contains("never rewritten globally"), scope.remediation)
    }

    @Test
    fun `filesystem read failure becomes a finding instead of escaping`() {
        val findings = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                manifestFile = tempDir, // a directory cannot be read as UTF-8 text
            ),
        )

        val manifest = findings.single { it.id == "KTCNFG002" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, manifest.severity)
        assertTrue(manifest.detail.contains(tempDir.path), manifest.detail)
    }

    @Test
    fun `diagnostics reject configured files outside the root project`() {
        val project = tempDir.resolve("project").apply { mkdirs() }
        val outside = tempDir.resolve("outside.xml").apply {
            writeText("<manifest><application /></manifest>")
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                manifestFile = outside,
                projectRootDir = project,
            ),
        ).single { it.id == "KTCNFG001" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("outside the root project directory"), finding.detail)
    }

    @Test
    fun `manifest diagnostic parses the exact application label structurally`() {
        val manifest = tempDir.resolve("AndroidManifest.xml").apply {
            writeText(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <!-- android:label in a comment must not be read as the real one -->
                    <application android:label="Hand Written" />
                </manifest>
                """.trimIndent(),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Demo", manifestFile = manifest),
        ).single { it.id == "KTCNFG002" }

        assertEquals(KiteConfigDiagnosticSeverity.WARNING, finding.severity)
        assertEquals("Demo", finding.expected)
        assertEquals("Hand Written", finding.actual)
        assertEquals(manifest.path, finding.location)
    }

    /**
     * A manifest with no label used to be an error telling the reader to add a
     * placeholder. The overlay supplies the label now, so there is nothing to add.
     */
    @Test
    fun `a manifest with no label is correct, not a finding`() {
        val manifest = tempDir.resolve("AndroidManifest.xml").apply {
            writeText(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application />
                </manifest>
                """.trimIndent(),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Demo", manifestFile = manifest),
        ).single { it.id == "KTCNFG002" }

        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity)
    }

    /** The 1.0.0 placeholder line still resolves, so it is not worth a warning. */
    @Test
    fun `the old appName placeholder still passes`() {
        val manifest = tempDir.resolve("AndroidManifest.xml").apply {
            writeText(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:label="${'$'}{appName}" />
                </manifest>
                """.trimIndent(),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Demo", manifestFile = manifest),
        ).single { it.id == "KTCNFG002" }

        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity)
    }

    @Test
    fun `Android logo diagnostics require the installed launcher resource references`() {
        val manifest = tempDir.resolve("AndroidManifest.xml")
        fun finding(icon: String, roundIcon: String?): KiteConfigDiagnostic {
            manifest.writeText(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:icon="$icon"${roundIcon?.let { " android:roundIcon=\"$it\"" }.orEmpty()} />
                </manifest>
                """.trimIndent(),
            )
            return KiteConfigDiagnosticEngine.evaluate(
                quietContext(propagateLogo = true, manifestFile = manifest),
            ).single { it.id == "KTCNFG003" }
        }

        val stale = finding("@mipmap/legacy_icon", "@mipmap/legacy_round")
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, stale.severity)
        assertTrue(stale.remediation!!.contains("@mipmap/ic_launcher"), stale.remediation)

        val missingRound = finding("@mipmap/ic_launcher", null)
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, missingRound.severity)

        val aligned = finding("@mipmap/ic_launcher", "@mipmap/ic_launcher_round")
        assertEquals(KiteConfigDiagnosticSeverity.PASS, aligned.severity)
    }

    @Test
    fun `plist diagnostic rejects duplicate keys instead of accepting matching text`() {
        val plist = tempDir.resolve("Info.plist").apply {
            writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <plist version="1.0"><dict>
                    <key>CFBundleDisplayName</key><string>${'$'}(PRODUCT_NAME)</string>
                    <key>CFBundleDisplayName</key><string>${'$'}(PRODUCT_NAME)</string>
                    <key>CFBundleName</key><string>${'$'}(PRODUCT_NAME)</string>
                </dict></plist>
                """.trimIndent(),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                syncIos = true,
                sanitizeIosProject = true,
                infoPlistFile = plist,
            ),
        ).single { it.id == "KTCNFG011" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("duplicate root key"), finding.detail)
    }

    @Test
    fun `plist diagnostic rejects internal doctype entities`() {
        val plist = tempDir.resolve("Info.plist").apply {
            writeText(
                """
                <?xml version="1.0"?>
                <!DOCTYPE plist [<!ENTITY x "boom">]>
                <plist version="1.0"><dict>
                    <key>CFBundleDisplayName</key><string>&x;</string>
                </dict></plist>
                """.trimIndent(),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                syncIos = true,
                sanitizeIosProject = true,
                infoPlistFile = plist,
            ),
        ).single { it.id == "KTCNFG011" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("internal DTD"), finding.detail)
    }

    @Test
    fun `a missing Info plist at the default path is skipped, as kiteApply skips it`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, sanitizeIosProject = true, infoPlistFile = tempDir.resolve("Info.plist"))
                .copy(infoPlistExplicit = false),
        ).single { it.id == "KTCNFG010" }

        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, finding.severity, finding.detail)
        assertTrue(finding.detail.contains("No source Info.plist"), finding.detail)
    }

    @Test
    fun `a missing Xcode project at the default path is skipped, as kiteApply skips it`() {
        val missing = tempDir.resolve("project.pbxproj")
        val default = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, pbxprojFile = missing).copy(pbxprojExplicit = false),
        ).single { it.id == "KTCNFG020" }
        val named = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, pbxprojFile = missing).copy(pbxprojExplicit = true),
        ).single { it.id == "KTCNFG020" }

        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, default.severity, default.detail)
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, named.severity, named.detail)
    }

    @Test
    fun `a missing Info plist that the build script names is an error`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, sanitizeIosProject = true, infoPlistFile = tempDir.resolve("Info.plist"))
                .copy(infoPlistExplicit = true),
        ).single { it.id == "KTCNFG010" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.detail)
        assertTrue(finding.detail.contains("does not exist"), finding.detail)
    }

    @Test
    fun `plist diagnostic verifies configured boolean flags`() {
        val plist = tempDir.resolve("Info.plist").apply {
            writeText(
                plist(
                    "\t<key>ITSAppUsesNonExemptEncryption</key>\n\t<true/>",
                ),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                syncIos = true,
                sanitizeIosProject = true,
                infoPlistFile = plist,
                usesNonExemptEncryption = false,
            ),
        ).single { it.id == "KTCNFG011" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("ITSAppUsesNonExemptEncryption"), finding.detail)
        assertTrue(finding.detail.contains("<false/>"), finding.detail)
    }

    @Test
    fun `plist diagnostic reports KEEP conflicts as intentionally preserved warnings`() {
        val plist = tempDir.resolve("Info.plist").apply {
            writeText(
                plist(
                    "\t<key>CFBundleDisplayName</key>\n\t<string>Legacy name</string>\n" +
                        "\t<key>CFBundleName</key>\n\t<string>Legacy name</string>",
                ),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                syncIos = true,
                sanitizeIosProject = true,
                infoPlistFile = plist,
                plistConflictPolicy = PlistConflictPolicy.KEEP,
            ),
        ).single { it.id == "KTCNFG011" }

        assertEquals(KiteConfigDiagnosticSeverity.WARNING, finding.severity)
        assertTrue(finding.detail.contains("preserved by conflictPolicy=KEEP"), finding.detail)
    }

    @Test
    fun `plist diagnostic reports pending REPLACE conflicts as actionable drift`() {
        val plist = tempDir.resolve("Info.plist").apply {
            writeText(
                plist(
                    "\t<key>CFBundleDisplayName</key>\n\t<string>Legacy name</string>\n" +
                        "\t<key>CFBundleName</key>\n\t<string>Legacy name</string>",
                ),
            )
        }

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateAppName = true,
                appName = "Demo",
                syncIos = true,
                sanitizeIosProject = true,
                infoPlistFile = plist,
                plistConflictPolicy = PlistConflictPolicy.REPLACE,
            ),
        ).single { it.id == "KTCNFG011" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("conflictPolicy=REPLACE"), finding.detail)
        assertTrue(finding.detail.contains("CFBundleDisplayName"), finding.detail)
    }

    @Test
    fun `pbx diagnostic reports configured value drift and passes after rewrite`() {
        val original = checkNotNull(
            javaClass.getResourceAsStream("/fixtures/RealApp.xcodeproj/project.pbxproj"),
        ).bufferedReader().use { it.readText() }
        val pbxproj = tempDir.resolve("project.pbxproj").apply { writeText(original) }
        val context = quietContext(
            propagateAppName = true,
            appName = "Diagnostic Name",
            syncIos = true,
            pbxprojFile = pbxproj,
        )

        val drift = KiteConfigDiagnosticEngine.evaluate(context).single { it.id == "KTCNFG021" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, drift.severity)
        assertTrue(drift.detail.contains("PRODUCT_NAME"), drift.detail)

        val rewritten = rewritePbxproj(
            original,
            marketingVersion = null,
            buildNumber = null,
            appName = "Diagnostic Name",
            bundleId = null,
            locales = null,
        )
        assertTrue(rewritten.errors.isEmpty(), rewritten.errors.joinToString())
        pbxproj.writeText(rewritten.text)

        val aligned = KiteConfigDiagnosticEngine.evaluate(context).single { it.id == "KTCNFG021" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, aligned.severity)
    }

    /** Xcode leaves a safe name like Jetzy unquoted and KiteConfig quotes it. Both spell the same value. */
    @Test
    fun `pbx diagnostic passes a project that differs only in quotes`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(alignedAppContext()).single { it.id == "KTCNFG021" }

        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
        // The note names the one setting kiteApplyIos would still rewrite, and no other.
        assertTrue(finding.detail.contains("PRODUCT_NAME"), finding.detail)
        listOf("MARKETING_VERSION", "CURRENT_PROJECT_VERSION", "PRODUCT_BUNDLE_IDENTIFIER").forEach {
            assertFalse(finding.detail.contains(it), finding.detail)
        }
    }

    @Test
    fun `pbx diagnostic names only the settings whose value differs`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(alignedAppContext().copy(iosMarketingVersion = "1.5.0"))
            .single { it.id == "KTCNFG021" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.toString())
        assertTrue(finding.detail.contains("MARKETING_VERSION"), finding.detail)
        listOf("CURRENT_PROJECT_VERSION", "PRODUCT_BUNDLE_IDENTIFIER", "PRODUCT_NAME").forEach {
            assertFalse(finding.detail.contains(it), finding.detail)
        }
    }

    @Test
    fun `pbx diagnostic passes knownRegions that differ only in order`() {
        // The fixture lists en before Base, as Xcode does. KiteConfig writes Base first.
        val finding = KiteConfigDiagnosticEngine.evaluate(
            alignedAppContext().copy(propagateLocaleList = true, locales = listOf("en")),
        ).single { it.id == "KTCNFG021" }

        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
        assertTrue(finding.detail.contains("knownRegions"), finding.detail)
    }

    @Test
    fun `Android icon diagnostics reject a tampered manifest-owned output`() {
        val project = tempDir.resolve("android-project").apply { mkdirs() }
        val res = project.resolve("app/src/main/res")
        val expectedPaths = SyncAndroidLogoTask.OUTPUT_RELATIVE_PATHS
            .filterNot { it.startsWith("mipmap-anydpi-v33/") }
        val files = expectedPaths.mapIndexed { index, path -> path to byteArrayOf(index.toByte(), 7) }.toMap()
        val manifest = res.parentFile.resolve(".kiteconfig/android-logo-owned-files-v1")
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = res,
            manifestFile = manifest,
            projectRoot = project,
            owner = "android-logo",
            files = files,
        )
        res.resolve(expectedPaths.first()).writeBytes(byteArrayOf(99))

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                propagateLogo = true,
                androidResDir = res,
                projectRootDir = project,
            ),
        ).single { it.id == "KTCNFG031" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("checksum differs"), finding.detail)
    }

    @Test
    fun `iOS icon diagnostics reject a missing manifest-owned output`() {
        val project = tempDir.resolve("ios-project").apply { mkdirs() }
        val icons = project.resolve("ios/App/Assets.xcassets/AppIcon.appiconset")
        val identity = SyncIosLogoTask.catalogIdentity(project, icons)
        val manifest = project.resolve("ios/App/.kiteconfig/$identity/owned-files-v1")
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = icons,
            manifestFile = manifest,
            projectRoot = project,
            owner = identity,
            files = SyncIosLogoTask.OUTPUT_FILE_NAMES.associateWith { it.toByteArray() },
        )
        icons.resolve("Contents.json").delete()

        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(
                syncIos = true,
                propagateLogo = true,
                appiconsetDir = icons,
                projectRootDir = project,
            ),
        ).single { it.id == "KTCNFG022" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("missing"), finding.detail)
    }

    @Test
    fun `Android selector diagnostic retains invalid duplicate and unknown entries`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                androidApplicationProjects = listOf("phone", ":missing", ":phone", ":phone"),
                detectedAndroidApplicationProjects = listOf(":phone", ":tablet"),
            ),
        ).single { it.id == "KTCNFG070" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("invalid absolute Gradle project path"), finding.detail)
        assertTrue(finding.detail.contains("\":missing\""), finding.detail)
        assertTrue(finding.detail.contains("duplicate selector(s): \":phone\""), finding.detail)
    }

    @Test
    fun `Android selector diagnostic rejects implicit ambiguity only for active app scope`() {
        val active = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Demo").copy(
                detectedAndroidApplicationProjects = listOf(":phone", ":tablet"),
            ),
        ).single { it.id == "KTCNFG070" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, active.severity)
        assertTrue(active.detail.contains(":phone, :tablet"), active.detail)
        assertTrue(active.detail.contains("no explicit modules { androidApps }"), active.detail)

        val inactive = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(detectedAndroidApplicationProjects = listOf(":phone", ":tablet")),
        ).single { it.id == "KTCNFG070" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, inactive.severity)
    }

    @Test
    fun `iOS selector diagnostic preserves and reports duplicate target names`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true).copy(iosTargetNames = listOf("Phone", "Phone")),
        ).single { it.id == "KTCNFG071" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("duplicate target name(s): \"Phone\""), finding.detail)
    }

    @Test
    fun `Android selector diagnostic rejects multi-app single-sink features`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateLogo = true).copy(
                androidApplicationProjects = listOf(":phone", ":tablet"),
                detectedAndroidApplicationProjects = listOf(":phone", ":tablet"),
            ),
        ).single { it.id == "KTCNFG070" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("at most one effective Android application"), finding.detail)
    }

    @Test
    fun `iOS selector diagnostic rejects one bundle id across multiple targets`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true).copy(
                iosTargetNames = listOf("Phone", "Tablet"),
                iosBundleId = "com.example.demo",
                propagateBundleId = true,
            ),
        ).single { it.id == "KTCNFG071" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("one propagated bundle identifier"), finding.detail)
    }

    @Test
    fun `long cross-platform app name warns for Apple bundle-name UX`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, propagateAppName = true, appName = "Sixteen CharName"),
        ).single { it.id == "KTCNFG012" }

        assertEquals(KiteConfigDiagnosticSeverity.WARNING, finding.severity)
        assertTrue(finding.detail.contains("fewer than 16"), finding.detail)
    }

    @Test
    fun `universal AppIcon diagnostic requires a compatible deployment target`() {
        // Nobody types this value any more, so a project that does not state it is
        // a fact to report rather than something the reader forgot.
        val unstated = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, propagateLogo = true),
        ).single { it.id == "KTCNFG023" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, unstated.severity)

        val compatible = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, propagateLogo = true).copy(iosDeploymentTarget = "12.0"),
        ).single { it.id == "KTCNFG023" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, compatible.severity)

        val tooOld = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true, propagateLogo = true).copy(iosDeploymentTarget = "11.0"),
        ).single { it.id == "KTCNFG023" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, tooOld.severity)
        assertTrue(tooOld.remediation!!.contains("Xcode"), tooOld.remediation)
    }

    @Test
    fun `active unsupported AGP and KGP versions are errors only when relevant`() {
        val relevant = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                agpRequired = true,
                agpOnClasspath = true,
                activeAgpVersion = "9.6.0",
                kgpRequired = true,
                kgpOnClasspath = true,
                activeKgpVersion = "2.6.0",
            ),
        )

        val agp = relevant.single { it.id == "KTCNFG061" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, agp.severity)
        assertEquals("9.6.0", agp.actual)
        val kgp = relevant.single { it.id == "KTCNFG062" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, kgp.severity)
        assertEquals("2.6.0", kgp.actual)

        val irrelevant = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                agpOnClasspath = true,
                activeAgpVersion = "9.6.0",
                kgpOnClasspath = true,
                activeKgpVersion = "2.6.0",
            ),
        )
        assertEquals(
            KiteConfigDiagnosticSeverity.SKIPPED,
            irrelevant.single { it.id == "KTCNFG061" }.severity,
        )
        assertEquals(
            KiteConfigDiagnosticSeverity.SKIPPED,
            irrelevant.single { it.id == "KTCNFG062" }.severity,
        )
    }

    @Test
    fun `desktop identity reports SKIPPED when the block is off and PASS listing what propagates when on`() {
        val off = KiteConfigDiagnosticEngine.evaluate(quietContext().copy(propagateDesktop = false))
            .single { it.id == "KTCNFG080" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, off.severity, off.toString())

        val on = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Demo").copy(propagateDesktop = true),
        ).single { it.id == "KTCNFG080" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, on.severity, on.toString())
        assertTrue(on.detail.contains("packageName"), on.detail)
    }

    @Test
    fun `desktop identity warns when enabled with nothing configured to propagate`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(quietContext().copy(propagateDesktop = true))
            .single { it.id == "KTCNFG080" }
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, finding.severity, finding.toString())
    }

    @Test
    fun `desktop icons is SKIPPED when logo skips desktop`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, desktopIconsExplicit = false),
        ).single { it.id == "KTCNFG081" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, finding.severity, finding.toString())
        assertTrue(finding.detail.contains("skips desktop"), finding.detail)
    }

    @Test
    fun `desktop icons passes an explicit icons = true backed by a logo block`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateLogo = true).copy(propagateDesktop = true, desktopIconsExplicit = true),
        ).single { it.id == "KTCNFG081" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
    }

    @Test
    fun `desktop icons is SKIPPED when no logo art flows`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, desktopIconsExplicit = false),
        ).single { it.id == "KTCNFG081" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, finding.severity, finding.toString())
    }

    @Test
    fun `compose compatibility is SKIPPED unless a desktop app requires it`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(quietContext().copy(composeRequired = false))
            .single { it.id == "KTCNFG082" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, finding.severity, finding.toString())
    }

    @Test
    fun `compose compatibility rejects an unsupported active version`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(composeRequired = true, composeOnClasspath = true, activeComposeVersion = "1.14.0"),
        ).single { it.id == "KTCNFG082" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.toString())
        assertEquals("1.14.0", finding.actual)
    }

    @Test
    fun `compose compatibility passes a supported active version`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(composeRequired = true, composeOnClasspath = true, activeComposeVersion = "1.12.0-rc01"),
        ).single { it.id == "KTCNFG082" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
    }

    @Test
    fun `desktop application selection reports ambiguity across detected candidates`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                propagateDesktop = true,
                detectedDesktopApplicationProjects = listOf(":deskA", ":deskB"),
            ),
        ).single { it.id == "KTCNFG083" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.toString())
        assertTrue(finding.detail.contains(":deskA, :deskB"), finding.detail)
    }

    @Test
    fun `desktop application selection rejects an unknown explicit selector`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                propagateDesktop = true,
                desktopApplicationProjects = listOf(":missing"),
                detectedDesktopApplicationProjects = listOf(":deskA"),
            ),
        ).single { it.id == "KTCNFG083" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.toString())
        assertTrue(finding.detail.contains("do not identify a detected Compose Desktop application"), finding.detail)
    }

    @Test
    fun `desktop application selection passes a selector matching the sole detected app`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                propagateDesktop = true,
                desktopApplicationProjects = listOf(":deskA"),
                detectedDesktopApplicationProjects = listOf(":deskA"),
            ),
        ).single { it.id == "KTCNFG083" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
    }

    @Test
    fun `desktop bundle identifier rejects an illegal derived value`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateBundleId = true, desktopBundleId = "com.acme_app"),
        ).single { it.id == "KTCNFG084" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity, finding.toString())
    }

    @Test
    fun `desktop bundle identifier passes a legal derived value`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateBundleId = true, desktopBundleId = "com.acme.app"),
        ).single { it.id == "KTCNFG084" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
    }

    @Test
    fun `desktop package version warns on an over-cap or unparseable component but passes within-cap or absent ones`() {
        val overCap = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateVersion = true, versionName = "1.300.0"),
        ).single { it.id == "KTCNFG085" }
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, overCap.severity)

        // "0-beta1" is a PRESENT build component that does not parse as an Int, which
        // validateDesktopPackageVersion throws on when Msi/Exe is a target format.
        // Doctor must warn, not PASS: a PASS here would contradict a real build failure.
        val suffixed = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateVersion = true, versionName = "1.4.0-beta1"),
        ).single { it.id == "KTCNFG085" }
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, suffixed.severity)

        val withinCap = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateVersion = true, versionName = "1.4.0"),
        ).single { it.id == "KTCNFG085" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, withinCap.severity)

        // The build component is ABSENT here, not unparseable, so it defaults to 0
        // and still passes; only a component that is present and fails to parse warns.
        val absentComponent = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(propagateDesktop = true, propagateVersion = true, versionName = "1.4"),
        ).single { it.id == "KTCNFG085" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, absentComponent.severity)
    }

    @Test
    fun `desktop Linux package name reports the derived slug or a resolution failure`() {
        val derived = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "Jetzy").copy(propagateDesktop = true),
        ).single { it.id == "KTCNFG086" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, derived.severity, derived.toString())
        assertTrue(derived.detail.contains("jetzy"), derived.detail)

        val unresolvable = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "!!!").copy(propagateDesktop = true),
        ).single { it.id == "KTCNFG086" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, unresolvable.severity, unresolvable.toString())
    }

    @Test
    fun `desktop Linux package name passes an explicit override without deriving anything`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            quietContext(propagateAppName = true, appName = "!!!").copy(
                propagateDesktop = true,
                desktopLinuxPackageName = "jetzy-linux",
            ),
        ).single { it.id == "KTCNFG086" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, finding.severity, finding.toString())
        assertTrue(finding.detail.contains("jetzy-linux"), finding.detail)
    }

    @Test
    fun `windows upgrade code is SKIPPED by default and PASS with the derived value once opted in`() {
        val off = KiteConfigDiagnosticEngine.evaluate(quietContext().copy(propagateDesktop = true))
            .single { it.id == "KTCNFG087" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, off.severity, off.toString())

        val on = KiteConfigDiagnosticEngine.evaluate(
            quietContext().copy(
                propagateDesktop = true,
                propagateBundleId = true,
                desktopDeriveUpgradeUuid = true,
                appId = "com.acme.app",
            ),
        ).single { it.id == "KTCNFG087" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, on.severity, on.toString())
        assertTrue(on.detail.contains(deriveUpgradeUuid("com.acme.app")), on.detail)
    }

    @Test
    fun `json report is deterministic and escapes source text`() {
        val finding = KiteConfigDiagnostic(
            id = "KTCNFG777",
            severity = KiteConfigDiagnosticSeverity.ERROR,
            title = "A \"quoted\" title",
            detail = "line one\nline two\\tail\u2028\u2029\uD800",
            remediation = "tab\there",
        )

        val first = KiteConfigDiagnosticReports.json(listOf(finding))
        val second = KiteConfigDiagnosticReports.json(listOf(finding))

        assertEquals(first, second)
        assertTrue(first.contains("A \\\"quoted\\\" title"), first)
        assertTrue(first.contains("line one\\nline two\\\\tail"), first)
        assertTrue(first.contains("tab\\there"), first)
        assertTrue(first.contains("\\u2028\\u2029\\ud800"), first)
    }

    @Test
    fun `console diagnostics bound and escape uncontrolled finding text`() {
        val raw = "line\n\u001B[31m" + "x".repeat(10_000)
        val console = renderDiagnosticConsole(
            "probe",
            listOf(KiteConfigDiagnostic("KTCNFG777", KiteConfigDiagnosticSeverity.ERROR, raw, raw, raw)),
        )

        assertTrue(console.length < 7_000, console.length.toString())
        assertTrue(console.contains("line\\n\\u001b[31m"), console)
        assertTrue(!console.contains('\u001B'), console)
    }

    @Test
    fun `sarif contains stable rule ids and only actionable results`() {
        val report = KiteConfigDiagnosticReports.sarif(
            listOf(
                KiteConfigDiagnostic("KTCNFG001", KiteConfigDiagnosticSeverity.PASS, "Pass", "ok"),
                KiteConfigDiagnostic("KTCNFG002", KiteConfigDiagnosticSeverity.WARNING, "Warn", "careful"),
                KiteConfigDiagnostic("KTCNFG003", KiteConfigDiagnosticSeverity.ERROR, "Error", "broken"),
            ),
        )

        assertTrue(report.contains("\"version\": \"2.1.0\""), report)
        assertTrue(report.contains("\"ruleId\": \"KTCNFG002\""), report)
        assertTrue(report.contains("\"ruleId\": \"KTCNFG003\""), report)
        assertTrue(!report.contains("\"ruleId\": \"KTCNFG001\""), report)
    }

    @Test
    fun `sarif locations are project relative portable and URI encoded`() {
        val project = tempDir.resolve("checkout with space").apply { mkdirs() }
        val source = project.resolve("src/My File.kt")
        val relative = KiteConfigDiagnosticReports.sarif(
            listOf(
                KiteConfigDiagnostic(
                    "KTCNFG777",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Path",
                    "broken",
                    location = source.path,
                ),
            ),
            project,
        )
        assertTrue(relative.contains("src/My%20File.kt"), relative)
        assertTrue(!relative.contains(project.absolutePath), relative)

        val windows = KiteConfigDiagnosticReports.sarif(
            listOf(
                KiteConfigDiagnostic(
                    "KTCNFG778",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Windows path",
                    "broken",
                    location = "C:\\work tree\\src\\My File.kt",
                ),
            ),
        )
        assertTrue(windows.contains("file:///C:/work%20tree/src/My%20File.kt"), windows)
        assertTrue(!windows.contains("\\\\work"), windows)

        val hostile = KiteConfigDiagnosticReports.sarif(
            listOf(
                KiteConfigDiagnostic(
                    "KTCNFG779",
                    KiteConfigDiagnosticSeverity.ERROR,
                    "Hostile path",
                    "broken",
                    location = "bad\u0000\uD800",
                ),
            ),
        )
        assertTrue(hostile.contains("\"ruleId\": \"KTCNFG779\""), hostile)
        assertTrue(!hostile.contains('\u0000'), hostile)
    }

    @Test
    fun `enabled Android resource filtering rejects an empty locale allow-list`() {
        val finding = KiteConfigDiagnosticEngine.evaluate(
            KiteConfigDiagnosticContext(
                propagateAppName = false,
                propagateBundleId = false,
                propagateVersion = false,
                propagateLocaleList = false,
                filterAndroidResources = true,
            ),
        ).single { it.id == "KTCNFG040" }

        assertEquals(KiteConfigDiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.detail.contains("allow-list is empty"), finding.detail)
    }

    private fun quietContext(
        propagateAppName: Boolean = false,
        appName: String? = null,
        manifestFile: File? = null,
        syncIos: Boolean = false,
        sanitizeIosProject: Boolean = false,
        infoPlistFile: File? = null,
        usesNonExemptEncryption: Boolean? = null,
        plistConflictPolicy: PlistConflictPolicy = PlistConflictPolicy.FAIL,
        pbxprojFile: File? = null,
        propagateLogo: Boolean = false,
        appiconsetDir: File? = null,
        androidResDir: File? = null,
        projectRootDir: File? = tempDir,
    ) = KiteConfigDiagnosticContext(
        propagateAppName = propagateAppName,
        appName = appName,
        propagateVersion = false,
        propagateLocaleList = false,
        manifestFile = manifestFile,
        syncIos = syncIos,
        sanitizeIosProject = sanitizeIosProject,
        infoPlistFile = infoPlistFile,
        usesNonExemptEncryption = usesNonExemptEncryption,
        plistConflictPolicy = plistConflictPolicy,
        pbxprojFile = pbxprojFile,
        propagateLogo = propagateLogo,
        appiconsetDir = appiconsetDir,
        androidResDir = androidResDir,
        projectRootDir = projectRootDir,
        kgpRequired = false,
    )

    /** The model the AlignedApp fixture already matches. The fixture writes PRODUCT_NAME without quotes. */
    private fun alignedAppContext(): KiteConfigDiagnosticContext {
        val fixture = checkNotNull(
            javaClass.getResourceAsStream("/fixtures/AlignedApp.xcodeproj/project.pbxproj"),
        ) { "aligned Xcode fixture is missing" }.bufferedReader().use { it.readText() }
        val pbxproj = tempDir.resolve("project.pbxproj").apply { writeText(fixture) }
        return quietContext(propagateAppName = true, appName = "Jetzy", syncIos = true, pbxprojFile = pbxproj).copy(
            propagateVersion = true,
            iosMarketingVersion = "1.4.0",
            iosBuildNumber = "1001004000",
            propagateBundleId = true,
            iosBundleId = "com.example.jetzy",
        )
    }

    private fun plist(body: String) = """
        |<?xml version="1.0" encoding="UTF-8"?>
        |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        |<plist version="1.0">
        |<dict>
        |$body
        |</dict>
        |</plist>
    """.trimMargin()

    /**
     * The one iOS fact a passing build never teaches you: Xcode read the files
     * before Gradle wrote them.
     */
    @Test
    fun `an iOS project is told when its changes land in the next Xcode build`() {
        val automatic = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true).copy(autoRewrites = true),
        ).single { it.id == "KTCNFG095" }
        assertEquals(KiteConfigDiagnosticSeverity.WARNING, automatic.severity)
        assertTrue(automatic.detail.contains("next Xcode build"), automatic.detail)
        assertTrue(automatic.remediation!!.contains("kiteApplyIos"), automatic.remediation)
        assertTrue(automatic.remediation!!.contains("sync Gradle"), automatic.remediation)

        val manual = KiteConfigDiagnosticEngine.evaluate(
            quietContext(syncIos = true),
        ).single { it.id == "KTCNFG095" }
        assertTrue(manual.detail.contains("changes no iOS file"), manual.detail)

        // Nothing to warn about when iOS is not in the picture.
        assertTrue(
            KiteConfigDiagnosticEngine.evaluate(quietContext()).none { it.id == "KTCNFG095" },
        )
    }

    /** A Debug configuration with the debug identity is aligned only when the doctor knows it is meant to differ. */
    @Test
    fun `a Debug configuration carrying the debug identity is aligned only when the doctor knows about it`() {
        val fixture = checkNotNull(
            javaClass.getResourceAsStream("/fixtures/AlignedApp.xcodeproj/project.pbxproj"),
        ) { "aligned Xcode fixture is missing" }.bufferedReader().use { it.readText() }
        val rewritten = rewritePbxproj(
            original = fixture,
            marketingVersion = null,
            buildNumber = null,
            appName = null,
            bundleId = "com.example.jetzy",
            locales = null,
            configurationOverrides = mapOf("Debug" to PbxConfigurationOverride(bundleId = "com.example.jetzy.debug")),
        )
        assertTrue(rewritten.errors.isEmpty(), rewritten.errors.toString())
        val pbxproj = tempDir.resolve("project.pbxproj").apply { writeText(rewritten.text) }
        val base = quietContext(syncIos = true, pbxprojFile = pbxproj)
            .copy(propagateBundleId = true, iosBundleId = "com.example.jetzy")

        val unaware = KiteConfigDiagnosticEngine.evaluate(base).single { it.id == "KTCNFG021" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, unaware.severity)
        assertTrue(unaware.detail.contains("PRODUCT_BUNDLE_IDENTIFIER"), unaware.detail)

        val aware = KiteConfigDiagnosticEngine.evaluate(
            base.copy(iosDebugConfigurations = listOf("Debug"), iosDebugBundleId = "com.example.jetzy.debug"),
        ).single { it.id == "KTCNFG021" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, aware.severity)
    }

    @Test
    fun `the debug catalog is checked like the release one`() {
        val project = tempDir.resolve("project").apply { mkdirs() }
        val icons = project.resolve("iosApp/iosApp/Assets.xcassets/AppIcon-Debug.appiconset").apply { mkdirs() }
        val identity = SyncIosLogoTask.catalogIdentity(project, icons)
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = icons,
            manifestFile = project.resolve("iosApp/iosApp/.kiteconfig/$identity/owned-files-v1"),
            projectRoot = project,
            owner = identity,
            files = SyncIosLogoTask.OUTPUT_FILE_NAMES.associateWith { it.toByteArray() },
        )
        val context = quietContext(syncIos = true, propagateLogo = true, projectRootDir = project)

        val off = KiteConfigDiagnosticEngine.evaluate(context).single { it.id == "KTCNFG025" }
        assertEquals(KiteConfigDiagnosticSeverity.SKIPPED, off.severity)

        val on = KiteConfigDiagnosticEngine.evaluate(
            context.copy(propagateIosDebugLogo = true, iosDebugAppiconsetDir = icons),
        ).single { it.id == "KTCNFG025" }
        assertEquals(KiteConfigDiagnosticSeverity.PASS, on.severity)

        icons.resolve("Contents.json").delete()
        val broken = KiteConfigDiagnosticEngine.evaluate(
            context.copy(propagateIosDebugLogo = true, iosDebugAppiconsetDir = icons),
        ).single { it.id == "KTCNFG025" }
        assertEquals(KiteConfigDiagnosticSeverity.ERROR, broken.severity)
        assertTrue(broken.remediation.orEmpty().contains("kiteApplyIos"), broken.remediation)
    }
}

package io.github.yuroyami.kiteconfig.toolchain

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuildConfigTaskTest {

    private class Config(
        override val enabled: Boolean = true,
        override val includeIdentity: Boolean = true,
        override val packageName: String = "kiteconfig.generated",
        override val className: String = "KiteBuildConfig",
        override val fields: Map<String, String> = emptyMap(),
    ) : BuildConfigSettings

    private fun generate(
        config: Config,
        appName: String = "Demo",
        version: String = "4.1.1",
        buildNumber: String? = null,
        appId: String? = "com.acme.app",
        androidApplicationId: String? = null,
        iosBundleId: String? = null,
    ): Path {
        val out = Files.createTempDirectory("kite-buildconfig")
        generateBuildConfig(
            appName = appName, version = version, rebuild = 1, buildNumber = buildNumber, appId = appId,
            androidApplicationId = androidApplicationId, iosBundleId = iosBundleId, locales = listOf("en"),
            buildConfig = config, outputDir = out,
        )
        return out.resolve("kiteconfig/generated/KiteBuildConfig.kt")
    }

    @Test
    fun `the object holds the identity by default`() {
        val text = generate(Config()).readText()
        assertTrue("appName" in text && "1004001011" in text && "com.acme.app" in text, text)
    }

    @Test
    fun `a module with only an android id fails with identity and names the setting`() {
        val failure = assertFailsWith<IllegalArgumentException> {
            generate(Config(), appId = null, androidApplicationId = "com.acme.app")
        }
        assertTrue("iosBundleId" in failure.message.orEmpty(), failure.message)
    }

    // The way out for a module with one id, or with a build number that is not a whole number.
    @Test
    fun `without identity the object needs no id and no whole-number build number`() {
        val text = generate(
            Config(includeIdentity = false, fields = mapOf("API_URL" to "https://example.com")),
            buildNumber = "1.2.3", appId = null, androidApplicationId = "com.acme.app",
        ).readText()
        assertTrue("API_URL" in text, text)
        assertFalse("androidApplicationId" in text, text)
        assertFalse("versionCode" in text, text)
    }

    @Test
    fun `a blank app name is refused and the message names the module yaml setting`() {
        val failure = assertFailsWith<IllegalArgumentException> { generate(Config(), appName = " ") }
        assertTrue("plugins: kiteconfig: appName" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `an ios bundle id in a wrong format is refused`() {
        val failure = assertFailsWith<IllegalArgumentException> { generate(Config(), iosBundleId = "not an id") }
        assertTrue("plugins: kiteconfig: iosBundleId" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `the version is trimmed, as in the android check`() {
        val text = generate(Config(), version = " 4.1.1 ").readText()
        assertTrue("\"4.1.1\"" in text, text)
    }

    @Test
    fun `a disabled object writes no file`() {
        assertFalse(generate(Config(enabled = false)).exists())
    }
}

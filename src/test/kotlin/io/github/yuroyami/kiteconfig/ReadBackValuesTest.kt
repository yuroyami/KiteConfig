package io.github.yuroyami.kiteconfig

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The read-only view must report exactly what the engine resolved, so these
 * assert through the [KiteConfigValues] type rather than the extension.
 */
class ReadBackValuesTest {

    private fun values(): KiteConfigExtension {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        return project.extensions.getByType(KiteConfigExtension::class.java)
    }

    @Test
    fun `the version family reads back through the interface`() {
        val e = values()
        e.version.set("1.4.0")
        val read: KiteConfigValues = e

        assertEquals("1.4.0", read.version.get())
        assertEquals(1001004000, read.versionCode.get())
        assertEquals("1001004000", read.iosBuildNumber.get())
        assertEquals("1.4.0", read.iosMarketingVersion.get())
        assertEquals("1001004000", read.desktopBuildNumber.get())
    }

    @Test
    fun `identity reads back with its platform suffixes applied`() {
        val e = values()
        e.appName.set("Syncplay")
        e.appId.set("com.example.app")
        e.android.appId { suffix.set(".droid") }
        val read: KiteConfigValues = e

        assertEquals("Syncplay", read.appName.get())
        assertEquals("Syncplay", read.appNameFor(KitePlatform.ANDROID).get())
        assertEquals("com.example.app", read.appId.get())
        assertEquals("com.example.app.droid", read.appIdFor(KitePlatform.ANDROID).get())
        assertEquals("com.example.app.droid", read.androidApplicationId.get())
        assertEquals("com.example.app", read.iosBundleId.get())
        assertEquals("com.example.app", read.desktopBundleId.get())
    }

    @Test
    fun `build values read back including the sdk levels`() {
        val e = values()
        e.jvm { target.set(17) }
        e.locales { tags.set(listOf("en", "fr")) }
        e.android {
            sdk(min = 24, target = 35, compile = 35)
            ndk.set("27.0.12077973")
        }
        val read: KiteConfigValues = e

        assertEquals(listOf("en", "fr"), read.canonicalLocales.get())
        assertEquals(17, read.jvmTarget.get())
        assertEquals(24, read.minSdk.get())
        assertEquals(35, read.targetSdk.get())
        assertEquals(35, read.compileSdk.get())
        assertEquals("27.0.12077973", read.ndk.get())
    }

    @Test
    fun `each platform reads back the value it receives`() {
        val e = values()
        e.version.set("1.4.0")
        e.locales { tags.set(listOf("en")) }
        e.android.version.set("2.0.0")
        e.ios.locales { tags.set(listOf("en", "ja")) }
        e.android.jvm { target.set(11); toolchain.set(17) }
        val read: KiteConfigValues = e

        assertEquals("2.0.0", read.versionFor(KitePlatform.ANDROID).get())
        assertEquals("1.4.0", read.versionFor(KitePlatform.IOS).get())
        assertEquals(listOf("en", "ja"), read.localesFor(KitePlatform.IOS).get())
        assertEquals(listOf("en"), read.localesFor(KitePlatform.ANDROID).get())
        assertEquals(11, read.jvmTargetFor(KitePlatform.ANDROID).get())
        assertEquals(17, read.jvmToolchainFor(KitePlatform.ANDROID).get())
        assertEquals(null, read.jvmTargetFor(KitePlatform.DESKTOP).orNull)
    }
}

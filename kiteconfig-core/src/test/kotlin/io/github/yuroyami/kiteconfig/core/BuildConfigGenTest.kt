package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuildConfigGenTest {

    @Test
    fun `emits identity and custom fields under the chosen class name`() {
        val src = generateBuildConfigSource(
            packageName = "com.acme.gen",
            className = "BuildConfig",
            includeIdentity = true,
            appName = "Demo",
            versionName = "1.2.3",
            versionCode = 1001002003,
            androidApplicationId = "com.acme.app",
            iosBundleId = "com.acme.app.ios",
            locales = listOf("en"),
            customFields = listOf("BASE_URL: String = \"https://x\"", "TIMEOUT: Int = 30000"),
        )
        assertTrue(src.contains("package com.acme.gen"), src)
        assertTrue(src.contains("public object BuildConfig {"), src)
        assertTrue(src.contains("public const val versionCode: Int = 1001002003"), src)
        assertTrue(src.contains("public const val BASE_URL: String = \"https://x\""), src)
        assertTrue(src.contains("public const val TIMEOUT: Int = 30000"), src)
        assertTrue(src.contains("DO NOT EDIT"), src)
    }

    @Test
    fun `includeIdentity false emits only custom fields`() {
        val src = generateBuildConfigSource(
            "kiteconfig.generated", "Cfg", false, "", "", 0, "", "", emptyList(),
            listOf("FLAG: Boolean = true"),
        )
        assertFalse(src.contains("appName"), src)
        assertTrue(src.contains("public object Cfg {"), src)
        assertTrue(src.contains("public const val FLAG: Boolean = true"), src)
    }

    @Test
    fun `field line requires a valid identifier`() {
        assertThrows(IllegalArgumentException::class.java) { buildConfigFieldLine("String", "not valid", "\"x\"") }
        assertThrows(IllegalArgumentException::class.java) { buildConfigFieldLine("Int", "1abc", "5") }
        assertThrows(IllegalArgumentException::class.java) { buildConfigFieldLine("Int", "object", "5") }
        assertThrows(IllegalArgumentException::class.java) { buildConfigFieldLine("Int", "_", "5") }
        assertThrows(IllegalArgumentException::class.java) { buildConfigFieldLine("Int", "__", "5") }
        assertThrows(IllegalArgumentException::class.java) { source(className = "___") }
        assertEquals("OK_1: Int = 5", buildConfigFieldLine("Int", "OK_1", "5"))
    }

    @Test
    fun `string literal escaping produces a safe single literal`() {
        val lit = kotlinStringLiteral("a\"b\\c\$d\u0000\u000C\u001B\u2028\u2029\uD800")
        assertTrue(lit.startsWith("\"") && lit.endsWith("\""), lit)
        assertTrue(lit.contains("\\\""), lit)
        assertTrue(lit.contains("\\\\"), lit)
        assertTrue(lit.contains("\\\$d"), lit)
        assertTrue(lit.contains("\\u0000"), lit)
        assertTrue(lit.contains("\\u000C"), lit)
        assertTrue(lit.contains("\\u001B"), lit)
        assertTrue(lit.contains("\\u2028"), lit)
        assertTrue(lit.contains("\\u2029"), lit)
        assertTrue(lit.contains("\\uD800"), lit)
        assertFalse(
            lit.any { it == '\u0000' || it == '\u000C' || it == '\u001B' || it == '\u2028' || it == '\u2029' },
            lit,
        )
    }

    @Test
    fun `rejects duplicate custom fields and identity collisions`() {
        assertThrows(IllegalArgumentException::class.java) {
            source(customFields = listOf("FLAG: Boolean = true", "FLAG: Boolean = false"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            source(customFields = listOf("versionCode: Int = 7"))
        }
        // The identity names are available to a fields-only object.
        assertTrue(
            source(includeIdentity = false, customFields = listOf("versionCode: Int = 7"))
                .contains("public const val versionCode: Int = 7")
        )
    }

    @Test
    fun `rejects non-finite doubles and arbitrary source fragments`() {
        assertThrows(IllegalArgumentException::class.java) {
            buildConfigFieldLine("Double", "BAD", "NaN")
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildConfigFieldLine("Double", "BAD", "Infinity")
        }
        assertThrows(IllegalArgumentException::class.java) {
            source(customFields = listOf("X: String = \"safe\"; error(\"injected\")"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            source(customFields = listOf("X: Any = malicious()"))
        }
    }

    @Test
    fun `legacy field transport is parsed and rendered canonically`() {
        assertEquals("COUNT: Int = 5", parseBuildConfigField("COUNT : Int= 5").renderBody())
        assertEquals("LIMIT: Long = 9L", parseBuildConfigField("LIMIT: Long = 9").renderBody())
        assertEquals(
            "TEXT: String = \"a\\n\\\$b\"",
            parseBuildConfigField("TEXT: String = \"a\\n\\\$b\"").renderBody(),
        )
    }

    @Test
    fun `renders minimum integral constants as compilable Kotlin`() {
        assertEquals("MIN_INT: Int = Int.MIN_VALUE", BuildConfigField.IntValue("MIN_INT", Int.MIN_VALUE).renderBody())
        assertEquals("MIN_LONG: Long = Long.MIN_VALUE", BuildConfigField.LongValue("MIN_LONG", Long.MIN_VALUE).renderBody())
        assertTrue(
            source(
                includeIdentity = false,
                customFields = listOf("MIN_LONG: Long = -9223372036854775808L"),
            ).contains("public const val MIN_LONG: Long = Long.MIN_VALUE"),
        )
    }

    /** The same sources were compiled with Kotlin 2.4 and 2.5. */
    @Test
    fun `a name that hides a Kotlin type still gives source that compiles`() {
        val string = source(className = "String", customFields = listOf("X: String = \"a\""))
        assertTrue(string.contains("public const val X: kotlin.String = \"a\""), string)
        assertTrue(string.contains("public const val appName: kotlin.String ="), string)
        assertTrue(string.contains("public val locales: List<kotlin.String> ="), string)

        val int = source(className = "Int", customFields = listOf("MIN: Int = Int.MIN_VALUE"))
        assertTrue(int.contains("public const val versionCode: kotlin.Int = 1"), int)
        assertTrue(int.contains("public const val MIN: kotlin.Int = -2147483647 - 1"), int)

        val list = source(className = "List")
        assertTrue(list.contains("public val locales: kotlin.collections.List<String> ="), list)

        val fields = source(
            customFields = listOf(
                "Int: String = \"x\"", "Long: String = \"x\"",
                "MIN: Int = Int.MIN_VALUE", "MIN_LONG: Long = Long.MIN_VALUE", "SMALL: Int = -1",
            ),
        )
        assertTrue(fields.contains("public const val MIN: Int = -2147483647 - 1"), fields)
        assertTrue(fields.contains("public const val MIN_LONG: Long = -9223372036854775807L - 1L"), fields)
        assertTrue(fields.contains("public const val SMALL: Int = -1\n"), fields)
    }

    @Test
    fun `bounds custom field count and string payloads`() {
        assertThrows(IllegalArgumentException::class.java) {
            source(includeIdentity = false, customFields = List(513) { "F$it: Int = $it" })
        }
        assertThrows(IllegalArgumentException::class.java) {
            BuildConfigField.StringValue("HUGE", "x".repeat(10_001))
        }
    }

    @Test
    fun `validates package and class at the final generation boundary`() {
        assertThrows(IllegalArgumentException::class.java) {
            source(packageName = "com._.gen")
        }
        assertThrows(IllegalArgumentException::class.java) {
            source(className = "class")
        }
    }

    @Test
    fun `the generated header names the task that regenerates it`() {
        val toolchain = source(regeneratedBy = "buildConfig@kiteconfig")
        assertTrue(toolchain.contains("by `buildConfig@kiteconfig`."), toolchain)
        val gradle = source()
        assertTrue(gradle.contains("by `kiteInternalBuildConfig`."), gradle)
        assertThrows(IllegalArgumentException::class.java) { source(regeneratedBy = "a */ b") }
        assertThrows(IllegalArgumentException::class.java) { source(regeneratedBy = "a\nb") }
    }

    private fun source(
        packageName: String = "com.acme.gen",
        className: String = "BuildConfig",
        includeIdentity: Boolean = true,
        customFields: List<String> = emptyList(),
        regeneratedBy: String = "kiteInternalBuildConfig",
    ): String = generateBuildConfigSource(
        packageName = packageName,
        className = className,
        includeIdentity = includeIdentity,
        appName = "Demo",
        versionName = "1.2.3",
        versionCode = 1,
        androidApplicationId = "com.acme",
        iosBundleId = "com.acme",
        locales = listOf("en"),
        customFields = customFields,
        regeneratedBy = regeneratedBy,
    )
}

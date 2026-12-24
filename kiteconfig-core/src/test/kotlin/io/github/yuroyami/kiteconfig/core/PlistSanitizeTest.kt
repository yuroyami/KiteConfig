package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class PlistSanitizeTest {

    private fun plist(body: String) = """
        |<?xml version="1.0" encoding="UTF-8"?>
        |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        |<plist version="1.0">
        |<dict>
        |$body
        |</dict>
        |</plist>
    """.trimMargin()

    private val nameEntry = PlistStringEntry("CFBundleName", "\$(PRODUCT_NAME)")
    private val encEntry = PlistBoolEntry("ITSAppUsesNonExemptEncryption", false)

    @Test
    fun `inserts a missing string key`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleExecutable</key>\n\t<string>App</string>"),
            listOf(nameEntry), emptyList(),
        )
        assertNotNull(r.text)
        assertTrue("CFBundleName" in r.inserted)
        assertTrue(r.text!!.contains("<key>CFBundleName</key>"))
        assertTrue(r.text!!.contains("\$(PRODUCT_NAME)"))
    }

    @Test
    fun `a value of another type is replaced and not duplicated`() {
        val body = "\t<key>CFBundleName</key>\n\t<dict>\n\t\t<key>inner</key><string>y</string>\n\t</dict>"
        val r = sanitizeInfoPlist(plist(body), listOf(nameEntry), emptyList())
        assertEquals(listOf("CFBundleName"), r.overwritten)
        assertEquals(plist("\t<key>CFBundleName</key>\n\t<string>\$(PRODUCT_NAME)</string>"), r.text)
    }

    @Test
    fun `diagnostics bound and escape source-controlled keys`() {
        val hostileKey = "line\n\t" + "x".repeat(10_000)
        val r = sanitizeInfoPlist(plist("\t<key>$hostileKey</key>"), listOf(nameEntry), emptyList())

        assertNull(r.text)
        val message = r.errors.single { it.contains("no following value") }
        assertTrue(message.length < 500, message.length.toString())
        assertFalse(message.contains('\n'), message)
        assertTrue(message.contains("\\n\\t"), message)
    }

    /** Equal spellings of one plist. Each came back changed from an XML writer. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("spellings")
    fun `an edit keeps every other byte`(name: String, original: String) {
        val r = sanitizeInfoPlist(original, listOf(nameEntry), listOf(encEntry))

        assertTrue(r.errors.isEmpty(), r.errors.toString())
        val text = checkNotNull(r.text)
        assertEquals(listOf("CFBundleName", "ITSAppUsesNonExemptEncryption"), r.inserted + r.overwritten)
        val nl = if ("\r\n" in original) "\r\n" else "\n"
        val separator = if ('\n' in original) nl + "\t" else ""
        val added = "$separator<key>CFBundleName</key>$separator<string>\$(PRODUCT_NAME)</string>" +
            "$separator<key>ITSAppUsesNonExemptEncryption</key>$separator<false/>"
        assertTrue(text.contains(added), text)
        assertEquals(original, text.replace(added, ""))
        assertNull(sanitizeInfoPlist(text, listOf(nameEntry), listOf(encEntry)).text, "a second run changed the plist")
    }

    @Test
    fun `overwrites a boolean flag when it differs`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>ITSAppUsesNonExemptEncryption</key>\n\t<true/>"),
            emptyList(), listOf(encEntry),
        )
        assertNotNull(r.text)
        assertTrue("ITSAppUsesNonExemptEncryption" in r.overwritten)
        assertTrue(r.text!!.contains("<false/>"))
        assertFalse(r.text!!.contains("<true/>"))
    }

    @Test
    fun `inserts a missing boolean flag`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleExecutable</key>\n\t<string>App</string>"),
            emptyList(), listOf(PlistBoolEntry("CADisableMinimumFrameDurationOnPhone", true)),
        )
        assertNotNull(r.text)
        assertTrue(r.text!!.contains("CADisableMinimumFrameDurationOnPhone"))
        assertTrue(r.text!!.contains("<true/>"))
    }

    @Test
    fun `no change leaves text null`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleName</key>\n\t<string>\$(PRODUCT_NAME)</string>"),
            listOf(nameEntry), emptyList(),
        )
        assertNull(r.text)
    }

    // --- F8: a trailing <key> with no value element is not duplicated. --------
    @Test
    fun `a dangling trailing key is warned about, not duplicated`() {
        val r = sanitizeInfoPlist(plist("\t<key>CFBundleName</key>"), listOf(nameEntry), emptyList())
        assertNull(r.text)
        assertTrue("CFBundleName" !in r.inserted)
        assertTrue(r.errors.any { it.contains("no following value", ignoreCase = true) }, r.errors.toString())
    }

    // --- T14: back-to-back inserts don't stack a blank line between entries. ---
    @Test
    fun `back-to-back inserts do not leave a blank line between entries`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleExecutable</key>\n\t<string>App</string>"),
            listOf(
                PlistStringEntry("CFBundleName", "\$(PRODUCT_NAME)"),
                PlistStringEntry("CFBundleDisplayName", "\$(PRODUCT_NAME)"),
            ),
            emptyList(),
        )
        assertNotNull(r.text)
        assertFalse(r.text!!.contains("\n\n"), r.text!!)
    }

    // --- F6: a key insert does not mangle the XML prolog. ---------------------
    @Test
    fun `insert keeps a faithful prolog (no standalone, DOCTYPE on its own line)`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleExecutable</key>\n\t<string>App</string>"),
            listOf(nameEntry), emptyList(),
        )
        assertNotNull(r.text)
        assertFalse(r.text!!.contains("standalone"), r.text!!.take(120))
        assertTrue(r.text!!.contains("?>\n<!DOCTYPE"), r.text!!.take(120))
    }

    @Test
    fun `duplicate root key aborts the complete plan`() {
        val body = "\t<key>CFBundleName</key>\n\t<string>A</string>\n" +
            "\t<key>CFBundleName</key>\n\t<string>B</string>"
        val r = sanitizeInfoPlist(plist(body), listOf(nameEntry), emptyList())
        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("duplicate") }, r.errors.toString())
    }

    @Test
    fun `whitespace around key text does not alias the required plist key`() {
        val original = plist("\t<key> CFBundleName </key>\n\t<string>Unrelated</string>")

        val r = sanitizeInfoPlist(original, listOf(nameEntry), emptyList())

        assertNotNull(r.text)
        assertTrue("CFBundleName" in r.inserted)
        assertTrue(r.text!!.contains("<key> CFBundleName </key>"))
        assertTrue(r.text!!.contains("<key>CFBundleName</key>"))
        assertTrue(r.text!!.contains("\$(PRODUCT_NAME)"))
    }

    @Test
    fun `nested element inside a managed key aborts the plan`() {
        val original = plist("\t<key><string>CFBundleName</string></key>\n\t<string>Hardcoded</string>")

        val r = sanitizeInfoPlist(original, listOf(nameEntry), emptyList())

        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("key") && it.contains("text only") }, r.errors.toString())
    }

    @Test
    fun `nested element inside a managed string aborts the plan`() {
        val original = plist("\t<key>CFBundleName</key>\n\t<string><foo>\$(PRODUCT_NAME)</foo></string>")

        val r = sanitizeInfoPlist(original, listOf(nameEntry), emptyList())

        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("nested elements") }, r.errors.toString())
    }

    @Test
    fun `non-empty managed boolean aborts the plan`() {
        val original = plist("\t<key>ITSAppUsesNonExemptEncryption</key>\n\t<true>garbage</true>")

        val r = sanitizeInfoPlist(original, emptyList(), listOf(encEntry))

        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("non-empty") }, r.errors.toString())
    }

    @Test
    fun `internal entity declaration is rejected before parsing`() {
        val unsafe = """<?xml version="1.0"?><!DOCTYPE plist [<!ENTITY x "boom">]><plist><dict/></plist>"""
        val r = sanitizeInfoPlist(unsafe, listOf(nameEntry), emptyList())
        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("entity", ignoreCase = true) }, r.errors.toString())
    }

    @Test
    fun `the reader comes from the JDK whatever else is on the classpath`() {
        // Another plugin can bring its own XML parser. A name that does not exist fails for certain.
        val key = "javax.xml.parsers.DocumentBuilderFactory"
        val before = System.setProperty(key, "example.OtherXmlParser")
        try {
            val r = sanitizeInfoPlist(plist("\t<key>A</key>\n\t<string>b</string>"), listOf(nameEntry), emptyList())
            assertTrue(r.errors.isEmpty(), r.errors.toString())
            assertEquals(listOf("CFBundleName"), r.inserted)
        } finally {
            if (before == null) System.clearProperty(key) else System.setProperty(key, before)
        }
    }

    @Test
    fun `plist size budget measures UTF-8 bytes rather than characters`() {
        val oversizedUtf8 = plist("\t<!--${"é".repeat(2_100_000)}-->")

        val r = sanitizeInfoPlist(oversizedUtf8, listOf(nameEntry), emptyList())

        assertNull(r.text)
        assertTrue(r.errors.any { it.contains("4 MiB UTF-8") }, r.errors.toString())
    }

    @Test
    fun `a hardcoded string value is replaced`() {
        val r = sanitizeInfoPlist(
            plist("\t<key>CFBundleName</key>\n\t<string>Hardcoded</string>"),
            listOf(nameEntry), emptyList(),
        )
        assertNotNull(r.text)
        assertTrue("CFBundleName" in r.overwritten)
        assertTrue(r.text!!.contains("\$(PRODUCT_NAME)"))
    }

    /**
     * `CFBundleLocalizations` is an array, which the sanitizer had no shape for.
     * It is the only key that makes iOS offer a language a Compose app ships,
     * because those resources are not `.lproj` directories.
     */
    @Test
    fun `a locale array is inserted, matched, and replaced`() {
        val tags = listOf("en", "fr", "pt-BR")

        val inserted = sanitizeInfoPlist(
            plist("\t<key>CFBundleExecutable</key>\n\t<string>App</string>"),
            emptyList(),
            emptyList(),
            listOf(PlistArrayEntry("CFBundleLocalizations", tags)),
        )
        assertEquals(listOf("CFBundleLocalizations"), inserted.inserted)
        assertTrue(inserted.text!!.contains("<string>pt-BR</string>"), inserted.text)

        // The same values again are not a change, so nothing is rewritten.
        val idle = sanitizeInfoPlist(
            inserted.text!!,
            emptyList(),
            emptyList(),
            listOf(PlistArrayEntry("CFBundleLocalizations", tags)),
        )
        assertEquals(null, idle.text)

        val replaced = sanitizeInfoPlist(
            inserted.text!!,
            emptyList(),
            emptyList(),
            listOf(PlistArrayEntry("CFBundleLocalizations", listOf("de"))),
        )
        assertTrue(replaced.text!!.contains("<string>de</string>"), replaced.text)
        assertTrue(!replaced.text!!.contains("pt-BR"), replaced.text)
    }

    private companion object {
        private val BASE = """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            |<plist version="1.0">
            |<dict>
            |\t<key>NSCameraUsageDescription</key>
            |\t<string>Photos</string>
            |</dict>
            |</plist>
            |
        """.trimMargin().replace("\\t", "\t")

        private fun value(xml: String) = BASE.replace("<string>Photos</string>", xml)

        @JvmStatic
        fun spellings(): List<Arguments> = listOf(
            "normal" to BASE,
            "empty string element" to value("<string></string>"),
            "empty dict element" to value("<dict></dict>"),
            "space in an empty tag" to value("<true />"),
            "CRLF" to BASE.replace("\n", "\r\n"),
            "emoji" to value("<string>Fotos \uD83D\uDCF7</string>"),
            "quote entities" to value("<string>&apos;a&apos; &quot;b&quot; &#38; &#x41;</string>"),
            "raw greater-than sign" to value("<string>a > b</string>"),
            "CDATA" to value("<string><![CDATA[<key>CFBundleName</key>]]></string>"),
            "comment that looks like a key" to value("<string>a</string>\n\t<!-- <key>CFBundleName</key> </dict> -->"),
            "comment before the root" to BASE.replace("<plist version", "<!-- made by hand -->\n<plist version"),
            "greater-than sign in an attribute" to BASE.replace("version=\"1.0\">\n<dict", "version=\"1.0\" note='>'>\n<dict"),
            "extra newline at the end" to BASE + "\n",
            "no newline at the end" to BASE.trimEnd(),
            "one line" to BASE.replace(Regex("[\n\t]"), ""),
        ).map { (name, text) -> Arguments.of(name, text) }
    }
}

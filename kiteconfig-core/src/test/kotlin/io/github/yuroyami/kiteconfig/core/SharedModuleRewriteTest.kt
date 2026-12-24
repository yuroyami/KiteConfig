package io.github.yuroyami.kiteconfig.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class SharedModuleRewriteTest {

    private fun rewritePodfileContent(text: String, oldName: String, newName: String) =
        planPodfileRewrite(text, oldName, newName).text

    private fun matchingPodDeclarationCount(text: String, name: String) =
        planPodfileRewrite(text, name, name).matchingCount

    private fun rewriteSwiftImport(text: String, oldName: String, newName: String) =
        planSwiftRewrite(text, oldName, newName).text

    @Test
    fun `rewrites an exact whole-module import`() {
        assertEquals("import composeApp\n", rewriteSwiftImport("import shared\n", "shared", "composeApp"))
    }

    @Test
    fun `leaves submodule, same-prefix, and testable imports alone`() {
        val src = "import shared\nimport sharedKit\nimport shared.Foo\n@testable import shared\n"
        val out = rewriteSwiftImport(src, "shared", "composeApp")
        assertTrue(out.contains("import composeApp\n"), out)
        assertTrue(out.contains("import sharedKit\n"), out)
        assertTrue(out.contains("import shared.Foo\n"), out)
        assertTrue(out.contains("@testable import shared\n"), out)
    }

    @Test
    fun `rewrites the podfile pod line`() {
        assertEquals(
            "pod 'composeApp', :path => '../composeApp'",
            rewritePodfileContent("pod 'shared', :path => '../shared'", "shared", "composeApp"),
        )
    }

    // --- F9: rewrite preserves the directory prefix of a nested path. ---------
    @Test
    fun `rewrite preserves a nested directory prefix`() {
        assertEquals(
            "pod 'core', :path => '../modules/core'",
            rewritePodfileContent("pod 'shared', :path => '../modules/shared'", "shared", "core"),
        )
    }

    // --- F10: rewrite preserves the original `path:` syntax. ------------------
    @Test
    fun `rewrite preserves the path-colon syntax`() {
        assertEquals(
            "pod 'core', path: '../core'",
            rewritePodfileContent("pod 'shared', path: '../shared'", "shared", "core"),
        )
    }

    @Test
    fun `pod rewrite preserves comments quotes spacing and ignores commented declarations`() {
        val source = "# pod 'shared', :path => '../shared'\n  pod \"shared\" , path: \"../modules/shared\" # keep\n"
        val expected = "# pod 'shared', :path => '../shared'\n  pod \"core\" , path: \"../modules/core\" # keep\n"
        assertEquals(expected, rewritePodfileContent(source, "shared", "core"))
    }

    @Test
    fun `Podfile rewrite ignores declarations in heredocs and embedded documentation`() {
        val source = """
            config = <<~RUBY
            pod 'shared', :path => '../shared'
            RUBY
            =begin
            pod 'shared', :path => '../shared'
            =end
            pod 'shared', :path => '../shared'
        """.trimIndent()

        val out = rewritePodfileContent(source, "shared", "core")

        assertEquals(2, Regex("pod 'shared'").findAll(out).count(), out)
        assertEquals(1, Regex("pod 'core'").findAll(out).count(), out)
        assertEquals(1, matchingPodDeclarationCount(source, "shared"))
    }

    @Test
    fun `Podfile rewrite ignores declarations in multiline quoted and percent literals`() {
        val source = "value = \"open\npod 'shared', :path => '../shared'\nclose\"\n" +
            "value = %q{open\npod 'shared', :path => '../shared'\nclose}\n" +
            "pod 'shared', :path => '../shared'"

        val out = rewritePodfileContent(source, "shared", "core")

        assertEquals(2, Regex("pod 'shared'").findAll(out).count(), out)
        assertEquals(1, Regex("pod 'core'").findAll(out).count(), out)
    }

    @Test
    fun `Podfile rewrite handles a multiline regex after a Ruby keyword`() {
        val source = "return /\npod 'shared'\n/x\n" +
            "pod 'shared', :path => '../shared'"

        val out = rewritePodfileContent(source, "shared", "core")

        assertEquals(1, Regex("pod 'shared'").findAll(out).count(), out)
        assertEquals(1, Regex("pod 'core'").findAll(out).count(), out)
    }

    @Test
    fun `Podfile scan remains linear on slash-heavy executable lines`() {
        val divisions = buildString {
            append("value = 1")
            repeat(20_000) { append(" / 2") }
        }
        val source = "$divisions\npod 'shared', :path => '../shared'"

        val out = rewritePodfileContent(source, "shared", "core")

        assertTrue(out.endsWith("pod 'core', :path => '../core'"), out.takeLast(100))
    }

    @Test
    fun `unterminated Podfile heredoc aborts the rewrite`() {
        assertThrows(IllegalArgumentException::class.java) {
            rewritePodfileContent("value = <<~RUBY\npod 'shared', :path => '../shared'", "shared", "core")
        }
    }

    @Test
    fun `Swift rewrite ignores imports inside comments and strings`() {
        val source = "/*\nimport shared\n*/\n" +
            "let text = \"\"\"\nimport shared\n\"\"\"\n" +
            "// import shared\nimport shared"
        val out = rewriteSwiftImport(source, "shared", "core")
        assertEquals(3, Regex("import shared").findAll(out).count(), out)
        assertEquals(1, Regex("import core").findAll(out).count(), out)
    }

    @Test
    fun `invalid Swift module identifier is rejected`() {
        val failure = runCatching { rewriteSwiftImport("import shared\n", "shared", "new-module") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("import shared\n", "shared", "x".repeat(256))
        }
    }

    @Test
    fun `matching declaration count exposes an ambiguous repeated pod`() {
        val podfile = "pod 'shared', :path => '../shared'\npod 'shared', path: '../modules/shared'"
        assertEquals(2, matchingPodDeclarationCount(podfile, "shared"))
    }

    @Test
    fun `escaped triple quote does not end a normal multiline Swift string`() {
        val triple = "\"\"\""
        val source = "let text = $triple\nescaped \\$triple\nimport shared\n$triple\nimport shared"

        val out = rewriteSwiftImport(source, "shared", "core")

        assertEquals(1, Regex("import shared").findAll(out).count(), out)
        assertEquals(1, Regex("import core").findAll(out).count(), out)
    }

    @Test
    fun `escaped quote does not end an extended multiline Swift string`() {
        val triple = "\"\"\""
        val source = "let text = #$triple\nescaped \\#$triple#\nimport shared\n$triple#\nimport shared"

        val out = rewriteSwiftImport(source, "shared", "core")

        assertEquals(1, Regex("import shared").findAll(out).count(), out)
        assertEquals(1, Regex("import core").findAll(out).count(), out)
    }

    @Test
    fun `Swift rewrite ignores import-looking content in an extended multiline regex`() {
        val source = "let expression = #/\nimport shared\n/#\nimport shared"

        val out = rewriteSwiftImport(source, "shared", "core")

        assertEquals("let expression = #/\nimport shared\n/#\nimport core", out)
    }

    @Test
    fun `unterminated Swift extended regex aborts the rewrite`() {
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("let expression = #/\nimport shared", "shared", "core")
        }
    }

    @Test
    fun `unterminated Swift block comment aborts the rewrite`() {
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("/* nested /* comment */\nimport shared", "shared", "core")
        }
    }

    @Test
    fun `unterminated Swift string aborts the rewrite`() {
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("let value = \"unterminated\nimport shared", "shared", "core")
        }
    }

    @Test
    fun `Swift raw-string delimiter complexity is bounded`() {
        val hashes = "#".repeat(257)
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("let value = ${hashes}\"text\"$hashes\nimport shared", "shared", "core")
        }
    }

    @Test
    fun `Swift extended-regex delimiter complexity is bounded`() {
        val hashes = "#".repeat(257)
        assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("let value = ${hashes}/text/${hashes}\nimport shared", "shared", "core")
        }
    }

    @Test
    fun `every Swift form that still names the old module is reported`() {
        val source = """
            import ComposeApp
            @preconcurrency import ComposeApp
            #if canImport(ComposeApp)
            let a = ComposeApp.Foo()
            import class ComposeApp.Bar
            // ComposeApp.Foo() in a comment
            let text = "ComposeApp.Foo and \(ComposeApp.Name)"
            let other = Demo.ComposeApp.Foo()
        """.trimIndent()

        val result = planSwiftRewrite(source, "ComposeApp", "Shared")

        assertTrue(result.text.startsWith("import Shared\n@preconcurrency import ComposeApp\n"), result.text)
        assertEquals(listOf(2, 3, 4, 5, 7), result.leftovers.map { it.line })
        assertEquals("@preconcurrency import ComposeApp", result.leftovers.first().text)
    }

    @Test
    fun `a variable with the name of the module is no leftover`() {
        val source = "import shared\nlet shared = URLSession.shared\nshared.resume()\n"
        assertEquals(emptyList<ModuleReference>(), planSwiftRewrite(source, "shared", "Core").leftovers)
    }

    @Test
    fun `every pod that still names the old module is reported`() {
        val source = """
            target 'ComposeApp' do
              pod 'ComposeApp', :path => '../ComposeApp', :configurations => ['Debug']
              pod('ComposeApp', :path => '../ComposeApp')
              pod 'composeApp', :path => '../composeApp'
              pod 'ComposeApp',
                :path => '../ComposeApp'
              pod 'Other', :path => '../ComposeApp/'
              # pod 'ComposeApp', :path => '../ComposeApp'
              pod 'Firebase'
            end
        """.trimIndent()

        val result = planPodfileRewrite(source, "ComposeApp", "Shared")

        assertEquals(source, result.text)
        assertEquals(listOf(2, 3, 4, 5, 7), result.leftovers.map { it.line })
    }

    @Test
    fun `a rename that only changes the letter case leaves no pod behind`() {
        val result = planPodfileRewrite("pod 'composeApp', :path => '../composeApp'", "composeApp", "ComposeApp")
        assertEquals("pod 'ComposeApp', :path => '../ComposeApp'", result.text)
        assertTrue(result.leftovers.isEmpty(), result.leftovers.toString())
    }

    /** Valid Swift with a quote or a comment sign where a simple scanner loses its place. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            """let quoted = /"/""",
            """let path = "x \(p + "/*.png") y"""",
            """let text = "a \(x == "\"" ? 1 : 2) c"""",
            """let text = "a \(x /* " */) c"""",
            """let url = /https?:\/\/[^"]*/""",
            """let found = text.contains(/"/)""",
            """let nested = "a \(f(("b"), "c \(d)")) e"""",
            """let half = (a + b) / 2 + c / 2; let q = "/"""",
            """let half = count / 2 // "half" """,
            """let raw = #"a \(b) \#("c") d"#""",
        ],
    )
    fun `valid Swift around the import is accepted`(line: String) {
        assertEquals("$line\nimport core\n$line\n", rewriteSwiftImport("$line\nimport shared\n$line\n", "shared", "core"))
    }

    @Test
    fun `a file that does not name the module is not scanned`() {
        val broken = "let value = \"never closed\n"
        assertEquals(broken, rewriteSwiftImport(broken, "shared", "core"))
        assertEquals("value = <<~RUBY\n", rewritePodfileContent("value = <<~RUBY\n", "shared", "core"))
    }

    @Test
    fun `a scan that gives up names the line`() {
        val swift = assertThrows(IllegalArgumentException::class.java) {
            rewriteSwiftImport("import shared\n\nlet value = \"never closed\n", "shared", "core")
        }
        assertTrue(swift.message.orEmpty().startsWith("line 3: "), swift.message)
        val ruby = assertThrows(IllegalArgumentException::class.java) {
            rewritePodfileContent("pod 'shared'\nvalue = <<~RUBY\ntext\n", "shared", "core")
        }
        assertTrue(ruby.message.orEmpty().startsWith("line 2: "), ruby.message)
    }
}

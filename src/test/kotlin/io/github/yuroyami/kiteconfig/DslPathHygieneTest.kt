package io.github.yuroyami.kiteconfig

import org.gradle.api.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

/**
 * Every `a { b { c } }` path in a message, a doc comment or a reference document must exist in
 * the public DSL, because a person types what it says.
 */
class DslPathHygieneTest {

    /** The members of one block: the plain names, and the blocks with the type inside. */
    private class Block(
        val names: Set<String>,
        val blocks: Map<String, Set<Class<*>>>,
        /** Members that take a lambda of their own shape, like `scheme { v -> ... }`. */
        val lambdas: Set<String>,
    )

    private val known = mutableMapOf<Class<*>, Block>()

    private fun blockOf(type: Class<*>): Block = known.getOrPut(type) {
        val methods = type.methods.filter { it.declaringClass != Any::class.java }
        Block(
            names = methods.flatMapTo(mutableSetOf()) { method ->
                val getter = method.name.removePrefix("get").replaceFirstChar(Char::lowercase)
                listOf(method.name, getter)
            },
            blocks = methods.mapNotNull { method ->
                (method.genericParameterTypes.lastOrNull() as? ParameterizedType)
                    ?.takeIf { it.rawType == Action::class.java }
                    ?.let { method.name to rawClass(it.actualTypeArguments.single()) }
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() },
            lambdas = methods.filter { method ->
                method.parameterTypes.lastOrNull()?.let { it.isInterface && it != Action::class.java } == true
            }.mapTo(mutableSetOf()) { it.name },
        )
    }

    private fun rawClass(type: Type): Class<*> = when (type) {
        is Class<*> -> type
        is ParameterizedType -> rawClass(type.rawType)
        is WildcardType -> rawClass(type.lowerBounds.firstOrNull() ?: type.upperBounds.first())
        else -> error("unexpected type $type")
    }

    /** Every block type that can be reached from `kiteConfig { }`. */
    private val scopes: Set<Class<*>> = buildSet {
        fun visit(type: Class<*>) {
            if (add(type)) blockOf(type).blocks.values.flatten().forEach(::visit)
        }
        visit(KiteConfigExtension::class.java)
    }

    /** Paths a sentence names to say that they do not compile. */
    private val deliberate = setOf("ios { jvm { } }", "android { skip(ios) }")

    private val opening = Regex("""([A-Za-z]\w*)(?:\([^()]*\))? \{ """)
    private val nestedOpening = Regex("""^([A-Za-z]\w*)(?:\([^()]*\))? \{ """)
    private val member = Regex("""^([A-Za-z]\w*)""")

    /** The paths in [text] that do not exist. A block that is not part of the DSL is left alone. */
    private fun unknownPaths(text: String): List<String> = opening.findAll(text).mapNotNull { head ->
        val name = head.groupValues[1]
        val candidates = if (name == "kiteConfig") {
            setOf(KiteConfigExtension::class.java)
        } else {
            scopes.flatMapTo(mutableSetOf()) { blockOf(it).blocks[name].orEmpty() }
        }
        if (candidates.isEmpty()) return@mapNotNull null
        val rest = text.substring(head.range.last + 1)
        val path = text.substring(head.range.first)
        if (path in deliberate || candidates.any { resolves(it, rest) }) null else path
    }.toList()

    private fun resolves(type: Class<*>, rest: String): Boolean {
        nestedOpening.find(rest)?.let { nested ->
            val inside = rest.substring(nested.range.last + 1)
            if (nested.groupValues[1] in blockOf(type).lambdas) return true
            return blockOf(type).blocks[nested.groupValues[1]].orEmpty().any { resolves(it, inside) }
        }
        val name = member.find(rest)?.groupValues?.get(1) ?: return true
        return name in blockOf(type).names
    }

    @Test
    fun `the check itself knows a wrong path from a right one`() {
        assertEquals(emptyList<String>(), unknownPaths("Set android { splash { theme = \"T\" } } or logo { background }."))
        assertEquals(emptyList<String>(), unknownPaths("plugins { id } and kiteConfig { web { ioWorker { targets(\"js\") } } }"))
        assertTrue(unknownPaths("set splash { android { theme } }").isNotEmpty())
        assertTrue(unknownPaths("kiteConfig { android { ndkVersion } }").isNotEmpty())
        assertTrue(unknownPaths("web { projectPaths }").isNotEmpty())
        assertTrue(unknownPaths("version(\"x\") { android { pin } }").isNotEmpty())
    }

    @Test
    fun `every DSL path in a message or a doc comment exists`() {
        val roots = listOf(File("src/main/kotlin"), File("kiteconfig-core/src/main/kotlin"))
        roots.forEach { assertTrue(it.isDirectory, "expected the project root, got ${File(".").absolutePath}") }
        val literal = Regex(""""((?:[^"\\]|\\.)*)"""")
        val codeSpan = Regex("`([^`]+)`")

        val offences = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }.flatMap { file ->
            file.readLines().withIndex().flatMap { (index, line) ->
                val comment = line.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }
                (if (comment) codeSpan else literal).findAll(line)
                    .flatMap { unknownPaths(it.groupValues[1].replace("\\\"", "\"")) }
                    .map { "${file.name}:${index + 1} says \"$it\"" }
            }
        }

        assertEquals(emptyList<String>(), offences, offences.joinToString("\n"))
    }

    @Test
    fun `every DSL path in the reference documents exists`() {
        val codeSpan = Regex("`([^`]+)`")
        val offences = listOf("README.md", "FEATURES.md", "docs/index.md").flatMap { path ->
            // The upgrade table of README.md names the old spellings on purpose.
            val lines = File(path).readLines()
            val upgrade = lines.indexOfFirst { it.startsWith("## ") && it.contains("Upgrad", ignoreCase = true) }
            lines.withIndex().filter { upgrade < 0 || it.index < upgrade }.flatMap { (index, line) ->
                codeSpan.findAll(line).flatMap { unknownPaths(it.groupValues[1]) }.map { "$path:${index + 1} says \"$it\"" }
            }
        }

        assertEquals(emptyList<String>(), offences, offences.joinToString("\n"))
    }
}

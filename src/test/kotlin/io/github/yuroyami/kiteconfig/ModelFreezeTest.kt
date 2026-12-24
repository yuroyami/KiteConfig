package io.github.yuroyami.kiteconfig

import org.gradle.api.provider.HasConfigurableValue
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/** A value that stays writable after the build read it gives a result that depends on module order. */
class ModelFreezeTest {

    /** Every value a build script can reach from [root], by its path in the model. */
    private fun reachable(root: Any): Map<String, HasConfigurableValue> {
        val found = linkedMapOf<String, HasConfigurableValue>()
        val seen = IdentityHashMap<Any, Unit>()
        fun visit(scope: Any, path: String) {
            if (seen.put(scope, Unit) != null) return
            val getters = scope.javaClass.methods
                .filter { it.parameterCount == 0 && it.name.startsWith("get") && Modifier.isPublic(it.modifiers) }
                .filter { it.declaringClass != Any::class.java }
                .distinctBy { it.name }
            getters.forEach { getter ->
                val name = "$path.${getter.name.removePrefix("get").replaceFirstChar(Char::lowercase)}"
                val type = getter.returnType
                when {
                    // An internal value has the module name in its getter. A script cannot reach it.
                    HasConfigurableValue::class.java.isAssignableFrom(type) && '$' in getter.name -> Unit
                    HasConfigurableValue::class.java.isAssignableFrom(type) ->
                        found[name] = getter.invoke(scope) as HasConfigurableValue
                    type.name.startsWith("io.github.yuroyami.kiteconfig") && !type.isEnum ->
                        getter.invoke(scope)?.let { visit(it, name) }
                }
            }
        }
        visit(root, "kiteConfig")
        return found
    }

    @Test
    fun `every value of the model is frozen`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(KiteConfigPlugin::class.java)
        val ext = project.extensions.getByType(KiteConfigExtension::class.java)

        val frozen = IdentityHashMap<Any, Unit>()
        KiteConfigPlugin().modelValues(ext).forEach { frozen[it] = Unit }
        val values = reachable(ext)
        assertTrue(values.size > 60, "only ${values.size} values found: ${values.keys}")
        assertEquals(emptyList<String>(), values.filterValues { it !in frozen }.keys.toList())
    }
}

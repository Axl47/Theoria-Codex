package com.theoriacodex.extensionhost

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionSymbolsTest {
    private val loader = checkNotNull(javaClass.classLoader)

    @Test
    fun `every class and member extensions call resolves on the test classpath`() {
        val symbols = File("extension-symbols.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }

        val unresolved = symbols.filterNot { line -> runCatching { resolves(line) }.getOrDefault(false) }

        assertEquals(emptyList<String>(), unresolved)
    }

    private fun resolves(line: String): Boolean {
        val owner = type(line.substringBefore(": "))
        val member = line.substringAfter(": ", missingDelimiterValue = "")
        if (member.isEmpty()) return true
        if ('(' !in member) {
            val (fieldType, name) = member.split(' ')
            val expected = type(fieldType)
            return hierarchy(owner).any { declaring -> declaring.declaredFields.any { it.name == name && it.type == expected } }
        }
        val head = member.substringBefore('(')
        val parameters = member.substringAfter('(').removeSuffix(")").split(',').filter(String::isNotEmpty).map(::type)
        if (' ' !in head) {
            return head == owner.name.substringAfterLast('.') && owner.declaredConstructors.any { it.parameterTypes.toList() == parameters }
        }
        val (returnType, name) = head.split(' ')
        val expected = type(returnType)
        return hierarchy(owner).any { declaring ->
            declaring.declaredMethods.any { it.name == name && it.returnType == expected && it.parameterTypes.toList() == parameters }
        }
    }

    private fun type(name: String): Class<*> = when {
        name.endsWith("[]") -> java.lang.reflect.Array.newInstance(type(name.removeSuffix("[]")), 0).javaClass
        else -> primitives[name] ?: Class.forName(name, false, loader)
    }

    private fun hierarchy(type: Class<*>): Sequence<Class<*>> =
        generateSequence(listOf(type)) { level -> level.flatMap { listOfNotNull(it.superclass) + it.interfaces }.ifEmpty { null } }.flatten()

    private val primitives: Map<String, Class<*>> = listOfNotNull(
        Void.TYPE,
        Boolean::class.javaPrimitiveType,
        Byte::class.javaPrimitiveType,
        Char::class.javaPrimitiveType,
        Short::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Long::class.javaPrimitiveType,
        Float::class.javaPrimitiveType,
        Double::class.javaPrimitiveType,
    ).associateBy { it.name }
}

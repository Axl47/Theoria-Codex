package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test

class ResolvedForDetektRuleTest {
    private val environment = createEnvironment()

    private fun findings(code: String) =
        ResolvedForDetektRule(Config.empty).lintWithContext(environment, code, allowCompilationErrors = true)

    @Test
    fun `an unresolved call is reported at its line (ADR 0316)`() {
        val reported = findings("class Record {\n    companion object\n}\n\nval written = Record.serializer()\n")

        assertEquals(listOf(5), reported.map { it.entity.location.source.line })
    }

    @Test
    fun `code that resolves is not reported, warnings included (ADR 0316)`() {
        val warnedOnly = "@Deprecated(\"old\")\nfun twice(value: Int): Int = value * 2\n\n" +
            "val text = \"a\"\nval four = listOf(text.length!!).map(::twice)\n"

        assertEquals(0, findings(warnedOnly).size)
    }
}

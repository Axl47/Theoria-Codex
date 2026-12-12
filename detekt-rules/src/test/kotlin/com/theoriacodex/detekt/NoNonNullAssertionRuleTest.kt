package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class NoNonNullAssertionRuleTest {
    private fun reported(code: String): Int = NoNonNullAssertionRule(Config.empty).lint(code).size

    @Test
    fun `each non-null assertion is reported and other postfix operators are not`() {
        assertEquals(
            listOf(1, 2, 0),
            listOf(
                reported("fun name(post: Post?) = post!!.name"),
                reported("fun size(a: List<Int>?, b: List<Int>?) = a!!.size + b!!.size"),
                reported("fun next(count: Int): Int { var n = count; n++; return checkNotNull(cache[n]) }"),
            ),
        )
    }
}

package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class CancellationRethrownFirstRuleTest {
    private fun reported(catch: String, cancellationImport: String = "kotlinx.coroutines.CancellationException"): Int =
        CancellationRethrownFirstRule(Config.empty).lint(
            """
            import $cancellationImport
            import kotlinx.coroutines.TimeoutCancellationException

            suspend fun run(block: suspend () -> Unit) {
                try { block() } $catch
            }
            """.trimIndent(),
        ).size

    @Test
    fun `work before rethrowing or instead of rethrowing cancellation is reported (ADR 0002)`() {
        val catches = listOf(
            "catch (error: CancellationException) { versions.remove(key); throw error }",
            "catch (error: CancellationException) { if (!isActive) throw error }",
            "catch (error: CancellationException) { Result.failure(error) }",
            "catch (_: CancellationException) { }",
        )

        assertEquals(catches.map { 1 }, catches.map { reported(it) })
    }

    @Test
    fun `a bare rethrow, a timeout catch and another package's CancellationException are not reported (ADR 0002)`() {
        assertEquals(
            listOf(0, 0, 0, 0),
            listOf(
                reported("catch (error: CancellationException) { throw error }"),
                reported("catch (error: CancellationException) { throw (error) }"),
                reported("catch (timeout: TimeoutCancellationException) { null }"),
                reported("catch (error: CancellationException) { null }", cancellationImport = "other.CancellationException"),
            ),
        )
    }
}

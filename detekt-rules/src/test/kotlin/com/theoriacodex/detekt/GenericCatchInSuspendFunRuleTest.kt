package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class GenericCatchInSuspendFunRuleTest {
    private fun reported(code: String): Int = GenericCatchInSuspendFunRule(Config.empty).lint(IMPORTS + code).size

    private companion object {
        val IMPORTS = """
            import java.io.IOException
            import kotlinx.coroutines.CancellationException
            import kotlinx.coroutines.currentCoroutineContext
            import kotlinx.coroutines.ensureActive

        """.trimIndent()
    }

    @Test
    fun `a catch-all that can swallow cancellation in a suspend function is reported (ADR 0002)`() {
        val functions = listOf(
            "suspend fun load(): Page? = try { fetch() } catch (error: Exception) { null }",
            "suspend fun load() { if (ready) { try { fetch() } catch (error: Throwable) { log(error) } } }",
            "suspend fun load() { try { fetch() } catch (error: IOException) { retry() } catch (error: RuntimeException) { cleanup(); throw error } }",
        )

        assertEquals(functions.map { 1 }, functions.map(::reported))
    }

    @Test
    fun `cancellation caught first, a throw or ensureActive opening, a lambda or a plain function are not reported (ADR 0002)`() {
        val functions = listOf(
            "suspend fun load() { try { fetch() } catch (error: CancellationException) { throw error } catch (error: Exception) { log(error) } }",
            "suspend fun load() { try { fetch() } catch (error: Exception) { throw Failure(error) } }",
            "suspend fun load() { try { fetch() } catch (error: Exception) { currentCoroutineContext().ensureActive(); log(error) } }",
            "suspend fun load(): Page? = try { fetch() } catch (error: Exception) {\n" +
                "    if (error is CancellationException) currentCoroutineContext().ensureActive()\n    null\n}",
            "suspend fun load() = withContext(io) { try { fetch() } catch (error: Exception) { log(error) } }",
            "fun load() { try { fetch() } catch (error: Exception) { log(error) } }",
            "suspend fun load() { try { fetch() } catch (error: IOException) { log(error) } }",
        )

        assertEquals(functions.map { 0 }, functions.map(::reported))
    }
}

package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class OffMainNoteRuleTest {
    private fun messages(code: String): List<String> = OffMainNoteRule(Config.empty).lint(code.trimIndent()).map { it.message }

    @Test
    fun `a note in a suspend function, in a deferred lambda or after other work is reported (ADR 0002)`() {
        val reported = mapOf(
            """
            override suspend fun search(
                query: Query,
            ): Page {
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT),
            """
            fun parse(html: String): Document {
                val trimmed = html.trim()
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT),
            """
            import com.theoriacodex.domain.diagnostics.OffMainWork.note

            fun parse(body: String) {
                note(OffMainLabel.SOURCE_PARSE)
            }
            suspend fun load(body: String) {
                note(OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT),
            """
            suspend fun load(body: String) = withContext(io) {
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT),
            """
            fun parse(body: String) {
                body.let {
                    OffMainWork.note(OffMainLabel.SOURCE_PARSE)
                }
            }
            """ to listOf(PLACEMENT),
            """
            val parsed = lazy {
                OffMainWork.note(label = OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT),
            """
            fun refresh() = scope.launch {
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
            }
            fun pages() = flow {
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
            }
            """ to listOf(PLACEMENT, PLACEMENT),
        )

        assertEquals(reported.values.toList(), reported.keys.map { messages(it) })
    }

    @Test
    fun `a note opening a non-suspend helper is not reported (ADR 0002)`() {
        val code = """
            internal fun parseJsonArray(
                body: String,
                onError: () -> Unit = {},
            ): JsonArray {
                OffMainWork
                    .note(
                        OffMainLabel.SOURCE_PARSE,
                    )
                return parse(body)
            }
            private fun SourceHttpResponse.jsonBody() = body.takeIf(String::isNotBlank)?.let {
                OffMainWork.note(com.theoriacodex.domain.diagnostics.OffMainLabel.SOURCE_PARSE)
            }
            private fun parseJson(body: String) = try {
                OffMainWork.note(OffMainLabel.SOURCE_PARSE)
                Json.parseToJsonElement(body)
            } catch (error: RuntimeException) {
                throw error
            }
            fun parseHtml(html: String): Document {
                com.theoriacodex.domain.diagnostics.OffMainWork.note(label = OffMainLabel.SOURCE_PARSE)
                return Jsoup.parse(html)
            }
            suspend fun explain() {
                log("call OffMainWork.note(first) in the helper {")
            }
            suspend fun load(body: String) {
                note(body)
            }
        """

        assertEquals(emptyList<String>(), messages(code))
    }

    private companion object {
        const val PLACEMENT = "Call OffMainWork.note first in the non-suspend function that does the work."
    }
}

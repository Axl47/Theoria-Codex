package com.theoriacodex.app.series

import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionRepos
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshExtensionHealthTest {
    private val reports = mutableListOf<String>()
    private val previousSink: DiagnosticSink? = Diagnostics.install { area, message, _ -> reports += "$area: $message" }

    @After
    fun restoreSink() {
        Diagnostics.install(previousSink ?: DiagnosticSink { _, _, _ -> })
    }

    private fun repos(refresh: () -> Map<String, String>) = object : ExtensionRepos by NoRepos {
        override suspend fun refreshIfStale(metered: Boolean) = refresh()
    }

    @Test
    fun `the job reports each repo its refresh could not read, and a refresh that throws does not fail it (ADR 0292)`() = runTest {
        refreshExtensionHealth(repos { mapOf("https://a.example" to "Couldn't reach it", "https://b.example" to "Answered 404") }, metered = false)
        refreshExtensionHealth(repos { throw IOException("No space left") }, metered = false)
        refreshExtensionHealth(repos { emptyMap() }, metered = false)

        assertEquals(
            listOf(
                "extensions: Reading extension updates from https://a.example failed: Couldn't reach it",
                "extensions: Reading extension updates from https://b.example failed: Answered 404",
                "extensions: Refreshing extension updates failed",
            ),
            reports,
        )
    }
}

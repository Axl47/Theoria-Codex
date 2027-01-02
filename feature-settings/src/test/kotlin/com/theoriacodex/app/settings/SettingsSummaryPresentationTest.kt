package com.theoriacodex.app.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SettingsSummaryPresentationTest {
    @Test
    fun `account summary counts configured providers without exposing credentials`() {
        val accounts = SettingsAccountUiState(
            pixivConnected = true,
            gelbooruStatusLabel = "Configured",
            gelbooruConfigured = true,
            rule34XxxStatusLabel = "Not configured",
            gelbooruUserIdInput = "42",
            gelbooruApiKeyInput = "secret",
        )

        val summary = checkNotNull(sourceAccountsSummary(accounts))

        assertEquals("2 accounts", summary)
        assertEquals("1 account", sourceAccountsSummary(accounts.copy(pixivConnected = false)))
        assertEquals(null, sourceAccountsSummary(SettingsAccountUiState()))
        assertFalse(summary.contains("secret"))
    }

    @Test
    fun `cache summary combines both visible cache categories`() {
        assertEquals("5 cached items", cacheSummary(2, 3))
    }
}

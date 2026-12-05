package com.theoriacodex.app.settings

import com.theoriacodex.sources.credentials.UserApiKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CredentialSettingsPolicyTest {
    @Test
    fun `configured credential presentation never exposes stored secret`() {
        val storedSecret = "stored-secret-must-not-reach-ui"
        val presentation = credentialAccountPresentation(
            credential = UserApiKey(userId = "42", apiKey = storedSecret),
            userId = UserApiKey::userId,
        )

        assertEquals("42", presentation.userIdInput)
        assertEquals("", presentation.apiKeyInput)
        assertEquals("Configured", presentation.statusLabel)
        assertFalse(presentation.toString().contains(storedSecret))
    }

    @Test
    fun `a replacement key supersedes the configured one, a blank one keeps it, and with neither it fails closed`() {
        val cases = listOf(
            Triple(" 42 ", "", "stored-key") to ResolvedReplaceOnlyCredential(userId = "42", apiKey = "stored-key"),
            Triple("42", " replacement ", "stored-key") to ResolvedReplaceOnlyCredential(userId = "42", apiKey = "replacement"),
            Triple("42", "", null) to null,
        )

        assertEquals(
            cases.map { it.second },
            cases.map { (input, _) ->
                resolveReplaceOnlyCredential(
                    userIdInput = input.first,
                    replacementApiKeyInput = input.second,
                    configuredApiKey = input.third,
                )
            },
        )
    }

    @Test
    fun `recovery never keeps secret input and keeps the user id only while recoverable`() {
        fun recovery(clearUserId: Boolean) = credentialRecoveryPresentation(
            currentUserIdInput = "42",
            statusLabel = "Unavailable",
            clearUserId = clearUserId,
        )

        assertEquals(listOf("42", ""), listOf(recovery(false), recovery(true)).map { it.userIdInput })
        assertEquals(listOf("", ""), listOf(recovery(false), recovery(true)).map { it.apiKeyInput })
        assertEquals("Unavailable", recovery(false).statusLabel)
    }
}

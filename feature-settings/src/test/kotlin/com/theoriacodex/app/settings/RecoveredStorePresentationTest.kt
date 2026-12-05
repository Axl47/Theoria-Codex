package com.theoriacodex.app.settings

import com.theoriacodex.data.storage.CorruptionRecovery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveredStorePresentationTest {
    @Test
    fun `summary keeps diagnostic identity out of the Settings card`() {
        val fullPath = "/private/app/query_store.json.corrupt-7-${"a".repeat(64)}"
        val recovery = CorruptionRecovery(
            reason = "query_store.json contains malformed JSON",
            backupPath = fullPath,
            logicalStore = "Saved searches",
            logicalFile = "query_store.json",
            sha256 = "a".repeat(64),
            byteCount = 7L,
        )

        val summary = recoveredStoreSummary(recovery)

        assertTrue(summary.contains(recovery.logicalStore))
        assertFalse(summary.contains(fullPath))
        assertFalse(summary.contains(recovery.reason))
        assertFalse(summary.contains(recovery.sha256))
    }
}

package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SmartRuleEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SmartRuleEditsTest {
    private val stored = SmartRule.Readable(SmartCodexRule(tags = listOf("fox")))

    @Test fun `an edit shows at once, stays shown after its write until the stored rule changes, then yields to storage`() = runTest {
        val edits = SmartRuleEdits()
        val write = CompletableDeferred<Boolean>()
        launch { edits.send(stored, SmartRuleEdit.AddTag("cat")) { write.await() } }
        runCurrent()
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)

        write.complete(true)
        runCurrent()
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)

        val updated = SmartRule.Readable(SmartCodexRule(tags = listOf("fox", "cat")))
        assertEquals(listOf("fox", "cat"), edits.shown(updated)?.tags)
        edits.send(updated, SmartRuleEdit.RemoveTag("fox")) { true }
        assertEquals(listOf("cat"), edits.shown(updated)?.tags)
    }

    @Test fun `an acknowledged edit is never reapplied when the stored rule later returns to its old value (ADR 0257)`() = runTest {
        val edits = SmartRuleEdits()
        edits.send(stored, SmartRuleEdit.AddTag("cat")) { true }
        assertEquals(listOf("fox", "cat"), edits.shown(SmartRule.Readable(SmartCodexRule(tags = listOf("fox", "cat"))))?.tags)
        assertEquals(listOf("fox"), edits.shown(SmartRule.Readable(SmartCodexRule(tags = listOf("fox"))))?.tags)
    }

    @Test fun `a failed write drops its edit and reports the failure`() = runTest {
        val edits = SmartRuleEdits()
        assertFalse(edits.send(stored, SmartRuleEdit.AddTag("cat")) { error("disk full") })
        assertEquals(listOf("fox"), edits.shown(stored)?.tags)
    }

    @Test fun `an unreadable rule shows nothing to edit`() {
        assertNull(SmartRuleEdits().shown(SmartRule.Unreadable("{")))
    }
}

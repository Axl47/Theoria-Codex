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
    private var stored: SmartRule? = rule("fox")
    private val edits = SmartRuleEdits { stored }

    @Test fun `an edit shows at once, stays shown after its write until the stored rule changes, then yields to storage`() = runTest {
        val write = CompletableDeferred<Boolean>()
        launch { edits.send(SmartRuleEdit.AddTag("cat")) { write.await() } }
        runCurrent()
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)

        write.complete(true)
        runCurrent()
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)

        stored = rule("fox", "cat")
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)
        edits.send(SmartRuleEdit.RemoveTag("fox")) { true }
        assertEquals(listOf("cat"), edits.shown(stored)?.tags)
    }

    @Test fun `an acknowledged edit is never reapplied when the stored rule later returns to its old value (ADR 0257)`() = runTest {
        edits.send(SmartRuleEdit.AddTag("cat")) { true }
        stored = rule("fox", "cat")
        assertEquals(listOf("fox", "cat"), edits.shown(stored)?.tags)
        stored = rule("fox")
        assertEquals(listOf("fox"), edits.shown(stored)?.tags)
    }

    @Test fun `edits write one at a time and a queued edit stays shown when an earlier write lands first`() = runTest {
        val first = CompletableDeferred<Boolean>()
        val order = mutableListOf<String>()
        launch { edits.send(SmartRuleEdit.AddTag("cat")) { order += "cat"; first.await() } }
        launch { edits.send(SmartRuleEdit.AddTag("owl")) { order += "owl"; true } }
        runCurrent()
        assertEquals(listOf("cat"), order)
        assertEquals(listOf("fox", "cat", "owl"), edits.shown(stored)?.tags)

        first.complete(true)
        stored = rule("fox", "cat")
        runCurrent()
        assertEquals(listOf("cat", "owl"), order)
        assertEquals(listOf("fox", "cat", "owl"), edits.shown(stored)?.tags)

        stored = rule("fox", "cat", "owl")
        assertEquals(listOf("fox", "cat", "owl"), edits.shown(stored)?.tags)
        stored = rule("fox")
        assertEquals(listOf("fox"), edits.shown(stored)?.tags)
    }

    @Test fun `a failed or cancelled write drops its edit`() = runTest {
        assertFalse(edits.send(SmartRuleEdit.AddTag("cat")) { error("disk full") })
        val sending = launch { edits.send(SmartRuleEdit.AddTag("owl")) { CompletableDeferred<Boolean>().await() } }
        runCurrent()
        sending.cancel()
        runCurrent()
        assertEquals(listOf("fox"), edits.shown(stored)?.tags)
    }

    @Test fun `an unreadable rule shows nothing to edit`() {
        assertNull(edits.shown(SmartRule.Unreadable("{")))
    }

    private fun rule(vararg tags: String) = SmartRule.Readable(SmartCodexRule(tags = tags.toList()))
}

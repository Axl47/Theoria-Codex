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

    @Test fun `an edit shows at once, stays shown after its write until storage holds it, then yields to storage`() = runTest {
        val write = CompletableDeferred<Boolean>()
        launch { edits.send(SmartRuleEdit.AddTag("cat")) { write.await() } }
        runCurrent()
        assertEquals(listOf("fox", "cat"), shown())

        write.complete(true)
        runCurrent()
        assertEquals(listOf("fox", "cat"), shown())

        store("fox", "cat")
        edits.send(SmartRuleEdit.RemoveTag("fox")) { true }
        assertEquals(listOf("cat"), shown())
    }

    @Test fun `an acknowledged edit is never reapplied when the stored rule later returns to its old value (ADR 0257)`() = runTest {
        edits.send(SmartRuleEdit.AddTag("cat")) { true }
        store("fox", "cat")
        assertEquals(listOf("fox", "cat"), shown())
        store("fox")
        assertEquals(listOf("fox"), shown())
    }

    @Test fun `edits write one at a time and each stays shown until storage holds it, whatever order snapshots arrive in`() = runTest {
        val first = CompletableDeferred<Boolean>()
        val order = mutableListOf<String>()
        launch { edits.send(SmartRuleEdit.AddTag("cat")) { order += "cat"; first.await() } }
        launch { edits.send(SmartRuleEdit.AddTag("owl")) { order += "owl"; true } }
        runCurrent()
        assertEquals(listOf("cat"), order)

        first.complete(true)
        runCurrent()
        assertEquals(listOf("cat", "owl"), order)
        assertEquals(listOf("fox", "cat", "owl"), shown())

        store("fox", "cat")
        assertEquals(listOf("fox", "cat", "owl"), shown())
        store("fox", "cat", "owl")
        store("fox")
        assertEquals(listOf("fox"), shown())
    }

    @Test fun `an edit and its undo that storage only ever shows combined both retire`() = runTest {
        store("fox", "cat")
        edits.send(SmartRuleEdit.RemoveTag("cat")) { true }
        assertEquals(listOf("fox"), shown())
        edits.send(SmartRuleEdit.AddTag("cat")) { true }
        edits.send(SmartRuleEdit.AddTag("owl")) { true }
        store("fox", "cat", "owl")
        assertEquals(listOf("fox", "cat", "owl"), shown())
        store("fox")
        assertEquals(listOf("fox"), shown())
    }

    @Test fun `a later edit is not retired while an earlier written edit is still missing from storage`() = runTest {
        edits.send(SmartRuleEdit.AddTag("cat")) { true }
        edits.send(SmartRuleEdit.AddTag("owl")) { true }
        store("fox", "owl")
        assertEquals(listOf("fox", "owl", "cat"), shown())
        store("fox", "cat", "owl")
        store("fox")
        assertEquals(listOf("fox"), shown())
    }

    @Test fun `a failed or cancelled write drops its edit`() = runTest {
        assertFalse(edits.send(SmartRuleEdit.AddTag("cat")) { error("disk full") })
        val sending = launch { edits.send(SmartRuleEdit.AddTag("owl")) { CompletableDeferred<Boolean>().await() } }
        runCurrent()
        sending.cancel()
        runCurrent()
        assertEquals(listOf("fox"), shown())
    }

    @Test fun `an unreadable rule shows nothing to edit`() {
        assertNull(edits.shown(SmartRule.Unreadable("{")))
    }

    private fun shown() = edits.shown(stored)?.tags

    private fun store(vararg tags: String) {
        stored = rule(*tags)
        edits.retire()
    }

    private fun rule(vararg tags: String) = SmartRule.Readable(SmartCodexRule(tags = tags.toList()))
}

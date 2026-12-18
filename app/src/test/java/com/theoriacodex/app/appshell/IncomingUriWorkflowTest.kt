package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingUriWorkflowTest {
    @Test
    fun `Pixiv callback wins classification precedence and restores`() {
        val handle = SavedStateHandle()
        val first = IncomingUriWorkflow(handle)

        val pending = first.accept(
            uri = "theoria://oauth/pixiv",
            isPixivAuthorizationCallback = true,
        )

        assertEquals(IncomingUriKind.PIXIV_AUTH_CALLBACK, pending.kind)
        assertEquals(pending, IncomingUriWorkflow(handle).signIn.value)
        assertNull(IncomingUriWorkflow(handle).pending.value)
    }

    @Test
    fun `only a content delivery waits for its type, and the looked-up type decides what it is`() {
        val workflow = IncomingUriWorkflow(SavedStateHandle())

        val file = workflow.accept("content://codex", false)
        assertEquals(IncomingUriKind.UNCLASSIFIED, file.kind)
        workflow.classify(file, isCodexImport = true)
        assertEquals(IncomingUriKind.CODEX_IMPORT, workflow.pending.value?.kind)

        val other = workflow.accept("content://picture", false)
        workflow.classify(other, isCodexImport = false)
        assertEquals(IncomingUriKind.EXTERNAL_CONTENT, workflow.pending.value?.kind)

        assertEquals(IncomingUriKind.EXTERNAL_CONTENT, workflow.accept("https://example.test/post", false).kind)
    }

    @Test
    fun `consume only clears the current handoff`() {
        val workflow = IncomingUriWorkflow(SavedStateHandle())
        val old = workflow.accept("https://example.test/old", false)
        val current = workflow.accept("https://example.test/current", false)

        workflow.consume(old)
        assertEquals(current, workflow.pending.value)

        workflow.consume(current)
        assertNull(workflow.pending.value)
    }

    @Test
    fun `the latest delivery stays pending in whatever order type lookups finish, across restores (ADR 0243)`() {
        repeat(500) { seed ->
            val random = Random(seed)
            val handle = SavedStateHandle()
            var workflow = IncomingUriWorkflow(handle)
            var expected: PendingIncomingUri? = null
            var signIn: PendingIncomingUri? = null
            val lookups = mutableListOf<PendingIncomingUri>()
            val delivered = mutableListOf<PendingIncomingUri>()
            repeat(random.nextInt(1, 30)) { step ->
                when (random.nextInt(7)) {
                    0 -> DELIVERIES.random(random).let { uri -> expected = workflow.accept(uri, isPixivAuthorizationCallback = false) }
                    1 -> workflow.pending.value?.takeIf { it.kind == IncomingUriKind.UNCLASSIFIED }?.let(lookups::add)
                    2 -> if (lookups.isNotEmpty()) {
                        val done = lookups.removeAt(random.nextInt(lookups.size))
                        val isCodex = random.nextBoolean()
                        workflow.classify(done, isCodex)
                        if (expected == done) {
                            expected = done.copy(kind = if (isCodex) IncomingUriKind.CODEX_IMPORT else IncomingUriKind.EXTERNAL_CONTENT)
                        }
                    }
                    3 -> {
                        workflow.pending.value?.let(delivered::add)
                        delivered.randomOrNull(random)?.let { handled ->
                            workflow.consume(handled)
                            if (expected == handled) expected = null
                        }
                    }
                    4 -> {
                        val before = workflow.pending.value
                        signIn = workflow.accept("theoria://oauth/pixiv?code=$step", isPixivAuthorizationCallback = true)
                        assertEquals("seed $seed step $step", before, workflow.pending.value)
                    }
                    5 -> workflow.signIn.value?.let { done ->
                        workflow.consume(done)
                        signIn = null
                    }
                    else -> {
                        workflow = IncomingUriWorkflow(handle)
                        expected = workflow.pending.value?.let { restored -> expected?.copy(arrival = restored.arrival) }
                        signIn = workflow.signIn.value?.let { restored -> signIn?.copy(arrival = restored.arrival) }
                    }
                }
                assertEquals("seed $seed step $step", expected, workflow.pending.value)
                assertEquals("seed $seed step $step", signIn?.value, workflow.signIn.value?.value)
            }
        }
    }

    private companion object {
        val DELIVERIES = listOf("content://files/a.json", "content://files/b.json", "content://files/picture", "https://example.test/post")
    }
}

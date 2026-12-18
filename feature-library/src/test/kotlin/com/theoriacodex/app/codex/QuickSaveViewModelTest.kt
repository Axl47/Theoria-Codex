package com.theoriacodex.app.codex

import androidx.lifecycle.ViewModelStore
import com.theoriacodex.app.codex.transfer.CodexTransferService
import com.theoriacodex.data.repository.InMemoryCodexLikesTransactions
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.stubs.StubAdapterRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickSaveViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val store = ViewModelStore()
    private val codices = InMemoryCodexRepository()
    private val post = testPost(sourcePostId = "one")

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test fun `quick save adds the post and records what it added`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val owner = owner()

        val record = owner.quickSave(post, "target", fromForYou = false)

        val membership = codices.observeCodexItems("target").first().single().savedAtEpochMs
        assertEquals(QuickSaveRecord(post, "target", "Skies", inserted = 1, savedAtEpochMs = 42L, membership), record)
        assertEquals(record, owner.lastQuickSave.value)
        assertEquals(listOf(post.id), codices.observeCodexItems("target").first().map { it.postId })
    }

    @Test fun `undo removes exactly the post the last quick save added`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val kept = testPost(sourcePostId = "kept")
        codices.addItem("target", kept)
        val owner = owner()
        val record = requireNotNull(owner.quickSave(post, "target", fromForYou = false))

        owner.undoQuickSave(record)
        advanceUntilIdle()

        assertNull(owner.lastQuickSave.value)
        assertEquals(listOf(kept.id), codices.observeCodexItems("target").first().map { it.postId })
    }

    @Test fun `undoing an earlier record removes only its post and keeps the newer save as the last`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val later = testPost(sourcePostId = "later")
        val owner = owner()
        val first = requireNotNull(owner.quickSave(post, "target", fromForYou = false))
        val second = requireNotNull(owner.quickSave(later, "target", fromForYou = false))

        owner.undoQuickSave(first)
        advanceUntilIdle()

        assertEquals(second, owner.lastQuickSave.value)
        assertEquals(listOf(later.id), codices.observeCodexItems("target").first().map { it.postId })
    }

    @Test fun `undo leaves a later save of the same post to that Codex in place`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val owner = owner()
        val record = requireNotNull(owner.quickSave(post, "target", fromForYou = false))
        codices.removeItems("target", setOf(post.id))
        val replacement = CodexItem("target", post.id, requireNotNull(record.membershipSavedAtEpochMs) + 1)
        codices.restoreItems(listOf(replacement), listOf(post))

        owner.undoQuickSave(record)

        assertEquals(listOf(replacement), codices.observeCodexItems("target").first())
    }

    @Test fun `a save that added nothing cannot be undone`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        codices.addItem("target", post)
        val owner = owner()

        val record = requireNotNull(owner.quickSave(post, "target", fromForYou = false))
        owner.undoQuickSave(record)
        advanceUntilIdle()

        assertEquals(0, record.inserted)
        assertFalse(record.undoable)
        assertEquals(record, owner.lastQuickSave.value)
        assertTrue(codices.observeCodexItems("target").first().any { it.postId == post.id })
    }

    @Test fun `undoing a save to a new Codex removes the Codex it created`() = runTest(dispatcher) {
        val owner = owner()
        val record = requireNotNull(owner.saveToNew(post, "Clouds", "profile", fromForYou = false))
        assertEquals("Clouds", codices.observeCodex(record.codexId).first()?.name)

        owner.undoQuickSave(record)

        assertNull(codices.observeCodex(record.codexId).first())
    }

    @Test fun `undo keeps a created Codex that has been saved to since`() = runTest(dispatcher) {
        val owner = owner()
        val record = requireNotNull(owner.saveToNew(post, "Clouds", "profile", fromForYou = false))
        val later = testPost(sourcePostId = "later")
        owner.quickSave(later, record.codexId, fromForYou = false)

        owner.undoQuickSave(record)

        assertEquals(listOf(later.id), codices.observeCodexItems(record.codexId).first().map { it.postId })
    }

    @Test fun `a failed save returns null and records nothing`() = runTest(dispatcher) {
        val owner = owner()
        assertNull(owner.quickSave(post, "missing", fromForYou = false))
        assertNull(owner.lastQuickSave.value)
    }

    @Test fun `For You saves credit the profile that started them`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val statistics = InMemoryStatisticsRepository()
        val owner = owner(statistics)

        owner.quickSave(post, "target", fromForYou = true, profileId = "alt")
        owner.saveToNew(testPost(sourcePostId = "two"), "Clouds", "alt", fromForYou = true)

        assertEquals(2L, statistics.observeLifetime("alt").first().forYouSaveCount)
        assertEquals(0L, statistics.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first().forYouSaveCount)
    }

    @Test fun `a save is remembered when it lands, whether or not its caller is still there (ADR 0146)`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val random = Random(740)
        repeat(40) { round ->
            val gate = CompletableDeferred<Unit>()
            val lands = random.nextBoolean()
            val leaves = random.nextBoolean()
            val remembered = mutableListOf<String>()
            val owner = owner(cacheFullImage = { gate.await(); false })
            val caller = launch {
                owner.quickSave(testPost(sourcePostId = "p$round"), if (lands) "target" else "gone", fromForYou = false) { remembered += it }
            }
            runCurrent()
            assertEquals(emptyList<String>(), remembered)
            if (leaves) caller.cancel()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals("round $round, leaves $leaves", if (lands) listOf("target") else emptyList(), remembered)
        }
    }

    @Test fun `a Codex that is being deleted takes no quick save`() = runTest(dispatcher) {
        codices.ensureCodex("target", "Skies")
        val remembered = mutableListOf<String>()

        val record = owner(isBeingDeleted = { it == "target" }).quickSave(post, "target", fromForYou = false) { remembered += it }

        assertNull(record)
        assertTrue(remembered.isEmpty())
        assertTrue(codices.observeCodexItems("target").first().isEmpty())
    }

    private fun owner(
        statistics: InMemoryStatisticsRepository = InMemoryStatisticsRepository(),
        cacheFullImage: suspend () -> Boolean = { false },
        isBeingDeleted: (String) -> Boolean = { false },
    ): QuickSaveViewModel {
        val transfer = CodexTransferService(
            codices, InMemoryCodexLikesTransactions(codices = codices), InMemoryCacheRepository(), StubAdapterRegistry(),
            workerDispatcher = dispatcher,
        )
        val saver = CodexSaver(transfer, codices, statistics)
        return QuickSaveViewModel(saver, codices, cacheFullImage, clock = { 42L }, isBeingDeleted).also { store.put("quick", it) }
    }
}

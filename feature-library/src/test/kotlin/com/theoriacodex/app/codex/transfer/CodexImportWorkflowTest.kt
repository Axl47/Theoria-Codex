package com.theoriacodex.app.codex.transfer

import com.theoriacodex.app.codex.CodexShareFile
import com.theoriacodex.app.codex.CodexSharePost
import com.theoriacodex.app.codex.buildCodexShareFile
import com.theoriacodex.app.codex.encodeCodexShareFile
import com.theoriacodex.data.repository.InMemoryCodexLikesTransactions
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.stubs.StubAdapterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CodexImportWorkflowTest {
    @Test
    fun `complete snapshots import without entering a provider and each bad document has its own answer (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        var calls = 0
        val service = service(repository, StandardTestDispatcher(testScheduler)) { calls++; awaitCancellation() }
        val raw = encodeCodexShareFile("Saved", listOf(testPost()))
        assertTrue(service.import(ready(service, raw), "saved") is CodexImportResult.Success)
        assertEquals(0, calls)
        assertEquals(CodexImportRead.NewerVersion, service.read(raw.replace("\"version\":2", "\"version\":3")))
        assertEquals(CodexImportRead.Invalid, service.read("[".repeat(65) + "]".repeat(65)))
        assertEquals(CodexImportRead.Invalid, service.read("{\"version\":3,\"title\":\"Not a Codex\"}"))
        assertEquals(CodexImportRead.Invalid, service.read(raw.replace("\"title\":\"Saved\"", "\"title\":\"\\u202E\\n\"")))
        assertEquals("a b c", ready(service, raw.replace("\"title\":\"Saved\"", "\"title\":\"a\\u202Eb\\u2028c\\u0085\"")).title)
    }

    @Test
    fun `importing never rewrites a post another Codex already holds, nor its cached thumbnail (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        val cache = InMemoryCacheRepository()
        val mine = testPost(sourcePostId = "42").copy(title = "Mine")
        repository.ensureCodex("existing", "Existing")
        repository.addItems("existing", listOf(mine))
        val service = service(repository, StandardTestDispatcher(testScheduler), cache) { null }
        val raw = encodeCodexShareFile("Theirs", listOf(mine.copy(title = "Theirs"), testPost(sourcePostId = "43")))

        assertEquals(CodexImportResult.Success("shared", 2, 0), service.import(ready(service, raw), "shared"))
        assertEquals("Mine", repository.getPost(mine.id)?.title)
        assertEquals(1, cache.observeSnapshot().first().thumbnailCount)
    }

    @Test
    fun `legacy resolutions are bounded concurrent ordered and report progress`() = runTest {
        val repository = InMemoryCodexRepository()
        var active = 0
        var peak = 0
        val progress = mutableListOf<CodexImportProgress>()
        val service = service(repository, StandardTestDispatcher(testScheduler)) { id ->
            active++
            peak = maxOf(peak, active)
            try { delay(1_000); testPost(sourcePostId = id.sourcePostId) } finally { active-- }
        }
        assertEquals(CodexImportResult.Success("saved", 17, 0), service.import(ready(service, legacy(17)), "saved", progress::add))
        assertEquals(4, peak)
        assertEquals(5_000L, testScheduler.currentTime)
        assertEquals((0..17).toList() + 17, progress.map { it.completed })
        assertTrue(progress.last().committing)
        assertEquals(17, repository.observeCodexItems("saved").first().size)
    }

    @Test
    fun `nothing is imported until the preview is confirmed, and cancelling it writes nothing (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        val service = service(repository, StandardTestDispatcher(testScheduler)) { testPost(sourcePostId = it.sourcePostId) }
        var targets = 0
        val owner = CodexImportViewModel(service, { legacy(3) }, { "codex-${++targets}" }, this)

        owner.start("a")
        advanceUntilIdle()
        val shown = owner.state.value as CodexImportState.Confirm
        assertEquals(CodexImportState.Confirm(shown.request, "Legacy", 3), shown)
        owner.dismiss(shown.request)
        advanceUntilIdle()
        assertEquals(CodexImportState.Idle, owner.state.value)
        owner.confirm(shown.request)
        advanceUntilIdle()
        assertEquals(0, targets)
        assertTrue(repository.observeCodices().first().isEmpty())

        owner.start("b")
        advanceUntilIdle()
        owner.confirm(shown.request)
        owner.dismiss(shown.request)
        assertTrue(owner.state.value is CodexImportState.Confirm)
        owner.confirm((owner.state.value as CodexImportState.Confirm).request)
        advanceUntilIdle()
        assertEquals(CodexImportResult.Success("codex-1", 3, 0), owner.effects.first().result)
        assertEquals(CodexImportState.Idle, owner.state.value)
    }

    @Test
    fun `a newer file replaces one still being read, and a file opened during an import is ignored (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        val release = CompletableDeferred<Unit>()
        val service = service(repository, StandardTestDispatcher(testScheduler)) { release.await(); testPost(sourcePostId = it.sourcePostId) }
        val firstRead = CompletableDeferred<String>()
        val reads = mutableListOf<String>()
        val owner = CodexImportViewModel(service, { document ->
            reads += document
            if (document == "slow") firstRead.await() else legacy(2)
        }, { "codex" }, this)

        owner.start("slow")
        runCurrent()
        owner.start("fast")
        advanceUntilIdle()
        firstRead.complete(legacy(9))
        advanceUntilIdle()
        val shown = owner.state.value as CodexImportState.Confirm
        assertEquals(2, shown.postCount)

        owner.confirm(shown.request)
        runCurrent()
        owner.start("during import")
        runCurrent()
        assertEquals(listOf("slow", "fast"), reads)
        assertTrue(owner.state.value is CodexImportState.Importing)
        owner.cancel((owner.state.value as CodexImportState.Importing).request - 1)
        runCurrent()
        assertTrue(owner.state.value is CodexImportState.Importing)
        owner.cancel((owner.state.value as CodexImportState.Importing).request)
        advanceUntilIdle()
        assertEquals(CodexImportState.Idle, owner.state.value)
        assertNull(repository.observeCodex("codex").first())
    }

    @Test
    fun `another delivery withdraws a file still being read or awaiting confirmation, never a running import (ADR 0246)`() = runTest {
        val repository = InMemoryCodexRepository()
        val service = service(repository, StandardTestDispatcher(testScheduler)) { awaitCancellation() }
        var targets = 0
        val owner = CodexImportViewModel(service, { legacy(2) }, { "codex-${++targets}" }, this)

        owner.withdrawPrompt()
        assertEquals(CodexImportState.Idle, owner.state.value)
        owner.start("reading")
        owner.withdrawPrompt()
        advanceUntilIdle()
        assertEquals(CodexImportState.Idle, owner.state.value)
        owner.start("shown")
        advanceUntilIdle()
        val shown = owner.state.value as CodexImportState.Confirm
        owner.withdrawPrompt()
        owner.confirm(shown.request)
        assertEquals(CodexImportState.Idle, owner.state.value)
        assertEquals(0, targets)
        owner.start("running")
        advanceUntilIdle()
        owner.confirm((owner.state.value as CodexImportState.Confirm).request)
        runCurrent()
        owner.withdrawPrompt()
        assertTrue(owner.state.value is CodexImportState.Importing)
        advanceUntilIdle()
    }

    @Test
    fun `retry imports the retained document into the same target only for its own failure (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        var reads = 0
        var targets = 0
        val service = service(repository, StandardTestDispatcher(testScheduler)) { awaitCancellation() }
        val owner = CodexImportViewModel(service, { reads++; legacy(100) }, { "codex-${++targets}" }, this)

        owner.start("a")
        advanceUntilIdle()
        owner.confirm((owner.state.value as CodexImportState.Confirm).request)
        advanceUntilIdle()
        val failed = owner.effects.first()
        assertEquals(CodexImportResult.TimedOut, failed.result)
        owner.retry(failed.request + 1)
        owner.releaseRetry(failed.request + 1)
        runCurrent()
        assertEquals(CodexImportState.Idle, owner.state.value)

        owner.retry(failed.request)
        runCurrent()
        assertTrue(owner.state.value is CodexImportState.Importing)
        advanceUntilIdle()
        val again = owner.effects.first()
        assertEquals(CodexImportResult.TimedOut, again.result)
        owner.releaseRetry(again.request)
        owner.retry(again.request)
        runCurrent()
        assertEquals(CodexImportState.Idle, owner.state.value)
        assertEquals(1, reads)
        assertEquals(1, targets)
    }

    @Test
    fun `retry after the destination could not be chosen picks it again (ADR 0243)`() = runTest {
        val repository = InMemoryCodexRepository()
        val service = service(repository, StandardTestDispatcher(testScheduler)) { testPost(sourcePostId = it.sourcePostId) }
        var attempts = 0
        val owner = CodexImportViewModel(service, { legacy(2) }, { if (++attempts == 1) error("profile unavailable") else "codex" }, this)

        owner.start("a")
        advanceUntilIdle()
        owner.confirm((owner.state.value as CodexImportState.Confirm).request)
        advanceUntilIdle()
        val failed = owner.effects.first()
        assertEquals(CodexImportResult.Failure, failed.result)
        owner.retry(failed.request)
        advanceUntilIdle()
        assertEquals(CodexImportResult.Success("codex", 2, 0), owner.effects.first().result)
    }

    @Test
    fun `overall legacy timeout and external cancellation leave no partial collection`() = runTest {
        val repository = InMemoryCodexRepository()
        var active = 0
        val service = service(repository, StandardTestDispatcher(testScheduler)) {
            active++
            try { awaitCancellation() } finally { active-- }
        }
        assertEquals(CodexImportResult.TimedOut, service.import(ready(service, legacy(100)), "timeout"))
        assertEquals(120_000L, testScheduler.currentTime)
        assertEquals(0, active)
        assertNull(repository.observeCodex("timeout").first())
        val document = ready(service, legacy(8))
        val importing = async { service.import(document, "cancelled") }
        runCurrent()
        importing.cancelAndJoin()
        assertEquals(0, active)
        assertNull(repository.observeCodex("cancelled").first())
    }

    private suspend fun ready(service: CodexTransferService, raw: String) = (service.read(raw) as CodexImportRead.Ready).document

    private fun legacy(count: Int) = DurableJson.encodeToString(CodexShareFile.serializer(), CodexShareFile(1, "Legacy", (1..count).map { CodexSharePost("PIXIV", "$it") }))

    private fun service(
        repository: InMemoryCodexRepository,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        cache: InMemoryCacheRepository = InMemoryCacheRepository(),
        resolve: suspend (PostId) -> Post?,
    ): CodexTransferService {
        val stub = StubAdapterRegistry()
        val adapter = object : SourceAdapter by requireNotNull(stub.adapterFor(SourceKey.PIXIV)) {
            override suspend fun resolvePost(id: PostId) = resolve(id)
        }
        val registry = object : SourceAdapterRegistry by stub {
            override fun adapterFor(sourceKey: SourceKey) = adapter
        }
        return CodexTransferService(repository, InMemoryCodexLikesTransactions(codices = repository),
            cache, registry, workerDispatcher = dispatcher)
    }
}

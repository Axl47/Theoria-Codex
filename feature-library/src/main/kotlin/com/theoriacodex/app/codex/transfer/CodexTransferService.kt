package com.theoriacodex.app.codex.transfer

import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.app.codex.encodeCodexShareFile
import com.theoriacodex.app.codex.CodexSharePost
import com.theoriacodex.app.codex.CodexShareRead
import com.theoriacodex.app.codex.readCodexShareFile
import com.theoriacodex.domain.encoding.cleanDisplayText
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.source.CustomSourceIds
import com.theoriacodex.app.codex.resolveCodexShareImportPost
import com.theoriacodex.app.codex.sanitizeCodexExportName
import com.theoriacodex.app.codex.selectCodexShareEntries
import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.CodexLikesTransactions
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import com.theoriacodex.domain.model.Post

data class ExportDocument(
    val title: String,
    val fileName: String,
    val text: String,
)

sealed interface CodexExportResult {
    data class Success(val payload: ExportDocument) : CodexExportResult
    data object NotFound : CodexExportResult
    data object Failure : CodexExportResult
}

class CodexImportDocument internal constructor(val title: String, internal val entries: List<Pair<CodexSharePost, PostId>>) {
    val postCount: Int get() = entries.size
}

sealed interface CodexImportRead {
    data class Ready(val document: CodexImportDocument) : CodexImportRead
    data object NewerVersion : CodexImportRead
    data object Invalid : CodexImportRead
}

sealed interface CodexImportResult {
    data object Unreadable : CodexImportResult
    data object TooLarge : CodexImportResult
    data object NewerVersion : CodexImportResult
    data object Invalid : CodexImportResult
    data object Failure : CodexImportResult
    data object TimedOut : CodexImportResult
    data class Success(
        val codexId: String,
        val imported: Int,
        val skipped: Int,
        val missingSiteHosts: List<String> = emptyList(),
    ) : CodexImportResult
}

data class CodexImportProgress(val completed: Int, val total: Int, val committing: Boolean = false)

sealed interface CodexSaveResult {
    data class Success(val inserted: Int, val cacheFailures: Int) : CodexSaveResult
    data class Failure(val message: String) : CodexSaveResult
}

private const val MAX_IMPORTED_TITLE_LENGTH = 160

class CodexTransferService constructor(
    private val codexRepository: CodexRepository,
    private val transactions: CodexLikesTransactions,
    private val cacheRepository: CacheRepository,
    private val sourceRegistry: SourceAdapterRegistry,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val canonicalizePost: (Post) -> Post = { it },
    private val keepOffline: (codexId: String, posts: List<Post>) -> Unit = { _, _ -> },
) {
    suspend fun export(codexId: String): CodexExportResult = withContext(workerDispatcher) {
        runCatchingPreservingCancellation { exportInside(codexId) }
            .onFailure { Diagnostics.report("codex-transfer", "Codex export failed", it) }
            .getOrDefault(CodexExportResult.Failure)
    }

    private suspend fun exportInside(codexId: String): CodexExportResult {
        if (!ProfileLibraryIds.holdsItems(codexId)) return CodexExportResult.NotFound
        val codex = codexRepository.observeCodex(codexId).first() ?: return CodexExportResult.NotFound
        val posts = codexRepository.observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED).first()
        return CodexExportResult.Success(
            ExportDocument(
                title = codex.name,
                fileName = "${sanitizeCodexExportName(codex.name)}.json",
                text = encodeCodexShareFile(title = codex.name, posts = posts),
            )
        )
    }

    suspend fun read(raw: String): CodexImportRead = withContext(workerDispatcher) {
        when (val read = readCodexShareFile(raw)) {
            CodexShareRead.Newer -> CodexImportRead.NewerVersion
            CodexShareRead.Invalid -> CodexImportRead.Invalid
            is CodexShareRead.Parsed -> {
                val title = cleanDisplayText(read.file.title.orEmpty(), MAX_IMPORTED_TITLE_LENGTH)
                if (title.isEmpty()) {
                    CodexImportRead.Invalid
                } else {
                    CodexImportRead.Ready(CodexImportDocument(title, selectCodexShareEntries(read.file.posts.orEmpty())))
                }
            }
        }
    }

    suspend fun import(
        document: CodexImportDocument,
        targetCodexId: String,
        onProgress: (CodexImportProgress) -> Unit = {},
    ): CodexImportResult = withContext(workerDispatcher) {
        runCatchingPreservingCancellation { importInside(document, targetCodexId, onProgress) }
            .onFailure { Diagnostics.report("codex-transfer", "Codex import failed", it) }
            .getOrDefault(CodexImportResult.Failure)
    }

    private suspend fun importInside(document: CodexImportDocument, targetCodexId: String, onProgress: (CodexImportProgress) -> Unit): CodexImportResult {
        val title = document.title
        val entries = document.entries
        onProgress(CodexImportProgress(0, entries.size))
        val completed = java.util.concurrent.atomic.AtomicInteger()
        val resolvedPosts = withTimeoutOrNull(120_000L) {
            entries.chunked(4).flatMap { batch ->
                coroutineScope {
                    batch.map { (entry, postId) -> async {
                        val resolved = resolveCodexShareImportPost(
                            entry = entry,
                            storedPost = { codexRepository.getPost(postId) },
                            resolveFromSource = {
                                withTimeoutOrNull(15_000L) {
                                    runCatchingPreservingCancellation { sourceRegistry.adapterFor(postId.source)?.resolvePost(postId) }.getOrNull()
                                }
                            },
                        )
                        onProgress(CodexImportProgress(completed.incrementAndGet(), entries.size))
                        resolved?.let(canonicalizePost)
                    } }.awaitAll().filterNotNull()
                }
            }
        } ?: return CodexImportResult.TimedOut
        currentCoroutineContext().ensureActive()
        onProgress(CodexImportProgress(entries.size, entries.size, committing = true))
        val committed = transactions.importCodex(
            codexId = targetCodexId,
            name = title,
            posts = resolvedPosts,
        )
        cacheCommittedPosts(resolvedPosts.filter { it.id in committed.newPosts }, cacheFullImage = false)
        return CodexImportResult.Success(
            codexId = committed.codex.codexId,
            imported = committed.acceptedPosts,
            skipped = entries.size - resolvedPosts.size,
            missingSiteHosts = entries.map { (_, postId) -> postId.source }.distinct()
                .filter { it.isCustomSite && sourceRegistry.adapterFor(it) == null }
                .map { CustomSourceIds.hostLabel(it.id) },
        )
    }

    suspend fun reorderVisibleCodices(visibleIds: List<String>) = withContext(workerDispatcher) {
        if (visibleIds.isEmpty()) return@withContext
        val selected = visibleIds.toSet()
        require(selected.size == visibleIds.size) { "Duplicate Codex order" }
        val current = codexRepository.observeCodices().first().map { it.codexId }
        require(current.count { it in selected } == selected.size) { "Codex list changed. Please try again." }
        val order = visibleIds.iterator()
        transactions.reorderCodices(current.map { if (it in selected) order.next() else it })
        Unit
    }

    suspend fun save(codexId: String, posts: List<Post>, cacheFullImage: Boolean): CodexSaveResult =
        withContext(workerDispatcher) {
            val uniquePosts = posts.map(canonicalizePost).distinctBy(Post::id)
            val committed = runCatchingPreservingCancellation {
                codexRepository.addItems(codexId, uniquePosts)
            }.getOrElse { return@withContext CodexSaveResult.Failure("Could not save posts. Please try again.") }
            keepOffline(codexId, uniquePosts)
            CodexSaveResult.Success(committed, cacheCommittedPosts(uniquePosts, cacheFullImage))
        }

    private suspend fun cacheCommittedPosts(posts: List<Post>, cacheFullImage: Boolean): Int =
        posts.count { post ->
            val thumbnail = runCatchingPreservingCancellation { cacheRepository.cacheThumbnail(post) }
            val full = if (cacheFullImage) {
                runCatchingPreservingCancellation { cacheRepository.cacheFull(post) }
            } else Result.success(Unit)
            thumbnail.isFailure || full.isFailure
        }
}

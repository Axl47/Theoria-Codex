package com.theoriacodex.data.android.room

import androidx.room.withTransaction
import com.theoriacodex.data.repository.LibrarySnapshot
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch

internal class RoomLibrarySnapshots(
    private val database: TheoriaRoomDatabase,
    private val scope: CoroutineScope,
    private val dao: CodexLikesDao = database.codexLikesDao(),
    private val decode: (PostEntity) -> Post = LocalPostPayloadCodec::decode,
    private val rebuildKeys: Int = REBUILD_KEYS,
) {
    private val holders = HashMap<String, LibraryHolder>()
    private var idle: LibraryHolder? = null
    private var trimmed = false

    fun observe(library: LibraryScope): Flow<LibrarySnapshot> = flow {
        val holder = acquire(library.profileId)
        try {
            val ticket = holder.request()
            emitAll(holder.states.filter { it.generation >= ticket }.map { it.within(library.codexIds) }.distinctUntilChanged())
        } finally {
            release(holder)
        }
    }

    @Synchronized
    fun releaseIdle() {
        idle?.let {
            holders.remove(it.profileId)
            it.close()
        }
        idle = null
        trimmed = true
    }

    @Synchronized
    private fun acquire(profileId: String): LibraryHolder {
        val holder = holders.getOrPut(profileId) { LibraryHolder(database, dao, decode, rebuildKeys, profileId, scope) }
        holder.collectors++
        trimmed = false
        if (idle === holder) idle = null
        return holder
    }

    @Synchronized
    private fun release(holder: LibraryHolder) {
        if (--holder.collectors > 0) return
        idle?.let {
            holders.remove(it.profileId)
            it.close()
        }
        if (trimmed) {
            holders.remove(holder.profileId)
            holder.close()
        } else {
            idle = holder
        }
    }

    private companion object {
        const val REBUILD_KEYS = 2_000
    }
}

internal class LibraryHolder(
    private val database: TheoriaRoomDatabase,
    private val dao: CodexLikesDao,
    private val decode: (PostEntity) -> Post,
    private val rebuildKeys: Int,
    val profileId: String,
    scope: CoroutineScope,
    private val changes: Flow<Set<String>> = libraryChanges(database),
) {
    var collectors = 0
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val holderScope = CoroutineScope(scope.coroutineContext + job)
    private val journal = PostChangeJournal.of(database)
    private val requests = AtomicLong()
    private val taken = AtomicLong()
    private val membershipMoved = AtomicBoolean(true)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var held: HeldLibrary? = null

    val states: SharedFlow<LibraryState> = syncs()
        .retryWhen { failure, _ ->
            val answered = taken.get()
            emit(LibraryState(answered, Result.failure(failure)))
            while (requests.get() <= answered) wake.receive()
            true
        }
        .shareIn(holderScope, SharingStarted.WhileSubscribed(), replay = 1)

    fun close() {
        job.cancel()
        held = null
    }

    fun request(): Long {
        membershipMoved.set(true)
        val ticket = requests.incrementAndGet()
        wake.trySend(Unit)
        return ticket
    }

    private fun syncs(): Flow<LibraryState> = channelFlow {
        taken.set(requests.get())
        val changed = changes.produceIn(this)
        changed.receive()
        membershipMoved.set(true)
        launch {
            for (tables in changed) {
                if (tables.any { it != POSTS }) membershipMoved.set(true)
                wake.send(Unit)
            }
        }
        wake.trySend(Unit)
        var answered = 0L
        while (true) {
            wake.receive()
            val ticket = requests.get()
            taken.set(ticket)
            val membership = membershipMoved.getAndSet(false)
            val previous = held
            val synced = runCatchingPreservingCancellation { sync(previous, membership) }.onFailure { membershipMoved.set(true) }
            synced.onSuccess { held = it }
            if (ticket > answered || synced.isFailure || synced.getOrThrow().content !== previous?.content) {
                send(LibraryState(ticket, synced.map(HeldLibrary::content)))
                answered = ticket
            }
        }
    }

    private suspend fun sync(previous: HeldLibrary?, readMembership: Boolean): HeldLibrary {
        val written = database.withTransaction { journal.since(previous?.position ?: Long.MAX_VALUE) }
        val before = previous?.content
        val membership = if (before == null || readMembership) membership() else before.membership
        val rewritten = written.keys
        if (before == null || rewritten == null) return HeldLibrary(written.position, build(membership, before))
        val stale = rewritten.mapNotNullTo(HashSet()) { (source, id) -> postId(source, id)?.takeIf(membership.keys::contains) }
        membership.keys.filterTo(stale) { it !in before.posts }
        if (stale.isEmpty() && membership == before.membership) return HeldLibrary(written.position, before)
        if (stale.size > rebuildKeys) return HeldLibrary(written.position, build(membership, before))
        val fetched = decoded(stale.groupBy(PostId::source).flatMap { (source, ids) ->
            ids.chunked(READ_KEYS).flatMap { chunk -> dao.postsFor(source.id, chunk.map(PostId::sourcePostId)) }
        }, before)
        val posts = HashMap<PostId, Post>(membership.keys.size)
        membership.keys.forEach { id -> (if (id in stale) fetched[id] else before.posts[id])?.let { posts[id] = it } }
        val unchanged = membership == before.membership && posts.size == before.posts.size && posts.all { (id, post) -> before.posts[id] === post }
        return HeldLibrary(written.position, if (unchanged) before else LibraryContent(membership, posts))
    }

    private fun build(membership: LibraryMembership, before: LibraryContent?): LibraryContent {
        val rows = dao.library(profileId, membership.items.mapTo(HashSet(), CodexItem::codexId).toList()).map { it.post }
        return LibraryContent(membership, decoded(rows, before).filterKeys(membership.keys::contains))
    }

    private fun decoded(rows: List<PostEntity>, before: LibraryContent?): Map<PostId, Post> = rows.mapNotNull { row ->
        val id = postId(row.source, row.sourcePostId) ?: return@mapNotNull null
        val post = decode(row)
        id to (before?.posts?.get(id)?.takeIf { it == post } ?: post)
    }.toMap()

    private fun membership(): LibraryMembership {
        val owned = HashMap<String, Boolean>()
        val items = ArrayList<CodexItem>()
        val likes = HashMap<PostId, Long>()
        dao.libraryMembership(profileId).forEach { row ->
            val id = postId(row.source, row.sourcePostId) ?: return@forEach
            val codexId = row.codexId
            when {
                codexId == null -> likes[id] = row.savedAtEpochMs
                owned.getOrPut(codexId) { ProfileLibraryIds.holdsItems(codexId) && ProfileLibraryIds.belongsTo(codexId, profileId) } ->
                    items += CodexItem(codexId, id, row.savedAtEpochMs)
            }
        }
        return LibraryMembership(items, likes)
    }

    private fun postId(source: String, sourcePostId: String): PostId? = SourceKey.parse(source)?.let { PostId(it, sourcePostId) }

    companion object {
        private const val POSTS = "posts"
        private val LIBRARY_TABLES = arrayOf("codices", "codex_items", "liked_posts", POSTS)
        private const val READ_KEYS = 500

        fun libraryChanges(database: TheoriaRoomDatabase): Flow<Set<String>> = database.invalidationTracker.createFlow(*LIBRARY_TABLES)
    }
}

internal class LibraryState(val generation: Long, private val content: Result<LibraryContent>) {
    fun within(codexIds: Set<String>): LibrarySnapshot = content.getOrThrow().within(codexIds)
}

internal class HeldLibrary(val position: Long, val content: LibraryContent)

internal data class LibraryMembership(val items: List<CodexItem>, val likes: Map<PostId, Long>) {
    val keys: Set<PostId> by lazy { items.mapTo(HashSet(likes.keys), CodexItem::postId) }
}

internal class LibraryContent(val membership: LibraryMembership, val posts: Map<PostId, Post>) {
    private val ordered by lazy { posts.values.sortedWith(compareBy({ it.id.source.id }, { it.id.sourcePostId })) }
    private val snapshots = ConcurrentHashMap<Set<String>, LibrarySnapshot>()

    fun within(codexIds: Set<String>): LibrarySnapshot = snapshots.getOrPut(codexIds) {
        LibrarySnapshot.of(membership.items.filter { it.codexId in codexIds }, membership.likes, ordered)
    }
}

package com.theoriacodex.app.acceptance

import android.content.Context
import android.os.SystemClock
import com.theoriacodex.app.codex.CodexCollectionSource
import com.theoriacodex.app.codex.CodexMembers
import com.theoriacodex.app.codex.CodexSaveRelevanceLoader
import com.theoriacodex.app.codex.SaveSuggestionSource
import com.theoriacodex.app.codex.SearchSaveMemory
import com.theoriacodex.app.codex.SmartCodexSummary
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.vision.LibraryLikeness
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.data.android.room.RoomCodexLikesRepository
import com.theoriacodex.data.android.room.RoomRecentsRepository
import com.theoriacodex.data.android.room.RoomVisualSignatureRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.lang.ref.Reference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext

internal class LibrarySnapshotPhase(private val context: Context, private val data: DataDependencies) {
    private val profile = "snapshot${System.currentTimeMillis()}"
    private val codices = List(SNAPSHOT_CODICES) { ProfileLibraryIds.codex(profile, "snapshot-$it") }
    private val scope = ProfileLibraryIds.libraryScope(profile, codices)
    private val posts = List(SNAPSHOT_POSTS) { snapshotPost(it, "snapshot-$it") }
    private val tags = FixedTags(
        PredictedTagIndex(
            posts.withIndex().filter { it.index % 3 == 0 }.associate { (index, post) ->
                post.id to listOf(PredictedTag("snapshot_${index % SNAPSHOT_VOCABULARY}", 0.9f, PredictedTag.Kind.GENERAL))
            },
        ),
    )

    suspend fun run(): String {
        context.deleteDatabase(SNAPSHOT_DATABASE)
        return try {
            measure()
        } finally {
            context.deleteDatabase(SNAPSHOT_DATABASE)
        }
    }

    private suspend fun measure(): String {
        val smart = open { seed(it) }
        val heapBefore = usedHeapMb()
        var heap = 0L
        var counts = emptyMap<String, Int>()
        val cold = List(SNAPSHOT_OPENS) { run ->
            open { database ->
                val repository = RoomCodexLikesRepository(database)
                timed { counts = members(database, repository).evaluated(skipLastKnown = run > 0) }
                    .also {
                        if (run == 0) {
                            heap = usedHeapMb() - heapBefore
                            Reference.reachabilityFence(repository)
                        }
                    }
            }
        }
        check(counts.keys == smart.toSet()) { "counts $counts for $smart" }
        val (reopen, likes) = open { reopen(it) }
        val save = open { save(it) }
        return "posts=$SNAPSHOT_POSTS counts=${smart.joinToString("/") { "${counts[it]}" }} cold=${cold.percentiles()} " +
            "reopen=${reopen.percentiles()} like=${likes.percentiles()} save=$save heap=${"%+d".format(java.util.Locale.ROOT, heap)}MB"
    }

    private suspend fun seed(database: TheoriaRoomDatabase): List<String> {
        val random = java.util.Random(SNAPSHOT_POSTS.toLong())
        val repository = RoomCodexLikesRepository(database)
        val holders = codices + ProfileLibraryIds.likes(profile)
        holders.forEachIndexed { index, id -> repository.ensureCodex(id, "Snapshot $index") }
        posts.withIndex().groupBy({ it.index % holders.size }, { it.value }).forEach { (holder, held) ->
            held.chunked(SNAPSHOT_CHUNK).forEach { chunk -> repository.addItems(holders[holder], chunk) }
        }
        val signatures = RoomVisualSignatureRepository(database)
        posts.chunked(SNAPSHOT_CHUNK).forEach { chunk -> signatures.putHashes(chunk.associate { it.id to random.nextLong() }) }
        withContext(Dispatchers.IO) { storeVectors(database, posts, random) }
        return listOf(
            "Tagged" to SmartCodexRule(tags = listOf(normalizeMatchToken(RULE_TAG))),
            "Animated" to SmartCodexRule(animatedOnly = true, source = SourceKey.GELBOORU),
            "Look-alikes" to SmartCodexRule(lookAlike = posts.first().id),
        ).map { (name, rule) -> repository.createSmartCodex(profile, name, rule).codexId }
    }

    private suspend fun reopen(database: TheoriaRoomDatabase): Pair<List<Long>, List<Long>> {
        val repository = RoomCodexLikesRepository(database)
        val recents = RoomRecentsRepository(database)
        val members = members(database, repository)
        var shown = members.evaluated(skipLastKnown = true)
        val likes = ArrayList<Long>()
        val reopen = List(SNAPSHOT_OPENS) { run ->
            posts.subList(run * WATCHED_POSTS, (run + 1) * WATCHED_POSTS).forEach { recents.recordWatchedPost(it, ViewerStreamSource.CODEX, null) }
            val liked = snapshotPost(LIKED_PICTURE, "snapshot-liked-$run").copy(canonicalTags = listOf(RULE_TAG, ANIMATED_TAG))
            likes += timed {
                repository.toggleLikeAndSyncSystemCodex(profile, ProfileLibraryIds.likes(profile), "Likes", liked, liked.canonicalTags, codices.toSet())
            }
            val stale = shown
            timed { shown = members.summaries(profile).map { it.counts() }.first { it != stale } }
        }
        return reopen to likes
    }

    private suspend fun save(database: TheoriaRoomDatabase): String {
        val holder = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        return try {
            val repository = RoomCodexLikesRepository(database)
            val collection = CodexCollectionSource(repository, data.storageDirectory, data.cacheRepository)
            val loaded = AtomicLong()
            val relevance = CodexSaveRelevanceLoader(
                repository, holder, predicted = tags.library, incoming = tags::known, likeness = likeness(database),
                observeLibrary = { ids ->
                    collection.observeSavedLibrary(flowOf(profile), ids)
                        .onEach { loaded.compareAndSet(0L, SystemClock.elapsedRealtime()) }
                },
            )
            val suggestions = SaveSuggestionSource(repository, ProfileSettings(data.settingsRepository, profile), collection, relevance, SearchSaveMemory(), holder)
            val started = SystemClock.elapsedRealtime()
            val first = suggestions.observe(snapshotPost(0, "snapshot-unsaved-0"), null, SAVE_LIMIT).first()
            val cold = SystemClock.elapsedRealtime() - started
            check(first.targets.size == SAVE_LIMIT) { "suggested $first" }
            val warm = timed { suggestions.observe(snapshotPost(1, "snapshot-unsaved-1"), null, SAVE_LIMIT).first() }
            val load = loaded.get() - started
            "${cold}ms/${warm}ms load=${load}ms scoring=${cold - load}ms"
        } finally {
            holder.cancel()
        }
    }

    private fun members(database: TheoriaRoomDatabase, repository: RoomCodexLikesRepository) =
        CodexMembers(repository, flowOf(emptyList()), tags, likeness(database))

    private fun likeness(database: TheoriaRoomDatabase) = LibraryLikeness(
        RoomVisualSignatureRepository(database), MutableStateFlow(true), MutableStateFlow(0L), { LIKENESS_MODEL }, { null }, { PictureResult.Unreachable },
        { scope },
    )

    private suspend fun CodexMembers.evaluated(skipLastKnown: Boolean): Map<String, Int> =
        summaries(profile).drop(if (skipLastKnown) 1 else 0).first().counts()

    private inline fun <T> open(block: (TheoriaRoomDatabase) -> T): T = TheoriaRoomDatabase.create(context, SNAPSHOT_DATABASE).closing(block)
}

private class FixedTags(index: PredictedTagIndex) : PictureTags {
    override val ready: StateFlow<Boolean> = MutableStateFlow(true)
    override val library: StateFlow<PredictedTagIndex> = MutableStateFlow(index)
    override fun known(id: PostId): List<PredictedTag>? = library.value[id]
    override suspend fun look(post: Post): PictureLook = known(post.id)?.let(PictureLook::Seen) ?: PictureLook.Unseen
}

private class ProfileSettings(private val settings: SettingsRepository, private val profileId: String) : SettingsRepository by settings {
    override fun observeSettings(): Flow<AppSettings> = settings.observeSettings().map { it.copy(activeProfileId = profileId) }
}

private fun snapshotPost(index: Int, id: String): Post {
    val tags = List(TAGS_PER_POST) { "snapshot_${(index * 7 + it * 13) % SNAPSHOT_VOCABULARY}" } + "snapshot_holder_${index % (SNAPSHOT_CODICES + 1)}"
    return fixturePost(id, index % FIXTURES).copy(
        id = PostId(if (index % 2 == 0) SourceKey.DANBOORU else SourceKey.GELBOORU, id),
        canonicalTags = if (index % ANIMATED_EVERY == 0) tags + ANIMATED_TAG else tags,
    )
}

private fun Map<String, SmartCodexSummary>.counts(): Map<String, Int> = mapValues { it.value.count }

private inline fun timed(block: () -> Unit): Long {
    val started = SystemClock.elapsedRealtime()
    block()
    return SystemClock.elapsedRealtime() - started
}

private fun usedHeapMb(): Long {
    val runtime = Runtime.getRuntime()
    runtime.gc()
    return (runtime.totalMemory() - runtime.freeMemory()) shr 20
}

private const val SNAPSHOT_DATABASE = "library-snapshot-acceptance.db"
private const val SNAPSHOT_POSTS = 20_000
private const val SNAPSHOT_CODICES = 8
private const val SNAPSHOT_CHUNK = 1_000
private const val SNAPSHOT_OPENS = 5
private const val SNAPSHOT_VOCABULARY = 400
private const val TAGS_PER_POST = 12
private const val ANIMATED_EVERY = 5
private const val ANIMATED_TAG = "animated"
private const val RULE_TAG = "snapshot_1"
private const val WATCHED_POSTS = 5
private const val LIKED_PICTURE = 5
private const val SAVE_LIMIT = 3

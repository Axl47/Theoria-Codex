package com.theoriacodex.app.acceptance

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.theoriacodex.app.BuildConfig
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.media.PerceptualHash
import com.theoriacodex.app.recommend.ForYouInterests
import com.theoriacodex.app.recommend.pictureAffinity
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.hiddenBy
import com.theoriacodex.app.viewer.FrameSample
import com.theoriacodex.app.viewer.NetworkBudget
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.app.vision.AppPictures
import com.theoriacodex.app.vision.ClipTextModel
import com.theoriacodex.app.vision.LibraryDescriptionSearch
import com.theoriacodex.app.vision.LibraryLikeness
import com.theoriacodex.app.vision.ModelFailure
import com.theoriacodex.app.vision.ModelState
import com.theoriacodex.app.vision.PictureEmbedding
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.app.vision.libraryScope
import com.theoriacodex.data.android.room.RoomCodexLikesRepository
import com.theoriacodex.data.android.room.RoomDescriptionVectorRepository
import com.theoriacodex.data.android.room.RoomVisualSignatureRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.LibrarySignatures
import com.theoriacodex.data.repository.StoredSignature
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.isSamePicture
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.CopyKind
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.NEAR_COPY_LIKENESS
import com.theoriacodex.domain.vision.PhraseRank
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.PredictedTagUse
import com.theoriacodex.domain.vision.tokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class VisionAcceptanceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val phase = intent.getStringExtra("phase").orEmpty()
        val status = TextView(this).also { setContentView(it) }
        status.text = "Vision acceptance: $phase"
        lifecycleScope.launch {
            val outcome = runCatchingPreservingCancellation {
                val container = (application as TheoriaAppContainerOwner).awaitAppContainer()
                withTimeout(PHASE_TIMEOUT_MS) { VisionPhases(applicationContext, container, checkNotNull(container.pictures)).run(phase) }
            }
            outcome.onSuccess { Log.i(TAG, "PASS:$phase:$it") }
                .onFailure { Log.e(TAG, "FAIL:$phase:${it.javaClass.simpleName}:${it.message}") }
            status.text = "Vision acceptance: $phase ${if (outcome.isSuccess) "passed" else "failed"}"
        }
    }
}

private class VisionPhases(
    private val context: Context,
    private val container: TheoriaAppContainer,
    private val pictures: AppPictures,
) {
    private val library = List(FIXTURES) { fixturePost("vision-$it", it) }

    private val untagged = fixturePost("vision-untagged", FIXTURES)

    private val wellTagged = fixturePost("vision-well-tagged", FIXTURES).copy(canonicalTags = WELL_TAGGED_TAGS)

    private val videos = VIDEOS.map(::videoPost)

    private val twin = fixturePost("vision-twin", 0)

    suspend fun run(phase: String): String = when (phase) {
        "download" -> download()
        "seed" -> seed()
        "idle" -> idle()
        "stills" -> stills()
        "check" -> check()
        "sample" -> sample()
        "likeness" -> likeness()
        "library-snapshot" -> LibrarySnapshotPhase(context, container.data).run()
        "description-download" -> descriptionDownload()
        "description-unpublished" -> descriptionUnpublished()
        "description-absent" -> descriptionAbsent()
        "phrase-latency" -> phraseLatency()
        "descriptions" -> descriptions()
        "description-delete" -> descriptionDelete()
        "similar" -> similar()
        "delete" -> delete()
        else -> error("unknown phase")
    }

    private suspend fun download(): String {
        check(pictures.model.states.value == ModelState.Absent) { "expected Absent, was ${pictures.model.states.value}" }
        val started = SystemClock.elapsedRealtime()
        pictures.model.download()
        val state = pictures.model.states.first { it == ModelState.Ready || it is ModelState.Failed }
        check(state == ModelState.Ready) { "download ended $state" }
        val bytes = pictures.model.files.sumOf { it.length() }
        check(bytes == pictures.model.totalBytes)
        return "bytes=$bytes ms=${SystemClock.elapsedRealtime() - started}"
    }

    private suspend fun seed(): String {
        check(pictures.model.states.value == ModelState.Ready)
        val codex = codexId()
        container.data.codexRepository.ensureCodex(codex, "Vision acceptance")
        val added = container.data.codexRepository.addItems(codex, library + videos)
        return "added=$added"
    }

    private suspend fun idle(): String {
        delay(IDLE_WAIT_MS)
        val progress = pictures.progress.first()
        check(progress.tagged == 0 && progress.total >= FIXTURES) { "on battery: $progress" }
        val described = pictures.descriptionProgress.first()
        check(described.searchable == 0) { "described on battery: $described" }
        return "tagged=${progress.tagged} described=${described.searchable} total=${progress.total}"
    }

    private suspend fun stills(): String {
        pictures.progress.first { it.finished >= FIXTURES }
        val index = pictures.tagger.library.first { index -> videos.all { index[it.id] != null } }
        val progress = pictures.progress.first()
        check(progress.finished == FIXTURES) { "videos counted before their frames: $progress" }
        check(progress.tagged == FIXTURES + videos.size) { "videos from stills not counted as tagged: $progress" }
        val monochrome = normalizeMatchToken("monochrome")
        check(videos.none { monochrome in index[it.id].orEmpty().tokens(PredictedTagUse.EVIDENCE) }) { "a video was read from frames" }
        return "finished=${progress.finished}/${progress.total} videosFromStills=${videos.size}"
    }

    private suspend fun check(): String {
        val progress = pictures.progress.first { it.finished >= FIXTURES + videos.size }
        val monochrome = normalizeMatchToken("monochrome")
        val stored = withTimeoutOrNull(IDLE_WAIT_MS) {
            pictures.tagger.library.first { index -> videos.all { monochrome in index[it.id].orEmpty().tokens(PredictedTagUse.EVIDENCE) } }
        } ?: pictures.tagger.library.value
        val framed = videos.count { monochrome in stored[it.id].orEmpty().tokens(PredictedTagUse.EVIDENCE) }
        check(framed == videos.size) { "monochrome on $framed of ${videos.size} videos" }
        val index = pictures.tagger.library.first { index -> library.all { index[it.id] != null } }
        val expected = listOf("monochrome", "greyscale").map(::normalizeMatchToken)
        val (drawings, colour) = library.partition { post -> index[post.id].orEmpty().tokens(PredictedTagUse.EVIDENCE).keys.containsAll(expected) }
        check(drawings.size == COLOUR_FROM && colour.all { it.id.sourcePostId.removePrefix("vision-").toInt() >= COLOUR_FROM }) {
            "monochrome on ${drawings.size} of $FIXTURES"
        }
        val tagged = drawings.size
        return "finished=${progress.finished}/${progress.total} tagged=$tagged videosFromFrames=$framed ${forYou()} ${hidden()}"
    }

    private suspend fun sample(): String = buildList {
        for (file in VIDEOS) {
            val started = SystemClock.elapsedRealtime()
            val sample = context.videoPlaybackInfrastructure()
                .sampleFrames(videoUrl(file), SourceKey.DANBOORU.requestHeaders(), 6, 448, NetworkBudget(6L shl 20))
            val ms = SystemClock.elapsedRealtime() - started
            check(sample is FrameSample.Frames) { "$file sampled $sample" }
            val distinct = sample.frames.mapNotNull { frame ->
                IntArray(frame.width * frame.height).also { frame.getPixels(it, 0, frame.width, 0, 0, frame.width, frame.height) }
                    .let { PerceptualHash.ofArgb(it, frame.width, frame.height) }
            }.fold(emptyList<Long>()) { kept, hash -> if (kept.any { isSamePicture(hash, it) }) kept else kept + hash }.size
            check(distinct >= MIN_DISTINCT_FRAMES) { "$file gave $distinct distinct frames" }
            add("$file=${sample.frames.size}frames/${distinct}distinct/${ms}ms")
        }
    }.joinToString(" ")

    private suspend fun likeness(): String {
        context.deleteDatabase(LIKENESS_DATABASE)
        return try {
            measureLikeness()
        } finally {
            context.deleteDatabase(LIKENESS_DATABASE)
        }
    }

    private suspend fun measureLikeness(): String {
        val random = java.util.Random(LIKENESS_POSTS.toLong())
        val posts = List(LIKENESS_POSTS) { fixturePost("likeness-$it", it % FIXTURES) }
        TheoriaRoomDatabase.create(context, LIKENESS_DATABASE).closing { database ->
            val codices = RoomCodexLikesRepository(database).apply { ensureCodex(LIKENESS_CODEX, "Likeness") }
            val signatures = RoomVisualSignatureRepository(database)
            posts.chunked(LIKENESS_CHUNK).forEach { chunk ->
                codices.addItems(LIKENESS_CODEX, chunk)
                signatures.putHashes(chunk.associate { it.id to random.nextLong() })
            }
            withContext(Dispatchers.IO) { storeVectors(database, posts, random) }
        }
        val cold = ArrayList<Long>()
        val warm = ArrayList<Long>()
        repeat(LIKENESS_OPENS) {
            TheoriaRoomDatabase.create(context, LIKENESS_DATABASE).closing { database ->
                val engine = LibraryLikeness(
                    RoomVisualSignatureRepository(database), MutableStateFlow(true), MutableStateFlow(0L), { LIKENESS_MODEL }, { null }, { PictureResult.Unreachable },
                    { LibraryScope("likeness", setOf(LIKENESS_CODEX)) },
                )
                repeat(LIKENESS_WARM_RUNS + 1) { run ->
                    val started = SystemClock.elapsedRealtime()
                    val found = engine.similar(posts[run], LibraryScope("likeness", setOf(LIKENESS_CODEX)), LIKENESS_LIMIT, analyse = false)
                    (if (run == 0) cold else warm) += SystemClock.elapsedRealtime() - started
                    check((found as? LikenessSearch.Found)?.matches?.size == LIKENESS_LIMIT) { "similar gave $found" }
                }
            }
        }
        return "posts=$LIKENESS_POSTS cold=${cold.percentiles()} warm=${warm.percentiles()}"
    }

    private suspend fun descriptionUnpublished(): String {
        val store = pictures.descriptionModel
        check(store.states.value == ModelState.Absent) { "expected Absent, was ${store.states.value}" }
        store.download()
        val state = store.states.first { it == ModelState.Ready || it is ModelState.Failed }
        check(state == ModelState.Failed(ModelFailure.MISSING)) { "unpublished download ended $state" }
        check(store.files.none { it.exists() }) { "files left after a 404" }
        return "state=$state"
    }

    private suspend fun descriptionAbsent(): String {
        delay(IDLE_WAIT_MS)
        check(pictures.descriptionModel.states.value == ModelState.Absent) { "was ${pictures.descriptionModel.states.value}" }
        return "state=Absent"
    }

    private suspend fun descriptionDownload(): String {
        val store = pictures.descriptionModel
        check(store.states.value == ModelState.Absent) { "expected Absent, was ${store.states.value}" }
        val started = SystemClock.elapsedRealtime()
        store.download()
        val state = store.states.first { it == ModelState.Ready || it is ModelState.Failed }
        check(state == ModelState.Ready) { "download ended $state" }
        check(store.files.sumOf { it.length() } == store.totalBytes)
        return "bytes=${store.totalBytes} ms=${SystemClock.elapsedRealtime() - started}"
    }

    private suspend fun descriptions(): String {
        val wanted = FIXTURES + videos.size
        val progress = withTimeout(PHASE_TIMEOUT_MS / 2) { pictures.descriptionProgress.first { it.searchable + it.unanalysable >= wanted } }
        val scope = libraryScope(activeProfile(), container.data.codexRepository)
        val colourful = rankedIds("colorful shapes", scope)
        val drawn = rankedIds("black and white line drawing", scope)
        check(colourful.take(SHOWN_CHECKED).all(::isColour)) { "colorful shapes ranked $colourful" }
        check(drawn.take(SHOWN_CHECKED).none(::isColour)) { "line drawing ranked $drawn" }
        return "searchable=${progress.searchable}/${progress.total} colorful=${colourful.take(SHOWN_CHECKED)} drawing=${drawn.take(SHOWN_CHECKED)}"
    }

    private suspend fun rankedIds(phrase: String, scope: LibraryScope): List<String> {
        val ranked = pictures.descriptionSearch.rank(phrase, scope)
        check(ranked is PhraseRank.Ranked) { "$phrase gave $ranked" }
        return ranked.scores.entries.sortedByDescending { it.value }.map { it.key.sourcePostId }
    }

    private fun isColour(id: String): Boolean = id.removePrefix("vision-").toIntOrNull()?.let { it >= COLOUR_FROM } ?: id.startsWith("vision-video")

    private suspend fun descriptionDelete(): String {
        val store = pictures.descriptionModel
        store.delete()
        check(store.states.value == ModelState.Absent && store.files.none { it.exists() }) { "files kept" }
        val progress = pictures.descriptionProgress.first()
        check(progress.searchable == 0 && progress.unanalysable == 0) { "after delete: $progress" }
        val ranked = pictures.descriptionSearch.rank("colorful shapes", libraryScope(activeProfile(), container.data.codexRepository))
        check(ranked == PhraseRank.Unavailable) { "after delete: $ranked" }
        return "searchable=${progress.searchable} total=${progress.total}"
    }

    private suspend fun phraseLatency(): String {
        check(pictures.descriptionModel.states.value == ModelState.Ready) { "description model not ready" }
        context.deleteDatabase(PHRASE_DATABASE)
        var previous: DiagnosticSink? = null
        previous = Diagnostics.install { area, message, error ->
            Log.w(TAG, "$area: $message", error)
            previous?.record(area, message, error)
        }
        return try {
            measurePhrases()
        } finally {
            Diagnostics.install(previous ?: DiagnosticSink { _, _, _ -> })
            context.deleteDatabase(PHRASE_DATABASE)
        }
    }

    private suspend fun measurePhrases(): String {
        val random = java.util.Random(LIKENESS_POSTS.toLong())
        val model = pictures.descriptionModel.id
        val posts = List(LIKENESS_POSTS) { fixturePost("phrase-$it", it % FIXTURES) }
        val scope = LibraryScope("phrase", setOf(PHRASE_CODEX))
        TheoriaRoomDatabase.create(context, PHRASE_DATABASE).closing { database ->
            val codices = RoomCodexLikesRepository(database).apply { ensureCodex(PHRASE_CODEX, "Phrases") }
            posts.chunked(LIKENESS_CHUNK).forEach { chunk -> codices.addItems(PHRASE_CODEX, chunk) }
            withContext(Dispatchers.IO) { storeDescriptions(database, posts, model, random) }
        }
        val tags = phraseTags(posts, random)
        val timings = mapOf("cold" to ArrayList<Long>(), "warm" to ArrayList(), "scoring" to ArrayList())
        repeat(LIKENESS_OPENS) { open ->
            TheoriaRoomDatabase.create(context, PHRASE_DATABASE).closing { database ->
                val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val fixed = FloatArray(PHRASE_DIMENSIONS) { random.nextGaussian().toFloat() }
                val searches = mapOf(
                    "model" to LibraryDescriptionSearch(pictures.descriptionModel, RoomDescriptionVectorRepository(database), { tags }, holderScope),
                    "scoring" to LibraryDescriptionSearch(pictures.descriptionModel, RoomDescriptionVectorRepository(database), { tags }, holderScope, openModel = { _, _ -> FixedPhrase(fixed) }),
                )
                try {
                    repeat(PHRASES.size) { run ->
                        val phrase = PHRASES[(run + open) % PHRASES.size]
                        searches.forEach { (kind, search) ->
                            val started = SystemClock.elapsedRealtime()
                            val ranked = search.rank(phrase, scope)
                            val ms = SystemClock.elapsedRealtime() - started
                            check(ranked is PhraseRank.Ranked && ranked.notSearched == 0) { "$phrase gave $ranked" }
                            timings.getValue(if (kind == "scoring") "scoring" else if (run == 0) "cold" else "warm") += ms
                        }
                    }
                } finally {
                    searches.values.forEach { it.release() }
                    holderScope.cancel()
                }
            }
        }
        return "posts=$LIKENESS_POSTS " + timings.entries.joinToString(" ") { (kind, ms) -> "$kind=${ms.percentiles()}" }
    }

    private suspend fun similar(): String {
        val likeness = pictures.likeness
        check(likeness.ready.value) { "model not ready" }
        val model = pictures.tagger.modelId
        val signatures = container.data.visualSignatures as LibrarySignatures
        val seed = library.first()
        container.data.codexRepository.ensureCodex(twinCodexId(), "Vision acceptance twin")
        container.data.codexRepository.addItems(twinCodexId(), listOf(twin))
        pictures.indexLibrary()
        val stored = checkNotNull(withTimeoutOrNull(IDLE_WAIT_MS) {
            var found: Pair<StoredSignature, StoredSignature>? = null
            while (found == null) {
                val mine = signatures.signature(seed.id, model)
                val theirs = signatures.signature(twin.id, model)
                if (mine?.hash != null && mine.embedding != null && theirs?.hash != null && theirs.embedding != null) found = mine to theirs
                else delay(POLL_MS)
            }
            found
        }) { "seed or twin not indexed" }.first
        val both = likeness.copies(stored.hash, stored.embedding, model)
        val sameFirst = both.take(2)
        check(sameFirst.map { it.postId }.toSet() == setOf(seed.id, twin.id) && sameFirst.all { it.kind == CopyKind.SamePicture }) { "copies $both" }
        check(likeness.copies(stored.hash, null, null).map { it.postId }.containsAll(listOf(seed.id, twin.id))) { "hash-only copies" }
        val byLook = likeness.copies(null, stored.embedding, model)
        check(byLook.any { it.postId == twin.id && it.kind == CopyKind.NearCopy }) { "vector-only copies $byLook" }
        val found = likeness.similar(seed, libraryScope(activeProfile(), container.data.codexRepository), LIKENESS_SHOWN, analyse = false)
        val matches = (found as? LikenessSearch.Found)?.matches ?: error("similar $found")
        check(matches.isNotEmpty() && matches.none { it.postId == seed.id || it.postId == twin.id }) { "similar $matches" }
        val candidates = likeness.copyCandidates(activeProfile(), twinCodexId(), setOf(codexId()))[codexId()].orEmpty()
        check(twin.id in candidates) { "candidates $candidates" }
        val save = likeness.saveLikeness(listOf(seed), analyse = false, setOf(codexId(), twinCodexId()))
        check((save[twinCodexId()]?.firstOrNull() ?: 0f) >= NEAR_COPY_LIKENESS) { "save $save" }
        return "copies=${both.size} nearByLook=${byLook.count { it.kind == CopyKind.NearCopy }} similar=${matches.size} " +
            "top=${"%.3f".format(java.util.Locale.ROOT, matches.first().likeness)} candidates=${candidates.size}"
    }

    private suspend fun forYou(): String {
        val inputs = container.features.tagAffinity.latest.first { it.pictures.kept >= FIXTURES }
        val token = normalizeMatchToken("monochrome")
        check(token in inputs.pictures.candidates) { "candidates ${inputs.pictures.candidates.size}" }
        val affinity = inputs.pictureAffinity(SourceKey.DANBOORU, token, token)
        check(affinity.score > 0.0) { "affinity $affinity" }
        val interests = ForYouInterests.prepare(
            SourceKey.DANBOORU, emptyList(), inputs, pictureCandidates = inputs.pictures.candidates.associateWith { it },
        ).pick()
        check(interests.any { token in it.tags }) { "interests $interests" }
        return "candidates=${inputs.pictures.candidates.size} score=${"%.2f".format(java.util.Locale.ROOT, affinity.score)} lanes=${interests.size}"
    }

    private suspend fun hidden(): String {
        check(untagged.canonicalTags.isEmpty() && untagged.rawTags.isEmpty())
        val rules = HideRules(mapOf(SourceKey.DANBOORU to setOf(normalizeMatchToken("no_humans"))))
        check(!untagged.hiddenBy(rules)) { "hidden without the tagger" }
        check(pictures.tagger.look(untagged) is PictureLook.Seen) { "picture not seen" }
        val predicted = pictures.tagger.known(untagged.id).orEmpty()
        check(untagged.hiddenBy(rules, pictures.tagger)) { "not hidden; ${predicted.size} predictions" }
        check(pictures.tagger.look(wellTagged) is PictureLook.Seen) { "well-tagged picture not seen" }
        check(!wellTagged.hiddenBy(rules, pictures.tagger)) { "a well-tagged post was hidden by its picture" }
        return "hiddenPredictions=${predicted.size} wellTaggedKept=true"
    }

    private suspend fun delete(): String {
        pictures.model.delete()
        check(pictures.model.states.value == ModelState.Absent)
        check(pictures.model.files.none { it.exists() })
        checkNotNull(withTimeoutOrNull(IDLE_WAIT_MS) { pictures.tagger.library.first { it == PredictedTagIndex.Empty } }) { "index kept" }
        val progress = pictures.progress.first()
        check(progress.tagged == 0) { "after delete: $progress" }
        check(container.data.codexRepository.deleteCodex(codexId()))
        container.data.codexRepository.deleteCodex(twinCodexId())
        return "tagged=${progress.tagged}"
    }

    private suspend fun activeProfile(): String = container.data.settingsRepository.observeSettings().first().activeProfileId

    private suspend fun codexId(): String = ProfileLibraryIds.codex(activeProfile(), "vision-acceptance")

    private suspend fun twinCodexId(): String = ProfileLibraryIds.codex(activeProfile(), "vision-acceptance-twin")
}

internal inline fun <T> TheoriaRoomDatabase.closing(block: (TheoriaRoomDatabase) -> T): T = try {
    block(this)
} finally {
    close()
}

internal fun storeVectors(database: TheoriaRoomDatabase, posts: List<Post>, random: java.util.Random) {
    val writable = database.openHelper.writableDatabase
    writable.beginTransaction()
    try {
        writable.compileStatement("UPDATE post_visual_signatures SET model_id = ?, embedding = ? WHERE source = ? AND source_post_id = ?").use { update ->
            posts.forEach { post ->
                update.bindString(1, LIKENESS_MODEL)
                update.bindBlob(2, PictureEmbedding.encode(FloatArray(EMBEDDING_SIZE) { random.nextGaussian().toFloat() }))
                update.bindString(3, post.id.source.id)
                update.bindString(4, post.id.sourcePostId)
                update.executeUpdateDelete()
            }
        }
        writable.setTransactionSuccessful()
    } finally {
        writable.endTransaction()
    }
}

private fun storeDescriptions(database: TheoriaRoomDatabase, posts: List<Post>, model: String, random: java.util.Random) {
    val writable = database.openHelper.writableDatabase
    writable.beginTransaction()
    try {
        writable.compileStatement(
            "INSERT INTO post_description_vectors (source, source_post_id, model_id, embedding, indexed_at_epoch_ms) VALUES (?, ?, ?, ?, 0)",
        ).use { insert ->
            posts.forEach { post ->
                insert.bindString(1, post.id.source.id)
                insert.bindString(2, post.id.sourcePostId)
                insert.bindString(3, model)
                insert.bindBlob(4, PictureEmbedding.encode(FloatArray(PHRASE_DIMENSIONS) { random.nextGaussian().toFloat() }))
                insert.executeInsert()
            }
        }
        writable.setTransactionSuccessful()
    } finally {
        writable.endTransaction()
    }
}

private class FixedPhrase(private val vector: FloatArray) : ClipTextModel {
    override fun embed(phrase: String): FloatArray = vector
    override fun close() = Unit
}

private fun phraseTags(posts: List<Post>, random: java.util.Random): PredictedTagIndex {
    val vocabulary = PHRASE_WORDS + List(PHRASE_VOCABULARY) { "tag_$it" }
    val byPost = posts.associate { post ->
        post.id to List(PHRASE_TAGS_PER_POST) {
            PredictedTag(vocabulary[random.nextInt(vocabulary.size)], 0.35f + random.nextFloat() * 0.65f, PredictedTag.Kind.GENERAL)
        }
    }
    return PredictedTagIndex(byPost, vocabulary.associate { normalizeMatchToken(it) to 0.001 })
}

internal fun List<Long>.percentiles(): String = sorted().let { "p50=${it[(it.size - 1) / 2]}ms/p90=${it[(it.size - 1) * 9 / 10]}ms" }

private fun videoUrl(file: String) = "${BuildConfig.VISION_MODEL_BASE_URL}fixtures/$file"

private fun videoPost(file: String): Post {
    val video = ImageRef(videoUrl(file), null, if (file.endsWith(".webm")) "video/webm" else "video/mp4")
    return fixturePost("vision-$file", COLOUR_FROM).copy(full = video, media = listOf(video))
}

internal fun fixturePost(id: String, picture: Int): Post {
    val image = ImageRef("${BuildConfig.VISION_MODEL_BASE_URL}fixtures/fixture-%02d.png".format(java.util.Locale.ROOT, picture), null, "image/png")
    return Post(
        id = PostId(SourceKey.DANBOORU, id),
        preview = image,
        full = image,
        media = listOf(image),
        pageUrl = "https://example.test/$id",
        width = 360,
        height = 360,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}

internal const val FIXTURES = 24
private val WELL_TAGGED_TAGS = listOf(
    "1girl", "solo", "long_hair", "smile", "looking_at_viewer", "monochrome", "greyscale", "lineart", "white_background",
    "simple_background", "sketch",
)
private const val COLOUR_FROM = 18
private val VIDEOS = listOf("video-start.mp4", "video-tail.mp4", "video.webm")
private const val TAG = "TheoriaVision"
private const val PHASE_TIMEOUT_MS = 300_000L
private const val IDLE_WAIT_MS = 10_000L

private const val MIN_DISTINCT_FRAMES = 4

private const val LIKENESS_DATABASE = "likeness-acceptance.db"
private const val LIKENESS_CODEX = "likeness-acceptance"
internal const val LIKENESS_MODEL = "likeness-acceptance-model"
private const val LIKENESS_POSTS = 20_000
private const val LIKENESS_CHUNK = 1_000
private const val LIKENESS_OPENS = 5
private const val LIKENESS_WARM_RUNS = 4
private const val LIKENESS_LIMIT = 120
private const val LIKENESS_SHOWN = 10
private const val POLL_MS = 250L
private const val EMBEDDING_SIZE = 768

private const val SHOWN_CHECKED = 6
private const val PHRASE_DATABASE = "phrase-acceptance.db"
private const val PHRASE_CODEX = "phrase-acceptance"
private const val PHRASE_DIMENSIONS = 512
private const val PHRASE_VOCABULARY = 10_000
private const val PHRASE_TAGS_PER_POST = 20
private val PHRASE_WORDS = listOf("umbrella", "rain", "cat", "sofa", "sword", "holding_sword", "red_dress", "night", "city", "street")
private val PHRASES = listOf(
    "umbrella in the rain", "a cat sleeping on a sofa", "night city street", "girl holding a sword", "red dress",
)

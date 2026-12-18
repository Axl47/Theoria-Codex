package com.theoriacodex.app.vision

import android.content.Context
import android.os.PowerManager
import android.os.Trace
import com.theoriacodex.app.BuildConfig
import android.graphics.Bitmap
import com.theoriacodex.app.media.LibraryPictureBackfill
import com.theoriacodex.app.media.PostMotion
import com.theoriacodex.app.media.awaitsVideoStream
import com.theoriacodex.app.media.loadLocalStill
import com.theoriacodex.app.media.loadPreviewStill
import com.theoriacodex.app.media.offlineStillFile
import com.theoriacodex.app.media.postMotion
import com.theoriacodex.app.media.postStillImageCandidate
import com.theoriacodex.app.viewer.FrameSample
import com.theoriacodex.app.viewer.NetworkBudget
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.frameSample
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.LibrarySignatures
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.VisionProgress
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

class AppPictures(
    val model: VisualModelStore,
    val tagger: PictureTagger,
    private val hashes: LibraryPictureBackfill,
    private val stills: StillDrain,
    val tags: LibraryVisionBackfill,
    val likeness: PictureLikeness,
    val progress: Flow<VisionProgress>,
    val libraryChanges: Flow<Unit>,
    val descriptionModel: VisualModelStore,
    val descriptions: DescriptionIndex,
    val descriptionProgress: Flow<DescriptionProgress>,
    val descriptionSearch: LibraryDescriptionSearch,
    private val resting: suspend (Long) -> Long?,
) {
    suspend fun indexLibrary(): Boolean {
        val held = hashes.drain()
        val tagsLeft = try {
            stills.drain(tagger)
        } finally {
            withContext(NonCancellable) { tagger.release() }
        }
        val descriptionsLeft = try {
            stills.drain(descriptions)
        } finally {
            withContext(NonCancellable) { descriptions.release() }
        }
        return tagsLeft || descriptionsLeft || held
    }

    suspend fun readFrames(): Boolean = tags.drainFrames()

    suspend fun previewRetryWait(restingAtEpochMs: Long): Long? = resting(restingAtEpochMs)

    suspend fun releaseModels() {
        tagger.release()
        descriptions.release()
        descriptionSearch.release()
    }
}

fun <S> appPictures(
    context: Context,
    client: OkHttpClient,
    signatures: S,
    vectors: DescriptionVectorRepository,
    hashes: LibraryPictureBackfill,
    ugoira: PixivUgoiraClient,
    offlineCopy: suspend (PostId) -> Post?,
    resolvePost: suspend (PostId) -> Post?,
    reachable: (Post) -> Boolean,
    motionReachable: (Post) -> Boolean,
    libraryScope: suspend () -> LibraryScope,
    scope: CoroutineScope,
): AppPictures where S : VisualSignatureRepository, S : LibrarySignatures {
    val app = context.applicationContext
    lateinit var tagger: PictureTagger
    val model = VisualModelStore(
        VisualModelSpec.wdVitTaggerV3(BuildConfig.VISION_MODEL_BASE_URL), File(app.noBackupFilesDir, "models"), client, scope,
    ) { tagger.forget() }
    val pictures = AppPictureSource(app, ugoira, offlineCopy, resolvePost)
    tagger = PictureTagger(model, signatures, pictures, scope)
    val power = app.getSystemService(PowerManager::class.java)
    val hot = { power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE }
    val tags = LibraryVisionBackfill(tagger, signatures, hot, motionReachable)
    val revision = signatureRevision(signatures.observeVisionChanges(), scope)
    val likeness = LibraryLikeness(signatures, tagger.ready, revision, { tagger.modelId }, tagger::remembered, { tagger.analyze(it) }, libraryScope)
    lateinit var descriptions: DescriptionIndex
    lateinit var descriptionSearch: LibraryDescriptionSearch
    val descriptionModel = VisualModelStore(
        VisualModelSpec.clipB32Description(BuildConfig.DESCRIPTION_MODEL_BASE_URL), File(app.noBackupFilesDir, "models-description"), client, scope,
    ) {
        descriptionSearch.release()
        descriptions.forget()
    }
    descriptions = DescriptionIndex(descriptionModel, vectors, pictures, scope, signatures::failPreviews)
    descriptionSearch = LibraryDescriptionSearch(descriptionModel, vectors, tagger::loadedLibrary, scope)
    scope.launch {
        runCatchingPreservingCancellation { tagger.reconcile() }.onFailure { Diagnostics.report("vision", "Old picture tags could not be removed", it) }
        runCatchingPreservingCancellation { descriptions.reconcile() }
            .onFailure { Diagnostics.report("vision", "Old description vectors could not be removed", it) }
    }
    return AppPictures(
        model, tagger, hashes, StillDrain(hot, reachable), tags, likeness, signatures.observeVisionProgress(model.id), signatures.observeLibraryChanges(),
        descriptionModel, descriptions, vectors.observeDescriptionProgress(descriptionModel.id), descriptionSearch,
        signatures::previewRetryWait,
    )
}

suspend fun activeLibraryScope(settings: SettingsRepository, codices: CodexRepository): LibraryScope =
    libraryScope(settings.observeSettings().first().activeProfileId, codices)

suspend fun libraryScope(profileId: String, codices: CodexRepository): LibraryScope =
    ProfileLibraryIds.libraryScope(profileId, codices.observeCodices().first().map { it.codexId })

private class AppPictureSource(
    private val context: Context,
    private val ugoira: PixivUgoiraClient,
    private val offlineCopy: suspend (PostId) -> Post?,
    private val resolvePost: suspend (PostId) -> Post?,
) : PictureSource {
    override fun hasStill(post: Post): Boolean = postStillImageCandidate(post) != null

    override suspend fun still(post: Post): Bitmap? =
        offlineStill(post) ?: postStillImageCandidate(post)?.let { loadPreviewStill(context, it, PICTURE_INPUT_PX) }

    private suspend fun offlineStill(post: Post): Bitmap? = runCatchingPreservingCancellation {
        offlineCopy(post.id)?.let(::offlineStillFile)?.let { loadLocalStill(context, it, PICTURE_INPUT_PX) }
    }.getOrNull()

    override fun plays(post: Post): Boolean = postMotion(post) != null || post.awaitsVideoStream

    override suspend fun frames(post: Post): PostFrames {
        val budget = NetworkBudget(MAX_POST_NETWORK_BYTES)
        val offline = runCatchingPreservingCancellation { offlineCopy(post.id) }.getOrNull()
        val motion = offline?.let(::postMotion) ?: postMotion(post) ?: return refreshed(post, budget)
        val sample = sample(motion, budget)
        return if (sample == FrameSample.Refused && motion is PostMotion.Video) refreshed(post, budget) else sample.asFrames()
    }

    private suspend fun refreshed(post: Post, budget: NetworkBudget): PostFrames {
        val fresh = runCatchingPreservingCancellation { resolvePost(post.id) }
            .getOrElse { return frameSample(emptyList(), it).asFrames() }
        val motion = fresh?.let(::postMotion) ?: return PostFrames.Unreadable
        return sample(motion, budget).asFrames()
    }

    private suspend fun sample(motion: PostMotion, budget: NetworkBudget): FrameSample = runCatchingPreservingCancellation {
        when (motion) {
            is PostMotion.Ugoira -> ugoira.sampleFrames(motion.postId.sourcePostId, FRAMES, PICTURE_INPUT_PX, budget)
            is PostMotion.Video ->
                context.videoPlaybackInfrastructure().sampleFrames(motion.location, motion.headers, FRAMES, PICTURE_INPUT_PX, budget)
        }
    }.getOrElse { frameSample(emptyList(), it) }

    private fun FrameSample.asFrames(): PostFrames = when (this) {
        is FrameSample.Frames -> PostFrames.Read(frames)
        FrameSample.Unreachable -> PostFrames.Unreachable
        FrameSample.Refused, FrameSample.Unreadable -> PostFrames.Unreadable
    }
}

private const val FRAMES = 6

private const val MAX_POST_NETWORK_BYTES = 6L * 1024 * 1024

fun PictureTags.tracingLooks(): PictureTags = TracedLooks(this)

private class TracedLooks(private val tags: PictureTags) : PictureTags by tags {
    private val cookies = AtomicInteger()

    override suspend fun look(post: Post): PictureLook {
        val cookie = cookies.incrementAndGet()
        Trace.beginAsyncSection(LOOK_SECTION, cookie)
        try {
            return tags.look(post)
        } finally {
            Trace.endAsyncSection(LOOK_SECTION, cookie)
        }
    }

    private companion object {
        const val LOOK_SECTION = "TheoriaPictureLook"
    }
}

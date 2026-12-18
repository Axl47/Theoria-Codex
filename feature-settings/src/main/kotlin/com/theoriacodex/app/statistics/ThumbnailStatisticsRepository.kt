package com.theoriacodex.app.statistics

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.SuccessResult
import com.theoriacodex.app.media.copyCachedMediaBytes
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.data.repository.CodexStatistics
import com.theoriacodex.data.repository.ProfileStatisticsSnapshot
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.data.repository.StatisticsThumbnailStore
import com.theoriacodex.data.repository.promotedStatisticsPostKeys
import com.theoriacodex.data.repository.statisticsPostPromotions
import com.theoriacodex.data.storage.AsynchronousStore
import com.theoriacodex.data.storage.whenOpened
import com.theoriacodex.data.repository.StatisticsPostPromotion
import com.theoriacodex.domain.model.Post
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ThumbnailStatisticsRepository(
    private val delegate: StatisticsRepository,
    scope: CoroutineScope,
    private val store: StatisticsThumbnailStore,
    private val opening: AsynchronousStore? = null,
    private val fetch: suspend (Post, File) -> Boolean,
) : StatisticsRepository by delegate {
    private val events = Channel<ThumbnailEvent>(Channel.UNLIMITED)
    private val thumbnails = MutableStateFlow<Map<String, String>>(emptyMap())

    init {
        scope.launch { readable(delegate.observeAllProfiles()).collect { events.send(ThumbnailEvent.Snapshot(it)) } }
        scope.launch {
            var codexStatistics: Map<String, List<Map<String, CodexStatistics>>>? = null
            var promotions = emptySet<StatisticsPostPromotion>()
            var promoted = emptySet<String>()
            var reconciled = false
            val available = linkedMapOf<String, Post>()
            for (event in events) {
                val retry = when (event) {
                    is ThumbnailEvent.Snapshot -> {
                        val nextCodexStatistics = event.profiles.mapValues { (_, profile) ->
                            listOf(profile.lifetime.codexStatistics) +
                                profile.years.toSortedMap().values.map { it.statistics.codexStatistics }
                        }
                        if (reconciled && nextCodexStatistics == codexStatistics) continue
                        codexStatistics = nextCodexStatistics
                        val next = statisticsPostPromotions(event.profiles)
                        val nextKeys = next.mapTo(linkedSetOf()) { it.postKey }
                        val retry = (next - promotions).mapTo(linkedSetOf()) { it.postKey }
                        val unchanged = reconciled && nextKeys == promoted && retry.isEmpty()
                        promotions = next
                        promoted = nextKeys
                        if (unchanged) continue
                        retry
                    }
                    is ThumbnailEvent.Available -> {
                        val key = statisticsPostKey(event.post.id)
                        available.remove(key)
                        available[key] = event.post
                        while (available.size > 128) available.remove(available.keys.first())
                        setOf(key).intersect(promoted)
                    }
                }
                if (event is ThumbnailEvent.Available && retry.isEmpty()) continue
                runCatchingPreservingCancellation {
                    thumbnails.value = store.reconcile(
                        promoted,
                        retry.mapNotNull { key ->
                            available[key]?.let { post -> key to suspend { file: File ->
                                withTimeoutOrNull(15_000L) { fetch(post, file) } ?: false
                            } }
                        }.toMap(),
                        currentPromoted = { promotedStatisticsPostKeys(delegate.observeAllProfiles().first()) },
                    )
                    reconciled = true
                }
            }
        }
    }

    override fun observeLifetime(profileId: String) = combine(readable(delegate.observeLifetime(profileId)), thumbnails) { stats, paths ->
        stats.withRelevantThumbnails(paths)
    }

    override fun observeYear(profileId: String, year: Int) =
        combine(readable(delegate.observeYear(profileId, year)), thumbnails) { yearly, paths ->
        yearly?.copy(statistics = yearly.statistics.withRelevantThumbnails(paths))
    }

    override fun observeAvailableYears(profileId: String) = readable(delegate.observeAvailableYears(profileId))

    private fun <T> readable(values: Flow<T>): Flow<T> = opening?.whenOpened(values) ?: values

    override fun observeAllProfiles() = combine(readable(delegate.observeAllProfiles()), thumbnails) { profiles, paths ->
        profiles.mapValues { (_, profile) ->
            profile.copy(
                lifetime = profile.lifetime.withRelevantThumbnails(paths),
                years = profile.years.mapValues { (_, year) -> year.copy(statistics = year.statistics.withRelevantThumbnails(paths)) },
            )
        }
    }

    private fun com.theoriacodex.data.repository.LifetimeStatistics.withRelevantThumbnails(
        paths: Map<String, String>,
    ): com.theoriacodex.data.repository.LifetimeStatistics {
        if (paths.isEmpty() || codexStatistics.isEmpty()) return copy(thumbnails = emptyMap())
        val keys = codexStatistics.values.flatMapTo(hashSetOf()) { it.posts.keys }
        return copy(thumbnails = paths.filterKeys(keys::contains))
    }

    override suspend fun recordPostAvailable(post: Post) {
        events.send(ThumbnailEvent.Available(post))
    }

    override suspend fun deleteProfileStatistics(profileId: String) {
        delegate.deleteProfileStatistics(profileId)
        thumbnails.value = store.pruneUnpromoted { promotedStatisticsPostKeys(delegate.observeAllProfiles().first()) }
    }
}

private sealed interface ThumbnailEvent {
    data class Snapshot(val profiles: Map<String, ProfileStatisticsSnapshot>) : ThumbnailEvent
    data class Available(val post: Post) : ThumbnailEvent
}

suspend fun fetchStatisticsThumbnail(context: Context, post: Post, destination: File): Boolean {
    val local = post.preview.localPath?.let(::File)?.takeIf(File::isFile)
    if (local != null) {
        local.copyTo(destination, overwrite = true)
        return true
    }
    val url = post.preview.url ?: return false
    if (copyCachedMediaBytes(context, post.id.source, url, destination)) return true
    val request = MediaRequestFactory.imageRequest(
        context, url, post.id.source, crossfade = false, staticAnimatedWebPFrame = true,
        targetWidthPx = 320, targetHeightPx = 320,
    )
    val result = context.imageLoader.execute(request) as? SuccessResult ?: return false
    return destination.outputStream().use { output ->
        result.drawable.toBitmap().compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, output)
    }
}

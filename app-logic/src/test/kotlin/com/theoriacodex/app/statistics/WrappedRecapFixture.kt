package com.theoriacodex.app.statistics

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.SeriesYearActivity
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.time.LocalDate
import java.time.ZoneOffset

internal const val YEAR = 2026
internal const val PROFILE = "profile-main"
internal const val LIKES_CODEX = "system_likes_codex"

internal fun at(month: Int, day: Int, seconds: Long = 0L, year: Int = YEAR): Long =
    LocalDate.of(year, month, day).atTime(12, 0).plusSeconds(seconds).toInstant(ZoneOffset.UTC).toEpochMilli()

internal fun still(id: String, source: SourceKey = SourceKey.GELBOORU, tags: List<String> = emptyList()): Post =
    post(id, source, ImageRef("https://x.test/$id.jpg", null, "image/jpeg"), tags)

internal fun post(id: String, source: SourceKey, full: ImageRef?, tags: List<String> = emptyList()): Post = Post(
    id = PostId(source, id),
    preview = ImageRef("https://x.test/$id-preview.jpg", null, "image/jpeg"),
    full = full,
    media = listOfNotNull(full),
    pageUrl = null,
    width = null,
    height = null,
    canonicalTags = tags,
    rawTags = tags,
    authorName = null,
    createdAtEpochMs = null,
)

internal fun Post.byArtist(name: String): Post = copy(creatorProfiles = listOf(CreatorProfile(id.source, name)))

internal fun Post.withArtistTerm(name: String): Post = copy(taxonomy = taxonomy + PostTaxonomyTerm(name, SearchFacet.ARTIST))

internal fun codex(id: String, name: String = id, createdAt: Long = at(1, 1)): Codex = Codex(id, name, createdAt)

internal fun item(codexId: String, post: Post, savedAt: Long): CodexItem = CodexItem(codexId, post.id, savedAt)

internal fun like(post: Post, at: Long): LikedPost = LikedPost(PROFILE, post.id, at, emptyList())

internal fun seriesActivity(
    source: String,
    address: String,
    title: String,
    genres: List<String>,
    readAt: List<Long>,
    lengthMs: Long? = null,
): SeriesYearActivity {
    val id = SeriesId(SourceKey.parseOrThrow(source), address)
    return SeriesYearActivity(
        StoredSeries(Series(id, title, coverUrl = "https://cover.test$address.jpg", genres = genres)),
        readAt.mapIndexed { index, time ->
            StoredSeriesEntry(SeriesEntry("$address/$index", "Entry $index"), index, 0L, read = true, length = lengthMs, lastReadAtEpochMs = time)
        },
    )
}

internal class WrappedInputs(
    var codices: List<Codex> = listOf(codex("c1", "Main")),
    var items: List<CodexItem> = emptyList(),
    var posts: List<Post> = emptyList(),
    var likes: List<LikedPost> = emptyList(),
    var series: List<SeriesYearActivity> = emptyList(),
    var statistics: LifetimeStatistics = LifetimeStatistics(),
    var affinity: TagAffinityInputs = TagAffinityInputs.Empty,
    var isPrimary: Boolean = true,
    var firstDated: LocalDate? = null,
    var undated: Boolean = false,
) {
    fun save(codexId: String, vararg saves: Pair<Post, Long>) {
        posts = (posts + saves.map { it.first }).distinctBy(Post::id)
        items = items + saves.map { (post, time) -> item(codexId, post, time) }
    }

    fun build(): WrappedRecap = WrappedRecapProjection.build(
        profileId = PROFILE,
        profileName = "Main",
        isPrimaryProfile = isPrimary,
        year = YEAR,
        statistics = statistics,
        firstDatedActivity = firstDated,
        hasUndatedLegacyActivity = undated,
        codices = codices,
        codexItems = items,
        postsById = posts.associateBy(Post::id),
        likesInYear = likes,
        seriesActivityInYear = series,
        lifetimeTagAffinity = affinity,
        zoneId = ZoneOffset.UTC,
    )
}

internal inline fun <reified T : WrappedSlide> WrappedRecap.slide(): T? = slides.filterIsInstance<T>().singleOrNull()

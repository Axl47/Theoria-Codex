package com.theoriacodex.app.statistics

import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesKind
import java.time.LocalDate
import java.time.Month

data class WrappedRecap(
    val profileId: String,
    val profileName: String,
    val year: Int,
    val slides: List<WrappedSlide>,
)

sealed interface WrappedSlide {
    data class Cover(
        val year: Int,
        val profileName: String,
        val stillCoverPosts: List<Post>,
        val firstActiveDate: LocalDate?,
        val lastActiveDate: LocalDate?,
        val savedPostCount: Int,
    ) : WrappedSlide

    data class Time(
        val totalForegroundMs: Long,
        val appOpenCount: Long,
        val browsingMs: Long,
        val watchingMs: Long,
        val codexMs: Long,
        val readingMs: Long,
        val animeMs: Long,
        val watchedPostCount: Long,
        val searchCount: Long,
        val coverage: WrappedCoverage,
    ) : WrappedSlide

    data class ArchivingRhythm(
        val savedPostCount: Int,
        val likedPostCount: Int,
        val codicesCreated: Int,
        val bookends: WrappedBookends?,
        val monthlySaves: List<Int>,
        val busiestMonth: Month?,
        val busiestDay: WrappedDayCount?,
        val longestStreak: WrappedStreak?,
        val streakFromPartialDailyHistory: Boolean,
    ) : WrappedSlide

    data class MediaMix(
        val formats: List<WrappedFormatShare>,
        val totalGalleryPages: Int,
    ) : WrappedSlide

    data class TopCodex(
        val top: WrappedCodexHighlight,
        val runnersUp: List<WrappedCodexHighlight>,
    ) : WrappedSlide

    data class MostRevisited(val posts: List<WrappedRevisitedPost>) : WrappedSlide

    data class Sources(
        val watchedSources: List<WrappedSourceCount>,
        val savedSources: List<WrappedSourceCount>,
        val topPostsBySource: List<WrappedSourceHighlight>,
    ) : WrappedSlide

    data class Tags(
        val distinctiveTags: List<WrappedTag>,
        val topCreator: WrappedCreator?,
        val quarters: List<WrappedQuarterTag>,
    ) : WrappedSlide

    data class SeriesHistory(
        val kind: SeriesKind,
        val entriesRead: Int,
        val seriesCount: Int,
        val hero: WrappedSeriesHighlight,
        val runnersUp: List<WrappedSeriesHighlight>,
        val topGenres: List<String>,
        val timeMs: Long?,
        val estimatedTimeMs: Long? = null,
        val sharedAcrossProfiles: Boolean,
    ) : WrappedSlide

    data class Summary(
        val year: Int,
        val profileName: String,
        val artPosts: List<Post>,
        val savedPostCount: Int,
        val likedPostCount: Int,
        val totalForegroundMs: Long,
        val watchedPostCount: Long,
        val chaptersRead: Int,
        val episodesWatched: Int,
        val topCodexName: String?,
        val topTags: List<String>,
        val topCreator: String?,
        val topSource: SourceKey?,
    ) : WrappedSlide
}

sealed interface WrappedCoverage {
    data object FullYear : WrappedCoverage
    data object PartialYear : WrappedCoverage
    data class Since(val date: LocalDate) : WrappedCoverage
}

data class WrappedFeaturedPost(
    val key: String,
    val post: Post?,
    val fallbackThumbnailPath: String?,
    val label: String?,
)

data class WrappedDayCount(val date: LocalDate, val count: Int)

data class WrappedStreak(val start: LocalDate, val end: LocalDate, val days: Int)

data class WrappedBookends(
    val first: WrappedFeaturedPost,
    val firstSavedOn: LocalDate,
    val latest: WrappedFeaturedPost,
    val latestSavedOn: LocalDate,
)

data class WrappedFormatShare(
    val format: PostFormat,
    val count: Int,
    val percentage: Int,
    val topPost: WrappedFeaturedPost,
)

data class WrappedCodexHighlight(
    val codexId: String,
    val name: String,
    val watchingMs: Long,
    val opens: Long,
    val entries: Long,
    val savedInYear: Int,
    val coverPosts: List<Post>,
)

data class WrappedRevisitedPost(
    val featured: WrappedFeaturedPost,
    val opens: Long,
    val viewingMs: Long,
)

data class WrappedTag(val tag: String, val source: SourceKey, val postCount: Int)

data class WrappedCreator(
    val name: String,
    val postCount: Int,
    val source: SourceKey? = null,
    val profile: CreatorProfile? = null,
)

data class WrappedSourceCount(val source: SourceKey, val count: Long, val percentage: Int)

data class WrappedSourceHighlight(
    val source: SourceKey,
    val topPost: WrappedFeaturedPost,
    val savedCount: Int,
    val watchedCount: Long,
)

data class WrappedQuarterTag(val quarter: Int, val tag: String, val postCount: Int)

data class WrappedSeriesHighlight(val series: Series, val entriesRead: Int)

sealed interface WrappedEntryPlacement {
    data class SeasonalTop(val featuredYear: Int, val availableYears: List<Int>) : WrappedEntryPlacement
    data class QuietBottom(val availableYears: List<Int>) : WrappedEntryPlacement
    data object Hidden : WrappedEntryPlacement
}

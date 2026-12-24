package com.theoriacodex.app.fixtures.series

import android.graphics.Color
import java.util.concurrent.atomic.AtomicInteger
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.Deferred

object FixtureSeries {
    const val TITLE = "Fixture Saga"
    const val TAG = "fixture_saga"
    const val ANIME_TITLE = "Fixture Tales"
    const val EPISODE_NAME = "Episode 1"

    val MANGA_SOURCE: SourceKey = SeriesKind.MANGA.extensionSourceKey(9_001)
    val ANIME_SOURCE: SourceKey = SeriesKind.ANIME.extensionSourceKey(9_002)

    val manga = Series(SeriesId(MANGA_SOURCE, "/fixture-saga"), TITLE, language = "en", genres = listOf("Fixture"))
    val anime = Series(SeriesId(ANIME_SOURCE, "/fixture-tales"), ANIME_TITLE, language = "en", genres = listOf("Fixture"))

    class Chapter(val number: Int, val group: String, val pages: Int) {
        val name = "Chapter $number"
        val address = "/fixture-saga/chapter-$number-${group.lowercase().replace(' ', '-')}"
        val entry = SeriesEntry(address, name, number.toFloat(), group, uploadedAtEpochMs = 1_000_000L * number)
    }

    val chapters = listOf(
        Chapter(5, "Group A", pages = 1),
        Chapter(4, "Group A", pages = 5),
        Chapter(2, "Group B", pages = 3),
        Chapter(2, "Group A", pages = 3),
        Chapter(1, "Group A", pages = 4),
    )

    val episode = SeriesEntry("/fixture-tales/episode-1", EPISODE_NAME, 1f)

    val seasonEpisodes = listOf(2, 1).map { season ->
        SeriesEntry("/fixture-tales/season-$season\n${episode.address}", EPISODE_NAME, 1f, season = "Season $season")
    }

    @Volatile var animeSourceDown = false

    @Volatile var episodeLookup: Deferred<Unit>? = null

    val searches = AtomicInteger()

    @Volatile var animeInSeasons = false

    @Volatile var extraChapters = emptyList<SeriesEntry>()

    @Volatile var opensFail = false

    fun chapter(number: Int, group: String? = null): Chapter =
        chapters.first { it.number == number && (group == null || it.group == group) }

    internal val PAGE_COLORS = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.MAGENTA)

    internal fun pageUrl(chapter: Chapter, page: Int) = "fixture://pages${chapter.address}/$page"

    internal fun pageColor(url: String): Int = PAGE_COLORS[url.substringAfterLast('/').toInt() % PAGE_COLORS.size]
}

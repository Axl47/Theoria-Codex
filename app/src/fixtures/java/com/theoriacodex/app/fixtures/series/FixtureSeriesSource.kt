package com.theoriacodex.app.fixtures.series

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import java.io.IOException

internal class FixtureSeriesSource(
    override val key: SourceKey,
    override val name: String,
    private val series: Series,
    private val entries: () -> List<SeriesEntry>,
    private val mediaOf: suspend (SeriesEntry) -> EntryMedia,
) : SeriesSource {
    override val language = "en"

    override suspend fun popular(page: Int) = SeriesPage(listOf(series), hasNextPage = false)

    override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>): SeriesPage {
        FixtureSeries.searches.incrementAndGet()
        return SeriesPage(listOf(series).filter { it.title.contains(text, ignoreCase = true) }, hasNextPage = false)
    }

    override suspend fun details(series: Series) = series

    override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(entries())

    override suspend fun media(entry: SeriesEntry) = mediaOf(entry)
}

internal fun fixtureMangaSource() = FixtureSeriesSource(
    FixtureSeries.MANGA_SOURCE, "Fixture Manga", FixtureSeries.manga, { FixtureSeries.chapters.map { it.entry } + FixtureSeries.extraChapters },
) { entry ->
    val chapter = FixtureSeries.chapters.first { it.address == entry.address }
    EntryMedia.Pages(List(chapter.pages) { page -> ImageRef(FixtureSeries.pageUrl(chapter, page), localPath = null, mime = "image/png") })
}

internal fun fixtureAnimeSource(episodeUrl: String, subtitlesUrl: String) = FixtureSeriesSource(
    FixtureSeries.ANIME_SOURCE, "Fixture Anime", FixtureSeries.anime, { if (FixtureSeries.animeInSeasons) FixtureSeries.seasonEpisodes else listOf(FixtureSeries.episode) },
) {
    FixtureSeries.episodeLookup?.await()
    if (FixtureSeries.animeSourceDown) throw IOException("The fixture anime source is down")
    EntryMedia.Streams(listOf(MediaStream(episodeUrl, "Fixture", mime = "video/mp4", subtitles = listOf(MediaTrack(subtitlesUrl, "English")))))
}

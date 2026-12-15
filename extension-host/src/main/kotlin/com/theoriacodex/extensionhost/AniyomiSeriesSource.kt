package com.theoriacodex.extensionhost

import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.uniqueLabels
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.UnsupportedEntriesException
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.last
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response

class AniyomiSeriesSource internal constructor(
    private val source: AnimeSource,
    host: HostServices,
    limits: AniyomiStreams.Limits,
) : SeriesSource {
    constructor(source: AnimeSource, host: HostServices) : this(source, host, AniyomiStreams.Limits())

    override val key: SourceKey = AniyomiKind.sourceKey(source.id)
    private val calls = ExtensionCalls(source.name, host) { challenged -> host.onChallenged(key, challenged) }
    private val http = source as? AnimeHttpSource
    internal val streams = AniyomiStreams(source, key, host, calls, limits)

    internal val sourceImages: SourceImages? = http?.let(::AniyomiMedia)
    override val name: String get() = source.name
    override val language: String get() = source.lang

    private val listedAnime = recentlyListed<SAnime>()
    private val listedEpisodes = recentlyListed<SEpisode>()
    private val searches = FilterSearch(source::getFilterList) { it.nodes() }

    override suspend fun popular(page: Int): SeriesPage = listing { source.getPopularAnime(page) }

    override val supportsLatest: Boolean get() = source.supportsLatest

    override suspend fun latest(page: Int): SeriesPage = listing { source.getLatestUpdates(page) }

    override suspend fun filters(): List<SeriesFilter> = calls.calling { searches.defaults() }

    override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>): SeriesPage = listing {
        source.getSearchAnime(page, text, searches.options(text, page, filters))
    }

    override suspend fun details(series: Series): Series = opened(series).second

    override suspend fun entries(series: Series, stored: List<SeriesEntry>): SeriesEntries {
        val anime = listedAnime[series.id.address]?.takeIf { it.initialized } ?: opened(series).first
        if (anime.fetch_type != FetchType.Seasons) return SeriesEntries(calls.calling { episodes(series, anime, season = null) }.listed())
        val seasons = calls.calling { source.getSeasonList(anime) }
        if (seasons.any { it.fetch_type == FetchType.Seasons }) throw UnsupportedEntriesException(SEASONS_UNSUPPORTED)
        val labels = uniqueLabels(seasons.map { runCatching { it.title }.getOrDefault("") }) { "Season $it" }
        val failures = mutableListOf<Throwable>()
        val entries = seasons.zip(labels).sortedByDescending { it.first.season_number }.flatMap { (season, label) ->
            runCatchingExceptionsPreservingCancellation {
                calls.calling {
                    check(season.url.isNotBlank()) { "A season has no address" }
                    episodes(series, season, label)
                }.listed()
            }.getOrElse { error ->
                failures += error
                val prefix = runCatching { season.url }.getOrNull()?.takeIf(String::isNotBlank)?.plus(SEASON_SEPARATOR) ?: return@getOrElse emptyList()
                stored.filter { it.address.startsWith(prefix) }.map { it.copy(season = label) }
            }
        }
        if (seasons.isNotEmpty() && failures.size == seasons.size) failures.mostUseful()?.let { throw it }
        return SeriesEntries(entries, partial = failures.isNotEmpty())
    }

    private suspend fun episodes(series: Series, anime: SAnime, season: String?): List<Pair<SEpisode, SeriesEntry>> =
        source.getEpisodeList(anime).map { episode ->
            val address = season?.let { anime.url + SEASON_SEPARATOR + episode.url } ?: episode.url
            episode to extensionEntry(series.title, address, episode.name, episode.episode_number, episode.scanlator, episode.date_upload).copy(season = season)
        }

    private fun List<Pair<SEpisode, SeriesEntry>>.listed(): List<SeriesEntry> = map { (episode, entry) ->
        listedEpisodes[entry.address] = episode
        entry
    }

    override suspend fun media(entry: SeriesEntry): EntryMedia = mediaUpdates(entry).last()

    override fun mediaUpdates(entry: SeriesEntry): Flow<EntryMedia> = calls.flowing {
        val episode = listedEpisodes[entry.address] ?: SEpisode.create().apply {
            url = entry.address.substringAfter(SEASON_SEPARATOR)
            name = entry.name
            entry.number?.let { episode_number = it }
            scanlator = entry.translatorGroup
            entry.uploadedAtEpochMs?.let { date_upload = it }
        }
        streams.updates(episode)
    }

    override fun webUrl(series: Series): String? =
        extensionWebUrl(series, super.webUrl(series), http?.baseUrl, http?.let { { it.getAnimeUrl(anime(series)) } })

    override fun acceptsAddress(address: String): Boolean =
        http?.let { source -> extensionAcceptsAddress(address, runCatching { source.baseUrl }.getOrNull()) } ?: true

    private suspend fun listing(fetch: suspend () -> AnimesPage): SeriesPage {
        val (found, page) = calls.calling {
            val listed = fetch()
            val shown = listed.animes.map { it to it.toSeries() }
            shown to SeriesPage(shown.map { it.second }, listed.hasNextPage)
        }
        found.forEach { (anime, shown) -> if (listedAnime[shown.id.address]?.initialized != true) listedAnime[shown.id.address] = anime }
        return page
    }

    private suspend fun opened(series: Series): Pair<SAnime, Series> {
        val anime = anime(series)
        val opened = calls.calling { anime.withDetails(source.getAnimeDetails(anime)).also { it.initialized = true }.let { it to it.toSeries() } }
        listedAnime[opened.second.id.address] = opened.first
        return opened
    }

    private fun anime(series: Series): SAnime = listedAnime[series.id.address] ?: SAnime.create().apply {
        url = series.id.address
        title = series.title
        thumbnail_url = series.coverUrl?.substringBefore(ExtensionImages.FRAGMENT)
        author = series.author
        genre = series.genres.joinToString().takeIf(String::isNotBlank)
    }

    private fun SAnime.withDetails(details: SAnime): SAnime = copy().also { anime ->
        runCatching { details.title }.getOrNull()?.takeIf(String::isNotBlank)?.let { anime.title = it }
        details.thumbnail_url?.takeIf(String::isNotBlank)?.let { anime.thumbnail_url = it }
        details.author?.takeIf(String::isNotBlank)?.let { anime.author = it }
        details.genre?.takeIf(String::isNotBlank)?.let { anime.genre = it }
        details.description?.takeIf(String::isNotBlank)?.let { anime.description = it }
        if (details.status != SAnime.UNKNOWN) anime.status = details.status
        anime.fetch_type = details.fetch_type
    }

    private fun SAnime.toSeries() = extensionSeries(SeriesId(key, url), title, thumbnail_url, author, genre, source.lang, description, status)

    internal companion object {
        const val SEASONS_UNSUPPORTED = "Seasons aren't supported yet"
        const val SEASON_SEPARATOR = "\n"
    }
}

private class AniyomiMedia(private val source: AnimeHttpSource) : SourceImages {
    override fun fetch(address: String, url: HttpUrl, data: String?, caller: Call): Response =
        source.imageCall(url.toString()).executeFor(caller)

    override fun stream(request: Request, caller: Call): Response =
        source.client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build().newCall(request).executeFor(caller)
}

package com.theoriacodex.extensionhost

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource

class MihonSeriesSource(private val source: Source, host: HostServices) : SeriesSource {
    override val key: SourceKey = MihonKind.sourceKey(source.id)
    private val calls = ExtensionCalls(source.name, host) { challenged -> host.onChallenged(key, challenged) }

    private val listedSeries = recentlyListed<SManga>()
    private val listedChapters = recentlyListed<SChapter>()

    internal val sourceImages: MihonImages? = (source as? HttpSource)?.let { MihonImages(it, key, host, chapter = { url -> listedChapters[url] }) }
    override val name: String get() = source.name
    override val language: String get() = source.lang
    private val searches = FilterSearch(source::getFilterList) { it.nodes() }

    override suspend fun popular(page: Int): SeriesPage = listing { source.getPopularManga(page) }

    override val supportsLatest: Boolean get() = source.supportsLatest

    override suspend fun latest(page: Int): SeriesPage = listing { source.getLatestUpdates(page) }

    override suspend fun filters(): List<SeriesFilter> = calls.calling { searches.defaults() }

    override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>): SeriesPage = listing {
        source.getSearchManga(page, text, searches.options(text, page, filters))
    }

    override suspend fun details(series: Series): Series {
        val manga = manga(series)
        val memo = manga.memo
        val (detailed, shown) = calls.calling {
            val details = source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
            manga.withDetails(details).also { if (it.memo.isEmpty()) it.memo = memo }.let { it to it.toSeries() }
        }
        listedSeries[shown.id.address] = detailed
        return shown
    }

    override suspend fun entries(series: Series, stored: List<SeriesEntry>): SeriesEntries {
        val manga = manga(series)
        val before = manga.memo
        val known = stored.map(::chapter)
        val (memo, found) = calls.calling {
            val update = source.getMangaUpdate(manga, known, fetchDetails = false, fetchChapters = true)
            update.manga.memo to update.chapters.distinctBy { it.url }.map { chapter ->
                chapter to extensionEntry(series.title, chapter.url, chapter.name, chapter.chapter_number, chapter.scanlator, chapter.date_upload, chapter.memo)
            }
        }
        manga.memo = memo
        found.forEach { (chapter, entry) -> listedChapters[entry.address] = chapter }
        return SeriesEntries(found.map { it.second }, manga.memo.storedMemo() ?: EMPTY_MEMO.takeIf { before.isNotEmpty() })
    }

    override suspend fun media(entry: SeriesEntry): EntryMedia = EntryMedia.Pages(pages(entry))

    private suspend fun pages(entry: SeriesEntry): List<ImageRef> {
        val chapter = chapter(entry)
        val found = calls.calling { source.getPageList(chapter).mapNotNull { page -> pageImage(chapter, page)?.let { page to it } } }
        found.forEach { (page, image) -> image.url?.let { sourceImages?.remember(it, page) } }
        return found.map { it.second }
    }

    override fun webUrl(series: Series): String? {
        val http = source as? HttpSource
        return extensionWebUrl(series, super.webUrl(series), http?.baseUrl, http?.let { { it.getMangaUrl(manga(series)) } })
    }

    override fun acceptsAddress(address: String): Boolean {
        val http = source as? HttpSource ?: return true
        return extensionAcceptsAddress(address, runCatching { http.baseUrl }.getOrNull())
    }

    private suspend fun listing(fetch: suspend () -> MangasPage): SeriesPage {
        val (found, page) = calls.calling {
            val listed = fetch()
            val shown = listed.mangas.map { it to it.toSeries() }
            shown to SeriesPage(shown.map { it.second }, listed.hasNextPage)
        }
        found.forEach { (manga, shown) -> listedSeries[shown.id.address] = manga }
        return page
    }

    private fun manga(series: Series): SManga {
        listedSeries[series.id.address]?.let { listed ->
            if (listed.memo.isEmpty()) listed.memo = sourceMemo(series.memo)
            return listed
        }
        return SManga.create().apply {
            url = series.id.address
            title = series.title
            thumbnail_url = series.coverUrl?.substringBefore(ExtensionImages.FRAGMENT)
            author = series.author
            genre = series.genres.joinToString().takeIf(String::isNotBlank)
            memo = sourceMemo(series.memo)
        }.also { listedSeries[it.url] = it }
    }

    private fun chapter(entry: SeriesEntry): SChapter {
        listedChapters[entry.address]?.let { listed ->
            if (listed.memo.isEmpty()) listed.memo = sourceMemo(entry.memo)
            return listed
        }
        return SChapter.create().apply {
            url = entry.address
            name = entry.name
            entry.number?.let { chapter_number = it }
            scanlator = entry.translatorGroup
            entry.uploadedAtEpochMs?.let { date_upload = it }
            memo = sourceMemo(entry.memo)
        }.also { listedChapters[it.url] = it }
    }

    private fun SManga.withDetails(details: SManga): SManga = copy().also { series ->
        runCatching { details.title }.getOrNull()?.takeIf(String::isNotBlank)?.let { series.title = it }
        details.thumbnail_url?.takeIf(String::isNotBlank)?.let { series.thumbnail_url = it }
        details.author?.takeIf(String::isNotBlank)?.let { series.author = it }
        details.genre?.takeIf(String::isNotBlank)?.let { series.genre = it }
        details.description?.takeIf(String::isNotBlank)?.let { series.description = it }
        if (details.status != SManga.UNKNOWN) series.status = details.status
        details.memo.takeIf { it.isNotEmpty() }?.let { series.memo = it }
    }

    private fun SManga.toSeries() = extensionSeries(SeriesId(key, url), title, thumbnail_url, author, genre, source.lang, description, status, memo)

    private fun pageImage(chapter: SChapter, page: Page): ImageRef? {
        val address = if (sourceImages != null) sourceImages.pageAddress(chapter, page) else page.imageUrl
        return address?.let { ImageRef(url = it, localPath = null, mime = "image/*") }
    }
}

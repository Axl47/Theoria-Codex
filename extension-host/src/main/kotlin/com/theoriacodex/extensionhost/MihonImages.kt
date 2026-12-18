package com.theoriacodex.extensionhost

import com.theoriacodex.sources.http.isRateLimitHold
import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.model.SourceKey
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response

internal class MihonImages(
    private val source: HttpSource,
    private val key: SourceKey,
    private val host: HostServices,
    private val chapter: (String) -> SChapter? = { null },
    private val limitMs: Long = ExtensionCalls.CALL_LIMIT_MS,
) : SourceImages {
    private val pages = Collections.synchronizedMap(
        object : LinkedHashMap<String, Page>() {
            override fun removeEldestEntry(eldest: Map.Entry<String, Page>): Boolean = size > MAX_PAGES
        },
    )
    private val listings = SharedFlights<String, List<Page>>()
    private val imageUrls = SharedFlights<String, String>()

    fun pageAddress(chapter: SChapter, page: Page): String? = if (page.imageUrl != null) {
        host.images.tag(key, source.imageCall(page).request().url, "${page.index}")
    } else {
        val names = page.url.takeIf(String::isNotBlank)?.let { it.toHttpUrlOrNull() ?: source.baseUrl.toHttpUrlOrNull()?.resolve(it) }
        names?.let { host.images.tag(key, it, "${page.index}/${chapter.url}") }
    }

    fun remember(address: String, page: Page) {
        pages[address] = page
    }

    override fun fetch(address: String, url: HttpUrl, data: String?, caller: Call): Response {
        if (data == null) return source.imageCall(url).fetchPictureFor(caller)
        if ('/' !in data) return (pages[address]?.let(source::imageCall) ?: forgottenPageCall(url, data.toInt())).fetchPictureFor(caller)
        val page = unresolvedPage(address, data, caller)
        val (call, named) = page.imageCall(address, caller)
        return fetched(call, caller) { synchronized(page) { if (page.imageUrl == named) page.imageUrl = null } }
    }

    private fun forgottenPageCall(url: HttpUrl, index: Int): Call =
        rebuiltCall(Page(index, imageUrl = url.toString()))?.takeIf { it.request().url == url } ?: source.imageCall(url)

    @Suppress("SwallowedException")
    private fun rebuiltCall(page: Page): Call? = try {
        source.imageCall(page)
    } catch (failure: Exception) {
        null
    }

    private fun unresolvedPage(address: String, data: String, caller: Call): Page = pages[address] ?: run {
        val (index, chapterUrl) = data.split('/', limit = 2).let { it[0].toIntOrNull() to it.getOrNull(1).orEmpty() }
        val chapter = chapter(chapterUrl) ?: SChapter.create().apply {
            url = chapterUrl
            name = ""
        }
        val listed = blockingFor(caller) {
            withContext(Dispatchers.Default) {
                listings.share(chapterUrl) {
                    bounded { source.getPageList(chapter).map { it to pageAddress(chapter, it) } }
                        .onEach { (page, named) -> named?.let { remember(it, page) } }
                        .map { it.first }
                }
            }
        }
        pages[address] ?: listed.firstOrNull { it.index == index } ?: throw IOException("The chapter no longer has this page")
    }

    private fun Page.imageCall(address: String, caller: Call): Pair<Call, String?> {
        val known = synchronized(this) { imageUrl }
        val found = known ?: blockingFor(caller) {
            withContext(Dispatchers.Default) { imageUrls.share(address) { bounded { source.getImageUrl(this@imageCall) } } }
        }
        return synchronized(this) {
            if (imageUrl == null) imageUrl = found
            source.imageCall(this) to imageUrl
        }
    }

    private suspend fun <T : Any> bounded(block: suspend () -> T): T = host.call(limitMs, block) ?: throw IOException(tookLongerThan(limitMs))

    private inline fun fetched(call: Call, caller: Call, forget: () -> Unit): Response {
        val response = try {
            call.fetchPictureFor(caller)
        } catch (failure: IOException) {
            if (!caller.isCanceled() && !failure.isRateLimitHold) forget()
            throw failure
        }
        if (!response.isSuccessful && response.code != HTTP_TOO_MANY_REQUESTS) forget()
        return response
    }

    private companion object {
        const val MAX_PAGES = 8_192
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

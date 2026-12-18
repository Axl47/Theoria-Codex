package com.theoriacodex.extensionhost

import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.OkHttpClient
import java.io.File

internal fun extension(name: String, signer: String?, apk: String = "/$name.apk", origin: ExtensionOrigin = ExtensionOrigin.PACKAGE) = ExtensionPackage(
    packageName = name, name = name, versionName = "1.0", versionCode = 1, signer = signer, apk = File(apk), origin = origin,
    kind = MihonKind, sourceClasses = listOf(".Source"),
)

internal open class StubSource(override val id: Long, override val lang: String) : Source {
    override val name = "Stub"
    override val supportsLatest = false

    override suspend fun getPopularManga(page: Int): MangasPage = error("Not asked in these tests")

    override suspend fun getLatestUpdates(page: Int): MangasPage = error("Not asked in these tests")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = error("Not asked in these tests")

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate =
        error("Not asked in these tests")

    override suspend fun getPageList(chapter: SChapter): List<Page> = error("Not asked in these tests")
}

internal class StubAnimeSource(override val id: Long, override val lang: String) : AnimeHttpSource() {
    override val name = "Stub"
    override val baseUrl = "https://anime.example"
    override val supportsLatest = false
}

internal class StubHttpSource(override val id: Long, override val lang: String) : HttpSource() {
    override val name = "Stub"
    override val baseUrl = "https://stub.test"
    override val supportsLatest = false
    override val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(answering { cannedResponse(it, body = "source") }).build()

    override fun headersBuilder() = Headers.Builder()
}

internal class ConfigurableStub(private val setup: (PreferenceScreen) -> Unit) : StubSource(7, "en"), ConfigurableSource {
    override fun setupPreferenceScreen(screen: PreferenceScreen) = setup(screen)
}

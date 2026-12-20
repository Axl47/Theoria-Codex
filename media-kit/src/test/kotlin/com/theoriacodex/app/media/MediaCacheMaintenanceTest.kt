package com.theoriacodex.app.media

import android.app.Application
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = MediaCacheMaintenanceTest.PlayerApplication::class)
class MediaCacheMaintenanceTest {
    @get:Rule val folder = TemporaryFolder()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    @Test
    fun `clearing the disposable caches clears the first pages through their stores (ADR 0337)`() = runTest {
        var firstPageClears = 0
        val maintenance = MediaCacheMaintenance(
            RuntimeEnvironment.getApplication(),
            InMemoryCacheRepository(),
            PixivUgoiraClient(NoCredentials, NoHttp, archiveDirectory = folder.newFolder()),
        ) { firstPageClears++ }

        maintenance.clear()

        assertEquals(1, firstPageClears)
    }

    private object NoCredentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens(): PixivAuthTokens? = null
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object NoHttp : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("HTTP is not used")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("HTTP is not used")
    }
}

package com.theoriacodex.extensionhost

import com.theoriacodex.domain.adapter.SourceAdapterException
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import java.io.IOException
import java.util.concurrent.CountDownLatch
import okhttp3.Headers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniyomiStreamsTest {
    @Test
    fun `a slow preferred server holds the first stream back for one second, not its whole limit (ADR 0228)`() = runTest {
        val source = ScriptedSource(
            "Slow" to { delay(3_000); listOf(video("slow", "1080p")) },
            "Fast" to { delay(300); listOf(video("fast", "720p")) },
        )

        assertEquals(
            listOf(1_300L to listOf("720p · Fast"), 3_000L to listOf("1080p · Slow", "720p · Fast")),
            updatesOf(source),
        )
    }

    @Test
    fun `a preferred server that answers first starts at once, and later servers join without holding it (ADR 0228)`() = runTest {
        val source = ScriptedSource(
            "Preferred" to { delay(200); listOf(video("preferred", "720p")) },
            "Stuck" to { awaitCancellation() },
            "Later" to { delay(2_500); listOf(video("later", "480p")) },
        )

        assertEquals(
            listOf(200L to listOf("720p · Preferred"), 2_500L to listOf("720p · Preferred", "480p · Later")),
            updatesOf(source),
        )
    }

    @Test
    fun `videos of one server start as each resolves, the earlier listed one first (ADR 0228)`() = runTest {
        val source = ScriptedSource(
            "Only" to { listOf(Video(url = "https://only.example/1080", quality = "1080p", videoUrl = null), Video(url = "https://only.example/720", quality = "720p", videoUrl = null)) },
            addressDelays = mapOf("https://only.example/1080" to 100L, "https://only.example/720" to 4_000L),
        )

        assertEquals(
            listOf(100L to listOf("1080p · Only"), 4_000L to listOf("1080p · Only", "720p · Only")),
            updatesOf(source),
        )
    }

    @Test
    fun `when every server fails the most useful failure is still the answer, in the servers' order, after the last one (ADR 0055, 0228)`() = runTest {
        val source = ScriptedSource(
            "Late" to { delay(300); throw IOException("Late") },
            "Gone" to { delay(100); throw IOException("Gone") },
            "Stuck" to { awaitCancellation() },
        )
        val streams = streams(source)

        val failure = assertFailsWith<SourceAdapterException> { streams.updates(SEpisode.create()).collect {} }

        assertEquals("Late", failure.cause?.message ?: failure.message)
        assertEquals(AniyomiStreams.SERVER_LIMIT_MS, currentTime)
    }

    @Test(timeout = 10_000)
    fun `streams are sent within the server limit, unsorted, when the source's ordering hangs (ADR 0280)`() = runBlocking {
        val release = CountDownLatch(1)
        val source = object : ScriptedSource("Only" to { listOf(video("first", "480p"), video("second", "1080p")) }) {
            override fun List<Video>.sortVideos(): List<Video> = also { awaitIgnoringInterrupts(release) }.reversed()
        }
        val host = HostServices(ExtensionImages())
        try {
            val started = System.nanoTime()

            val streams = AniyomiStreams(source, AniyomiKind.sourceKey(source.id), host, ExtensionCalls(source.name, host) {}, AniyomiStreams.Limits(serverMs = 200)).of(SEpisode.create())

            assertEquals(listOf("480p · Only", "1080p · Only"), streams.streams.map { it.label })
            assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
        } finally {
            release.countDown()
        }
    }

    private suspend fun TestScope.updatesOf(source: ScriptedSource): List<Pair<Long, List<String>>> {
        val seen = mutableListOf<Pair<Long, List<String>>>()
        streams(source).updates(SEpisode.create()).collect { media ->
            seen += currentTime to media.streams.map { it.label }
        }
        return seen
    }

    private fun TestScope.streams(source: ScriptedSource) = host().let { AniyomiStreams(source, AniyomiKind.sourceKey(source.id), it, ExtensionCalls(source.name, it) {}) }

    private fun TestScope.host() = HostServices(
        images = ExtensionImages(),
        detached = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        clock = { java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(currentTime) },
    )

    private fun video(name: String, title: String) = Video("https://$name.example/v.mp4", title)

    private open class ScriptedSource(
        vararg servers: Pair<String, suspend () -> List<Video>>,
        private val addressDelays: Map<String, Long> = emptyMap(),
    ) : AnimeHttpSource() {
        private val scripts = servers.toMap()
        override val name = "Scripted"
        override val lang = "en"
        override val baseUrl = "https://anime.example"
        override val supportsLatest = false

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getHosterList(episode: SEpisode): List<Hoster> = scripts.keys.map { Hoster(hosterName = it) }

        override suspend fun getVideoList(hoster: Hoster): List<Video> = scripts.getValue(hoster.hosterName)()

        override suspend fun getVideoUrl(video: Video): String {
            delay(addressDelays.getValue(video.url))
            return "${video.url}.mp4"
        }
    }
}

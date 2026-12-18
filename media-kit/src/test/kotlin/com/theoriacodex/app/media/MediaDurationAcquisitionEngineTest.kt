package com.theoriacodex.app.media

import com.sun.net.httpserver.HttpServer
import com.theoriacodex.domain.adapter.DurationMetadataSourceResult
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.DefaultSourceHttpClient
import com.theoriacodex.sources.http.HostOutageTracker
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaDurationAcquisitionEngineTest {
    @Test
    fun `existing authoritative video probes before optional provider`() = runTest {
        var providerCalls = 0
        var probeCalls = 0
        val engine = engine(
            hasProvider = { true },
            resolveProvider = {
                providerCalls += 1
                DurationMetadataSourceResult.Known(9_000L)
            },
            probe = {
                probeCalls += 1
                known(4_000L)
            },
        )

        assertEquals(known(4_000L), engine.acquire(post("direct")))
        assertEquals(0, providerCalls)
        assertEquals(1, probeCalls)
    }

    @Test
    fun `a throttled lookup pauses its source and retries before giving up (ADR 0104)`() = runTest {
        val results = ArrayDeque(listOf(rateLimited(), known(4_000L)))
        val startedAt = mutableListOf<Long>()
        val pacer = DurationRequestPacer(clock = { testScheduler.currentTime }, startIntervalMs = { 0L }, cooldownMs = 15_000L)
        val engine = MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = { false },
            resolveProviderDuration = { DurationMetadataSourceResult.Unsupported },
            probeDuration = {
                startedAt += testScheduler.currentTime
                results.removeFirst()
            },
            clock = { 1_000L },
            traceRecorder = NoOpMediaDurationTraceRecorder,
            pacer = pacer,
        )

        assertEquals(known(4_000L), engine.acquire(post("busy")))
        assertEquals(listOf(0L, 15_000L), startedAt)
    }

    @Test
    fun `a provider rate limit ends the lookup at once, since its host is held (ADR 0104)`() = runTest {
        var attempts = 0
        val engine = MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = { true },
            resolveProviderDuration = {
                attempts += 1
                throw SourceAdapterException(SourceFailureReason.RATE_LIMITED, "429")
            },
            probeDuration = { error("Probe should not run") },
            clock = { 1L },
            retryDelayMs = 10L,
            traceRecorder = NoOpMediaDurationTraceRecorder,
            pacer = DurationRequestPacer(clock = { testScheduler.currentTime }, startIntervalMs = { 0L }, cooldownMs = 15_000L),
        )

        assertEquals(
            MediaDurationState.RetryableFailure(11L, MediaDurationFailureReason.RATE_LIMITED),
            engine.acquire(post("ugoira").copy(full = null, media = emptyList())),
        )
        assertEquals(1, attempts)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a 429 from the media host ends the probe after one request, with or without Retry-After (ADR 0104)`() = runBlocking {
        listOf(null, "1800").forEach { retryAfter ->
            val hits = AtomicInteger()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { exchange ->
                    hits.incrementAndGet()
                    retryAfter?.let { exchange.responseHeaders.add("Retry-After", it) }
                    exchange.sendResponseHeaders(429, -1)
                    exchange.close()
                }
                start()
            }
            try {
                val outages = HostOutageTracker(clock = { 1_000L })
                val http = DefaultSourceHttpClient(maxRetries = 2, retryBaseDelayMs = 1L, outages = outages)
                val engine = MediaDurationAcquisitionEngine(
                    hasProviderDurationResolver = { false },
                    resolveProviderDuration = { DurationMetadataSourceResult.Unsupported },
                    probeDuration = BoundedMediaDurationProbe(http, clock = { 1L }, retryDelayMs = 10L)::probe,
                    clock = { 1L },
                    retryDelayMs = 10L,
                    traceRecorder = NoOpMediaDurationTraceRecorder,
                    pacer = DurationRequestPacer(startIntervalMs = { 0L }, cooldownMs = 1L),
                )
                val clip = post("clip").let { it.copy(full = it.full!!.copy(url = "http://127.0.0.1:${server.address.port}/clip.mp4")) }

                assertEquals(MediaDurationState.RetryableFailure(11L, MediaDurationFailureReason.RATE_LIMITED), engine.acquire(clip))
                assertEquals(MediaDurationState.RetryableFailure(11L, MediaDurationFailureReason.RATE_LIMITED), engine.acquire(clip))
                assertEquals(1, hits.get())
                assertEquals(1_000L + (retryAfter?.toLong()?.times(1_000L) ?: 600_000L), outages.outages.value.getValue("127.0.0.1").untilEpochMs)
            } finally {
                server.stop(0)
            }
        }
    }

    @Test
    fun `a host that keeps throttling ends in a retryable failure`() = runTest {
        var attempts = 0
        val engine = MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = { false },
            resolveProviderDuration = { DurationMetadataSourceResult.Unsupported },
            probeDuration = {
                attempts += 1
                rateLimited()
            },
            traceRecorder = NoOpMediaDurationTraceRecorder,
            pacer = DurationRequestPacer(clock = { testScheduler.currentTime + 1L }, startIntervalMs = { 0L }, cooldownMs = 10L),
        )

        assertEquals(rateLimited(), engine.acquire(post("busy")))
        assertEquals(3, attempts)
    }

    @Test
    fun `the last throttled try still pauses its source (ADR 0104)`() = runTest {
        val pacer = DurationRequestPacer(clock = { testScheduler.currentTime }, startIntervalMs = { 0L }, cooldownMs = 15_000L)
        val engine = MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = { false },
            resolveProviderDuration = { DurationMetadataSourceResult.Unsupported },
            probeDuration = { rateLimited() },
            traceRecorder = NoOpMediaDurationTraceRecorder,
            pacer = pacer,
        )

        engine.acquire(post("busy"))
        val gaveUpAt = testScheduler.currentTime
        pacer.awaitTurn(SourceKey.HITOMI)

        assertEquals(15_000L, testScheduler.currentTime - gaveUpAt)
    }

    @Test
    fun `time spent waiting for the pacer does not count against the lookup timeout (ADR 0104)`() = runTest {
        val engine = MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = { false },
            resolveProviderDuration = { DurationMetadataSourceResult.Unsupported },
            probeDuration = { known(3_000L) },
            clock = { 100L },
            operationTimeoutMs = 10L,
            traceRecorder = NoOpMediaDurationTraceRecorder,
            pacer = DurationRequestPacer(clock = { testScheduler.currentTime }, startIntervalMs = { 1_000L }),
        )

        assertEquals(known(3_000L), engine.acquire(post("first")))
        assertEquals(known(3_000L), engine.acquire(post("second")))
        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun `media that needs no lookup settles without work (ADR 0104)`() {
        val gif = post("gif").let { base ->
            val ref = ImageRef(url = "https://example.test/gif.gif", localPath = null, mime = "image/gif")
            base.copy(preview = ref, full = ref, media = listOf(ref))
        }
        val engine = engine(
            hasProvider = { false },
            resolveProvider = { error("Provider should not run") },
            probe = { error("Probe should not run") },
        )

        assertEquals(
            MediaDurationState.Unsupported(MediaDurationUnsupportedReason.NO_AUTHORITATIVE_MEDIA),
            engine.settleWithoutWork(gif),
        )
        assertEquals(null, engine.settleWithoutWork(post("video")))
    }

    @Test
    fun `provider known metadata skips probe and retains provenance`() = runTest {
        var probes = 0
        val engine = engine(
            hasProvider = { true },
            resolveProvider = { DurationMetadataSourceResult.Known(9_000L) },
            probe = {
                probes += 1
                known(1_000L)
            },
        )

        assertEquals(
            MediaDurationState.Known(9_000L, MediaDurationProvenance.PROVIDER),
            engine.acquire(post("provider").copy(full = null, media = emptyList())),
        )
        assertEquals(0, probes)
    }

    @Test
    fun `unsupported capability becomes a terminal typed decision`() = runTest {
        val engine = engine(
            hasProvider = { true },
            resolveProvider = { DurationMetadataSourceResult.Unsupported },
            probe = { error("Probe should not run") },
        )

        assertEquals(
            MediaDurationState.Unsupported(MediaDurationUnsupportedReason.PROVIDER_UNSUPPORTED),
            engine.acquire(post("unsupported").copy(full = null, media = emptyList())),
        )
    }

    @Test
    fun `provider retry remains retryable instead of becoming unsupported`() = runTest {
        val engine = engine(
            hasProvider = { true },
            resolveProvider = { DurationMetadataSourceResult.RetryableFailure },
            probe = { error("Probe should not run") },
        )

        assertEquals(
            MediaDurationState.RetryableFailure(110L, MediaDurationFailureReason.PROVIDER_FAILURE),
            engine.acquire(post("retry").copy(full = null, media = emptyList())),
        )
    }

    @Test
    fun `overall timeout cancels probe and becomes a bounded retry (ADR 0104)`() = runTest {
        var cancelled = false
        val engine = engine(
            hasProvider = { false },
            resolveProvider = { DurationMetadataSourceResult.Unsupported },
            probe = {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            timeoutMs = 10L,
        )

        assertEquals(
            MediaDurationState.RetryableFailure(110L, MediaDurationFailureReason.TIMEOUT),
            engine.acquire(post("timeout")),
        )
        assertEquals(true, cancelled)
        assertEquals(10L, testScheduler.currentTime)

        val slowProvider = engine(
            hasProvider = { true },
            resolveProvider = { awaitCancellation() },
            probe = { error("Probe should not run") },
            timeoutMs = 10L,
        )
        assertEquals(
            MediaDurationState.RetryableFailure(110L, MediaDurationFailureReason.TIMEOUT),
            withTimeout(1_000L) { slowProvider.acquire(post("slow provider").copy(full = null, media = emptyList())) },
        )
        assertEquals(20L, testScheduler.currentTime)
    }

    private fun engine(
        hasProvider: (Post) -> Boolean,
        resolveProvider: suspend (Post) -> DurationMetadataSourceResult,
        probe: suspend (Post) -> MediaDurationState,
        timeoutMs: Long = 1_000L,
    ): MediaDurationAcquisitionEngine {
        return MediaDurationAcquisitionEngine(
            hasProviderDurationResolver = hasProvider,
            resolveProviderDuration = resolveProvider,
            probeDuration = probe,
            clock = { 100L },
            operationTimeoutMs = timeoutMs,
            retryDelayMs = 10L,
            traceRecorder = NoOpMediaDurationTraceRecorder,
        )
    }

    private fun known(durationMs: Long): MediaDurationState.Known {
        return MediaDurationState.Known(durationMs, MediaDurationProvenance.CONTAINER_PROBE)
    }

    private fun post(id: String): Post {
        val media = ImageRef(
            url = "https://example.test/$id.mp4",
            localPath = null,
            mime = "video/mp4",
        )
        return Post(
            id = PostId(SourceKey.HITOMI, id),
            preview = media,
            full = media,
            media = listOf(media),
            pageUrl = null,
            width = 100,
            height = 100,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    private fun rateLimited() = MediaDurationState.RetryableFailure(1L, MediaDurationFailureReason.RATE_LIMITED)
}

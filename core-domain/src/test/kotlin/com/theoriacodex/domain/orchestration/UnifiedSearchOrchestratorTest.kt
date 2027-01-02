package com.theoriacodex.domain.orchestration

import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.foldedByFile
import com.theoriacodex.domain.query.CapabilityExclusionReason
import com.theoriacodex.domain.query.SearchTermLimit
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import com.theoriacodex.domain.testing.FakeSourceAdapter

@OptIn(ExperimentalCoroutinesApi::class)
class UnifiedSearchOrchestratorTest {
    @Test
    fun `prepared continuation retains client side exclusions`() = runTest {
        val adapter = FakeAdapter(SourceKey.PIXIV, supportedCapabilities().copy(supportsExcludeTagsServerSide = false),
            listOf(post(SourceKey.PIXIV, "allowed"), post(SourceKey.PIXIV, "blocked", listOf("blocked"))))
        val orchestrator = testOrchestrator(mapOf(adapter.sourceKey to adapter))
        val query = sampleQuery().copy(excludeTerms = listOf(SearchTerm("blocked")))
        val initial = orchestrator.search(query, setOf(adapter.sourceKey), emptyMap(), emptyMap())
        val continued = orchestrator.search(query, setOf(adapter.sourceKey), emptyMap(), emptyMap(), initial.queriesBySource)
        assertEquals(listOf("allowed"), continued.items.map { it.id.sourcePostId })
        assertEquals(listOf("blocked"), continued.queriesBySource[adapter.sourceKey]?.excludeTags)
    }

    @Test
    fun `a source with a term cap receives only the leading terms it accepts`() = runTest {
        val capped = FakeAdapter(SourceKey.DANBOORU,
            supportedCapabilities().copy(searchTermLimit = SearchTermLimit(maxTerms = 2)), emptyList())
        val unlimited = FakeAdapter(SourceKey.GELBOORU, supportedCapabilities(), emptyList())
        val query = sampleQuery().copy(
            includeTermGroups = listOf("landscape", "sky", "cloud").map { SearchTermGroup.single(SearchTerm(it)) },
            excludeTerms = listOf(SearchTerm("comic")),
        )

        testOrchestrator(mapOf(capped.sourceKey to capped, unlimited.sourceKey to unlimited))
            .search(query, setOf(capped.sourceKey, unlimited.sourceKey), emptyMap(), emptyMap())

        assertEquals(listOf("landscape", "sky"), capped.lastSearchQuery?.includeTags)
        assertEquals(emptyList<String>(), capped.lastSearchQuery?.excludeTags)
        assertEquals(listOf("landscape", "sky", "cloud"), unlimited.lastSearchQuery?.includeTags)
        assertEquals(listOf("comic"), unlimited.lastSearchQuery?.excludeTags)
    }

    @Test
    fun `slow provider times out without discarding a completed source`() = runTest {
        val fast = FakeAdapter(SourceKey.GELBOORU, supportedCapabilities(), listOf(post(SourceKey.GELBOORU, "ready")))
        var cancelled = false
        val slow = object : SourceAdapter by FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), emptyList()) {
            override suspend fun search(query: Query, pageToken: String?): Page<Post> {
                try { delay(10_000L) } finally { cancelled = true }
                return Page(emptyList(), null)
            }
        }
        val result = testOrchestrator(mapOf(fast.sourceKey to fast, slow.sourceKey to slow), 500L)
            .search(sampleQuery(), setOf(fast.sourceKey, slow.sourceKey), emptyMap(), emptyMap())
        assertEquals(500L, currentTime)
        assertTrue(cancelled)
        assertEquals(listOf("ready"), result.items.map { it.id.sourcePostId })
        assertEquals(SourceRunState.FAILED, result.statuses.first { it.source == slow.sourceKey }.state)
    }

    @Test
    fun `query preparation overlaps other providers and retains the prepared continuation query`() = runTest {
        val pixiv = FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), emptyList())
        val gelbooru = FakeAdapter(SourceKey.GELBOORU, supportedCapabilities(), emptyList())
        val result = testOrchestrator(mapOf(pixiv.sourceKey to pixiv, gelbooru.sourceKey to gelbooru))
            .search(sampleQuery(), setOf(gelbooru.sourceKey, pixiv.sourceKey), emptyMap(), emptyMap(),
                prepareQuery = { source, query ->
                    if (source == SourceKey.GELBOORU) {
                        delay(100L)
                        assertTrue(pixiv.lastSearchQuery != null)
                        query.copy(excludeTerms = listOf(SearchTerm("mapped")))
                    } else query
                })
        assertEquals(listOf("mapped"), result.queriesBySource[SourceKey.GELBOORU]?.excludeTags)
    }

    @Test
    fun `grouped branches overlap with at most two requests and retain input order`() = runTest {
        var active = 0
        var peak = 0
        val adapter = object : SourceAdapter by FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), emptyList()) {
            override suspend fun search(query: Query, pageToken: String?): Page<Post> {
                active++
                peak = maxOf(peak, active)
                try { delay(100L) } finally { active-- }
                return Page(listOf(post(SourceKey.PIXIV, query.includeTags.single(), query.includeTags)), null)
            }
        }
        val query = sampleQuery().withIncludeTermGroups(listOf(SearchTermGroup(listOf("a", "b", "c").map(::SearchTerm))))
        val result = testOrchestrator(mapOf(adapter.sourceKey to adapter)).searchSource(adapter, query, null)
        assertEquals(2, peak)
        assertEquals(200L, currentTime)
        assertEquals(listOf("a", "b", "c"), result.items.map { it.id.sourcePostId })
    }

    @Test
    fun `fallback branches one OR group filters canonically and retains branch continuation (ADR 0011)`() = runTest {
        val required = SearchTerm("landscape")
        val cat = SearchTerm("cat")
        val dog = SearchTerm("dog")
        val query = sampleQuery().withIncludeTermGroups(
            listOf(SearchTermGroup.single(required), SearchTermGroup(listOf(cat, dog))),
        )
        val adapter = BranchingAdapter()
        val orchestrator = testOrchestrator(mapOf(SourceKey.PIXIV to adapter))

        val first = orchestrator.searchSource(adapter, query, null)
        val second = orchestrator.searchSource(adapter, query, first.nextPageToken)

        assertEquals(listOf("cat-1", "dog-1"), first.items.map { it.id.sourcePostId })
        assertTrue(first.nextPageToken?.startsWith("theoria-group-v1:") == true)
        assertEquals(listOf("cat-2"), second.items.map { it.id.sourcePostId })
        assertEquals(null, second.nextPageToken)
        assertEquals(
            listOf(setOf("landscape", "cat"), setOf("landscape", "dog"), setOf("landscape", "cat")),
            adapter.calls.map { call -> call.first.includeTags.toSet() },
        )
        assertEquals(listOf(null, null, "cat-next"), adapter.calls.map { call -> call.second })
    }

    @Test
    fun `provider calls run off the caller's thread by default (ADR 0011)`() {
        var providerDispatcher: ContinuationInterceptor? = null
        val adapter = object : SourceAdapter by FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), emptyList()) {
            override suspend fun search(query: Query, pageToken: String?): Page<Post> {
                providerDispatcher = currentCoroutineContext()[ContinuationInterceptor]
                return Page(emptyList(), null)
            }
        }

        runBlocking { UnifiedSearchOrchestrator(mapOf(adapter.sourceKey to adapter)).searchSource(adapter, sampleQuery(), null) }

        assertSame(Dispatchers.Default, providerDispatcher)
    }

    @Test
    fun `a page that arrived in time stays answered when annotation outlasts the source timeout (ADR 0011)`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU, supportedCapabilities(), listOf(post(SourceKey.GELBOORU, "ready")))
        val orchestrator = UnifiedSearchOrchestrator(
            mapOf(adapter.sourceKey to adapter), sourceTimeoutMs = 100L, EmptyCoroutineContext,
            annotateListing = { posts -> delay(1_000L); posts },
        )

        val result = orchestrator.search(sampleQuery(), setOf(adapter.sourceKey), emptyMap(), emptyMap())

        assertEquals(SourceRunState.SUCCESS, result.statuses.single().state)
        assertEquals(listOf("ready"), result.items.map { it.id.sourcePostId })
    }

    @Test
    fun `annotations reach the merge so a picture two sources list appears once (ADR 0011)`() = runTest {
        val gelbooru = FakeAdapter(SourceKey.GELBOORU, supportedCapabilities(), listOf(post(SourceKey.GELBOORU, "g")))
        val pixiv = FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), listOf(post(SourceKey.PIXIV, "p")))
        val orchestrator = UnifiedSearchOrchestrator(
            mapOf(gelbooru.sourceKey to gelbooru, pixiv.sourceKey to pixiv), providerContext = EmptyCoroutineContext,
            annotateListing = { posts -> posts.map { it.copy(pictureHash = 42L) } },
        )

        val result = orchestrator.search(sampleQuery(), setOf(gelbooru.sourceKey, pixiv.sourceKey), emptyMap(), emptyMap())

        assertEquals(1, result.items.foldedByFile().posts.size)
    }

    @Test
    fun `excludes source when capability does not support selected sort`() = runTest {
        val query = Query(
            mode = QueryMode.Unified,
            includeTerms = listOf(SearchTerm("landscape")),
            excludeTerms = emptyList(),
            sort = SortMode.TOP,
            dateRange = null,
        )
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to FakeAdapter(
                    sourceKey = SourceKey.PIXIV,
                    capabilities = supportedCapabilities().copy(supportsSortTop = false),
                    posts = listOf(post(SourceKey.PIXIV, "1")),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    sourceKey = SourceKey.GELBOORU,
                    capabilities = supportedCapabilities(),
                    posts = listOf(post(SourceKey.GELBOORU, "2")),
                ),
            )
        )

        val result = orchestrator.search(
            query = query,
            enabledSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 0.5, SourceKey.GELBOORU to 0.5),
        )

        assertEquals(1, result.items.size)
        val pixivStatus = result.statuses.first { it.source == SourceKey.PIXIV }
        assertEquals(SourceRunState.EXCLUDED, pixivStatus.state)
        assertTrue(CapabilityExclusionReason.SORT_UNSUPPORTED in pixivStatus.exclusionReasons)
    }

    @Test
    fun `interleaves successful sources with weights`() = runTest {
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to FakeAdapter(
                    sourceKey = SourceKey.PIXIV,
                    capabilities = supportedCapabilities(),
                    posts = listOf(post(SourceKey.PIXIV, "p1"), post(SourceKey.PIXIV, "p2"), post(SourceKey.PIXIV, "p3")),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    sourceKey = SourceKey.GELBOORU,
                    capabilities = supportedCapabilities(),
                    posts = listOf(post(SourceKey.GELBOORU, "g1"), post(SourceKey.GELBOORU, "g2")),
                ),
            )
        )

        val result = orchestrator.search(
            query = sampleQuery(),
            enabledSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 0.75, SourceKey.GELBOORU to 0.25),
        )

        assertEquals(
            listOf("p1", "g1", "p2", "p3", "g2"),
            result.items.map { it.id.sourcePostId },
        )
        assertEquals(2, result.statuses.count { it.state == SourceRunState.SUCCESS })
    }

    @Test
    fun `explicit zero weight is not replaced by an equal share`() = runTest {
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to FakeAdapter(
                    sourceKey = SourceKey.PIXIV,
                    capabilities = supportedCapabilities(),
                    posts = listOf(post(SourceKey.PIXIV, "p1"), post(SourceKey.PIXIV, "p2")),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    sourceKey = SourceKey.GELBOORU,
                    capabilities = supportedCapabilities(),
                    posts = listOf(post(SourceKey.GELBOORU, "g1"), post(SourceKey.GELBOORU, "g2")),
                ),
            ),
        )

        val result = orchestrator.search(
            query = sampleQuery(),
            enabledSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 1.0, SourceKey.GELBOORU to 0.0),
        )

        assertEquals(
            listOf("p1", "p2", "g1", "g2"),
            result.items.map { post -> post.id.sourcePostId },
        )
    }

    @Test
    fun `uses query override only for targeted source`() = runTest {
        val pixivAdapter = FakeAdapter(
            sourceKey = SourceKey.PIXIV,
            capabilities = supportedCapabilities(),
            posts = listOf(post(SourceKey.PIXIV, "p1")),
        )
        val gelbooruAdapter = FakeAdapter(
            sourceKey = SourceKey.GELBOORU,
            capabilities = supportedCapabilities(),
            posts = listOf(post(SourceKey.GELBOORU, "g1")),
        )
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to pixivAdapter,
                SourceKey.GELBOORU to gelbooruAdapter,
            )
        )
        val query = sampleQuery()
        val override = query.withIncludeTermsAsRequired(listOf(SearchTerm("gelbooru_tag")))

        orchestrator.search(
            query = query,
            enabledSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 0.5, SourceKey.GELBOORU to 0.5),
            queryOverridesBySource = mapOf(SourceKey.GELBOORU to override),
        )

        assertEquals(listOf("landscape"), pixivAdapter.lastSearchQuery?.includeTags)
        assertEquals(listOf("gelbooru_tag"), gelbooruAdapter.lastSearchQuery?.includeTags)
    }

    @Test
    fun `unified fanout sends only portable general tags to source adapters`() = runTest {
        val adapter = FakeAdapter(
            sourceKey = SourceKey.GELBOORU,
            capabilities = supportedCapabilities(),
            posts = listOf(post(SourceKey.GELBOORU, "g1")),
        )
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(SourceKey.GELBOORU to adapter),
        )
        val query = Query(
            mode = QueryMode.Unified,
            includeTerms = listOf(
                SearchTerm("landscape"),
                SearchTerm("najar", SearchFacet.ARTIST, sourceNamespace = "artist"),
                SearchTerm("x-ray", SearchFacet.TAG, sourceNamespace = "female"),
            ),
            excludeTerms = listOf(
                SearchTerm("lowres"),
                SearchTerm("rei", SearchFacet.CHARACTER, sourceNamespace = "character"),
            ),
            sort = SortMode.NEWEST,
            dateRange = null,
        )

        orchestrator.search(
            query = query,
            enabledSources = setOf(SourceKey.GELBOORU),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.GELBOORU to 1.0),
        )

        assertEquals(listOf(SearchTerm("landscape")), adapter.lastSearchQuery?.includeTerms)
        assertEquals(listOf(SearchTerm("lowres")), adapter.lastSearchQuery?.excludeTerms)
    }

    @Test
    fun `applies exclude tags client side when source excludes are unsupported`() = runTest {
        val pixivAdapter = FakeAdapter(
            sourceKey = SourceKey.PIXIV,
            capabilities = supportedCapabilities().copy(supportsExcludeTagsServerSide = false),
            posts = listOf(
                post(SourceKey.PIXIV, "p1", tags = listOf("landscape", "safe")),
                post(SourceKey.PIXIV, "p2", tags = listOf("landscape", "nsfw")),
            ),
        )
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(SourceKey.PIXIV to pixivAdapter)
        )
        val query = Query(
            mode = QueryMode.Unified,
            includeTerms = listOf(SearchTerm("landscape")),
            excludeTerms = listOf(SearchTerm("nsfw")),
            sort = SortMode.NEWEST,
            dateRange = null,
        )

        val result = orchestrator.search(
            query = query,
            enabledSources = setOf(SourceKey.PIXIV),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 1.0),
        )

        assertEquals(1, result.items.size)
        assertEquals("p1", result.items.first().id.sourcePostId)
        assertEquals(SourceRunState.SUCCESS, result.statuses.single().state)
        assertTrue(pixivAdapter.lastSearchQuery?.excludeTags?.isEmpty() == true)
    }

    @Test
    fun `an excluded tag matches however the source spells it`() = runTest {
        for ((source, spelling) in listOf(SourceKey.PIXIV to "Long Hair", SourceKey.IWARA to "long_hair", SourceKey.RULE34PAHEAL to "Long_Hair")) {
            val adapter = FakeAdapter(source, supportedCapabilities().copy(supportsExcludeTagsServerSide = false),
                listOf(post(source, "kept", listOf("longhair")), post(source, "left out", listOf(spelling))))
            val query = sampleQuery().copy(excludeTerms = listOf(SearchTerm("long hair")))
            val orchestrator = testOrchestrator(mapOf(source to adapter))

            val unified = orchestrator.search(query, setOf(source), emptyMap(), emptyMap()).items
            val single = orchestrator.searchSource(adapter, query.copy(mode = QueryMode.Source(source)), null).items

            assertEquals(source.id, listOf("kept"), unified.map { it.id.sourcePostId })
            assertEquals(source.id, listOf("kept"), single.map { it.id.sourcePostId })
        }
    }

    @Test
    fun `propagates typed source failure reason`() = runTest {
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to FakeAdapter(
                    sourceKey = SourceKey.PIXIV,
                    capabilities = supportedCapabilities(),
                    posts = emptyList(),
                    error = SourceAdapterException(
                        reason = SourceFailureReason.AUTH_REQUIRED,
                        message = "missing credentials",
                    ),
                )
            )
        )

        val result = orchestrator.search(
            query = sampleQuery(),
            enabledSources = setOf(SourceKey.PIXIV),
            pageTokens = emptyMap(),
            weights = mapOf(SourceKey.PIXIV to 1.0),
        )

        val status = result.statuses.single()
        assertEquals(SourceRunState.FAILED, status.state)
        assertEquals(SourceFailureReason.AUTH_REQUIRED, status.failureReason)
    }

    @Test
    fun `propagates source cancellation instead of publishing a failed source`() = runTest {
        val expected = CancellationException("search superseded")
        val orchestrator = testOrchestrator(
            adaptersBySource = mapOf(
                SourceKey.PIXIV to FakeAdapter(
                    sourceKey = SourceKey.PIXIV,
                    capabilities = supportedCapabilities(),
                    posts = emptyList(),
                    error = expected,
                ),
            ),
        )

        var thrown: CancellationException? = null
        try {
            orchestrator.search(
                query = sampleQuery(),
                enabledSources = setOf(SourceKey.PIXIV),
                pageTokens = emptyMap(),
                weights = mapOf(SourceKey.PIXIV to 1.0),
            )
        } catch (error: CancellationException) {
            thrown = error
        }

        assertEquals(expected.message, thrown?.message)
    }

    @Test
    fun `a file two sources host appears once, from the source interleaved first (ADR 0011)`() = runTest {
        val mirrored = "0123456789abcdef0123456789abcdef"
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.DANBOORU to FakeAdapter(
                    SourceKey.DANBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.DANBOORU, "d1").copy(contentHash = mirrored), post(SourceKey.DANBOORU, "d2")),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.GELBOORU, "g1"), post(SourceKey.GELBOORU, "g2").copy(contentHash = mirrored)),
                ),
            ),
        )

        val result = orchestrator.search(
            sampleQuery(), setOf(SourceKey.DANBOORU, SourceKey.GELBOORU), emptyMap(), emptyMap(),
        )

        assertEquals(listOf("d1", "g1", "d2"), result.items.foldedByFile().posts.map { it.id.sourcePostId })
    }

    @Test
    fun `a date search keeps the copy of a file that is in range (ADR 0011)`() = runTest {
        val mirrored = "0123456789abcdef0123456789abcdef"
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.DANBOORU to FakeAdapter(
                    SourceKey.DANBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.DANBOORU, "early").copy(contentHash = mirrored, createdAtEpochMs = 10)),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.GELBOORU, "inRange").copy(contentHash = mirrored, createdAtEpochMs = 60)),
                ),
            ),
        )

        val result = orchestrator.search(
            sampleQuery().copy(dateRange = DateRange.Between(fromEpochMs = 50, toEpochMs = null)),
            setOf(SourceKey.DANBOORU, SourceKey.GELBOORU), emptyMap(), emptyMap(),
        )

        assertEquals(listOf("inRange"), result.items.map { it.id.sourcePostId })
    }

    @Test
    fun `an Animated search keeps the animated copy of a file whose still it leaves out (ADR 0011)`() = runTest {
        val mirrored = "0123456789abcdef0123456789abcdef"
        val still = post(SourceKey.DANBOORU, "still").copy(contentHash = mirrored)
        val moving = post(SourceKey.GELBOORU, "moving").copy(contentHash = mirrored, isVideo = true)
        val orchestrator = testOrchestrator(
            listOf(still, moving).associate { it.id.source to FakeAdapter(it.id.source, supportedCapabilities(), listOf(it)) },
            keptByMedia = { posts, query -> if (query.media == MediaFilter.ANIMATED) posts.filter(Post::isVideo) else posts },
        )

        val result = orchestrator.search(sampleQuery().copy(media = MediaFilter.ANIMATED), setOf(still.id.source, moving.id.source), emptyMap(), emptyMap())

        assertEquals(listOf(moving.id), result.items.map { it.id })
    }

    @Test
    fun `a slow source's copy of a file already shown is left out`() = runTest {
        val mirrored = "0123456789abcdef0123456789abcdef"
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.DANBOORU to FakeAdapter(
                    SourceKey.DANBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.DANBOORU, "fast").copy(contentHash = mirrored)),
                ),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(),
                    listOf(post(SourceKey.GELBOORU, "copy").copy(contentHash = mirrored), post(SourceKey.GELBOORU, "new")),
                    delayMs = 10_000L,
                ),
            ),
        )

        val result = orchestrator.search(
            sampleQuery(), setOf(SourceKey.DANBOORU, SourceKey.GELBOORU), emptyMap(), emptyMap(), onPartial = {},
        )

        assertEquals(listOf("fast", "new"), result.items.foldedByFile().posts.map { it.id.sourcePostId })
    }

    @Test
    fun `a slow source never holds back results and only appends below them (ADR 0011)`() = runTest {
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.PIXIV to FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), listOf(post(SourceKey.PIXIV, "fast"))),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(), listOf(post(SourceKey.GELBOORU, "slow")), delayMs = 10_000L,
                ),
            ),
        )
        val published = mutableListOf<Pair<Long, List<String>>>()

        val result = orchestrator.search(
            sampleQuery(), setOf(SourceKey.PIXIV, SourceKey.GELBOORU), emptyMap(), emptyMap(),
            onPartial = { partial -> published += currentTime to partial.items.map { it.id.sourcePostId } },
        )

        assertEquals(listOf(400L to listOf("fast")), published)
        assertEquals(listOf("fast", "slow"), result.items.map { it.id.sourcePostId })
        assertEquals(10_000L, currentTime)
    }

    @Test
    fun `sources answering together are interleaved without a partial publication (ADR 0011)`() = runTest {
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.PIXIV to FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), listOf(post(SourceKey.PIXIV, "a"))),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(), listOf(post(SourceKey.GELBOORU, "b")), delayMs = 200L,
                ),
            ),
        )
        var partials = 0

        val result = orchestrator.search(
            sampleQuery(), setOf(SourceKey.PIXIV, SourceKey.GELBOORU), emptyMap(), emptyMap(), onPartial = { partials++ },
        )

        assertEquals(0, partials)
        assertEquals(2, result.items.size)
    }

    @Test
    fun `a source failing late keeps the published results and reports its failure`() = runTest {
        val orchestrator = testOrchestrator(
            mapOf(
                SourceKey.PIXIV to FakeAdapter(SourceKey.PIXIV, supportedCapabilities(), listOf(post(SourceKey.PIXIV, "kept"))),
                SourceKey.GELBOORU to FakeAdapter(
                    SourceKey.GELBOORU, supportedCapabilities(), emptyList(),
                    error = SourceAdapterException(SourceFailureReason.NETWORK, "down"), delayMs = 5_000L,
                ),
            ),
        )

        val result = orchestrator.search(
            sampleQuery(), setOf(SourceKey.PIXIV, SourceKey.GELBOORU), emptyMap(), emptyMap(), onPartial = {},
        )

        assertEquals(listOf("kept"), result.items.map { it.id.sourcePostId })
        assertEquals(SourceRunState.FAILED, result.statuses.single { it.source == SourceKey.GELBOORU }.state)
    }

    private fun sampleQuery(): Query {
        return Query(
            mode = QueryMode.Unified,
            includeTerms = listOf(SearchTerm("landscape")),
            excludeTerms = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }

    private fun post(source: SourceKey, id: String, tags: List<String> = listOf("landscape")): Post {
        return Post(
            id = PostId(source, id),
            preview = ImageRef(url = "https://example.com/$id.jpg", localPath = null, mime = "image/jpeg"),
            full = null,
            pageUrl = null,
            width = 100,
            height = 100,
            canonicalTags = tags,
            rawTags = tags,
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    private fun supportedCapabilities(): SourceCapabilities {
        return SourceCapabilities(
            supportsSortNewest = true,
            supportsSortPopular = true,
            supportsSortTop = true,
            supportsSortRandom = true,
            supportsExcludeTagsServerSide = true,
            mediaLinksExpire = false,
            listingOmitsPages = false,
        )
    }

    private class FakeAdapter(
        sourceKey: SourceKey,
        capabilities: SourceCapabilities,
        posts: List<Post>,
        error: Throwable? = null,
        delayMs: Long = 0L,
    ) : FakeSourceAdapter(
        sourceKey,
        capabilities,
        onSearch = { _, _ ->
            delay(delayMs)
            if (error != null) throw error
            Page(items = posts, nextPageToken = null)
        },
        onResolve = { id -> posts.firstOrNull { it.id == id } },
    ) {
        val lastSearchQuery: Query? get() = searches.lastOrNull()?.query
    }

    private inner class BranchingAdapter : FakeSourceAdapter(SourceKey.PIXIV, supportedCapabilities()) {
        val calls: List<Pair<Query, String?>> get() = searches.map { it.query to it.pageToken }

        init {
            onSearch = { query, pageToken ->
                when {
                    "cat" in query.includeTags && pageToken == null -> Page(
                        items = listOf(post(SourceKey.PIXIV, "cat-1", listOf("landscape", "cat"))),
                        nextPageToken = "cat-next",
                    )
                    "cat" in query.includeTags -> Page(
                        items = listOf(post(SourceKey.PIXIV, "cat-2", listOf("landscape", "cat"))),
                        nextPageToken = null,
                    )
                    else -> Page(
                        items = listOf(
                            post(SourceKey.PIXIV, "dog-1", listOf("landscape", "dog")),
                            post(SourceKey.PIXIV, "not-a-match", listOf("portrait")),
                        ),
                        nextPageToken = null,
                    )
                }
            }
        }
    }
}

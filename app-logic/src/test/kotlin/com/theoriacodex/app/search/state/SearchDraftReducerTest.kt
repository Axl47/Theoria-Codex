package com.theoriacodex.app.search.state

import com.theoriacodex.app.search.searchContinuation
import com.theoriacodex.app.search.SearchAutocompleteResult
import com.theoriacodex.app.search.UNIFIED_SCOPED_INPUT_BLOCKED_MESSAGE
import com.theoriacodex.app.search.UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.NhentaiLanguageFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchDraftReducerTest {
    private val available = SourceKey.builtIns.toSet()
    private val artist = FacetedSearchScope(SearchFacet.ARTIST, "artist")
    private val character = FacetedSearchScope(SearchFacet.CHARACTER, "character")
    private val tag = FacetedSearchScope(SearchFacet.TAG, "tag")
    private val female = FacetedSearchScope(SearchFacet.TAG, "female")
    private val series = FacetedSearchScope(SearchFacet.SERIES, "parody")
    private val scopes = listOf(FacetedSearchScope.All, tag, female, artist, character, series)

    @Test
    fun `clearing the draft keeps the current mode and media (ADR 0079)`() {
        val applied = query(QueryMode.Source(SourceKey.PIXIV), listOf(SearchTerm("applied")))
        val edited = SearchDraftReducer.edit(
            state(applied).copy(
                query = state(applied).query.copy(draft = applied.withIncludeTermsAsRequired(applied.includeTerms + SearchTerm("draft"))),
            ),
            SearchAction.SetMedia(MediaFilter.ANIMATED),
        )

        val cleared = SearchDraftReducer.clearDraft(edited).state

        assertEquals(QueryMode.Source(SourceKey.PIXIV), cleared.query.draft.mode)
        assertEquals(MediaFilter.ANIMATED, cleared.query.draft.media)
        assertTrue(cleared.query.draft.includeTerms.isEmpty())
    }

    @Test
    fun `a saved group joins as one new group without repeating required tags`() {
        val draft = query(QueryMode.Unified, listOf(SearchTerm("sea")))

        val added = SearchDraftReducer.addIncludeGroup(state(draft), listOf(SearchTerm("sea"), SearchTerm("sky"), SearchTerm("cloud")))
        val repeated = SearchDraftReducer.addIncludeGroup(state(draft), listOf(SearchTerm("sea")))

        assertEquals(
            listOf(SearchTermGroup.single(SearchTerm("sea")), SearchTermGroup(listOf(SearchTerm("sky"), SearchTerm("cloud")))),
            added.state.query.draft.effectiveIncludeTermGroups,
        )
        assertFalse(repeated.accepted)
    }

    @Test
    fun `restoring terms undoes a removal exactly, keeping group order and exclusions`() {
        val groups = listOf(
            SearchTermGroup(listOf(SearchTerm("rin"), SearchTerm("aoi"))),
            SearchTermGroup.single(SearchTerm("mika")),
        )
        val excluded = listOf(SearchTerm("sketch"))
        val draft = query(QueryMode.Source(SourceKey.PIXIV), emptyList()).withIncludeTermGroups(groups).copy(excludeTerms = excluded)
        val removed = SearchDraftReducer.removeIncludeGroup(state(draft), 0).state

        val restored = SearchDraftReducer.restoreTerms(removed, groups, excluded).state.query.draft

        assertEquals(groups, restored.effectiveIncludeTermGroups)
        assertEquals(excluded, restored.excludeTerms)
    }

    @Test
    fun `mode selection restores per-mode query and rejects unavailable source`() {
        val restored = query(QueryMode.Source(SourceKey.PIXIV), listOf(SearchTerm("saved")))
        val withHistory = state().let { it.copy(query = it.query.copy(
            availableSources = listOf(SourceKey.PIXIV),
            appliedByMode = mapOf(modeKey(restored.mode) to restored),
        )) }

        val selected = SearchDraftReducer.selectMode(withHistory, restored.mode).state
        val rejected = SearchDraftReducer.selectMode(selected, QueryMode.Source(SourceKey.GELBOORU)).state

        assertEquals(restored, selected.query.draft)
        assertEquals(QueryMode.Unified, rejected.query.draft.mode)
    }

    @Test
    fun `a source that leaves takes its terms from the draft and the applied search but not the typed input (ADR 0079)`() {
        val pixiv = query(
            QueryMode.Source(SourceKey.PIXIV),
            listOf(SearchTerm("portable"), SearchTerm("artist", SearchFacet.ARTIST, "artist")),
        )
        val initial = state(pixiv).let {
            it.copy(suggestions = it.suggestions.copy(input = "half typed", inputError = "Pick a suggested tag"))
        }

        val reconciled = SearchDraftReducer.reconcileEnvironment(
            initial, listOf(SourceKey.GELBOORU), setOf(SourceKey.GELBOORU), emptyMap(), emptyMap(), emptyMap(),
        )

        assertEquals(SearchSourceScope.GlobalUnified, reconciled.query.draftSourceScope)
        assertEquals(SearchSourceScope.GlobalUnified, reconciled.query.appliedSourceScope)
        assertEquals(listOf(SearchTerm("portable")), reconciled.query.draft.includeTerms)
        assertEquals(listOf(SearchTerm("portable")), reconciled.query.applied.includeTerms)
        assertEquals("half typed", reconciled.suggestions.input)
        assertEquals("Pick a suggested tag", reconciled.suggestions.inputError)

        val gelbooru = query(QueryMode.Source(SourceKey.GELBOORU), listOf(SearchTerm("kept")))
        val split = initial.copy(
            query = initial.query.copy(applied = gelbooru, appliedSourceScope = SearchSourceScope.Single(SourceKey.GELBOORU)),
        )
        val splitReconciled = SearchDraftReducer.reconcileEnvironment(
            split, listOf(SourceKey.GELBOORU), setOf(SourceKey.GELBOORU), emptyMap(), emptyMap(), emptyMap(),
        )

        assertEquals(SearchSourceScope.GlobalUnified, splitReconciled.query.draftSourceScope)
        assertEquals(SearchSourceScope.Single(SourceKey.GELBOORU), splitReconciled.query.appliedSourceScope)
        assertEquals(gelbooru, splitReconciled.query.applied)
    }

    @Test
    fun `a group added at once keeps only general tags, so it suits every source (ADR 0079)`() {
        val artist = SearchTerm("someone", SearchFacet.ARTIST, "artist")

        val sourceOwned = SearchTerm("scenery", SearchFacet.TAG, "meta")

        val added = SearchDraftReducer.addIncludeGroup(state(), listOf(SearchTerm("cat"), sourceOwned, artist))
        val rejected = SearchDraftReducer.addIncludeGroup(state(), listOf(artist, sourceOwned))

        assertEquals(listOf(SearchTermGroup(listOf(SearchTerm("cat")))), added.state.query.draft.effectiveIncludeTermGroups)
        assertFalse(rejected.accepted)
    }

    @Test
    fun `holding sources edits legacy unified selection and can collapse to one source`() {
        val initial = state().copy(query = state().query.copy(
            draftSourceScope = SearchSourceScope.GlobalUnified,
            unifiedSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
        ))
        val reduced = SearchDraftReducer.toggleTemporarySource(initial, SourceKey.GELBOORU)
        assertTrue(reduced.accepted)
        assertEquals(SearchSourceScope.Single(SourceKey.PIXIV), reduced.state.query.draftSourceScope)
        assertEquals(QueryMode.Source(SourceKey.PIXIV), reduced.state.query.draft.mode)
    }

    @Test
    fun `temporary source transitions preserve portable terms and drop source-owned terms`() {
        val source = query(
            QueryMode.Source(SourceKey.PIXIV),
            listOf(SearchTerm("portable"), SearchTerm("artist", SearchFacet.ARTIST, "artist")),
        )
        val initial = state(source).copy(
            query = state(source).query.copy(draftSourceScope = SearchSourceScope.Single(SourceKey.PIXIV)),
        )

        val temporary = SearchDraftReducer.toggleTemporarySource(initial, SourceKey.GELBOORU).state
        val collapsed = SearchDraftReducer.toggleTemporarySource(temporary, SourceKey.GELBOORU).state

        assertEquals(SearchSourceScope.Temporary(listOf(SourceKey.GELBOORU, SourceKey.PIXIV)), temporary.query.draftSourceScope)
        assertEquals(QueryMode.Unified, temporary.query.draft.mode)
        assertEquals(listOf(SearchTerm("portable")), temporary.query.draft.includeTerms)
        assertEquals(SearchSourceScope.Single(SourceKey.PIXIV), collapsed.query.draftSourceScope)
        assertEquals(QueryMode.Source(SourceKey.PIXIV), collapsed.query.draft.mode)
    }

    @Test
    fun `prepare tag search normalizes duplicates clears content and rejects invalid requests`() {
        val dirty = state().copy(
            content = SearchContentUiState(cards = FeedCards(listOf(post(SourceKey.PIXIV))), continuation = searchContinuation(more = true)),
        )
        val prepared = SearchDraftReducer.prepareTagSearch(
            dirty,
            includeTermGroups = listOf(
                SearchTermGroup.single(SearchTerm(" fresh ")),
                SearchTermGroup.single(SearchTerm("fresh")),
            ),
            excludeTerms = listOf(SearchTerm("blocked"), SearchTerm("fresh")),
            mode = QueryMode.Source(SourceKey.PIXIV),
        )

        assertTrue(prepared.accepted)
        assertEquals(listOf("fresh"), prepared.state.query.draft.includeTags)
        assertEquals(listOf("blocked"), prepared.state.query.draft.excludeTags)
        assertEquals(SortMode.NEWEST, prepared.state.query.draft.sort)
        assertTrue(prepared.state.content.results.isEmpty())
        assertFalse(SearchDraftReducer.prepareTagSearch(state(), emptyList(), emptyList(), QueryMode.Unified).accepted)
        assertFalse(SearchDraftReducer.prepareTagSearch(state(available = setOf(SourceKey.PIXIV)), listOf(SearchTermGroup.single(SearchTerm("x"))), emptyList(), QueryMode.Source(SourceKey.GELBOORU)).accepted)
    }

    @Test
    fun `tag search keeps typed terms and or groups`() {
        val artist = SearchTerm("mika", SearchFacet.ARTIST)
        val either = SearchTermGroup(listOf(SearchTerm("sea"), SearchTerm("snow")))
        val prepared = SearchDraftReducer.prepareTagSearch(
            state(), listOf(SearchTermGroup.single(artist), either), emptyList(),
            QueryMode.Source(SourceKey.PIXIV),
        )
        assertEquals(listOf(SearchTermGroup.single(artist), either), prepared.state.query.draft.effectiveIncludeTermGroups)
    }

    @Test
    fun `only a typed tag from another source reports what the switch would drop (ADR 0079)`() {
        val artist = SearchTerm("mika", SearchFacet.ARTIST)
        val hidden = SearchTerm("rin", SearchFacet.CHARACTER)
        val draft = query(QueryMode.Source(SourceKey.PIXIV), listOf(artist, SearchTerm("sea")))
            .copy(excludeTerms = listOf(hidden, SearchTerm("rain")))
        val typed = SearchTerm("aoi", SearchFacet.ARTIST)

        assertEquals(listOf(artist, hidden), SearchDraftReducer.termsLostToPostTerm(draft, SourceKey.GELBOORU, typed))
        assertEquals(emptyList<SearchTerm>(), SearchDraftReducer.termsLostToPostTerm(draft, SourceKey.PIXIV, typed))
        assertEquals(emptyList<SearchTerm>(), SearchDraftReducer.termsLostToPostTerm(draft, SourceKey.GELBOORU, SearchTerm("sky")))
        val added = SearchDraftReducer.addPostTerm(
            state(draft, available = setOf(SourceKey.PIXIV, SourceKey.GELBOORU)), post(SourceKey.GELBOORU), typed, excluded = false,
        ).state.query.draft
        assertFalse(artist in added.includeTerms)
        assertFalse(hidden in added.excludeTerms)
    }

    @Test
    fun `post tags join a group of their type, even on sources that validate typed input (ADR 0079)`() {
        val draft = query(QueryMode.Source(SourceKey.GELBOORU), listOf(SearchTerm("sea"), SearchTerm("mika", SearchFacet.ARTIST)))

        val joined = SearchDraftReducer.addKnownIncludeAlternative(state(draft), SourceKey.GELBOORU, 0, SearchTerm("snow", SearchFacet.TAG, "tag"))
        assertTrue(joined.accepted)
        assertEquals(listOf(SearchTerm("sea"), SearchTerm("snow")), joined.state.query.draft.effectiveIncludeTermGroups[0].terms)

        assertEquals(null, SearchDraftReducer.postTermForGroup(draft, SourceKey.GELBOORU, 0, SearchTerm("aoi", SearchFacet.ARTIST)))
        assertEquals(null, SearchDraftReducer.postTermForGroup(draft, SourceKey.PIXIV, 1, SearchTerm("aoi", SearchFacet.ARTIST)))
        assertEquals(null, SearchDraftReducer.postTermForGroup(draft, SourceKey.GELBOORU, 0, SearchTerm("sea")))
    }

    @Test
    fun `include alternatives stay in one OR group and can become required (ADR 0079)`() {
        val initial = state(query(QueryMode.Source(SourceKey.PIXIV), listOf(SearchTerm("tag1"))))
        val grouped = SearchDraftReducer.addIncludeAlternative(initial, 0, SearchTerm("tag2"))
        val required = SearchDraftReducer.splitIncludeAlternative(grouped.state, 0, SearchTerm("tag2"))

        assertTrue(grouped.accepted)
        assertEquals(
            listOf(SearchTermGroup(listOf(SearchTerm("tag1"), SearchTerm("tag2")))),
            grouped.state.query.draft.effectiveIncludeTermGroups,
        )
        assertEquals(
            listOf(SearchTermGroup.single(SearchTerm("tag1")), SearchTermGroup.single(SearchTerm("tag2"))),
            required.state.query.draft.effectiveIncludeTermGroups,
        )
    }

    @Test
    fun `Gelbooru alternatives retain exact suggestion validation`() {
        val query = query(QueryMode.Source(SourceKey.GELBOORU), listOf(SearchTerm("landscape")))
        val initial = state(query).copy(
            suggestions = SearchSuggestionsUiState(
                autocomplete = listOf(TagSuggestion("blue_hair", "tag", 10)),
                searchedTags = listOf(SearchTerm("night_sky")),
            ),
        )

        val rejected = SearchDraftReducer.addIncludeAlternative(initial, 0, SearchTerm("portrait"))
        val accepted = SearchDraftReducer.addIncludeAlternative(initial, 0, SearchTerm("blue hair"))

        assertFalse(rejected.accepted)
        assertTrue(accepted.accepted)
        assertTrue(SearchDraftReducer.addIncludeAlternative(initial, 0, SearchTerm("night_sky")).accepted)
        assertEquals(
            listOf(SearchTerm("landscape"), SearchTerm("blue_hair")),
            accepted.state.query.draft.includeTerms,
        )
    }

    @Test
    fun `an autocomplete result with only a searched Gelbooru tag can commit its input (ADR 0079)`() {
        val result = SearchAutocompleteResult(
            input = "night_sky",
            selectedScope = FacetedSearchScope.All,
            searchedTags = listOf(SearchTerm("night_sky")),
        )

        assertTrue(state(query(QueryMode.Source(SourceKey.GELBOORU))).withAutocompleteResult(result).suggestions.canCommitInput)
    }

    @Test
    fun `gelbooru input requires an exact suggestion and canonicalizes spaces (ADR 0008)`() {
        val gelbooru = state(query(QueryMode.Source(SourceKey.GELBOORU))).copy(
            suggestions = SearchSuggestionsUiState(
                autocomplete = listOf(TagSuggestion("blue_hair", "tag", 10)),
            ),
        )

        val rejected = SearchDraftReducer.commitInput(gelbooru, "portrait")
        val accepted = SearchDraftReducer.commitInput(gelbooru, "blue hair")
        val excluded = SearchDraftReducer.commitInput(gelbooru, "-blue hair")

        assertFalse(rejected.accepted)
        assertTrue(rejected.state.validationMessage.orEmpty().contains("Gelbooru", true))
        assertEquals(listOf("blue_hair"), accepted.state.query.draft.includeTags)
        assertEquals(listOf("blue_hair"), excluded.state.query.draft.excludeTags)
    }

    @Test
    fun `pixiv and iwara input use suggested canonical tags while faceted sources retain typed scope`() {
        listOf(SourceKey.PIXIV, SourceKey.IWARA).forEach { source ->
            val input = state(query(QueryMode.Source(source))).copy(
                suggestions = SearchSuggestionsUiState(
                    autocomplete = listOf(TagSuggestion("blue_hair", "tag", 10)),
                ),
            )
            assertEquals(
                listOf("blue_hair"),
                SearchDraftReducer.commitInput(input, "blue hair").state.query.draft.includeTags,
            )
        }
        val faceted = state(query(QueryMode.Source(SourceKey.HITOMI))).copy(
            query = state(query(QueryMode.Source(SourceKey.HITOMI))).query.copy(scopesBySource = mapOf(SourceKey.HITOMI to scopes)),
            suggestions = SearchSuggestionsUiState(
                autocomplete = listOf(TagSuggestion("blue_hair", "tag", 10)),
            ),
        )
        assertEquals(
            listOf(SearchTerm("blue hair")),
            SearchDraftReducer.commitInput(faceted, "blue hair").state.query.draft.includeTerms,
        )
    }

    @Test
    fun `typed pixiv translations commit the native tag they label (ADR 0079)`() {
        val pixiv = state(query(QueryMode.Source(SourceKey.PIXIV))).copy(
            suggestions = SearchSuggestionsUiState(
                autocomplete = listOf(TagSuggestion("初音ミク", "tag", null, alternateText = "Hatsune Miku")),
            ),
        )

        assertEquals(
            listOf("初音ミク"),
            SearchDraftReducer.commitInput(pixiv, "hatsune miku").state.query.draft.includeTags,
        )
        assertEquals(
            listOf("初音ミク"),
            SearchDraftReducer.commitInput(pixiv, "-Hatsune Miku").state.query.draft.excludeTags,
        )
    }

    @Test
    fun `nhentai language and full color filters replace only typed filter terms`() {
        val artistChinese = SearchTerm("chinese", SearchFacet.ARTIST, "artist")
        val artistColor = SearchTerm("full color", SearchFacet.ARTIST, "artist")
        val draft = query(
            QueryMode.Source(SourceKey.NHENTAI),
            listOf(artistChinese, artistColor, SearchTerm("japanese", SearchFacet.LANGUAGE, "language")),
        )
        val language = SearchDraftReducer.setNhentaiLanguage(state(draft), NhentaiLanguageFilter.CHINESE).state
        val colored = SearchDraftReducer.setNhentaiFullColor(language, true).state
        val cleared = SearchDraftReducer.setNhentaiFullColor(colored, false).state

        assertTrue(artistChinese in language.query.draft.includeTerms)
        assertTrue(artistColor in language.query.draft.includeTerms)
        assertTrue(SearchTerm("chinese", SearchFacet.LANGUAGE, "language") in language.query.draft.includeTerms)
        assertEquals(NhentaiLanguageFilter.CHINESE, language.query.nhentaiLanguageFilter)
        assertTrue(colored.query.nhentaiFullColorFilter)
        assertFalse(cleared.query.nhentaiFullColorFilter)
        assertTrue(artistColor in cleared.query.draft.includeTerms)
    }

    @Test
    fun `direct nhentai id ignores language and full color filters but rejects exclusions`() {
        val base = query(
            QueryMode.Source(SourceKey.NHENTAI),
            listOf(
                SearchTerm("634609"),
                SearchTerm("english", SearchFacet.LANGUAGE, "language"),
                SearchTerm("full color", SearchFacet.TAG, "tag"),
            ),
        )

        assertEquals("634609", SearchDraftReducer.directNhentaiGalleryIdCandidate(base))
        assertEquals("634609", SearchDraftReducer.directNhentaiGalleryIdCandidate(base.copy(mode = QueryMode.Unified)))
        assertNull(SearchDraftReducer.directNhentaiGalleryIdCandidate(base.copy(excludeTerms = listOf(SearchTerm("x")))))
    }

    @Test
    fun `faceted scoped input preserves taxonomy polarity and rejects unsupported scope`() {
        var current = state(query(QueryMode.Source(SourceKey.NHENTAI))).copy(
            query = state(query(QueryMode.Source(SourceKey.NHENTAI))).query.copy(scopesBySource = mapOf(SourceKey.NHENTAI to scopes)),
        )
        listOf("artist:najar", "series:the idolmaster", "female:x-ray", "-character:rin").forEach { input ->
            val reduction = SearchDraftReducer.commitInput(current, input)
            assertTrue(reduction.accepted)
            current = reduction.state
        }

        assertEquals(
            listOf(
                SearchTerm("najar", SearchFacet.ARTIST, "artist"),
                SearchTerm("the idolmaster", SearchFacet.SERIES, "parody"),
                SearchTerm("x-ray", SearchFacet.TAG, "female"),
            ),
            current.query.draft.includeTerms,
        )
        assertEquals(listOf(SearchTerm("rin", SearchFacet.CHARACTER, "character")), current.query.draft.excludeTerms)
        assertFalse(SearchDraftReducer.commitInput(current, "group:test").accepted)
    }

    @Test
    fun `unified input blocks source taxonomy and historical restore removes it (ADR 0079)`() {
        val scoped = SearchDraftReducer.commitInput(state(), "artist:najar")
        val historical = query(
            QueryMode.Unified,
            listOf(SearchTerm("portable"), SearchTerm("najar", SearchFacet.ARTIST, "artist")),
        ).copy(excludeTerms = listOf(SearchTerm("series", SearchFacet.SERIES, "series")))
        val restored = SearchDraftReducer.restoreDraft(state(), historical)

        val excludedScoped = SearchDraftReducer.addTerm(state(), SearchTerm("najar", SearchFacet.ARTIST, "artist"), excluded = true)

        assertFalse(scoped.accepted)
        assertEquals(UNIFIED_SCOPED_INPUT_BLOCKED_MESSAGE, scoped.state.validationMessage)
        assertFalse(excludedScoped.accepted)
        assertTrue(excludedScoped.state.query.draft.excludeTerms.isEmpty())
        assertEquals(listOf(SearchTerm("portable")), restored.state.query.draft.includeTerms)
        assertTrue(restored.state.query.draft.excludeTerms.isEmpty())
        assertEquals(UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE, restored.state.query.validationMessage)
    }

    @Test
    fun `post taxonomy changes source without losing portable filters and removal is exact (ADR 0079)`() {
        val draft = query(QueryMode.Unified, listOf(SearchTerm("portable"), SearchTerm("same", SearchFacet.TAG, "tag")))
            .copy(excludeTerms = listOf(SearchTerm("blocked")), sort = SortMode.TOP)
        val added = SearchDraftReducer.addPostTerm(
            state(draft).let { it.copy(query = it.query.copy(scopesBySource = mapOf(SourceKey.HITOMI to scopes))) },
            post(SourceKey.HITOMI),
            SearchTerm("same", SearchFacet.ARTIST, "artist"),
            excluded = false,
        )
        val removed = SearchDraftReducer.removeTerm(
            added.state,
            SearchTerm("same", SearchFacet.ARTIST, "artist"),
            excluded = false,
        ).state

        assertTrue(added.accepted)
        assertEquals(QueryMode.Source(SourceKey.HITOMI), added.state.query.draft.mode)
        assertEquals(SortMode.TOP, added.state.query.draft.sort)
        assertEquals(listOf(SearchTerm("portable"), SearchTerm("same", SearchFacet.ARTIST, "artist")), added.state.query.draft.includeTerms)
        assertEquals(listOf(SearchTerm("portable")), removed.query.draft.includeTerms)
    }

    @Test
    fun `unavailable source-owned post term leaves draft unchanged while portable post tag stays unified (ADR 0079)`() {
        val initial = state(query(QueryMode.Unified, listOf(SearchTerm("portable"))), available = setOf(SourceKey.PIXIV))
        val rejected = SearchDraftReducer.addPostTerm(
            initial,
            post(SourceKey.HITOMI),
            SearchTerm("najar", SearchFacet.ARTIST, "artist"),
            false,
        )
        val portable = SearchDraftReducer.addPostTerm(
            state(),
            post(SourceKey.HITOMI),
            SearchTerm("tag"),
            false,
        )

        assertFalse(rejected.accepted)
        assertEquals(initial, rejected.state)
        assertEquals(QueryMode.Unified, portable.state.query.draft.mode)
        assertEquals(listOf(SearchTerm("tag")), portable.state.query.draft.includeTerms)
    }

    private fun state(query: Query = query(QueryMode.Unified), available: Set<SourceKey> = this.available): SearchUiState = SearchUiState(
        query = SearchQueryUiState(
            draft = query,
            applied = query,
            draftSourceScope = SearchSourceScope.fromQuery(query),
            appliedSourceScope = SearchSourceScope.fromQuery(query),
            availableSources = available.toList(),
            exactTagSources = mapOf(SourceKey.GELBOORU to "Gelbooru"),
        ),
    )

    private fun query(mode: QueryMode, terms: List<SearchTerm> = emptyList()): Query = Query(
        mode = mode,
        includeTerms = terms,
        excludeTerms = emptyList(),
        sort = SortMode.NEWEST,
        dateRange = null,
    )

    private fun post(source: SourceKey): Post = Post(
        id = PostId(source, "post"),
        preview = ImageRef("https://example.test/post.jpg", null, "image/jpeg"),
        full = null,
        pageUrl = null,
        width = 100,
        height = 100,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}

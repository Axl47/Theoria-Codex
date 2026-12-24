package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.codex.SavedSearchBranch
import com.theoriacodex.app.codex.SavedSearchFeedLoader
import com.theoriacodex.app.codex.SavedSearchQueryBranch
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.post.PostTagSelection
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.trails.TrailPage
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.trails.TrailSpec
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.query.withinTermLimit
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal interface TrailSources {
    fun tag(query: Query): TrailPager
    fun creator(creator: CreatorProfile): TrailPager?
    fun similar(seed: Post, media: MediaFilter): TrailPager?
    fun librarySimilar(seed: Post, filters: SearchVisibilityFilters): TrailPager? = null

    fun termLimit(source: SourceKey): SearchTermLimit? = null
}

internal fun trailSpec(
    request: TrailRequest,
    sources: TrailSources,
    parent: SearchVisibilityFilters = SearchVisibilityFilters(),
): TrailSpec? = when (request) {
    is TrailRequest.Tag -> trailTagQuery(
        request.tag, request.source, request.context, parent.animatedOnly, sources.termLimit(request.source),
    ).let { query ->
        TrailSpec(request.tag.replace('_', ' '), query, sources.tag(query))
    }
    is TrailRequest.Creator -> sources.creator(request.creator)?.let { TrailSpec(request.creator.displayName, null, it) }
    is TrailRequest.Similar -> sources.similar(request.from, parent.wantedMedia())?.let { TrailSpec("Similar", null, it) }
    is TrailRequest.LibrarySimilar -> sources.librarySimilar(request.from, libraryTrailFilters(parent))?.let { TrailSpec(LIBRARY_SIMILAR_LABEL, null, it) }
}

internal fun SearchVisibilityFilters.wantedMedia(): MediaFilter = if (animatedOnly) MediaFilter.ANIMATED else MediaFilter.ANY

internal fun libraryTrailFilters(parent: SearchVisibilityFilters) = SearchVisibilityFilters(animatedOnly = parent.animatedOnly)

internal fun trailTagQuery(
    tag: String,
    source: SourceKey,
    context: Query?,
    animatedOnly: Boolean = false,
    termLimit: SearchTermLimit? = null,
): Query {
    val mode = if (context?.mode == QueryMode.Unified) QueryMode.Unified else QueryMode.Source(source)
    val level = context?.takeIf { it.mode == mode }
    val tapped = SearchTerm(tag)
    val selection = level?.let { PostTagSelection(source, it.includeTerms, it.excludeTerms) }
    val excluded = level?.excludeTerms.orEmpty() - listOfNotNull(selection?.excluded(tapped)).toSet()
    val alreadySearched = selection?.included(tapped)?.let(SearchTermGroup::single)
    val earlier = level?.includeTermGroups.orEmpty().filterNot { it == alreadySearched }
    val media = if (animatedOnly || context?.media == MediaFilter.ANIMATED) MediaFilter.ANIMATED else MediaFilter.ANY
    return Query(mode, listOf(tag), emptyList(), context?.sort ?: SortMode.NEWEST, context?.dateRange)
        .copy(excludeTerms = excluded, media = media)
        .withIncludeTermGroups(listOf(SearchTermGroup.single(tapped)) + earlier)
        .withinTermLimit(termLimit.takeIf { mode is QueryMode.Source })
}

internal fun trailVisibilityFilters(parent: SearchVisibilityFilters, query: Query?, nowEpochMs: Long): SearchVisibilityFilters = parent.copy(
    animatedOnly = query?.let { it.media == MediaFilter.ANIMATED } ?: parent.animatedOnly,
    dateRange = query?.dateRange?.boundsAt(nowEpochMs),
    animatedDurationRange = AnimatedDurationRange.Full,
)

internal fun tagTrailPager(loader: SavedSearchFeedLoader, query: Query): TrailPager {
    val entry = SavedSearchEntry("trail", "trail", RecentSearchEntry(query, "trail", 0L), 0L)
    var branch = SavedSearchBranch(entry, SavedSearchQueryBranch(query, SearchSourceScope.fromQuery(query)))
    var failed = false
    return TrailPager {
        branch = loader.load(branch, retry = failed)
        failed = branch.requestError != null || branch.part?.requestError != null
        if (failed || branch.posts.isEmpty()) branch.error?.let(::error)
        TrailPage(branch.posts, branch.canLoadMore)
    }
}

internal fun creatorTrailPager(
    adapter: CreatorPostsSourceAdapter,
    creator: CreatorProfile,
    learn: (List<Post>) -> Unit,
    providerContext: CoroutineContext = Dispatchers.IO,
): TrailPager {
    var posts = emptyList<Post>()
    var token: String? = null
    return TrailPager {
        val page = withTimeout(TRAIL_PAGE_TIMEOUT_MS) { withContext(providerContext) { adapter.searchCreatorPosts(creator, token) } }
        learn(page.items)
        posts = (posts + page.items.filter { it.id.source == creator.source }).distinctBy(Post::id)
        token = page.nextPageToken
        TrailPage(posts, !token.isNullOrBlank())
    }
}

internal fun similarTrailPager(loader: RelatedPostsLoading, seed: Post, media: MediaFilter): TrailPager? =
    if (loader.supports(seed.id.source)) {
        TrailPager { TrailPage(withTimeout(TRAIL_PAGE_TIMEOUT_MS) { loader.within(media).load(seed) }.filter { it.id != seed.id }, canLoadMore = false) }
    } else null

internal fun librarySimilarTrailPager(
    likeness: PictureLikeness,
    seed: Post,
    scope: LibraryScope,
    filters: SearchVisibilityFilters,
    saved: suspend (PostId) -> Post?,
    mirrors: FileMirrorIndex,
): TrailPager = TrailPager {
    val found = likeness.similar(seed, scope, LIBRARY_CANDIDATES, analyse = true, mirrors.copiesOf(seed)) as? LikenessSearch.Found ?: error("Library likeness unavailable")
    val shown = ArrayList<Post>(LIBRARY_LEVEL_SIZE)
    for (match in found.matches) {
        shown += (listOf(match.postId) + match.copies).firstNotNullOfOrNull { id ->
            saved(id)?.takeUnless { mirrors.isCopy(it, seed) }?.takeIf { filterSearchResults(listOf(it), filters, emptySet(), emptySet()).isNotEmpty() }
        } ?: continue
        if (shown.size == LIBRARY_LEVEL_SIZE) break
    }
    TrailPage(shown, canLoadMore = false)
}

internal const val LIBRARY_SIMILAR_LABEL = "Similar in Library"

private const val LIBRARY_CANDIDATES = 120
private const val LIBRARY_LEVEL_SIZE = 30
private const val TRAIL_PAGE_TIMEOUT_MS = 15_000L

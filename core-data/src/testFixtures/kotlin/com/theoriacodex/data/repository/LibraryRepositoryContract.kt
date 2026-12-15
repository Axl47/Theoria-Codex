package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

abstract class LibraryRepositoryContract {
    protected abstract fun createCodexRepository(): CodexRepository

    protected abstract fun transactionsFor(repository: CodexRepository): CodexLikesTransactions

    protected abstract fun likesFor(transactions: CodexLikesTransactions): LikesRepository

    protected abstract fun createRecentsRepository(
        clock: () -> Long,
        watchedLimit: Int = 200,
        searchLimit: Int = 100,
    ): RecentsRepository

    @Test
    fun `codex membership deduplicates while explicit hydration updates the shared post`() = runTest {
        val repository = createCodexRepository()
        val codex = repository.createCodex("Contract")
        val sparse = repositoryTestPost(id = "post-1").copy(full = null, title = null)

        repository.addItem(codex.codexId, sparse)
        repository.addItem(codex.codexId, sparse)

        assertEquals(1, repository.observeCodexItems(codex.codexId).first().size)
        assertEquals(listOf(sparse), repository.observeCodexPosts(codex.codexId, CodexSortMode.NEWEST_SAVED).first())

        val hydrated = sparse.copy(
            title = "Hydrated",
            full = ImageRef(
                url = "https://example.com/full/post-1.jpg",
                localPath = null,
                mime = "image/jpeg",
            ),
        )
        repository.updatePost(hydrated)

        assertEquals(hydrated, repository.getPost(hydrated.id))
        assertEquals(listOf(hydrated), repository.observeCodexPosts(codex.codexId, CodexSortMode.NEWEST_SAVED).first())
    }

    @Test
    fun `the Library snapshot lists each saved post once with its Codices and save dates, and follows every edit (ADR 0296)`() = runTest {
        val repository = createCodexRepository()
        val first = repository.createCodex("First").codexId
        val second = repository.createCodex("Second").codexId
        val scope = ProfileLibraryIds.libraryScope(DEFAULT_MAIN_PROFILE_ID, listOf(first, second))
        val post = repositoryTestPost("post")
        suspend fun holding(vararg codices: String) {
            val items = repository.codexItems(scope.codexIds)
            val expected = LibrarySnapshot.of(items, emptyMap(), items.map(CodexItem::postId).distinct().mapNotNull { repository.getPost(it) })
            val shown = repository.observeLibrarySnapshot(scope).first()
            assertEquals(expected.posts.toSet(), shown.posts.toSet())
            assertEquals(expected.items, shown.items)
            assertEquals(codices.toSet(), shown.codicesHolding(post.id))
            assertEquals(shown.posts, repository.observeLibrary(scope).first())
        }

        holding()
        repository.addItems(first, listOf(post, repositoryTestPost("other", source = SourceKey.DANBOORU)))
        holding(first)
        repository.addItem(second, post)
        holding(first, second)
        repository.updatePost(post.copy(title = "edited"))
        holding(first, second)
        val removed = repository.codexItems(setOf(first)).filter { it.postId == post.id }
        repository.removeItems(first, setOf(post.id))
        holding(second)
        repository.restoreItems(removed, listOf(post))
        holding(first, second)
        repository.deleteCodexForUndo(second)
        holding(first)
    }

    @Test
    fun `codex names order and source sort follow one policy`() = runTest {
        val repository = createCodexRepository()
        val first = repository.createCodex(" Favorites ")
        val second = repository.createCodex("favorites")
        val third = repository.createCodex("  ")
        repository.addItem(first.codexId, repositoryTestPost(id = "pixiv", source = SourceKey.PIXIV))
        repository.addItem(first.codexId, repositoryTestPost(id = "ai", source = SourceKey.AIBOORU))

        transactionsFor(repository).reorderCodices(listOf(third.codexId, first.codexId, second.codexId))

        assertEquals("Favorites", first.name)
        assertEquals("favorites 2", second.name)
        assertEquals("Codex", third.name)
        assertEquals(
            listOf(third.codexId, first.codexId, second.codexId),
            repository.observeCodices().first().map { codex -> codex.codexId },
        )
        assertEquals(
            listOf(SourceKey.AIBOORU, SourceKey.PIXIV),
            repository.observeCodexPosts(first.codexId, CodexSortMode.BY_SOURCE)
                .first()
                .map { post -> post.id.source },
        )
    }

    @Test
    fun `codex automatic tags are source aware idempotent and reversible`() = runTest {
        val repository = createCodexRepository()
        val codex = repository.createCodex("Automatic")

        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue sky"),
            enabled = true,
        )
        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue_sky"),
            enabled = true,
        )
        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "blue sky"),
            enabled = true,
        )

        assertEquals(
            listOf(
                CodexAutomaticTag(SourceKey.PIXIV, "blue sky"),
                CodexAutomaticTag(SourceKey.GELBOORU, "blue sky"),
            ),
            repository.observeCodex(codex.codexId).first()?.automaticTags,
        )

        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue_sky"),
            enabled = false,
        )
        assertEquals(
            listOf(CodexAutomaticTag(SourceKey.PIXIV, "blue sky")),
            repository.observeCodex(codex.codexId).first()?.automaticTags,
        )
    }

    @Test
    fun `recents restore preserves exact cleared entries without replacing newer activity`() = runTest {
        var now = 100L
        val repository = createRecentsRepository(clock = { now++ })
        val watchedPost = repositoryTestPost(id = "watched")
        val codexPost = repositoryTestPost(id = "codex")
        val query = Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTags = listOf("restore"),
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )
        repository.recordWatchedPost(watchedPost, ViewerStreamSource.SEARCH, "search:restore")
        repository.recordWatchedPost(codexPost, ViewerStreamSource.CODEX, "codex:restore")
        repository.recordSearch(query, "restore-query")
        val watchedSnapshot = repository.observeWatchedPosts().first()
        val searchSnapshot = repository.observeSearches().first()

        repository.clearAll()
        now = 500L
        repository.recordWatchedPost(
            watchedPost,
            ViewerStreamSource.FOR_YOU,
            "newer",
            RecentPostSection.WATCHED,
        )
        repository.recordSearch(query.withIncludeTermsAsRequired(listOf(SearchTerm("newer"))), "restore-query")
        repository.restoreEntries(watchedSnapshot, searchSnapshot)

        val restoredWatched = repository.observeWatchedPosts().first()
        val restoredSearch = repository.observeSearches().first().single()
        assertEquals(2, restoredWatched.size)
        assertEquals(
            ViewerStreamSource.FOR_YOU,
            restoredWatched.single { it.post.id == watchedPost.id }.origin,
        )
        assertEquals(
            watchedSnapshot.single { it.section == RecentPostSection.CODEX },
            restoredWatched.single { it.section == RecentPostSection.CODEX },
        )
        assertEquals(listOf("newer"), restoredSearch.query.includeTags)
        assertEquals(501L, restoredSearch.searchedAtEpochMs)
    }

    @Test
    fun `recents removes one entry and restores it in place`() = runTest {
        var now = 100L
        val repository = createRecentsRepository(clock = { now++ })
        val post = repositoryTestPost(id = "single")
        val query = Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTags = listOf("single"),
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )
        repository.recordWatchedPost(post, ViewerStreamSource.SEARCH, "q", RecentPostSection.WATCHED)
        repository.recordWatchedPost(post, ViewerStreamSource.CODEX, "c", RecentPostSection.CODEX)
        repository.recordSearch(query, "kept")
        repository.recordSearch(query.withIncludeTermsAsRequired(listOf(SearchTerm("gone"))), "gone")
        val watched = repository.observeWatchedPosts().first().single { it.section == RecentPostSection.WATCHED }
        val search = repository.observeSearches().first().single { it.queryHash == "gone" }

        repository.removeWatchedPost(post.id, RecentPostSection.WATCHED)
        repository.removeSearch("gone")

        assertEquals(listOf(RecentPostSection.CODEX), repository.observeWatchedPosts().first().map { it.section })
        assertEquals(listOf("kept"), repository.observeSearches().first().map { it.queryHash })

        repository.restoreEntries(listOf(watched), listOf(search))

        assertEquals(watched, repository.observeWatchedPosts().first().single { it.section == RecentPostSection.WATCHED })
        assertEquals(listOf("gone", "kept"), repository.observeSearches().first().map { it.queryHash })
    }

    @Test
    fun `recents preserves a posts section when it is reopened from history`() = runTest {
        var now = 100L
        val repository = createRecentsRepository(clock = { now++ })
        val codexPost = repositoryTestPost(id = "codex-post")
        val watchedPost = repositoryTestPost(id = "watched-post")

        repository.recordWatchedPost(codexPost, ViewerStreamSource.CODEX, "codex:art")
        repository.recordWatchedPost(watchedPost, ViewerStreamSource.SEARCH, "search:art")
        repository.recordWatchedPost(
            codexPost,
            ViewerStreamSource.RECENTS,
            "recents:codex",
            RecentPostSection.CODEX,
        )
        repository.recordWatchedPost(
            watchedPost,
            ViewerStreamSource.RECENTS,
            "recents:watched",
            RecentPostSection.WATCHED,
        )

        val watched = repository.observeWatchedPosts().first()
        assertEquals(ViewerStreamSource.SEARCH, watched.first { it.post.id == watchedPost.id }.origin)
        assertEquals(ViewerStreamSource.CODEX, watched.first { it.post.id == codexPost.id }.origin)
        assertEquals("codex:art", watched.first { it.post.id == codexPost.id }.originQueryHash)
    }

    @Test
    fun `recents keeps independent watched and codex memberships for one post`() = runTest {
        var now = 100L
        val repository = createRecentsRepository(clock = { now++ })
        val post = repositoryTestPost(id = "shared-post")

        repository.recordWatchedPost(post, ViewerStreamSource.SEARCH, "search:art")
        repository.recordWatchedPost(post, ViewerStreamSource.CODEX, "codex:art")

        val watched = repository.observeWatchedPosts().first()
        assertEquals(2, watched.size)
        assertEquals(
            setOf(RecentPostSection.WATCHED, RecentPostSection.CODEX),
            watched.map { entry -> entry.section }.toSet(),
        )
        assertEquals(1, repository.activity().filterIsInstance<RecentActivityEntry.Watched>().size)
    }

    @Test
    fun `recents clears codex and external watched sections independently`() = runTest {
        var now = 100L
        val repository = createRecentsRepository(clock = { now++ })
        repository.recordWatchedPost(repositoryTestPost(id = "codex-post"), ViewerStreamSource.CODEX, null)
        repository.recordWatchedPost(repositoryTestPost(id = "watched-post"), ViewerStreamSource.SEARCH, null)

        repository.clearWatchedPosts(RecentPostSection.WATCHED)
        assertEquals(listOf(RecentPostSection.CODEX), repository.observeWatchedPosts().first().map { it.section })

        repository.clearWatchedPosts(RecentPostSection.CODEX)
        assertTrue(repository.observeWatchedPosts().first().isEmpty())
    }

    @Test
    fun `a Codex is deleted only while it is empty`() = runTest {
        val repo = createCodexRepository()
        val held = repo.createCodex("Held")
        val empty = repo.createCodex("Empty")
        repo.addItem(held.codexId, repositoryTestPost("1"))

        assertEquals(false, repo.deleteCodexIfEmpty(held.codexId))
        assertEquals(true, repo.deleteCodexIfEmpty(empty.codexId))
        assertEquals(listOf("Held"), repo.observeCodices().first().map { it.name })
    }

    @Test
    fun `codex repository ensures stable system codex`() = runTest {
        val repo = createCodexRepository()

        val first = repo.ensureCodex(codexId = "system_likes_codex", name = "Likes")
        val second = repo.ensureCodex(codexId = "system_likes_codex", name = "Likes")

        assertEquals(first.codexId, second.codexId)
        assertEquals("Likes", second.name)
        assertEquals(1, repo.observeCodices().first().size)
    }

    @Test
    fun `codex repository appends numeric suffix for duplicate names`() = runTest {
        val repo = createCodexRepository()

        val first = repo.createCodex("Favorites")
        val second = repo.createCodex("Favorites")
        val third = repo.ensureCodex(codexId = "manual", name = "Favorites")

        repo.renameCodex(second.codexId, "Favorites")

        val names = repo.observeCodices().first().associateBy({ it.codexId }, { it.name })
        assertEquals("Favorites", names[first.codexId])
        assertEquals("Favorites 2", names[second.codexId])
        assertEquals("Favorites 3", names[third.codexId])
    }

    @Test
    fun `recents repository dedupes watched posts and searches by newest activity`() = runTest {
        var now = 1_000L
        val repo = createRecentsRepository(
            clock = { now },
            watchedLimit = 3,
            searchLimit = 2,
        )
        val firstPost = repositoryTestPost("1", source = SourceKey.PIXIV)
        val secondPost = repositoryTestPost("2", source = SourceKey.GELBOORU)
        val thirdPost = repositoryTestPost("3", source = SourceKey.AIBOORU)
        val firstQuery = sampleQuery(includeTags = listOf("landscape"))
        val secondQuery = sampleQuery(includeTags = listOf("portrait"))
        val thirdQuery = sampleQuery(includeTags = listOf("city"))

        repo.recordWatchedPost(firstPost, ViewerStreamSource.SEARCH, "hash-1")
        now += 1
        repo.recordWatchedPost(secondPost, ViewerStreamSource.FOR_YOU, "hash-2")
        now += 1
        repo.recordWatchedPost(firstPost.copy(title = "updated"), ViewerStreamSource.CODEX, "hash-3")
        now += 1
        repo.recordWatchedPost(thirdPost, ViewerStreamSource.CREATOR_PROFILE, "hash-4")
        now += 1
        repo.recordSearch(firstQuery, "query-1")
        now += 1
        repo.recordSearch(secondQuery, "query-2")
        now += 1
        repo.recordSearch(
            firstQuery.copy(excludeTerms = listOf(SearchTerm(value = "sketch"))),
            " query-1 ",
        )
        now += 1
        repo.recordSearch(thirdQuery, "query-3")

        val watched = repo.observeWatchedPosts().first()
        val searches = repo.observeSearches().first()
        val activity = mergeRecentActivity(watched, searches)

        assertEquals(listOf(thirdPost.id, firstPost.id, secondPost.id), watched.map { entry -> entry.post.id })
        assertEquals("updated", watched[1].post.title)
        assertEquals(ViewerStreamSource.CODEX, watched[1].origin)
        assertEquals("hash-3", watched[1].originQueryHash)
        assertEquals(RecentPostSection.CODEX, watched[1].section)
        assertEquals(listOf("query-3", "query-1"), searches.map { entry -> entry.queryHash })
        assertEquals(listOf("sketch"), searches[1].query.excludeTags)
        assertEquals(searches.first().searchedAtEpochMs, activity.first().occurredAtEpochMs)
    }

    @Test
    fun `recents repository clears watched and searches independently`() = runTest {
        val repo = createRecentsRepository(clock = { 1L })

        repo.recordWatchedPost(repositoryTestPost("1"), ViewerStreamSource.SEARCH, "hash")
        repo.recordSearch(sampleQuery(), "query")
        repo.clearWatchedPosts(RecentPostSection.WATCHED)

        assertTrue(repo.observeWatchedPosts().first().isEmpty())
        assertEquals(1, repo.observeSearches().first().size)

        repo.recordWatchedPost(repositoryTestPost("2"), ViewerStreamSource.CODEX, null)
        repo.clearSearches()

        assertTrue(repo.observeSearches().first().isEmpty())
        assertEquals(1, repo.observeWatchedPosts().first().size)

        repo.recordSearch(sampleQuery(includeTags = listOf("city")), "query-2")
        repo.clearAll()

        assertTrue(repo.observeWatchedPosts().first().isEmpty())
        assertTrue(repo.observeSearches().first().isEmpty())
    }

    @Test
    fun `watched media progress is monotonic and section scoped`() = runTest {
        val repo = createRecentsRepository(clock = { 1L })
        val post = repositoryTestPost("progress")

        repo.recordWatchedMediaProgress(
            post,
            origin = ViewerStreamSource.SEARCH,
            originQueryHash = null,
            section = RecentPostSection.WATCHED,
            viewedMediaNumber = 50,
        )
        repo.recordWatchedPost(
            post,
            ViewerStreamSource.SEARCH,
            null,
            viewedMediaNumber = 1,
        )
        repo.recordWatchedPost(
            post,
            ViewerStreamSource.CODEX,
            null,
            viewedMediaNumber = 3,
        )
        repo.recordWatchedMediaProgress(
            post,
            ViewerStreamSource.SEARCH,
            null,
            RecentPostSection.WATCHED,
            30,
        )

        val entries = repo.observeWatchedPosts().first()
        assertEquals(
            50,
            entries.single { it.section == RecentPostSection.WATCHED }.maxViewedMediaNumber,
        )
        assertEquals(
            3,
            entries.single { it.section == RecentPostSection.CODEX }.maxViewedMediaNumber,
        )
    }

    @Test
    fun `removing items drops memberships and releases posts no collection holds`() = runTest {
        val repository = createCodexRepository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        val solo = repositoryTestPost("solo")
        val shared = repositoryTestPost("shared")
        repository.addItems(first.codexId, listOf(solo, shared))
        repository.addItem(second.codexId, shared)

        repository.removeItems(first.codexId, emptySet())
        repository.removeItems("missing", setOf(shared.id))
        assertEquals(2, repository.observeCodexItems(first.codexId).first().size)
        repository.removeItems(first.codexId, setOf(solo.id, shared.id, repositoryTestPost("absent").id))

        assertTrue(repository.observeCodexItems(first.codexId).first().isEmpty())
        assertEquals(listOf(shared.id), repository.observeCodexItems(second.codexId).first().map { it.postId })
        assertNull(repository.getPost(solo.id))
        assertEquals(shared, repository.getPost(shared.id))
        assertEquals(setOf(shared.id), repository.observeSavedPostIds(setOf(first.codexId, second.codexId)).first())
    }

    @Test
    fun `a deleted codex restores in place with its tags, items and posts, and restoring again changes nothing`() = runTest {
        val repository = createCodexRepository()
        val first = repository.createCodex("First")
        val middle = repository.createCodex("Middle")
        val last = repository.createCodex("Last")
        repository.setAutomaticTag(middle.codexId, CodexAutomaticTag(SourceKey.PIXIV, "landscape"), enabled = true)
        val post = repositoryTestPost("kept")
        repository.addItem(middle.codexId, post)

        val snapshot = checkNotNull(repository.deleteCodexForUndo(middle.codexId))
        assertEquals(listOf(first.codexId, last.codexId), repository.observeCodices().first().map { it.codexId })
        assertNull(repository.getPost(post.id))
        assertNull(repository.deleteCodexForUndo(middle.codexId))

        repository.restoreDeletedCodex(snapshot)
        repository.restoreDeletedCodex(snapshot)

        assertEquals(
            listOf(first.codexId, middle.codexId, last.codexId),
            repository.observeCodices().first().map { it.codexId },
        )
        assertEquals(snapshot.codex, repository.observeCodex(middle.codexId).first())
        assertEquals(snapshot.items, repository.observeCodexItems(middle.codexId).first())
        assertEquals(listOf(post), repository.observeCodexPosts(middle.codexId, CodexSortMode.NEWEST_SAVED).first())
    }

    @Test
    fun `a deleted codex restores under a free name when another took its name meanwhile`() = runTest {
        val repository = createCodexRepository()
        val original = repository.createCodex("Trips")
        val snapshot = checkNotNull(repository.deleteCodexForUndo(original.codexId))
        val replacement = repository.createCodex("Trips")

        repository.restoreDeletedCodex(snapshot)

        val names = repository.observeCodices().first().associate { codex -> codex.codexId to codex.name }
        assertEquals("Trips", names[replacement.codexId])
        assertEquals("Trips 2", names[original.codexId])
    }

    @Test
    fun `a like is profile scoped, normalizes its tags and moves its system codex membership with it`() = runTest {
        val repository = createCodexRepository()
        val transactions = transactionsFor(repository)
        val likes = likesFor(transactions)
        val post = repositoryTestPost("liked")
        suspend fun toggle(profileId: String, tags: List<String> = emptyList()) =
            transactions.toggleLikeAndSyncSystemCodex(profileId, "system_likes_codex", "Likes", post, tags)

        assertEquals(CodexLikeSyncResult(nowLiked = false, membershipChanged = false), toggle("  "))
        assertTrue(repository.observeCodices().first().isEmpty())

        assertEquals(CodexLikeSyncResult(nowLiked = true, membershipChanged = true), toggle(" main ", listOf(" Tag ", "tag", "Other")))
        assertEquals(listOf("Tag", "Other"), likes.observeLikes("main").first().single().tags)
        assertEquals(setOf(post.id), likes.observeLikedPostIds("main").first())
        assertTrue(likes.observeLikedPostIds("other").first().isEmpty())
        assertEquals(listOf(post), repository.observeCodexPosts("system_likes_codex", CodexSortMode.NEWEST_SAVED).first())

        assertEquals(CodexLikeSyncResult(nowLiked = false, membershipChanged = true), toggle("main"))
        assertTrue(likes.observeLikes("main").first().isEmpty())
        assertTrue(repository.observeCodexItems("system_likes_codex").first().isEmpty())
        assertNull(repository.getPost(post.id))
    }

    @Test
    fun `clearing likes removes only liked memberships of that profile and can be undone`() = runTest {
        val repository = createCodexRepository()
        val transactions = transactionsFor(repository)
        val likes = likesFor(transactions)
        val liked = repositoryTestPost("liked")
        val saved = repositoryTestPost("saved")
        val others = repositoryTestPost("others")
        transactions.toggleLikeAndSyncSystemCodex("main", "system_likes_codex", "Likes", liked, emptyList())
        transactions.toggleLikeAndSyncSystemCodex("other", "system_likes_other", "Likes other", others, emptyList())
        repository.addItem("system_likes_codex", saved)

        val cleared = transactions.clearLikesAndLikedMemberships("main", "system_likes_codex")

        assertEquals(1, cleared.clearedLikes)
        assertEquals(1, cleared.removedMemberships)
        assertTrue(likes.observeLikedPostIds("main").first().isEmpty())
        assertEquals(setOf(others.id), likes.observeLikedPostIds("other").first())
        assertEquals(listOf(saved.id), repository.observeCodexItems("system_likes_codex").first().map { it.postId })
        assertNull(repository.getPost(liked.id))

        transactions.restoreClearedLikes(checkNotNull(cleared.undo))

        assertEquals(setOf(liked.id), likes.observeLikedPostIds("main").first())
        assertEquals(
            setOf(liked.id, saved.id),
            repository.observeCodexItems("system_likes_codex").first().mapTo(mutableSetOf()) { it.postId },
        )
        assertEquals(liked, repository.getPost(liked.id))
        assertNull(transactions.clearLikesAndLikedMemberships("nobody", "system_likes_codex").undo)
    }

    @Test
    fun `a Smart Codex stores its rule at the end of the order and holds no items`() = runTest {
        val repository = createCodexRepository()
        val plain = repository.createCodex("Plain")
        val rule = SmartCodexRule(tags = listOf("cat"), animatedOnly = true, lookAlike = PostId(SourceKey.PIXIV, "7"))

        val smart = repository.createSmartCodex("profile-main", " Plain ", rule)

        assertTrue(ProfileLibraryIds.isSmartCodex(smart.codexId))
        assertTrue(ProfileLibraryIds.belongsTo(smart.codexId, "profile-main"))
        assertEquals("Plain 2", smart.name)
        assertEquals(SmartRule.Readable(rule), smart.smartRule)
        assertEquals(listOf(plain.codexId, smart.codexId), repository.observeCodices().first().map { it.codexId })
        assertEquals(smart, repository.observeCodex(smart.codexId).first())
        assertNull(plain.smartRule)
    }

    @Test
    fun `no path stores an item in a Smart Codex`() = runTest {
        val repository = createCodexRepository()
        val transactions = transactionsFor(repository)
        val smart = repository.createSmartCodex("profile-main", "Smart", SmartCodexRule())
        val saved = repositoryTestPost("saved")
        val imported = repositoryTestPost("imported")
        val restored = repositoryTestPost("restored")
        val liked = repositoryTestPost("liked")

        assertEquals(0, repository.addItems(smart.codexId, listOf(saved)))
        repository.restoreItems(listOf(CodexItem(smart.codexId, restored.id, 5L)), listOf(restored))
        assertTrue(runCatching { transactions.importCodex(smart.codexId, "Smart", listOf(imported)) }.isFailure)
        transactions.toggleLikeAndSyncSystemCodex(
            "profile-main", ProfileLibraryIds.likes("profile-main"), "Likes", liked, emptyList(),
            eligibleAutomaticCodexIds = setOf(smart.codexId),
        )
        repository.setAutomaticTag(smart.codexId, CodexAutomaticTag(SourceKey.PIXIV, "cat"), true)

        assertTrue(repository.observeCodexItems(smart.codexId).first().isEmpty())
        assertTrue(repository.observeCodex(smart.codexId).first()!!.automaticTags.isEmpty())
        listOf(saved, imported, restored).forEach { assertNull(repository.getPost(it.id)) }
        assertEquals(liked, repository.getPost(liked.id))
    }

    @Test
    fun `rule edits change one field of the latest stored rule, so edits sent from a stale screen keep each other's changes (ADR 0257)`() = runTest {
        val repository = createCodexRepository()
        val smart = repository.createSmartCodex("profile-main", "Smart", SmartCodexRule(tags = listOf("cat")))

        assertTrue(repository.editSmartRule(smart.codexId, SmartRuleEdit.AddTag("dog")))
        listOf(
            SmartRuleEdit.SetAnimatedOnly(true), SmartRuleEdit.SetSource(SourceKey.PIXIV),
            SmartRuleEdit.SetLanguage(CodexLanguageFilter.ENGLISH), SmartRuleEdit.SetFullColorOnly(true),
        ).forEach { assertTrue(repository.editSmartRule(smart.codexId, it)) }
        assertTrue(repository.editSmartRule(smart.codexId, SmartRuleEdit.RemoveTag("cat")))
        assertTrue(repository.editSmartRule(smart.codexId, SmartRuleEdit.AddTag("dog")))

        assertEquals(
            SmartRule.Readable(SmartCodexRule(listOf("dog"), true, SourceKey.PIXIV, CodexLanguageFilter.ENGLISH, true)),
            repository.observeCodex(smart.codexId).first()!!.smartRule,
        )
    }

    @Test
    fun `a rule edit is refused for a Codex without a rule and drops the look-alike anchor on request`() = runTest {
        val repository = createCodexRepository()
        val plain = repository.createCodex("Plain")
        val smart = repository.createSmartCodex("profile-main", "Smart", SmartCodexRule(lookAlike = PostId(SourceKey.PIXIV, "7")))

        assertFalse(repository.editSmartRule(plain.codexId, SmartRuleEdit.AddTag("cat")))
        assertFalse(repository.editSmartRule("missing", SmartRuleEdit.AddTag("cat")))
        assertNull(repository.observeCodex(plain.codexId).first()!!.smartRule)
        assertTrue(repository.editSmartRule(smart.codexId, SmartRuleEdit.RemoveLookAlike))
        assertEquals(SmartRule.Readable(SmartCodexRule()), repository.observeCodex(smart.codexId).first()!!.smartRule)
    }

    @Test
    fun `a deleted Smart Codex returns with its rule`() = runTest {
        val repository = createCodexRepository()
        repository.createCodex("First")
        val smart = repository.createSmartCodex("profile-main", "Smart", SmartCodexRule(tags = listOf("cat")))
        repository.createCodex("Last")

        val snapshot = checkNotNull(repository.deleteCodexForUndo(smart.codexId))
        assertNull(repository.observeCodex(smart.codexId).first())
        repository.restoreDeletedCodex(snapshot)

        val restored = repository.observeCodices().first()
        assertEquals(listOf("First", "Smart", "Last"), restored.map { it.name })
        assertEquals(SmartRule.Readable(SmartCodexRule(tags = listOf("cat"))), restored[1].smartRule)
    }

    @Test
    fun `Smart Codices stay out of the Library scope`() = runTest {
        val repository = createCodexRepository()
        val plain = repository.createCodex("Plain")
        val smart = repository.createSmartCodex("profile-main", "Smart", SmartCodexRule())
        val ids = repository.observeCodices().first().map { it.codexId }

        assertEquals(
            setOf(ProfileLibraryIds.likes("profile-main"), plain.codexId),
            ProfileLibraryIds.libraryScope("profile-main", ids).codexIds,
        )
        assertFalse(ProfileLibraryIds.holdsItems(smart.codexId))
    }

    private fun sampleQuery(includeTags: List<String> = listOf("landscape")): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTags = includeTags,
            excludeTags = emptyList(),
            sort = SortMode.TOP,
            dateRange = DateRange.Between(fromEpochMs = 100L, toEpochMs = 200L),
            minScore = 20,
        )
    }
}

package com.theoriacodex.app.creator.state

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.foldedByFile
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreatorFoldRecordTest {
    private val account = CreatorProfile(SourceKey.GELBOORU, "Account", "42", uploadsQuery = "user:Account")
    private val bothFeeds = listOf(AccountFeed.UPLOADS, AccountFeed.FAVORITES)

    @Test
    fun `a later page folds a copy of a copy folded earlier into its card and records every copy (ADR 0248)`() {
        val card = post("card", FILE)
        val copy = post("copy", FILE, PICTURE)
        val copyOfCopy = post("copy-of-copy", picture = PICTURE xor 0b1)
        val next = post("next")

        val paged = CreatorUiState().reduce(CreatorAction.OpenCreator(account, bothFeeds)).answered(listOf(card, copy))
            .reduce(CreatorAction.LoadNextPage).answered(listOf(copyOfCopy, next))

        assertEquals(listOf(card, next), paged.results)
        assertEquals(setOf(copy.id, copyOfCopy.id), paged.cards.copies[card.id])
        assertEquals(listOf(card, copy, copyOfCopy, next), paged.uploads)
    }

    @Test
    fun `a parked feed keeps its record and a refresh replaces it (ADR 0248)`() {
        val card = post("card", FILE)
        val copy = post("copy", FILE)
        val uploads = CreatorUiState().reduce(CreatorAction.OpenCreator(account, bothFeeds)).answered(listOf(card, copy))

        val back = uploads.reduce(CreatorAction.SelectFeed(AccountFeed.FAVORITES)).answered(listOf(post("favorite")))
            .reduce(CreatorAction.SelectFeed(AccountFeed.UPLOADS)).state
        val refreshed = back.reduce(CreatorAction.Refresh).answered(listOf(card))

        assertEquals(setOf(copy.id), back.cards.copies[card.id])
        assertEquals(FeedCards(listOf(card)), refreshed.cards)
    }

    @Test
    fun `whatever pages, refreshes, feed switches, failures and late answers a creator page goes through, its cards and record cover what it loaded (ADR 0248)`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val files = List(random.nextInt(1, 4)) { "%032x".format(random.nextLong()) }
            val pool = List(12) { index -> post("p$index", files.getOrNull(random.nextInt(files.size + 1))) }
            val loaded = mutableMapOf<AccountFeed, List<Post>>()
            val stale = mutableListOf<CreatorRequestIdentity>()
            var pending: CreatorEffect.LoadPage? = null
            var state = CreatorUiState()
            fun apply(action: CreatorAction) {
                val transition = state.reduce(action)
                state = transition.state
                (transition.effect as? CreatorEffect.LoadPage)?.let { load -> pending?.let { stale += it.request }; pending = load }
                if (pending?.request != state.activeRequest) pending?.let { stale += it.request }.also { pending = null }
            }
            apply(CreatorAction.OpenCreator(account, bothFeeds))
            repeat(random.nextInt(1, 16)) {
                val load = pending
                when {
                    load != null && random.nextInt(4) < 2 -> {
                        val page = pool.shuffled(random).take(random.nextInt(0, 5))
                        val before = if (load.pageToken == null) emptyList() else loaded[load.feed].orEmpty()
                        loaded[load.feed] = (before + page).distinctBy(Post::id)
                        apply(CreatorAction.PageLoaded(load.request, Page(page, "more")))
                    }
                    load != null && random.nextInt(4) == 0 -> {
                        if (load.pageToken == null) loaded[load.feed] = emptyList()
                        apply(CreatorAction.RequestFailed(load.request, "failed"))
                    }
                    stale.isNotEmpty() && random.nextBoolean() -> {
                        val before = state
                        apply(CreatorAction.PageLoaded(stale.random(random), Page(pool.shuffled(random).take(3), "more")))
                        assertEquals("seed $seed: a late answer changes nothing", before, state)
                    }
                    else -> apply(
                        when (random.nextInt(3)) {
                            0 -> CreatorAction.Refresh
                            1 -> CreatorAction.RetryPage
                            else -> CreatorAction.SelectFeed(bothFeeds.first { it != state.selectedFeed })
                        },
                    )
                }
                assertCovers(seed, loaded[state.selectedFeed].orEmpty(), state)
            }
        }
    }

    private fun assertCovers(seed: Int, loaded: List<Post>, state: CreatorUiState) {
        val cards = state.results.map(Post::id).toSet()
        val hidden = state.results.flatMap { state.cards.copies[it.id].orEmpty() }
        assertEquals("seed $seed: cards and copies cover the load", loaded.map(Post::id).toSet(), cards + hidden)
        assertTrue("seed $seed: a copy is never a card", hidden.none { it in cards })
        assertEquals("seed $seed: the folded posts are the recorded copies", hidden.toSet(), state.cards.folded.map(Post::id).toSet())
        assertEquals("seed $seed: one card per file", loaded.foldedByFile().posts.size, state.results.size)
    }

    private fun CreatorTransition.answered(posts: List<Post>): CreatorUiState {
        val load = effect as CreatorEffect.LoadPage
        return state.reduce(CreatorAction.PageLoaded(load.request, Page(posts, "more"))).state
    }

    private fun post(id: String, file: String? = null, picture: Long? = null) =
        testPost(source = SourceKey.GELBOORU, sourcePostId = id).copy(contentHash = file, pictureHash = picture)

    private companion object {
        const val FILE = "0123456789abcdef0123456789abcdef"
        const val PICTURE = 0x0f0f0f0f0f0f0f0fL
    }
}

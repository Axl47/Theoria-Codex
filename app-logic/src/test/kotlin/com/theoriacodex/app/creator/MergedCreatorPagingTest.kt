package com.theoriacodex.app.creator

import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.creator.state.CreatorEffect
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.creator.state.creatorQueryHash
import com.theoriacodex.app.creator.state.reduce
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergedCreatorPagingTest {
    private val pixiv = CreatorProfile(SourceKey.PIXIV, "A", "1", uploadsQuery = "user:1")
    private val iwara = CreatorProfile(SourceKey.IWARA, "A", "1", uploadsQuery = "user:1")
    private val danbooru = CreatorProfile(SourceKey.DANBOORU, "A", "1", uploadsQuery = "user:1")

    private fun post(source: SourceKey, id: String) = Post(
        PostId(source, id), ImageRef(null, null, null), null, pageUrl = null, width = null, height = null,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private suspend fun load(
        members: List<CreatorProfile>,
        token: String?,
        supports: (CreatorProfile) -> Boolean = { true },
        resting: Set<String> = emptySet(),
        pages: suspend (CreatorProfile, String?) -> Page<Post>,
    ) = loadMergedCreatorPage(members, token, supports, resting, pages)

    @Test fun `every member contributes round robin and every post appears once across pages (ADR 0251)`() = runTest {
        val sizes = mapOf(pixiv to 5, iwara to 2, danbooru to 3)
        suspend fun page(member: CreatorProfile, token: String?): Page<Post> {
            delay(if (member == pixiv) 30 else 1)
            val start = token?.toInt() ?: 0
            val size = sizes.getValue(member)
            val ids = (start until minOf(start + 2, size)).map { post(member.source, "${member.source.id}$it") }
            return Page(ids, (start + 2).takeIf { it < size }?.toString())
        }
        val seen = mutableListOf<PostId>()
        var token: String? = null
        do {
            val merged = load(listOf(pixiv, iwara, danbooru), token, pages = ::page)
            seen += merged.page.items.map(Post::id)
            token = merged.page.nextPageToken
        } while (token != null)
        assertEquals(10, seen.size)
        assertEquals(seen.toSet().size, seen.size)
        assertEquals(PostId(SourceKey.PIXIV, "${SourceKey.PIXIV.id}0"), seen.first())
    }

    @Test fun `a failing member is reported and dropped from the cursor while others continue (ADR 0251)`() = runTest {
        val merged = load(listOf(pixiv, iwara), null) { member, _ ->
            if (member == iwara) error("down") else Page(listOf(post(member.source, "p")), "more")
        }
        assertEquals(setOf(iwara.followKey()), merged.failedMembers)
        assertEquals(1, merged.page.items.size)
        val next = load(listOf(pixiv, iwara), merged.page.nextPageToken) { member, _ ->
            assertEquals(pixiv, member)
            Page(emptyList(), null)
        }
        assertEquals(emptySet<String>(), next.failedMembers)
        assertNull(next.page.nextPageToken)
    }

    @Test fun `an unsupported member is never attempted and is always reported`() = runTest {
        val attempted = mutableListOf<CreatorProfile>()
        val merged = load(listOf(pixiv, iwara), null, supports = { it == pixiv }) { member, _ ->
            attempted += member
            Page(listOf(post(member.source, "p")), null)
        }
        assertEquals(listOf(pixiv), attempted)
        assertEquals(setOf(iwara.followKey()), merged.failedMembers)
    }

    @Test fun `when every attempted member fails the request fails, and a non-advancing cursor ends a member`() = runTest {
        assertTrue(runCatching { load(listOf(pixiv, iwara), null) { _, _ -> error("down") } }.isFailure)
        assertTrue(runCatching { load(listOf(pixiv, iwara), null, supports = { false }) { _, _ -> Page(emptyList(), null) } }.isFailure)
        val merged = load(listOf(pixiv), "k${pixiv.followKey().length}:${pixiv.followKey()}t4:same") { _, token ->
            Page(listOf(post(SourceKey.PIXIV, "x")), token)
        }
        assertNull(merged.page.nextPageToken)
    }

    @Test fun `a total failure names every member so the page can show what could not load (ADR 0251)`() = runTest {
        val failure = runCatching { load(listOf(pixiv, iwara), null) { _, _ -> error("down") } }.exceptionOrNull()
        assertEquals(setOf(pixiv.followKey(), iwara.followKey()), (failure as MergedPageFailure).failedMembers)

        val state = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv, iwara))).state
        val request = requireNotNull(state.activeRequest)
        val failed = state.reduce(CreatorAction.RequestFailed(request, "down", failedMembers = failure.failedMembers)).state
        assertEquals(failure.failedMembers, failed.failedMembers)
    }

    @Test fun `a failed page names only the members still paging, and a malformed token is refused plainly (ADR 0251)`() = runTest {
        val token = encodeMemberCursors(listOf(MemberCursor(iwara.followKey(), "t2")))
        val failure = runCatching { load(listOf(pixiv, iwara), token) { _, _ -> error("down") } }.exceptionOrNull()
        assertEquals(setOf(iwara.followKey()), (failure as MergedPageFailure).failedMembers)
        listOf("k", "k3:abc", "k3:abct", "kx:abc", "k3:abct9:x", "k2147483647:x").forEach { bad ->
            assertTrue(bad, runCatching { decodeMemberCursors(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun `a retry that recovers a member clears its failure and keeps the ones left behind (ADR 0251)`() {
        val group = listOf(pixiv, iwara, danbooru)
        val token = encodeMemberCursors(listOf(MemberCursor(pixiv.followKey(), "t1"), MemberCursor(iwara.followKey(), "t2")))
        val start = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = group))
        val opened = start.state.reduce(
            CreatorAction.PageLoaded(requireNotNull(start.state.activeRequest), Page(listOf(post(SourceKey.PIXIV, "a")), token), setOf(danbooru.followKey())),
        ).state
        val paging = opened.reduce(CreatorAction.LoadNextPage)
        val failed = paging.state.reduce(
            CreatorAction.RequestFailed(requireNotNull(paging.state.activeRequest), "down", failedMembers = setOf(pixiv.followKey(), iwara.followKey())),
        ).state
        assertEquals(setOf(danbooru.followKey(), pixiv.followKey(), iwara.followKey()), failed.failedMembers)
        val retry = failed.reduce(CreatorAction.RetryPage)
        val recovered = retry.state.reduce(
            CreatorAction.PageLoaded(requireNotNull(retry.state.activeRequest), Page(listOf(post(SourceKey.PIXIV, "b")), null), setOf(iwara.followKey())),
        ).state
        assertEquals(setOf(danbooru.followKey(), iwara.followKey()), recovered.failedMembers)
    }

    @Test fun `a total failure blames sign-in whichever member comes first (ADR 0251)`() = runTest {
        val signIn = com.theoriacodex.domain.adapter.SourceAdapterException(com.theoriacodex.domain.adapter.SourceFailureReason.AUTH_EXPIRED, "login")
        listOf(listOf(pixiv, iwara), listOf(iwara, pixiv)).forEach { order ->
            val failure = runCatching {
                load(order, null) { member, _ -> if (member == pixiv) throw signIn else error("network") }
            }.exceptionOrNull()
            assertEquals(signIn, (failure as MergedPageFailure).cause)
        }
    }

    @Test fun `every loaded post names the members that supplied it, across pages, refreshes, cancels and failures (ADR 0251)`() = runTest {
        val partner = CreatorProfile(SourceKey.PIXIV, "A", "2", uploadsQuery = "user:2")
        val group = listOf(pixiv, partner, iwara)
        repeat(200) { seed ->
            val random = Random(seed)
            val uploads = group.associateWith { member ->
                (0 until 8).filter { random.nextBoolean() }.map { post(member.source, "p$it") }
            }
            var transition = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = group))
            var expected = emptyMap<PostId, Set<String>>()
            repeat(12) {
                val effect = transition.effect as? CreatorEffect.LoadPage ?: return@repeat
                val request = requireNotNull(transition.state.activeRequest)
                val served = mutableMapOf<PostId, Set<String>>()
                val result = runCatching {
                    load(group, effect.pageToken) { member, token ->
                        if (random.nextInt(10) == 0) error("down")
                        val start = token?.toInt() ?: 0
                        val items = uploads.getValue(member).drop(start).take(2)
                        items.forEach { served[it.id] = served[it.id].orEmpty() + member.followKey() }
                        Page(items, (start + 2).takeIf { it < uploads.getValue(member).size }?.toString())
                    }
                }
                val refresh = request.kind == com.theoriacodex.app.creator.state.CreatorRequestKind.REFRESH
                val state = when {
                    random.nextInt(8) == 0 -> transition.state.reduce(CreatorAction.RequestCancelled(request)).state
                    result.isFailure -> {
                        if (refresh) expected = emptyMap()
                        transition.state.reduce(CreatorAction.RequestFailed(request, "down")).state
                    }
                    else -> {
                        val merged = result.getOrThrow()
                        expected = (if (refresh) emptyMap() else expected).withSuppliers(served)
                        transition.state.reduce(CreatorAction.PageLoaded(request, merged.page, merged.failedMembers, merged.suppliers)).state
                    }
                }
                assertEquals("seed $seed", expected, state.suppliers)
                assertTrue("seed $seed", state.results.all { it.id in state.suppliers })
                transition = state.reduce(if (random.nextInt(5) == 0 || state.errorMessage != null) CreatorAction.Refresh else CreatorAction.LoadNextPage)
            }
        }
    }

    @Test fun `a linked group's feed stays newest first across pages and ends with every post once (ADR 0327)`() = runTest {
        val partner = CreatorProfile(SourceKey.PIXIV, "A", "2", uploadsQuery = "user:2")
        val group = listOf(pixiv, partner, iwara)
        repeat(300) { seed ->
            val random = Random(seed)
            val uploads = group.associateWith { member ->
                List(random.nextInt(0, 12)) { index ->
                    post(member.source, "${member.followKey()}-$index").copy(createdAtEpochMs = random.nextLong(0, 50).takeIf { random.nextInt(8) != 0 })
                }.sortedByDescending { it.createdAtEpochMs ?: -1 }
            }
            val sizes = group.associateWith { random.nextInt(1, 4) }
            var failed = false
            var transition = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = group))
            repeat(40) {
                val effect = transition.effect as? CreatorEffect.LoadPage ?: return@repeat
                val request = requireNotNull(transition.state.activeRequest)
                val asked = mutableSetOf<String>()
                val result = runCatching {
                    load(group, effect.pageToken, resting = effect.resting) { member, token ->
                        asked += member.followKey()
                        if (random.nextInt(12) == 0) error("down")
                        val start = token?.substringBefore('#')?.toInt() ?: 0
                        val all = uploads.getValue(member)
                        if (start < all.size && random.nextInt(6) == 0) return@load Page(emptyList(), "$start#${random.nextInt()}")
                        val end = start + sizes.getValue(member)
                        Page(all.drop(start).take(sizes.getValue(member)), end.takeIf { it < all.size }?.toString())
                    }
                }
                assertTrue("seed $seed: a member below the date floor is not asked", asked.none { it in effect.resting })
                val state = when {
                    random.nextInt(10) == 0 -> transition.state.reduce(CreatorAction.RequestCancelled(request)).state
                    result.isFailure -> transition.state.reduce(CreatorAction.RequestFailed(request, "down")).state
                    else -> result.getOrThrow().let { merged ->
                        failed = failed || merged.failedMembers.isNotEmpty()
                        transition.state.reduce(CreatorAction.PageLoaded(request, merged.page, merged.failedMembers, merged.suppliers)).state
                    }
                }
                val dated = state.results.mapNotNull(Post::createdAtEpochMs)
                assertEquals("seed $seed", dated.sortedDescending(), dated)
                assertEquals("seed $seed", state.results.map(Post::id).toSet().size, state.results.size)
                if (!state.canLoadMore && state.errorMessage == null && !state.isRefreshing && !failed && state.results.isNotEmpty()) {
                    assertEquals("seed $seed", uploads.values.flatten().map(Post::id).toSet(), state.results.map(Post::id).toSet())
                    assertTrue("seed $seed", state.heldPosts.isEmpty())
                }
                transition = state.reduce(if (state.errorMessage != null && !state.canLoadMore) CreatorAction.Refresh else CreatorAction.RetryPage)
                if (transition.state.activeRequest?.kind == com.theoriacodex.app.creator.state.CreatorRequestKind.REFRESH) failed = false
            }
        }
    }

    @Test fun `a linked member already below the date floor keeps its place without fetching until the others reach it (ADR 0327)`() = runTest {
        val dated = { source: SourceKey, id: String, at: Long -> post(source, id).copy(createdAtEpochMs = at) }
        val busy = listOf(100L, 99L, 98L, 97L).mapIndexed { index, at -> dated(SourceKey.PIXIV, "busy$index", at) }
        val dormant = listOf(10L, 9L).mapIndexed { index, at -> dated(SourceKey.IWARA, "dormant$index", at) }
        val asked = mutableListOf<String>()
        val pages: suspend (CreatorProfile, String?) -> Page<Post> = { member, token ->
            asked += member.followKey()
            val all = if (member == pixiv) busy else dormant
            val start = token?.toInt() ?: 0
            Page(all.drop(start).take(1), (start + 1).takeIf { it < all.size }?.toString())
        }
        var transition = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv, iwara)))
        repeat(6) {
            val effect = transition.effect as? CreatorEffect.LoadPage ?: return@repeat
            val merged = load(listOf(pixiv, iwara), effect.pageToken, resting = effect.resting, pages = pages)
            transition = transition.state.reduce(CreatorAction.PageLoaded(requireNotNull(transition.state.activeRequest), merged.page,
                merged.failedMembers, merged.suppliers)).let { it.state.reduce(CreatorAction.LoadNextPage) }
        }

        assertEquals(listOf(pixiv, iwara, pixiv, pixiv, pixiv, iwara).map { it.followKey() }, asked)
        assertEquals((busy + dormant).map(Post::id), transition.state.results.map(Post::id))
    }

    @Test fun `a member that fails while the others wait below the floor drops out and lets them show (ADR 0327)`() = runTest {
        val dated = { source: SourceKey, id: String, at: Long -> post(source, id).copy(createdAtEpochMs = at) }
        val pages: suspend (CreatorProfile, String?) -> Page<Post> = { member, token ->
            when {
                member == iwara -> Page(listOf(dated(SourceKey.IWARA, "dormant${token ?: 0}", if (token == null) 10L else 9L)), "1".takeIf { token == null })
                token == null -> Page(listOf(dated(SourceKey.PIXIV, "busy", 100L)), "1")
                else -> error("gone")
            }
        }
        val opened = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv, iwara)))
        val first = load(listOf(pixiv, iwara), null, pages = pages)
        val next = opened.state.reduce(CreatorAction.PageLoaded(requireNotNull(opened.state.activeRequest), first.page, first.failedMembers, first.suppliers))
            .state.reduce(CreatorAction.LoadNextPage)
        val effect = next.effect as CreatorEffect.LoadPage

        val second = load(listOf(pixiv, iwara), effect.pageToken, resting = effect.resting, pages = pages)
        val state = next.state.reduce(CreatorAction.PageLoaded(requireNotNull(next.state.activeRequest), second.page, second.failedMembers, second.suppliers)).state

        assertEquals(setOf(iwara.followKey()), effect.resting)
        assertEquals(setOf(pixiv.followKey()), second.failedMembers)
        assertEquals(listOf("busy", "dormant0"), state.results.map { it.id.sourcePostId })
        assertTrue(state.canLoadMore)
    }

    @Test fun `posts merge by id only, keeping the first position`() {
        val a = post(SourceKey.PIXIV, "1")
        val b = post(SourceKey.IWARA, "1")
        assertEquals(listOf(a, b), mergeGroupPosts(listOf(a), listOf(b, a)))
    }

    @Test fun `opening a group names its feed by the group key and a single profile keeps its plain hash`() {
        val group = listOf(pixiv, iwara)
        val opened = CreatorUiState().reduce(CreatorAction.OpenCreator(iwara, members = group))
        assertEquals("creator-group:${creatorGroupKey(group)}", opened.state.queryHash)
        assertEquals(group, (opened.effect as CreatorEffect.LoadPage).members)
        val single = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv))
        assertEquals(creatorQueryHash(pixiv), single.state.queryHash)
    }

    @Test fun `a replaced group's late page is dropped (ADR 0251)`() {
        val group = listOf(pixiv, iwara)
        val first = CreatorUiState().reduce(CreatorAction.OpenCreator(pixiv, members = group))
        val stale = requireNotNull(first.state.activeRequest)
        val replaced = first.state.reduce(CreatorAction.OpenCreator(pixiv, members = listOf(pixiv))).state
        val late = replaced.reduce(CreatorAction.PageLoaded(stale, Page(listOf(post(SourceKey.PIXIV, "late")), null))).state
        assertTrue(late.results.isEmpty())
    }
}

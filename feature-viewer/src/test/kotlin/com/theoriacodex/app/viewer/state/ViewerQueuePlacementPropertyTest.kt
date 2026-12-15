package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.forOriginalNavigation
import com.theoriacodex.app.viewer.viewerPostNavigation
import com.theoriacodex.app.viewer.viewerRestorationWindow
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerQueuePlacementPropertyTest {
    private val identity = ViewerSessionIdentity(value = "placement", queryHash = "query")

    @Test fun `random queueing, removing, playing, jumping, paging, pages holding queued posts, hiding and new sessions keep one order with the queue next, played posts where they were shown and every page in the stream or its extras (ADR 0260, 0282)`() {
        repeat(SEQUENCES) { seed -> Run(seed).play() }
    }

    private inner class Run(private val seed: Int) {
        private val random = Random(seed)
        private val stream = MutableList(if (seed % LONG_FEED_EVERY == 0) LONG_FEED else FIRST_PAGE) { post("s$it") }
        private val later = List(LATER_POSTS) { post("s${stream.size + it}") }.toMutableList()
        private val outside = List(OUTSIDE_POSTS) { post("q$it") }
        private val similar = List(RELATED_POSTS) { post("r$it") }
        private val queuedEver = mutableSetOf<PostId>()
        private val played = mutableSetOf<PostId>()
        private val playedAt = mutableMapOf<PostId, Pair<Int, List<PostId>>>()
        private val queuedAt = mutableMapOf<PostId, Int>()
        private var removed: PostId? = null
        private var turn = 0
        private var identity = this@ViewerQueuePlacementPropertyTest.identity
        private var sessions = 0
        private var before = emptyList<PostId>()
        private var pendingBefore = emptySet<PostId>()
        private var hiddenBefore = false
        private val log = mutableListOf<String>()
        private var shared = listOf<ViewerQueueEntry>()
        private var nextEntry = 1L
        private var state = createViewerUiState(identity, stream.toList())

        fun play() = repeat(STEPS) { step ->
            turn = step
            removed = null
            val shown = viewerPostNavigation(state)
            val branch = state.related.navigation.takeIf { shown.branchAnchor != null }
            before = shown.pages.map { it.post.id }.filterNot { branch != null && it in state.stream && it != branch.anchor && it !in branch.postIds }
            pendingBefore = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
            hiddenBefore = hidden
            step()
            state.currentPage?.post?.id?.takeIf { it in pendingBefore && state.series == null }?.let { id ->
                played += id
                val pendingNow = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
                playedAt[id] = turn to viewerPostNavigation(state).pages.map { it.post.id }.filterNot { it in pendingNow }
            }
            check()
        }

        private fun step() {
            val navigation = viewerPostNavigation(state)
            when (random.nextInt(OPERATIONS)) {
                0 -> queue((stream + outside).random(random), first = false)
                1 -> queue((stream + outside).random(random), first = true)
                2 -> if (!hidden) navigation.pages.getOrNull(navigation.currentIndex + 1)?.let { select(it.post.id, "advance") }
                3 -> if (!hidden) select(navigation.pages.random(random).post.id, "jump")
                4 -> played.randomOrNull(random)?.let { id -> queue(postOf(id), first = random.nextBoolean()) }
                5 -> appendPage()
                6 -> newSession(ViewerSeries.Reading(GalleryReadingMode.VERTICAL).takeIf { random.nextInt(SERIES_EVERY) == 0 })
                7 -> shared.randomOrNull(random)?.let(::remove)
                8 -> appendOutsider()
                9 -> if (!hidden) related()
                10 -> selectImage()
                11 -> failLookup()
                else -> {
                    log += if (hidden) "show" else "hide"
                    act(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = !hidden))
                }
            }
        }

        private val hidden get() = ViewerBlocker.HIDDEN in state.blockers

        private fun related() {
            val seed = state.currentPage?.post ?: return
            val posts = (similar + stream).filterNot { it.id == seed.id }.shuffled(random).take(RELATED_SHELF)
            log += "related ${posts.map { it.id.sourcePostId }} of ${seed.id.sourcePostId}"
            act(ViewerAction.IncludeRelatedPosts(identity, seed.id, posts))
            if (random.nextBoolean()) select(posts.random(random).id, "open related")
        }

        private fun selectImage() {
            val index = requireNotNull(state.currentPage).media.indices.random(random)
            log += "image $index"
            act(ViewerAction.SelectMedia(index))
        }

        private fun failLookup() {
            val post = state.pages.random(random).post
            log += "fail ${post.id.sourcePostId}"
            act(ViewerAction.ResolutionFailed(identity, post.id, "gone", recoverable = false))
        }

        private fun remove(entry: ViewerQueueEntry) {
            log += "remove ${entry.post.id.sourcePostId}"
            shared = shared - entry
            removed = entry.post.id
            if (entry.post.id in playedAt) played += entry.post.id
            act(ViewerAction.QueueChanged(shared))
        }

        private fun queue(post: Post, first: Boolean) {
            log += "${if (first) "play next" else "add"} ${post.id.sourcePostId}"
            queuedEver += post.id
            queuedAt[post.id] = turn
            played -= post.id
            val entry = ViewerQueueEntry(nextEntry++, post)
            val rest = shared.filterNot { it.post.id == post.id }
            shared = if (first) listOf(entry) + rest else rest + entry
            act(ViewerAction.QueueChanged(shared))
        }

        private fun select(postId: PostId, label: String) {
            log += "$label ${postId.sourcePostId}"
            act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id == postId }))
        }

        private fun appendPage() {
            if (later.isEmpty()) return
            val page = later.take(2).also { later.removeAll(it) }
            log += "page ${page.map { it.id.sourcePostId }}"
            stream += page
            act(ViewerAction.AppendPosts(identity, page))
        }

        private fun appendOutsider() {
            val joining = outside.filter { post -> post !in stream && state.pages.any { it.post.id == post.id } }.randomOrNull(random) ?: return
            val page = (later.take(1).also { later.removeAll(it) } + joining).shuffled(random)
            log += "page with outsider ${page.map { it.id.sourcePostId }}"
            stream += page
            act(ViewerAction.AppendPosts(identity, page))
        }

        private fun newSession(series: ViewerSeries?) {
            identity = identity.copy(value = "placement-${++sessions}")
            val start = random.nextInt(stream.size)
            log += "new ${if (series == null) "session" else "series"} at ${stream[start].id.sourcePostId}"
            act(ViewerAction.ReplaceSession(identity, stream.toList(), initialPageIndex = start, series = series))
            act(ViewerAction.QueueChanged(shared))
            played.clear()
            playedAt.clear()
            before = emptyList()
            queuedEver.retainAll(shared.mapTo(mutableSetOf()) { it.post.id })
        }

        private fun act(action: ViewerAction) {
            var reduction = reduceViewerState(state, action)
            while (true) {
                state = reduction.state
                val consumed = reduction.effects.filterIsInstance<ViewerEffect.ConsumeQueue>().flatMap { it.entryIds }
                if (consumed.isEmpty()) return
                shared = shared.filterNot { it.id in consumed }
                reduction = reduceViewerState(state, ViewerAction.QueueChanged(shared))
            }
        }

        private fun check() {
            val navigation = viewerPostNavigation(state)
            val ids = navigation.pages.map { it.post.id }
            val current = state.currentPage?.post?.id
            val owned = if (hidden || state.series != null) emptyList() else state.queue.entries.map { it.post.id }
            val branched = navigation.branchAnchor != null
            val pending = owned.filterNot { it == current }
            val required = if (branched) owned else stream.map { it.id } + owned + played
            val untouched = stream.map { it.id }.filterNot { it in queuedEver }
            val where = "seed $seed after ${log.joinToString(", ")}: ${ids.map { it.sourcePostId }}, current ${current?.sourcePostId}"
            assertEquals("a post shows twice, $where", ids.distinct(), ids)
            checkMembership(where)
            checkSaved(where)
            if (state.series != null) assertTrue("a series plays the queue, $where", state.pendingQueue.isEmpty())
            required.forEach { id -> assertTrue("${id.sourcePostId} is missing, $where", id in ids) }
            assertEquals("the queue is not next, $where", pending, ids.drop(navigation.currentIndex + 1).take(pending.size))
            if (branched) return checkBranchExit(ids.drop(navigation.currentIndex + 1), where)
            assertEquals("never-queued posts left stream order, $where", untouched, ids.filter { it in untouched })
            removed?.takeUnless { it in state.queue.entries.map { entry -> entry.post.id } }?.let { checkRemoved(it, ids, untouched, where) }
            val pendingNow = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
            if (hidden != hiddenBefore && before.isNotEmpty()) {
                val queued = pendingNow + pendingBefore
                assertEquals("hiding or showing moved a post that is not queued, $where", before.filterNot { it in queued }, ids.filterNot { it in queued })
            }
            val stable = ids.filter { it in before && it !in pendingNow && it !in pendingBefore }
            played.filter { it in stable }.forEach { moved ->
                assertEquals("played ${moved.sourcePostId} moved among shown posts, $where", before.filter { it in stable }.relativeTo(moved), stable.relativeTo(moved))
            }
        }

        private fun checkBranchExit(ahead: List<PostId>, where: String) {
            val branch = requireNotNull(state.related.navigation)
            val feed = state.stream.inShownOrder(state, null)
            val goesOn = feed.drop(feed.indexOf(branch.anchor) + 1).any { it in state.stream && it !in branch.postIds }
            if (goesOn) assertTrue("the branch ends without a way back to the feed, $where", ahead.any { it !in branch.postIds })
        }

        private fun checkMembership(where: String) {
            val pageIds = state.pages.map { it.post.id }
            assertEquals("a post has two pages, $where", pageIds.distinct(), pageIds)
            assertEquals("the stream holds a post twice, $where", state.stream.distinct(), state.stream)
            assertEquals("the stream left feed order, $where", stream.map { it.id }, state.stream)
            pageIds.forEach { id ->
                val extra = id in state.queue.extraPostIds || id in state.related.extraPostIds
                assertTrue("${id.sourcePostId} is both in the stream and an extra, or neither, $where", (id in state.stream) != extra)
            }
        }

        private fun checkSaved(where: String) {
            val saved = state.forOriginalNavigation()
            val back = requireNotNull(saved.currentPage).post.id
            val current = requireNotNull(state.currentPage).post.id
            assertTrue("Back left ${current.sourcePostId} for ${back.sourcePostId}, $where", back == current || current !in state.stream)
            assertTrue("Back lands on ${back.sourcePostId}, which the feed does not hold, $where", back !in state.queue.extraPostIds && back !in state.related.extraPostIds)
            val window = viewerRestorationWindow(saved.pages, saved.currentPageIndex).map { it.post.id }
            assertTrue("the restoration window lost ${back.sourcePostId}, $where", back in window)
            assertTrue("the restoration window holds ${window.size} posts, $where", window.size <= RESTORED_POSTS)
        }

        private fun checkRemoved(id: PostId, ids: List<PostId>, untouched: List<PostId>, where: String) {
            val pendingNow = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
            val shownAt = playedAt[id]
            when {
                shownAt != null -> {
                    val (at, snapshot) = shownAt
                    val stable = { other: PostId -> other == id || other in ids && other in snapshot && other !in pendingNow && (queuedAt[other] ?: -1) < at }
                    assertEquals("removed ${id.sourcePostId} left where it was shown, $where", snapshot.filter(stable).relativeTo(id), ids.filter(stable).relativeTo(id))
                }
                stream.any { it.id == id } -> {
                    val slots = { other: PostId -> other == id || other in untouched }
                    assertEquals("removed ${id.sourcePostId} left its stream slot, $where", stream.map { it.id }.filter(slots), ids.filter(slots))
                }
                else -> assertTrue("removed ${id.sourcePostId} was never shown but stayed, $where", id !in ids)
            }
        }

        private fun List<PostId>.relativeTo(id: PostId) = indexOf(id).let { at -> take(at).toSet() to drop(at + 1).toSet() }

        private fun postOf(id: PostId) = (stream + later + outside).first { it.id == id }
    }

    private fun post(id: String): Post {
        val media = List(if (id.last().digitToInt() % GALLERY_EVERY == 0) GALLERY_IMAGES else 1) { image ->
            ImageRef(url = "https://media.example/$id-$image.jpg", localPath = null, mime = "image/jpeg", progressiveUrls = emptyList())
        }
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = media.first(), full = media.first(), media = media, pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val SEQUENCES = 3_000
        const val STEPS = 30
        const val FIRST_PAGE = 6
        const val LATER_POSTS = 4
        const val OUTSIDE_POSTS = 3
        const val RELATED_POSTS = 4
        const val RELATED_SHELF = 2
        const val LONG_FEED = 80
        const val LONG_FEED_EVERY = 50
        const val RESTORED_POSTS = 64
        const val SERIES_EVERY = 3
        const val GALLERY_EVERY = 3
        const val GALLERY_IMAGES = 3
        const val OPERATIONS = 13
    }
}

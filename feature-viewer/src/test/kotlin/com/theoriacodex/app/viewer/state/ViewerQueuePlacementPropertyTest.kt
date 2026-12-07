package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.viewerPostNavigation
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

    @Test fun `random queueing, playing, jumping, paging and new sessions keep one order with the queue next and played posts where they were shown (ADR 0260)`() {
        repeat(SEQUENCES) { seed -> Run(seed).play() }
    }

    private inner class Run(private val seed: Int) {
        private val random = Random(seed)
        private val stream = MutableList(FIRST_PAGE) { post("s$it") }
        private val later = MutableList(LATER_POSTS) { post("s${FIRST_PAGE + it}") }
        private val outside = List(OUTSIDE_POSTS) { post("q$it") }
        private val queuedEver = mutableSetOf<PostId>()
        private val played = mutableSetOf<PostId>()
        private var identity = this@ViewerQueuePlacementPropertyTest.identity
        private var sessions = 0
        private var before = emptyList<PostId>()
        private var pendingBefore = emptySet<PostId>()
        private val log = mutableListOf<String>()
        private var shared = listOf<ViewerQueueEntry>()
        private var nextEntry = 1L
        private var state = createViewerUiState(identity, stream.toList())

        fun play() = repeat(STEPS) {
            before = viewerPostNavigation(state).pages.map { it.post.id }
            pendingBefore = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
            step()
            state.currentPage?.post?.id?.takeIf { it in pendingBefore }?.let(played::add)
            check()
        }

        private fun step() {
            val navigation = viewerPostNavigation(state)
            when (random.nextInt(OPERATIONS)) {
                0 -> queue((stream + outside).random(random), first = false)
                1 -> queue((stream + outside).random(random), first = true)
                2 -> navigation.pages.getOrNull(navigation.currentIndex + 1)?.let { select(it.post.id, "advance") }
                3 -> select(navigation.pages.random(random).post.id, "jump")
                4 -> played.randomOrNull(random)?.let { id -> queue(postOf(id), first = random.nextBoolean()) }
                5 -> appendPage()
                else -> newSession()
            }
        }

        private fun queue(post: Post, first: Boolean) {
            log += "${if (first) "play next" else "add"} ${post.id.sourcePostId}"
            queuedEver += post.id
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

        private fun newSession() {
            identity = identity.copy(value = "placement-${++sessions}")
            val start = random.nextInt(stream.size)
            log += "new session at ${stream[start].id.sourcePostId}"
            act(ViewerAction.ReplaceSession(identity, stream.toList(), initialPageIndex = start))
            act(ViewerAction.QueueChanged(shared))
            played.clear()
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
            val pending = state.queue.entries.map { it.post.id }.filterNot { it == current }
            val required = stream.map { it.id } + state.queue.entries.map { it.post.id } + played
            val untouched = stream.map { it.id }.filterNot { it in queuedEver }
            val where = "seed $seed after ${log.joinToString(", ")}: ${ids.map { it.sourcePostId }}, current ${current?.sourcePostId}"
            assertEquals("a post shows twice, $where", ids.distinct(), ids)
            required.forEach { id -> assertTrue("${id.sourcePostId} is missing, $where", id in ids) }
            assertEquals("the queue is not next, $where", pending, ids.drop(navigation.currentIndex + 1).take(pending.size))
            assertEquals("never-queued posts left stream order, $where", untouched, ids.filter { it in untouched })
            val pendingNow = state.queue.entries.mapTo(mutableSetOf()) { it.post.id }
            val stable = ids.filter { it in before && it !in pendingNow && it !in pendingBefore }
            played.filter { it in stable }.forEach { moved ->
                assertEquals("played ${moved.sourcePostId} moved among shown posts, $where", before.filter { it in stable }.relativeTo(moved), stable.relativeTo(moved))
            }
        }

        private fun List<PostId>.relativeTo(id: PostId) = indexOf(id).let { at -> take(at).toSet() to drop(at + 1).toSet() }

        private fun postOf(id: PostId) = (stream + later + outside).first { it.id == id }
    }

    private fun post(id: String): Post {
        val ref = ImageRef(url = "https://media.example/$id.jpg", localPath = null, mime = "image/jpeg", progressiveUrls = emptyList())
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = ref, full = ref, media = listOf(ref), pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val SEQUENCES = 3_000
        const val STEPS = 30
        const val FIRST_PAGE = 6
        const val LATER_POSTS = 4
        const val OUTSIDE_POSTS = 3
        const val OPERATIONS = 7
    }
}

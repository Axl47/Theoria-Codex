package com.theoriacodex.app.ui

import com.theoriacodex.app.codex.CODEX_READ_FAILED
import com.theoriacodex.app.ui.routes.removableCodexId
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.testViewerOwner
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodexChannelTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val smartId = ProfileLibraryIds.smartCodex(DEFAULT_MAIN_PROFILE_ID, "rule")
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val read = mutableListOf<String>()
    private val launched = mutableListOf<Pair<List<String>, ViewerLaunchContext>>()
    private val toasts = mutableListOf<String>()

    private val channel = CodexChannel(
        SoleJob(scope),
        members = { codexId ->
            read += codexId
            gates[codexId]?.await()
            check(codexId != "unreadable") { "read failed" }
            if (codexId == "empty") emptyList() else listOf(post("$codexId-a"), post("$codexId-b"))
        },
        play = { posts, context -> launched += posts.map { it.id.sourcePostId } to context },
        toast = { toasts += it },
    )

    @Test fun `a Smart Codex plays as a Channel from its screen and from its tile, with no Remove from Codex`() {
        channel.play(smartId, listOf(post("shown")))
        scope.runCurrent()
        channel.play(smartId, null)
        scope.runCurrent()

        assertEquals(listOf(smartId), read)
        assertEquals(listOf(listOf("shown"), listOf("$smartId-a", "$smartId-b")), launched.map { it.first })
        val (posts, context) = launched.last()
        assertEquals("codex:$smartId" to 0, context.queryHash to context.startIndex)
        assertNull(context.removableCodexId())
        val viewer = testViewerOwner(scopeOverride = scope)
        viewer.replaceSession(ViewerSession(posts.map(::post), context, startsChannel = true))
        assertTrue(viewer.state.value.controls.slideshow)
        assertEquals(0, viewer.state.value.currentPageIndex)
    }

    @Test fun `a Codex that could not be read says so and opens nothing (ADR 0296)`() {
        channel.play("unreadable", null)
        scope.runCurrent()

        assertEquals(emptyList<Pair<List<String>, ViewerLaunchContext>>(), launched)
        assertEquals(listOf(CODEX_READ_FAILED), toasts)
    }

    @Test fun `an empty Codex opens nothing, and a second Play replaces a slow first one`() {
        gates["slow"] = CompletableDeferred()
        channel.play("slow", null)
        scope.runCurrent()
        channel.play("empty", null)
        scope.runCurrent()
        gates.getValue("slow").complete(Unit)
        scope.runCurrent()

        assertEquals(listOf("slow", "empty"), read)
        assertTrue(launched.isEmpty())
    }

    private fun post(id: String) = Post(
        id = PostId(SourceKey.GELBOORU, id), preview = ImageRef("https://example.test/$id.jpg", null, null), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )
}

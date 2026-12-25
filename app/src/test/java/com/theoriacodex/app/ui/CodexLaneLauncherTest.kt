package com.theoriacodex.app.ui

import com.theoriacodex.app.codex.CODEX_READ_FAILED
import com.theoriacodex.app.recommend.CodexLaneSeed
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodexLaneLauncherTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val published = mutableListOf<CodexLaneSeed>()
    private val toasts = mutableListOf<String>()
    private var showed = 0
    private var profile = "profile"
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var failStoredRead = false

    private val launcher = CodexLaneLauncher(
        scope = scope,
        activeProfileId = { profile },
        enabledSources = { listOf(SourceKey.GELBOORU, SourceKey.DANBOORU) },
        storedPosts = { codexId ->
            gates[codexId]?.await()
            check(!failStoredRead) { "read failed" }
            listOf(post("$codexId-a", "$codexId-tag"))
        },
        publish = { published += it },
        toast = { toasts += it },
        showForYou = { showed++ },
    )

    private fun request(codexId: String, displayed: List<Post>? = null, selected: Set<String> = emptySet()) =
        CodexLaneRequest("profile", codexId, codexId, displayed, selectedSourceIds = selected)

    private fun post(id: String, tag: String, source: SourceKey = SourceKey.GELBOORU) = Post(
        id = PostId(source, id), preview = ImageRef(null, null, null), full = null, pageUrl = null, width = null, height = null,
        canonicalTags = listOf(tag), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    @Test
    fun `an older slower tap never publishes or navigates after a newer one (ADR 0249)`() {
        gates["slow"] = CompletableDeferred()
        launcher.launch(request("slow"))
        scope.runCurrent()
        launcher.launch(request("fast"))
        scope.runCurrent()
        gates.getValue("slow").complete(Unit)
        scope.runCurrent()

        assertEquals(listOf("fast"), published.map(CodexLaneSeed::codexId))
        assertEquals(1, showed)
    }

    @Test
    fun `a profile switched before the seed is ready publishes nothing`() {
        gates["codex"] = CompletableDeferred()
        launcher.launch(request("codex"))
        scope.runCurrent()
        profile = "other"
        gates.getValue("codex").complete(Unit)
        scope.runCurrent()

        assertEquals(emptyList<CodexLaneSeed>(), published)
        assertEquals(emptyList<String>(), toasts)
        assertEquals(0, showed)
    }

    @Test
    fun `a Codex that could not be read says so instead of blaming its tags (ADR 0296)`() {
        failStoredRead = true
        launcher.launch(request("codex"))
        scope.runCurrent()

        assertEquals(listOf(CODEX_READ_FAILED), toasts)
        assertEquals(0, showed)
    }

    @Test
    fun `a read that fails after the profile switched says nothing`() {
        failStoredRead = true
        gates["codex"] = CompletableDeferred()
        launcher.launch(request("codex"))
        scope.runCurrent()
        profile = "other"
        gates.getValue("codex").complete(Unit)
        scope.runCurrent()

        assertEquals(emptyList<String>(), toasts)
    }

    @Test
    fun `a Codex whose sources For You leaves out says so instead of blaming its tags`() {
        launcher.launch(request("codex", displayed = listOf(post("off", "tag", SourceKey.PIXIV))))
        scope.runCurrent()
        launcher.launch(request("codex", displayed = listOf(post("filtered", "tag")), selected = setOf(SourceKey.DANBOORU.id)))
        scope.runCurrent()
        launcher.launch(request("codex", displayed = listOf(post("untagged", "", SourceKey.PIXIV))))
        scope.runCurrent()

        val off = "This Codex's sources are off in For You"
        assertEquals(listOf(off, off, "Not enough tags to match"), toasts)
        assertEquals(0, showed)
    }

    @Test
    fun `the posts the screen displays seed the lane without reading the stored collection`() {
        failStoredRead = true
        launcher.launch(request("codex", displayed = listOf(post("shown", "shown-tag"))))
        scope.runCurrent()

        assertEquals(listOf("shown-tag"), published.single().lanes.flatMap { it.tags })
        assertEquals(1, showed)
    }
}

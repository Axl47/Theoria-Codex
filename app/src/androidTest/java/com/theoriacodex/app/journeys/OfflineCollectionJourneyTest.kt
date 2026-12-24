package com.theoriacodex.app.journeys

import com.theoriacodex.app.library.LibrarySection
import android.graphics.Color
import android.graphics.BitmapFactory
import android.view.View
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isNotDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.media.MediaCacheMaintenance
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.After

class OfflineCollectionJourneyTest : AppJourneyFixture() {
    private var diagnostics: OfflineImageDiagnostics? = null

    @After fun restoreImageLoader() { diagnostics?.close() }

    @Test
    fun collectionDownloadSurvivesDisposableClearAndColdGraphThenViewerSwipesWithoutProviderResolution() {
        diagnostics = OfflineImageDiagnostics()
        val sourcePosts = posts.getValue(SourceKey.PIXIV).take(2)
        val snapshots = sourcePosts.map { post ->
            val remote = ImageRef("https://unavailable.invalid/${post.id.sourcePostId}.png", null, "image/png")
            post.copy(full = remote, media = listOf(remote), mediaCount = 1)
        }
        val collection = io {
            container.content.ensureCodex(profileScopedCodexId("profile-main", "offline"), "Offline collection")
                .also { container.content.addItems(it.codexId, snapshots) }
        }
        launch()
        library(LibrarySection.Codices)
        longPress(compose.onNodeWithText("Offline collection"))
        activate(compose.onNodeWithText("Make available offline"))
        val offline = requireNotNull(container.features.offlineMedia)
        waitFor("offline store keeps 2 posts") { offline.store.snapshot.value?.postCount == 2 }
        activate(compose.onNodeWithContentDescription("Library actions"))
        activate(compose.onNodeWithText("Transfers"))
        waitFor("Library shows 2 posts offline") { compose.onNodeWithText("2 posts offline").isDisplayed() }
        val localPaths = io { sourcePosts.map { requireNotNull(offline.find(it.id)?.full?.localPath) } }
        assertTrue(localPaths.all { File(it).isFile })
        localPaths.forEach { path ->
            val decoded = requireNotNull(BitmapFactory.decodeFile(path)) { OfflineImageDiagnostics.decodeSummary(path) }
            try {
                assertEquals("Retained PNG decodes as cyan", Color.CYAN, decoded.getPixel(decoded.width / 2, decoded.height / 2))
            } finally {
                decoded.recycle()
            }
        }
        io {
            sourcePosts.mapNotNull { it.full?.localPath }.distinct().forEach { path ->
                assertTrue(path !in localPaths)
                assertTrue(File(path).delete())
            }
        }
        io {
            MediaCacheMaintenance(InstrumentationRegistry.getInstrumentation().targetContext, container.data.cacheRepository,
                container.sources.pixivUgoiraClient, container.data.clearFirstPages).clear()
        }
        assertTrue(localPaths.all { File(it).isFile })
        coldGraphRelaunch()
        library(LibrarySection.Codices)
        activate(compose.onNodeWithText("Offline collection"))
        val ordered = io { container.content.observeCodexPosts(collection.codexId, CodexSortMode.NEWEST_SAVED).first() }
        container.registry.resolveRequests.clear()
        activate(compose.onNodeWithTag(searchCardTestTag(ordered.first().id)))
        waitFor("Viewer records the first offline post") {
            io { container.data.recentsRepository.observeWatchedPosts().first().any { it.post.id == ordered.first().id } }
        }
        val activeMedia = compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true)
        waitFor("Viewer displays the first active media surface") {
            activeMedia.isDisplayed()
        }
        awaitFixturePixels("first-offline-post", localPaths)
        compose.onNodeWithContentDescription(requireNotNull(ordered.first().title)).assertIsDisplayed()
        activeMedia.performTouchInput {
            swipe(
                start = Offset(width * 0.85f, height * 0.5f),
                end = Offset(width * 0.15f, height * 0.5f),
                durationMillis = 400L,
            )
        }
        waitFor("Viewer swipe records the second offline post") {
            io { container.data.recentsRepository.observeWatchedPosts().first().any { it.post.id == ordered.last().id } }
        }
        awaitFixturePixels("second-offline-post", localPaths)
        compose.onNodeWithContentDescription(requireNotNull(ordered.last().title)).assertIsDisplayed()
        val viewed = io { container.data.recentsRepository.observeWatchedPosts().first() }
        assertEquals(ordered.map { it.id }.toSet(), viewed.map { it.post.id }.toSet())
        viewed.forEach { entry ->
            val original = sourcePosts.single { it.id == entry.post.id }
            assertEquals(original.full?.mime, entry.post.full?.mime)
            val persistedMedia = listOfNotNull(entry.post.preview, entry.post.full) + entry.post.media
            assertTrue(persistedMedia.none { it.localPath in localPaths })
        }
        val retainedOffline = requireNotNull(container.features.offlineMedia)
        assertEquals(localPaths.toSet(), io {
            sourcePosts.map { requireNotNull(retainedOffline.find(it.id)?.full?.localPath) }.toSet()
        })
        assertTrue(localPaths.all { File(it).isFile })
        assertTrue(container.registry.resolveRequests.isEmpty())
        captureDiagnostics("completed", localPaths)
    }

    @Test
    fun aFailedOfflineSaveKeepsItsRetryThroughALaterSaveAndARelaunch() {
        val (failing, later) = posts.getValue(SourceKey.PIXIV).takeLast(2)
        val media = File(requireNotNull(failing.full?.localPath))
        val bytes = media.readBytes()
        assertTrue(media.delete())
        val collection = io { container.content.ensureCodex(profileScopedCodexId("profile-main", "saves"), "Saves") }
        fun save(post: Post) = io { container.workflows.codexTransfer.save(collection.codexId, listOf(post), cacheFullImage = true) }
        launch()
        save(failing)
        openTransfers()
        val retry = compose.onNodeWithText("Retry")
        waitFor("Transfers offers Retry for the failed save") { retry.isDisplayed() }
        save(later)
        waitFor("Transfers shows the later save") { compose.onNodeWithText("1 post offline").isDisplayed() }
        retry.assertIsDisplayed()

        coldGraphRelaunch()
        openTransfers()
        waitFor("Transfers offers Retry after a relaunch") { retry.isDisplayed() }
        media.writeBytes(bytes)
        activate(retry)
        waitFor("Transfers shows both saves and no Retry") {
            compose.onNodeWithText("2 posts offline").isDisplayed() && retry.isNotDisplayed()
        }
    }

    @Test
    fun aPostAddedToACodexWhosePostsAllFailedIsKeptOffline() {
        val (failing, later) = posts.getValue(SourceKey.PIXIV).takeLast(2)
        assertTrue(File(requireNotNull(failing.full?.localPath)).delete())
        val collection = io { container.content.ensureCodex(profileScopedCodexId("profile-main", "kept"), "Kept Codex") }
        fun save(post: Post) = io { container.workflows.codexTransfer.save(collection.codexId, listOf(post), cacheFullImage = false) }
        save(failing)
        launch()
        library(LibrarySection.Codices)
        longPress(compose.onNodeWithText("Kept Codex"))
        activate(compose.onNodeWithText("Make available offline"))
        openTransfers()
        val retry = compose.onNodeWithText("Retry")
        waitFor("Transfers offers Retry for the failed Codex") { retry.isDisplayed() }
        compose.onNodeWithText("0 posts offline").assertIsDisplayed()
        save(later)
        waitFor("Transfers shows the added post") { compose.onNodeWithText("1 post offline").isDisplayed() }
        retry.assertIsDisplayed()
    }

    private fun openTransfers() {
        library(LibrarySection.Codices)
        activate(compose.onNodeWithContentDescription("Library actions"))
        activate(compose.onNodeWithText("Transfers"))
    }

    override fun customizePost(index: Int, post: Post): Post {
        if (index != 58) return post
        val own = solidImage("late-${post.id.source.id}", Color.CYAN)
        return post.copy(full = own, media = listOf(own), mediaCount = 1)
    }

    private fun awaitFixturePixels(label: String, retainedPaths: List<String>) {
        lateinit var decor: View
        scenario.onActivity { decor = it.window.decorView }
        try {
            waitFor("$label renders the retained cyan PNG") {
                requireNotNull(diagnostics).activeMediaShowsFixturePixels(compose, decor)
            }
        } catch (timeout: ComposeTimeoutException) {
            try {
                captureDiagnostics(label, retainedPaths)
            } catch (captureFailure: Exception) {
                timeout.addSuppressed(captureFailure)
            }
            throw timeout
        }
    }

    private fun captureDiagnostics(label: String, retainedPaths: List<String>) {
        lateinit var decor: View
        scenario.onActivity { decor = it.window.decorView }
        requireNotNull(diagnostics).capture(label, compose, decor, retainedPaths)
    }

}

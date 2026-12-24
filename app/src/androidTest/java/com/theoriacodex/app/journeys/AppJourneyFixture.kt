package com.theoriacodex.app.journeys

import com.theoriacodex.app.library.LIBRARY_SETTINGS_TAG
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.library.librarySectionTag
import android.graphics.Bitmap
import android.graphics.Color
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.IdlingResource
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeWithVelocity
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.theoriacodex.app.DEVICE_WAIT_MS
import com.theoriacodex.app.codex.SAVE_TO_CODEX_SHEET_TAG
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.JourneyTestActivity
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.semanticsTree
import com.theoriacodex.app.waitFor
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PictureLikeness
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.rules.ExternalResource

internal const val CHANNEL_CLOCK_STEP_MS = 250L
private const val IME_WINDOW_VISIBLE = 0x2

abstract class AppJourneyFixture {
    @get:Rule(order = 0) val compose = createEmptyComposeRule()
    @get:Rule(order = 1) val teardown = object : ExternalResource() {
        override fun after() = closeFixture()
    }
    @get:Rule(order = 2) val playbackErrors = PlaybackErrorRecorder()
    @get:Rule(order = 3) val failureEvidence = JourneyFailureEvidence(compose).apply {
        evidence("requests") { container.registry.requests.joinToString("\n") }
        evidence("playback-errors") { playbackErrors.report() }
    }
    protected lateinit var container: JourneyAppContainer
    protected lateinit var posts: Map<SourceKey, List<Post>>
    protected lateinit var scenario: ActivityScenario<JourneyTestActivity>
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var directory: File

    @Before
    fun prepareFixture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.theoriacodex.debug")
        directory = File(context.cacheDir, "journey-${UUID.randomUUID()}").apply { mkdirs() }
        posts = fixturePosts(solidImage("landscape", Color.CYAN))
        openGraph()
    }

    protected open fun fixturePosts(media: ImageRef): Map<SourceKey, List<Post>> =
        listOf(SourceKey.PIXIV, SourceKey.GELBOORU).associateWith { source ->
            (0 until 60).map { index ->
                Post(
                    id = PostId(source, "journey-$index"), preview = media, full = media,
                    pageUrl = null, width = 320, height = 320,
                    canonicalTags = listOf("landscape", if (index % 2 == 0) "blue" else "green", "multi",
                        if (source == SourceKey.PIXIV) "pixiv_seed" else "gelbooru_seed"),
                    rawTags = emptyList(), authorName = "Journey artist", createdAtEpochMs = 1_000L + index,
                    title = "${source.id} landscape $index",
                    creatorProfile = CreatorProfile(source, "Journey artist", "journey-artist", uploadsQuery = "journey-artist"),
                ).let { customizePost(index, it) }
            }
        }

    protected open val providerShapedSources: Set<SourceKey> = emptySet()

    protected open val withSeries: Boolean = false

    protected open val pictureLikeness: PictureLikeness = PictureLikeness.None

    protected open fun customizePost(index: Int, post: Post): Post = post

    protected fun solidImage(name: String, color: Int): ImageRef {
        val image = directory.resolve("$name.png")
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return ImageRef(null, image.absolutePath, "image/png")
    }

    protected fun solidPoster(name: String, color: Int): ImageRef =
        ImageRef(Uri.fromFile(File(checkNotNull(solidImage(name, color).localPath))).toString(), null, "image/png")

    protected fun fixtureMedia(name: String, mime: String, bytes: ByteArray): ImageRef {
        val file = directory.resolve(name).apply { writeBytes(bytes) }
        return ImageRef(null, file.absolutePath, mime, isAnimated = mime != "image/png")
    }

    protected fun assetVideo(asset: String, name: String): ImageRef {
        val video = directory.resolve("$name.${asset.substringAfterLast('.')}")
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            video.outputStream().use(input::copyTo)
        }
        return ImageRef(null, video.absolutePath, "video/mp4")
    }

    protected fun patternImage(name: String): ImageRef {
        val image = directory.resolve("$name.png")
        val size = 320
        val pixels = IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            Color.rgb((x * 7 + y * 3) % 256, (x * y / 64) % 256, if ((x / 40 + y / 40) % 2 == 0) 40 else 220)
        }
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return ImageRef(Uri.fromFile(image).toString(), null, "image/png")
    }

    private fun openGraph() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        container = io {
            JourneyAppContainer(
                context, directory, posts, scope, pageSize = 20, providerShapedSources = providerShapedSources,
                episodeVideo = if (withSeries) File(checkNotNull(assetVideo("resume-clip.mp4", "series-episode").localPath)) else null,
                pictureLikeness = pictureLikeness, hashesSavedPictures = true,
            )
                .also { it.awaitReady() }
        }
    }

    protected fun coldGraphRelaunch(beforeLaunch: () -> Unit = {}) {
        closeApp()
        io { container.shutdown() }
        openGraph()
        beforeLaunch()
        launch()
    }

    protected fun launch() {
        JourneyTestActivity.fixtureContainer = container
        scenario = ActivityScenario.launch(JourneyTestActivity::class.java)
        waitFor("app shows its Search tab after launch", timeoutMillis = 15_000) {
            compose.onNodeWithContentDescription("Search").isDisplayed()
        }
    }

    protected fun launch(link: Uri) {
        JourneyTestActivity.fixtureContainer = container
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch(Intent(context, JourneyTestActivity::class.java).setData(link))
    }

    protected fun tab(label: String) {
        activate(compose.onNodeWithContentDescription(label))
        compose.waitForIdle()
    }

    protected fun library(section: LibrarySection) {
        tab("Library")
        activate(compose.onNodeWithTag(librarySectionTag(section)))
        compose.waitForIdle()
    }

    protected fun openSettings() {
        tab("Library")
        activate(compose.onNodeWithTag(LIBRARY_SETTINGS_TAG))
        compose.waitForIdle()
    }

    protected fun openRecentsSection(label: String) {
        activate(compose.onNodeWithContentDescription("Filter History by section"))
        activate(compose.onNodeWithText(label))
        compose.waitForIdle()
    }

    protected fun openSearchPost(
        index: Int,
        recentSearch: String,
        source: SourceKey = SourceKey.PIXIV,
        tags: List<String> = listOf("multi"),
    ) {
        openRecentSearch(recentSearch, source, tags)
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(source)[index].id))
        waitFor("search result card $index for \"$recentSearch\" is displayed") { card.isDisplayed() }
        activate(card)
    }

    protected fun selectedPost(): String? = compose.onAllNodes(isSelected()).fetchSemanticsNodes()
        .firstNotNullOfOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.removePrefix("Open post ")
                ?.takeIf { it.startsWith("journey-") }
        }

    protected fun openRecentSearch(recentSearch: String, source: SourceKey = SourceKey.PIXIV, tags: List<String> = listOf("multi")) {
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(source), tags, emptyList(), SortMode.POPULAR, null),
                recentSearch,
            )
        }
        launch()
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$recentSearch"))
    }

    protected fun openCreatorPage(recentSearch: String) {
        openRecentSearch(recentSearch)
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id))
        waitFor("creator search card is displayed") { card.isDisplayed() }
        longPress(card)
        activate(compose.onNodeWithContentDescription("Open Journey artist's profile"))
    }

    protected fun activate(node: SemanticsNodeInteraction) {
        waitForNode(node, "displayed and enabled") { node.isDisplayed() && isEnabled().matches(node.fetchSemanticsNode()) }
        node.performSemanticsAction(SemanticsActions.OnClick)
    }

    protected fun saveToCodex(name: String) {
        val destination = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag(SAVE_TO_CODEX_SHEET_TAG)))
        activate(destination)
    }

    protected fun longPress(node: SemanticsNodeInteraction) {
        waitForNode(node, "displayed for a long press") { node.isDisplayed() }
        node.performSemanticsAction(SemanticsActions.OnLongClick)
    }

    protected fun submitSearch() {
        val input = compose.onNodeWithTag("Search query input")
        waitFor("Search query input is displayed") { input.isDisplayed() }
        input.performImeAction()
    }

    protected fun addSearchTag(value: String) {
        val input = compose.onNodeWithTag("Search query input")
        waitFor("Search query input is empty before typing \"$value\"") {
            input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty()
        }
        activate(input)
        input.performTextInput(value)
        val add = hasAnyDescendant(hasText("Add", substring = false)) and
            isEnabled() and hasClickAction() and !hasSetTextAction()
        waitFor("Search query input holds \"$value\" and an enabled Add button shows") {
            input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == value &&
                compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        activate(compose.onNode(add, useUnmergedTree = true))
        try {
            waitFor("\"$value\" becomes a tag chip and the input clears") {
                input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty() &&
                    compose.onAllNodes(hasText(value, substring = false) and hasClickAction())
                        .fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(
                "Tag entry did not settle for $value; input=" +
                    input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text + "\n" +
                    compose.onNodeWithTag("Search composer", useUnmergedTree = true).printToString(),
                timeout,
            )
        }
    }

    protected fun scrollToFirstVisibleCard(source: SourceKey, index: Int, maxDrags: Int = 24) {
        val grid = compose.onNodeWithTag("Search results", useUnmergedTree = true)
        repeat(maxDrags) {
            val viewport = grid.fetchSemanticsNode().boundsInRoot
            val targetTop = visibleCard(source, index, viewport)?.positionInRoot?.y?.minus(viewport.top)
            val previousVisible = index > 0 && visibleCard(source, index - 1, viewport) != null
            if (targetTop != null && targetTop <= -1f && !previousVisible) {
                compose.onNodeWithTag(searchCardTestTag(posts.getValue(source)[index].id)).assertIsDisplayed()
                return
            }
            val overshoot = viewport.width * 0.08f
            val distance = if (targetTop == null) viewport.height * 0.45f else {
                (targetTop + overshoot).coerceIn(overshoot, viewport.height * 0.45f)
            }
            grid.performTouchInput {
                val start = Offset(centerX, height * 0.8f)
                swipeWithVelocity(start, start - Offset(0f, distance), endVelocity = 0f, durationMillis = 600L)
            }
            compose.waitForIdle()
        }
        throw AssertionError("Search card $index did not become the first visible fixture row after $maxDrags drags")
    }

    private fun visibleCard(source: SourceKey, index: Int, viewport: Rect): SemanticsNode? {
        val tag = searchCardTestTag(posts.getValue(source)[index].id)
        return compose.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.takeIf { node ->
            val bounds = node.boundsInRoot
            bounds.height > 0f && bounds.bottom > viewport.top && bounds.top < viewport.bottom
        }
    }

    protected fun waitForKeyboard(shown: Boolean) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        waitFor(if (shown) "the keyboard comes up" else "the keyboard leaves the screen") {
            val window = device.executeShellCommand("dumpsys input_method").substringAfter("mImeWindowVis=").takeWhile(Char::isDigit).toInt()
            (window and IME_WINDOW_VISIBLE != 0) == shown
        }
    }

    protected fun pressSystemBack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val app = instrumentation.targetContext.packageName
        waitFor(
            "the app's window has input focus for system Back",
            diagnostics = {
                "Input focus is on ${device.currentPackageName}, not $app, so system Back cannot reach the app. After a " +
                    "cold boot this is usually a System UI \"isn't responding\" dialog; CI hides those with " +
                    "`adb shell settings put global hide_error_dialogs 1`."
            },
        ) { device.currentPackageName == app }
        device.pressBack()
    }

    protected fun waitFor(
        what: String,
        timeoutMillis: Long = DEVICE_WAIT_MS,
        diagnostics: () -> String = { compose.semanticsTree() },
        clockStepMillis: Long = 0,
        condition: () -> Boolean,
    ) = compose.waitFor(what, timeoutMillis, diagnostics, clockStepMillis, condition)

    private fun waitForNode(node: SemanticsNodeInteraction, what: String, condition: () -> Boolean) =
        waitFor("control is $what", diagnostics = {
            runCatching { node.printToString() }.getOrElse { it.message.orEmpty() } + "\n" + compose.semanticsTree()
        }, condition = condition)

    protected fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { block() }

    protected fun watchedPosts(): List<RecentPostEntry> =
        io { container.data.recentsRepository.observeWatchedPosts().first() }.sortedBy { it.viewedAtEpochMs }

    protected fun watchTimes(): String =
        "watched " + watchedPosts().joinToString { "${it.post.id.sourcePostId} at ${it.viewedAtEpochMs}" }

    private fun closeApp() {
        if (::scenario.isInitialized) scenario.close()
        JourneyTestActivity.fixtureContainer = null
        if (!::container.isInitialized) return
        val graph = container
        val stores = object : IdlingResource {
            override val isIdleNow: Boolean get() = graph.storesIdle
        }
        compose.registerIdlingResource(stores)
        try {
            Espresso.onIdle()
        } finally {
            compose.unregisterIdlingResource(stores)
        }
    }

    private fun closeFixture() {
        try {
            closeApp()
        } finally {
            if (::container.isInitialized) io { container.shutdown() }
            scope.cancel()
            if (::directory.isInitialized) directory.deleteRecursively()
        }
    }
}

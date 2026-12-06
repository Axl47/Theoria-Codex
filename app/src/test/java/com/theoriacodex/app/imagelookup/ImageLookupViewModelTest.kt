package com.theoriacodex.app.imagelookup

import android.app.Application
import android.graphics.Bitmap
import androidx.core.net.toUri
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.vision.CopyKind
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.PredictedTag
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImageLookupViewModelTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val scope = TestScope(UnconfinedTestDispatcher())
    private val first = LookupPicture.Shared("content://shared/first".toUri())
    private val second = LookupPicture.Shared("content://shared/second".toUri())
    private val pictures = mapOf(first to picture(), second to picture())
    private val character = PredictedTag("hatsune_miku", 0.9f, PredictedTag.Kind.CHARACTER)
    private val solo = PredictedTag("solo", 0.95f, PredictedTag.Kind.GENERAL)
    private val umbrella = PredictedTag("umbrella", 0.6f, PredictedTag.Kind.GENERAL)
    private val faint = PredictedTag("rain", 0.4f, PredictedTag.Kind.GENERAL)

    private fun picture() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

    private fun post(id: String) = Post(
        id = PostId(SourceKey.DANBOORU, id), preview = ImageRef("https://cdn.test/$id.jpg", null, "image/jpeg"), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
        createdAtEpochMs = null,
    )

    private fun lookup(
        analyse: suspend (Bitmap) -> PictureResult = { PictureResult.Analysed(listOf(solo), byteArrayOf(1)) },
        copies: suspend (Long?, ByteArray?, String?) -> List<LibraryCopy> = { _, _, _ -> emptyList() },
    ) = ImageLookupViewModel(
        read = { picture: LookupPicture -> pictures[picture]?.let { IncomingPicture(it, picture.hashCode().toLong()) } },
        analyse = analyse,
        copies = copies,
        resolve = { id -> post(id.sourcePostId) },
        baseRates = { mapOf("solo" to 0.9, "umbrella" to 0.02) },
        modelId = { "model-1" },
        scopeOverride = scope,
    )

    @Test
    fun `a second picture replaces the first, and the first's late answer is never shown (ADR 0246)`() {
        var firstAnswer: Continuation<PictureResult>? = null
        val viewModel = lookup(analyse = { picture ->
            if (picture === pictures[first]) suspendCoroutine { firstAnswer = it } else PictureResult.Analysed(listOf(umbrella), byteArrayOf(2))
        })

        viewModel.start(first)
        assertEquals(ImageLookupState.Reading, viewModel.state.value)
        viewModel.start(second)
        checkNotNull(firstAnswer).resume(PictureResult.Analysed(listOf(character), byteArrayOf(1)))
        scope.runCurrent()

        val found = viewModel.state.value as ImageLookupState.Found
        assertTrue(found.picture === pictures[second])
        assertEquals(listOf(umbrella), found.tags.map(LookupTag::tag))
    }

    @Test
    fun `dismissing while a picture is read leaves nothing to show when its answer arrives`() {
        var answer: Continuation<PictureResult>? = null
        val viewModel = lookup(analyse = { suspendCoroutine { answer = it } })

        viewModel.start(first)
        viewModel.dismiss()
        checkNotNull(answer).resume(PictureResult.Analysed(listOf(solo), byteArrayOf(1)))
        scope.runCurrent()

        assertEquals(ImageLookupState.Idle, viewModel.state.value)
    }

    @Test
    fun `a profile change looks the open picture up again, and a dismissed one stays closed`() {
        var lookups = 0
        val viewModel = lookup(copies = { _, _, _ ->
            lookups++
            emptyList()
        })

        viewModel.start(first)
        viewModel.refresh()
        assertEquals(2, lookups)
        assertTrue(viewModel.state.value is ImageLookupState.Found)

        viewModel.dismiss()
        viewModel.refresh()
        assertEquals(2, lookups)
        assertEquals(ImageLookupState.Idle, viewModel.state.value)
    }

    @Test
    fun `a grabbed page or frame is looked up again from its own bytes when the profile changes (ADR 0246)`() {
        val grabbed = LookupPicture.Grabbed(byteArrayOf(9))
        val read = mutableListOf<LookupPicture>()
        val viewModel = ImageLookupViewModel(
            read = { picture -> read += picture; IncomingPicture(picture(), null) },
            analyse = { PictureResult.Unavailable }, copies = { _, _, _ -> emptyList() }, resolve = { null },
            baseRates = { emptyMap() }, modelId = { null }, scopeOverride = scope,
        )

        viewModel.start(grabbed)
        viewModel.refresh()

        assertEquals(2, read.size)
        assertTrue(read.all { it === grabbed })
        assertTrue(viewModel.state.value is ImageLookupState.Found)
    }

    @Test
    fun `without the model the Library is still searched by picture hash and tags ask for the model`() {
        val asked = mutableListOf<Triple<Long?, ByteArray?, String?>>()
        val viewModel = lookup(analyse = { PictureResult.Unavailable }, copies = { hash, embedding, model ->
            asked += Triple(hash, embedding, model)
            listOf(
                LibraryCopy(PostId(SourceKey.DANBOORU, "copy"), CopyKind.SamePicture, null),
                LibraryCopy(PostId(SourceKey.DANBOORU, "twin"), CopyKind.SamePicture, null),
            )
        })

        viewModel.start(first)

        val found = viewModel.state.value as ImageLookupState.Found
        assertEquals(listOf(Triple(first.hashCode().toLong(), null, null)), asked)
        assertEquals(listOf("copy", "twin"), found.matches.map { it.id.sourcePostId })
        assertTrue(found.tagsNeedModel)
        assertTrue(found.tags.isEmpty())
    }

    @Test
    fun `the picture's embedding is matched, a failing Library still shows the tags, and an unreadable picture says so`() {
        val embeddings = mutableListOf<Pair<ByteArray?, String?>>()
        val viewModel = lookup(copies = { _, embedding, model ->
            embeddings += embedding to model
            error("database closed")
        })

        viewModel.start(first)
        val found = viewModel.state.value as ImageLookupState.Found
        assertEquals(listOf(1.toByte()) to "model-1", embeddings.single().let { it.first?.toList() to it.second })
        assertTrue(found.matches.isEmpty())
        assertFalse(found.tagsNeedModel)
        assertEquals(listOf(solo), found.tags.map(LookupTag::tag))

        viewModel.start(LookupPicture.Shared("content://shared/gone".toUri()))
        assertEquals(ImageLookupState.Unreadable, viewModel.state.value)
    }

    @Test
    fun `characters are preselected and lead, otherwise only the most distinctive general tag is`() {
        val withCharacter = lookupTags(listOf(solo, umbrella, faint, character), mapOf("solo" to 0.9, "umbrella" to 0.02))
        assertEquals(listOf(character, umbrella, solo), withCharacter.map(LookupTag::tag))
        assertEquals(listOf(character), withCharacter.filter(LookupTag::selected).map(LookupTag::tag))

        val general = lookupTags(listOf(solo, umbrella), mapOf("solo" to 0.9, "umbrella" to 0.02))
        assertEquals(listOf(umbrella), general.filter(LookupTag::selected).map(LookupTag::tag))
        assertEquals("hatsune miku", withCharacter.first().label)
        assertEquals(listOf(listOf("umbrella", "solo")), listOf(general.toggled(solo).searchGroups().map { it.terms.single().value }))
    }

    @Test
    fun `a single site is offered only when it accepts every selected tag`() {
        val limits = mapOf(SourceKey.DANBOORU to SearchTermLimit(2), SourceKey.GELBOORU to SearchTermLimit(4))
        val sources = listOf(SourceKey.DANBOORU, SourceKey.GELBOORU, SourceKey.PIXIV)

        assertEquals(listOf(SourceKey.GELBOORU, SourceKey.PIXIV), sourcesFitting(3, sources, limits::get))
        assertEquals(sources, sourcesFitting(2, sources, limits::get))
    }
}

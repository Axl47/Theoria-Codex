package com.theoriacodex.app.media

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import coil.network.HttpException
import com.theoriacodex.domain.adapter.MediaRecoverySourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RemoteMediaRecoveryTest {
    @Test
    fun `recognizes only exact coil 404 failures including wrapped causes`() {
        assertTrue(isHttpNotFound(IllegalStateException("wrapped", httpFailure(404))))
        assertTrue(isHttpNotFound(IllegalStateException("wrapped", videoFailure(404))))
        assertFalse(isHttpNotFound(videoFailure(403)))
        assertFalse(isHttpNotFound(httpFailure(403)))
        assertFalse(isHttpNotFound(httpFailure(500)))
        assertFalse(isHttpNotFound(IllegalStateException("unrelated")))
    }

    @Test
    fun `dispatches recovery to the source capability`() = runTest {
        val post = samplePost()
        val recovered = post.copy(title = "recovered")
        val adapter = RecoveryAdapter { _, _ -> recovered }

        val result = recoverRemoteMedia(FakeRegistry(adapter), post, post.preview)

        assertSame(recovered, result)
    }

    @Test
    fun `falls back to ordinary resolution when source has no recovery capability`() = runTest {
        val post = samplePost()
        val recovered = post.copy(title = "resolved")
        val adapter = FakeSourceAdapter(SourceKey.HITOMI, onResolve = { recovered })

        val result = recoverRemoteMedia(FakeRegistry(adapter), post, post.preview)

        assertSame(recovered, result)
    }

    @Test
    fun `recovery cancellation propagates unchanged`() = runTest {
        val cancellation = CancellationException("cancel recovery")
        val adapter = RecoveryAdapter { _, _ -> throw cancellation }

        val failure = runCatching {
            recoverRemoteMedia(FakeRegistry(adapter), samplePost(), samplePost().preview)
        }.exceptionOrNull()

        assertSame(cancellation, failure)
    }

    private fun videoFailure(statusCode: Int) =
        HttpDataSource.InvalidResponseCodeException(statusCode, null, null, emptyMap(), DataSpec(Uri.EMPTY), ByteArray(0))

    private fun httpFailure(statusCode: Int): HttpException {
        val response = Response.Builder()
            .request(Request.Builder().url("https://media.example.test/file.webp").build())
            .protocol(Protocol.HTTP_1_1)
            .code(statusCode)
            .message("test")
            .build()
        return HttpException(response)
    }

    private fun samplePost() = Post(
        id = PostId(SourceKey.HITOMI, "1"),
        preview = ImageRef("https://example.test/stale.webp", null, "image/webp"),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )

    private class RecoveryAdapter(
        private val recover: suspend (Post, ImageRef) -> Post?,
    ) : SourceAdapter by FakeSourceAdapter(SourceKey.HITOMI, onResolve = { error("Not used") }), MediaRecoverySourceAdapter {
        override suspend fun recoverPostMedia(post: Post, failedMedia: ImageRef): Post? =
            recover(post, failedMedia)
    }
}

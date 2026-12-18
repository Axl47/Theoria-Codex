package com.theoriacodex.app.media

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.AnimationDownloadTimedOut
import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.app.viewer.UgoiraMuxerOutput
import com.theoriacodex.data.repository.CacheSettings
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowMediaMuxer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnimationExportDestinationTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var provider: ExportProvider
    private val marker = UUID.randomUUID().toString()

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = ExportProvider(temp.root)
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
    }

    @Test fun `saved export opens through its tracked content URI and missing file uses post fallback`() = runTest {
        val destination = AnimationExportDestination(context)
        val uri = destination.save("local.mp4", marker) { write(it, "complete") }
        val item = PostDownloadItem(2, PostDownloadRequest(testPost(), marker = marker), PostDownloadStatus.SAVED)
        val files = PostDownloadFiles(context)
        val local = requireNotNull(files.find(item))
        assertEquals(uri, local.uri)
        assertEquals("video/mp4", local.mime)
        var fileOpens = 0
        var postOpens = 0
        openPostDownload(item, { files.find(it) }, { fileOpens++; true }, { postOpens++ })
        assertEquals(1, fileOpens)
        assertEquals(0, postOpens)
        openPostDownload(item, { files.find(it) }, { false }, { postOpens++ })
        assertEquals(1, postOpens)
        provider.file(uri).delete()
        openPostDownload(item, { files.find(it) }, { error("Missing file must not open") }, { postOpens++ })
        assertEquals(2, postOpens)
        destination.deleteCompleted(marker)
        assertNull(destination.findCompleted(marker))
    }

    @Test fun `cancelled file lookup never opens a replacement post`() = runTest {
        val item = PostDownloadItem(2, PostDownloadRequest(testPost()))
        val result = runCatching {
            openPostDownload(item, { throw kotlinx.coroutines.CancellationException() },
                { error("Cancelled") }, { error("Cancelled") })
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test fun `explicit export deletion removes only its tracked destination and is safe to repeat`() {
        val destination = AnimationExportDestination(context)
        val first = destination.save("delete.mp4", marker) { write(it, "first") }
        val otherMarker = UUID.randomUUID().toString()
        val other = destination.save("keep.mp4", otherMarker) { write(it, "other") }
        destination.deleteCompleted(marker)
        assertNull(destination.findCompleted(marker))
        assertTrue(!provider.file(first).exists())
        assertEquals(other, destination.findCompleted(otherMarker))
        destination.deleteCompleted(marker)
    }

    @Test fun `explicit private export deletion removes the marker-bound file`() {
        provider.failInsert = true
        val destination = AnimationExportDestination(context)
        val uri = destination.save("private.mp4", marker) { write(it, "private") }
        destination.deleteCompleted(marker)
        assertTrue(!File(requireNotNull(uri.path)).exists())
    }

    @Test fun `publication acknowledgement loss and reopening never encode or insert twice`() {
        var encodes = 0
        provider.losePublishAcknowledgement = true
        val first = AnimationExportDestination(context).save("animation.mp4", marker) { encodes++; write(it, "complete") }
        val reopened = AnimationExportDestination(context)
        assertEquals(first, reopened.findCompleted(marker))
        assertEquals(first, reopened.save("renamed.mp4", marker) { error("Must reuse the completed public file") })
        assertEquals(1, provider.inserts)
        assertEquals(1, encodes)
        assertEquals("complete", provider.file(first).readText())
    }

    @Test fun `interrupted publication resumes the same pending row and truncates incomplete bytes`() {
        val first = AnimationExportDestination(context)
        try {
            first.save("animation.mp4", marker) { write(it, "partial bytes that must be replaced"); throw SimulatedProcessDeath() }
        } catch (_: SimulatedProcessDeath) { }
        assertNull(first.findCompleted(marker))
        val uri = AnimationExportDestination(context).save("animation.mp4", marker) { write(it, "done") }
        assertEquals(1, provider.inserts)
        assertEquals("done", provider.file(uri).readText())
        assertEquals(uri, first.findCompleted(marker))
        assertTrue(provider.includedPending)
    }

    @Config(shadows = [FailingMuxerStop::class])
    @Test fun `failed MP4 finalization discards both the pending row and the private fallback (ADR 0300)`() {
        val destination = AnimationExportDestination(context)
        var attempts = 0
        val failure = assertThrows(IllegalStateException::class.java) {
            destination.save("incomplete.mp4", marker) { fd ->
                attempts++
                startedOutput(fd).use { write(fd, "frames without an index") }
            }
        }
        assertEquals("Could not write MP4 index", failure.message)
        assertEquals(2, attempts)
        assertEquals(0, provider.rowCount)
        assertNull(destination.findCompleted(marker))
    }

    @Config(shadows = [FailingMuxerStop::class])
    @Test fun `cancellation survives failed MP4 finalization and deletes the pending row (ADR 0300)`() {
        val destination = AnimationExportDestination(context)
        val cancellation = assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            destination.save("cancelled.mp4", marker) { fd ->
                startedOutput(fd).use {
                    write(fd, "partial")
                    throw kotlinx.coroutines.CancellationException()
                }
            }
        }
        assertEquals("Could not write MP4 index", cancellation.suppressed.single().message)
        assertEquals(1, provider.inserts)
        assertEquals(0, provider.rowCount)
        assertTrue(temp.root.listFiles().isNullOrEmpty())
        assertNull(destination.findCompleted(marker))
    }

    @Test fun `a cancellation that arrives after encoding finished still deletes the row instead of publishing it`() {
        val destination = AnimationExportDestination(context)
        val result = runCatching {
            destination.save("late.mp4", marker, checkActive = { throw kotlinx.coroutines.CancellationException() }) {
                write(it, "complete")
            }
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(0, provider.rowCount)
        assertTrue(temp.root.listFiles().isNullOrEmpty())
        assertNull(destination.findCompleted(marker))
    }

    @Test fun `an unreadable source fails the export once, in the private fallback too (ADR 0300)`() {
        val unreadable = IOException("frame could not be decoded")
        for (publicFails in listOf(false, true)) {
            provider.failInsert = publicFails
            var encodes = 0
            val failure = runCatching {
                AnimationExportDestination(context).save("unreadable.mp4", marker) { encodes++; throw AnimationSourceFailure(unreadable) }
            }.exceptionOrNull()
            assertSame(unreadable, failure)
            assertEquals(1, encodes)
            assertEquals(0, provider.rowCount)
            assertNull(AnimationExportDestination(context).findCompleted(marker))
            assertTrue(temp.root.listFiles().isNullOrEmpty())
        }
    }

    @Test fun `private fallback is atomically completed and reconciled by marker`() {
        provider.failInsert = true
        val destination = AnimationExportDestination(context)
        val uri = destination.save("fallback.mp4", marker) { write(it, "private complete") }
        try {
            assertEquals("file", uri.scheme)
            assertEquals(uri, AnimationExportDestination(context).findCompleted(marker))
            assertEquals(uri, destination.save("another title.mp4", marker) { error("Must reuse the private file") })
            assertEquals("private complete", File(requireNotNull(uri.path)).readText())
        } finally { File(requireNotNull(uri.path)).delete() }
    }

    @Test fun `completed exports reconcile before settings provider lookup or another export`() = runTest {
        AnimationExportDestination(context).save("complete.mp4", marker) { write(it, "complete") }
        val backend = AndroidPostDownloadBackend(context,
            readSettings = { error("Must reconcile locally first") }, mediaLookup = { error("No source lookup") }, resolvePost = { error("No provider request") },
            exportAnimation = { _, _ -> error("No second encode") })
        val post = testPost().copy(id = PostId(SourceKey.PIXIV, "123"))
        assertEquals(PreparedPostDownload.Saved, backend.prepare(PostDownloadRequest(post, marker = marker, restored = true)))
    }

    @Test fun `legacy ambiguous preparation refuses to repeat an animation export`() = runTest {
        val media = ImageRef(null, null, PIXIV_UGOIRA_MIME)
        val post = testPost().copy(id = PostId(SourceKey.PIXIV, "123"), full = media, media = listOf(media))
        val backend = AndroidPostDownloadBackend(context, readSettings = { CacheSettings() },
            mediaLookup = { MediaLookupSources.None }, resolvePost = { post }, exportAnimation = { _, _ -> error("Untracked legacy export must not repeat") })
        assertTrue(runCatching { backend.prepare(PostDownloadRequest(post, restored = true, untrackedPreparation = true)) }
            .exceptionOrNull() is DownloadPreparationException)
    }

    @Test fun `an animation export that waits too long for its archive says so`() = runTest {
        val media = ImageRef(null, null, PIXIV_UGOIRA_MIME)
        val post = testPost().copy(id = PostId(SourceKey.PIXIV, "123"), full = media, media = listOf(media))
        val anyNetwork = CacheSettings(downloadsOverMetered = true, downloadsOverRoaming = true)
        val backend = AndroidPostDownloadBackend(context, readSettings = { anyNetwork },
            mediaLookup = { MediaLookupSources.None }, resolvePost = { post }, exportAnimation = { _, _ -> Result.failure(AnimationDownloadTimedOut()) })
        val failure = runCatching { backend.prepare(PostDownloadRequest(post, marker = marker)) }.exceptionOrNull()
        assertEquals("The animation took too long to download.", failure?.message)
    }

    private fun startedOutput(fd: FileDescriptor): UgoiraMuxerOutput {
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return UgoiraMuxerOutput(muxer).apply {
            onFormatChanged(MediaFormat.createVideoFormat("video/avc", 16, 16))
        }
    }

    private fun write(fd: FileDescriptor, text: String) {
        FileOutputStream(fd).apply { write(text.toByteArray()); flush() }
    }

    private class SimulatedProcessDeath : Error()

}

@Implements(MediaMuxer::class)
class FailingMuxerStop : ShadowMediaMuxer() {
    companion object {
        @JvmStatic
        @Implementation(methodName = "nativeStop")
        fun failStop(nativeObject: Long) {
            throw IllegalStateException("Could not write MP4 index")
        }
    }
}

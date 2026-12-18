package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.media.AnimationExportDestination
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UgoiraLongExportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "ugoira-long-export-device-test")
    private val archive = File(directory, "animation.zip")
    private val marker = "ugoira-long-export-device-test-${System.nanoTime()}"

    @After fun deleteFiles() {
        directory.deleteRecursively()
        AnimationExportDestination(context).deleteCompleted(marker)
    }

    @Test
    fun anAnimationTooLargeToHoldDecodedIsSavedWithEveryFrame_adr_0300() {
        directory.mkdirs()
        writeArchive()
        val client = PixivUgoiraClient(
            credentialsProvider = NoAccount,
            httpClient = NoNetwork,
            archiveDirectory = File(directory, "cache"),
            offlineArchiveLookup = { archive },
        )

        val uri = runBlocking { client.exportToMp4(context, "synthetic", "long", marker) }.getOrThrow()

        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(context, uri)
            fun metadata(key: Int) = retriever.extractMetadata(key)?.toInt()
            assertEquals(FRAMES, metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT))
            assertEquals(SIDE_PX, metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            assertEquals(SIDE_PX, metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
        }
    }

    private fun writeArchive() {
        val specs = List(FRAMES) { UgoiraFrameSpec("%06d.png".format(it), delayMs = 33) }
        val bitmap = Bitmap.createBitmap(SIDE_PX, SIDE_PX, Bitmap.Config.ARGB_8888)
        ZipOutputStream(archive.outputStream()).use { zip ->
            specs.forEachIndexed { index, spec ->
                bitmap.eraseColor(Color.rgb(index, 255 - index, 128))
                zip.putNextEntry(ZipEntry(spec.fileName))
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        bitmap.recycle()
        writeUgoiraFrameMetadata(archive, specs)
    }

    private object NoAccount : SourceCredentialsProvider {
        override suspend fun getPixivTokens(): PixivAuthTokens? = null
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object NoNetwork : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("The offline archive needs no request")

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("The offline archive needs no request")
    }

    private companion object {
        const val FRAMES = 200
        const val SIDE_PX = 600
    }
}

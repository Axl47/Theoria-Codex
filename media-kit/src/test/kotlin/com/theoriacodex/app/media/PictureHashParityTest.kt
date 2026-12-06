package com.theoriacodex.app.media

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import coil.Coil
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureHashParityTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val context = org.robolectric.RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Coil.setImageLoader(ImageLoader(context))
    }

    @After
    fun tearDown() {
        Coil.reset()
        Dispatchers.resetMain()
    }

    private fun picture(): File {
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        for (x in 0 until 160) for (y in 0 until 120) bitmap.setPixel(x, y, (0xFF shl 24) or ((x * 255 / 159) shl 16) or ((y * 255 / 119) shl 8) or (((x xor y) and 0x3F) * 4))
        return folder.newFile("picture.png").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test
    fun `a shared picture hashes exactly as the Library hashes the same bytes, and the Library's hash is unchanged (ADR 0111, 0246)`() = runBlocking {
        val file = picture()

        val library = pictureHashAt(context, Uri.fromFile(file).toString(), SourceKey.DANBOORU)
        val shared = localPictureHash(context, Uri.fromFile(file))

        assertEquals(LIBRARY_HASH, library)
        assertEquals(library, shared)
    }

    @Test
    fun `a grabbed page or frame hashes from its bytes exactly as the same file would (ADR 0246)`() = runBlocking {
        val file = picture()

        assertEquals(LIBRARY_HASH, localPictureHash(context, file.readBytes()))
    }

    private companion object {
        const val LIBRARY_HASH = -9054953965372005848L
    }
}

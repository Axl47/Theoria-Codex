package com.theoriacodex.app.imagelookup

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.IncomingDeliveries
import com.theoriacodex.app.IncomingDelivery
import com.theoriacodex.app.LatestDelivery
import com.theoriacodex.app.clearDeliveries
import com.theoriacodex.app.quietDeliveries
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImageLookupIntakeTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val stream = "content://com.example.chat/shared/7".toUri()

    @After
    fun tearDown() = clearDeliveries()

    private val deliveries = quietDeliveries()

    private fun Intent.routed(): Uri? {
        deliveries.receive(this)
        return offeredLink()
    }

    private fun offeredLink() = (LatestDelivery.waiting.value as? IncomingDelivery.Link)?.uri

    private fun offered() = (LatestDelivery.waiting.value as? IncomingDelivery.Picture)?.picture

    private fun offeredUri() = (offered() as? LookupPicture.Shared)?.uri

    private fun send(type: String, configure: Intent.() -> Unit) = Intent(Intent.ACTION_SEND).setType(type).apply(configure)

    @Test
    fun `a shared image goes to the image lookup, not to the link or Codex import routes (ADR 0246)`() {
        val intent = Intent(Intent.ACTION_SEND).setDataAndType("https://example.test/not-this".toUri(), "image/png")
            .putExtra(Intent.EXTRA_STREAM, stream)

        assertNull(intent.routed())
        assertEquals(stream, offeredUri())
    }

    @Test
    fun `a shared image carried only in the clip is found, and a recreated activity does not offer it again`() {
        val intent = send("image/jpeg") { clipData = ClipData.newRawUri("shared", stream) }

        assertNull(intent.routed())
        assertEquals(stream, offeredUri())
        clearDeliveries()
        val state = Bundle().also(deliveries::save)
        val redelivered = send("image/jpeg") { clipData = ClipData.newRawUri("shared", stream) }
        quietDeliveries().restore(state, redelivered)
        assertNull(LatestDelivery.waiting.value)
        assertNull(redelivered.clipData)
    }

    @Test
    fun `a shared picture, link or file counts as entering from outside as it arrives, a grabbed or picked picture does not (ADR 0332)`() {
        var entered = 0
        val activity = IncomingDeliveries(signInReturned = {}, enteredFromOutside = { entered++ }, withdrawAccepted = {})
        activity.image(LookupPicture.Grabbed(byteArrayOf(1)))
        activity.image(LookupPicture.Shared("content://media/picked/1".toUri()))
        assertEquals(0, entered)

        activity.receive(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, "content://chat/1".toUri()))
        activity.receive(Intent(Intent.ACTION_VIEW, "https://example.test/post/1".toUri()))
        activity.receive(Intent(Intent.ACTION_VIEW).setDataAndType("content://files/codex.json".toUri(), "application/json"))
        assertEquals(3, entered)
    }

    @Test
    fun `each delivery is claimed once, even when the same picture is shared again`() {
        deliveries.image(LookupPicture.Shared(stream))
        val earlier = checkNotNull(LatestDelivery.waiting.value)
        deliveries.image(LookupPicture.Shared(stream))
        val later = checkNotNull(LatestDelivery.waiting.value)

        assertFalse(LatestDelivery.take(earlier))
        assertTrue(LatestDelivery.take(later))
        assertFalse(LatestDelivery.take(later))
    }

    @Test
    fun `an image share without a picture never falls through to the link route`() {
        val intent = send("image/png") { putExtra(Intent.EXTRA_TEXT, "https://example.test/post/1") }

        assertNull(intent.routed())
        assertNull(LatestDelivery.waiting.value)
    }

    @Test
    fun `shared text and opened files keep their existing routes`() {
        val text = send("text/plain") { putExtra(Intent.EXTRA_TEXT, "look https://example.test/post/1") }
        val json = Intent(Intent.ACTION_VIEW).setDataAndType("content://files/codex.json".toUri(), "application/json")

        assertEquals("https://example.test/post/1".toUri(), text.routed())
        assertEquals("content://files/codex.json".toUri(), json.routed())
        assertNull(offeredUri())
    }

    @Test
    fun `the reader opens only content addresses, never a file path (ADR 0246)`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()

        assertTrue(isSharedContent(stream))
        assertFalse(isSharedContent(Uri.fromFile(File(context.filesDir, "picture.png"))))
        assertFalse(isSharedContent("https://example.test/picture.png".toUri()))
        assertNull(readIncomingPicture(context, LookupPicture.Shared("https://example.test/picture.png".toUri())))
    }

    @Test
    fun `a grabbed page or frame takes the image route and clears a link still waiting in the activity (ADR 0246)`() {
        val link = Intent(Intent.ACTION_VIEW, "https://example.test/post/1".toUri())
        assertEquals("https://example.test/post/1".toUri(), link.routed())
        val grabbed = LookupPicture.Grabbed(byteArrayOf(1, 2, 3))

        deliveries.image(grabbed)

        assertNull(offeredLink())
        assertSame(grabbed, offered())
    }
}

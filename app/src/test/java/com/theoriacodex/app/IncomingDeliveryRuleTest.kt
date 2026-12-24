package com.theoriacodex.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import com.theoriacodex.app.imagelookup.ImageLookupRequest
import com.theoriacodex.app.imagelookup.IncomingImages
import com.theoriacodex.app.imagelookup.LookupPicture
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class IncomingDeliveryRuleTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    @After fun tearDown() = IncomingImages.drop()

    private sealed interface Expected {
        data object Nothing : Expected
        data class Image(val picture: LookupPicture) : Expected
        data object Close : Expected
    }

    private class Activity {
        var deliveries = quietDeliveries()
        var intent: Intent? = null

        fun newIntent(next: Intent) {
            intent = next
            deliveries.receive(next)
        }

        fun recreate() {
            val state = Bundle().also(deliveries::save)
            deliveries = quietDeliveries().also { it.restore(state, intent) }
        }
    }

    @Test
    fun `the latest delivery wins across images, site links, Codex files and other links, whatever arrives in between (ADR 0246)`() {
        repeat(300) { seed ->
            IncomingImages.drop()
            val random = Random(seed)
            val activity = Activity()
            var link: Uri? = null
            var image: Expected = Expected.Nothing
            repeat(random.nextInt(1, 14)) { step ->
                val trace = "seed $seed step $step"
                when (random.nextInt(9)) {
                    0, 1 -> "content://com.example.chat/shared/$step".toUri().let { picture ->
                        activity.newIntent(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture))
                        link = null
                        image = Expected.Image(LookupPicture.Shared(picture))
                    }
                    2 -> "theoriacodex://site?base=https%3A%2F%2Fbooru$step.example".let { site ->
                        activity.newIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Add $site"))
                        link = site.toUri()
                        image = Expected.Close
                    }
                    3 -> "content://files/codex-$step.json".toUri().let { file ->
                        activity.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/json"))
                        link = file
                        image = Expected.Close
                    }
                    4 -> "https://example.test/post/$step".toUri().let { other ->
                        activity.newIntent(Intent(Intent.ACTION_VIEW, other))
                        link = other
                        image = Expected.Close
                    }
                    5 -> activity.newIntent(
                        if (random.nextBoolean()) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        else Intent(Intent.ACTION_SEND).setType("image/png"),
                    )
                    6 -> activity.recreate()
                    7 -> link?.let { handled ->
                        activity.deliveries.consumed(handled, activity.intent)
                        link = null
                    }
                    else -> IncomingImages.offered.value?.let { request ->
                        assertTrue(trace, IncomingImages.take(request))
                        image = Expected.Nothing
                    }
                }
                assertEquals(trace, link, activity.deliveries.uri)
                assertEquals(trace, image, observed())
            }
        }
    }

    @Test
    fun `handing off one link never clears a newer one that arrived meanwhile (ADR 0246)`() {
        val deliveries = quietDeliveries()
        val older = "https://example.test/post/1".toUri()
        val newer = "https://example.test/post/2".toUri()
        deliveries.receive(Intent(Intent.ACTION_VIEW, older))
        deliveries.receive(Intent(Intent.ACTION_VIEW, newer))
        deliveries.consumed(older, null)
        assertEquals(newer, deliveries.uri)
    }

    @Test
    fun `a restored activity takes its waiting link from saved state and clears what the system redelivers (ADR 0246)`() {
        val waiting = "https://example.test/post/2".toUri()
        val state = Bundle().also { quietDeliveries().apply { receive(Intent(Intent.ACTION_VIEW, waiting)) }.save(it) }
        val redelivered = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.test/post/1")
        val restored = quietDeliveries().also { it.restore(state, redelivered) }
        assertEquals(waiting, restored.uri)
        assertTrue(redelivered.extras?.isEmpty ?: true)
    }

    private fun observed(): Expected = when (val request = IncomingImages.offered.value) {
        null -> Expected.Nothing
        is ImageLookupRequest.Open -> Expected.Image(request.picture)
        is ImageLookupRequest.Close -> Expected.Close
    }
}

internal fun quietDeliveries() = IncomingDeliveries(signInReturned = {}, enteredFromOutside = {}, withdrawAccepted = {})

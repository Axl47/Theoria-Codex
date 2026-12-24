package com.theoriacodex.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import com.theoriacodex.app.imagelookup.LookupPicture
import com.theoriacodex.app.series.SeriesLink
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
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
class IncomingDeliveryRuleTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    @After fun tearDown() = clearDeliveries()

    private class Activity {
        var deliveries = quietDeliveries()
        var intent: Intent? = null

        fun newIntent(next: Intent) {
            intent = next
            deliveries.receive(next)
        }

        fun recreate(processDied: Boolean) {
            val state = Bundle().also(deliveries::save)
            if (processDied) clearDeliveries()
            deliveries = quietDeliveries().also { it.restore(state, intent) }
        }
    }

    @Test
    fun `the latest delivery wins across images, links, Codex files and notifications, whatever arrives in between (ADR 0246)`() {
        repeat(300) { seed ->
            clearDeliveries()
            val random = Random(seed)
            val activity = Activity()
            var latest: Any? = null
            repeat(random.nextInt(1, 14)) { step ->
                val trace = "seed $seed step $step"
                when (random.nextInt(10)) {
                    0, 1 -> "content://com.example.chat/shared/$step".toUri().let { picture ->
                        activity.newIntent(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture))
                        latest = LookupPicture.Shared(picture)
                    }
                    2 -> "theoriacodex://site?base=https%3A%2F%2Fbooru$step.example".let { site ->
                        activity.newIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Add $site"))
                        latest = site.toUri()
                    }
                    3 -> "content://files/codex-$step.json".toUri().let { file ->
                        activity.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/json"))
                        latest = file
                    }
                    4 -> "https://example.test/post/$step".toUri().let { other ->
                        activity.newIntent(Intent(Intent.ACTION_VIEW, other))
                        latest = other
                    }
                    5 -> IncomingDelivery.Series(SeriesLink(SeriesId(SourceKey.PIXIV, "$step"))).let { notice ->
                        LatestDelivery.offer(notice)
                        latest = notice.link
                    }
                    6 -> activity.newIntent(
                        if (random.nextBoolean()) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        else Intent(Intent.ACTION_SEND).setType("image/png"),
                    )
                    7 -> activity.recreate(processDied = false)
                    8 -> {
                        activity.recreate(processDied = true)
                        latest = latest as? Uri
                    }
                    else -> LatestDelivery.waiting.value?.let { delivery ->
                        assertTrue(trace, LatestDelivery.take(delivery))
                        latest = null
                    }
                }
                assertEquals(trace, latest, waiting())
            }
        }
    }

    @Test
    fun `a restored activity takes its waiting link from saved state and clears what the system redelivers (ADR 0246)`() {
        val link = "https://example.test/post/2".toUri()
        val state = Bundle().also { quietDeliveries().apply { receive(Intent(Intent.ACTION_VIEW, link)) }.save(it) }
        clearDeliveries()
        val redelivered = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.test/post/1")
        quietDeliveries().restore(state, redelivered)
        assertEquals(link, waiting())
        assertTrue(redelivered.extras?.isEmpty ?: true)

        val tapped = IncomingDelivery.Inbox()
        LatestDelivery.offer(tapped)
        quietDeliveries().restore(state, null)
        assertSame("A notification tapped after the process died is newer than the saved link", tapped, LatestDelivery.waiting.value)
    }

    @Test
    fun `an activity that finishes drops only what it brought, never a newer delivery (ADR 0246)`() {
        val finishing = quietDeliveries()
        finishing.receive(Intent(Intent.ACTION_VIEW, "https://example.test/post/1".toUri()))
        finishing.drop()
        assertNull(LatestDelivery.waiting.value)

        finishing.receive(Intent(Intent.ACTION_VIEW, "https://example.test/post/2".toUri()))
        val tapped = IncomingDelivery.Inbox()
        LatestDelivery.offer(tapped)
        finishing.drop()
        assertSame(tapped, LatestDelivery.waiting.value)
    }

    @Test
    fun `a fresh start drops what a removed task left waiting, never a tapped notification (ADR 0246)`() {
        quietDeliveries().receive(Intent(Intent.ACTION_VIEW, "https://example.test/post/1".toUri()))
        quietDeliveries().start(Intent(Intent.ACTION_MAIN))
        assertNull(LatestDelivery.waiting.value)

        val tapped = IncomingDelivery.Inbox()
        LatestDelivery.offer(tapped)
        quietDeliveries().start(Intent(Intent.ACTION_MAIN))
        assertSame(tapped, LatestDelivery.waiting.value)
    }

    private fun waiting(): Any? = when (val delivery = LatestDelivery.waiting.value) {
        null -> null
        is IncomingDelivery.Link -> delivery.uri
        is IncomingDelivery.Picture -> delivery.picture
        is IncomingDelivery.Series -> delivery.link
        is IncomingDelivery.Inbox -> delivery
    }
}

internal fun clearDeliveries() {
    LatestDelivery.waiting.value?.let(LatestDelivery::take)
}

internal fun quietDeliveries() = IncomingDeliveries(signInReturned = {}, enteredFromOutside = {}, withdrawAccepted = {})

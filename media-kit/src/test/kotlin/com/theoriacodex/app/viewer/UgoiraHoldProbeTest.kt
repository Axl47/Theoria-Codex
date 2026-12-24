package com.theoriacodex.app.viewer

import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.HostUnavailableException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UgoiraHoldProbeTest {
    @Test
    fun `when a hold lifts one card on screen asks first, the rest follow its answer, and all wait again if it meets a new limit (ADR 0112)`() = runTest {
        val outages = HostOutageTracker(clock = { testScheduler.currentTime })
        outages.record(FRAME_LIST, HostOutageKind.RATE_LIMITED, holdMs = HOLD)
        val asked = mutableListOf<Pair<String, Long>>()
        val probe = UgoiraHoldProbe()
        fun card(name: String, onScreen: Boolean) = probe.reloadingAfterHolds(outages, flowOf(onScreen)) {
            flow {
                emit(
                    runCatching {
                        outages.ensureNotRateLimited(FRAME_LIST)
                        val at = testScheduler.currentTime
                        asked += name to at
                        if (at == HOLD) {
                            outages.record(FRAME_LIST, HostOutageKind.RATE_LIMITED, holdMs = HOLD)
                            throw HostUnavailableException("app-api.pixiv.net", HostOutageKind.RATE_LIMITED)
                        }
                        delay(ANSWER)
                        name
                    },
                )
            }
        }

        listOf(card("first", true), card("second", true), card("preloading", false))
            .map { launch { it.first { result -> result.isSuccess } } }
            .forEach { it.join() }

        assertEquals(listOf(HOLD, 2 * HOLD, 2 * HOLD + ANSWER, 2 * HOLD + ANSWER), asked.map { it.second })
        assertTrue(asked.take(2).none { it.first == "preloading" })
        assertEquals(setOf("first", "second", "preloading"), asked.drop(1).map { it.first }.toSet())
    }

    @Test
    fun `a site that keeps refusing is asked by one card at a time, at least a minute apart or as long as it says, and holds nothing else (ADR 0112)`() = runTest {
        val outages = HostOutageTracker(clock = { testScheduler.currentTime })
        outages.record(FRAME_LIST, HostOutageKind.RATE_LIMITED, holdMs = HOLD)
        val asked = mutableListOf<Long>()
        val probe = UgoiraHoldProbe()
        val card = probe.reloadingAfterHolds(outages, flowOf(true)) {
            flow {
                emit(
                    runCatching {
                        outages.ensureNotRateLimited(FRAME_LIST)
                        asked += testScheduler.currentTime
                        val named = NAMED_WAIT.takeIf { asked.size == 2 }
                        if (asked.size <= 3) throw HostUnavailableException("app-api.pixiv.net", HostOutageKind.RATE_LIMITED, named)
                    },
                )
            }
        }

        List(3) { launch { card.first { it.isSuccess } } }.forEach { it.join() }

        assertEquals(listOf(0L, MINUTE, MINUTE + NAMED_WAIT, 2 * MINUTE + NAMED_WAIT).map { HOLD + it }, asked.take(4))
        assertEquals(2, asked.drop(4).size)
    }

    @Test
    fun `a card on screen asks next when the card asking first leaves before its answer (ADR 0112)`() = runTest {
        val outages = HostOutageTracker(clock = { testScheduler.currentTime })
        outages.record(FRAME_LIST, HostOutageKind.RATE_LIMITED, holdMs = HOLD)
        val asked = mutableListOf<Pair<String, Long>>()
        val probe = UgoiraHoldProbe()
        fun card(name: String) = probe.reloadingAfterHolds(outages, flowOf(true)) {
            flow {
                emit(
                    runCatching {
                        outages.ensureNotRateLimited(FRAME_LIST)
                        asked += name to testScheduler.currentTime
                        if (asked.size == 1) awaitCancellation()
                        name
                    },
                )
            }
        }
        val cards = listOf("first", "second").associateWith { name -> launch { card(name).first { it.isSuccess } } }
        launch {
            delay(HOLD + ANSWER)
            cards.getValue(asked.first().first).cancel()
        }

        cards.values.forEach { it.join() }

        assertEquals(listOf(HOLD, HOLD + ANSWER), asked.map { it.second })
        assertEquals(setOf("first", "second"), asked.map { it.first }.toSet())
    }

    private companion object {
        const val FRAME_LIST = "https://app-api.pixiv.net/v1/ugoira/metadata"
        const val HOLD = 600_000L
        const val ANSWER = 100L
        const val MINUTE = 60_000L
        const val NAMED_WAIT = 300_000L
    }
}

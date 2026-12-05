package com.theoriacodex.app.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.theoriacodex.app.ui.navigation.TrailFork
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Stable
internal class ViewerTrailForks(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    var busy by mutableStateOf<TrailFork?>(null)
        private set

    var failed by mutableStateOf<TrailFork?>(null)
        private set

    var failedEmpty by mutableStateOf(false)
        private set

    var chromeHolds by mutableIntStateOf(0)
        private set

    private var from: PostId? = null
    private val job = SoleJob(scope)

    fun open(chip: TrailFork, post: PostId, start: suspend () -> TrailOutcome): Boolean {
        if (busy != null) return false
        from = post
        busy = chip
        failed = null
        job.launchReplacing {
            val outcome = try {
                start()
            } finally {
                if (isActive) busy = null
            }
            if (outcome == TrailOutcome.Opened || !isActive) return@launchReplacing
            failedEmpty = outcome == TrailOutcome.Empty
            failed = chip
            delay(FAILED_FORK_MS)
            failed = null
        }
        return true
    }

    fun holdChrome(): () -> Unit {
        chromeHolds++
        return { chromeHolds-- }
    }

    fun follow(post: PostId) {
        if (post == from) return
        from = post
        leave()
    }

    fun leave() {
        job.cancel()
        busy = null
        failed = null
    }

    fun close() = scope.cancel()
}

private const val FAILED_FORK_MS = 2_500L

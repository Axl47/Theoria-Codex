package com.theoriacodex.app.media.spool

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

internal suspend fun failWhenIdle(
    views: Flow<SpoolView>,
    idleTimeoutMs: Long,
    failure: () -> IOException,
    skip: () -> Boolean = { false },
) {
    views.collectLatest { view ->
        if (view.outcome != null) return@collectLatest
        while (true) {
            delay(idleTimeoutMs)
            if (!skip()) throw failure()
        }
    }
}

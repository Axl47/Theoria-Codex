package com.theoriacodex.app.vision

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

@OptIn(FlowPreview::class)
fun signatureRevision(changes: Flow<Unit>, scope: CoroutineScope, settleMs: Long = LIBRARY_SETTLE_MS): StateFlow<Long> =
    changes.drop(1).debounce(settleMs).runningFold(0L) { revision, _ -> revision + 1 }.stateIn(scope, SharingStarted.Eagerly, 0L)

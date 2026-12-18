package com.theoriacodex.sources.testing

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason

internal suspend fun sourceFailureReason(call: suspend () -> Unit): SourceFailureReason? = try {
    call()
    null
} catch (failure: SourceAdapterException) {
    failure.reason
}

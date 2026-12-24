package com.theoriacodex.app

import android.net.Uri
import com.theoriacodex.app.imagelookup.LookupPicture
import com.theoriacodex.app.series.SeriesLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface IncomingDelivery {
    class Link(val uri: Uri) : IncomingDelivery

    class Picture(val picture: LookupPicture) : IncomingDelivery

    sealed interface Notice : IncomingDelivery

    class Series(val link: SeriesLink) : Notice

    class Inbox : Notice
}

internal object LatestDelivery {
    private val latest = MutableStateFlow<IncomingDelivery?>(null)
    val waiting: StateFlow<IncomingDelivery?> = latest.asStateFlow()

    fun offer(delivery: IncomingDelivery) {
        latest.value = delivery
    }

    fun take(delivery: IncomingDelivery): Boolean = latest.compareAndSet(delivery, null)
}

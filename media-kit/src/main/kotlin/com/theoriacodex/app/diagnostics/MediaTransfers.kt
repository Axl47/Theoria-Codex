@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.os.Handler
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter

interface MediaTransport {
    val mediaProtocol: MediaProtocol?
    val openedConnection: Boolean
}

class MediaTransferMeter(private val delegate: BandwidthMeter) : BandwidthMeter, TransferListener {
    private val delegateTransfers = delegate.transferListener
    @Volatile private var observer: MediaStartListener? = null

    fun observeWith(listener: MediaStartListener) {
        observer = listener
    }

    override fun getBitrateEstimate(): Long = delegate.bitrateEstimate

    override fun getTimeToFirstByteEstimateUs(): Long = delegate.timeToFirstByteEstimateUs

    override fun getTransferListener(): TransferListener = this

    override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) =
        delegate.addEventListener(eventHandler, eventListener)

    override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = delegate.removeEventListener(eventListener)

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        delegateTransfers?.onTransferInitializing(source, dataSpec, isNetwork)
    }

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        delegateTransfers?.onTransferStart(source, dataSpec, isNetwork)
        observer?.transferStarted(source, dataSpec, isNetwork)
    }

    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        delegateTransfers?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        delegateTransfers?.onTransferEnd(source, dataSpec, isNetwork)
    }
}

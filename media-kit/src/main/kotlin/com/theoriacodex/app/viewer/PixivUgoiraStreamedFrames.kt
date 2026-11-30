package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolRestartedException
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

internal interface GrowingUgoiraArchive {
    val views: Flow<SpoolView>

    fun read(view: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    suspend fun complete(): File
}

internal fun SpoolLease.asUgoiraArchive(): GrowingUgoiraArchive = object : GrowingUgoiraArchive {
    override val views: Flow<SpoolView> get() = this@asUgoiraArchive.views

    override fun read(view: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
        this@asUgoiraArchive.read(view, position, buffer, offset, length)

    override suspend fun complete(): File = awaitComplete()
}

internal class StreamedUgoiraFrames(
    private val archive: GrowingUgoiraArchive,
    specs: List<UgoiraFrameSpec>,
    private val openComplete: suspend (File) -> UgoiraFrameSource,
) : UgoiraFrameSource {
    private val index = UgoiraZipIndex(specs)
    private var transferId: Long? = null
    private var complete: UgoiraFrameSource? = null

    override var streamed = false
        private set

    var readsComplete = false
        private set

    override suspend fun frame(spec: UgoiraFrameSpec): ByteArray {
        complete?.let { return it.frame(spec) }
        val view = archive.views.first { view -> settled(view, spec) }
        val entry = index.entry(spec.fileName)?.takeIf { it.dataEnd <= view.contiguousPrefix }
        if (entry == null || !fromPrefix(view)) return openCompleteArchive().frame(spec)
        if (view.outcome == null) streamed = true
        val context = currentCoroutineContext()
        return entry.readFrame({ position, buffer, offset, length -> archive.read(view, position, buffer, offset, length) }) {
            context.ensureActive()
        }
    }

    suspend fun finish() {
        if (complete == null) openCompleteArchive()
    }

    private suspend fun openCompleteArchive(): UgoiraFrameSource {
        readsComplete = true
        val file = archive.complete()
        val finished = archive.views.first().transferId
        if (finished != (transferId ?: finished)) throw SpoolRestartedException()
        return openComplete(file).also { complete = it }
    }

    private fun settled(view: SpoolView, spec: UgoiraFrameSpec): Boolean {
        if (view.transferId != (transferId ?: view.transferId.also { transferId = it })) throw SpoolRestartedException()
        if (fromPrefix(view)) {
            index.advance(view.contiguousPrefix) { position, buffer, offset, length -> archive.read(view, position, buffer, offset, length) }
        }
        val ready = index.entry(spec.fileName)?.let { it.dataEnd <= view.contiguousPrefix } == true
        return view.outcome != null || !index.sequential || ready
    }

    private fun fromPrefix(view: SpoolView): Boolean = view.outcome == null || view.outcome == SpoolOutcome.Complete && streamed

    override fun close() {
        complete?.close()
    }
}

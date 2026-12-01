package com.theoriacodex.app.viewer

import java.io.OutputStream

private const val HELD_BYTE_GAP_MS = 100L
private const val SCREEN_DESCRIPTOR_END = 13
private const val PACKED_FIELD = 10

internal fun OutputStream.holdUntil(filler: ByteArray = byteArrayOf(0), released: () -> Boolean): Long {
    var sent = 0L
    flush()
    while (!released()) {
        Thread.sleep(HELD_BYTE_GAP_MS)
        write(filler)
        flush()
        sent += filler.size
    }
    return sent
}

internal fun OutputStream.holdBeforeFirstFrame(gif: ByteArray, released: () -> Boolean) {
    val packed = gif[PACKED_FIELD].toInt() and 0xFF
    val firstBlock = SCREEN_DESCRIPTOR_END + if (packed and 0x80 != 0) 3 shl ((packed and 7) + 1) else 0
    write(gif, 0, firstBlock)
    write(byteArrayOf(0x21, 0xFE.toByte()))
    holdUntil(filler = byteArrayOf(1, 0), released = released)
    write(0)
    write(gif, firstBlock, gif.size - firstBlock)
}

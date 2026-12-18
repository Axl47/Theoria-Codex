package com.theoriacodex.app.viewer

import java.io.IOException

enum class UgoiraSizeBucket(
    val maxDimension: Int,
) {
    CARD(720),
    VIEWER(2_048),
}

fun ugoiraPlaybackBudget(bucket: UgoiraSizeBucket): Long = when (bucket) {
    UgoiraSizeBucket.CARD -> 16L * 1024L * 1024L
    UgoiraSizeBucket.VIEWER -> 64L * 1024L * 1024L
}

fun checkUgoiraFrameDimensions(width: Int, height: Int) {
    if (width <= 0 || height <= 0 || width > UGOIRA_MAX_FRAME_DIMENSION || height > UGOIRA_MAX_FRAME_DIMENSION ||
        width.toLong() * height > UGOIRA_MAX_FRAME_PIXELS
    ) throw IOException("Pixiv ugoira frame dimensions exceed supported limits")
}

fun ugoiraFrameSampleSize(width: Int, height: Int, frameCount: Int, bucket: UgoiraSizeBucket): Int {
    checkUgoiraFrameDimensions(width, height)
    if (frameCount !in 1..UGOIRA_MAX_FRAME_COUNT) throw IOException("Pixiv ugoira frame count is outside the supported range")
    val frameBudget = ugoiraPlaybackBudget(bucket) / frameCount
    var sample = 1
    while (true) {
        val sampledWidth = (width + sample - 1) / sample
        val sampledHeight = (height + sample - 1) / sample
        if (maxOf(sampledWidth, sampledHeight) <= bucket.maxDimension &&
            sampledWidth.toLong() * sampledHeight * 4L <= frameBudget
        ) return sample
        sample *= 2
    }
}

const val UGOIRA_MAX_FRAME_COUNT = 400
private const val UGOIRA_MAX_FRAME_DIMENSION = 8_192
private const val UGOIRA_MAX_FRAME_PIXELS = 40_000_000L

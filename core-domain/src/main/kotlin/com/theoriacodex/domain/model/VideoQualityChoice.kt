package com.theoriacodex.domain.model

private const val DATA_SAVER_HEIGHT = 480
private const val METERED_HEIGHT = 720

fun <T> chooseVideoQuality(options: List<T>, quality: VideoQuality, metered: Boolean, height: (T) -> Int?, best: Comparator<T>): T? {
    if (quality == VideoQuality.BEST || quality == VideoQuality.AUTO && !metered) return options.maxWithOrNull(best)
    val cap = if (quality == VideoQuality.DATA_SAVER) DATA_SAVER_HEIGHT else METERED_HEIGHT
    val sized = options.mapNotNull { option -> height(option)?.let { option to it } }
    return (sized.filter { it.second <= cap }.maxByOrNull { it.second } ?: sized.minByOrNull { it.second })?.first ?: options.firstOrNull()
}

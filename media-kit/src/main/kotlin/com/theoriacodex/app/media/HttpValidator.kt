package com.theoriacodex.app.media

import okhttp3.Headers

private const val STRONG_DATE_MS = 60_000L
private val strongTag = Regex(""""[!#-~\u0080-\u00ff]*"""")

internal fun Headers.strongETag(): String? = values("ETag").singleOrNull()?.takeIf(strongTag::matches)

internal fun Headers.strongValidator(): String? {
    strongETag()?.let { return it }
    val modified = getDate("Last-Modified") ?: return null
    val sent = getDate("Date") ?: return null
    return values("Last-Modified").singleOrNull()?.takeIf { sent.time - modified.time >= STRONG_DATE_MS }
}

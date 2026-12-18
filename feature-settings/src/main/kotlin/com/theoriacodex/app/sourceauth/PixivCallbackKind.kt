package com.theoriacodex.app.sourceauth

import android.net.Uri

fun isPixivAuthorizationCallback(uri: Uri): Boolean = pixivCallbackKind(uri.scheme, uri.host, uri.path) != null

internal enum class PixivCallbackKind { APP, PROVIDER_NATIVE }

internal fun pixivCallbackKind(scheme: String?, host: String?, path: String?): PixivCallbackKind? = when {
    scheme.equals("pixiv", true) && host.equals("account", true) && path == "/login" -> PixivCallbackKind.PROVIDER_NATIVE
    scheme.equals("theoriacodex", true) && host.equals("pixiv-auth", true) && path == "/callback" -> PixivCallbackKind.APP
    else -> null
}

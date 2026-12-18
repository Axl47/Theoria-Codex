package com.theoriacodex.app.sourceauth

import android.net.Uri

fun isPixivAuthorizationCallback(uri: Uri): Boolean = uri.callbackKind() != null

internal fun Uri.callbackKind(): PixivCallbackKind? = pixivCallbackKind(scheme, host, path)

internal enum class PixivCallbackKind { APP, PROVIDER_NATIVE }

internal fun pixivCallbackKind(scheme: String?, host: String?, path: String?): PixivCallbackKind? = when {
    scheme.equals("pixiv", true) && host.equals("account", true) && path == "/login" -> PixivCallbackKind.PROVIDER_NATIVE
    scheme.equals("theoriacodex", true) && host.equals("pixiv-auth", true) && path == "/callback" -> PixivCallbackKind.APP
    else -> null
}

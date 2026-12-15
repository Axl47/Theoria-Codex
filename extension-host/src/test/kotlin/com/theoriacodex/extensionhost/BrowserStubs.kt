package com.theoriacodex.extensionhost

import com.theoriacodex.sources.http.BrowserCookieStore
import com.theoriacodex.sources.http.ChallengeBrowser
import okhttp3.Request

internal object NoCookies : BrowserCookieStore {
    override fun cookieHeader(url: String): String? = null

    override fun setCookie(url: String, setCookie: String) = Unit

    override fun flush() = Unit

    override fun expire(url: String, name: String?) = Unit
}

internal object NoBrowser : ChallengeBrowser {
    override fun mayWait() = false

    override fun pass(request: Request, passed: () -> Boolean, cancelled: () -> Boolean) = false
}

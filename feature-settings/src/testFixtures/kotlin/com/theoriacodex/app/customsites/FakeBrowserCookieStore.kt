package com.theoriacodex.app.customsites

import com.theoriacodex.sources.http.BrowserCookieStore
import okhttp3.HttpUrl.Companion.toHttpUrl

class FakeBrowserCookieStore : BrowserCookieStore {
    val cookies = mutableMapOf<String, String>()
    val written = mutableListOf<Pair<String, String>>()
    val expired = mutableListOf<String>()
    var flushes = 0
    var throwing = false

    override fun cookieHeader(url: String): String? {
        check(!throwing) { "WebView unavailable" }
        return cookies[url.toHttpUrl().host]
    }

    override fun setCookie(url: String, setCookie: String) {
        check(!throwing) { "WebView unavailable" }
        written += url to setCookie
    }

    override fun flush() {
        check(!throwing) { "WebView unavailable" }
        flushes++
    }

    override fun expire(url: String, name: String?) {
        check(!throwing) { "WebView unavailable" }
        expired += url
    }
}

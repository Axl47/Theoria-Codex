package com.theoriacodex.domain.links

import com.theoriacodex.domain.encoding.decodePercentEncodedUtf8Strict
import java.net.URI

data class WebAddress(
    val scheme: String,
    val host: String,
    val path: String,
    val query: Map<String, String>,
    val fragment: String?,
) {
    val site: String get() = host.removePrefix("www.")

    fun pathUnder(baseUrl: String): String? {
        val base = parse(baseUrl)?.takeIf { it.site == site } ?: return null
        val installPath = base.path.trimEnd('/')
        return path.takeIf { it == installPath || it.startsWith("$installPath/") }?.removePrefix(installPath)
    }

    fun idUnder(baseUrl: String, page: Regex): String? = pathUnder(baseUrl)?.let(page::matchEntire)?.groupValues?.get(1)

    companion object {
        fun parse(rawUrl: String): WebAddress? {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "https" || it == "http" } ?: return null
            return WebAddress(
                scheme = scheme,
                host = uri.host?.lowercase() ?: return null,
                path = uri.rawPath.orEmpty(),
                query = parseQuery(uri.rawQuery.orEmpty()) ?: return null,
                fragment = uri.fragment,
            )
        }

        private fun parseQuery(rawQuery: String): Map<String, String>? {
            val parameters = linkedMapOf<String, String>()
            for (entry in rawQuery.split('&')) {
                val rawKey = entry.substringBefore('=').ifBlank { continue }
                val key = decodeQueryComponent(rawKey) ?: return null
                parameters[key] = decodeQueryComponent(entry.substringAfter('=', "")) ?: return null
            }
            return parameters
        }

        private fun decodeQueryComponent(value: String): String? = decodePercentEncodedUtf8Strict(value.replace('+', ' '))
    }
}

package com.theoriacodex.sources.custom

import com.theoriacodex.sources.http.HttpRequestSpec
import com.theoriacodex.sources.http.SourceByteResponse
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class FixtureSiteTransport(vararg sites: String) {
    private val routes: Map<String, List<Route>> = sites.associate(::loadSite).let { loaded ->
        loaded.values.groupBy({ it.first }, { it.second }).mapValues { (_, lists) -> lists.flatten() }
    }

    val requested = mutableListOf<String>()

    suspend fun execute(spec: HttpRequestSpec): SourceByteResponse {
        requested += spec.url
        val uri = URI(spec.url)
        val query = uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).associate { pair ->
            pair.substringBefore('=').decode() to pair.substringAfter('=', "").decode()
        }
        val candidates = routes[uri.host].orEmpty().filter { it.path == uri.path }
        val route = candidates.firstOrNull { it.query == query }
            ?: candidates.firstOrNull { it.query == query - CREDENTIAL_PARAMETERS }
            ?: error("No fixture for ${spec.url}")
        return SourceByteResponse(route.status, route.body, route.headers)
    }

    private fun loadSite(site: String): Pair<String, Pair<String, List<Route>>> {
        val manifest = Json.parseToJsonElement(resource("$site/routes.json").decodeToString()).jsonObject
        val host = URI(manifest.text("baseUrl")).host
        val routes = manifest.getValue("routes").jsonArray.map { element ->
            val route = element.jsonObject
            Route(
                path = route.text("path"),
                query = route.getValue("query").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content },
                status = route.getValue("status").jsonPrimitive.int,
                body = resource("$site/${route.text("body")}"),
                headers = route.headersOf("contentType" to "Content-Type", "location" to "Location", "www-authenticate" to "WWW-Authenticate"),
            )
        }
        return site to (host to routes)
    }

    private fun JsonObject.headersOf(vararg names: Pair<String, String>): Map<String, List<String>> =
        names.mapNotNull { (field, header) -> get(field)?.jsonPrimitive?.content?.let { header to listOf(it) } }.toMap()

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private data class Route(
        val path: String,
        val query: Map<String, String>,
        val status: Int,
        val body: ByteArray,
        val headers: Map<String, List<String>>,
    )

    companion object {
        private val CREDENTIAL_PARAMETERS = setOf("user_id", "api_key", "login")

        fun resource(path: String): ByteArray =
            checkNotNull(FixtureSiteTransport::class.java.getResourceAsStream("/custom-sites/$path")) { "Missing fixture $path" }
                .use { it.readBytes() }

        private fun String.decode(): String = URLDecoder.decode(this, Charsets.UTF_8)
    }
}

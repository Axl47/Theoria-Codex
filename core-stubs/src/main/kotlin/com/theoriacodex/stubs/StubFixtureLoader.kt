package com.theoriacodex.stubs

import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class StubFixtureLoader(
    private val rootPath: String = "stubs",
    private val classLoader: ClassLoader = StubFixtureLoader::class.java.classLoader,
) {
    fun loadSearchPage(sourceKey: SourceKey, pageToken: String?): SearchPageFixture {
        val pageIndex = when (pageToken) {
            null -> 1
            "page_2" -> 2
            else -> return SearchPageFixture(nextPageToken = null, items = emptyList())
        }
        val path = "$rootPath/${sourceFolder(sourceKey)}/search_page_${pageIndex}.json"
        return readJson(path)
    }

    fun loadTrending(sourceKey: SourceKey): TrendingTagsFixture {
        val path = "$rootPath/${sourceFolder(sourceKey)}/trending_tags.json"
        return readJson(path)
    }

    fun loadFailureScenario(): FailureScenarioFixture {
        return readJson("$rootPath/scenarios/failures.json")
    }

    private inline fun <reified T> readJson(path: String): T {
        val stream = classLoader.getResourceAsStream(path)
            ?: error("Missing stub fixture: $path")
        return FIXTURE_JSON.decodeFromString<T>(stream.use { it.reader().readText() })
    }

    private fun sourceFolder(sourceKey: SourceKey): String = sourceKey.id.lowercase()
}

@Serializable
data class SearchPageFixture(
    val nextPageToken: String?,
    val items: List<SearchPostFixture>,
)

@Serializable
data class SearchPostFixture(
    val sourcePostId: String,
    val title: String? = null,
    val previewUrl: String?,
    val fullUrl: String?,
    val pageUrl: String?,
    val width: Int?,
    val height: Int?,
    val canonicalTags: List<String>,
    val rawTags: List<String>,
    val authorName: String?,
    val createdAtEpochMs: Long?,
    val durationMs: Long? = null,
) {
    fun toDomain(sourceKey: SourceKey): Post {
        return Post(
            id = PostId(source = sourceKey, sourcePostId = sourcePostId),
            preview = ImageRef(url = previewUrl, localPath = null, mime = null),
            full = fullUrl?.let { ImageRef(url = it, localPath = null, mime = null) },
            pageUrl = pageUrl,
            width = width,
            height = height,
            canonicalTags = canonicalTags,
            rawTags = rawTags,
            authorName = authorName,
            createdAtEpochMs = createdAtEpochMs,
            title = title,
            durationMs = durationMs,
        )
    }
}

@Serializable
data class TrendingTagsFixture(
    val items: List<TrendingTagFixture>,
)

@Serializable
data class TrendingTagFixture(
    val text: String,
    val type: String?,
    val count: Int?,
) {
    fun toDomain(): TagSuggestion {
        return TagSuggestion(text = text, type = type, count = count)
    }
}

@Serializable
data class FailureScenarioFixture(
    val sources: Map<String, SourceFailureConfig>,
)

@Serializable
data class SourceFailureConfig(
    val failSearch: Boolean,
    val failTrending: Boolean,
    val delayMs: Long,
)

@OptIn(ExperimentalSerializationApi::class)
private val FIXTURE_JSON = Json { explicitNulls = false }

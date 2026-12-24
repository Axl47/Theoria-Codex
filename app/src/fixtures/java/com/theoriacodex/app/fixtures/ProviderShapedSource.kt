package com.theoriacodex.app.fixtures

import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.danbooru.DanbooruSite
import com.theoriacodex.sources.danbooru.DanbooruSourceAdapter
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ProviderShapedSource(posts: List<Post>, private val fallback: SourceHttpClient) : SourceHttpClient {
    private val newestFirst = posts.sortedByDescending { it.id.sourcePostId.toLong() }

    val pageRequests = CopyOnWriteArrayList<String>()

    val postRequests = CopyOnWriteArrayList<String>()

    val tagSearches = CopyOnWriteArrayList<List<String>>()

    fun adapter(source: SourceKey): SourceAdapter =
        DanbooruSourceAdapter(DanbooruSite(source = source, label = "Journey ${source.id}", baseUrl = BASE_URL), this)

    override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
        if (url == "$BASE_URL/tags.json") query["search[name_normalize]"]?.let { return SourceHttpResponse(200, tagCounts(it.split(',')).toString()) }
        if (url != "$BASE_URL/posts.json") {
            val postId = SINGLE_POST.matchEntire(url)?.groupValues?.get(1) ?: return fallback.get(url, query, headers)
            postRequests += postId
            val post = newestFirst.firstOrNull { it.id.sourcePostId == postId } ?: return SourceHttpResponse(404, "{}")
            return SourceHttpResponse(200, post.toDanbooruJson().toString())
        }
        val page = query["page"] ?: "1"
        pageRequests += page
        val limit = query["limit"]?.toInt() ?: DEFAULT_LIMIT
        val tags = query["tags"].orEmpty().split(' ').filter { it.isNotBlank() && ':' !in it }
        tagSearches += tags
        val matching = newestFirst.filter { it.canonicalTags.containsAll(tags) }
        val selected = if (page.startsWith("b")) {
            val beforeId = page.drop(1).toLong()
            matching.filter { it.id.sourcePostId.toLong() < beforeId }.take(limit)
        } else {
            matching.drop((page.toInt() - 1) * limit).take(limit)
        }
        return SourceHttpResponse(200, JsonArray(selected.map { it.toDanbooruJson() }).toString())
    }

    private fun tagCounts(names: List<String>) = JsonArray(
        names.map { name ->
            buildJsonObject {
                put("name", name)
                put("post_count", newestFirst.count { name in it.canonicalTags })
                put("category", if (name == FIXTURE_META_TAG) DANBOORU_META_CATEGORY else 0)
            }
        },
    )

    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>) =
        fallback.postForm(url, form, headers)

    private companion object {
        const val BASE_URL = "https://provider.journey.invalid"
        const val DEFAULT_LIMIT = 20
        const val DANBOORU_META_CATEGORY = 5
        val SINGLE_POST = Regex(Regex.escape(BASE_URL) + """/posts/(\d+)\.json""")
    }
}

const val FIXTURE_META_TAG = "journey_scan"

fun providerShapedPosts(source: SourceKey, count: Int, media: ImageRef): List<Post> = (count downTo 1).map { id ->
    Post(
        id = PostId(source, id.toString()), preview = media, full = media, pageUrl = null,
        width = 320, height = 320, canonicalTags = listOf("landscape", "journey_post_$id"),
        rawTags = emptyList(), authorName = "journey artist", createdAtEpochMs = 1_000L + id,
        creatorProfile = CreatorProfile(source, "journey artist", "journey_artist", uploadsQuery = "journey_artist"),
    )
}

private fun Post.toDanbooruJson() = buildJsonObject {
    val location = (full ?: preview).let { it.localPath ?: it.url }
    put("id", id.sourcePostId.toLong())
    put("file_url", location)
    put("preview_file_url", preview.localPath ?: preview.url)
    put("file_ext", location?.substringAfterLast('.'))
    put("image_width", width)
    put("image_height", height)
    put("tag_string", canonicalTags.joinToString(" "))
    put("tag_string_artist", creatorProfile?.profileId)
    put("created_at", createdAtEpochMs?.let { Instant.ofEpochMilli(it).toString() })
    put("source", originUrl)
}

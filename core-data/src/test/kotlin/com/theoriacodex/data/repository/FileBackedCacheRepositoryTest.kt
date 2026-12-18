package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

internal class FileBackedCacheRepositoryTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `named covers replace previous post bytes and publish pointer-only replacements`() = runTest {
        val dir = tempDir("named-cover-")
        val repository = FileBackedCacheRepository(dir)
        val original = dir.resolve("original.jpg").apply { writeText("old-image") }
        repository.cacheNamedThumbnail("system:followed", samplePost("old", original.absolutePath))
        val firstRevision = repository.observeNamedThumbnailRevisions().first()
        val newer = samplePost("new", null)
        repository.cacheNamedThumbnail("system:followed", newer)
        val files = dir.resolve("cache/thumbnails").listFiles().orEmpty()
        assertEquals(listOf("system:followed_PIXIV.url"), files.map(File::getName))
        assertEquals(newer.preview.url, files.single().readText())
        val snapshot = repository.observeSnapshot().first()
        val secondRevision = repository.observeNamedThumbnailRevisions().first()
        repository.cacheNamedThumbnail("system:followed", newer.copy(preview = newer.preview.copy(url = "https://example.com/latest.jpg")))
        assertEquals(snapshot, repository.observeSnapshot().first())
        assertEquals(firstRevision + 1, secondRevision)
        assertEquals(secondRevision + 1, repository.observeNamedThumbnailRevisions().first())
        repository.clearThumbnailCache()
        assertEquals(secondRevision + 2, repository.observeNamedThumbnailRevisions().first())
    }

    @Test
    fun `cache repository writes entries and survives restart`() = runTest {
        val dir = tempDir("cache-store-")
        val sourceFile = File(dir, "source-thumb.jpg")
        sourceFile.writeText("image-bytes")

        val first = FileBackedCacheRepository(dir)
        first.cacheThumbnail(samplePost("1", sourceFile.absolutePath))

        val snapshot = FileBackedCacheRepository(dir).observeSnapshot().first()

        assertEquals(1, snapshot.thumbnailCount)
        assertEquals(0, snapshot.fullImageCount)
        assertEquals(sourceFile.length(), snapshot.thumbnailBytes)
        assertEquals(0L, snapshot.fullImageBytes)
    }

    @Test
    fun `a thumbnail pointer records the still the app names for the post (ADR 0105)`() = runTest {
        val dir = tempDir("cache-still-")
        val repository = FileBackedCacheRepository(dir, stillOf = { post -> post.preview.copy(url = "https://example.com/still.webp") })

        repository.cacheThumbnail(samplePost("1", null))

        assertEquals("https://example.com/still.webp", dir.resolve("cache/thumbnails/$PIXIV_1.url").readText())
    }

    @Test
    fun `legacy URL pointers never count as cached images or bytes`() = runTest {
        val dir = tempDir("cache-pointers-")
        val repository = FileBackedCacheRepository(dir)
        val remote = samplePost("remote", null)
        repository.cacheThumbnail(remote)
        repository.cacheFull(remote)
        val snapshot = repository.observeSnapshot().first()
        assertEquals(CacheSnapshot(0, 0, 0L, 0L), snapshot)
    }

    @Test
    fun `empty cached bytes are replaced by the refreshed remote pointer`() = runTest {
        val dir = tempDir("cache-thumbnail-refresh-")
        val sourceFile = File(dir, "stale-thumb.jpg").apply { writeText("stale-image") }
        val repository = FileBackedCacheRepository(dir)
        val stalePost = samplePost("1", sourceFile.absolutePath)
        repository.cacheThumbnail(stalePost)
        dir.resolve("cache/thumbnails/$PIXIV_1.jpg").writeBytes(byteArrayOf())

        repository.cacheThumbnail(
            stalePost.copy(
                preview = stalePost.preview.copy(
                    url = "https://example.com/refreshed-thumb.webp",
                    localPath = null,
                    mime = "image/webp",
                ),
            ),
        )

        val entries = dir.resolve("cache/thumbnails").listFiles().orEmpty()
        assertEquals(listOf("$PIXIV_1.url"), entries.map(File::getName))
        assertEquals("https://example.com/refreshed-thumb.webp", entries.single().readText())
    }

    @Test
    fun `sparse saves preserve downloaded thumbnail and full bytes until usable replacements arrive`() = runTest {
        val dir = tempDir("cache-sparse-save-")
        val original = dir.resolve("original.jpg").apply { writeText("downloaded-image") }
        val empty = dir.resolve("empty.jpg").apply { writeBytes(byteArrayOf()) }
        val repository = FileBackedCacheRepository(dir)
        val rich = samplePost("1", original.absolutePath).let { post ->
            post.copy(full = requireNotNull(post.full).copy(localPath = original.absolutePath))
        }
        repository.cacheThumbnail(rich)
        repository.cacheFull(rich)
        original.delete()

        for (localPath in listOf(null, original.absolutePath, empty.absolutePath)) {
            val sparse = rich.copy(
                preview = rich.preview.copy(localPath = localPath, url = "https://example.com/new.webp"),
                full = requireNotNull(rich.full).copy(localPath = localPath, url = "https://example.com/new-full.webp"),
            )
            repository.cacheThumbnail(sparse)
            repository.cacheFull(sparse)
            for (cache in listOf("thumbnails", "full")) {
                val files = dir.resolve("cache/$cache").listFiles().orEmpty()
                assertEquals(listOf("$PIXIV_1.jpg"), files.map(File::getName))
                assertEquals("downloaded-image", files.single().readText())
            }
        }

        val replacement = dir.resolve("replacement.webp").apply { writeText("new-image") }
        repository.cacheThumbnail(rich.copy(preview = rich.preview.copy(localPath = replacement.absolutePath)))
        val thumbnail = dir.resolve("cache/thumbnails").listFiles().orEmpty().single()
        assertEquals("$PIXIV_1.webp", thumbnail.name)
        assertEquals("new-image", thumbnail.readText())
        repository.cacheThumbnail(rich.copy(preview = rich.preview.copy(localPath = thumbnail.absolutePath)))
        assertEquals("new-image", thumbnail.readText())
    }

    @Test
    fun `posts whose source and post ids once joined into one file name keep separate thumbnails (ADR 0243)`() = runTest {
        val dir = tempDir("cache-collision-")
        val repository = FileBackedCacheRepository(dir)
        val posts = listOf("custom_a" to "b_1", "custom_a_b" to "1").map { (source, id) ->
            samplePost(id, null, SourceKey.parseOrThrow(source)).let { post ->
                post.copy(preview = post.preview.copy(url = "https://example.test/$source/$id.jpg"))
            }
        }
        posts.forEach { repository.cacheThumbnail(it) }

        val pointers = posts.map { dir.resolve("cache/thumbnails/${postCacheKey(it.id)}.url").readText() }
        assertEquals(posts.map { it.preview.url }, pointers)
    }

    private companion object {
        val PIXIV_1 = postCacheKey(PostId(SourceKey.PIXIV, "1"))
    }
}

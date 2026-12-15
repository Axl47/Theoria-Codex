package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.FileBackedCacheRepository
import com.theoriacodex.data.repository.postCacheKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodexCoverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `cover candidates include page one fallback and later posts in display order`() {
        val newest = post(
            source = SourceKey.PIXIV,
            id = "newest",
            previewUrl = "https://example.test/broken-preview.jpg",
            media = listOf(
                image("https://example.test/page-1.jpg"),
                image("https://example.test/page-2.jpg"),
            ),
        )
        val older = post(
            source = SourceKey.GELBOORU,
            id = "older",
            previewUrl = "https://example.test/older-preview.jpg",
        )

        val urls = resolveCodexCoverCandidates(tempFolder.root, listOf(newest, older))
            .filterIsInstance<CodexCoverCandidate.RemoteImage>()
            .map(CodexCoverCandidate.RemoteImage::url)

        assertEquals("https://example.test/broken-preview.jpg", urls.first())
        assertTrue(urls.indexOf("https://example.test/page-1.jpg") in 1 until urls.lastIndex)
        assertTrue("https://example.test/page-2.jpg" !in urls)
        assertEquals("https://example.test/older-preview.jpg", urls.last())
    }

    @Test
    fun `downloaded thumbnail precedes remote candidates`() {
        val post = post(
            source = SourceKey.AIBOORU,
            id = "saved",
            previewUrl = "https://example.test/preview.jpg",
        )
        val thumbnailDirectory = tempFolder.newFolder("cache", "thumbnails")
        val thumbnail = thumbnailDirectory.resolve("AIBOORU_saved.webp")
        thumbnail.writeBytes(byteArrayOf(1, 2, 3))

        val candidates = resolveCodexCoverCandidates(tempFolder.root, listOf(post))

        assertEquals(CodexCoverCandidate.LocalFile(thumbnail), candidates.first())
        assertTrue(
            candidates.contains(
                CodexCoverCandidate.RemoteImage(
                    source = SourceKey.AIBOORU,
                    url = "https://example.test/preview.jpg",
                ),
            ),
        )
    }

    @Test
    fun `posts whose source and post ids once joined into one file name each keep their own cached cover (ADR 0243)`() = runTest {
        val cache = FileBackedCacheRepository(tempFolder.root)
        val posts = listOf(
            post(SourceKey.parseOrThrow("custom_a"), "b_1", "https://example.test/first.jpg"),
            post(SourceKey.parseOrThrow("custom_a_b"), "1", "https://example.test/second.jpg"),
        )
        posts.forEach { post ->
            val bytes = tempFolder.newFile().apply { writeText(post.id.source.id) }
            cache.cacheThumbnail(post.copy(preview = post.preview.copy(localPath = bytes.absolutePath)))
        }

        val covers = posts.map { post -> resolveCodexCoverCandidates(tempFolder.root, listOf(post)).first() }

        assertEquals(posts.map { it.id.source.id }, covers.map { (it as CodexCoverCandidate.LocalFile).file.readText() })
    }

    @Test
    fun `a thumbnail saved under its legacy name still covers its post, after the current one (ADR 0243)`() {
        val post = post(source = SourceKey.AIBOORU, id = "saved", previewUrl = "https://example.test/preview.jpg")
        val thumbnailDirectory = tempFolder.newFolder("cache", "thumbnails")
        val legacy = thumbnailDirectory.resolve("AIBOORU_saved.webp").apply { writeBytes(byteArrayOf(1)) }
        val current = thumbnailDirectory.resolve("${postCacheKey(post.id)}.jpg").apply { writeBytes(byteArrayOf(2)) }

        val localFiles = resolveCodexCoverCandidates(tempFolder.root, listOf(post)).filterIsInstance<CodexCoverCandidate.LocalFile>()

        assertEquals(listOf(CodexCoverCandidate.LocalFile(current), CodexCoverCandidate.LocalFile(legacy)), localFiles)
    }

    @Test
    fun `a cover lookup asks the file system only about its own thumbnails, however many others are cached`() {
        val post = post(source = SourceKey.AIBOORU, id = "saved", previewUrl = "https://example.test/preview.jpg")
        val directory = tempFolder.newFolder("cache", "thumbnails")
        var asked = 0
        fun cached(name: String) = object : File(directory, name) {
            override fun isFile(): Boolean = super.isFile().also { asked++ }
        }.apply { writeBytes(byteArrayOf(1)) }
        val others = List(50) { cached("${postCacheKey(PostId(SourceKey.AIBOORU, "other-$it"))}.jpg") }
        val own = cached("${postCacheKey(post.id)}.jpg")
        val followed = cached("${FOLLOWED_CODEX_ID}_AIBOORU.jpg")
        val thumbnails = CodexThumbnails(others + own + followed)

        val cover = resolveCodexCoverCandidates(tempFolder.root, listOf(post), thumbnails).first()
        val named = resolveNamedCodexCoverCandidates(tempFolder.root, FOLLOWED_CODEX_ID, thumbnails = thumbnails)

        assertEquals(CodexCoverCandidate.LocalFile(own), cover)
        assertEquals(listOf(CodexCoverCandidate.LocalFile(followed)), named)
        assertEquals(2, asked)
    }

    @Test
    fun `a legacy thumbnail whose post id contains a dot still covers its post`() {
        val post = post(source = SourceKey.AIBOORU, id = "a.b", previewUrl = "https://example.test/preview.jpg")
        val thumbnail = tempFolder.newFolder("cache", "thumbnails").resolve("AIBOORU_a.b.webp").apply { writeBytes(byteArrayOf(1)) }

        assertEquals(CodexCoverCandidate.LocalFile(thumbnail), resolveCodexCoverCandidates(tempFolder.root, listOf(post)).first())
    }

    private fun post(
        source: SourceKey,
        id: String,
        previewUrl: String,
        media: List<ImageRef> = emptyList(),
    ): Post = Post(
        id = PostId(source = source, sourcePostId = id),
        preview = image(previewUrl),
        full = null,
        media = media,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )

    private fun image(url: String): ImageRef = ImageRef(
        url = url,
        localPath = null,
        mime = "image/jpeg",
    )
}

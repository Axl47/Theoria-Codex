package com.theoriacodex.app.post

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Test

class FileMirrorIndexTest {
    @Test
    fun `a copy listed by another site joins the stored post's set`() {
        val index = FileMirrorIndex()
        val liked = filePost(SourceKey.DANBOORU, "1", HASH)
        val mirror = filePost(SourceKey.GELBOORU, "9", HASH)
        index.learn(listOf(liked, filePost(SourceKey.GELBOORU, "8", OTHER)))

        assertEquals(setOf(liked.id), index.withCopies(setOf(liked.id)))
        index.learn(listOf(mirror))

        assertEquals(setOf(liked.id, mirror.id), index.withCopies(setOf(liked.id)))
        assertEquals(setOf(liked.id, mirror.id), index.copiesOf(mirror))
    }

    @Test
    fun `a listing not learned yet is a copy of a known post with the same file (ADR 0180)`() {
        val index = FileMirrorIndex()
        val origin = filePost(SourceKey.DANBOORU, "1", HASH)
        index.learn(listOf(origin))

        assertTrue(index.isCopy(filePost(SourceKey.GELBOORU, "9", HASH), origin))
        assertFalse(index.isCopy(filePost(SourceKey.GELBOORU, "8", OTHER), origin))
    }

    @Test
    fun `a stored post without a hash is linked once a listing reports its hash`() {
        val index = FileMirrorIndex()
        val stored = testPost(SourceKey.GELBOORU, "9")
        val mirror = filePost(SourceKey.DANBOORU, "1", HASH)
        index.learn(listOf(stored, mirror))
        assertEquals(setOf(stored.id), index.withCopies(setOf(stored.id)))

        index.learn(listOf(stored.copy(contentHash = HASH)))

        assertEquals(setOf(stored.id, mirror.id), index.withCopies(setOf(stored.id)))
        assertEquals(1, index.links.value)
    }

    @Test
    fun `links change only when two known posts first share a file`() {
        val index = FileMirrorIndex()
        index.learn(listOf(filePost(SourceKey.DANBOORU, "1", HASH), testPost(SourceKey.PIXIV, "2")))
        assertEquals(0, index.links.value)

        index.learn(listOf(filePost(SourceKey.GELBOORU, "8", OTHER), filePost(SourceKey.DANBOORU, "1", HASH)))
        assertEquals(0, index.links.value)

        index.learn(listOf(filePost(SourceKey.RULE34XXX, "5", HASH)))
        assertEquals(1, index.links.value)
    }

    @Test
    fun `a listed repost of a stored picture joins it by picture hash, and copies of copies form one group`() {
        val index = FileMirrorIndex()
        val saved = testPost(SourceKey.DANBOORU, "1")
        index.learnPictures(mapOf(saved.id to PICTURE))
        index.learn(listOf(saved), stored = true)
        val repost = testPost(SourceKey.PIXIV, "2").copy(pictureHash = PICTURE xor 0b111)
        val other = testPost(SourceKey.PIXIV, "3").copy(pictureHash = PICTURE xor 0xFF00)
        val mirror = filePost(SourceKey.GELBOORU, "4", HASH)

        index.learn(listOf(repost, other, repost.copy(id = mirror.id, contentHash = HASH)))

        assertEquals(setOf(saved.id, repost.id, mirror.id), index.withCopies(setOf(saved.id)))
        val unlearned = filePost(SourceKey.RULE34XXX, "5", HASH)
        assertEquals(setOf(unlearned.id, saved.id, repost.id, mirror.id), index.copiesOf(unlearned))
        assertEquals(setOf(other.id), index.withCopies(setOf(other.id)))
    }

    @Test
    fun `a stored picture hash that arrives after its post links it, unless the post is a gallery (ADR 0125)`() {
        val index = FileMirrorIndex()
        val liked = testPost(SourceKey.DANBOORU, "1")
        val savedGallery = testPost(SourceKey.NHENTAI, "2").copy(mediaCount = 12)
        index.learn(listOf(liked, savedGallery), stored = true)
        index.learnPictures(mapOf(liked.id to PICTURE, savedGallery.id to (PICTURE xor 0xFF00)))
        val repost = testPost(SourceKey.PIXIV, "3").copy(pictureHash = PICTURE xor 0b1)
        val coverRepost = testPost(SourceKey.GELBOORU, "4").copy(pictureHash = PICTURE xor 0xFF01)

        index.learn(listOf(repost, coverRepost))

        assertEquals(1, index.links.value)
        assertEquals(setOf(liked.id, repost.id), index.withCopies(setOf(liked.id)))
        assertEquals(setOf(savedGallery.id), index.withCopies(setOf(savedGallery.id)))
    }

    @Test
    fun `a listing learned as one picture and then as a gallery stops matching by its cover (ADR 0125)`() {
        val index = FileMirrorIndex()
        val listed = testPost(SourceKey.NHENTAI, "1").copy(pictureHash = PICTURE)
        index.learn(listOf(listed))

        index.learn(listOf(listed.copy(mediaCount = 20)))

        val coverRepost = testPost(SourceKey.DANBOORU, "2").copy(pictureHash = PICTURE xor 0b1)
        assertEquals(setOf(coverRepost.id), index.copiesOf(coverRepost))
        index.learn(listOf(coverRepost))
        assertEquals(0, index.links.value)
    }

    @Test
    fun `galleries that share a cover, and a single picture of that cover, are never copies of each other (ADR 0006, 0125)`() {
        val index = FileMirrorIndex()
        val likedEnglish = testPost(SourceKey.NHENTAI, "1").copy(mediaCount = 24)
        val savedChinese = testPost(SourceKey.HITOMI, "2").copy(mediaCount = 24)
        index.learnPictures(mapOf(likedEnglish.id to PICTURE, savedChinese.id to (PICTURE xor 0b1)))
        index.learn(listOf(likedEnglish), stored = true)
        val coverRepost = testPost(SourceKey.DANBOORU, "3").copy(pictureHash = PICTURE xor 0b10)
        val listedKorean = testPost(SourceKey.NHENTAI, "4").copy(pictureHash = PICTURE, galleryLengthUnknown = true)
        index.learn(listOf(coverRepost, listedKorean))
        index.learn(listOf(savedChinese), stored = true)

        assertEquals(0, index.links.value)
        assertEquals(setOf(likedEnglish.id), index.withCopies(setOf(likedEnglish.id)))
        assertEquals(setOf(savedChinese.id), index.withCopies(setOf(savedChinese.id)))
        assertEquals(setOf(listedKorean.id), index.copiesOf(listedKorean))
        assertEquals(setOf(coverRepost.id), index.copiesOf(coverRepost))
        assertFalse(index.isCopy(listedKorean, likedEnglish))
    }

    @Test
    fun `a set without copies comes back unchanged`() {
        val index = FileMirrorIndex()
        val ids = setOf(filePost(SourceKey.DANBOORU, "1", HASH).id)
        index.learn(listOf(filePost(SourceKey.DANBOORU, "1", HASH), testPost(SourceKey.PIXIV, "2")))

        assertSame(ids, index.withCopies(ids))
        assertEquals(setOf(testPost(SourceKey.PIXIV, "3").id), index.copiesOf(testPost(SourceKey.PIXIV, "3")))
    }

    @Test
    fun `listed posts past the cap are forgotten oldest first, with their hashes, while stored posts stay and their sets announce the change (ADR 0125)`() {
        val index = FileMirrorIndex(maxListed = 2)
        val liked = filePost(SourceKey.DANBOORU, "1", HASH)
        index.learn(listOf(liked), stored = true)
        val mirror = filePost(SourceKey.GELBOORU, "9", HASH)
        val pictured = testPost(SourceKey.PIXIV, "2").copy(pictureHash = PICTURE)
        index.learn(listOf(mirror, pictured))
        assertEquals(setOf(liked.id, mirror.id), index.withCopies(setOf(liked.id)))

        val listed = (10..1_000).map { filePost(SourceKey.RULE34XXX, "$it", "%032x".format(it)) }
        val links = index.links.value
        index.learn(listed)

        assertEquals(setOf(liked.id), index.withCopies(setOf(liked.id)))
        assertEquals(links + 1, index.links.value)
        val repost = testPost(SourceKey.PIXIV, "3").copy(pictureHash = PICTURE)
        assertEquals(setOf(repost.id), index.copiesOf(repost))
        assertEquals(setOf(mirror.id, liked.id), index.copiesOf(mirror))
        val early = filePost(SourceKey.GELBOORU, "8", "%032x".format(10))
        assertEquals(setOf(early.id), index.copiesOf(early))
        val late = filePost(SourceKey.GELBOORU, "7", "%032x".format(1_000))
        assertEquals(setOf(late.id, listed.last().id), index.copiesOf(late))

        index.learn(listOf(mirror))
        assertEquals(setOf(liked.id, mirror.id), index.withCopies(setOf(liked.id)))
    }

    private companion object {
        const val PICTURE = 0x0F0F_3C3C_5A5A_9669L
    }
}

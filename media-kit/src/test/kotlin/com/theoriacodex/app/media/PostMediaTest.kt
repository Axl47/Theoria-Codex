package com.theoriacodex.app.media

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.THEORIA_SOURCE_USER_AGENT
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PostMediaTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `an offline copy's still is its first image file on disk, never a video, an ugoira archive or a missing file (ADR 0245)`() {
        fun saved(name: String, mime: String, bytes: Int = 4) =
            ImageRef("https://example.test/$name", folder.newFile(name).apply { writeBytes(ByteArray(bytes)) }.absolutePath, mime)
        val video = saved("clip.mp4", "video/mp4")
        val skipped = listOf(
            video,
            saved("frames.zip", PIXIV_UGOIRA_MIME),
            ImageRef("https://example.test/gone.jpg", File(folder.root, "gone.jpg").absolutePath, "image/jpeg"),
            saved("empty.jpg", "image/jpeg", bytes = 0),
        )
        val page = saved("page.png", "image/png")
        val offline = post(SourceKey.GELBOORU, video).copy(media = skipped + page)

        assertEquals(File(page.localPath!!), offlineStillFile(offline))
        val still = saved("still.jpg", "image/jpeg")
        assertEquals(File(still.localPath!!), offlineStillFile(offline.copy(preview = still)))
        assertNull(offlineStillFile(offline.copy(media = skipped)))
    }

    @Test
    fun `motion reads the lightest video rendition with the source's headers, or the local copy (ADR 0105)`() {
        val video = ref("file.mp4", "video/mp4").copy(
            videoVariants = listOf(
                VideoVariant("https://example.test/1080.mp4", height = 1080, original = true),
                VideoVariant("https://example.test/480.mp4", height = 480),
                VideoVariant("https://example.test/720.mp4", height = 720),
            ),
        )
        val videoPost = post(SourceKey.GELBOORU, ref("full.jpg", "image/jpeg")).copy(media = listOf(video))

        val motion = postMotion(videoPost) as PostMotion.Video
        assertEquals("https://example.test/480.mp4", motion.location)
        assertEquals("https://gelbooru.com/", motion.headers["Referer"])
        assertEquals("Mozilla/5.0", motion.headers["User-Agent"])
        val customSite = requireNotNull(SourceKey.parse("custom_booru_example"))
        val customMotion = postMotion(post(customSite, ref("full.jpg", "image/jpeg")).copy(media = listOf(video))) as PostMotion.Video
        assertEquals("https://example.test/480.mp4", customMotion.location)
        val saved = videoPost.copy(media = listOf(video.copy(localPath = "/data/offline/file.mp4")))
        assertEquals("/data/offline/file.mp4", (postMotion(saved) as PostMotion.Video).location)
    }

    @Test
    fun `a Pixiv animation plays from its archive, while stills and animated images keep their still (ADR 0105)`() {
        val ugoira = post(SourceKey.PIXIV, ref("ugoira.jpg", PIXIV_UGOIRA_MIME))
        assertEquals(PostMotion.Ugoira(ugoira.id), postMotion(ugoira))
        assertNull(postMotion(post(SourceKey.DANBOORU, ref("full.gif", "image/gif"))))
        assertNull(postMotion(post(SourceKey.DANBOORU, ref("full.webp", "image/webp").copy(isAnimated = true))))
        assertNull(postMotion(post(SourceKey.DANBOORU, ref("full.png", "image/apng").copy(isAnimated = true))))
        assertNull(postMotion(post(SourceKey.DANBOORU, ref("full.avif", "image/avif").copy(isAnimated = true))))
        assertNull(postMotion(post(SourceKey.DANBOORU, ref("full.jpg", "image/jpeg"))))
    }

    @Test
    fun `frames wait while any host their read needs is rate limited, the video's, the preview's or the source's own site (ADR 0094)`() {
        fun heldBy(url: String) = HostOutageTracker().apply { recordResponse(url, 429, emptyMap()) }
        val video = post(SourceKey.GELBOORU, ref("https://video.test/v.mp4", "video/mp4", absolute = true))
            .copy(preview = ref("https://img.test/p.jpg", "image/jpeg", absolute = true))
        val ugoira = post(SourceKey.PIXIV, ref("ugoira.jpg", PIXIV_UGOIRA_MIME))

        assertEquals(
            listOf(true, true, true, false),
            listOf("https://video.test/", "https://img.test/", "https://gelbooru.com/", "https://other.test/").map { heldBy(it).holdsMotion(video) },
        )
        assertEquals(listOf(true, false), listOf("https://app-api.pixiv.net/", "https://other.test/").map { heldBy(it).holdsMotion(ugoira) })
    }

    @Test
    fun `playback keeps source headers`() {
        val video = ref("file.mp4", "video/mp4")
        val videoPost = post(SourceKey.GELBOORU, ref("full.jpg", "image/jpeg")).copy(media = listOf(video))
        assertEquals(video, postPlaybackMediaCandidate(videoPost)?.ref)
        assertEquals("https://gelbooru.com/", postDownloadMediaCandidate(videoPost)?.requestHeaders?.get("Referer"))
    }

    @Test
    fun `gelbooru normalization and media fallback remain app-owned`() {
        val legacy = ref("https://video-cdn4.gelbooru.com/videos/file.mp4", "video/mp4", absolute = true)
        val legacyPost = post(SourceKey.GELBOORU, legacy)
        assertEquals("https://gelbooru.com/videos/file.mp4", postPlaybackMediaCandidate(legacyPost)?.url)
        assertEquals("https://gelbooru.com/videos/file.mp4", postMediaItems(legacyPost).single().url)

        val full = ref("full.jpg", "image/jpeg")
        val withFull = post(SourceKey.AIBOORU, full).copy(media = emptyList())
        assertEquals(listOf(full), postMediaItems(withFull))
        assertEquals(listOf(withFull.preview), postMediaItems(withFull.copy(full = null)))
        assertFalse(postMediaIsPreviewStandIn(withFull))
        assertTrue(postMediaIsPreviewStandIn(withFull.copy(full = null)))
    }

    @Test
    fun `pixiv preview uses saved aspect preserving progressive image (ADR 0105)`() {
        val full = ref("original.jpg", "image/jpeg").copy(
            progressiveUrls = listOf(
                "https://example.test/medium.jpg",
                "https://example.test/large.jpg",
            ),
        )
        val pixivPost = post(SourceKey.PIXIV, full)

        val preview = requireNotNull(postStillImageCandidate(pixivPost))

        assertEquals("https://example.test/medium.jpg", preview.ref.url)
        assertEquals(
            listOf(
                "https://example.test/large.jpg",
                "https://example.test/original.jpg",
            ),
            preview.ref.progressiveUrls,
        )

        val plan = previewMediaDeliveryPlan(pixivPost)
        assertEquals(
            listOf(
                "https://example.test/medium.jpg",
                "https://example.test/large.jpg",
                "https://example.test/original.jpg",
                "https://example.test/preview.jpg",
            ),
            plan.candidates.map { it.location },
        )
        assertEquals(
            listOf(
                MediaDeliveryActivation.PRIMARY,
                MediaDeliveryActivation.QUALITY_UPGRADE,
                MediaDeliveryActivation.FAILURE_FALLBACK,
                MediaDeliveryActivation.FAILURE_FALLBACK,
            ),
            plan.candidates.map { it.activation },
        )
        assertEquals(listOf(1), plan.upgradeIndicesAfter(0))
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(1))
        assertEquals(
            listOf(MediaDeliveryActivation.QUALITY_UPGRADE),
            viewerMediaDeliveryPlan(pixivPost, full).candidates
                .filter { it.location == "https://example.test/original.jpg" }
                .map { it.activation },
        )
    }

    @Test
    fun `a Viewer plan names the candidates that only show the post's preview (ADR 0178)`() {
        val page = ref("page.jpg", "image/jpeg")
        val second = ref("second.jpg", "image/jpeg")
        val post = post(SourceKey.DANBOORU, ref("full.jpg", "image/jpeg")).copy(media = listOf(page, second))

        assertEquals(
            listOf("page.jpg" to false, "full.jpg" to false, "preview.jpg" to true),
            viewerMediaDeliveryPlan(post, page).candidates.map { it.location.substringAfterLast('/') to it.previewFallback },
        )
        assertEquals(listOf(false), viewerMediaDeliveryPlan(post, second).candidates.map { it.previewFallback }.distinct())
        assertEquals(listOf(false), viewerMediaDeliveryPlan(post, post.preview).candidates.map { it.previewFallback }.distinct())
    }

    @Test
    fun `nhentai extension mirrors are failure fallbacks and higher pages never use the cover`() {
        val first = ref("1.webp", "image/webp").copy(
            fallbackUrls = listOf(
                "https://example.test/1.webp",
                "https://example.test/1.jpg",
            ),
        )
        val second = ref("2.webp", "image/webp").copy(
            fallbackUrls = listOf(
                "https://example.test/2.webp",
                "https://example.test/2.jpg",
            ),
        )
        val gallery = post(SourceKey.NHENTAI, first).copy(media = listOf(first, second))

        val firstPlan = viewerMediaDeliveryPlan(gallery, first)
        val secondPlan = viewerMediaDeliveryPlan(gallery, second)

        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.FAILURE_FALLBACK),
            firstPlan.candidates.take(2).map { it.activation },
        )
        assertEquals(
            listOf("https://example.test/2.webp", "https://example.test/2.jpg"),
            secondPlan.candidates.map { it.location },
        )
        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.FAILURE_FALLBACK),
            secondPlan.candidates.map { it.activation },
        )
    }

    @Test
    fun `gelbooru preview upgrades to its sample but leaves the original to the Viewer (ADR 0105)`() {
        val withoutSample = post(SourceKey.GELBOORU, ref("full.jpg", "image/jpeg"))
        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.FAILURE_FALLBACK),
            previewMediaDeliveryPlan(withoutSample).candidates.map { it.activation },
        )
        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.QUALITY_UPGRADE),
            previewMediaDeliveryPlan(withoutSample.copy(width = 800, height = 1_280)).candidates.map { it.activation },
        )
        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.FAILURE_FALLBACK),
            previewMediaDeliveryPlan(withoutSample.copy(width = 800, height = 1_281)).candidates.map { it.activation },
        )
    }

    @Test
    fun `every source treats a first page's original as a card fallback and steps a small original up (ADR 0105)`() {
        val customSite = requireNotNull(SourceKey.parse("custom_booru_example"))
        listOf(SourceKey.DANBOORU, SourceKey.RULE34PAHEAL, customSite).forEach { source ->
            val page = ref("page.jpg", "image/jpeg").copy(progressiveUrls = listOf("https://example.test/page-sample.jpg"))
            val paged = post(source, ref("full.jpg", "image/jpeg")).copy(media = listOf(page))
            assertEquals(
                MediaDeliveryActivation.FAILURE_FALLBACK,
                previewMediaDeliveryPlan(paged).candidates.first { it.location.endsWith("page.jpg") }.activation,
            )

            val small = post(source, ref("full.jpg", "image/jpeg")).copy(width = 800, height = 1_280)
            assertEquals(
                listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.QUALITY_UPGRADE),
                previewMediaDeliveryPlan(small).candidates.map { it.activation },
            )
        }
    }

    @Test
    fun `equivalent copies never upgrade the Viewer and a page without renditions has no step`() {
        val page = ref("1.webp", "image/webp").copy(fallbackUrls = listOf("https://mirror.test/1.webp"))
        val gallery = post(SourceKey.HITOMI, page)

        val plan = viewerMediaDeliveryPlan(gallery, page)

        assertEquals(
            listOf("https://example.test/1.webp", "https://mirror.test/1.webp"),
            plan.candidates.take(2).map { it.location },
        )
        assertEquals(
            listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.FAILURE_FALLBACK),
            plan.candidates.take(2).map { it.activation },
        )
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(0))
    }


    @Test
    fun `remote gif paints its poster first and never upgrades to a static sample (ADR 0105)`() {
        listOf("sample.jpg", "sample.jpeg", "sample.png").forEach { sample ->
            val gif = ref("file.gif", "image/gif").copy(progressiveUrls = listOf("https://example.test/$sample"))

            val plan = previewMediaDeliveryPlan(post(SourceKey.GELBOORU, gif))

            assertEquals(
                sample,
                listOf("https://example.test/preview.jpg", "https://example.test/file.gif"),
                plan.candidates.map { it.location },
            )
            assertEquals(
                listOf(MediaDeliveryActivation.PRIMARY, MediaDeliveryActivation.ANIMATION_UPGRADE),
                plan.candidates.map { it.activation },
            )
            assertEquals(listOf(1), plan.upgradeIndicesAfter(0))
            assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(1))
        }
    }

    @Test
    fun `animated mirrors are alternatives for a single upgrade (ADR 0105)`() {
        val animated = ref("a.webp", "image/webp").copy(
            isAnimated = true,
            fallbackUrls = listOf("https://example.test/a.webp", "https://mirror.test/a.webp"),
        )

        val plan = previewMediaDeliveryPlan(post(SourceKey.HITOMI, animated))

        assertEquals(
            listOf(
                "https://example.test/preview.jpg",
                "https://example.test/a.webp",
                "https://mirror.test/a.webp",
            ),
            plan.candidates.map { it.location },
        )
        assertEquals(listOf(1, 2), plan.upgradeIndicesAfter(0))
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(1))
    }

    @Test
    fun `an animated preview that names a thumbnail paints the thumbnail first, then upgrades to the animation (ADR 0105)`() {
        val animated = ref("a.webp", "image/webp").copy(
            isAnimated = true,
            fallbackUrls = listOf(
                "https://example.test/a.webp", "https://mirror.test/a.webp", "https://example.test/a.gif", "https://example.test/a.avif",
            ),
            thumbnailUrl = "https://tn.test/webpbigtn/a.webp",
        )
        val sparseCard = post(SourceKey.HITOMI, animated).copy(preview = animated, full = null, media = emptyList())

        val plan = previewMediaDeliveryPlan(sparseCard)

        assertEquals(
            listOf(
                "https://tn.test/webpbigtn/a.webp" to MediaDeliveryActivation.PRIMARY,
                "https://example.test/a.webp" to MediaDeliveryActivation.ANIMATION_UPGRADE,
                "https://mirror.test/a.webp" to MediaDeliveryActivation.ANIMATION_UPGRADE,
                "https://example.test/a.gif" to MediaDeliveryActivation.ANIMATION_UPGRADE,
            ),
            plan.candidates.map { it.location to it.activation },
        )
        assertEquals(listOf(1, 2, 3), plan.upgradeIndicesAfter(0))
        val withStillFull = sparseCard.copy(full = ref("full.jpg", "image/jpeg"))
        assertTrue(previewMediaDeliveryPlan(withStillFull).candidates.none { it.activation == MediaDeliveryActivation.QUALITY_UPGRADE })
        val saved = sparseCard.copy(preview = animated.copy(localPath = "/saved/a.webp"))
        assertEquals(MediaDeliveryActivation.PRIMARY, previewMediaDeliveryPlan(saved).primary?.activation)
        assertEquals("/saved/a.webp", previewMediaDeliveryPlan(saved).primary?.location)
    }

    @Test
    fun `a post's still is its animated preview's named thumbnail, never the animation (ADR 0105)`() {
        val animated = ref("a.webp", "image/webp").copy(isAnimated = true, thumbnailUrl = "https://tn.test/webpbigtn/a.webp")
        val card = post(SourceKey.HITOMI, animated).copy(preview = animated, full = null, media = emptyList())

        assertEquals("https://tn.test/webpbigtn/a.webp", postStillImageCandidate(card)?.url)
        assertEquals("https://tn.test/webpbigtn/a.webp", card.stillPreview.url)
        val saved = card.copy(preview = animated.copy(localPath = "/saved/a.webp"))
        assertEquals(saved.preview, saved.stillPreview)
        assertFalse(requireNotNull(postStillImageCandidate(card)).ref.isAnimated)
        val unnamed = card.copy(preview = animated.copy(thumbnailUrl = null))
        assertEquals(animated.url, postStillImageCandidate(unnamed)?.url)
        val still = card.copy(preview = ref("s.jpg", "image/jpeg").copy(thumbnailUrl = "https://tn.test/s.jpg"))
        assertEquals(still.preview.url, postStillImageCandidate(still)?.url)
    }

    @Test
    fun `animated primary preview keeps its fallbacks as failure fallbacks instead of upgrading to static avif`() {
        val animated = ref("a.webp", "image/webp").copy(
            isAnimated = true,
            fallbackUrls = listOf("https://example.test/a.webp", "https://example.test/a.avif"),
        )
        val hitomiGallery = post(SourceKey.HITOMI, animated).copy(preview = animated, media = listOf(animated, ref("page2.webp", "image/webp")))

        val plan = previewMediaDeliveryPlan(hitomiGallery)

        assertEquals(
            listOf(
                "https://example.test/a.webp" to MediaDeliveryActivation.PRIMARY,
                "https://example.test/a.avif" to MediaDeliveryActivation.FAILURE_FALLBACK,
            ),
            plan.candidates.map { it.location to it.activation },
        )
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(0))
    }

    @Test
    fun `animated gif with blank preview never upgrades to a static sample jpeg (ADR 0105)`() {
        val gif = ref("file.gif", "image/gif").copy(
            progressiveUrls = listOf("https://example.test/sample.jpg"),
        )
        val blankPreviewPost = post(SourceKey.DANBOORU, gif).copy(preview = ImageRef(url = null, localPath = null, mime = null))

        val plan = previewMediaDeliveryPlan(blankPreviewPost)

        assertEquals("https://example.test/file.gif", plan.primary?.location)
        assertEquals(MediaDeliveryActivation.PRIMARY, plan.primary?.activation)
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(0))
    }

    @Test
    fun `saved gif plays directly without waiting on a remote poster`() {
        val saved = ref("file.gif", "image/gif").copy(localPath = "/saved/file.gif")

        val plan = previewMediaDeliveryPlan(post(SourceKey.GELBOORU, saved))

        assertEquals("/saved/file.gif", plan.primary?.location)
        assertEquals(emptyList<Int>(), plan.upgradeIndicesAfter(0))
    }

    @Test
    fun `media requests carry the source's own agent (ADR 0105)`() {
        val danbooru = previewMediaDeliveryPlan(post(SourceKey.DANBOORU, ref("full.jpg", "image/jpeg")))
        val gelbooru = previewMediaDeliveryPlan(post(SourceKey.GELBOORU, ref("full.jpg", "image/jpeg")))

        assertEquals(setOf(THEORIA_SOURCE_USER_AGENT), danbooru.candidates.mapTo(mutableSetOf()) { it.requestHeaders["User-Agent"] })
        assertEquals(setOf("Mozilla/5.0"), gelbooru.candidates.mapTo(mutableSetOf()) { it.requestHeaders["User-Agent"] })
        assertEquals(
            "Mozilla/5.0",
            postStillImageCandidate(post(SourceKey.GELBOORU, ref("full.jpg", "image/jpeg")))?.requestHeaders?.get("User-Agent"),
        )
        assertEquals(
            THEORIA_SOURCE_USER_AGENT,
            postDownloadMediaCandidate(post(SourceKey.DANBOORU, ref("full.jpg", "image/jpeg")))?.requestHeaders?.get("User-Agent"),
        )
    }

    @Test
    fun `a page shows its renditions lightest first, then its url, tries copies only on failure and never shows its thumbnail (ADR 0006)`() {
        val page = ref("original.jpg", "image/jpeg").copy(
            progressiveUrls = listOf("https://example.test/small.jpg", "https://example.test/medium.jpg"),
            fallbackUrls = listOf("https://mirror.test/original.jpg"),
            thumbnailUrl = "https://example.test/thumb.jpg",
        )
        val gallery = post(SourceKey.HITOMI, page).copy(media = listOf(ref("cover.jpg", "image/jpeg"), page))

        val plan = viewerMediaDeliveryPlan(gallery, page)

        assertEquals(
            listOf(
                "https://example.test/small.jpg" to MediaDeliveryActivation.PRIMARY,
                "https://example.test/medium.jpg" to MediaDeliveryActivation.QUALITY_UPGRADE,
                "https://example.test/original.jpg" to MediaDeliveryActivation.QUALITY_UPGRADE,
                "https://mirror.test/original.jpg" to MediaDeliveryActivation.FAILURE_FALLBACK,
            ),
            plan.candidates.map { it.location to it.activation },
        )
    }

    @Test
    fun `a page its source calls a picture loads even when its address names no file type`() {
        val page = ref("https://cdn.example/page?id=12", "image/*", absolute = true)
        val chapter = post(requireNotNull(SourceKey.parse("custom_mihon_example")), page)

        assertEquals("https://cdn.example/page?id=12", viewerMediaDeliveryPlan(chapter, page).primary?.location)
    }

    @Test
    fun `clipboard tag format deduplicates canonical and raw tags`() {
        val post = post(SourceKey.PIXIV, null).copy(
            canonicalTags = listOf("sky", "-lowres", " sky "),
            rawTags = listOf("cloud", "-lowres", "-sample"),
        )
        assertEquals("sky, cloud\n\n-lowres, -sample", formatPostTagsForClipboard(post))
    }

    private fun post(source: SourceKey, full: ImageRef?): Post = Post(
        id = PostId(source, "1"),
        preview = ref("preview.jpg", "image/jpeg"),
        full = full,
        media = full?.let(::listOf).orEmpty(),
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
        title = null,
    )

    private fun ref(path: String, mime: String, absolute: Boolean = false): ImageRef = ImageRef(
        url = if (absolute) path else "https://example.test/$path",
        localPath = null,
        mime = mime,
    )
}

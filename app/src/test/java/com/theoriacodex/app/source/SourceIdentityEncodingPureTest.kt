package com.theoriacodex.app.source

import com.theoriacodex.app.codex.CodexCoverCandidate
import com.theoriacodex.app.codex.resolveNamedCodexCoverCandidates
import com.theoriacodex.app.ui.routes.decodeCreatorNavigationIdentity
import com.theoriacodex.app.ui.routes.encodeCreatorNavigationIdentity
import com.theoriacodex.app.statistics.statisticsPostKey
import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.app.viewer.encodeViewerPostId
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceIdentityEncodingPureTest {
    @get:Rule val folder = TemporaryFolder()

    private val custom = requireNotNull(SourceKey.parse("custom_safebooru_org"))

    @Test
    fun `viewer and creator restoration encodings keep custom ids`() {
        val postId = PostId(custom, "123")
        assertEquals(postId, decodeViewerPostId(encodeViewerPostId(postId)))
        assertEquals(postId, decodeViewerPostId(statisticsPostKey(postId)))

        val creator = CreatorProfile(custom, "uploader", "uploader", null, "user:uploader")
        assertEquals(creator, decodeCreatorNavigationIdentity(encodeCreatorNavigationIdentity(creator)))
    }

    @Test
    fun `named Codex covers are found for built-in and custom sources`() {
        val thumbnails = folder.newFolder("cache", "thumbnails")
        val customCover = thumbnails.resolve("codex-1_custom_safebooru_org.jpg").apply { writeBytes(byteArrayOf(1)) }
        val pixivCover = thumbnails.resolve("codex-1_PIXIV.png").apply { writeBytes(byteArrayOf(1)) }
        thumbnails.resolve("codex-10_PIXIV.png").writeBytes(byteArrayOf(1))

        val candidates = resolveNamedCodexCoverCandidates(folder.root, "codex-1")

        assertEquals(
            listOf(CodexCoverCandidate.LocalFile(pixivCover), CodexCoverCandidate.LocalFile(customCover)),
            candidates,
        )
    }
}

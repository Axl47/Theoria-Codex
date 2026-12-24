package com.theoriacodex.data.repository

import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupPostIdTest {
    private val codec = ProfileBackupCodec()

    @Test fun `a post whose id restore would refuse is left out of the backup and named in Diagnostics (ADR 0024)`() {
        val plain = backup()
        val post = plain.library.posts.first()
        val odd = post.copy(id = post.id.copy(sourcePostId = "12?page=2"))
        val position = plain.readingPositions.first()
        val written = plain.copy(
            library = plain.library.copy(
                items = plain.library.items + plain.library.items.first().copy(postId = odd.id),
                posts = plain.library.posts + odd,
                likes = plain.library.likes + plain.library.likes.first().copy(postId = odd.id),
                watched = plain.library.watched + plain.library.watched.first().copy(post = odd),
            ),
            readingPositions = plain.readingPositions + position.copy(postId = odd.id),
        )
        val reported = mutableListOf<String>()
        val previous = Diagnostics.install { _, message, _ -> reported += message }
        val bytes = try {
            codec.encode(written)
        } finally {
            Diagnostics.install(previous ?: DiagnosticSink { _, _, _ -> })
        }

        assertEquals(codec.decode(codec.encode(plain)), codec.decode(bytes))
        assertTrue(reported.toString(), reported.single().contains("12?page=2"))
    }
}

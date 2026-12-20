package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.delay

internal class FakeKeptPage(
    private var stored: Pair<KeptShelfKey, List<Post>>? = null,
    private val readDelay: Long = 0,
) : KeptShelfPage {
    val writes = mutableListOf<Pair<KeptShelfKey, List<Post>>>()
    var reads = 0
    val readDelayMs get() = readDelay

    override suspend fun load(key: KeptShelfKey): List<Post> {
        reads++
        val read = stored?.takeIf { it.first == key }?.second.orEmpty()
        delay(readDelay)
        return read
    }

    override suspend fun save(key: KeptShelfKey, posts: List<Post>) {
        stored = key to posts
        writes += key to posts
    }
}

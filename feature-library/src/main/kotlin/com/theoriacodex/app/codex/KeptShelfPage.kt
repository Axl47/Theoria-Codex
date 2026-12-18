package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.domain.model.Post

data class KeptShelfKey(val profileId: String, val branches: String)

interface KeptShelfPage {
    suspend fun load(key: KeptShelfKey): List<Post>
    suspend fun save(key: KeptShelfKey, posts: List<Post>)

    companion object {
        val None: KeptShelfPage = object : KeptShelfPage {
            override suspend fun load(key: KeptShelfKey) = emptyList<Post>()
            override suspend fun save(key: KeptShelfKey, posts: List<Post>) = Unit
        }
    }
}

class StoredShelfPage(
    private val store: FirstPageStore,
    private val writable: (profileId: String) -> Boolean,
) : KeptShelfPage {
    override suspend fun load(key: KeptShelfKey): List<Post> = store.load(key.stored())

    override suspend fun save(key: KeptShelfKey, posts: List<Post>) {
        store.save(key.stored(), posts) { writable(key.profileId) }
    }

    private fun KeptShelfKey.stored() = "$profileId\n$branches"
}

class KeptShelfPages(
    val followed: KeptShelfPage = KeptShelfPage.None,
    val savedSearches: KeptShelfPage = KeptShelfPage.None,
)

enum class KeptPage { NONE, SHOWN, SCROLLED }

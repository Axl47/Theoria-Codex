package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.domain.model.Post
import java.io.File

data class KeptShelfKey(val profileId: String, val branches: String) {
    companion object {
        fun of(profileId: String, branches: List<String>) = KeptShelfKey(profileId, branches.sorted().joinToString("\n"))
    }
}

interface KeptShelfPage {
    suspend fun load(key: KeptShelfKey): List<Post>
    suspend fun save(key: KeptShelfKey, posts: List<Post>)
    suspend fun clear() = Unit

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

    override suspend fun clear() = store.clear()

    private fun KeptShelfKey.stored() = "$profileId\n$branches"
}

class KeptShelfPages(
    val followed: KeptShelfPage = KeptShelfPage.None,
    val savedSearches: KeptShelfPage = KeptShelfPage.None,
) {
    suspend fun clear() {
        followed.clear()
        savedSearches.clear()
    }

    companion object {
        fun stored(directory: File, writable: (profileId: String) -> Boolean) = KeptShelfPages(
            stored(directory, FirstPageStore.FOLLOWED_SHELF_FILE_NAME, writable),
            stored(directory, FirstPageStore.SAVED_SEARCHES_SHELF_FILE_NAME, writable),
        )

        private fun stored(directory: File, name: String, writable: (String) -> Boolean) =
            StoredShelfPage(FirstPageStore(File(directory, name), maxAgeMs = FirstPageStore.SHELF_MAX_AGE_MS), writable)
    }
}

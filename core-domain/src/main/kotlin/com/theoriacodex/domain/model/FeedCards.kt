package com.theoriacodex.domain.model

data class FeedCards(
    val posts: List<Post> = emptyList(),
    val folded: List<Post> = emptyList(),
    val copies: Map<PostId, Set<PostId>> = emptyMap(),
) {
    val listed: List<Post>
        get() {
            val byId = folded.associateBy(Post::id)
            return posts.flatMap { card -> listOf(card) + copies[card.id].orEmpty().mapNotNull(byId::get) }
        }

    operator fun plus(incoming: Iterable<Post>): FeedCards = FileSieve(this).apply { incoming.forEach(::add) }.cards()

    fun inserting(post: Post, index: Int, folding: Boolean = true): FeedCards {
        if (posts.any { it.id == post.id }) return this
        val added = if (folding) this + listOf(post) else copy(posts = posts + post)
        if (added.posts.size == posts.size) return added
        return added.copy(posts = posts.toMutableList().apply { add(index.coerceIn(0, size), post) })
    }

    fun refreshedBy(fresh: Iterable<Post>, keep: Post.(Post) -> Post = Post::keepingListingDataOf): FeedCards {
        val byId = fresh.associateBy(Post::id)
        fun List<Post>.refreshed() = map { shown -> byId[shown.id]?.keep(shown) ?: shown }
        return copy(posts = posts.refreshed(), folded = folded.refreshed())
    }

    fun preferring(matches: (Post) -> Boolean): List<Post> {
        if (folded.isEmpty()) return posts
        val byId = folded.associateBy(Post::id)
        return posts.map { card ->
            if (matches(card)) card else copies[card.id].orEmpty().firstNotNullOfOrNull { id -> byId[id]?.takeIf(matches) } ?: card
        }
    }
}

fun Iterable<Post>.foldedByFile(): FeedCards = FeedCards() + this

fun Set<PostId>.withCopies(copies: Map<PostId, Set<PostId>>): Set<PostId> = this + flatMap { copies[it].orEmpty() }

private class FileSieve(shown: FeedCards) {
    private val posts = shown.posts.toMutableList()
    private val folded = shown.folded.toMutableList()
    private val ids = HashSet<PostId>()
    private val owners = HashMap<String, PostId>()
    private val pictures = PictureHashIndex<PostId>()
    private val groups = LinkedHashMap<PostId, MutableSet<PostId>>()

    init {
        posts.forEach { post -> remember(post, post.id) }
        val cardIds = ids.toSet()
        folded.forEach { post -> fold(post, shown.copies.getValue(post.id).first(cardIds::contains)) }
    }

    fun add(post: Post) {
        if (post.id in ids) return
        val card = post.contentHash?.let(owners::get) ?: post.pictureToMatch?.let { pictures.matches(it).firstOrNull() }
        if (card == null) {
            posts += post
            remember(post, post.id)
        } else {
            folded += post
            fold(post, card)
        }
    }

    fun cards() = FeedCards(posts, folded, buildMap {
        groups.forEach { (card, copies) ->
            val group = copies + card
            group.forEach { id -> put(id, group - id) }
        }
    })

    private fun fold(post: Post, card: PostId) {
        groups.getOrPut(card) { LinkedHashSet() } += post.id
        remember(post, card)
    }

    private fun remember(post: Post, card: PostId) {
        ids += post.id
        post.contentHash?.let { owners.putIfAbsent(it, card) }
        post.pictureToMatch?.let { pictures.add(card, it) }
    }
}

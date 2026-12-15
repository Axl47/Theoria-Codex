package com.theoriacodex.app.comments

import com.theoriacodex.app.creator.browseableCreatorProfile
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.CreatorProfile

sealed interface AuthorDestination {
    data class CreatorPage(val profile: CreatorProfile) : AuthorDestination

    data class Browser(val url: String) : AuthorDestination
}

internal fun commentAuthorDestination(author: CreatorProfile?, creatorBrowsing: CreatorBrowsing): AuthorDestination? {
    if (author == null) return null
    browseableCreatorProfile(author, creatorBrowsing)?.let { return AuthorDestination.CreatorPage(it) }
    return author.profileUrl?.takeIf(String::isNotBlank)?.let(AuthorDestination::Browser)
}

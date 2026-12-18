package com.theoriacodex.sources.hitomi

import com.theoriacodex.domain.encoding.decodePercentEncodedUtf8Strict
import com.theoriacodex.domain.encoding.percentEncode
import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress
import com.theoriacodex.domain.model.HITOMI_ARTIST_IDENTITY_MAX_CODE_POINTS
import com.theoriacodex.domain.model.canonicalHitomiArtistIdentity

internal object HitomiLinks : SourceLinks {
    private const val SITE = "https://hitomi.la"
    private const val MAX_ENCODED_ARTIST_LENGTH = HITOMI_ARTIST_IDENTITY_MAX_CODE_POINTS * 12
    private val READER_PAGE = Regex("^/reader/(\\d+)\\.html/?$")
    private val GALLERY_PAGE = Regex("^/(?:anime|cg|doujinshi|manga|artistcg|gamecg|imageset)/[^/]+-(\\d+)\\.html/?$")
    private val ARTIST_PAGE = Regex("^/artist/([^/]+)-all\\.html/?$")

    override fun post(address: WebAddress): PostLink? =
        (address.idUnder(SITE, READER_PAGE) ?: address.idUnder(SITE, GALLERY_PAGE))?.let(::PostLink)

    override fun creatorId(address: WebAddress): String? = address.pathUnder(SITE)?.let(::artistIn)

    fun artistIn(path: String): String? = ARTIST_PAGE.matchEntire(path)?.groupValues?.get(1)
        ?.takeIf { it.length <= MAX_ENCODED_ARTIST_LENGTH }
        ?.let(::decodePercentEncodedUtf8Strict)
        ?.let(::canonicalHitomiArtistIdentity)

    fun artistUrl(identity: String): String = "$SITE/artist/${identity.percentEncode()}-all.html"

    fun url(path: String): String = SITE + path
}

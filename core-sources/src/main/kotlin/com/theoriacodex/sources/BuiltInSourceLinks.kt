package com.theoriacodex.sources

import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.danbooru.DanbooruLinks
import com.theoriacodex.sources.danbooru.DanbooruSite
import com.theoriacodex.sources.gelbooru.GelbooruLinks
import com.theoriacodex.sources.gelbooru.GelbooruSite
import com.theoriacodex.sources.hitomi.HitomiLinks
import com.theoriacodex.sources.iwara.IwaraLinks
import com.theoriacodex.sources.nhentai.NhentaiLinks
import com.theoriacodex.sources.pixiv.PixivLinks
import com.theoriacodex.sources.rule34.KvsVideoSite
import com.theoriacodex.sources.rule34.RULE34PAHEAL_BASE_URL
import com.theoriacodex.sources.rule34.Rule34Links

val builtInSourceLinks: Map<SourceKey, SourceLinks> = mapOf(
    SourceKey.PIXIV to PixivLinks,
    SourceKey.NHENTAI to NhentaiLinks,
    SourceKey.HITOMI to HitomiLinks,
    SourceKey.IWARA to IwaraLinks,
    SourceKey.RULE34PAHEAL to Rule34Links(RULE34PAHEAL_BASE_URL, Rule34Links.PAHEAL_POST_PAGE),
) +
    listOf(DanbooruSite.DANBOORU, DanbooruSite.AIBOORU).associate { it.source to DanbooruLinks(it.baseUrl) } +
    listOf(GelbooruSite.GELBOORU, GelbooruSite.RULE34XXX).associate { it.source to GelbooruLinks(it.siteUrl, it.creatorPosts) } +
    KvsVideoSite.entries.associate { it.source to Rule34Links(it.baseUrl, Rule34Links.KVS_VIDEO_PAGE) }

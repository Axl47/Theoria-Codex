package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.needsPictureCheck
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

internal const val INJECTED = 2

internal class ForYouVetting(
    private val pictures: PictureTags,
    private val hiddenTokens: StateFlow<Map<SourceKey, Set<String>>>,
    scope: CoroutineScope,
    private val isKnown: (PostId) -> Boolean,
    private val shows: (Post) -> Boolean,
    private val onVetted: (ForYouMix) -> Unit,
) {
    private val vetting = SoleJob(scope)

    val vetsPictures: Boolean get() = pictures.ready.value && hiddenTokens.value.values.any { it.isNotEmpty() }

    fun vet(mix: ForYouMix) {
        vetting.launchIfIdle {
            while (true) {
                val (lane, post) = mix.nextToVet(VET_AHEAD) ?: break
                vetOne(mix, lane, post)
                onVetted(mix)
            }
        }
    }

    private suspend fun vetOne(mix: ForYouMix, lane: MixLane, post: Post) {
        val passed = mix.passesOver(post, isKnown)
        if (passed || !vetsPictures) return lane.vetted(post, !passed && shows(post))
        when (pictures.look(post)) {
            is PictureLook.Seen -> lane.vetted(post, shows(post))
            PictureLook.Unseen -> lane.vetted(post, shows = false)
            PictureLook.Blind -> {
                mix.stopHolding()
                onVetted(mix)
                delay(BLIND_RETRY_MS)
            }
        }
    }

    fun needsLook(post: Post): Boolean = vetsPictures && post.needsPictureCheck(pictures.library.value.baseRates.keys)

    suspend fun vetted(candidates: List<DeckCard>, limit: Int = INJECTED): List<DeckCard> {
        if (!vetsPictures) return candidates.take(limit)
        val fresh = mutableListOf<DeckCard>()
        for (card in candidates) {
            if (fresh.size >= limit) break
            if (!needsLook(card.post) || pictures.look(card.post) is PictureLook.Seen && shows(card.post)) fresh += card
        }
        return fresh
    }

    private companion object {
        const val BLIND_RETRY_MS = 5_000L
        const val VET_AHEAD = 3
    }
}

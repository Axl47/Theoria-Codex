package com.theoriacodex.app.recommend

import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.search.TagSuggestionStore
import com.theoriacodex.data.repository.InMemoryLikesRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.recommendation.LikedTagDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first

internal fun testForYouCoordinator(
    registry: SourceAdapterRegistry,
    likesRepository: LikesRepository = InMemoryLikesRepository(),
    statisticsRepository: StatisticsRepository = InMemoryStatisticsRepository(),
    tagSuggestionStore: TagSuggestionStore = NoOpTagSuggestionStore,
    tagAffinity: TagAffinityInputs = TagAffinityInputs.Empty,
    clock: () -> Long = { 0L },
): ForYouCoordinator = ForYouCoordinator(
    registry = registry,
    statisticsRepository = statisticsRepository,
    tagAffinity = { profile ->
        tagAffinity.copy(liked = likesRepository.observeLikes(profile).first().map { LikedTagDocument(it.postId.source, it.tags) })
    },
    tagCounts = TagCountCoordinator(registry, tagSuggestionStore),
    tagSuggestionStore = tagSuggestionStore,
    computationDispatcher = Dispatchers.Unconfined,
    random = { null },
    clock = clock,
)

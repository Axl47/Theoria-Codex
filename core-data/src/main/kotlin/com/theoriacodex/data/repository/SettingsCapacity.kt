package com.theoriacodex.data.repository

internal fun AppSettings.requireSettingsCapacity(): AppSettings = apply {
    require(recommendationProfiles.size <= MAX_PERSISTED_RECOMMENDATION_PROFILES) {
        "You can keep up to $MAX_PERSISTED_RECOMMENDATION_PROFILES profiles. Remove one before adding or restoring more."
    }
    require(favoriteTagsByProfile.values.all { it.size <= MAX_PERSISTED_FAVORITE_TAGS_PER_PROFILE }) {
        "A profile can keep up to $MAX_PERSISTED_FAVORITE_TAGS_PER_PROFILE saved tags. Remove some before adding more."
    }
    require((forYouBlacklistByProfile.values + hiddenCreatorsByProfile.values).all { it.size <= MAX_PERSISTED_BLACKLIST_ENTRIES_PER_PROFILE }) {
        "A profile can hide up to $MAX_PERSISTED_BLACKLIST_ENTRIES_PER_PROFILE recommendations. Remove some before adding more."
    }
}

internal fun AppSettings.withinSettingsCapacity(): AppSettings = copy(
    recommendationProfiles = recommendationProfiles.take(MAX_PERSISTED_RECOMMENDATION_PROFILES),
    favoriteTagsByProfile = favoriteTagsByProfile.mapValues { (_, tags) -> tags.take(MAX_PERSISTED_FAVORITE_TAGS_PER_PROFILE) },
    forYouBlacklistByProfile = forYouBlacklistByProfile.mapValues { (_, hidden) -> hidden.take(MAX_PERSISTED_BLACKLIST_ENTRIES_PER_PROFILE) },
    hiddenCreatorsByProfile = hiddenCreatorsByProfile.mapValues { (_, hidden) -> hidden.take(MAX_PERSISTED_BLACKLIST_ENTRIES_PER_PROFILE) },
    followedCreators = followedCreators.take(MAX_FOLLOWED_CREATORS),
)

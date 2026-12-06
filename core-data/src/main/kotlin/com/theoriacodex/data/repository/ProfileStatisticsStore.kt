package com.theoriacodex.data.repository

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ProfileStatisticsStoreRecord(
    @SerialName("years") val years: Map<String, StatisticsStoreRecord> = emptyMap(),
    @SerialName("lifetimeWatchedByTag") val lifetimeWatchedByTag: List<StatisticsTagCountRecord> = emptyList(),
    @SerialName("lifetimeWatchedTagFloors") val lifetimeWatchedTagFloors: Map<String, Long> = emptyMap(),
    @SerialName("undatedLegacyYears") val undatedLegacyYears: List<String>? = null,
) {
    fun validate(profileId: String) {
        require(profileId.isNotBlank()) { "Statistics profile must have an id" }
        StatisticsStoreRecord(watchedByTag = lifetimeWatchedByTag, watchedTagFloors = lifetimeWatchedTagFloors).validateStrict()
        undatedLegacyYears.orEmpty().forEach(::parseStatisticsYear)
        years.validateStatisticsYears()
    }

    fun toDomain(profileId: String): ProfileStatisticsSnapshot {
        require(profileId.isNotBlank()) { "Statistics profile must have an id" }
        val tags = StatisticsStoreRecord(watchedByTag = lifetimeWatchedByTag, watchedTagFloors = lifetimeWatchedTagFloors)
            .also(StatisticsStoreRecord::validateStrict).toDomain()
        val undated = undatedLegacyYears.orEmpty().map(::parseStatisticsYear).toSet()
        val decodedYears = years.decodeStatisticsYears().mapValues { (year, statistics) ->
            statistics.copy(hasUndatedLegacyActivity = year in undated)
        }
        return profileSnapshotFromYears(profileId, decodedYears, tags)
    }

    companion object {
        fun fromDomain(snapshot: ProfileStatisticsSnapshot): ProfileStatisticsStoreRecord {
            val tags = StatisticsStoreRecord.fromDomain(
                LifetimeStatistics(watchedByTag = snapshot.lifetime.watchedByTag, watchedTagFloors = snapshot.lifetime.watchedTagFloors),
            )
            return ProfileStatisticsStoreRecord(
                years = snapshot.years.encodeStatisticsYears(),
                lifetimeWatchedByTag = tags.watchedByTag,
                lifetimeWatchedTagFloors = tags.watchedTagFloors.orEmpty(),
                undatedLegacyYears = snapshot.years.encodeUndatedLegacyYears(),
            )
        }
    }
}

@Serializable
internal data class StatisticsDataStoreFile(
    @SerialName("schemaVersion")
    val schemaVersion: Int = STATISTICS_DATASTORE_SCHEMA_VERSION,
    @SerialName("statistics")
    val statistics: StatisticsStoreRecord? = null,
    @SerialName("profiles")
    val profiles: Map<String, ProfileStatisticsStoreRecord>? = null,
) {
    fun toDomain(): Map<String, ProfileStatisticsSnapshot> =
        profiles?.mapValues { (profileId, record) -> record.toDomain(profileId) }
            ?: migrateLegacyStatistics((statistics ?: StatisticsStoreRecord()).also(StatisticsStoreRecord::validate).toDomain())

    fun validate() {
        profiles?.forEach { (profileId, record) -> record.validate(profileId) }
            ?: (statistics ?: StatisticsStoreRecord()).validate()
    }

    companion object {
        fun fromDomain(profiles: Map<String, ProfileStatisticsSnapshot>) = StatisticsDataStoreFile(
            profiles = profiles.toSortedMap().entries.associate { (profileId, snapshot) ->
                profileId to ProfileStatisticsStoreRecord.fromDomain(snapshot)
            },
        )
    }
}

private fun Map<String, StatisticsStoreRecord>.validateStatisticsYears() {
    entries.forEach { (key, record) ->
        val year = parseStatisticsYear(key)
        record.validateStrict()
        require(record.history.keys.all { parseHistoryDay(it).year == year }) { "Statistics year holds a day from another year" }
        require(record.toDomain().searchedOn.values.all { it.year == year }) { "Statistics year holds a search from another year" }
    }
}

internal fun Map<String, StatisticsStoreRecord>.decodeStatisticsYears(): Map<Int, LifetimeStatistics> =
    entries.associate { (key, record) ->
        val year = parseStatisticsYear(key)
        record.validateStrict()
        val statistics = record.toDomain()
        require(statistics.history.keys.all { it.year == year }) { "Statistics year holds a day from another year" }
        require(statistics.searchedOn.values.all { it.year == year }) { "Statistics year holds a search from another year" }
        year to statistics
    }

internal fun Map<Int, YearlyStatistics>.encodeStatisticsYears(): Map<String, StatisticsStoreRecord> =
    toSortedMap().entries.associate { (year, yearly) -> year.toString() to StatisticsStoreRecord.fromDomain(yearly.statistics) }

internal fun Map<Int, YearlyStatistics>.encodeUndatedLegacyYears(): List<String>? =
    entries.filter { (_, yearly) -> yearly.statistics.hasUndatedLegacyActivity }
        .map { (year, _) -> year.toString() }
        .sorted()
        .takeIf(List<String>::isNotEmpty)

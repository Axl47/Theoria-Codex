package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.MemoryStateCell
import java.time.Clock

class InMemoryStatisticsRepository(
    initial: Map<String, ProfileStatisticsSnapshot> = emptyMap(),
    clock: Clock = Clock.systemDefaultZone(),
    writeGuard: ProfileLibraryWriteGuard? = null,
) : StatisticsRepository by CellStatisticsRepository(MemoryStateCell(initial), clock, writeGuard)

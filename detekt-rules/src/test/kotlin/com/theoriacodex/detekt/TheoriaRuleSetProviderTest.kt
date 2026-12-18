package com.theoriacodex.detekt

import dev.detekt.api.Config
import org.junit.Assert.assertEquals
import org.junit.Test

class TheoriaRuleSetProviderTest {
    @Test
    fun `the Theoria rule set runs every Theoria rule once (ADR 0002, 0032, 0033, 0316)`() {
        val rules = TheoriaRuleSetProvider().instance().rules.values.map { it(Config.empty) }

        assertEquals(
            listOf(
                CancellationCatchRule::class,
                CancellationRethrownFirstRule::class,
                GenericCatchInSuspendFunRule::class,
                NoNonNullAssertionRule::class,
                StoredJsonUsesDurableJsonRule::class,
                DefaultedCoroutineScopeRule::class,
                OffMainNoteRule::class,
                PlatformFreeImportRule::class,
                OnDeviceImageImportRule::class,
                WindowClipboardImportRule::class,
                ResolvedForDetektRule::class,
            ).associateWith { 1 },
            rules.groupingBy { it::class }.eachCount(),
        )
    }
}

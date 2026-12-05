package com.theoriacodex.app.triage

import com.theoriacodex.app.codex.SaveSuggestion
import com.theoriacodex.app.codex.SaveTarget
import com.theoriacodex.app.codex.saveMenuTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TriageDragReleasePolicyTest {
    private val saveTargets = saveMenuTargets(listOf(SaveSuggestion("codex-1", "Skies", emptyList()), SaveSuggestion("codex-2", "Seas", emptyList()))) { it }

    @Test fun `a release picks the hovered target, else the default once committed, else nothing (ADR 0122)`() {
        val (skies, seas, new) = saveTargets
        val isCodex = { target: SaveTarget -> target is SaveTarget.Codex }
        assertEquals(seas, releasePick(seas, null, saveTargets, committed = true, isDefault = isCodex))
        assertEquals(new, releasePick(new, null, saveTargets, committed = false, isDefault = isCodex))
        assertEquals(skies, releasePick(null, null, saveTargets, committed = true, isDefault = isCodex))
        assertNull(releasePick(null, null, saveTargets, committed = false, isDefault = isCodex))
        assertNull(releasePick(null, null, saveTargets.drop(2), committed = true, isDefault = isCodex))
    }

    @Test fun `a committed release keeps the last armed target on the card, falling back to the default when it is gone (ADR 0122)`() {
        val (skies, seas, new) = saveTargets
        val isCodex = { target: SaveTarget -> target is SaveTarget.Codex }
        assertEquals(seas, releasePick(null, seas, saveTargets, committed = true, isDefault = isCodex))
        assertEquals(new, releasePick(new, seas, saveTargets, committed = true, isDefault = isCodex))
        assertNull(releasePick(null, seas, saveTargets, committed = false, isDefault = isCodex))
        assertEquals(skies, releasePick(null, seas, listOf(skies, new), committed = true, isDefault = isCodex))
    }
}

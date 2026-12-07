package com.theoriacodex.app.ui.routes

import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartCodexViewerTest {
    private fun codexContext(id: String) = ViewerLaunchContext("codex:$id", 0, ViewerStreamSource.CODEX, 0)

    @Test fun `the Viewer opened from a Smart Codex offers no Remove from Codex (ADR 0257)`() {
        assertNull(codexContext(ProfileLibraryIds.smartCodex(DEFAULT_MAIN_PROFILE_ID, "rule")).removableCodexId())
        assertEquals("hand", codexContext("hand").removableCodexId())
    }
}

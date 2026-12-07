package com.theoriacodex.app.settings

import com.theoriacodex.app.vision.ModelFailure
import com.theoriacodex.app.vision.ModelState
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.VisionProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureTagsProgressTest {
    @Test
    fun `videos tagged from their preview count as tagged while their frames wait (ADR 0094)`() {
        assertEquals(
            LibraryProgress("765 of 765 Library posts tagged", "687 videos waiting on their frames", "Finishes while the phone is charging and idle on Wi-Fi"),
            libraryProgress(VisionProgress(tagged = 765, awaitingFrames = 687, total = 765)),
        )
        assertEquals(
            LibraryProgress("765 of 768 Library posts tagged", null, "Finishes while the phone is charging on Wi-Fi"),
            libraryProgress(VisionProgress(tagged = 765, awaitingFrames = 0, total = 768)),
        )
        assertEquals(
            LibraryProgress("10 of 11 Library posts tagged", "1 video waiting on its frames", "Finishes while the phone is charging and idle on Wi-Fi"),
            libraryProgress(VisionProgress(tagged = 10, awaitingFrames = 1, total = 11)),
        )
        assertEquals(LibraryProgress("768 of 768 Library posts tagged", null, null), libraryProgress(VisionProgress(tagged = 768, awaitingFrames = 0, total = 768)))
        assertNull(libraryProgress(VisionProgress(tagged = 0, awaitingFrames = 0, total = 0)))
    }

    @Test
    fun `posts without a readable picture leave the description count, and a finished index shows no charging line`() {
        assertEquals(
            LibraryProgress("40 of 98 Library posts searchable", null, "Finishes while the phone is charging on Wi-Fi"),
            descriptionProgress(DescriptionProgress(searchable = 40, unanalysable = 2, total = 100)),
        )
        assertEquals(LibraryProgress("98 of 98 Library posts searchable", null, null), descriptionProgress(DescriptionProgress(98, 2, 100)))
        assertNull(descriptionProgress(DescriptionProgress(0, 3, 3)))
    }

    @Test
    fun `the Picture tags entry reads On while either model is installed and stays Off while one is unpublished`() {
        assertEquals("On", modelsSummary(ModelState.Absent, ModelState.Ready))
        assertEquals("Off", modelsSummary(ModelState.Absent, ModelState.Failed(ModelFailure.MISSING)))
        assertEquals("Downloading 50%", modelsSummary(ModelState.Ready, ModelState.Downloading(5, 10)))
        assertEquals("Download failed", modelsSummary(ModelState.Failed(ModelFailure.NETWORK), ModelState.Absent))
    }
}

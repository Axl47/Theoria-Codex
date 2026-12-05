package com.theoriacodex.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomNavigationSizingTest {
    @Test
    fun `three button navigation preserves gesture navigation control height`() {
        val gesture = calculateBottomNavigationSizing(
            windowHeightDp = 800f,
            bottomSystemInsetDp = 24f,
        )
        val threeButton = calculateBottomNavigationSizing(
            windowHeightDp = 800f,
            bottomSystemInsetDp = 48f,
        )

        assertEquals(
            gesture.totalHeightDp - 24f,
            threeButton.totalHeightDp - 48f,
            0.001f,
        )
        assertEquals(gesture.iconSizeDp, threeButton.iconSizeDp)
    }

    @Test
    fun `base navbar and icon sizes remain clamped across window heights`() {
        val compact = calculateBottomNavigationSizing(windowHeightDp = 500f, bottomSystemInsetDp = 24f)
        val tall = calculateBottomNavigationSizing(windowHeightDp = 1_200f, bottomSystemInsetDp = 24f)

        assertEquals(compact, calculateBottomNavigationSizing(windowHeightDp = 300f, bottomSystemInsetDp = 24f))
        assertEquals(tall, calculateBottomNavigationSizing(windowHeightDp = 2_000f, bottomSystemInsetDp = 24f))
        assertTrue(compact.totalHeightDp <= tall.totalHeightDp)
        assertTrue(compact.iconSizeDp <= tall.iconSizeDp)
    }
}

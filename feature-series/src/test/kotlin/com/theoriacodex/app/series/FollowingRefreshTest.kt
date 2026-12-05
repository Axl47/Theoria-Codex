package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.data.repository.CheckProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FollowingRefreshTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theCheckingPillShowsHowManySeriesAreCheckedWithAMatchingBar() {
        compose.setContent { MaterialTheme { RefreshStatusPill(RefreshStatus.Checking(CheckProgress(12, 40))) } }

        compose.onNodeWithText("12 of 40 series checked").assertIsDisplayed()
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.3f, 0f..1f))).assertIsDisplayed()
    }
}

package fr.heinisch.birthdayadapter.ui

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class MissingAppTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Make startActivity() throw ActivityNotFoundException when nothing resolves the intent
        shadowOf(context as Application).checkActivities(true)
    }

    @Test
    fun testOpeningCalendarWithoutCalendarAppShowsMessage() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = true,
                    isTipDismissed = true,
                    isOneMonthPassed = false,
                    syncSummary = "Synced",
                    isFullVersion = false,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.pref_calendar_open))
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(context.getString(R.string.no_app_found), ShadowToast.getTextOfLatestToast())
    }
}

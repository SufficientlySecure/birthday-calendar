package fr.heinisch.birthdayadapter.ui

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.BuildConfig
import fr.heinisch.birthdayadapter.util.VersionHelper
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HelpScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun fullOnlyHelpContentAppearsImmediatelyAfterPurchase() {
        // In the full flavor the content is always unlocked, so there is nothing to switch.
        assumeFalse(BuildConfig.FULL_VERSION)
        VersionHelper.setFullVersionUnlocked(context, false)

        composeTestRule.setContent {
            BirthdayAdapterTheme {
                HelpScreen()
            }
        }

        val fullOnlyText = "The synchronization isn't working!"
        composeTestRule.onNodeWithText(fullOnlyText, substring = true).assertDoesNotExist()

        VersionHelper.setFullVersionUnlocked(context, true)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(fullOnlyText, substring = true).assertExists()
    }
}

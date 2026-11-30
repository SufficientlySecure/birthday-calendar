package fr.heinisch.birthdayadapter.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CardVisibilityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().apply()
    }

    // --- 1. Beyond Birthdays Card (CustomEventsInfoCard) 30-Day Rule ---

    @Test
    fun testCustomEventsInfoCard_notShown_whenInstalledLessThan30DaysAgo() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = false, // < 30 days since installation
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val cardTitle = context.getString(R.string.card_custom_events_title)
        composeTestRule.onNodeWithText(cardTitle).assertDoesNotExist()
    }

    @Test
    fun testCustomEventsInfoCard_shown_whenInstalledMoreThan30DaysAgo() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = true, // >= 30 days since installation
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val cardTitle = context.getString(R.string.card_custom_events_title)
        composeTestRule.onNodeWithText(cardTitle).assertIsDisplayed()
    }

    // --- 2. Beyond Birthdays Card vs Birthdays / Custom Date Conditions in Contacts ---

    @Test
    fun testCustomEventsInfoCard_notShown_whenNoContactsEventsFound() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = false, // No birthdays / contact events exist
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val beyondBirthdaysTitle = context.getString(R.string.card_custom_events_title)
        val noBirthdaysTitle = context.getString(R.string.card_no_contacts_data_title)

        composeTestRule.onNodeWithText(beyondBirthdaysTitle).assertDoesNotExist()
        composeTestRule.onNodeWithText(noBirthdaysTitle).assertIsDisplayed()
    }

    @Test
    fun testCustomEventsInfoCard_notShown_whenUserAlreadyHasCustomEventsInContacts() {
        // When the user ALREADY uses non-birthday events (anniversary, custom type, etc.) in their contacts,
        // the "Beyond Birthdays" card is not shown (regardless of Birthday Adapter settings).
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = true, // User ALREADY has custom/non-birthday events in Contacts
                    isTipDismissed = false,
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val cardTitle = context.getString(R.string.card_custom_events_title)
        composeTestRule.onNodeWithText(cardTitle).assertDoesNotExist()
    }

    @Test
    fun testCustomEventsInfoCard_notShown_afterDismissedByUser() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = false,
                    isTipDismissed = true, // User manually dismissed tip
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val cardTitle = context.getString(R.string.card_custom_events_title)
        composeTestRule.onNodeWithText(cardTitle).assertDoesNotExist()
    }

    @Test
    fun testCustomEventsInfoCard_dismissClick_invokesOnDismissTip() {
        var dismissClicked = false

        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true,
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = { dismissClicked = true }
                )
            }
        }

        val cardTitle = context.getString(R.string.card_custom_events_title)
        val dismissDesc = context.getString(R.string.dismiss)

        composeTestRule.onNodeWithText(cardTitle).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(dismissDesc).performClick()

        assertTrue("onDismissTip callback should be triggered on dismiss icon click", dismissClicked)
    }

    // --- 3. No Contacts Events Card (NoContactsEventsCard) ---

    @Test
    fun testNoContactsEventsCard_shown_whenNoContactsExist() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = false, // zero contacts found
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val noBirthdaysTitle = context.getString(R.string.card_no_contacts_data_title)
        composeTestRule.onNodeWithText(noBirthdaysTitle).assertIsDisplayed()
    }

    @Test
    fun testNoContactsEventsCard_notShown_whenContactsExist() {
        composeTestRule.setContent {
            MaterialTheme {
                BasePreferenceScreenContent(
                    isEnabled = true,
                    hasReadContactsPermission = true,
                    hasContactsEvents = true, // contacts exist
                    hasCustomContactsEvents = false,
                    isTipDismissed = false,
                    isOneMonthPassed = true,
                    syncSummary = "Synced",
                    isFullVersion = true,
                    isIgnoringBattery = true,
                    isAutoRevokeWhitelisted = true,
                    onEnableChange = {},
                    onForceSync = {},
                    onDismissTip = {}
                )
            }
        }

        val noBirthdaysTitle = context.getString(R.string.card_no_contacts_data_title)
        composeTestRule.onNodeWithText(noBirthdaysTitle).assertDoesNotExist()
    }

    // --- 4. Link Verification Card (LinkVerificationCard) Conditional Visibility ---

    @Test
    fun testLinkVerificationCard_conditionalVisibility() {
        var isDomainLinked by mutableStateOf(value = false)
        var isLinkVerificationDismissed by mutableStateOf(value = false)

        composeTestRule.setContent {
            MaterialTheme {
                if (!isDomainLinked && !isLinkVerificationDismissed) {
                    LinkVerificationCard(
                        onOpenSettings = {},
                        onDismiss = {
                            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
                            prefs.edit().putBoolean("dismissed_link_verification", true).apply()
                            isLinkVerificationDismissed = true
                        }
                    )
                }
            }
        }

        val cardTitle = context.getString(R.string.card_link_verification_title)
        val dismissDesc = context.getString(R.string.dismiss)

        // 1. Shown when not linked and not dismissed
        composeTestRule.onNodeWithText(cardTitle).assertIsDisplayed()

        // 2. Click dismiss
        composeTestRule.onNodeWithContentDescription(dismissDesc).performClick()

        // 3. Card disappears and preference is saved
        composeTestRule.onNodeWithText(cardTitle).assertDoesNotExist()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        assertTrue(prefs.getBoolean("dismissed_link_verification", false))
    }

    @Test
    fun testLinkVerificationCard_notShown_whenDomainIsLinked() {
        var isDomainLinked by mutableStateOf(value = true)
        var isLinkVerificationDismissed by mutableStateOf(value = false)

        composeTestRule.setContent {
            MaterialTheme {
                if (!isDomainLinked && !isLinkVerificationDismissed) {
                    LinkVerificationCard(
                        onOpenSettings = {},
                        onDismiss = { isLinkVerificationDismissed = true }
                    )
                }
            }
        }

        val cardTitle = context.getString(R.string.card_link_verification_title)
        composeTestRule.onNodeWithText(cardTitle).assertDoesNotExist()
    }
}

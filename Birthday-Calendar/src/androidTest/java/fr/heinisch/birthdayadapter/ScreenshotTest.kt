package fr.heinisch.birthdayadapter

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.heinisch.birthdayadapter.ui.BaseActivity
import java.util.Locale
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tools.fastlane.screengrab.Screengrab

@RunWith(AndroidJUnit4::class)
class ScreenshotTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val testLocaleTag: String
        get() = InstrumentationRegistry.getArguments().getString("testLocale") ?: "en-US"

    @Test
    fun testTakeScreenshots() {
        prepareAppState()
        Screengrab.setLocale(testLocaleTag)
        setLightMode()

        val scenario = ActivityScenario.launch(BaseActivity::class.java)
        try {
            applyTestLocale(scenario)
            resetEventTitlePreferences()

            // Screenshot 01: Main Screen
            waitForTab(R.string.tab_main)
            Thread.sleep(1200)
            Screengrab.screenshot("01")

            // Screenshot 02: Preferences scrolled to the full list of event labels
            clickTab(R.string.tab_preferences)
            scrollSection(
                R.string.pref_title_birthday_without_age,
                desiredTop = { containerTop, containerHeight, _ ->
                    containerTop + containerHeight * 0.015f
                },
            )
            Thread.sleep(800)
            Screengrab.screenshot("02")

            // Screenshot 04: Accounts Filter (account rows are overlaid by the generator)
            clickTab(R.string.tab_accounts)
            Thread.sleep(800)
            Screengrab.screenshot("04")

            // Screenshot 05: Preferences scrolled to the reminders section
            clickTab(R.string.tab_preferences)
            scrollSection(
                R.string.pref_reminders,
                desiredTop = { containerTop, containerHeight, _ ->
                    containerTop + containerHeight * 0.02f
                },
            )
            Thread.sleep(800)
            Screengrab.screenshot("05")

            // Screenshot 06: Customized "Birthday with age" label dialog
            scrollSection(
                R.string.pref_title,
                desiredTop = { containerTop, containerHeight, _ ->
                    containerTop + containerHeight * 0.04f
                },
            )
            clickListItem(R.string.pref_title_birthday_with_age)
            waitForNode(hasSetTextAction())
            composeTestRule.onNode(hasSetTextAction())
                .performTextReplacement(customBirthdayAgeTitle())
            composeTestRule.waitForIdle()
            Espresso.closeSoftKeyboard()
            composeTestRule.waitForIdle()
            Thread.sleep(400)
            Screengrab.screenshot("06")
            // Cancel so the edited title is not persisted to other screenshots.
            clickDialogButton(android.R.string.cancel)

            // Screenshot 07: Preferences scrolled to the Milestone / Jubilee section
            clickTab(R.string.tab_preferences)
            scrollSection(
                R.string.pref_jubilee_enable_title,
                desiredTop = { containerTop, containerHeight, screenHeight ->
                    // boundsInRoot is relative to the fragment ComposeView, which
                    // starts below the header + tab bar. The focus card starts at
                    // ~0.4533 of the screen; the title row sits ~0.025 below its
                    // top divider. Convert that full-screen Y into fragment-root
                    // coordinates so longer localized text below does not leave
                    // the card at a different scroll position.
                    val contentTopOnScreen = screenHeight - containerHeight
                    screenHeight * 0.4783f - contentTopOnScreen + containerTop
                },
            )
            Thread.sleep(800)
            Screengrab.screenshot("07")

            // Screenshot 08: Main Screen, in dark mode
            switchToDarkMode(scenario)
            clickTab(R.string.tab_main)
            Thread.sleep(1200)
            Screengrab.screenshot("08")
        } finally {
            scenario.close()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
        }
    }

    private fun string(resId: Int): String {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(testLocaleTag))
        return context.createConfigurationContext(configuration).getString(resId)
    }

    private fun runShellCommand(command: String) {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private fun prepareAppState() {
        // Make the screenshot run deterministic on a fresh emulator: grant the
        // permissions needed to enter BaseActivity and expose the preference
        // sections shown in screenshots 04 and 07.
        val packageName = context.packageName
        listOf(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        ).forEach { permission ->
            runCatching {
                runShellCommand("pm grant $packageName $permission")
            }
        }

        // Avoid the Gboard "Write in text fields" floating toolbar and the
        // soft keyboard leaking into screenshot 06.
        runCatching {
            runShellCommand("settings put secure stylus_handwriting_enabled 0")
            runShellCommand("settings put secure show_ime_with_hard_keyboard 0")
        }

        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("has_seen_onboarding", true)
            .putBoolean(context.getString(R.string.pref_title_enable_key), true)
            .putBoolean(context.getString(R.string.pref_jubilee_enable_key), true)
            .putBoolean(context.getString(R.string.pref_name_format_key), false)
            .apply()
    }

    private fun resetEventTitlePreferences() {
        // PreferenceManager stores XML defaults once in the first-launch locale.
        // Reset all sample templates so each screenshot locale shows its own
        // localized default labels (Geburtstag, anniversaire, ...).
        val defaults = listOf(
            R.string.pref_title_birthday_without_age_key to R.string.event_title_birthday_without_age,
            R.string.pref_title_birthday_with_age_key to R.string.event_title_birthday_with_age,
            R.string.pref_title_anniversary_without_age_key to R.string.event_title_anniversary_without_age,
            R.string.pref_title_anniversary_with_age_key to R.string.event_title_anniversary_with_age,
            R.string.pref_title_other_without_age_key to R.string.event_title_other_without_age,
            R.string.pref_title_other_with_age_key to R.string.event_title_other_with_age,
            R.string.pref_title_custom_without_age_key to R.string.event_title_custom_without_age,
            R.string.pref_title_custom_with_age_key to R.string.event_title_custom_with_age,
        )
        val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
        defaults.forEach { (keyRes, valueRes) ->
            editor.putString(string(keyRes), string(valueRes))
        }
        editor.commit()
    }

    private fun setLightMode() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        }
    }

    private fun customBirthdayAgeTitle(): String {
        return screenshotString("screenshot_sample_birthday_with_age")
    }

    private fun screenshotString(name: String): String {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val resId = testContext.resources.getIdentifier(name, "string", testContext.packageName)
        if (resId == 0) {
            throw AssertionError("Missing screenshot string $name")
        }
        val configuration = Configuration(testContext.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(testLocaleTag))
        return testContext.createConfigurationContext(configuration).getString(resId)
    }

    private fun clickListItem(titleRes: Int) {
        val label = string(titleRes)
        val matcher = hasText(label) and hasClickAction()
        waitForNode(matcher)

        val item = composeTestRule.onAllNodes(matcher).onFirst()
        runCatching { item.performScrollTo() }
        composeTestRule.waitForIdle()
        item.performClick()
        composeTestRule.waitForIdle()
        Thread.sleep(300)
    }

    private fun clickDialogButton(buttonRes: Int) {
        val label = string(buttonRes)
        val matcher = hasText(label) and hasClickAction()
        waitForNode(matcher)
        composeTestRule.onAllNodes(matcher).onFirst().performClick()
        composeTestRule.waitForIdle()
        Thread.sleep(300)
    }

    private fun applyTestLocale(scenario: ActivityScenario<BaseActivity>) {
        val targetLocale = Locale.forLanguageTag(testLocaleTag)
        var localized = false

        scenario.onActivity { activity ->
            val locale = activity.resources.configuration.locales[0]
            localized = locale.language == targetLocale.language &&
                locale.country == targetLocale.country
        }

        if (!localized) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags(testLocaleTag)
                )
            }

            // AppCompat recreates the activity for the new application locale.
            val deadline = System.currentTimeMillis() + 12_000
            while (System.currentTimeMillis() < deadline) {
                runCatching {
                    scenario.onActivity { activity ->
                        val locale = activity.resources.configuration.locales[0]
                        localized = locale.language == targetLocale.language &&
                            locale.country == targetLocale.country
                    }
                }
                if (localized) break
                Thread.sleep(100)
            }
        }
        if (!localized) {
            throw AssertionError("Could not apply screenshot locale $testLocaleTag")
        }
        composeTestRule.waitForIdle()
        Thread.sleep(300)
    }

    private fun switchToDarkMode(scenario: ActivityScenario<BaseActivity>) {
        var oldActivity: Activity? = null
        scenario.onActivity { oldActivity = it }

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        }

        // AppCompat recreates the activity for the new night mode.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            var currentActivity: Activity? = null
            runCatching {
                scenario.onActivity { currentActivity = it }
            }
            if (currentActivity != null && currentActivity !== oldActivity) {
                break
            }
            Thread.sleep(100)
        }
        composeTestRule.waitForIdle()
        Thread.sleep(500)
    }

    private fun waitForNode(matcher: SemanticsMatcher, timeoutMillis: Long = 10_000L) {
        composeTestRule.waitUntil(timeoutMillis) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTab(tabRes: Int) {
        waitForNode(hasText(string(tabRes)) and hasClickAction())
    }

    private fun clickTab(tabRes: Int) {
        val label = string(tabRes)
        val matcher = hasText(label) and hasClickAction()
        waitForNode(matcher)

        val tab = composeTestRule.onAllNodes(matcher).onFirst()
        runCatching { tab.performScrollTo() }
        composeTestRule.waitForIdle()
        tab.performClick()

        composeTestRule.waitUntil(5_000L) {
            composeTestRule.onAllNodes(hasText(label) and isSelected())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.waitForIdle()
        Thread.sleep(500)
    }

    private fun scrollSection(
        titleRes: Int,
        desiredTop: (containerTop: Float, containerHeight: Float, screenHeight: Float) -> Float,
    ) {
        val text = string(titleRes)
        waitForNode(hasText(text))

        val target = composeTestRule.onAllNodesWithText(text).onFirst()
        target.performScrollTo()
        composeTestRule.waitForIdle()

        val container = composeTestRule.onAllNodes(
            hasScrollAction() and hasAnyDescendant(hasText(text))
        ).onFirst()
        val containerBounds = container.fetchSemanticsNode().boundsInRoot
        val screenHeight = context.resources.displayMetrics.heightPixels.toFloat()
        val targetTop = desiredTop(
            containerBounds.top,
            containerBounds.height,
            screenHeight,
        )
        val currentTop = target.fetchSemanticsNode().boundsInRoot.top
        val delta = currentTop - targetTop

        if (abs(delta) > 1f) {
            container.performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, delta)
            }
            composeTestRule.waitForIdle()
        }
        Thread.sleep(300)
    }
}

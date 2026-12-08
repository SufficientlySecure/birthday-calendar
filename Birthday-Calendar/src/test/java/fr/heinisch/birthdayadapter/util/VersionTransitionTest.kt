package fr.heinisch.birthdayadapter.util

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VersionTransitionTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Reset full version unlocked state before each test
        VersionHelper.setFullVersionUnlocked(context, false)
    }

    @Test
    fun testInitialStateIsLockedInFreeFlavor() {
        // Assuming free flavor context in test (BuildConfig.FULL_VERSION is false for free variant)
        if (!fr.heinisch.birthdayadapter.BuildConfig.FULL_VERSION) {
            assertFalse(VersionHelper.isFullVersionUnlocked(context))
        } else {
            assertTrue(VersionHelper.isFullVersionUnlocked(context))
        }
    }

    @Test
    fun testTransitionFromFreeToFullVersionSmoothlyUpdatesState() {
        if (!fr.heinisch.birthdayadapter.BuildConfig.FULL_VERSION) {
            // Initially false
            assertFalse(VersionHelper.isFullVersionUnlocked(context))

            // Simulate purchase unlock
            VersionHelper.setFullVersionUnlocked(context, true)

            // Now should be true immediately without errors or toasts
            assertTrue(VersionHelper.isFullVersionUnlocked(context))

            // Verify SharedPreferences directly
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            assertTrue(prefs.getBoolean(VersionHelper.PREF_FULL_VERSION_PURCHASED, false))

            // Simulate toggling back or resetting
            VersionHelper.setFullVersionUnlocked(context, false)
            assertFalse(VersionHelper.isFullVersionUnlocked(context))
        } else {
            // In full flavor build, always true
            assertTrue(VersionHelper.isFullVersionUnlocked(context))
        }
    }

    @Test
    fun testUnlockFullVersionTriggersFeatureAvailabilityWithoutExceptions() {
        // Unlock full version
        VersionHelper.setFullVersionUnlocked(context, true)
        assertTrue(VersionHelper.isFullVersionUnlocked(context))

        // Access preferences or features that require full version to ensure no IllegalStateException or error toasts occur
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        assertNotNull(prefs)

        // Verify that premium settings helpers / reminder helpers can be queried safely
        val reminderMinutes = PreferencesHelper.getAllReminderMinutes(context)
        assertNotNull(reminderMinutes)
    }
}

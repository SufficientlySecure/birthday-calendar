package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OnboardingTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as android.app.Application
        shadowOf(app).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
    }

    @Test
    fun testPermissionsGrantedCheck() {
        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()

        val shadowApp = shadowOf(context as android.app.Application)
        shadowApp.denyPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        assertFalse(activity.areAllPermissionsGranted())

        shadowApp.grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        assertTrue(activity.areAllPermissionsGranted())
    }

    @Test
    fun testActivateAdapterAndSyncOnCompletion() {
        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()

        // Activate adapter (simulating final onboarding step when permissions are granted)
        activity.activateAdapterIfNeeded()
        Thread.sleep(300)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        assertTrue(prefs.getBoolean(context.getString(R.string.pref_enabled_key), false))

        val accountHelper = AccountHelper(context)
        assertTrue(accountHelper.isAccountActivated())
    }

    @Test
    fun testFinishOnboardingSetsPreference() {
        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()
        activity.finishOnboarding()

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        assertTrue(prefs.getBoolean("has_seen_onboarding", false))
    }
}

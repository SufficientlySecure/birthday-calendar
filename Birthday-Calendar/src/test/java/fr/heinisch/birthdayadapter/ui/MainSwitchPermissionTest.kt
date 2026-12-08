package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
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
class MainSwitchPermissionTest {

    private lateinit var context: Context
    private lateinit var accountHelper: AccountHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        accountHelper = AccountHelper(context)
    }

    @Test
    fun testMainSwitchIsOffWhenAppStartedWithoutPermissions() {
        val app = context as android.app.Application
        shadowOf(app).denyPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        // Mark onboarding as seen so BaseActivity doesn't redirect to OnboardingActivity
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean("has_seen_onboarding", true).apply()

        // Verify that accountHelper reports not active
        assertFalse("Account must not be active when permissions are missing", accountHelper.isAccountActivated())

        // Build and launch BaseActivity
        Robolectric.buildActivity(BaseActivity::class.java).setup()

        val isEnabledPref = prefs.getBoolean(context.getString(R.string.pref_enabled_key), false)
        assertFalse("Main switch / preference must be OFF when permissions are missing", isEnabledPref)
        assertFalse("AccountHelper must report account not activated when permissions are missing", accountHelper.isAccountActivated())
    }

    @Test
    fun testMainSwitchTurnsOffWhenPermissionsAreRevoked() {
        val app = context as android.app.Application
        shadowOf(app).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean("has_seen_onboarding", true).apply()

        // Activate account when permissions are granted
        accountHelper.addAccountAndSync()
        prefs.edit().putBoolean(context.getString(R.string.pref_enabled_key), true).apply()

        assertTrue("Account should be activated when permissions are granted", accountHelper.isAccountActivated())

        // Now revoke permissions (e.g., READ_CONTACTS or READ_CALENDAR)
        shadowOf(app).denyPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR
        )

        // Verify accountHelper immediately evaluates to inactive due to missing permissions
        assertFalse("AccountHelper should report inactive after permissions are revoked", accountHelper.isAccountActivated())

        // Launch activity or trigger onResume
        Robolectric.buildActivity(BaseActivity::class.java).create().start().resume()
        val isEnabledPref = prefs.getBoolean(context.getString(R.string.pref_enabled_key), false)
        assertFalse("Main switch preference must be updated to OFF after permissions are revoked", isEnabledPref)
    }
}

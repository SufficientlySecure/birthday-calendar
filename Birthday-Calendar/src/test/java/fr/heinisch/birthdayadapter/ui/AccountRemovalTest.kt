package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.accounts.Account
import android.app.Application
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import fr.heinisch.birthdayadapter.util.AccountRemovalMarker
import java.util.concurrent.Executors
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AccountRemovalTest {

    private lateinit var context: Context
    private lateinit var accountHelper: AccountHelper
    private lateinit var birthdayAdapterProvider: BirthdayAdapterProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        try {
            WorkManager.initialize(
                context,
                Configuration.Builder().setExecutor(Executors.newSingleThreadExecutor()).build()
            )
        } catch (_: IllegalStateException) {
            // Already initialized
        }
        birthdayAdapterProvider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
        Robolectric.buildContentProvider(TestCalendarProvider::class.java)
            .create(android.provider.CalendarContract.AUTHORITY)

        AccountRemovalMarker.clear(context)
        accountHelper = AccountHelper(context)

        // Onboarding done and adapter enabled, but the account does not exist
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("has_seen_onboarding", true)
            .putBoolean(context.getString(R.string.pref_enabled_key), true)
            .commit()
        assertFalse(accountHelper.isAccountActivated())
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    private fun waitFor(timeoutMs: Long = 3_000, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    @Test
    fun testAccountRemovedByUserIsNotRecreated() {
        AccountRemovalMarker.markRemoved(context)

        Robolectric.buildActivity(BaseActivity::class.java).setup()

        // Give a (wrong) background re-creation the chance to happen
        Thread.sleep(500)
        assertFalse(accountHelper.isAccountActivated())
        assertFalse(
            PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(context.getString(R.string.pref_enabled_key), true)
        )
        assertFalse(AccountRemovalMarker.wasRemoved(context))
    }

    @Test
    fun testRestoredPreferencesRecreateAccount() {
        // No removal marker: the enabled preference came from a backup restore
        Robolectric.buildActivity(BaseActivity::class.java).setup()

        assertTrue(waitFor { accountHelper.isAccountActivated() })
    }

    @Test
    fun testCreatingTheAccountClearsTheMarker() {
        AccountRemovalMarker.markRemoved(context)

        accountHelper.addAccountAndSync()

        assertFalse(AccountRemovalMarker.wasRemoved(context))
    }
}

package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AddAccountActivityTest {

    private lateinit var context: Context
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
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    @Test
    fun testLaunchWithoutAuthenticatorResponseDoesNothing() {
        val activity = Robolectric.buildActivity(AddAccountActivity::class.java).create().get()

        assertTrue(activity.isFinishing)
        Thread.sleep(300)
        assertFalse(AccountHelper(context).isAccountActivated())
    }

    @Test
    fun testLaunchFromAccountManagerAddsAccountInBackground() {
        val response = mockk<AccountAuthenticatorResponse>(relaxed = true)
        val intent = Intent(context, AddAccountActivity::class.java)
            .putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response)

        val activity = Robolectric.buildActivity(AddAccountActivity::class.java, intent).create().get()

        val deadline = System.currentTimeMillis() + 3_000
        while (!activity.isFinishing && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(activity.isFinishing)
        assertTrue(AccountHelper(context).isAccountActivated())
        verify { response.onRequestContinued() }
        verify { response.onResult(any()) }
    }
}

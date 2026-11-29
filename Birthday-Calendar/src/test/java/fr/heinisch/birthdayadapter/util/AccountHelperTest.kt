package fr.heinisch.birthdayadapter.util

import android.Manifest
import android.accounts.AccountManager
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.BuildConfig
import fr.heinisch.birthdayadapter.R
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AccountHelperTest {

    private lateinit var context: Context
    private lateinit var accountHelper: AccountHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        val config = Configuration.Builder()
            .setExecutor(Executors.newSingleThreadExecutor())
            .build()
        try {
            WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }

        val workManager = WorkManager.getInstance(context)
        workManager.cancelAllWork().result.get()
        workManager.pruneWork().result.get()

        VersionHelper.setFullVersionUnlocked(context, false)
        accountHelper = AccountHelper(context)
    }

    @Test
    fun testAddAccountAndSyncActivatesAccountAndEnqueuesSync() {
        assertFalse(accountHelper.isAccountActivated())

        val result = accountHelper.addAccountAndSync()
        assertNotNull(result)
        assertEquals(Constants.getAccountName(context), result?.getString(AccountManager.KEY_ACCOUNT_NAME))
        assertEquals(context.getString(R.string.account_type), result?.getString(AccountManager.KEY_ACCOUNT_TYPE))
        assertTrue(accountHelper.isAccountActivated())

        val diffWork = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, diffWork.size)

        // Calling addAccountAndSync again should not re-add the account
        val secondResult = accountHelper.addAccountAndSync()
        assertNull(secondResult)
        assertTrue(accountHelper.isAccountActivated())
    }

    @Test
    fun testDifferentialSyncSchedulesPeriodicWorkOnlyWhenFullVersionUnlocked() {
        if (!BuildConfig.FULL_VERSION) {
            accountHelper.differentialSync()

            val periodicFree = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork("periodic_sync")
                .get()
                .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            assertTrue("Free version must not schedule periodic_sync", periodicFree.isEmpty())
        }

        VersionHelper.setFullVersionUnlocked(context, true)
        accountHelper.differentialSync()

        val periodicFull = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("periodic_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, periodicFull.size)

        val diffWork = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, diffWork.size)
    }

    @Test
    fun testTriggerFullResyncEnqueuesFullResyncWork() {
        accountHelper.triggerFullResync()

        val fullResyncWork = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("full_resync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, fullResyncWork.size)
    }

    @Test
    fun testRemoveAccountDeactivatesAccountAndCancelsPeriodicSync() {
        VersionHelper.setFullVersionUnlocked(context, true)
        accountHelper.addAccountAndSync()
        assertTrue(accountHelper.isAccountActivated())

        accountHelper.removeAccount()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(accountHelper.isAccountActivated())

        val periodicAfterRemove = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("periodic_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertTrue("periodic_sync should be cancelled after removeAccount", periodicAfterRemove.isEmpty())
    }

    @Test
    fun testIsAccountActivatedReturnsFalseWhenPermissionsMissing() {
        val shadowApp = shadowOf(context as Application)
        shadowApp.denyPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        assertFalse("Account should not be activated when permissions are missing", accountHelper.isAccountActivated())
    }

    @Test
    fun testIsAccountActivatedReturnsFalseWhenPermissionRevoked() {
        // First add account with all permissions granted
        accountHelper.addAccountAndSync()
        assertTrue(accountHelper.isAccountActivated())

        // Revoke one permission (e.g., READ_CONTACTS)
        val shadowApp = shadowOf(context as Application)
        shadowApp.denyPermissions(Manifest.permission.READ_CONTACTS)

        assertFalse("Account should not be activated when READ_CONTACTS is revoked", accountHelper.isAccountActivated())
    }
}

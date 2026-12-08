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

    /** Counts "clear all events" deletes (selection "1") issued against the calendar provider. */
    class ClearCountingCalendarProvider : android.content.ContentProvider() {
        @Volatile
        var clearAllDeletes = 0

        override fun onCreate(): Boolean = true
        override fun query(
            uri: android.net.Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): android.database.Cursor = android.database.MatrixCursor(projection ?: arrayOf(android.provider.BaseColumns._ID))

        override fun getType(uri: android.net.Uri): String? = null
        override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? = null
        override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            if (uri.path == android.provider.CalendarContract.Events.CONTENT_URI.path && selection == "1") {
                clearAllDeletes++
            }
            return 0
        }

        override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @Test
    fun testAddAccountAndSyncDoesNotClearEventsOfExistingAccount() {
        val calendarProvider = org.robolectric.Robolectric.buildContentProvider(ClearCountingCalendarProvider::class.java)
            .create(android.provider.CalendarContract.AUTHORITY)
            .get()

        accountHelper.addAccountAndSync()
        val clearsAfterCreation = calendarProvider.clearAllDeletes
        assertEquals(1, clearsAfterCreation)

        // Account exists now: calling again must sync, but not wipe the calendar
        accountHelper.addAccountAndSync()
        assertEquals(clearsAfterCreation, calendarProvider.clearAllDeletes)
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
    fun testTriggerFullResyncEnqueuesFullResyncWorkAndSchedulesPeriodicSyncWhenUnlocked() {
        if (!BuildConfig.FULL_VERSION) {
            accountHelper.triggerFullResync()

            val periodicFree = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork("periodic_sync")
                .get()
                .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            assertTrue("Free version must not schedule periodic_sync on full resync", periodicFree.isEmpty())
        }

        VersionHelper.setFullVersionUnlocked(context, true)
        accountHelper.triggerFullResync()

        val fullResyncWork = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("full_resync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, fullResyncWork.size)

        val periodicFull = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("periodic_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        assertEquals(1, periodicFull.size)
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

package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

class TestCalendarProvider : android.content.ContentProvider() {
    private var nextId = 1L
    private val calendars = mutableListOf<Pair<Long, android.content.ContentValues>>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): android.database.Cursor {
        val cursor = android.database.MatrixCursor(projection ?: arrayOf(android.provider.BaseColumns._ID))
        for ((id, _) in calendars) {
            cursor.addRow(arrayOf(id))
        }
        return cursor
    }

    override fun getType(uri: android.net.Uri): String? = null

    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri {
        val id = nextId++
        if (values != null) {
            calendars.add(Pair(id, values))
        }
        return android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Calendars.CONTENT_URI, id)
    }

    override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun applyBatch(operations: java.util.ArrayList<android.content.ContentProviderOperation>): Array<android.content.ContentProviderResult> {
        val results = arrayOfNulls<android.content.ContentProviderResult>(operations.size)
        for (i in operations.indices) {
            val op = operations[i]
            val uri = insert(op.uri, android.content.ContentValues())
            results[i] = android.content.ContentProviderResult(uri)
        }
        @Suppress("UNCHECKED_CAST")
        return results as Array<android.content.ContentProviderResult>
    }
}

@RunWith(RobolectricTestRunner::class)
class OnboardingTest {

    private lateinit var context: Context
    private lateinit var birthdayAdapterProvider: BirthdayAdapterProvider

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
    fun testOnboardingTriggersSyncAndCreatesCalendar() {
        val config = androidx.work.Configuration.Builder()
            .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
            .build()
        try {
            androidx.work.WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }

        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()
        activity.activateAdapterIfNeeded()
        Thread.sleep(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // 1. Verify account is activated
        val accountHelper = AccountHelper(context)
        assertTrue(accountHelper.isAccountActivated())

        // 2. Verify work request is enqueued in WorkManager
        val workInfos = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
        org.junit.Assert.assertNotNull(workInfos)
        org.junit.Assert.assertEquals(1, workInfos.size)

        // 3. Execute worker to simulate sync completion
        val params = io.mockk.mockk<androidx.work.WorkerParameters>(relaxed = true)
        io.mockk.every { params.inputData } returns androidx.work.workDataOf(
            fr.heinisch.birthdayadapter.service.BirthdayWorker.ACTION to fr.heinisch.birthdayadapter.service.BirthdayWorker.ACTION_SYNC
        )
        val worker = fr.heinisch.birthdayadapter.service.BirthdayWorker(context, params)

        val result = worker.doWork()
        org.junit.Assert.assertEquals(androidx.work.ListenableWorker.Result.success(), result)

        // 4. Verify calendar exists
        val calendarId = fr.heinisch.birthdayadapter.util.CalendarHelper.getCalendar(context)
        assertTrue("Calendar should be created during sync", calendarId > -1)

        // 5. Verify last sync timestamp is recorded
        val syncPrefs = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
        val lastSyncTimestamp = syncPrefs.getLong("last_sync_timestamp", 0)
        assertTrue("Last sync timestamp should be set", lastSyncTimestamp > 0)
    }

    @Test
    fun testOnboardingTriggersSyncWhenAccountAlreadyActivated() {
        val config = androidx.work.Configuration.Builder()
            .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
            .build()
        try {
            androidx.work.WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }

        val accountHelper = AccountHelper(context)
        // Manually activate account first
        accountHelper.addAccountAndSync()
        assertTrue(accountHelper.isAccountActivated())

        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()
        activity.activateAdapterIfNeeded()
        Thread.sleep(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // Verify differential_sync work request is enqueued despite account already being active
        val workInfos = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
        org.junit.Assert.assertNotNull(workInfos)
        org.junit.Assert.assertEquals(1, workInfos.size)
    }

    @Test
    fun testRepeatedActivationOnlySyncsOnce() {
        val config = androidx.work.Configuration.Builder()
            .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
            .build()
        try {
            androidx.work.WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }
        val workManager = androidx.work.WorkManager.getInstance(context)
        workManager.cancelAllWork().result.get()
        workManager.pruneWork().result.get()

        val controller = Robolectric.buildActivity(OnboardingActivity::class.java).create()
        val activity = controller.get()
        activity.activateAdapterIfNeeded()
        Thread.sleep(300)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val firstWorkIds = workManager.getWorkInfosForUniqueWork("differential_sync").get().map { it.id }
        assertEquals(1, firstWorkIds.size)

        // The finish page is composed again (e.g. swiping back and forth)
        activity.activateAdapterIfNeeded()
        Thread.sleep(300)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // REPLACE would have created a new work id if a second sync had been enqueued
        val secondWorkIds = workManager.getWorkInfosForUniqueWork("differential_sync").get().map { it.id }
        assertEquals(firstWorkIds, secondWorkIds)
    }

    @Test
    fun testActivationStateSurvivesRecreation() {
        val controller = Robolectric.buildActivity(OnboardingActivity::class.java).create().start().resume()
        controller.get().activateAdapterIfNeeded()

        val outState = android.os.Bundle()
        controller.saveInstanceState(outState)
        assertTrue(outState.getBoolean("adapter_activated", false))
    }

    @Test
    fun testFinishOnboardingSetsPreference() {
        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).create().get()
        activity.finishOnboarding()

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        assertTrue(prefs.getBoolean("has_seen_onboarding", false))
    }
}

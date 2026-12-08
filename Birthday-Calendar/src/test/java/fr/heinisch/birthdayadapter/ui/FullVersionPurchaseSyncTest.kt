package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.util.AccountHelper
import fr.heinisch.birthdayadapter.util.MySharedPreferenceChangeListener
import fr.heinisch.birthdayadapter.util.VersionHelper
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class FullVersionPurchaseSyncTest {

    private lateinit var context: Context
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var listener: MySharedPreferenceChangeListener

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )

        prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()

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

        listener = MySharedPreferenceChangeListener(context)
    }

    @Test
    fun testFullVersionPurchaseSchedulesPeriodicSyncAndDisplaysNextSyncInSummary() {
        val workManager = WorkManager.getInstance(context)

        // 1. Before purchase: verify no periodic_sync is scheduled
        val initialPeriodicWork = workManager.getWorkInfosForUniqueWork("periodic_sync").get()
            .filter { (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING) }
        assertTrue("No periodic_sync work should exist initially", initialPeriodicWork.isEmpty())

        // 2. Unlock full version and trigger preference listener
        VersionHelper.setFullVersionUnlocked(context, true)
        listener.onSharedPreferenceChanged(prefs, VersionHelper.PREF_FULL_VERSION_PURCHASED)

        // 3. Verify periodic_sync background job is scheduled in WorkManager
        val periodicWorkList = workManager.getWorkInfosForUniqueWork("periodic_sync").get()
            .filter { (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING) }
        assertEquals("Background periodic_sync work must be scheduled after purchase", 1, periodicWorkList.size)

        val periodicWorkInfo = periodicWorkList.first()
        assertNotNull(periodicWorkInfo)

        // 4. Verify buildSyncSummary contains the next sync string shown in the UI
        val summary = buildSyncSummary(
            context = context,
            lastSync = System.currentTimeMillis(),
            workInfo = periodicWorkInfo,
            isAccountActivated = true
        )

        val nextSyncSubstring = context.getString(R.string.next_sync, "").split("%")[0].trim()
        assertTrue(
            "Sync summary must contain next sync schedule text '$nextSyncSubstring'. Summary was:\n$summary",
            summary.contains(nextSyncSubstring)
        )
    }

    @Test
    fun testPurchaseHelperSchedulesSyncEvenWhenActivityIsPaused() {
        val workManager = WorkManager.getInstance(context)

        // Simulate BaseActivity.onPause() unregistering the preference listener during billing overlay
        // (listener is NOT notified here)
        VersionHelper.setFullVersionUnlocked(context, true)
        AccountHelper(context).triggerFullResync()

        val periodicWorkList = workManager.getWorkInfosForUniqueWork("periodic_sync").get()
            .filter { (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING) }
        assertEquals("Background periodic_sync work must be scheduled when triggerFullResync is called directly", 1, periodicWorkList.size)
    }

    @Test
    fun testWorkInfoFilteringIgnoresCancelledHistoricalEntries() {
        val states = listOf(WorkInfo.State.CANCELLED, WorkInfo.State.ENQUEUED)
        val activeState = states.firstOrNull { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.RUNNING }
        assertEquals(WorkInfo.State.ENQUEUED, activeState)
    }

    @Test
    fun testPurchaseUnlocksAdditionalRemindersInPreferencesHelper() {
        if (!fr.heinisch.birthdayadapter.BuildConfig.FULL_VERSION) {
            // Before purchase: getAdditionalReminderMinutes returns empty array in Free flavor
            VersionHelper.setFullVersionUnlocked(context, false)
            val beforePurchase = fr.heinisch.birthdayadapter.util.PreferencesHelper.getAdditionalReminderMinutes(context)
            assertEquals(0, beforePurchase.size)
        }

        // After purchase: getAdditionalReminderMinutes immediately returns default early reminder
        VersionHelper.setFullVersionUnlocked(context, true)
        val afterPurchase = fr.heinisch.birthdayadapter.util.PreferencesHelper.getAdditionalReminderMinutes(context)
        assertEquals(1, afterPurchase.size)
        assertEquals(context.resources.getInteger(R.integer.pref_additional_reminder_time_def), afterPurchase[0])
    }
}

package fr.heinisch.birthdayadapter.util

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.service.BirthdayWorker
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreferenceSyncTriggerTest {

    private lateinit var context: Context
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var listener: MySharedPreferenceChangeListener

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferenceManager.getDefaultSharedPreferences(context)

        val config = Configuration.Builder()
            .setExecutor(Executors.newSingleThreadExecutor())
            .build()
        try {
            WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }

        WorkManager.getInstance(context).cancelUniqueWork("full_resync")
        WorkManager.getInstance(context).cancelUniqueWork("differential_sync")

        listener = MySharedPreferenceChangeListener(context)
    }

    @Test
    fun testFullResyncKeysTriggerFullResyncWork() {
        val fullResyncKeys = listOf(
            context.getString(R.string.pref_title_enable_key),
            context.getString(R.string.pref_title_birthday_without_age_key),
            context.getString(R.string.pref_title_birthday_with_age_key),
            context.getString(R.string.pref_reminders_key),
            context.getString(R.string.pref_name_format_key)
        )

        for (key in fullResyncKeys) {
            // Trigger preference change
            prefs.edit().putBoolean(key, true).commit()
            listener.onSharedPreferenceChanged(prefs, key)

            val workInfos = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork("full_resync")
                .get()
                .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

            assertNotNull("WorkInfos should not be null for key $key", workInfos)
            assertEquals("Expected 1 full_resync work request for key $key", 1, workInfos.size)
        }
    }

    @Test
    fun testColorKeyTriggersColorChangeWork() {
        val colorKey = context.getString(R.string.pref_color_key)

        prefs.edit().putString(colorKey, "#387002").commit()
        listener.onSharedPreferenceChanged(prefs, colorKey)

        // Color change uses OneTimeWorkRequest enqueued normally
        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosByTag(BirthdayWorker::class.java.name)
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

        assertNotNull(workInfos)
        assertTrue(workInfos.isNotEmpty())
    }

    @Test
    fun testDifferentialSyncKeysTriggerDifferentialSyncWork() {
        // Group filtering key or other keys that trigger differential sync
        val differentialKey = context.getString(R.string.pref_group_filtering_key)

        prefs.edit().putBoolean(differentialKey, true).commit()
        listener.onSharedPreferenceChanged(prefs, differentialKey)

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

        assertNotNull(workInfos)
        assertEquals(1, workInfos.size)
    }

    @Test
    fun testIgnoredKeysDoNotTriggerSyncWork() {
        val forceSyncKey = context.getString(R.string.pref_force_sync_key)

        WorkManager.getInstance(context).cancelUniqueWork("full_resync")
        WorkManager.getInstance(context).cancelUniqueWork("differential_sync")

        prefs.edit().putBoolean(forceSyncKey, true).commit()
        listener.onSharedPreferenceChanged(prefs, forceSyncKey)

        val fullSyncInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("full_resync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        val diffSyncInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

        assertTrue(fullSyncInfos.isEmpty())
        assertTrue(diffSyncInfos.isEmpty())
    }
}

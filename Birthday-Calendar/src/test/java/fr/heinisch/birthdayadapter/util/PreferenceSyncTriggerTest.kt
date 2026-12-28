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

        val workManager = WorkManager.getInstance(context)
        workManager.cancelAllWork().result.get()
        workManager.pruneWork().result.get()

        listener = MySharedPreferenceChangeListener(context)
    }

    private fun getActiveWorkInfosForUniqueWork(name: String): List<WorkInfo> {
        return WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(name)
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
    }

    private fun getActiveWorkInfosByTag(tag: String): List<WorkInfo> {
        return WorkManager.getInstance(context)
            .getWorkInfosByTag(tag)
            .get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
    }

    @Test
    fun testFullResyncKeysTriggerFullResyncWork() {
        val fullResyncKeys = listOf(
            context.getString(R.string.pref_title_enable_key),
            context.getString(R.string.pref_title_birthday_without_age_key),
            context.getString(R.string.pref_title_birthday_with_age_key),
            context.getString(R.string.pref_title_anniversary_without_age_key),
            context.getString(R.string.pref_title_anniversary_with_age_key),
            context.getString(R.string.pref_title_other_without_age_key),
            context.getString(R.string.pref_title_other_with_age_key),
            context.getString(R.string.pref_title_custom_without_age_key),
            context.getString(R.string.pref_title_custom_with_age_key),
            context.getString(R.string.pref_jubilee_enable_key),
            context.getString(R.string.pref_jubilee_icon_key),
            context.getString(R.string.pref_jubilee_years_key),
            context.getString(R.string.pref_name_format_key),
            context.getString(R.string.pref_reminders_key),
            context.getString(R.string.pref_additional_reminders_key),
            context.getString(R.string.pref_additional_reminders_group_key),
            context.getString(R.string.pref_reminder_event_types),
            context.getString(R.string.pref_prefer_dd_slash_mm_key),
            VersionHelper.PREF_FULL_VERSION_PURCHASED
        )

        val workManager = WorkManager.getInstance(context)
        for (key in fullResyncKeys) {
            workManager.cancelUniqueWork("full_resync").result.get()
            workManager.cancelUniqueWork("differential_sync").result.get()

            listener.onSharedPreferenceChanged(prefs, key)

            val fullResyncInfos = getActiveWorkInfosForUniqueWork("full_resync")
            val diffSyncInfos = getActiveWorkInfosForUniqueWork("differential_sync")

            assertNotNull("WorkInfos should not be null for key $key", fullResyncInfos)
            assertEquals("Expected 1 full_resync work request for key $key", 1, fullResyncInfos.size)
            assertTrue("Did not expect differential_sync for key $key", diffSyncInfos.isEmpty())
        }
    }

    @Test
    fun testColorKeyTriggersColorChangeWork() {
        val colorKey = context.getString(R.string.pref_color_key)

        prefs.edit().putInt(colorKey, 0xFF387002.toInt()).commit()
        listener.onSharedPreferenceChanged(prefs, colorKey)

        // Color change uses OneTimeWorkRequest enqueued normally without full/differential unique work
        val workInfos = getActiveWorkInfosByTag(BirthdayWorker::class.java.name)
        assertNotNull(workInfos)
        assertEquals(1, workInfos.size)
        assertTrue(getActiveWorkInfosForUniqueWork("full_resync").isEmpty())
        assertTrue(getActiveWorkInfosForUniqueWork("differential_sync").isEmpty())
    }

    @Test
    fun testDifferentialSyncKeysTriggerDifferentialSyncWork() {
        val differentialKeys = listOf(
            context.getString(R.string.pref_group_filtering_key)
        )

        val workManager = WorkManager.getInstance(context)
        for (key in differentialKeys) {
            workManager.cancelUniqueWork("full_resync").result.get()
            workManager.cancelUniqueWork("differential_sync").result.get()

            listener.onSharedPreferenceChanged(prefs, key)

            val diffSyncInfos = getActiveWorkInfosForUniqueWork("differential_sync")
            val fullSyncInfos = getActiveWorkInfosForUniqueWork("full_resync")

            assertNotNull("WorkInfos should not be null for key $key", diffSyncInfos)
            assertEquals("Expected 1 differential_sync work request for key $key", 1, diffSyncInfos.size)
            assertTrue("Did not expect full_resync for key $key", fullSyncInfos.isEmpty())
        }
    }

    @Test
    fun testIgnoredKeysEnabledKeyAndNullKeyDoNotTriggerSyncWork() {
        val forceSyncKey = context.getString(R.string.pref_force_sync_key)

        listener.onSharedPreferenceChanged(prefs, forceSyncKey)
        listener.onSharedPreferenceChanged(prefs, context.getString(R.string.pref_enabled_key))
        listener.onSharedPreferenceChanged(prefs, null)

        assertTrue(getActiveWorkInfosForUniqueWork("full_resync").isEmpty())
        assertTrue(getActiveWorkInfosForUniqueWork("differential_sync").isEmpty())
        assertTrue(getActiveWorkInfosByTag(BirthdayWorker::class.java.name).isEmpty())
    }
}

package fr.heinisch.birthdayadapter.util

import android.content.Context
import android.content.SharedPreferences
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.BuildConfig
import fr.heinisch.birthdayadapter.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreferencesHelperTest {

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        VersionHelper.setFullVersionUnlocked(context, false)
    }

    @Test
    fun testGetColorDefaultAndCustom() {
        val defaultColor = ContextCompat.getColor(context, R.color.pref_color_def)
        assertEquals(defaultColor, PreferencesHelper.getColor(context))

        val customColor = 0xFF123456.toInt()
        prefs.edit().putInt(context.getString(R.string.pref_color_key), customColor).commit()
        assertEquals(customColor, PreferencesHelper.getColor(context))
    }

    @Test
    fun testGetAllReminderMinutesDefaultAndFreeVsFull() {
        val defaultReminder = context.resources.getInteger(R.integer.pref_reminder_time_def)
        assertArrayEquals(intArrayOf(defaultReminder), PreferencesHelper.getAllReminderMinutes(context))

        // Save custom reminders while in free mode
        prefs.edit().putStringSet(context.getString(R.string.pref_reminders_key), setOf("540", "1980")).commit()
        if (!BuildConfig.FULL_VERSION) {
            // Free flavor must ignore custom reminders and always return default
            assertArrayEquals(intArrayOf(defaultReminder), PreferencesHelper.getAllReminderMinutes(context))
        }

        // Unlock full version: custom reminders are used and sorted
        VersionHelper.setFullVersionUnlocked(context, true)
        assertArrayEquals(intArrayOf(540, 1980), PreferencesHelper.getAllReminderMinutes(context))
    }

    @Test
    fun testGetReminderMinutesEmptySetInFullVersion() {
        VersionHelper.setFullVersionUnlocked(context, true)
        prefs.edit().putStringSet(context.getString(R.string.pref_reminders_key), emptySet()).commit()

        assertArrayEquals(intArrayOf(), PreferencesHelper.getAllReminderMinutes(context))
    }

    @Test
    fun testGetReminderMinutesMidnightBoundarySorting() {
        VersionHelper.setFullVersionUnlocked(context, true)
        // -1440 -> day -1 @ 00:00 (d = -1, time = 0)
        // 0     -> day 0  @ 00:00 (d = 0, time = 0)
        // 1440  -> day 0  @ 24:00? (d = (1440+1440)/1440 - 1 = 1, time = 0 -> day 1 @ 00:00)
        // 540   -> day 0  @ 09:00 (d = 1, time = 900)
        // 1080  -> day 0  @ 18:00 (d = 1, time = 360)
        // 1980  -> day 1  @ 09:00 (d = 2, time = 900)
        prefs.edit().putStringSet(
            context.getString(R.string.pref_reminders_key),
            setOf("1980", "540", "1080", "0", "1440")
        ).commit()

        assertArrayEquals(
            intArrayOf(0, 1440, 1080, 540, 1980),
            PreferencesHelper.getAllReminderMinutes(context)
        )
    }

    @Test
    fun testGetAdditionalReminderMinutesDefaultAndFullVersion() {
        val fullDefault = context.resources.getInteger(R.integer.pref_additional_reminder_time_def)

        if (!BuildConfig.FULL_VERSION) {
            assertArrayEquals(intArrayOf(), PreferencesHelper.getAdditionalReminderMinutes(context))
        }

        VersionHelper.setFullVersionUnlocked(context, true)
        assertArrayEquals(intArrayOf(fullDefault), PreferencesHelper.getAdditionalReminderMinutes(context))

        prefs.edit().putStringSet(context.getString(R.string.pref_additional_reminders_key), setOf("5040", "1980")).commit()
        assertArrayEquals(intArrayOf(1980, 5040), PreferencesHelper.getAdditionalReminderMinutes(context))
    }

    @Test
    fun testEarlyReminderPreconfiguredInFreeVersionAndActivatedInFullVersion() {
        val fullDefault = context.resources.getInteger(R.integer.pref_additional_reminder_time_def)

        // Ensure preferences have default early reminder stored
        val key = context.getString(R.string.pref_additional_reminders_key)
        prefs.edit().putStringSet(key, setOf(fullDefault.toString())).commit()

        // 1. In Free version: must return empty array (not executed)
        VersionHelper.setFullVersionUnlocked(context, false)
        if (!BuildConfig.FULL_VERSION) {
            assertArrayEquals(intArrayOf(), PreferencesHelper.getAdditionalReminderMinutes(context))
        }

        // 2. When Full version is unlocked: configured early reminder becomes active immediately
        VersionHelper.setFullVersionUnlocked(context, true)
        assertArrayEquals(intArrayOf(fullDefault), PreferencesHelper.getAdditionalReminderMinutes(context))
    }

    @Test
    fun testGetLabelDefaultsWhenCustomTitlesDisabled() {
        // Store custom values, but keep pref_title_enable_key disabled
        prefs.edit()
            .putBoolean(context.getString(R.string.pref_title_enable_key), false)
            .putString(context.getString(R.string.pref_title_birthday_without_age_key), "Custom Bday")
            .putString(context.getString(R.string.pref_title_birthday_with_age_key), "Custom Bday Age")
            .putString(context.getString(R.string.pref_title_anniversary_without_age_key), "Custom Anniv")
            .putString(context.getString(R.string.pref_title_anniversary_with_age_key), "Custom Anniv Age")
            .putString(context.getString(R.string.pref_title_custom_without_age_key), "Custom Event")
            .putString(context.getString(R.string.pref_title_custom_with_age_key), "Custom Event Age")
            .putString(context.getString(R.string.pref_title_other_without_age_key), "Custom Other")
            .putString(context.getString(R.string.pref_title_other_with_age_key), "Custom Other Age")
            .commit()

        assertEquals(
            context.getString(R.string.event_title_birthday_without_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, false)
        )
        assertEquals(
            context.getString(R.string.event_title_birthday_with_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, true)
        )
        assertEquals(
            context.getString(R.string.event_title_anniversary_without_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, false)
        )
        assertEquals(
            context.getString(R.string.event_title_anniversary_with_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, true)
        )
        assertEquals(
            context.getString(R.string.event_title_custom_without_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, false)
        )
        assertEquals(
            context.getString(R.string.event_title_custom_with_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, true)
        )
        assertEquals(
            context.getString(R.string.event_title_other_without_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_OTHER, false)
        )
        assertEquals(
            context.getString(R.string.event_title_other_with_age),
            PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_OTHER, true)
        )
    }

    @Test
    fun testGetLabelCustomWhenEnabled() {
        prefs.edit()
            .putBoolean(context.getString(R.string.pref_title_enable_key), true)
            .putString(context.getString(R.string.pref_title_birthday_without_age_key), "Bday {NAME}")
            .putString(context.getString(R.string.pref_title_birthday_with_age_key), "Bday {NAME} ({AGE})")
            .putString(context.getString(R.string.pref_title_anniversary_without_age_key), "Anniv {NAME}")
            .putString(context.getString(R.string.pref_title_anniversary_with_age_key), "Anniv {NAME} ({AGE})")
            .putString(context.getString(R.string.pref_title_custom_without_age_key), "{LABEL} {NAME}")
            .putString(context.getString(R.string.pref_title_custom_with_age_key), "{LABEL} {NAME} ({AGE})")
            .putString(context.getString(R.string.pref_title_other_without_age_key), "Other {NAME}")
            .putString(context.getString(R.string.pref_title_other_with_age_key), "Other {NAME} ({AGE})")
            .commit()

        assertEquals("Bday {NAME}", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, false))
        assertEquals("Bday {NAME} ({AGE})", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, true))
        assertEquals("Anniv {NAME}", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, false))
        assertEquals("Anniv {NAME} ({AGE})", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, true))
        assertEquals("{LABEL} {NAME}", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, false))
        assertEquals("{LABEL} {NAME} ({AGE})", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, true))
        assertEquals("Other {NAME}", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_OTHER, false))
        assertEquals("Other {NAME} ({AGE})", PreferencesHelper.getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_OTHER, true))
    }

    @Test
    fun testBooleanAndStringPreferences() {
        assertFalse(PreferencesHelper.getPreferDDSlashMM(context))
        prefs.edit().putBoolean(context.getString(R.string.pref_prefer_dd_slash_mm_key), true).commit()
        assertTrue(PreferencesHelper.getPreferDDSlashMM(context))

        assertFalse(PreferencesHelper.getUseLastNameFirst(context))
        prefs.edit().putBoolean(context.getString(R.string.pref_name_format_key), true).commit()
        assertTrue(PreferencesHelper.getUseLastNameFirst(context))

        assertFalse(PreferencesHelper.isJubileeEnabled(context))
        prefs.edit().putBoolean(context.getString(R.string.pref_jubilee_enable_key), true).commit()
        assertTrue(PreferencesHelper.isJubileeEnabled(context))

        assertEquals("🎉", PreferencesHelper.getJubileeIcon(context))
        prefs.edit().putString(context.getString(R.string.pref_jubilee_icon_key), "🎂").commit()
        assertEquals("🎂", PreferencesHelper.getJubileeIcon(context))

        assertEquals(context.getString(R.string.pref_jubilee_years_def), PreferencesHelper.getJubileeYears(context))
        prefs.edit().putString(context.getString(R.string.pref_jubilee_years_key), "25, 50").commit()
        assertEquals("25, 50", PreferencesHelper.getJubileeYears(context))

        assertEquals(
            context.getString(R.string.pref_additional_reminders_group_def),
            PreferencesHelper.getAdditionalRemindersGroupName(context)
        )
        prefs.edit().putString(context.getString(R.string.pref_additional_reminders_group_key), "VIP").commit()
        assertEquals("VIP", PreferencesHelper.getAdditionalRemindersGroupName(context))

        val defaultEventTypes = PreferencesHelper.getReminderEventTypes(context)
        assertNotNull(defaultEventTypes)
        assertEquals(4, defaultEventTypes!!.size)
    }

    @Test
    fun testBooleanDefaultsComeFromResources() {
        // Nothing stored: the helpers (used by the settings screen and by the sync) must agree
        // with the resource defaults instead of hard-coded UI defaults.
        assertEquals(
            context.resources.getBoolean(R.bool.pref_group_filtering_def),
            PreferencesHelper.isGroupFilteringEnabled(context)
        )
        assertEquals(
            context.resources.getBoolean(R.bool.pref_name_format_def),
            PreferencesHelper.getUseLastNameFirst(context)
        )
        assertEquals(
            context.resources.getBoolean(R.bool.pref_title_enable_def),
            PreferencesHelper.isTitleCustomizationEnabled(context)
        )
    }

    @Test
    fun testBooleanHelpersReadStoredValues() {
        prefs.edit()
            .putBoolean(context.getString(R.string.pref_group_filtering_key), true)
            .putBoolean(context.getString(R.string.pref_title_enable_key), true)
            .commit()
        assertTrue(PreferencesHelper.isGroupFilteringEnabled(context))
        assertTrue(PreferencesHelper.isTitleCustomizationEnabled(context))
    }
}

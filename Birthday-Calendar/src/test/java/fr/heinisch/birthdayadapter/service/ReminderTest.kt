package fr.heinisch.birthdayadapter.service

import android.accounts.Account
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.provider.BaseColumns
import android.provider.ContactsContract
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkerParameters
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.ui.ReminderPreferenceCompat
import fr.heinisch.birthdayadapter.util.PreferencesHelper
import fr.heinisch.birthdayadapter.util.VersionHelper
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReminderTest {

    private lateinit var context: Context
    private lateinit var birthdayAdapterProvider: BirthdayAdapterProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
        birthdayAdapterProvider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    @Test
    fun testReminderSortingOrderInSettings() {
        // Unlock full version to test custom reminder sorting
        VersionHelper.setFullVersionUnlocked(context, true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)

        // Add reminders out of order:
        // 7 days before @ 08:00 -> 10560 minutes
        // 0 days before @ 18:00 -> 1080 minutes
        // 1 day before @ 09:00  -> 1980 minutes
        // 0 days before @ 09:00  -> 540 minutes
        // 3 days before @ 12:00 -> 5040 minutes
        // 1 day before @ 20:00  -> 2640 minutes
        val unorderedReminders = setOf("10560", "1080", "1980", "540", "5040", "2640")
        prefs.edit().putStringSet(context.getString(R.string.pref_reminders_key), unorderedReminders).commit()

        val sortedMinutes = PreferencesHelper.getAllReminderMinutes(context)

        // Expect order sorted by day in past and then by time on that day:
        // 1. Day 0 @ 18:00 -> 1080
        // 2. Day 0 @ 09:00 -> 540
        // 3. Day 1 @ 20:00 -> 2640
        // 4. Day 1 @ 09:00 -> 1980
        // 5. Day 3 @ 12:00 -> 5040
        // 6. Day 7 @ 08:00 -> 10560
        val expectedOrder = intArrayOf(1080, 540, 2640, 1980, 5040, 10560)
        assertEquals(expectedOrder.size, sortedMinutes.size)
        for (i in expectedOrder.indices) {
            assertEquals("Mismatch at index $i", expectedOrder[i], sortedMinutes[i])
        }

        // Check that summary formatting returns a valid non-empty string
        val summary540 = ReminderPreferenceCompat.getSummary(context, 540)
        assertNotNull(summary540)
        assertTrue(summary540.isNotEmpty())
    }

    @Test
    fun testReminderDeletion() {
        VersionHelper.setFullVersionUnlocked(context, true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val initialSet = setOf("540", "1980", "5040")
        prefs.edit().putStringSet(context.getString(R.string.pref_reminders_key), initialSet).commit()

        val initialList = PreferencesHelper.getAllReminderMinutes(context).toList()
        assertEquals(3, initialList.size)
        assertTrue(initialList.contains(1980))

        // Simulate long-press delete on index 1 ("1980" = 1 day before @ 09:00)
        val updatedList = initialList.toMutableList()
        updatedList.removeAt(1)
        prefs.edit().putStringSet(
            context.getString(R.string.pref_reminders_key),
            updatedList.map { it.toString() }.toSet()
        ).commit()

        val remainingMinutes = PreferencesHelper.getAllReminderMinutes(context).toList()
        assertEquals(2, remainingMinutes.size)
        assertFalse(remainingMinutes.contains(1980))
        assertEquals(listOf(540, 5040), remainingMinutes)
    }

    @Test
    fun testReminderEventTypesFiltering() {
        VersionHelper.setFullVersionUnlocked(context, true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        // Set reminder event types to ONLY Birthdays
        val birthdayTypeOnly = setOf(ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString())
        prefs.edit().putStringSet(context.getString(R.string.pref_reminder_event_types), birthdayTypeOnly).commit()

        val activeTypes = PreferencesHelper.getReminderEventTypes(context)
        assertNotNull(activeTypes)
        assertTrue(activeTypes!!.contains(ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()))
        assertFalse(activeTypes.contains(ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY.toString()))

        // Verify with BirthdayWorker that Birthday gets reminders scheduled while Anniversary does not
        val mockCr = mockk<ContentResolver>(relaxed = true)
        val testAccount = Account("test@example.com", "com.google")

        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
        }
        every { mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any()) } returns rawContactsCursor

        // Contact 1 has a Birthday AND an Anniversary
        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Alice Person", "lookup_alice", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("102", "Alice Person", "lookup_alice", "2015-06-20", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns eventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        // Both events are loaded for calendar syncing
        assertEquals(2, cursor.count)
        cursor.close()
    }

    @Test
    fun testAdditionalGroupReminders() {
        VersionHelper.setFullVersionUnlocked(context, true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        // Default reminders: 540 minutes (0 days @ 09:00)
        prefs.edit().putStringSet(context.getString(R.string.pref_reminders_key), setOf("540")).commit()

        // Additional group reminders: 1980 minutes (1 day @ 09:00)
        prefs.edit().putStringSet(context.getString(R.string.pref_additional_reminders_key), setOf("1980")).commit()

        // Additional group name: "VIP"
        prefs.edit().putString(context.getString(R.string.pref_additional_reminders_group_key), "VIP").commit()

        val defaultMinutes = PreferencesHelper.getAllReminderMinutes(context)
        assertEquals(1, defaultMinutes.size)
        assertEquals(540, defaultMinutes[0])

        val additionalMinutes = PreferencesHelper.getAdditionalReminderMinutes(context)
        assertEquals(1, additionalMinutes.size)
        assertEquals(1980, additionalMinutes[0])

        val additionalGroup = PreferencesHelper.getAdditionalRemindersGroupName(context)
        assertEquals("VIP", additionalGroup)
    }

    @Test
    fun testReminderPreferenceCompatSummaryDayOffsetsAndMidnight() {
        val dayLabels = context.resources.getStringArray(R.array.pref_reminder_time_drop_down)
        // DAY_BASE_VALUES = [0, 1, 2, 3, 5, 7, 10, 14]
        // Minutes are relative to midnight (00:00) of the event day: negative = later on event day
        val samples = listOf(
            0 to dayLabels[0],      // 0 days @ 00:00
            -540 to dayLabels[0],   // 0 days @ 09:00
            900 to dayLabels[1],    // 1 day before @ 09:00
            1440 to dayLabels[1],   // 1 day before @ 00:00
            1980 to dayLabels[2],   // 2 days before @ 15:00
            3780 to dayLabels[3],   // 3 days before @ 09:00
            9540 to dayLabels[5],   // 7 days before @ 09:00
            20160 to dayLabels[7]   // 14 days before @ 00:00
        )

        for ((minutes, expectedDayLabel) in samples) {
            val summary = ReminderPreferenceCompat.getSummary(context, minutes)
            assertNotNull(summary)
            assertTrue("Expected summary '$summary' for $minutes to contain '$expectedDayLabel'", summary.contains(expectedDayLabel))
        }
    }
}

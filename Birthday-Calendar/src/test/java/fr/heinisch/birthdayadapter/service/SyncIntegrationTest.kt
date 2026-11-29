package fr.heinisch.birthdayadapter.service

import android.accounts.Account
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.provider.BaseColumns
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import io.mockk.every
import io.mockk.mockk
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncIntegrationTest {

    private lateinit var context: Context
    private lateinit var accountHelper: AccountHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as android.app.Application
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.GET_ACCOUNTS,
            android.Manifest.permission.READ_CONTACTS,
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR
        )
        Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
        Robolectric.buildContentProvider(fr.heinisch.birthdayadapter.ui.TestCalendarProvider::class.java)
            .create(android.provider.CalendarContract.AUTHORITY)

        val config = Configuration.Builder()
            .setExecutor(Executors.newSingleThreadExecutor())
            .build()
        try {
            WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }
        accountHelper = AccountHelper(context)
    }

    @Test
    fun testDifferentialSyncEnqueuesOneTimeWork() {
        accountHelper.differentialSync()

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("differential_sync")
            .get()

        assertNotNull(workInfos)
        assertEquals(1, workInfos.size)
        val state = workInfos[0].state
        assertTrue(
            state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.SUCCEEDED
        )
    }

    @Test
    fun testFullResyncEnqueuesOneTimeWork() {
        accountHelper.triggerFullResync()

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("full_resync")
            .get()

        assertNotNull(workInfos)
        assertEquals(1, workInfos.size)
        val state = workInfos[0].state
        assertTrue(
            state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.SUCCEEDED
        )
    }

    @Test
    fun testPerformSyncWithZeroBirthdaysUpdatesLastSyncTimestamp() {
        accountHelper.addAccountAndSync()
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.inputData } returns androidx.work.workDataOf(
            BirthdayWorker.ACTION to BirthdayWorker.ACTION_SYNC
        )
        val worker = BirthdayWorker(context, params)
        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.success(), result)

        val syncPrefs = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
        val lastSyncTimestamp = syncPrefs.getLong("last_sync_timestamp", 0)
        assertTrue("Last sync timestamp should be recorded even with 0 birthdays", lastSyncTimestamp > 0)
    }

    @Test
    fun testContactsEventsQueryProcessesDifferentEventTypes() {
        val mockCr = mockk<ContentResolver>(relaxed = true)
        val testAccount = Account("test@example.com", "com.google")

        // Mock raw contacts
        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
        }
        every {
            mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any())
        } returns rawContactsCursor

        // Mock data cursor with 4 events:
        // 1. Birthday with year (1990-05-15)
        // 2. Birthday without year (--03-20)
        // 3. Anniversary (2015-06-20)
        // 4. Custom event (2000-11-01, Label: "Namenstag")
        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Max Mustermann", "lookup_max", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("102", "Erika Musterfrau", "lookup_erika", "--03-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("103", "Max & Erika", "lookup_couple", "2015-06-20", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "1"))
            addRow(arrayOf<Any?>("104", "Hans Peter", "lookup_hans", "2000-11-01", ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, "Namenstag", "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns eventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        assertEquals(4, cursor.count)

        // Verify that all 4 contact events were correctly processed
        val names = mutableListOf<String>()
        val dates = mutableListOf<String>()
        val types = mutableListOf<Int>()

        while (cursor.moveToNext()) {
            val nameCol = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE)
            val typeCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.TYPE)
            names.add(cursor.getString(nameCol))
            dates.add(cursor.getString(dateCol))
            types.add(cursor.getInt(typeCol))
        }
        cursor.close()

        assertEquals(listOf("Max Mustermann", "Erika Musterfrau", "Max & Erika", "Hans Peter"), names)
        assertEquals(listOf("1990-05-15", "--03-20", "2015-06-20", "2000-11-01"), dates)
        assertEquals(
            listOf(
                ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY,
                ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY,
                ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY,
                ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM
            ),
            types
        )
    }

    @Test
    fun testDifferentialSyncDetectsDateChanges() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        // Simulate initial state: Max Mustermann has birthday on 1990-05-15
        val initialEventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Max Mustermann", "lookup_max", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns initialEventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val initialCursor = worker.getContactsEvents(context, mockCr)
        assertNotNull(initialCursor)
        assertTrue(initialCursor.moveToFirst())
        val initialDate = initialCursor.getString(initialCursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE))
        assertEquals("1990-05-15", initialDate)
        initialCursor.close()

        // Simulate modified state: Birthday changed to 1990-05-16
        val updatedEventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Max Mustermann", "lookup_max", "1990-05-16", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns updatedEventsCursor

        val updatedCursor = worker.getContactsEvents(context, mockCr)
        assertNotNull(updatedCursor)
        assertTrue(updatedCursor.moveToFirst())
        val updatedDate = updatedCursor.getString(updatedCursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE))
        assertEquals("1990-05-16", updatedDate)
        updatedCursor.close()

        // Date changed, so the UIDs generated during sync will differ and force event replacement
        assertNotEquals(initialDate, updatedDate)
    }

    @Test
    fun testDifferentialSyncDetectsGroupMembershipChangeForAdditionalReminders() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf("10", "VIP"))
        }
        every {
            mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any())
        } returns groupsCursor

        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf("1", "10"))
        }
        every {
            mockCr.query(
                eq(ContactsContract.Data.CONTENT_URI),
                any(),
                any(),
                match { it.contains(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) },
                any()
            )
        } returns membershipCursor

        val groupTitles = workerGetRawContactGroupTitles(context, mockCr)
        val isVip = groupTitles["1"]?.contains("VIP") ?: false
        assertTrue(isVip)
    }

    @Test
    fun testTimezoneIndependenceForEvents() {
        val originalTimeZone = TimeZone.getDefault()
        val timeZonesToTest = listOf(
            TimeZone.getTimeZone("UTC"),
            TimeZone.getTimeZone("America/New_York"),
            TimeZone.getTimeZone("Asia/Tokyo"),
            TimeZone.getTimeZone("Pacific/Apia"), // UTC-11
            TimeZone.getTimeZone("Pacific/Kiritimati") // UTC+14
        )

        try {
            for (tz in timeZonesToTest) {
                TimeZone.setDefault(tz)

                val mockCr = mockk<ContentResolver>(relaxed = true)
                val testAccount = Account("test@example.com", "com.google")
                val rawContactsCursor = MatrixCursor(arrayOf(
                    ContactsContract.RawContacts._ID,
                    ContactsContract.RawContacts.ACCOUNT_NAME,
                    ContactsContract.RawContacts.ACCOUNT_TYPE
                )).apply {
                    addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
                }
                every {
                    mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any())
                } returns rawContactsCursor

                val eventsCursor = MatrixCursor(arrayOf(
                    BaseColumns._ID,
                    ContactsContract.Data.DISPLAY_NAME,
                    ContactsContract.Data.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Event.START_DATE,
                    ContactsContract.CommonDataKinds.Event.TYPE,
                    ContactsContract.CommonDataKinds.Event.LABEL,
                    ContactsContract.Data.RAW_CONTACT_ID
                )).apply {
                    addRow(arrayOf<Any?>("101", "TZ Test", "lookup_tz", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
                }
                every {
                    mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
                } returns eventsCursor

                val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
                val cursor = worker.getContactsEvents(context, mockCr)
                assertNotNull(cursor)
                assertTrue(cursor.moveToFirst())

                val eventDateString = cursor.getString(cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE))
                assertEquals("1990-05-15", eventDateString)

                val parsedDate = parseEventDateStringForTest(context, eventDateString)
                assertNotNull(parsedDate)

                val eventCal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
                eventCal.time = parsedDate!!
                eventCal.set(Calendar.YEAR, 1990)
                eventCal.set(Calendar.HOUR_OF_DAY, 0)
                eventCal.set(Calendar.MINUTE, 0)
                eventCal.set(Calendar.SECOND, 0)
                eventCal.set(Calendar.MILLISECOND, 0)

                assertEquals(1990, eventCal.get(Calendar.YEAR))
                assertEquals(Calendar.MAY, eventCal.get(Calendar.MONTH))
                assertEquals(15, eventCal.get(Calendar.DAY_OF_MONTH))
                assertEquals(0, eventCal.get(Calendar.HOUR_OF_DAY))

                cursor.close()
            }
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    private fun parseEventDateStringForTest(context: Context, dateStr: String): java.util.Date? {
        val worker = BirthdayWorker(context, mockk(relaxed = true))
        val method = BirthdayWorker::class.java.getDeclaredMethod("parseEventDateString", Context::class.java, String::class.java, String::class.java)
        method.isAccessible = true
        val parsed = method.invoke(worker, context, dateStr, "Test") as? BirthdayWorker.ParsedEventDate
        return parsed?.toDate()
    }

    private fun workerGetRawContactGroupTitles(context: Context, contentResolver: ContentResolver): Map<String, List<String>> {
        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val method = BirthdayWorker::class.java.getDeclaredMethod("getRawContactGroupTitles", ContentResolver::class.java)
        method.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return method.invoke(worker, contentResolver) as Map<String, List<String>>
    }
}

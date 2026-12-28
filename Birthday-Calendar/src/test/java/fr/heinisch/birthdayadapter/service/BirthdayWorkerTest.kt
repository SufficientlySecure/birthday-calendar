package fr.heinisch.birthdayadapter.service

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.util.AccountHelper
import fr.heinisch.birthdayadapter.util.CalendarHelper
import fr.heinisch.birthdayadapter.util.VersionHelper
import io.mockk.every
import io.mockk.mockk
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors
import android.os.Build
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class BirthdayWorkerTest {

    private class FakeCalendarProvider : ContentProvider() {
        private var nextCalId = 1L
        private var nextEventId = 1L
        private var nextReminderId = 1L
        val calendars = mutableListOf<Pair<Long, ContentValues>>()
        val events = mutableListOf<Pair<Long, ContentValues>>()
        val reminders = mutableListOf<Pair<Long, ContentValues>>()
        var failEventInserts = false
        val batchSizes = mutableListOf<Int>()

        override fun onCreate(): Boolean = true

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            batchSizes.add(operations.size)
            return super.applyBatch(operations)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            return when (uri.path) {
                CalendarContract.Calendars.CONTENT_URI.path -> {
                    val cols = projection ?: arrayOf(BaseColumns._ID)
                    MatrixCursor(cols).apply {
                        for ((id, values) in calendars) {
                            val row = cols.map { col ->
                                if (col == BaseColumns._ID) id else values.get(col)
                            }.toTypedArray()
                            addRow(row)
                        }
                    }
                }
                CalendarContract.Events.CONTENT_URI.path -> {
                    val cols = projection ?: arrayOf(CalendarContract.Events.UID_2445)
                    MatrixCursor(cols).apply {
                        for ((id, values) in events) {
                            val row = cols.map { col ->
                                if (col == BaseColumns._ID) id else values.get(col)
                            }.toTypedArray()
                            addRow(row)
                        }
                    }
                }
                else -> MatrixCursor(projection ?: arrayOf(BaseColumns._ID))
            }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val cv = ContentValues(values ?: ContentValues())
            return when (uri.path) {
                CalendarContract.Calendars.CONTENT_URI.path -> {
                    val id = nextCalId++
                    calendars.add(id to cv)
                    ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id)
                }
                CalendarContract.Events.CONTENT_URI.path -> {
                    if (failEventInserts) throw IllegalStateException("Simulated calendar provider failure")
                    val id = nextEventId++
                    events.add(id to cv)
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
                }
                CalendarContract.Reminders.CONTENT_URI.path -> {
                    val id = nextReminderId++
                    reminders.add(id to cv)
                    ContentUris.withAppendedId(CalendarContract.Reminders.CONTENT_URI, id)
                }
                else -> uri
            }
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            return when (uri.path) {
                CalendarContract.Calendars.CONTENT_URI.path -> {
                    val count = calendars.size
                    calendars.clear()
                    events.clear()
                    reminders.clear()
                    count
                }
                CalendarContract.Events.CONTENT_URI.path -> {
                    if (selection != null && selection.contains(CalendarContract.Events.UID_2445) && selectionArgs != null && selectionArgs.isNotEmpty()) {
                        val targetUid = selectionArgs[0]
                        val removedEventIds = events.filter { it.second.getAsString(CalendarContract.Events.UID_2445) == targetUid }.map { it.first }.toSet()
                        events.removeAll { it.first in removedEventIds }
                        reminders.removeAll { it.second.getAsLong(CalendarContract.Reminders.EVENT_ID) in removedEventIds }
                        removedEventIds.size
                    } else {
                        val count = events.size
                        events.clear()
                        reminders.clear()
                        count
                    }
                }
                else -> 0
            }
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val path = uri.path ?: return 0
            if (path.startsWith("${CalendarContract.Calendars.CONTENT_URI.path}/")) {
                val targetId = uri.lastPathSegment?.toLongOrNull() ?: return 0
                var updated = 0
                for ((id, cv) in calendars) {
                    if (id == targetId && values != null) {
                        cv.putAll(values)
                        updated++
                    }
                }
                return updated
            }
            return 0
        }
    }

    private class FakeContactsProvider : ContentProvider() {
        data class FakeEvent(
            val id: String,
            val displayName: String?,
            val lookupKey: String,
            val startDate: String,
            val type: Int,
            val label: String?,
            val rawContactId: String
        )

        val groups = mutableListOf<Pair<String, String>>() // id -> title
        val memberships = mutableListOf<Pair<String, String>>() // rawContactId -> groupId
        val rawContacts = mutableListOf<Triple<String, String, String>>() // id, name, type
        val events = mutableListOf<FakeEvent>()
        val structuredNames = mutableMapOf<String, Pair<String?, String?>>() // lookupKey -> (given, family)
        var perContactLookupQueries = 0

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val path = uri.path ?: ""
            return when {
                path == ContactsContract.Groups.CONTENT_URI.path -> {
                    MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
                        for ((id, title) in groups) {
                            addRow(arrayOf<Any?>(id, title))
                        }
                    }
                }
                path == ContactsContract.RawContacts.CONTENT_URI.path -> {
                    MatrixCursor(arrayOf(
                        ContactsContract.RawContacts._ID,
                        ContactsContract.RawContacts.ACCOUNT_NAME,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    )).apply {
                        for ((id, name, type) in rawContacts) {
                            addRow(arrayOf<Any?>(id, name, type))
                        }
                    }
                }
                path == ContactsContract.Data.CONTENT_URI.path -> {
                    val mimeType = selectionArgs?.firstOrNull()
                    if (mimeType == ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE) {
                        MatrixCursor(arrayOf(
                            ContactsContract.Data.LOOKUP_KEY,
                            ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
                            ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME
                        )).apply {
                            for ((lookupKey, names) in structuredNames) {
                                addRow(arrayOf<Any?>(lookupKey, names.first, names.second))
                            }
                        }
                    } else if (mimeType == ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) {
                        MatrixCursor(arrayOf(
                            ContactsContract.Data.RAW_CONTACT_ID,
                            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
                        )).apply {
                            for ((rawId, grpId) in memberships) {
                                addRow(arrayOf<Any?>(rawId, grpId))
                            }
                        }
                    } else {
                        MatrixCursor(arrayOf(
                            BaseColumns._ID,
                            ContactsContract.Data.DISPLAY_NAME,
                            ContactsContract.Data.LOOKUP_KEY,
                            ContactsContract.CommonDataKinds.Event.START_DATE,
                            ContactsContract.CommonDataKinds.Event.TYPE,
                            ContactsContract.CommonDataKinds.Event.LABEL,
                            ContactsContract.Data.RAW_CONTACT_ID
                        )).apply {
                            for (e in events) {
                                addRow(arrayOf<Any?>(e.id, e.displayName, e.lookupKey, e.startDate, e.type, e.label, e.rawContactId))
                            }
                        }
                    }
                }
                path.contains("/contacts/lookup/") -> {
                    perContactLookupQueries++
                    val segments = uri.pathSegments
                    val lookupIdx = segments.indexOf("lookup")
                    val lookupKey = if (lookupIdx >= 0 && lookupIdx + 1 < segments.size) segments[lookupIdx + 1] else ""
                    val namePair = structuredNames[lookupKey]
                    MatrixCursor(arrayOf(
                        ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
                        ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME
                    )).apply {
                        if (namePair != null) {
                            addRow(arrayOf<Any?>(namePair.first, namePair.second))
                        }
                    }
                }
                else -> MatrixCursor(projection ?: arrayOf(BaseColumns._ID))
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private lateinit var context: Context
    private lateinit var birthdayAdapterProvider: BirthdayAdapterProvider
    private lateinit var fakeCalendarProvider: FakeCalendarProvider
    private lateinit var fakeContactsProvider: FakeContactsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        VersionHelper.setFullVersionUnlocked(context, false)

        birthdayAdapterProvider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
        fakeCalendarProvider = Robolectric.buildContentProvider(FakeCalendarProvider::class.java)
            .create(CalendarContract.AUTHORITY)
            .get()
        fakeContactsProvider = Robolectric.buildContentProvider(FakeContactsProvider::class.java)
            .create(ContactsContract.AUTHORITY)
            .get()

        val config = Configuration.Builder()
            .setExecutor(Executors.newSingleThreadExecutor())
            .build()
        try {
            WorkManager.initialize(context, config)
        } catch (_: IllegalStateException) {
            // Already initialized
        }
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    private fun createWorker(action: String?): BirthdayWorker {
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.inputData } returns if (action != null) workDataOf(BirthdayWorker.ACTION to action) else workDataOf()
        return BirthdayWorker(context, params)
    }

    @Test
    fun testCalendarHelperUriGeneration() {
        val uri = CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Events.CONTENT_URI)
        assertNotNull(uri)
        assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
    }

    @Test
    fun testDoWorkSkipsSyncWhenAccountNotActivated() {
        val result = createWorker(BirthdayWorker.ACTION_SYNC).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(fakeCalendarProvider.calendars.isEmpty())
        assertTrue(fakeCalendarProvider.events.isEmpty())
        val lastSync = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
            .getLong("last_sync_timestamp", 0L)
        assertEquals(0L, lastSync)
    }

    @Test
    fun testDoWorkChangeColorUpdatesCalendarColor() {
        val accountHelper = AccountHelper(context)
        accountHelper.addAccountAndSync()
        val calendarId = CalendarHelper.getCalendar(context)
        assertTrue(calendarId >= 1L)

        val newColor = 0xFF00AA55.toInt()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putInt(context.getString(R.string.pref_color_key), newColor)
            .commit()

        val result = createWorker(BirthdayWorker.ACTION_CHANGE_COLOR).doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(newColor, fakeCalendarProvider.calendars[0].second.getAsInteger(CalendarContract.Calendars.CALENDAR_COLOR))
    }

    @Test
    fun testDoWorkForceResyncDeletesAndRecreatesCalendar() {
        AccountHelper(context).addAccountAndSync()
        val initialCalId = CalendarHelper.getCalendar(context)
        assertEquals(1L, initialCalId)

        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("10", "Alice", "lk_alice", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )

        val result = createWorker(BirthdayWorker.ACTION_FORCE_RESYNC).doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(1, fakeCalendarProvider.calendars.size)
        assertEquals(2L, fakeCalendarProvider.calendars[0].first)
        // [currYear - 3 .. currYear + 5] -> 9 yearly event instances
        assertEquals(9, fakeCalendarProvider.events.size)
    }

    @Test
    fun testSyncCreatesEventsRemindersAndHandlesDifferentialUpdates() {
        VersionHelper.setFullVersionUnlocked(context, true)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit()
            .putStringSet(context.getString(R.string.pref_reminders_key), setOf("540"))
            .putStringSet(context.getString(R.string.pref_additional_reminders_key), setOf("1980"))
            .putString(context.getString(R.string.pref_additional_reminders_group_key), "VIP")
            .putStringSet(
                context.getString(R.string.pref_reminder_event_types),
                setOf(ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString())
            )
            .commit()

        AccountHelper(context).addAccountAndSync()

        val currYear = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.YEAR)
        val recentBirthYear = currYear - 1 // Only currYear-1 .. currYear+5 -> 7 events

        fakeContactsProvider.groups.add("10" to "VIP")
        fakeContactsProvider.memberships.add("1" to "10")
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.rawContacts.add(Triple("2", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "VIP Baby", "lk_vip", "$recentBirthYear-06-01", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Normal Couple", "lk_couple", "2015-07-10", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "2")
        )

        val firstResult = createWorker(BirthdayWorker.ACTION_SYNC).doWork()
        assertEquals(ListenableWorker.Result.success(), firstResult)

        // VIP Baby: 7 years * 2 reminders (540 + 1980) = 14 reminders
        // Normal Couple: 9 years * 0 reminders (anniversary excluded from reminder_event_types)
        assertEquals(7 + 9, fakeCalendarProvider.events.size)
        assertEquals(14, fakeCalendarProvider.reminders.size)

        val vipEvents = fakeCalendarProvider.events.filter {
            it.second.getAsString(CalendarContract.Events.CUSTOM_APP_URI)?.endsWith("lk_vip") == true
        }
        assertTrue(vipEvents.all { it.second.getAsInteger(CalendarContract.Events.HAS_ALARM) == 1 })
        val annivEvents = fakeCalendarProvider.events.filter {
            it.second.getAsString(CalendarContract.Events.CUSTOM_APP_URI)?.endsWith("lk_couple") == true
        }
        assertTrue(annivEvents.all { it.second.getAsInteger(CalendarContract.Events.HAS_ALARM) == 0 })

        val eventIdsAfterFirstSync = fakeCalendarProvider.events.map { it.first }.toSet()

        // Second sync with unchanged contacts must keep exact same events (no delete+reinsert)
        val secondResult = createWorker(BirthdayWorker.ACTION_SYNC).doWork()
        assertEquals(ListenableWorker.Result.success(), secondResult)
        assertEquals(eventIdsAfterFirstSync, fakeCalendarProvider.events.map { it.first }.toSet())

        // Remove VIP Baby and change Normal Couple date -> old events deleted, new ones inserted
        fakeContactsProvider.events.clear()
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Normal Couple", "lk_couple", "2015-07-11", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "2")
        )
        val thirdResult = createWorker(BirthdayWorker.ACTION_SYNC).doWork()
        assertEquals(ListenableWorker.Result.success(), thirdResult)
        assertEquals(9, fakeCalendarProvider.events.size)
        assertEquals(0, fakeCalendarProvider.reminders.size)
    }

    @Test
    fun testGetContactsEventsReturnsNullWithoutPermissionAndDeduplicatesEvents() {
        val mockCr = mockk<ContentResolver>(relaxed = true)
        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", "a@b.com", "com.google"))
        }
        every { mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any()) } returns rawContactsCursor

        val dupEventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "John Doe", "lk_john", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("2", "John Doe", "lk_john", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns dupEventsCursor

        val worker = createWorker(BirthdayWorker.ACTION_SYNC)
        val cursor = worker.getContactsEvents(context, mockCr)
        assertNotNull(cursor)
        assertEquals(1, cursor.count)
        cursor.close()

        shadowOf(context as Application).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertNull(worker.getContactsEvents(context, mockCr))
    }

    @Test
    fun testParseEventDateStringSupportsAllFormatsAndInvalidInputs() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        fun parse(dateStr: String?): BirthdayWorker.ParsedEventDate? {
            return worker.parseEventDateString(context, dateStr, "Test") as? BirthdayWorker.ParsedEventDate
        }

        fun parseToCal(dateStr: String?): Calendar? {
            val date = parse(dateStr)?.toDate() ?: return null
            return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
        }

        // Standard ISO formats
        parseToCal("1990-05-15")!!.let {
            assertEquals(1990, it.get(Calendar.YEAR))
            assertEquals(Calendar.MAY, it.get(Calendar.MONTH))
            assertEquals(15, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("--03-20")!!.let {
            assertEquals(1700, it.get(Calendar.YEAR))
            assertEquals(Calendar.MARCH, it.get(Calendar.MONTH))
            assertEquals(20, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("19851231")!!.let {
            assertEquals(1985, it.get(Calendar.YEAR))
            assertEquals(Calendar.DECEMBER, it.get(Calendar.MONTH))
            assertEquals(31, it.get(Calendar.DAY_OF_MONTH))
        }

        // US MM/dd formats when preferDDSlashMM = false
        prefs.edit().putBoolean(context.getString(R.string.pref_prefer_dd_slash_mm_key), false).commit()
        parseToCal("04/25/1992")!!.let {
            assertEquals(1992, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("04/25")!!.let {
            assertEquals(1700, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }

        // European dd/MM and dot formats when preferDDSlashMM = true
        prefs.edit().putBoolean(context.getString(R.string.pref_prefer_dd_slash_mm_key), true).commit()
        parseToCal("25.04.1992")!!.let {
            assertEquals(1992, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("1992.04.25")!!.let {
            assertEquals(1992, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("25/04/1992")!!.let {
            assertEquals(1992, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }
        parseToCal("25/04")!!.let {
            assertEquals(1700, it.get(Calendar.YEAR))
            assertEquals(Calendar.APRIL, it.get(Calendar.MONTH))
            assertEquals(25, it.get(Calendar.DAY_OF_MONTH))
        }
        assertNotNull(parse("--02-29"))

        // Raw timestamp in millis
        assertNotNull(parse("642729600000"))

        // Empty / invalid
        assertNull(parse(""))
        assertNull(parse(null))
        assertNull(parse("not-a-date"))
        assertNull(parse("1990-02-30"))
    }

    @Test
    fun testParseEventDateStringRejectsTrailingTextButAcceptsTime() {
        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        fun parse(dateStr: String): BirthdayWorker.ParsedEventDate? {
            return worker.parseEventDateString(context, dateStr, "Test") as? BirthdayWorker.ParsedEventDate
        }

        assertNull(parse("1990-05-12 junk"))
        assertNull(parse("12.05.1990x"))

        val withTime = parse("1990-05-12T10:00:00Z")!!
        assertEquals(1990, withTime.birthYear())
        assertEquals(java.time.MonthDay.of(5, 12), withTime.monthDay())

        val withSpaceTime = parse("1990-05-12 10:00")!!
        assertEquals(1990, withSpaceTime.birthYear())
    }

    @Test
    fun testParseEventDateStringKeepsAgeForTwoDigitYears() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(context.getString(R.string.pref_prefer_dd_slash_mm_key), false)
            .commit()
        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        val parsed = worker.parseEventDateString(context, "05/12/90", "Test") as BirthdayWorker.ParsedEventDate
        assertTrue(parsed.hasYear())
        assertEquals(1990, parsed.birthYear())
        assertEquals(java.time.MonthDay.of(5, 12), parsed.monthDay())
    }

    @Test
    fun testPivotTwoDigitYear() {
        assertEquals(1990, BirthdayWorker.pivotTwoDigitYear(90, 2026))
        assertEquals(2026, BirthdayWorker.pivotTwoDigitYear(26, 2026))
        assertEquals(1927, BirthdayWorker.pivotTwoDigitYear(27, 2026))
        assertEquals(2000, BirthdayWorker.pivotTwoDigitYear(0, 2026))
        // Four-digit years are left untouched
        assertEquals(1990, BirthdayWorker.pivotTwoDigitYear(1990, 2026))
    }

    @Test
    fun testLeapYearBirthdayShiftToMarchFirstInNonLeapYears() {
        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        val dateWithYear = worker.parseEventDateString(context, "2000-02-29", "Test") as BirthdayWorker.ParsedEventDate
        val dateWithoutYear = worker.parseEventDateString(context, "--02-29", "Test") as BirthdayWorker.ParsedEventDate

        for (parsedDate in listOf(dateWithYear, dateWithoutYear)) {
            // Leap year 2024: Should be February 29th
            val millis2024 = parsedDate.getDtStartForYear(2024)
            val cal2024 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis2024 }
            assertEquals(2024, cal2024.get(Calendar.YEAR))
            assertEquals(Calendar.FEBRUARY, cal2024.get(Calendar.MONTH))
            assertEquals(29, cal2024.get(Calendar.DAY_OF_MONTH))

            // Non-leap year 2025: Should be shifted to March 1st
            val millis2025 = parsedDate.getDtStartForYear(2025)
            val cal2025 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis2025 }
            assertEquals(2025, cal2025.get(Calendar.YEAR))
            assertEquals(Calendar.MARCH, cal2025.get(Calendar.MONTH))
            assertEquals(1, cal2025.get(Calendar.DAY_OF_MONTH))

            // Leap year 2028: Should be February 29th
            val millis2028 = parsedDate.getDtStartForYear(2028)
            val cal2028 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis2028 }
            assertEquals(2028, cal2028.get(Calendar.YEAR))
            assertEquals(Calendar.FEBRUARY, cal2028.get(Calendar.MONTH))
            assertEquals(29, cal2028.get(Calendar.DAY_OF_MONTH))
        }
    }

    @Test
    fun testGenerateTitleFormattingJubileeAndNameOrder() {
        VersionHelper.setFullVersionUnlocked(context, true)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit()
            .putBoolean(context.getString(R.string.pref_title_enable_key), true)
            .putBoolean(context.getString(R.string.pref_jubilee_enable_key), true)
            .putString(context.getString(R.string.pref_title_birthday_with_age_key), "{FIRSTNAME} ({NAME}) turns {AGE}")
            .putString(context.getString(R.string.pref_title_custom_without_age_key), "{LABEL}: {NAME}")
            .putString(context.getString(R.string.pref_title_other_without_age_key), "Other: {NAME}")
            .putString(context.getString(R.string.pref_jubilee_years_key), "30, 50")
            .commit()

        fakeContactsProvider.structuredNames["lk_max"] = "Max" to "Mustermann"

        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        val cursor = MatrixCursor(arrayOf(ContactsContract.CommonDataKinds.Event.LABEL)).apply {
            addRow(arrayOf<Any?>("Namenstag"))
            addRow(arrayOf<Any?>(null))
        }
        cursor.moveToFirst()

        // Jubilee year 30 with useLastNameFirst = true
        val jubileeTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY,
            cursor,
            0,
            true,
            "Max Mustermann",
            30,
            "lk_max",
            mutableMapOf<String, String>(),
            mutableMapOf<String, String>(),
            true
        ) as String
        assertEquals("\uD83C\uDF89 Max (Mustermann, Max) turns 30", jubileeTitle)

        // Non-jubilee year 31 with useLastNameFirst = false
        val normalTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY,
            cursor,
            0,
            true,
            "Max Mustermann",
            31,
            "lk_max",
            mutableMapOf<String, String>(),
            mutableMapOf<String, String>(),
            false
        ) as String
        assertEquals("Max (Max Mustermann) turns 31", normalTitle)

        // Custom event with label
        val customTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM,
            cursor,
            0,
            false,
            "Max Mustermann",
            0,
            "lk_max",
            mutableMapOf<String, String>(),
            mutableMapOf<String, String>(),
            false
        ) as String
        assertEquals("Namenstag: Max Mustermann", customTitle)

        // Custom event with null label falls back to TYPE_OTHER
        cursor.moveToNext()
        val customFallbackTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM,
            cursor,
            0,
            false,
            "Max Mustermann",
            0,
            "lk_max",
            mutableMapOf<String, String>(),
            mutableMapOf<String, String>(),
            false
        ) as String
        assertEquals("Other: Max Mustermann", customFallbackTitle)

        // Empty display name returns null
        val emptyTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY,
            cursor,
            0,
            false,
            "",
            0,
            "lk_max",
            mutableMapOf<String, String>(),
            mutableMapOf<String, String>(),
            false
        )
        assertNull(emptyTitle)
        cursor.close()
    }

    @Test
    fun testSyncSkipsContactsWithoutDisplayName() {
        AccountHelper(context).addAccountAndSync()

        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.rawContacts.add(Triple("2", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", null, "lk_nameless", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Alice", "lk_alice", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "2")
        )

        val result = createWorker(BirthdayWorker.ACTION_SYNC).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        // Only Alice's 9 yearly instances; the nameless contact is skipped without aborting the sync
        assertEquals(9, fakeCalendarProvider.events.size)
        assertTrue(fakeCalendarProvider.events.all {
            it.second.getAsString(CalendarContract.Events.CUSTOM_APP_URI)?.endsWith("lk_alice") == true
        })
        val lastSync = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
            .getLong("last_sync_timestamp", 0L)
        assertTrue(lastSync > 0L)
    }

    @Test
    fun testStoppedWorkerDoesNotWriteEvents() {
        // Add the account directly so that no background sync is enqueued.
        addAccountWithoutSync()
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )

        val worker = io.mockk.spyk(createWorker(BirthdayWorker.ACTION_SYNC))
        every { worker.isStopped } returns true

        worker.doWork()

        assertTrue(fakeCalendarProvider.events.isEmpty())
        val lastSync = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
            .getLong("last_sync_timestamp", 0L)
        assertEquals(0L, lastSync)
    }

    private fun addAccountWithoutSync() {
        android.accounts.AccountManager.get(context).addAccountExplicitly(
            android.accounts.Account(
                fr.heinisch.birthdayadapter.util.Constants.getAccountName(context),
                context.getString(R.string.account_type)
            ),
            null,
            null
        )
    }

    @Test
    fun testFailedInsertKeepsOldEventsAndRequestsRetry() {
        addAccountWithoutSync()
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())
        assertEquals(9, fakeCalendarProvider.events.size)
        val oldEventIds = fakeCalendarProvider.events.map { it.first }.toSet()
        val syncPrefs = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
        val firstTimestamp = syncPrefs.getLong("last_sync_timestamp", 0L)
        assertTrue(firstTimestamp > 0L)

        // The date changes, so all events must be replaced, but the calendar refuses inserts.
        fakeContactsProvider.events.clear()
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-06-21", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        fakeCalendarProvider.failEventInserts = true
        syncPrefs.edit().putLong("last_sync_timestamp", 1L).commit()

        val result = createWorker(BirthdayWorker.ACTION_SYNC).doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        // Old events must not be deleted when the new ones could not be written
        assertEquals(oldEventIds, fakeCalendarProvider.events.map { it.first }.toSet())
        assertEquals(1L, syncPrefs.getLong("last_sync_timestamp", 0L))
    }

    @Test
    fun testDeletesAreSplitIntoBoundedBatches() {
        addAccountWithoutSync()
        val contacts = 30 // 30 contacts * 9 years = 270 events
        for (i in 1..contacts) {
            fakeContactsProvider.rawContacts.add(Triple("$i", "a@b.com", "com.google"))
            fakeContactsProvider.events.add(
                FakeContactsProvider.FakeEvent("$i", "Contact $i", "lk_$i", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "$i")
            )
        }
        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())
        assertEquals(contacts * 9, fakeCalendarProvider.events.size)

        // Remove every contact: all 270 events must be deleted
        fakeContactsProvider.events.clear()
        fakeCalendarProvider.batchSizes.clear()
        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())

        assertTrue(fakeCalendarProvider.events.isEmpty())
        assertTrue("Expected the deletes to be split", fakeCalendarProvider.batchSizes.size >= 2)
        assertTrue(fakeCalendarProvider.batchSizes.all { it <= 200 })
    }

    @Test
    fun testForceResyncWaitsForRunningSyncBeforeDeletingCalendar() {
        addAccountWithoutSync()
        assertEquals(1L, CalendarHelper.getCalendar(context))

        val worker = createWorker(BirthdayWorker.ACTION_FORCE_RESYNC)
        var result: ListenableWorker.Result? = null
        val workerThread = Thread { result = worker.doWork() }
        synchronized(BirthdayWorker.sSyncLock) {
            // Simulate another sync holding the lock
            workerThread.start()
            Thread.sleep(300)
            // The calendar must not be deleted while another sync holds the lock
            assertEquals(1, fakeCalendarProvider.calendars.size)
            assertEquals(1L, fakeCalendarProvider.calendars[0].first)
        }
        workerThread.join(10_000)

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(1, fakeCalendarProvider.calendars.size)
        assertEquals(2L, fakeCalendarProvider.calendars[0].first)
    }

    @Test
    fun testStructuredNamesAreLoadedWithOneQuery() {
        addAccountWithoutSync()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(context.getString(R.string.pref_name_format_key), true)
            .commit()
        for (i in 1..5) {
            fakeContactsProvider.rawContacts.add(Triple("$i", "a@b.com", "com.google"))
            fakeContactsProvider.events.add(
                FakeContactsProvider.FakeEvent("$i", "First$i Last$i", "lk_$i", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "$i")
            )
            fakeContactsProvider.structuredNames["lk_$i"] = "First$i" to "Last$i"
        }

        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())

        assertEquals(0, fakeContactsProvider.perContactLookupQueries)
        assertTrue(fakeCalendarProvider.events.any {
            it.second.getAsString(CalendarContract.Events.TITLE)?.contains("Last3, First3") == true
        })
    }

    @Test
    fun testContactMappingsAreCreatedOncePerContactAndPruned() {
        addAccountWithoutSync()
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.rawContacts.add(Triple("2", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Bob", "lk_bob", "1985-03-02", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "2")
        )

        fun mappedLookupKeys(): List<String> {
            val keys = mutableListOf<String>()
            context.contentResolver.query(
                BirthdayAdapterContract.ContactMapping.CONTENT_URI,
                arrayOf(BirthdayAdapterContract.ContactMappingColumns.LOOKUP_KEY),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) keys.add(cursor.getString(0))
            }
            return keys
        }

        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())
        assertEquals(listOf("lk_alice", "lk_bob"), mappedLookupKeys().sorted())

        fakeContactsProvider.events.removeAll { it.lookupKey == "lk_bob" }
        assertEquals(ListenableWorker.Result.success(), createWorker(BirthdayWorker.ACTION_SYNC).doWork())
        assertEquals(listOf("lk_alice"), mappedLookupKeys())
    }

    @Test
    fun testSummarizeContactsEventsDetectsCustomEvents() {
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-06-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        var summary = BirthdayWorker.summarizeContactsEvents(context)
        assertTrue(summary.hasEvents)
        assertFalse(summary.hasCustomEvents)

        // Anniversaries are not custom events with a custom label
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Alice", "lk_alice", "2015-07-10", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "1")
        )
        summary = BirthdayWorker.summarizeContactsEvents(context)
        assertTrue(summary.hasEvents)
        assertFalse(summary.hasCustomEvents)

        // Custom event with custom label ("Namenstag")
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("3", "Alice", "lk_alice", "2015-08-15", ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, "Namenstag", "1")
        )
        summary = BirthdayWorker.summarizeContactsEvents(context)
        assertTrue(summary.hasEvents)
        assertTrue(summary.hasCustomEvents)
    }

    @Test
    fun testEmptyCustomLabelLeadsToIgnoringCustomEventType() {
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        // Custom events with empty or whitespace-only custom labels
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "2015-08-15", ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, "", "1")
        )
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("2", "Bob", "lk_bob", "2015-09-20", ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, "   ", "1")
        )

        val summary = BirthdayWorker.summarizeContactsEvents(context)
        assertTrue(summary.hasEvents)
        assertFalse("Empty or whitespace custom label must not be detected as a custom event type", summary.hasCustomEvents)

        // Verify title generation falls back to TYPE_OTHER when custom label is missing/empty
        val worker = createWorker(BirthdayWorker.ACTION_SYNC)
        val cursor = MatrixCursor(arrayOf(ContactsContract.CommonDataKinds.Event.LABEL)).apply {
            addRow(arrayOf<Any?>(""))
        }
        cursor.moveToFirst()

        val fallbackTitle = worker.generateTitle(
            context,
            ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM,
            cursor,
            0,
            false,
            "Alice",
            0,
            "lk_alice",
            mutableMapOf(),
            mutableMapOf(),
            false
        )
        val expectedOtherTitle = fr.heinisch.birthdayadapter.util.PreferencesHelper
            .getLabel(context, ContactsContract.CommonDataKinds.Event.TYPE_OTHER, false)
            .replace("{NAME}", "Alice")
        assertEquals(expectedOtherTitle, fallbackTitle)
        cursor.close()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun testSyncOnAndroid10WithForegroundProgressNotification() {
        addAccountWithoutSync()
        fakeContactsProvider.rawContacts.add(Triple("1", "account@test.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Alice", "lk_alice", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )

        val worker = createWorker(BirthdayWorker.ACTION_SYNC)

        // 1. Verify ForegroundInfo is generated for Android 10 with ongoing status progress notification
        val foregroundInfo = worker.getForegroundInfo()
        assertNotNull("ForegroundInfo must be present on Android 10", foregroundInfo)
        assertEquals(3105, foregroundInfo.notificationId)
        assertNotNull("Notification must be present in ForegroundInfo", foregroundInfo.notification)

        // 2. Verify NotificationChannel was created
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val channel = notificationManager.getNotificationChannel("birthday_sync_channel")
        assertNotNull("Sync notification channel must be created on Android 10", channel)
        assertEquals(context.getString(R.string.notification_channel_name), channel.name)

        // 3. Execute doWork() on Android 10 and verify successful sync completion
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Events should be inserted into calendar on Android 10", fakeCalendarProvider.events.isNotEmpty())
        assertTrue(fakeCalendarProvider.events[0].second.getAsString(CalendarContract.Events.TITLE).contains("Alice"))
    }

    @Test
    fun testWarningsDoNotContainContactDetails() {
        addAccountWithoutSync()
        fakeContactsProvider.rawContacts.add(Triple("1", "a@b.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "Secret Person", "lk_secret", "not-a-date", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        org.robolectric.shadows.ShadowLog.clear()

        createWorker(BirthdayWorker.ACTION_SYNC).doWork()

        val releaseLogs = org.robolectric.shadows.ShadowLog.getLogs()
            .filter { it.type >= android.util.Log.WARN }
            .joinToString("\n") { it.msg ?: "" }
        assertTrue(releaseLogs.contains("Could not parse a contact date"))
        assertFalse(releaseLogs.contains("Secret Person"))
        assertFalse(releaseLogs.contains("not-a-date"))
    }

    @Test
    fun testHasContactsEventsToSyncReturnsFalseWhenPermissionDenied() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(BirthdayWorker.hasContactsEventsToSync(context))
    }

    @Test
    fun testHasContactsEventsToSyncReturnsFalseWhenNoEvents() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        fakeContactsProvider.events.clear()
        assertFalse(BirthdayWorker.hasContactsEventsToSync(context))
    }

    @Test
    fun testHasContactsEventsToSyncReturnsTrueWhenEventsExist() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        fakeContactsProvider.events.clear()
        fakeContactsProvider.rawContacts.clear()
        fakeContactsProvider.rawContacts.add(Triple("1", "account@test.com", "com.google"))
        fakeContactsProvider.events.add(
            FakeContactsProvider.FakeEvent("1", "John", "lk_john", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1")
        )
        assertTrue(BirthdayWorker.hasContactsEventsToSync(context))
    }
}

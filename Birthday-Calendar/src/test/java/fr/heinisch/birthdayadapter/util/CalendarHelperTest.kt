package fr.heinisch.birthdayadapter.util

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CalendarHelperTest {

    private class FakeCalendarProvider : ContentProvider() {
        private var nextCalId = 1L
        val calendars = mutableListOf<Pair<Long, ContentValues>>()
        val events = mutableListOf<Pair<Long, ContentValues>>()
        var lastEventsDeleteSelection: String? = null

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))
            if (uri.path == CalendarContract.Calendars.CONTENT_URI.path) {
                for ((id, _) in calendars) {
                    cursor.addRow(arrayOf(id))
                }
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            return if (uri.path == CalendarContract.Calendars.CONTENT_URI.path) {
                val id = nextCalId++
                calendars.add(id to (values ?: ContentValues()))
                ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id)
            } else {
                val id = (events.size + 1).toLong()
                events.add(id to (values ?: ContentValues()))
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
            }
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            return when (uri.path) {
                CalendarContract.Calendars.CONTENT_URI.path -> {
                    val count = calendars.size
                    calendars.clear()
                    events.clear()
                    count
                }
                CalendarContract.Events.CONTENT_URI.path -> {
                    lastEventsDeleteSelection = selection
                    val count = events.size
                    events.clear()
                    count
                }
                else -> 0
            }
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            return operations.map { op ->
                ContentProviderResult(insert(op.uri, ContentValues()))
            }.toTypedArray()
        }
    }

    private lateinit var context: Context
    private lateinit var fakeProvider: FakeCalendarProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        fakeProvider = Robolectric.buildContentProvider(FakeCalendarProvider::class.java)
            .create(CalendarContract.AUTHORITY)
            .get()
    }

    @Test
    fun testGetBirthdayAdapterUri() {
        val uri = CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Calendars.CONTENT_URI)
        assertNotNull(uri)
        assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
        assertEquals(Constants.getAccountName(context), uri.getQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME))
        assertEquals(context.getString(R.string.account_type), uri.getQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE))
    }

    @Test
    fun testGetCalendarReturnsMinusOneWithoutPermissions() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertEquals(-1L, CalendarHelper.getCalendar(context))

        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
        shadowOf(context as Application).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        assertEquals(-1L, CalendarHelper.getCalendar(context))
    }

    @Test
    fun testGetCalendarCreatesOnceAndReusesExistingCalendar() {
        val firstId = CalendarHelper.getCalendar(context)
        assertTrue(firstId >= 1L)
        assertEquals(1, fakeProvider.calendars.size)

        val secondId = CalendarHelper.getCalendar(context)
        assertEquals(firstId, secondId)
        assertEquals(1, fakeProvider.calendars.size)
    }

    @Test
    fun testDeleteCalendarRespectsPermissionsAndDeletesExistingCalendar() {
        CalendarHelper.getCalendar(context)
        assertEquals(1, fakeProvider.calendars.size)

        shadowOf(context as Application).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        CalendarHelper.deleteCalendar(context)
        assertEquals(1, fakeProvider.calendars.size)

        shadowOf(context as Application).grantPermissions(Manifest.permission.WRITE_CALENDAR)
        CalendarHelper.deleteCalendar(context)
        assertEquals(0, fakeProvider.calendars.size)
    }

    @Test
    fun testClearAllEventsRespectsPermissionsAndClearsEvents() {
        fakeProvider.events.add(1L to ContentValues())
        fakeProvider.events.add(2L to ContentValues())

        shadowOf(context as Application).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        CalendarHelper.clearAllEvents(context)
        assertEquals(2, fakeProvider.events.size)

        shadowOf(context as Application).grantPermissions(Manifest.permission.WRITE_CALENDAR)
        CalendarHelper.clearAllEvents(context)
        assertEquals(0, fakeProvider.events.size)
        assertEquals("1", fakeProvider.lastEventsDeleteSelection)
    }
}

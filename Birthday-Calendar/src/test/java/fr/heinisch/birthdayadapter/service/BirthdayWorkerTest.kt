package fr.heinisch.birthdayadapter.service

import android.accounts.Account
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.provider.BaseColumns
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkerParameters
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.provider.ProviderHelper
import fr.heinisch.birthdayadapter.util.CalendarHelper
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BirthdayWorkerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
        Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java).create(BirthdayAdapterContract.CONTENT_AUTHORITY)
    }

    @Test
    fun testCalendarHelperUriGeneration() {
        val uri = CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Events.CONTENT_URI)
        assertNotNull(uri)
        assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
    }

    @Test
    fun testGroupFilteringExcludesFilteredGroupBirthdays() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        // 1. Enable group filtering in preferences
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        // 2. Blacklist group "Family" for account "test@example.com"
        val testAccount = Account("test@example.com", "com.google")
        val blacklist = HashMap<Account, HashSet<String>>()
        blacklist[testAccount] = hashSetOf("Family")
        ProviderHelper.setAccountBlacklist(context, blacklist)

        // 3. Mock Groups query
        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf("1", "Family"))
        }
        every {
            mockCr.query(
                eq(ContactsContract.Groups.CONTENT_URI),
                any(),
                any(),
                any(),
                any()
            )
        } returns groupsCursor

        // 4. Mock Group Membership query
        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "1")) // RawContact 1 belongs to Group 1 ("Family")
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

        // 5. Mock RawContacts query
        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
            addRow(arrayOf<Any?>("2", testAccount.name, testAccount.type))
        }
        every {
            mockCr.query(
                eq(ContactsContract.RawContacts.CONTENT_URI),
                any(),
                any(),
                any(),
                any()
            )
        } returns rawContactsCursor

        // 6. Mock Events (Birthdays) query
        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Alice FamilyMember", "lookup_alice", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("102", "Bob Friend", "lookup_bob", "1992-08-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "2"))
        }
        every {
            mockCr.query(
                eq(ContactsContract.Data.CONTENT_URI),
                any(),
                any(),
                match { it != null && it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) },
                any()
            )
        } returns eventsCursor

        // 7. Run BirthdayWorker.getContactsEvents with mockCr
        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            val displayName = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME))
            names.add(displayName)
        }
        cursor.close()

        // Alice is in "Family" (blacklisted) -> excluded.
        // Bob has no group -> included.
        assertEquals(listOf("Bob Friend"), names)
    }

    @Test
    fun testGroupFilteringDisabledIncludesAllBirthdays() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        // 1. Disable group filtering in preferences
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), false).commit()

        // 2. Blacklist group "Family" for account "test@example.com"
        val testAccount = Account("test@example.com", "com.google")
        val blacklist = HashMap<Account, HashSet<String>>()
        blacklist[testAccount] = hashSetOf("Family")
        ProviderHelper.setAccountBlacklist(context, blacklist)

        // 3. Mock Groups query
        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf("1", "Family"))
        }
        every {
            mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any())
        } returns groupsCursor

        // 4. Mock Group Membership query
        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "1"))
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

        // 5. Mock RawContacts query
        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
            addRow(arrayOf<Any?>("2", testAccount.name, testAccount.type))
        }
        every {
            mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any())
        } returns rawContactsCursor

        // 6. Mock Events (Birthdays) query
        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Alice FamilyMember", "lookup_alice", "1990-05-15", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("102", "Bob Friend", "lookup_bob", "1992-08-20", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "2"))
        }
        every {
            mockCr.query(
                eq(ContactsContract.Data.CONTENT_URI),
                any(),
                any(),
                match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) },
                any()
            )
        } returns eventsCursor

        // 7. Run BirthdayWorker.getContactsEvents
        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            val displayName = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME))
            names.add(displayName)
        }
        cursor.close()

        // When group filtering is disabled, group blacklisting is ignored -> both Alice and Bob are included
        assertEquals(listOf("Alice FamilyMember", "Bob Friend"), names)
    }
}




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
import fr.heinisch.birthdayadapter.provider.ProviderHelper
import fr.heinisch.birthdayadapter.util.Constants
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GroupFilterTest {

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
    fun testGroupFilteringExcludesExcludedGroupBirthdays() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        val testAccount = Account("test@example.com", "com.google")
        val excludedGroups = HashMap<Account, HashSet<String>>()
        excludedGroups[testAccount] = hashSetOf("Family")
        ProviderHelper.setAccountBlacklist(context, excludedGroups)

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

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            val displayName = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME))
            names.add(displayName)
        }
        cursor.close()

        assertEquals(listOf("Bob Friend"), names)
    }

    @Test
    fun testGroupFilteringDisabledIncludesAllBirthdays() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), false).commit()

        val testAccount = Account("test@example.com", "com.google")
        val excludedGroups = HashMap<Account, HashSet<String>>()
        excludedGroups[testAccount] = hashSetOf("Family")
        ProviderHelper.setAccountBlacklist(context, excludedGroups)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf("1", "Family"))
        }
        every {
            mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any())
        } returns groupsCursor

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

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            val displayName = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME))
            names.add(displayName)
        }
        cursor.close()

        assertEquals(listOf("Alice FamilyMember", "Bob Friend"), names)
    }

    @Test
    fun testContactInMultipleGroupsSyncedIfOneGroupActive() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        val testAccount = Account("test@example.com", "com.google")
        val excludedGroups = HashMap<Account, HashSet<String>>()
        excludedGroups[testAccount] = hashSetOf("ExcludedGroup")
        ProviderHelper.setAccountBlacklist(context, excludedGroups)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf<Any?>("1", "ExcludedGroup"))
            addRow(arrayOf<Any?>("2", "ActiveGroup"))
        }
        every { mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any()) } returns groupsCursor

        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "1"))
            addRow(arrayOf<Any?>("1", "2"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) }, any())
        } returns membershipCursor

        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
        }
        every { mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any()) } returns rawContactsCursor

        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Charlie MultiGroup", "lookup_charlie", "1985-03-10", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns eventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            names.add(cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME)))
        }
        cursor.close()

        assertEquals(listOf("Charlie MultiGroup"), names)
    }

    @Test
    fun testUngroupedContactControlledByNoGroupExclusion() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        val testAccount = Account("test@example.com", "com.google")
        val excludedGroups = HashMap<Account, HashSet<String>>()
        excludedGroups[testAccount] = hashSetOf(Constants.GROUP_TITLE_NO_GROUP)
        ProviderHelper.setAccountBlacklist(context, excludedGroups)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE))
        every { mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any()) } returns groupsCursor

        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        ))
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) }, any())
        } returns membershipCursor

        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
        }
        every { mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any()) } returns rawContactsCursor

        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "David Ungrouped", "lookup_david", "1995-11-01", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns eventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val names = mutableListOf<String>()
        while (cursor.moveToNext()) {
            names.add(cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME)))
        }
        cursor.close()

        assertEquals(0, names.size)
    }

    @Test
    fun testMultipleEventTypesExcludedForExcludedGroup() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.pref_group_filtering_key), true).commit()

        val testAccount = Account("test@example.com", "com.google")
        val excludedGroups = HashMap<Account, HashSet<String>>()
        excludedGroups[testAccount] = hashSetOf("Work")
        ProviderHelper.setAccountBlacklist(context, excludedGroups)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf<Any?>("10", "Work"))
        }
        every { mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any()) } returns groupsCursor

        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "10"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) }, any())
        } returns membershipCursor

        val rawContactsCursor = MatrixCursor(arrayOf(
            ContactsContract.RawContacts._ID,
            ContactsContract.RawContacts.ACCOUNT_NAME,
            ContactsContract.RawContacts.ACCOUNT_TYPE
        )).apply {
            addRow(arrayOf<Any?>("1", testAccount.name, testAccount.type))
        }
        every { mockCr.query(eq(ContactsContract.RawContacts.CONTENT_URI), any(), any(), any(), any()) } returns rawContactsCursor

        val eventsCursor = MatrixCursor(arrayOf(
            BaseColumns._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.TYPE,
            ContactsContract.CommonDataKinds.Event.LABEL,
            ContactsContract.Data.RAW_CONTACT_ID
        )).apply {
            addRow(arrayOf<Any?>("101", "Eve Colleague", "lookup_eve", "1980-01-01", ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY, null, "1"))
            addRow(arrayOf<Any?>("102", "Eve Colleague", "lookup_eve", "2010-06-15", ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY, null, "1"))
            addRow(arrayOf<Any?>("103", "Eve Colleague", "lookup_eve", "2015-09-20", ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM, "CustomEvent", "1"))
            addRow(arrayOf<Any?>("104", "Eve Colleague", "lookup_eve", "2018-12-12", ContactsContract.CommonDataKinds.Event.TYPE_OTHER, "OtherEvent", "1"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) }, any())
        } returns eventsCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val cursor = worker.getContactsEvents(context, mockCr)

        assertNotNull(cursor)
        val eventCount = cursor.count
        cursor.close()

        assertEquals(0, eventCount)
    }

    @Test
    fun testGroupListingIncludesAllGroupsAndNoGroup() {
        val mockCr = mockk<ContentResolver>(relaxed = true)

        val groupsCursor = MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
            addRow(arrayOf<Any?>("1", "Friends"))
            addRow(arrayOf<Any?>("2", "Work"))
        }
        every { mockCr.query(eq(ContactsContract.Groups.CONTENT_URI), any(), any(), any(), any()) } returns groupsCursor

        val membershipCursor = MatrixCursor(arrayOf(
            ContactsContract.Data.RAW_CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        )).apply {
            addRow(arrayOf<Any?>("1", "1"))
            addRow(arrayOf<Any?>("2", "2"))
        }
        every {
            mockCr.query(eq(ContactsContract.Data.CONTENT_URI), any(), any(), match { it.contains(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) }, any())
        } returns membershipCursor

        val worker = BirthdayWorker(context, mockk<WorkerParameters>(relaxed = true))
        val groupTitlesMap = worker.getRawContactGroupTitles(mockCr)

        assertNotNull(groupTitlesMap)
        assertTrue(groupTitlesMap.values.flatten().contains("Friends"))
        assertTrue(groupTitlesMap.values.flatten().contains("Work"))
    }
}

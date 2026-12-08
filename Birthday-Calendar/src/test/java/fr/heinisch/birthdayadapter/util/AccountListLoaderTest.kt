package fr.heinisch.birthdayadapter.util

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AuthenticatorDescription
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.BuildConfig
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import fr.heinisch.birthdayadapter.provider.ProviderHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AccountListLoaderTest {

    private class FakeContactsProvider : ContentProvider() {
        val rawContacts = mutableListOf<Triple<String, String, String>>() // id, name, type
        val groups = mutableListOf<Triple<String, String, String>>() // id, title, accountName
        val dataRows = mutableListOf<Triple<String, String, String?>>() // rawContactId, mimeType, groupRowId

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            return when (uri.path) {
                ContactsContract.RawContacts.CONTENT_URI.path -> {
                    val filterType = selectionArgs?.getOrNull(0)
                    val filterName = selectionArgs?.getOrNull(1)
                    MatrixCursor(arrayOf(
                        ContactsContract.RawContacts._ID,
                        ContactsContract.RawContacts.ACCOUNT_NAME,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    )).apply {
                        for ((id, name, type) in rawContacts) {
                            if (filterType == null || (type == filterType && name == filterName)) {
                                addRow(arrayOf<Any?>(id, name, type))
                            }
                        }
                    }
                }
                ContactsContract.Groups.CONTENT_URI.path -> {
                    val filterName = selectionArgs?.getOrNull(1)
                    MatrixCursor(arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE)).apply {
                        for ((id, title, accountName) in groups) {
                            if (filterName == null || accountName == filterName) {
                                addRow(arrayOf<Any?>(id, title))
                            }
                        }
                    }
                }
                ContactsContract.Data.CONTENT_URI.path -> {
                    val filterName = selectionArgs?.getOrNull(1)
                    val matchingRawIds = rawContacts.filter { filterName == null || it.second == filterName }.map { it.first }.toSet()
                    MatrixCursor(arrayOf(
                        ContactsContract.Data.RAW_CONTACT_ID,
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
                    )).apply {
                        for ((rawId, mimeType, groupId) in dataRows) {
                            if (rawId in matchingRawIds) {
                                addRow(arrayOf<Any?>(rawId, mimeType, groupId))
                            }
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
    private lateinit var fakeContactsProvider: FakeContactsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(android.Manifest.permission.READ_CONTACTS)

        birthdayAdapterProvider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
        fakeContactsProvider = Robolectric.buildContentProvider(FakeContactsProvider::class.java)
            .create(ContactsContract.AUTHORITY)
            .get()
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    @Test
    fun testLoadInBackgroundFiltersOwnAccountLoadsGroupsAndAppliesBlacklist() {
        val shadowAm = shadowOf(AccountManager.get(context))
        shadowAm.addAuthenticator(AuthenticatorDescription("com.google", context.packageName, R.string.app_name, R.mipmap.ic_launcher, 0, 0))
        shadowAm.addAuthenticator(AuthenticatorDescription("com.local", context.packageName, R.string.app_name, R.mipmap.ic_launcher, 0, 0))
        shadowAm.addAuthenticator(AuthenticatorDescription(BuildConfig.APPLICATION_ID, context.packageName, R.string.app_name, R.mipmap.ic_launcher, 0, 0))

        val googleAcc = Account("alice@gmail.com", "com.google")
        val localAcc = Account("Phone", "com.local")

        // Own birthday-adapter account must be skipped
        fakeContactsProvider.rawContacts.add(Triple("99", "Birthday Adapter", BuildConfig.APPLICATION_ID))
        // Google account: 2 contacts (one in Friends, one ungrouped), 1 birthday event
        fakeContactsProvider.rawContacts.add(Triple("1", googleAcc.name, googleAcc.type))
        fakeContactsProvider.rawContacts.add(Triple("2", googleAcc.name, googleAcc.type))
        fakeContactsProvider.groups.add(Triple("10", "Friends", googleAcc.name))
        fakeContactsProvider.groups.add(Triple("11", "System Group: My Contacts", googleAcc.name))
        fakeContactsProvider.dataRows.add(Triple("1", ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, "10"))
        fakeContactsProvider.dataRows.add(Triple("1", ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, null))
        // Local account: 1 contact, 0 events
        fakeContactsProvider.rawContacts.add(Triple("3", localAcc.name, localAcc.type))

        ProviderHelper.setAccountBlacklist(
            context,
            hashMapOf(
                localAcc to hashSetOf<String?>(null),
                googleAcc to hashSetOf<String?>("Friends")
            )
        )

        val entries = requireNotNull(AccountListLoader(context, true).loadInBackground())

        assertEquals(2, entries.size)
        // Sorted by total (contactCount + dateCount) descending: google (2+1=3) before local (1+0=1)
        val first = entries[0]
        assertEquals(googleAcc, first.account)
        assertFalse(first.isNotSelected)
        assertEquals(2, first.contactCount)
        assertEquals(1, first.dateCount)

        val groupTitles = first.groups.map { it.title }
        assertTrue("System Group should be excluded", groupTitles.none { it.startsWith("System Group:") })
        assertTrue(groupTitles.contains("Friends"))
        // "No group" is stored as a language-independent constant
        assertTrue(groupTitles.contains(Constants.GROUP_TITLE_NO_GROUP))
        assertFalse(first.groups.first { it.title == "Friends" }.isSelected)
        assertTrue(first.groups.first { it.title == Constants.GROUP_TITLE_NO_GROUP }.isSelected)

        val second = entries[1]
        assertEquals(localAcc, second.account)
        assertTrue(second.isNotSelected)
        assertEquals(1, second.contactCount)
        assertEquals(0, second.dateCount)
    }

    @Test
    fun testContactsOnlyInSystemGroupsCountAsNoGroup() {
        val shadowAm = shadowOf(AccountManager.get(context))
        shadowAm.addAuthenticator(AuthenticatorDescription("com.google", context.packageName, R.string.app_name, R.mipmap.ic_launcher, 0, 0))
        val googleAcc = Account("alice@gmail.com", "com.google")

        fakeContactsProvider.rawContacts.add(Triple("1", googleAcc.name, googleAcc.type))
        fakeContactsProvider.rawContacts.add(Triple("2", googleAcc.name, googleAcc.type))
        fakeContactsProvider.groups.add(Triple("10", "Friends", googleAcc.name))
        fakeContactsProvider.groups.add(Triple("11", "System Group: My Contacts", googleAcc.name))
        // Contact 1: Friends + My Contacts; contact 2: only My Contacts (typical for Google)
        fakeContactsProvider.dataRows.add(Triple("1", ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, "10"))
        fakeContactsProvider.dataRows.add(Triple("1", ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, "11"))
        fakeContactsProvider.dataRows.add(Triple("2", ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, "11"))
        fakeContactsProvider.dataRows.add(Triple("2", ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, null))

        val entry = requireNotNull(AccountListLoader(context, true).loadInBackground()).single()

        val noGroup = entry.groups.single { it.title == Constants.GROUP_TITLE_NO_GROUP }
        assertEquals(1, noGroup.contactCount)
        assertEquals(1, noGroup.dateCount)
        assertEquals(1, entry.groups.single { it.title == "Friends" }.contactCount)
    }

    @Test
    fun testLegacyLocalizedNoGroupEntryIsStillRecognized() {
        val shadowAm = shadowOf(AccountManager.get(context))
        shadowAm.addAuthenticator(AuthenticatorDescription("com.google", context.packageName, R.string.app_name, R.mipmap.ic_launcher, 0, 0))
        val googleAcc = Account("alice@gmail.com", "com.google")
        fakeContactsProvider.rawContacts.add(Triple("1", googleAcc.name, googleAcc.type))

        ProviderHelper.setAccountBlacklist(
            context,
            hashMapOf(googleAcc to hashSetOf<String?>(context.getString(R.string.account_list_no_group)))
        )

        val entry = requireNotNull(AccountListLoader(context, true).loadInBackground()).single()

        assertFalse(entry.groups.single { it.title == Constants.GROUP_TITLE_NO_GROUP }.isSelected)
    }

    @Test
    fun testTotalCountComparatorSortsByCountDescendingThenLabelAscending() {
        val descA = AuthenticatorDescription("typeA", "pkg.beta", 0, 0, 0, 0)
        val descB = AuthenticatorDescription("typeB", "pkg.alpha", 0, 0, 0, 0)

        val entryA = AccountListEntry(context, Account("a", "typeA"), descA, true).apply {
            contactCount = 3
            dateCount = 2
        }
        val entryB = AccountListEntry(context, Account("b", "typeB"), descB, true).apply {
            contactCount = 4
            dateCount = 1
        }
        val entryC = AccountListEntry(context, Account("c", "typeA"), descA, true).apply {
            contactCount = 10
            dateCount = 0
        }

        val sorted = listOf(entryA, entryB, entryC).sortedWith(AccountListLoader.TOTAL_COUNT_COMPARATOR)
        // entryC (total 10) first; entryB (total 5, label "pkg.alpha") before entryA (total 5, label "pkg.beta")
        assertEquals(listOf(entryC, entryB, entryA), sorted)
    }
}

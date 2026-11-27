package fr.heinisch.birthdayadapter.provider

import android.accounts.Account
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProviderHelperTest {

    private lateinit var context: Context
    private lateinit var provider: BirthdayAdapterProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
    }

    @Test
    fun testSetAndGetAccountBlacklistPreservesNullAndGroupEntries() {
        val googleAccount = Account("alice@gmail.com", "com.google")
        val localAccount = Account("Phone", "com.local")

        val blacklist = hashMapOf(
            googleAccount to hashSetOf<String?>(null, "Work"),
            localAccount to hashSetOf<String?>("Friends", "NO_GROUP")
        )
        ProviderHelper.setAccountBlacklist(context, blacklist)

        val loaded = ProviderHelper.getAccountBlacklist(context)
        assertEquals(2, loaded.size)
        assertEquals(hashSetOf<String?>(null, "Work"), loaded[googleAccount])
        assertEquals(hashSetOf<String?>("Friends", "NO_GROUP"), loaded[localAccount])

        // Overwriting replaces previous rows
        val updated = hashMapOf(localAccount to hashSetOf<String?>("Family"))
        ProviderHelper.setAccountBlacklist(context, updated)

        val reloaded = ProviderHelper.getAccountBlacklist(context)
        assertEquals(1, reloaded.size)
        assertEquals(hashSetOf<String?>("Family"), reloaded[localAccount])
    }

    @Test
    fun testContactMappingDeduplicatesLookupKeyAndSupportsQueryDelete() {
        val values = ContentValues().apply {
            put(BirthdayAdapterContract.ContactMappingColumns.LOOKUP_KEY, "abc-123")
        }
        val firstUri = context.contentResolver.insert(BirthdayAdapterContract.ContactMapping.CONTENT_URI, values)
        assertNotNull(firstUri)

        // Inserting same lookup_key again should return the existing row URI via CONFLICT_IGNORE fallback
        val duplicateUri = context.contentResolver.insert(BirthdayAdapterContract.ContactMapping.CONTENT_URI, values)
        assertEquals(firstUri, duplicateUri)

        context.contentResolver.query(firstUri!!, null, null, null, null).use { cursor ->
            assertNotNull(cursor)
            assertTrue(cursor!!.moveToFirst())
            assertEquals(
                "abc-123",
                cursor.getString(cursor.getColumnIndexOrThrow(BirthdayAdapterContract.ContactMappingColumns.LOOKUP_KEY))
            )
        }

        val deleted = context.contentResolver.delete(firstUri, null, null)
        assertEquals(1, deleted)
    }

    @Test
    fun testProviderGetTypeForSupportedAndUnknownUris() {
        assertEquals(
            BirthdayAdapterContract.AccountBlacklist.CONTENT_TYPE,
            provider.getType(BirthdayAdapterContract.AccountBlacklist.CONTENT_URI)
        )
        assertEquals(
            BirthdayAdapterContract.AccountBlacklist.CONTENT_ITEM_TYPE,
            provider.getType(BirthdayAdapterContract.AccountBlacklist.buildUri("1"))
        )
        assertEquals(
            BirthdayAdapterContract.ContactMapping.CONTENT_TYPE,
            provider.getType(BirthdayAdapterContract.ContactMapping.CONTENT_URI)
        )
        assertEquals(
            BirthdayAdapterContract.ContactMapping.CONTENT_ITEM_TYPE,
            provider.getType(BirthdayAdapterContract.ContactMapping.buildUri("1"))
        )

        var threw = false
        try {
            provider.getType(Uri.parse("content://${BirthdayAdapterContract.CONTENT_AUTHORITY}/unknown"))
        } catch (_: UnsupportedOperationException) {
            threw = true
        }
        assertTrue(threw)
    }
}

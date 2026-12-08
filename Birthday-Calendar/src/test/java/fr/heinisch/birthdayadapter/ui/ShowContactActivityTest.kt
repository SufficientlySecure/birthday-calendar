package fr.heinisch.birthdayadapter.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class ShowContactActivityTest {

    /** Knows exactly one contact, with lookup key "known" and id 42. */
    class OneContactProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cursor = MatrixCursor(arrayOf(ContactsContract.Contacts._ID))
            val isKnown = uri.pathSegments.contains("known") || selectionArgs?.contains("known") == true
            if (isKnown) cursor.addRow(arrayOf<Any?>(42L))
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.buildContentProvider(OneContactProvider::class.java).create(ContactsContract.AUTHORITY)
    }

    private fun launchWithCustomAppUri(uri: String): ShowContactActivity {
        val intent = Intent(context, ShowContactActivity::class.java)
            .putExtra(CalendarContract.EXTRA_CUSTOM_APP_URI, uri)
        return Robolectric.buildActivity(ShowContactActivity::class.java, intent).create().get()
    }

    @Test
    fun testNonContactsUriIsIgnored() {
        val activity = launchWithCustomAppUri("content://some.other.app/secret/1")

        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(context.getString(R.string.contact_not_found), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun testUnknownContactShowsToastInsteadOfOpening() {
        val activity = launchWithCustomAppUri(
            ContactsContract.Contacts.CONTENT_LOOKUP_URI.buildUpon().appendPath("gone").build().toString()
        )

        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(context.getString(R.string.contact_not_found), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun testKnownContactOpensQuickContact() {
        val activity = launchWithCustomAppUri(
            ContactsContract.Contacts.CONTENT_LOOKUP_URI.buildUpon().appendPath("known").build().toString()
        )

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(ContactsContract.QuickContact.ACTION_QUICK_CONTACT, started.action)
    }
}

package fr.heinisch.birthdayadapter.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterProvider
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.After
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class BaseActivityRecreateTest {

    private lateinit var birthdayAdapterProvider: BirthdayAdapterProvider

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("has_seen_onboarding", true)
            .commit()
        birthdayAdapterProvider = Robolectric.buildContentProvider(BirthdayAdapterProvider::class.java)
            .create(BirthdayAdapterContract.CONTENT_AUTHORITY)
            .get()
    }

    @After
    fun tearDown() {
        birthdayAdapterProvider.shutdown()
    }

    @Test
    fun testRecreationDoesNotDuplicateTabFragments() {
        val controller = Robolectric.buildActivity(BaseActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val fragments = controller.get().supportFragmentManager.fragments
        val mainTabs = fragments.count { it is BasePreferenceFragment }
        assertTrue("Expected at most one main tab fragment, found $mainTabs", mainTabs <= 1)
        val tags = fragments.mapNotNull { it.tag }
        assertTrue("Duplicate pager fragments: $tags", tags.size == tags.toSet().size)
    }
}

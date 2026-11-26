package fr.heinisch.birthdayadapter.util

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class LanguageChangeCalendarTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun testAccountNameInvariantAcrossLanguageChanges() {
        val locales = listOf(
            Locale.ENGLISH,
            Locale.GERMAN,
            Locale.FRENCH,
            Locale.JAPANESE,
            Locale.SIMPLIFIED_CHINESE,
            Locale.ITALIAN,
            Locale.forLanguageTag("es"),
            Locale.forLanguageTag("ru")
        )

        val initialAccountName = Constants.getAccountName(context)
        assertEquals("Birthday Adapter", initialAccountName)

        for (locale in locales) {
            val localizedContext = getLocalizedContext(context, locale)
            val localizedAccountName = Constants.getAccountName(localizedContext)
            assertEquals(
                "Account name must remain invariant ('Birthday Adapter') for locale $locale to prevent duplicate calendars",
                initialAccountName,
                localizedAccountName
            )
        }
    }

    private fun getLocalizedContext(context: Context, locale: Locale): Context {
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }
}

package fr.heinisch.birthdayadapter.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReminderPreferenceCompatTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun testMinutesRoundTrip() {
        for (day in listOf(0, 1, 4, 7, 21)) {
            for ((hour, minute) in listOf(0 to 0, 9 to 0, 19 to 30, 23 to 59)) {
                val minutes = ReminderPreferenceCompat.toMinutes(day, hour, minute)
                assertEquals(day, ReminderPreferenceCompat.dayOf(minutes))
                assertEquals(hour * 60 + minute, ReminderPreferenceCompat.timeOfDayMinutes(minutes))
            }
        }
    }

    @Test
    fun testNonStandardDayIsKeptAndLabelled() {
        // 4 days before at 09:00 is not one of the standard choices
        val minutes = ReminderPreferenceCompat.toMinutes(4, 9, 0)
        val day = ReminderPreferenceCompat.dayOf(minutes)

        val values = ReminderPreferenceCompat.dayValuesIncluding(day)
        assertTrue(values.contains(4))
        assertEquals(values.sorted(), values)
        assertEquals(
            context.resources.getQuantityString(fr.heinisch.birthdayadapter.R.plurals.reminder_days_before, 4, 4),
            ReminderPreferenceCompat.dayLabel(context, 4)
        )
        assertTrue(ReminderPreferenceCompat.getSummary(context, minutes).contains("4"))
    }

    @Test
    fun testStandardDaysUseTheDropDownLabels() {
        val labels = context.resources.getStringArray(fr.heinisch.birthdayadapter.R.array.pref_reminder_time_drop_down)
        assertEquals(labels[0], ReminderPreferenceCompat.dayLabel(context, 0))
        assertEquals(labels[7], ReminderPreferenceCompat.dayLabel(context, 14))
    }

    @Test
    fun testDuplicateRemindersAreRejected() {
        val current = listOf(-540, 1140)

        assertNull(ReminderPreferenceCompat.applyReminderChange(current, null, 1140))
        assertNull(ReminderPreferenceCompat.applyReminderChange(current, 0, 1140))
        assertEquals(listOf(-540, 1140, 2580), ReminderPreferenceCompat.applyReminderChange(current, null, 2580))
        // Saving a reminder unchanged is not a duplicate of itself
        assertEquals(current, ReminderPreferenceCompat.applyReminderChange(current, 1, 1140))
    }

    @Test
    fun testEarlyReminderExistingAsRegularIsDuplicate() {
        val regulars = listOf(540, 1140)
        val additionals = listOf(100)

        assertNull(ReminderPreferenceCompat.applyAdditionalReminderChange(regulars, additionals, null, 540))
    }

    @Test
    fun testRegularReminderExistingAsEarlyMovesEarlyToRegular() {
        val regulars = listOf(540)
        val additionals = listOf(1140, 2000)

        val result = ReminderPreferenceCompat.applyRegularReminderChange(regulars, additionals, null, 1140)
        org.junit.Assert.assertNotNull(result)
        assertEquals(listOf(540, 1140), result!!.reminders)
        assertEquals(listOf(2000), result.additionalReminders)
    }
}

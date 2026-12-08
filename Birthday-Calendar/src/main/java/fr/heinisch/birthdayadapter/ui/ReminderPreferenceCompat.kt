/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
 * Copyright (C) 2012-2016 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of Birthday Adapter.
 *
 * Birthday Adapter is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Birthday Adapter is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Birthday Adapter.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package fr.heinisch.birthdayadapter.ui

import android.content.Context
import android.text.format.DateFormat
import fr.heinisch.birthdayadapter.R
import java.util.Calendar
import kotlin.math.abs

object ReminderPreferenceCompat {
    private const val ONE_DAY_MINUTES = 24 * 60
    private val DAY_BASE_VALUES = intArrayOf(0, 1, 2, 3, 5, 7, 10, 14)

    /**
     * Number of days before the event. Reminders on the day after midnight are negative minutes,
     * hence the extra day in the calculation.
     */
    fun dayOf(minutes: Int): Int {
        val day = (minutes + ONE_DAY_MINUTES) / ONE_DAY_MINUTES
        return if (minutes % ONE_DAY_MINUTES == 0) day - 1 else day
    }

    /** Minutes after midnight at which the reminder fires. */
    fun timeOfDayMinutes(minutes: Int): Int = abs(minutes - (dayOf(minutes) * ONE_DAY_MINUTES))

    fun toMinutes(day: Int, hour: Int, minute: Int): Int = (day * ONE_DAY_MINUTES) - (hour * 60) - minute

    /**
     * The selectable day values. A stored value that is not one of the standard values (e.g. from
     * an older version or a backup) is added, so opening and saving the dialog does not change it.
     */
    fun dayValuesIncluding(day: Int): List<Int> =
        (DAY_BASE_VALUES.toList() + day).distinct().sorted()

    fun dayLabel(context: Context, day: Int): String {
        val index = DAY_BASE_VALUES.indexOf(day)
        return if (index >= 0) {
            context.resources.getStringArray(R.array.pref_reminder_time_drop_down)[index]
        } else {
            context.resources.getQuantityString(R.plurals.reminder_days_before, day, day)
        }
    }

    data class ReminderUpdateResult(
        val reminders: List<Int>,
        val additionalReminders: List<Int>
    )

    /**
     * Applies a change to regular reminders, taking into account early (additional) reminders.
     * If newMinutes exists in additionalReminders, the early reminder is removed from additionalReminders
     * and added/updated in regularReminders.
     * If newMinutes already exists in regularReminders (at another index), returns null (duplicate).
     */
    fun applyRegularReminderChange(
        regularReminders: List<Int>,
        additionalReminders: List<Int>,
        index: Int?,
        newMinutes: Int
    ): ReminderUpdateResult? {
        val otherRegulars = regularReminders.filterIndexed { i, _ -> i != index }
        if (newMinutes in otherRegulars) return null

        val updatedAdditional = additionalReminders.toMutableList()
        updatedAdditional.remove(newMinutes)

        val updatedRegulars = regularReminders.toMutableList()
        if (index == null) {
            updatedRegulars.add(newMinutes)
        } else {
            updatedRegulars[index] = newMinutes
        }

        return ReminderUpdateResult(updatedRegulars, updatedAdditional)
    }

    /**
     * Applies a change to early (additional) reminders.
     * If newMinutes exists in regularReminders or other additionalReminders, returns null (duplicate).
     */
    fun applyAdditionalReminderChange(
        regularReminders: List<Int>,
        additionalReminders: List<Int>,
        index: Int?,
        newMinutes: Int
    ): List<Int>? {
        val otherAdditionals = additionalReminders.filterIndexed { i, _ -> i != index }
        if (newMinutes in regularReminders || newMinutes in otherAdditionals) return null

        val updated = additionalReminders.toMutableList()
        if (index == null) updated.add(newMinutes) else updated[index] = newMinutes
        return updated
    }

    /**
     * Returns [current] with [newMinutes] stored at [index] (or appended when [index] is null), or
     * null if another reminder already has that time. Reminders are stored as a set, so a
     * duplicate would otherwise disappear silently.
     */
    fun applyReminderChange(current: List<Int>, index: Int?, newMinutes: Int): List<Int>? {
        return applyAdditionalReminderChange(emptyList(), current, index, newMinutes)
    }

    fun getSummary(context: Context, minutes: Int): String {
        val dayString = dayLabel(context, dayOf(minutes))

        val timeFromMinutes = timeOfDayMinutes(minutes)
        val hour = timeFromMinutes / 60
        val minute = timeFromMinutes % 60

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }
        val timeString = DateFormat.getTimeFormat(context).format(cal.time)

        return context.getString(R.string.pref_reminder_summary, dayString, timeString)
    }
}

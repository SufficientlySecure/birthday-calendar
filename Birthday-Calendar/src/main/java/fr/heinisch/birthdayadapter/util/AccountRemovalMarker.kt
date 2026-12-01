/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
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

package fr.heinisch.birthdayadapter.util

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Remembers that the Birthday Adapter account was removed through AccountManager (for example in
 * the system's account settings).
 *
 * The marker is a plain file because the authenticator runs in a separate process, where
 * SharedPreferences changes would not be visible to the main process. The file lives in
 * `filesDir`, which is excluded from backups, so a restored installation never sees it. This
 * lets the app tell "the user removed the account" apart from "the preferences were restored
 * from a backup on a new device".
 */
object AccountRemovalMarker {
    private const val FILE_NAME = "account_removed"

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @JvmStatic
    fun markRemoved(context: Context) {
        try {
            file(context).createNewFile()
        } catch (e: IOException) {
            Log.w(Constants.TAG, "Unable to write account removal marker", e)
        }
    }

    @JvmStatic
    fun wasRemoved(context: Context): Boolean = file(context).exists()

    @JvmStatic
    fun clear(context: Context) {
        file(context).delete()
    }
}

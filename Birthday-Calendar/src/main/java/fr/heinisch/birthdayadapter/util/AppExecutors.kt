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

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Shared executors. Creating a new executor for every one-off task leaks a thread each time,
 * because those executors were never shut down.
 */
object AppExecutors {
    /** Single background thread for short one-off tasks (account setup, purchase checks). */
    @JvmStatic
    val background: ExecutorService = Executors.newSingleThreadExecutor()
}

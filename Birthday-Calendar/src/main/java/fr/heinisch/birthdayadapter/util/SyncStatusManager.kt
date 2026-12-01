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

import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether a sync worker is running. Several workers can run at the same time (e.g. a
 * colour change and a sync), so this counts them instead of storing one boolean that the first
 * finishing worker would reset.
 */
class SyncStatusManager private constructor() {
    private val mIsSyncing = MutableLiveData<Boolean>()
    private val runningSyncs = AtomicInteger(0)

    fun isSyncing(): LiveData<Boolean> = mIsSyncing

    fun syncStarted() {
        runningSyncs.incrementAndGet()
        updateSyncStatus(isSyncing = true)
    }

    fun syncFinished() {
        val remaining = runningSyncs.updateAndGet { count -> if (count > 0) count - 1 else 0 }
        updateSyncStatus(isSyncing = remaining > 0)
    }

    private fun updateSyncStatus(isSyncing: Boolean) {
        if (runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)) {
            mIsSyncing.value = isSyncing
        } else {
            mIsSyncing.postValue(isSyncing)
        }
    }

    companion object {
        @Volatile
        private var sInstance: SyncStatusManager? = null

        @JvmStatic
        @Synchronized
        fun getInstance(): SyncStatusManager {
            return sInstance ?: SyncStatusManager().also { sInstance = it }
        }
    }
}

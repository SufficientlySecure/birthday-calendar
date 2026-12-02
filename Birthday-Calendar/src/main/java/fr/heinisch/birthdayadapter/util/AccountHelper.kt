/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
 * Copyright (C) 2012-2013 Dominik Schürmann <dominik@dominikschuermann.de>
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

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.service.BirthdayWorker
import fr.heinisch.birthdayadapter.util.VersionHelper.isFullVersionUnlocked
import java.util.concurrent.TimeUnit

class AccountHelper(private val mContext: Context) {

    companion object {
        val REQUIRED_PERMISSIONS = arrayOf(
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
    }

    /**
     * Checks whether all required runtime permissions are granted.
     */
    fun hasAllPermissions(): Boolean {
        for (permission in REQUIRED_PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(mContext, permission) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
        }
        return true
    }

    /**
     * Checks whether the account exists in AccountManager regardless of runtime permissions.
     */
    fun isAccountExistInAccountManager(): Boolean {
        val am = AccountManager.get(mContext)

        try {
            val availableAccounts = am.getAccountsByType(mContext.getString(R.string.account_type))
            for (currentAccount in availableAccounts) {
                if (currentAccount.name == Constants.getAccountName(mContext)) {
                    return true
                }
            }
        } catch (e: SecurityException) {
            Log.w(Constants.TAG, "SecurityException checking accounts", e)
        }

        return false
    }

    /**
     * Ensures the account exists, schedules the periodic sync, and triggers an immediate sync.
     */
    fun addAccountAndSync(): Bundle? {
        var result: Bundle? = null

        if (!isAccountExistInAccountManager()) {
            // Only clear leftovers when the account is really being (re-)created. For an existing
            // account this used to wipe every event on each call (e.g. re-enabling, onboarding),
            // and it ran outside the sync lock, racing with a running sync.
            CalendarHelper.clearAllEvents(mContext)

            Log.d(Constants.TAG, "Account does not exist. Adding account...")

            val am = AccountManager.get(mContext)
            val account = Account(Constants.getAccountName(mContext), mContext.getString(R.string.account_type))

            if (am.addAccountExplicitly(account, null, null)) {
                AccountRemovalMarker.clear(mContext)
                result = Bundle().apply {
                    putString(AccountManager.KEY_ACCOUNT_NAME, account.name)
                    putString(AccountManager.KEY_ACCOUNT_TYPE, account.type)
                }
            } else {
                Log.w(Constants.TAG, "Failed to add account explicitly or account already exists.")
            }
        } else {
            Log.d(Constants.TAG, "Account already exists.")
        }

        // Trigger a sync
        differentialSync()

        return result
    }

    /**
     * Remove account from Android system and deletes the associated calendar.
     */
    fun removeAccount() {
        Log.d(Constants.TAG, "Removing account and calendar...")

        // First, delete the calendar
        CalendarHelper.deleteCalendar(mContext)

        // Then, remove the account
        val am = AccountManager.get(mContext)
        val account = Account(Constants.getAccountName(mContext), mContext.getString(R.string.account_type))

        am.removeAccount(account, null, { future ->
            try {
                if (future.result.getBoolean(AccountManager.KEY_BOOLEAN_RESULT)) {
                    Log.i(Constants.TAG, "Account removed successfully.")
                    // Cancel any pending syncs
                    WorkManager.getInstance(mContext).cancelUniqueWork("periodic_sync")
                } else {
                    Log.e(Constants.TAG, "Failed to remove account.")
                }
            } catch (e: Exception) {
                Log.e(Constants.TAG, "Error while removing account", e)
            }
        }, null)
    }

    /**
     * (Re)schedules the periodic background sync if the full version is unlocked.
     */
    fun schedulePeriodicSync() {
        if (isFullVersionUnlocked(mContext)) {
            Log.d(Constants.TAG, "Enqueuing periodic sync with UPDATE policy.")
            val periodicSyncRequest = PeriodicWorkRequest.Builder(
                BirthdayWorker::class.java,
                Constants.SYNC_INTERVAL_DAYS.toLong(),
                TimeUnit.DAYS
            )
                .setInitialDelay(Constants.SYNC_INTERVAL_DAYS.toLong(), TimeUnit.DAYS)
                .build()
            WorkManager.getInstance(mContext).enqueueUniquePeriodicWork(
                "periodic_sync",
                ExistingPeriodicWorkPolicy.UPDATE,
                periodicSyncRequest
            )
        } else {
            WorkManager.getInstance(mContext).cancelUniqueWork("periodic_sync")
        }
    }

    /**
     * Force a manual sync now using WorkManager and reschedule the periodic sync for the full version.
     */
    fun differentialSync() {
        Log.i(Constants.TAG, "Differential sync triggered.")
        schedulePeriodicSync()

        // Trigger the immediate sync
        syncWithAction("differential_sync", BirthdayWorker.ACTION_SYNC)
    }

    /**
     * Enqueues a worker to perform a full resync, which involves deleting the calendar and all events,
     * and reschedules the periodic sync for the full version.
     */
    fun triggerFullResync() {
        Log.i(Constants.TAG, "Full resync triggered.")
        schedulePeriodicSync()
        syncWithAction("full_resync", BirthdayWorker.ACTION_FORCE_RESYNC)
    }

    /**
     * Enqueues a one-time work request with a specific action and unique name.
     *
     * @param uniqueWorkName   A unique name for the work request.
     * @param action           The action to be performed by the worker.
     */
    private fun syncWithAction(uniqueWorkName: String, action: String) {
        Log.d(Constants.TAG, "Enqueuing one-time work with name '$uniqueWorkName' and action '$action'")

        val inputData = Data.Builder()
            .putString(BirthdayWorker.ACTION, action)
            .build()

        val workRequest = OneTimeWorkRequest.Builder(BirthdayWorker::class.java)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(inputData)
            .build()

        WorkManager.getInstance(mContext).enqueueUniqueWork(
            uniqueWorkName,
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
    }

    /**
     * Checks whether the account is enabled and all required runtime permissions are granted.
     */
    fun isAccountActivated(): Boolean {
        return hasAllPermissions() && isAccountExistInAccountManager()
    }
}

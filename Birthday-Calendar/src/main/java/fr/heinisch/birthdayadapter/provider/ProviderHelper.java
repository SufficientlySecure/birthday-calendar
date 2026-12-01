/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
 * Copyright (C) 2013 Dominik Schürmann <dominik@dominikschuermann.de>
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

package fr.heinisch.birthdayadapter.provider;

import android.accounts.Account;
import android.content.ContentProviderOperation;
import android.content.ContentValues;
import android.content.OperationApplicationException;
import android.content.Context;
import android.database.Cursor;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import fr.heinisch.birthdayadapter.util.Constants;
import fr.heinisch.birthdayadapter.util.Log;

public class ProviderHelper {

    /**
     * Replaces the stored blacklist. The delete and the inserts run in one transaction, so a
     * failure cannot leave the table empty.
     */
    public static void setAccountBlacklist(Context context, HashMap<Account, HashSet<String>> blacklist) {
        if (blacklist == null) {
            // Callers may pass null for "nothing blacklisted"; that clears the table
            blacklist = new HashMap<>();
        }
        ArrayList<ContentValues> valuesList = new ArrayList<>();

        for (Map.Entry<Account, HashSet<String>> entry : blacklist.entrySet()) {
            Account acc = entry.getKey();
            HashSet<String> groups = entry.getValue();

            boolean accountIsBlacklisted = groups.contains(null);
            if (accountIsBlacklisted) {
                // account is blacklisted without specific groups
                ContentValues values = new ContentValues();
                values.put(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_NAME, acc.name);
                values.put(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_TYPE, acc.type);
                values.putNull(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_GROUP);
                valuesList.add(values);
            }

            // Always save blacklisted groups, even if the whole account is blacklisted
            for (String group : groups) {
                if (group != null) {
                    ContentValues values = new ContentValues();
                    values.put(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_NAME, acc.name);
                    values.put(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_TYPE, acc.type);
                    values.put(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_GROUP, group);
                    valuesList.add(values);
                }
            }
        }

        ArrayList<ContentProviderOperation> operations = new ArrayList<>();
        operations.add(ContentProviderOperation.newDelete(BirthdayAdapterContract.AccountBlacklist.CONTENT_URI).build());
        for (ContentValues values : valuesList) {
            operations.add(ContentProviderOperation.newInsert(BirthdayAdapterContract.AccountBlacklist.CONTENT_URI)
                    .withValues(values)
                    .build());
        }
        try {
            context.getContentResolver().applyBatch(BirthdayAdapterContract.CONTENT_AUTHORITY, operations);
        } catch (RemoteException | OperationApplicationException e) {
            Log.e(Constants.TAG, "Saving the account blacklist failed", e);
        }
    }

    /**
     * Merges the blacklist edited in the account list into the stored one.
     * <ul>
     *     <li>Accounts that are not displayed keep their stored entries.</li>
     *     <li>If groups were loaded (group filtering enabled), the edited group state replaces the
     *     stored one for displayed accounts.</li>
     *     <li>If groups were not loaded, stored group entries are kept and only the
     *     "whole account disabled" marker ({@code null}) is taken from the edit.</li>
     * </ul>
     *
     * @param stored            blacklist currently stored in the database
     * @param edited            blacklist built from the displayed accounts (null marker = disabled)
     * @param displayedAccounts accounts shown in the list
     * @param groupsLoaded      whether the displayed accounts had their groups loaded
     */
    public static HashMap<Account, HashSet<String>> mergeAccountBlacklist(
            Map<Account, HashSet<String>> stored,
            Map<Account, HashSet<String>> edited,
            Set<Account> displayedAccounts,
            boolean groupsLoaded) {
        HashMap<Account, HashSet<String>> result = new HashMap<>();

        for (Map.Entry<Account, HashSet<String>> entry : stored.entrySet()) {
            if (!displayedAccounts.contains(entry.getKey())) {
                result.put(entry.getKey(), new HashSet<>(entry.getValue()));
            }
        }

        for (Account account : displayedAccounts) {
            HashSet<String> editedGroups = edited.get(account);
            HashSet<String> merged = new HashSet<>();
            if (groupsLoaded) {
                if (editedGroups != null) {
                    merged.addAll(editedGroups);
                }
            } else {
                HashSet<String> storedGroups = stored.get(account);
                if (storedGroups != null) {
                    for (String group : storedGroups) {
                        if (group != null) {
                            merged.add(group);
                        }
                    }
                }
                if (editedGroups != null && editedGroups.contains(null)) {
                    merged.add(null);
                }
            }
            if (!merged.isEmpty()) {
                result.put(account, merged);
            }
        }
        return result;
    }

    public static HashMap<Account, HashSet<String>> getAccountBlacklist(Context context) {
        HashMap<Account, HashSet<String>> hashMap = new HashMap<>();
        Cursor cursor = getAccountBlacklistCursor(context);

        try {
            while (cursor != null && cursor.moveToNext()) {
                Account acc = new Account(
                        cursor.getString(cursor.getColumnIndexOrThrow(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_NAME)),
                        cursor.getString(cursor.getColumnIndexOrThrow(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_TYPE)));
                String group = cursor.getString(cursor.getColumnIndexOrThrow(BirthdayAdapterContract.AccountBlacklist.ACCOUNT_GROUP));

                HashSet<String> groups = hashMap.computeIfAbsent(acc, k -> new HashSet<>());

                groups.add(group);
            }
        } finally {
            if (cursor != null && !cursor.isClosed())
                cursor.close();
        }

        return hashMap;
    }

    private static Cursor getAccountBlacklistCursor(Context context) {
        return context.getContentResolver().query(
                BirthdayAdapterContract.AccountBlacklist.CONTENT_URI,
                new String[]{BirthdayAdapterContract.AccountBlacklist._ID,
                        BirthdayAdapterContract.AccountBlacklist.ACCOUNT_NAME,
                        BirthdayAdapterContract.AccountBlacklist.ACCOUNT_TYPE,
                        BirthdayAdapterContract.AccountBlacklist.ACCOUNT_GROUP},
                null,
                null,
                BirthdayAdapterContract.AccountBlacklist.DEFAULT_SORT);
    }

}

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

package fr.heinisch.birthdayadapter.service;

import static fr.heinisch.birthdayadapter.util.VersionHelper.isFullVersionUnlocked;

import android.Manifest;
import android.accounts.Account;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.OperationCanceledException;
import android.provider.BaseColumns;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.text.TextUtils;
import android.text.format.DateUtils;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.regex.Pattern;

import fr.heinisch.birthdayadapter.R;
import fr.heinisch.birthdayadapter.provider.BirthdayAdapterContract;
import fr.heinisch.birthdayadapter.provider.ProviderHelper;
import fr.heinisch.birthdayadapter.util.AccountHelper;
import fr.heinisch.birthdayadapter.util.CalendarHelper;
import fr.heinisch.birthdayadapter.util.Constants;
import fr.heinisch.birthdayadapter.util.Log;
import fr.heinisch.birthdayadapter.util.PreferencesHelper;
import fr.heinisch.birthdayadapter.util.SyncStatusManager;

public class BirthdayWorker extends Worker {

    public static final String ACTION = "action";
    public static final String ACTION_CHANGE_COLOR = "CHANGE_COLOR";
    public static final String ACTION_SYNC = "SYNC";
    public static final String ACTION_FORCE_RESYNC = "FORCE_RESYNC";

    @VisibleForTesting
    static final Object sSyncLock = new Object();

    /** Maximum number of operations per applyBatch() call, to stay below the Binder limit. */
    private static final int MAX_BATCH_SIZE = 200;

    private static final int NOTIFICATION_ID = 3105;
    private static final String NOTIFICATION_CHANNEL_ID = "birthday_sync_channel";

    private HashSet<Integer> jubileeYears;

    /** Structured names by lookup key ({given, family}), loaded once per sync. */
    private Map<String, String[]> structuredNames;
    private boolean structuredNamesAvailable;

    public BirthdayWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        String action = getInputData().getString(ACTION);
        if (action == null) {
            action = ACTION_SYNC; // Default for backward compatibility
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            try {
                // Wait for the result: the call is asynchronous, and failures (e.g. a foreground
                // service start that is not allowed from the background) are only reported through
                // the future. Blocking is fine here, doWork() runs on a background thread.
                setForegroundAsync(getForegroundInfo()).get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Log.w(Constants.TAG, "Interrupted while promoting the worker to the foreground", e);
            } catch (Exception e) {
                // The sync still runs, just without a foreground notification
                Log.w(Constants.TAG, "Failed to set foreground service info for worker", e);
            }
        }

        final boolean shouldShowSpinner = ACTION_SYNC.equals(action) || ACTION_FORCE_RESYNC.equals(action) || ACTION_CHANGE_COLOR.equals(action);

        if (shouldShowSpinner) {
            SyncStatusManager.getInstance().syncStarted();
        }

        try {
            AccountHelper accountHelper = new AccountHelper(getApplicationContext());
            if (!accountHelper.isAccountActivated()) {
                Log.d(Constants.TAG, "Account not active, skipping work.");
                return Result.success();
            }

            switch (action) {
                case ACTION_CHANGE_COLOR:
                    updateCalendarColor(getApplicationContext());
                    break;
                case ACTION_FORCE_RESYNC:
                    Log.d(Constants.TAG, "Forcing a full resync...");
                    // Delete and rebuild under the same lock as every other sync, so a concurrent
                    // differential sync cannot insert into a calendar that is being deleted.
                    synchronized (sSyncLock) {
                        CalendarHelper.deleteCalendar(getApplicationContext());
                        if (!performSync(getApplicationContext())) {
                            return Result.retry();
                        }
                    }
                    break;
                case ACTION_SYNC:
                    if (!performSync(getApplicationContext())) {
                        return Result.retry();
                    }
                    break;
            }

            return Result.success();
        } catch (Exception e) {
            Log.e(Constants.TAG, "Worker failed", e);
            return Result.failure();
        } finally {
            if (shouldShowSpinner) {
                SyncStatusManager.getInstance().syncFinished();
            }
        }
    }

    @NonNull
    @Override
    public ForegroundInfo getForegroundInfo() {
        Context context = getApplicationContext();
        String notificationTitle = context.getString(R.string.notification_title);

        createNotificationChannel(context);

        Notification notification = new NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
                .setContentTitle(notificationTitle)
                .setTicker(notificationTitle)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .build();

        return new ForegroundInfo(NOTIFICATION_ID, notification);
    }

    private void createNotificationChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setDescription(context.getString(R.string.notification_channel_description));
        NotificationManager notificationManager = context.getSystemService(NotificationManager.class);
        if (notificationManager != null) {
            notificationManager.createNotificationChannel(channel);
        }
    }

    /**
     * Updates the color for the birthday calendar.
     */
    private void updateCalendarColor(Context context) {
        Log.d(Constants.TAG, "Updating calendar color via Worker...");

        long calendarId = CalendarHelper.getCalendar(context);
        if (calendarId == -1) {
            Log.e(Constants.TAG, "Cannot update color, calendar not found.");
            return;
        }

        int color = PreferencesHelper.getColor(context);

        ContentValues values = new ContentValues();
        values.put(CalendarContract.Calendars.CALENDAR_COLOR, color);

        Uri calendarUri = ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calendarId);

        calendarUri = calendarUri.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, Constants.getAccountName(context))
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, context.getString(R.string.account_type))
                .build();

        int updatedRows = context.getContentResolver().update(calendarUri, values, null, null);
        if (updatedRows > 0) {
            Log.d(Constants.TAG, "Calendar color updated successfully.");
        } else {
            Log.w(Constants.TAG, "Could not update calendar color.");
        }
    }

    /**
     * Synchronizes contact events into the birthday calendar.
     *
     * @return {@code false} if writing to the calendar failed and the sync should be retried,
     * {@code true} otherwise (including when there is nothing to do, e.g. missing permissions).
     */
    private boolean performSync(Context context) throws OperationCanceledException {
        // Use a static lock to prevent concurrent syncs from interfering with each other,
        // which would cause race conditions and duplicate events.
        synchronized (sSyncLock) {
            Log.d(Constants.TAG, "Starting sync inside lock...");

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                Log.e(Constants.TAG, "Sync failed: Missing calendar permissions.");
                return true;
            }

            if (isStopped()) {
                throw new OperationCanceledException();
            }

            ContentResolver contentResolver = context.getContentResolver();

            if (contentResolver == null) {
                Log.e(Constants.TAG, "Unable to get content resolver!");
                return false;
            }

            long calendarId = CalendarHelper.getCalendar(context);
            if (calendarId == -1) {
                Log.e(Constants.TAG, "Unable to create or find calendar");
                return false;
            }

            // Get all existing event UIDs
            // A HashSet keeps the per-event lookup O(1); with an ArrayList the diff was O(n^2)
            Set<String> existingEventUids = getExistingEventUids(context, contentResolver, calendarId);
            final int totalEventsBeforeSync = existingEventUids.size();
            int newEventsCount = 0;
            boolean writeFailed = false;

            ArrayList<ContentProviderOperation> operationList = new ArrayList<>();
            Map<String, String> firstNameCache = new HashMap<>();
            Map<String, String> lastNameCache = new HashMap<>();
            Map<String, String> shortIdCache = new HashMap<>();
            Set<String> activeLookupKeys = new HashSet<>();

            // Query group memberships once; they are needed for filtering and for extra reminders
            Map<String, List<String>> contactGroupMembership =
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                            ? getRawContactGroupTitles(contentResolver)
                            : new HashMap<>();

            try (Cursor cursor = queryContactsEvents(context, contentResolver, contactGroupMembership)) {
                if (cursor == null) {
                    Log.e(Constants.TAG, "Unable to get events from contacts! Cursor is null!");
                    return true;
                }

                int[] reminderMinutes = PreferencesHelper.getAllReminderMinutes(context);
                int[] additionalReminderMinutes = PreferencesHelper.getAdditionalReminderMinutes(context);
                String additionalGroupName = PreferencesHelper.getAdditionalRemindersGroupName(context);

                Set<String> reminderEventTypes = PreferencesHelper.getReminderEventTypes(context);
                Log.d(Constants.TAG, "Default reminder minutes: " + Arrays.toString(reminderMinutes));
                if (!TextUtils.isEmpty(additionalGroupName)) {
                    Log.d(Constants.TAG, "Additional group for reminders: " + additionalGroupName + ", minutes: " + Arrays.toString(additionalReminderMinutes));
                }

                int eventDateColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE);
                int displayNameColumn = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME);
                int eventTypeColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.TYPE);
                int eventCustomLabelColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.LABEL);
                int eventLookupKeyColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.LOOKUP_KEY);
                int rawContactIdColumn = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID);

                int backRef = 0;

                boolean useLastNameFirst = PreferencesHelper.getUseLastNameFirst(context);

                while (cursor.moveToNext()) {
                    if (isStopped()) {
                        throw new OperationCanceledException();
                    }

                    String eventDateString = cursor.getString(eventDateColumn);
                    String displayName = cursor.getString(displayNameColumn);
                    int eventType = cursor.getInt(eventTypeColumn);
                    String eventLookupKey = cursor.getString(eventLookupKeyColumn);
                    String eventCustomLabel = cursor.getString(eventCustomLabelColumn);
                    String rawContactId = cursor.getString(rawContactIdColumn);

                    // Contacts without a name cannot get a title, and the event UID needs the name.
                    // Skip them instead of letting a NullPointerException abort the whole sync.
                    if (TextUtils.isEmpty(displayName)) {
                        Log.w(Constants.TAG, "Skipping contact event without display name.");
                        continue;
                    }

                    if (eventLookupKey != null) {
                        activeLookupKeys.add(eventLookupKey);
                    }

                    ParsedEventDate eventDate = parseEventDateString(context, eventDateString, displayName);

                    if (eventDate != null) {
                        boolean hasYear = eventDate.hasYear();
                        int eventYear = hasYear ? eventDate.birthYear() : 0;

                        int currYear = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.YEAR);

                        int startYear = currYear - 3;
                        int endYear = currYear + 5;

                        // Determine if contact is in the additional group BEFORE UID calculation
                        boolean isInAdditionalGroup = false;
                        if (!TextUtils.isEmpty(additionalGroupName)) {
                            List<String> groups = contactGroupMembership.get(rawContactId);
                            if (groups != null && groups.contains(additionalGroupName)) {
                                isInAdditionalGroup = true;
                            }
                        }

                        for (int iteratedYear = startYear; iteratedYear <= endYear; iteratedYear++) {
                            if (isStopped()) {
                                throw new OperationCanceledException();
                            }

                            if (hasYear && iteratedYear < eventYear) {
                                continue; // Don't create events for years before the birth year
                            }

                            // Create a stable, unique ID for the event instance based on raw data.
                            // We include additional group state (1 or 0) to ensure replacement if membership changes.
                            // Suffix "v2" forces a refresh of previously created events.
                            String uidCore = eventLookupKey + ":" + eventDateString + ":" + eventType + ":" + displayName.hashCode();
                            if (eventType == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM && eventCustomLabel != null) {
                                uidCore += ":" + eventCustomLabel;
                            }
                            uidCore += ":" + (isInAdditionalGroup ? "1" : "0") + ":v2";
                            String eventUid = uidCore + ":" + iteratedYear;

                            // If the event already exists, remove it from the list of existing UIDs and continue
                            if (existingEventUids.remove(eventUid)) {
                                continue;
                            }

                            int age = iteratedYear - eventYear;
                            boolean includeAge = hasYear && age >= 0;

                            String title = generateTitle(context, eventType, cursor,
                                    eventCustomLabelColumn, includeAge, displayName, age, eventLookupKey, firstNameCache, lastNameCache, useLastNameFirst);

                            if (title != null && !title.trim().isEmpty()) {
                                newEventsCount++;
                                // Calculate the exact start time for this specific instance of the event
                                long dtstart = eventDate.getDtStartForYear(iteratedYear);

                                boolean shouldAddReminder = reminderEventTypes != null && reminderEventTypes.contains(String.valueOf(eventType));

                                Set<Integer> allMinutes = new TreeSet<>();
                                if (shouldAddReminder) {
                                    for (int m : reminderMinutes) allMinutes.add(m);
                                    if (isInAdditionalGroup) {
                                        for (int m : additionalReminderMinutes) allMinutes.add(m);
                                    }
                                }

                                boolean hasAnyReminders = !allMinutes.isEmpty();

                                // One mapping per contact, not one provider insert per yearly instance
                                String shortId = shortIdCache.get(eventLookupKey);
                                if (shortId == null) {
                                    shortId = getShortContactId(context, eventLookupKey);
                                    shortIdCache.put(eventLookupKey, shortId);
                                }
                                // Ensure the key is URL-encoded if we fall back to the lookupKey
                                String description = "androidapp.birthdayadapter.org/contact/?key=" + Uri.encode(shortId);

                                Log.v(Constants.TAG, "Adding event: " + title + " (Reminders: " + allMinutes + ")");
                                operationList.add(insertEvent(context, calendarId, dtstart, title, description, eventLookupKey, eventUid, hasAnyReminders));

                                if (hasAnyReminders) {
                                    for (int minute : allMinutes) {
                                        ContentProviderOperation.Builder builder = ContentProviderOperation
                                                .newInsert(CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Reminders.CONTENT_URI));

                                        builder.withValueBackReference(CalendarContract.Reminders.EVENT_ID, backRef);
                                        builder.withValue(CalendarContract.Reminders.MINUTES, minute);
                                        builder.withValue(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                                        operationList.add(builder.build());
                                    }
                                    backRef += 1 + allMinutes.size();
                                } else {
                                    backRef += 1;
                                }
                            }

                            if (operationList.size() > MAX_BATCH_SIZE) {
                                writeFailed |= !applyBatchOperations(contentResolver, operationList);
                                backRef = 0;
                                operationList.clear();
                            }
                        }
                    }
                }
            }

            if (!operationList.isEmpty()) {
                writeFailed |= !applyBatchOperations(contentResolver, operationList);
            }

            if (writeFailed) {
                // Do not delete old events when new ones could not be written, otherwise
                // events would disappear from the calendar. Keep the last successful timestamp.
                Log.w(Constants.TAG, "Inserting events failed, skipping cleanup and retrying later.");
                return false;
            }

            // Delete old events
            int deletedEventsCount = 0;
            if (!existingEventUids.isEmpty()) {
                deletedEventsCount = existingEventUids.size();
                Log.d(Constants.TAG, "Deleting " + deletedEventsCount + " old events.");
                ArrayList<ContentProviderOperation> deleteOperationList = new ArrayList<>();
                boolean deleteFailed = false;
                for (String uid : existingEventUids) {
                    deleteOperationList.add(ContentProviderOperation.newDelete(CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Events.CONTENT_URI))
                            .withSelection(CalendarContract.Events.UID_2445 + " = ?", new String[]{uid})
                            .build());
                    // Flush in chunks: one huge batch can exceed the Binder transaction limit
                    if (deleteOperationList.size() >= MAX_BATCH_SIZE) {
                        deleteFailed |= !applyBatchOperations(contentResolver, deleteOperationList);
                        deleteOperationList.clear();
                    }
                }
                if (!deleteOperationList.isEmpty()) {
                    deleteFailed |= !applyBatchOperations(contentResolver, deleteOperationList);
                }
                if (deleteFailed) {
                    Log.w(Constants.TAG, "Deleting old events failed, retrying later.");
                    return false;
                }
            }

            int checkedEventsCount = totalEventsBeforeSync - deletedEventsCount;
            Log.i(Constants.TAG, "Sync summary: " + checkedEventsCount + " events confirmed, "
                    + newEventsCount + " new events added, " + deletedEventsCount + " old events removed.");


            // Mappings for contacts that no longer have events are not referenced by any event anymore
            pruneContactMappings(context, activeLookupKeys);

            // Store the last sync timestamp in a separate file to avoid triggering listeners
            SharedPreferences syncPrefs = context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE);
            syncPrefs.edit().putLong("last_sync_timestamp", System.currentTimeMillis()).apply();
            return true;
        }
    }

    private String getShortContactId(Context context, String lookupKey) {
        if (TextUtils.isEmpty(lookupKey)) {
            return "";
        }
        ContentValues values = new ContentValues();
        values.put(BirthdayAdapterContract.ContactMappingColumns.LOOKUP_KEY, lookupKey);
        Uri uri = context.getContentResolver().insert(BirthdayAdapterContract.ContactMapping.CONTENT_URI, values);
        if (uri != null) {
            return uri.getLastPathSegment();
        }
        return lookupKey; // Fallback
    }

    /**
     * Deletes short-ID mappings whose lookup key is not used by any synced event.
     * IDs are AUTOINCREMENT, so a deleted ID is never handed out to another contact.
     */
    private void pruneContactMappings(Context context, Set<String> activeLookupKeys) {
        ContentResolver contentResolver = context.getContentResolver();
        List<Long> staleIds = new ArrayList<>();
        try (Cursor cursor = contentResolver.query(BirthdayAdapterContract.ContactMapping.CONTENT_URI,
                new String[]{BaseColumns._ID, BirthdayAdapterContract.ContactMappingColumns.LOOKUP_KEY},
                null, null, null)) {
            if (cursor == null) {
                return;
            }
            while (cursor.moveToNext()) {
                if (!activeLookupKeys.contains(cursor.getString(1))) {
                    staleIds.add(cursor.getLong(0));
                }
            }
        } catch (Exception e) {
            Log.w(Constants.TAG, "Unable to read contact mappings for pruning", e);
            return;
        }

        final int chunkSize = 500;
        for (int i = 0; i < staleIds.size(); i += chunkSize) {
            List<Long> chunk = staleIds.subList(i, Math.min(i + chunkSize, staleIds.size()));
            // IDs are numbers read from our own database, so inlining them is safe
            String selection = BaseColumns._ID + " IN (" + TextUtils.join(",", chunk) + ")";
            contentResolver.delete(BirthdayAdapterContract.ContactMapping.CONTENT_URI, selection, null);
        }
        if (!staleIds.isEmpty()) {
            Log.d(Constants.TAG, "Pruned " + staleIds.size() + " unused contact mappings.");
        }
    }

    /**
     * @return {@code true} if the batch was applied, {@code false} if it failed.
     */
    private boolean applyBatchOperations(ContentResolver contentResolver, ArrayList<ContentProviderOperation> operationList) {
        try {
            ContentProviderResult[] results = contentResolver.applyBatch(CalendarContract.AUTHORITY, operationList);
            if (results.length == 0) {
                Log.w(Constants.TAG, "Batch operation returned no results.");
            }
            return true;
        } catch (Exception e) {
            Log.e(Constants.TAG, "Applying batch error!", e);
            return false;
        }
    }

    private Set<String> getExistingEventUids(Context context, ContentResolver contentResolver, long calendarId) {
        Set<String> existingUids = new HashSet<>();
        Uri uri = CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Events.CONTENT_URI);

        try (Cursor cursor = contentResolver.query(uri,
                new String[]{CalendarContract.Events.UID_2445},
                CalendarContract.Events.CALENDAR_ID + " = ?",
                new String[]{String.valueOf(calendarId)},
                null)) {

            if (cursor == null) {
                Log.e(Constants.TAG, "Unable to get existing events! Cursor is null!");
                return existingUids;
            }

            int uidColumn = cursor.getColumnIndex(CalendarContract.Events.UID_2445);
            while (cursor.moveToNext()) {
                existingUids.add(cursor.getString(uidColumn));
            }
        }
        return existingUids;
    }

    /**
     * Result of a single pass over the contact events that would be synced.
     */
    public static final class ContactEventsSummary {
        public final boolean hasEvents;
        public final boolean hasCustomEvents;

        ContactEventsSummary(boolean hasEvents, boolean hasCustomEvents) {
            this.hasEvents = hasEvents;
            this.hasCustomEvents = hasCustomEvents;
        }
    }

    /**
     * Scans the syncable contact events once and reports whether there are any events and whether
     * any of them is a custom event (with a custom label).
     */
    public static ContactEventsSummary summarizeContactsEvents(Context context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return new ContactEventsSummary(false, false);
        }
        try (Cursor cursor = queryContactsEvents(context, context.getContentResolver())) {
            if (cursor == null || cursor.getCount() == 0) {
                return new ContactEventsSummary(false, false);
            }
            int typeColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.TYPE);
            int labelColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.LABEL);
            while (cursor.moveToNext()) {
                int eventType = cursor.getInt(typeColumn);
                if (eventType == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM) {
                    String label = cursor.getString(labelColumn);
                    if (!TextUtils.isEmpty(label) && !label.trim().isEmpty()) {
                        return new ContactEventsSummary(true, true);
                    }
                }
            }
            return new ContactEventsSummary(true, false);
        } catch (Exception e) {
            Log.e(Constants.TAG, "Error checking contacts events to sync", e);
            return new ContactEventsSummary(false, false);
        }
    }

    public static boolean hasContactsEventsToSync(Context context) {
        return summarizeContactsEvents(context).hasEvents;
    }

    public static Map<String, List<String>> queryRawContactGroupTitles(ContentResolver contentResolver) {
        Map<String, String> groupIdToTitleMap = new HashMap<>();
        final String[] groupProjection = {ContactsContract.Groups._ID, ContactsContract.Groups.TITLE};
        final String groupSelection = ContactsContract.Groups.DELETED + " = 0";

        // Query all groups to create a mapping from group ID to group title
        try (Cursor groupCursor = contentResolver.query(ContactsContract.Groups.CONTENT_URI,
                groupProjection, groupSelection, null, null)) {
            if (groupCursor != null) {
                int idColumn = groupCursor.getColumnIndex(ContactsContract.Groups._ID);
                int titleColumn = groupCursor.getColumnIndex(ContactsContract.Groups.TITLE);
                while (groupCursor.moveToNext()) {
                    String id = groupCursor.getString(idColumn);
                    String title = groupCursor.getString(titleColumn);
                    // We are not interested in system groups
                    if (!TextUtils.isEmpty(title) && !title.startsWith("System Group:")) {
                        groupIdToTitleMap.put(id, title);
                    }
                }
            }
        }

        Map<String, List<String>> rawContactToGroupTitlesMap = new HashMap<>();
        final String[] membershipProjection = {
                ContactsContract.Data.RAW_CONTACT_ID,
                ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
        };
        final String membershipSelection = ContactsContract.Data.MIMETYPE + " = ?";
        final String[] membershipSelectionArgs = {ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE};

        // Query all group memberships to link contacts to groups
        try (Cursor membershipCursor = contentResolver.query(ContactsContract.Data.CONTENT_URI,
                membershipProjection, membershipSelection, membershipSelectionArgs, null)) {
            if (membershipCursor != null) {
                int rawContactIdColumn = membershipCursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID);
                int groupIdColumn = membershipCursor.getColumnIndex(ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID);
                while (membershipCursor.moveToNext()) {
                    String rawContactId = membershipCursor.getString(rawContactIdColumn);
                    String groupId = membershipCursor.getString(groupIdColumn);
                    String groupTitle = groupIdToTitleMap.get(groupId);
                    if (groupTitle != null) {
                        rawContactToGroupTitlesMap
                                .computeIfAbsent(rawContactId, k -> new ArrayList<>())
                                .add(groupTitle);
                    }
                }
            }
        }
        return rawContactToGroupTitlesMap;
    }

    public Map<String, List<String>> getRawContactGroupTitles(ContentResolver contentResolver) {
        return queryRawContactGroupTitles(contentResolver);
    }

    private static Map<String, Account> getRawContactAccounts(ContentResolver contentResolver) {
        Map<String, Account> accountsMap = new HashMap<>();
        final String[] projection = {
                ContactsContract.RawContacts._ID,
                ContactsContract.RawContacts.ACCOUNT_NAME,
                ContactsContract.RawContacts.ACCOUNT_TYPE
        };

        try (Cursor cursor = contentResolver.query(ContactsContract.RawContacts.CONTENT_URI, projection, null, null, null)) {
            if (cursor != null) {
                int idColumn = cursor.getColumnIndex(ContactsContract.RawContacts._ID);
                int nameColumn = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME);
                int typeColumn = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE);

                while (cursor.moveToNext()) {
                    String rawContactId = cursor.getString(idColumn);
                    String accountName = cursor.getString(nameColumn);
                    String accountType = cursor.getString(typeColumn);

                    if (!TextUtils.isEmpty(accountName) && !TextUtils.isEmpty(accountType)) {
                        accountsMap.put(rawContactId, new Account(accountName, accountType));
                    }
                }
            }
        }
        return accountsMap;
    }

    /**
     * Queries all contact events that pass the account/group filters.
     * <p>
     * This method is static because the UI uses it too. It therefore cannot see the worker's
     * {@link #isStopped()} state; the worker checks that itself while processing the result.
     */
    public static Cursor queryContactsEvents(Context context, ContentResolver contentResolver) throws OperationCanceledException {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Log.e(Constants.TAG, "Missing READ_CONTACTS permission!");
            return null;
        }
        return queryContactsEvents(context, contentResolver, queryRawContactGroupTitles(contentResolver));
    }

    /**
     * Same as {@link #queryContactsEvents(Context, ContentResolver)}, but reuses group memberships
     * the caller already queried.
     */
    public static Cursor queryContactsEvents(Context context, ContentResolver contentResolver,
                                             Map<String, List<String>> contactGroupMembership) throws OperationCanceledException {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Log.e(Constants.TAG, "Missing READ_CONTACTS permission!");
            return null;
        }

        if (Thread.currentThread().isInterrupted()) {
            throw new OperationCanceledException();
        }

        boolean groupFilteringEnabled = PreferencesHelper.isGroupFilteringEnabled(context);

        Map<String, Account> rawContactAccounts = getRawContactAccounts(contentResolver);
        HashMap<Account, HashSet<String>> blacklist = ProviderHelper.getAccountBlacklist(context);
        HashSet<String> addedEventsIdentifiers = new HashSet<>();

        // Define the columns we want to fetch in a single query
        // We exclude ACCOUNT_TYPE and ACCOUNT_NAME because they cause crashes on some devices
        // when queried from the Data table directly.
        String[] projection = new String[]{
                BaseColumns._ID,
                ContactsContract.Data.DISPLAY_NAME,
                ContactsContract.Data.LOOKUP_KEY,
                ContactsContract.CommonDataKinds.Event.START_DATE,
                ContactsContract.CommonDataKinds.Event.TYPE,
                ContactsContract.CommonDataKinds.Event.LABEL,
                ContactsContract.Data.RAW_CONTACT_ID
        };

        // The query is performed on the Data table, filtering for the Event mimetype
        String selection = ContactsContract.Data.MIMETYPE + " = ?";
        String[] selectionArgs = new String[]{ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE};

        // The resulting cursor to be returned
        MatrixCursor resultCursor = new MatrixCursor(new String[]{
                BaseColumns._ID,
                ContactsContract.Data.DISPLAY_NAME,
                ContactsContract.Data.LOOKUP_KEY,
                ContactsContract.CommonDataKinds.Event.START_DATE,
                ContactsContract.CommonDataKinds.Event.TYPE,
                ContactsContract.CommonDataKinds.Event.LABEL,
                ContactsContract.Data.RAW_CONTACT_ID
        });

        try (Cursor dataCursor = contentResolver.query(ContactsContract.Data.CONTENT_URI, projection, selection, selectionArgs, null)) {
            if (dataCursor == null) {
                Log.e(Constants.TAG, "Failed to query contacts data.");
                return resultCursor; // Return an empty cursor
            }

            int rawContactIdColumn = dataCursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID);
            int lookupKeyColumn = dataCursor.getColumnIndex(ContactsContract.Data.LOOKUP_KEY);
            int typeColumn = dataCursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.TYPE);
            int labelColumn = dataCursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.LABEL);
            int startDateColumn = dataCursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE);
            int displayNameColumn = dataCursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME);

            int idCounter = 0;
            while (dataCursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new OperationCanceledException();
                }

                // Retrieve account info from the pre-fetched map
                String rawContactId = dataCursor.getString(rawContactIdColumn);
                Account account = rawContactAccounts.get(rawContactId);

                boolean isBlacklisted = false;
                if (account != null) {
                    HashSet<String> blacklistedGroups = blacklist.get(account);

                    if (blacklistedGroups != null) {
                        // Check for full account blacklist first (applies always)
                        if (blacklistedGroups.contains(null)) {
                            isBlacklisted = true;
                        } else if (groupFilteringEnabled && !blacklistedGroups.isEmpty()) {
                            // If not fully blacklisted, check group-based blacklist (only if feature is enabled)
                            List<String> contactGroups = contactGroupMembership.get(rawContactId);

                            if (contactGroups != null && !contactGroups.isEmpty()) {
                                // A contact is only blacklisted if ALL of its groups are blacklisted
                                boolean allGroupsBlacklisted = true;
                                for (String groupTitle : contactGroups) {
                                    if (!blacklistedGroups.contains(groupTitle)) {
                                        allGroupsBlacklisted = false;
                                        break;
                                    }
                                }
                                if (allGroupsBlacklisted) {
                                    isBlacklisted = true;
                                }
                            } else {
                                // Contact has no group, check if "No Group" is blacklisted
                                if (blacklistedGroups.contains(Constants.GROUP_TITLE_NO_GROUP) ||
                                        blacklistedGroups.contains(context.getString(R.string.account_list_no_group))) {
                                    isBlacklisted = true;
                                }
                            }
                        }
                    }
                }


                if (!isBlacklisted) {
                    String lookupKey = dataCursor.getString(lookupKeyColumn);
                    int type = dataCursor.getInt(typeColumn);
                    String label = dataCursor.getString(labelColumn);
                    String startDate = dataCursor.getString(startDateColumn);

                    // Prevent adding the same event (birthday, anniversary) for the same contact twice
                    String eventIdentifier = lookupKey + type + label + startDate;
                    if (addedEventsIdentifiers.add(eventIdentifier)) {
                        resultCursor.newRow()
                                .add(idCounter++)
                                .add(dataCursor.getString(displayNameColumn))
                                .add(lookupKey)
                                .add(startDate)
                                .add(type)
                                .add(label)
                                .add(rawContactId);
                    }
                }
            }
        }

        return resultCursor;
    }

    public Cursor getContactsEvents(Context context, ContentResolver contentResolver) throws OperationCanceledException {
        return queryContactsEvents(context, contentResolver);
    }

    @VisibleForTesting
    String generateTitle(Context context, int eventType, Cursor cursor,
                                 int eventCustomLabelColumn, boolean includeAge, String displayName, int age, String lookupKey, Map<String, String> firstNameCache, Map<String, String> lastNameCache, boolean useLastNameFirst) {
        if (TextUtils.isEmpty(displayName)) {
            return null;
        }

        int effectiveEventType = eventType;
        String eventCustomLabel = null;
        if (eventType == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM) {
            eventCustomLabel = cursor.getString(eventCustomLabelColumn);
            if (TextUtils.isEmpty(eventCustomLabel) || eventCustomLabel.trim().isEmpty()) {
                // Fallback to OTHER if custom label is missing or empty
                effectiveEventType = ContactsContract.CommonDataKinds.Event.TYPE_OTHER;
                eventCustomLabel = null;
            }
        }

        String title = PreferencesHelper.getLabel(context, effectiveEventType, includeAge);

        // add jubilee icon
        if (isFullVersionUnlocked(context) && (includeAge)) {
            title = addJubileeIcon(context, title, age);
        }

        // Replace placeholders
        String formattedDisplayName = getDisplayName(context, lookupKey, displayName, firstNameCache, lastNameCache, useLastNameFirst);
        if (title.contains("{FIRSTNAME}")) {
            String firstName = getFirstName(context, lookupKey, displayName, firstNameCache);
            title = title.replace("{FIRSTNAME}", firstName);
        }
        title = title.replace("{NAME}", formattedDisplayName);
        if (includeAge) {
            title = title.replace("{AGE}", String.valueOf(age));
        }
        if (eventCustomLabel != null) {
            title = title.replace("{LABEL}", eventCustomLabel);
        }

        return title;
    }

    private String getDisplayName(Context context, String lookupKey, String displayName, Map<String, String> firstNameCache, Map<String, String> lastNameCache, boolean useLastNameFirst) {
        if (!useLastNameFirst) {
            return displayName;
        }

        String firstName = getFirstName(context, lookupKey, displayName, firstNameCache);
        String lastName = getLastName(context, lookupKey, displayName, lastNameCache);

        if (!TextUtils.isEmpty(lastName) && !TextUtils.isEmpty(firstName)) {
            return lastName + ", " + firstName;
        } else if (!TextUtils.isEmpty(lastName)) {
            return lastName;
        } else {
            return displayName; // Fallback to full display name
        }
    }

    private String getFirstName(Context context, String lookupKey, String displayName, Map<String, String> firstNameCache) {
        String firstName = firstNameCache.get(lookupKey);
        if (firstName == null && lookupKey != null) {
            firstName = getFirstNameFromLookupKey(context, lookupKey);
            // Fallback to splitting the display name if structured name is not available
            if (TextUtils.isEmpty(firstName)) {
                firstName = displayName.split("\\s+")[0];
            }
            firstNameCache.put(lookupKey, firstName);
        } else if (firstName == null) {
            // Fallback for when lookupKey is null for some reason
            firstName = displayName.split("\\s+")[0];
        }

        // Final fallback to ensure firstname is not empty if display name is not
        if (TextUtils.isEmpty(firstName) && !TextUtils.isEmpty(displayName)) {
            firstName = displayName;
        }
        return firstName;
    }

    private String getLastName(Context context, String lookupKey, String displayName, Map<String, String> lastNameCache) {
        String lastName = lastNameCache.get(lookupKey);
        if (lastName == null && lookupKey != null) {
            lastName = getLastNameFromLookupKey(context, lookupKey);
            // Fallback to splitting the display name if structured name is not available
            if (TextUtils.isEmpty(lastName) && displayName.contains(" ")) {
                lastName = displayName.substring(displayName.lastIndexOf(' ') + 1);
            }
            lastNameCache.put(lookupKey, lastName);
        } else if (lastName == null) {
            // Fallback for when lookupKey is null for some reason
            if (displayName.contains(" ")) {
                lastName = displayName.substring(displayName.lastIndexOf(' ') + 1);
            }
        }
        return lastName;
    }

    /**
     * Loads all structured names with a single query instead of one query per contact.
     *
     * @return {@code true} if the names could be prefetched; otherwise callers fall back to
     * querying each contact individually.
     */
    private boolean ensureStructuredNamesLoaded(Context context) {
        if (structuredNames != null) {
            return structuredNamesAvailable;
        }
        structuredNames = new HashMap<>();
        structuredNamesAvailable = false;
        String[] projection = {
                ContactsContract.Data.LOOKUP_KEY,
                ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
                ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME
        };
        try (Cursor cursor = context.getContentResolver().query(ContactsContract.Data.CONTENT_URI, projection,
                ContactsContract.Data.MIMETYPE + " = ?",
                new String[]{ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE}, null)) {
            if (cursor == null) {
                return false;
            }
            int lookupKeyColumn = cursor.getColumnIndex(ContactsContract.Data.LOOKUP_KEY);
            int givenNameColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME);
            int familyNameColumn = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME);
            if (lookupKeyColumn == -1 || givenNameColumn == -1 || familyNameColumn == -1) {
                return false;
            }
            while (cursor.moveToNext()) {
                String key = cursor.getString(lookupKeyColumn);
                if (key == null) {
                    continue;
                }
                String[] names = structuredNames.computeIfAbsent(key, k -> new String[2]);
                // A contact can have several structured names (one per raw contact); keep the first non-empty
                if (TextUtils.isEmpty(names[0])) {
                    names[0] = cursor.getString(givenNameColumn);
                }
                if (TextUtils.isEmpty(names[1])) {
                    names[1] = cursor.getString(familyNameColumn);
                }
            }
            structuredNamesAvailable = true;
        } catch (Exception e) {
            Log.w(Constants.TAG, "Bulk query for structured names failed, querying per contact", e);
        }
        return structuredNamesAvailable;
    }

    private String getFirstNameFromLookupKey(Context context, String lookupKey) {
        if (lookupKey == null) {
            return null;
        }
        if (ensureStructuredNamesLoaded(context)) {
            String[] names = structuredNames.get(lookupKey);
            return names != null && !TextUtils.isEmpty(names[0]) ? names[0] : null;
        }
        Uri lookupUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, lookupKey);
        Uri dataUri = Uri.withAppendedPath(lookupUri, ContactsContract.Contacts.Data.CONTENT_DIRECTORY);

        String[] projection = {ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME};
        String selection = ContactsContract.Data.MIMETYPE + " = ?";
        String[] selectionArgs = {ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE};

        try (Cursor cursor = context.getContentResolver().query(dataUri, projection, selection, selectionArgs, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    int givenNameColumnIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME);
                    if (givenNameColumnIndex != -1) {
                        String givenName = cursor.getString(givenNameColumnIndex);
                        if (!TextUtils.isEmpty(givenName)) {
                            return givenName;
                        }
                    }
                }
            }
        } catch (Exception e) {
            // No lookup key in release logs: it identifies a contact
            Log.e(Constants.TAG, "Error querying for given name", e);
        }
        return null;
    }

    private String getLastNameFromLookupKey(Context context, String lookupKey) {
        if (lookupKey == null) {
            return null;
        }
        if (ensureStructuredNamesLoaded(context)) {
            String[] names = structuredNames.get(lookupKey);
            return names != null && !TextUtils.isEmpty(names[1]) ? names[1] : null;
        }
        Uri lookupUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, lookupKey);
        Uri dataUri = Uri.withAppendedPath(lookupUri, ContactsContract.Contacts.Data.CONTENT_DIRECTORY);

        String[] projection = {ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME};
        String selection = ContactsContract.Data.MIMETYPE + " = ?";
        String[] selectionArgs = {ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE};

        try (Cursor cursor = context.getContentResolver().query(dataUri, projection, selection, selectionArgs, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    int familyNameColumnIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME);
                    if (familyNameColumnIndex != -1) {
                        String familyName = cursor.getString(familyNameColumnIndex);
                        if (!TextUtils.isEmpty(familyName)) {
                            return familyName;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(Constants.TAG, "Error querying for family name", e);
        }
        return null;
    }

    private String addJubileeIcon(Context context, String title, int age) {
        if (!PreferencesHelper.isJubileeEnabled(context)) {
            return title;
        }

        if (jubileeYears == null) {
            // Always initialize the set to prevent NullPointerException
            jubileeYears = new HashSet<>();
            String jubileeYearsStr = PreferencesHelper.getJubileeYears(context);
            if (!TextUtils.isEmpty(jubileeYearsStr)) {
                try {
                    Arrays.stream(jubileeYearsStr.split(",")).map(String::trim).map(Integer::parseInt).forEach(jubileeYears::add);
                } catch (NumberFormatException e) {
                    Log.e(Constants.TAG, "Invalid jubilee years format in preferences. No jubilee icons will be shown.", e);
                    // In case of error, clear the set to be safe
                    jubileeYears.clear();
                }
            }
        }

        if (jubileeYears.contains(age)) {
            String icon = PreferencesHelper.getJubileeIcon(context);
            if (!TextUtils.isEmpty(icon)) {
                return icon + " " + title;
            }
        }
        return title;
    }

    private ContentProviderOperation insertEvent(Context context, long calendarId,
                                                 long dtstart, String title, String description, String lookupKey, String eventUid, boolean hasReminders)
            throws OperationCanceledException {
        if (isStopped()) {
            throw new OperationCanceledException();
        }

        ContentProviderOperation.Builder builder =
                ContentProviderOperation.newInsert(CalendarHelper.getBirthdayAdapterUri(context, CalendarContract.Events.CONTENT_URI));

        long dtend = dtstart + DateUtils.DAY_IN_MILLIS;

        builder.withValue(CalendarContract.Events.CALENDAR_ID, calendarId);
        builder.withValue(CalendarContract.Events.DTSTART, dtstart);
        builder.withValue(CalendarContract.Events.DTEND, dtend);
        builder.withValue(CalendarContract.Events.EVENT_TIMEZONE, "UTC");

        builder.withValue(CalendarContract.Events.ALL_DAY, 1);
        builder.withValue(CalendarContract.Events.TITLE, title);
        builder.withValue(CalendarContract.Events.DESCRIPTION, description);
        builder.withValue(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED);
        builder.withValue(CalendarContract.Events.UID_2445, eventUid);

        builder.withValue(CalendarContract.Events.HAS_ALARM, hasReminders ? 1 : 0);

        builder.withValue(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_FREE);

        if (lookupKey != null) {
            builder.withValue(CalendarContract.Events.CUSTOM_APP_PACKAGE, context.getPackageName());
            // Use appendPath() to ensure the lookupKey is properly encoded if it contains special characters
            Uri contactLookupUri = ContactsContract.Contacts.CONTENT_LOOKUP_URI.buildUpon()
                    .appendPath(lookupKey)
                    .build();
            builder.withValue(CalendarContract.Events.CUSTOM_APP_URI, contactLookupUri.toString());
        }

        return builder.build();
    }


    public record ParsedEventDate(MonthDay monthDay, Integer birthYear) {
            public ParsedEventDate(MonthDay monthDay, Integer birthYear) {
                this.monthDay = monthDay;
                this.birthYear = (birthYear != null && birthYear >= 1800) ? birthYear : null;
            }

            public boolean hasYear() {
                return birthYear != null;
            }

            public Date toDate() {
                int yearToUse = hasYear() ? birthYear : 1700;
                LocalDate localDate;
                if (monthDay.equals(MonthDay.of(2, 29)) && !Year.isLeap(yearToUse)) {
                    localDate = LocalDate.of(yearToUse, 3, 1);
                } else {
                    localDate = monthDay.atYear(yearToUse);
                }
                return new Date(localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
            }

            public long getDtStartForYear(int targetYear) {
                LocalDate date;
                if (monthDay.equals(MonthDay.of(2, 29)) && !Year.isLeap(targetYear)) {
                    date = LocalDate.of(targetYear, 3, 1);
                } else {
                    date = monthDay.atYear(targetYear);
                }
                return date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            }
        }

    @VisibleForTesting
    ParsedEventDate parseEventDateString(Context context, String eventDateString, String displayName)
            throws OperationCanceledException {
        if (isStopped()) {
            throw new OperationCanceledException();
        }
        if (TextUtils.isEmpty(eventDateString)) {
            return null;
        }

        String[] formatsToTry;
        if (PreferencesHelper.getPreferDDSlashMM(context)) {
            formatsToTry = new String[]{"yyyy-MM-dd", "--MM-dd", "yyyyMMdd", "dd.MM.yyyy", "yyyy.MM.dd", "dd/MM/yyyy", "dd/MM"};
        } else {
            formatsToTry = new String[]{"yyyy-MM-dd", "--MM-dd", "yyyyMMdd", "MM/dd/yyyy", "MM/dd"};
        }

        for (String format : formatsToTry) {
            boolean hasYearFormat = !format.equals("--MM-dd") && !format.equals("dd/MM") && !format.equals("MM/dd");
            ParsedEventDate parsedDate = parseStringWithSimpleDateFormat(eventDateString, format, hasYearFormat);
            if (parsedDate != null) {
                return parsedDate;
            }
        }

        // If all other formats fail, try to parse as a raw timestamp
        try {
            long epochMillis = Long.parseLong(eventDateString);
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            cal.setTimeInMillis(epochMillis);
            int year = cal.get(Calendar.YEAR);
            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            return new ParsedEventDate(MonthDay.of(month, day), year);
        } catch (NumberFormatException e) {
            // Release logs must not contain the contact's name or birthday; details only in debug builds
            Log.w(Constants.TAG, "Could not parse a contact date.");
            Log.d(Constants.TAG, "Could not parse date string: '" + eventDateString + "' for contact: '" + displayName + "'");
            return null;
        }
    }

    /**
     * Some contact sources append a time to the date (e.g. "1990-05-12T00:00:00Z"). Such a suffix
     * is accepted; any other trailing text makes the date invalid.
     */
    private static final Pattern TRAILING_TIME_PATTERN = Pattern.compile("^[T ]\\d{1,2}:\\d{2}.*$");

    private ParsedEventDate parseStringWithSimpleDateFormat(String input, String format, boolean hasYearFormat) {
        String effectiveFormat = hasYearFormat ? format : "yyyy " + format;
        String effectiveInput = hasYearFormat ? input : "2000 " + input;

        SimpleDateFormat dateFormat = new SimpleDateFormat(effectiveFormat, Locale.US);
        dateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        dateFormat.setLenient(false);

        ParsePosition position = new ParsePosition(0);
        Date parsedDate = dateFormat.parse(effectiveInput, position);
        if (parsedDate == null || position.getErrorIndex() >= 0) {
            return null;
        }
        String rest = effectiveInput.substring(position.getIndex());
        if (!rest.isEmpty() && !TRAILING_TIME_PATTERN.matcher(rest).matches()) {
            return null;
        }

        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.setTime(parsedDate);
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        MonthDay monthDay = MonthDay.of(month, day);
        Integer birthYear = null;
        if (hasYearFormat) {
            int currentYear = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.YEAR);
            birthYear = pivotTwoDigitYear(cal.get(Calendar.YEAR), currentYear);
        }
        return new ParsedEventDate(monthDay, birthYear);
    }

    /**
     * Maps a two-digit year (e.g. "05/12/90") to the most recent matching year not in the future,
     * so the age is kept instead of being silently dropped. Other years are returned unchanged.
     */
    @VisibleForTesting
    static int pivotTwoDigitYear(int year, int currentYear) {
        if (year < 0 || year >= 100) {
            return year;
        }
        int century = (currentYear / 100) * 100;
        int candidate = century + year;
        return candidate > currentYear ? candidate - 100 : candidate;
    }
}

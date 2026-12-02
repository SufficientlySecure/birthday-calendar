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

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.annotation.SuppressLint
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.util.AccountHelper
import fr.heinisch.birthdayadapter.util.SyncStatusManager
import fr.heinisch.birthdayadapter.util.VersionHelper
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class BasePreferenceFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                BirthdayAdapterTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        BasePreferenceScreen(lifecycleOwner = viewLifecycleOwner)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BasePreferenceScreen(lifecycleOwner: LifecycleOwner) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val prefEnabledKey = stringResource(R.string.pref_enabled_key)
    val defaultPrefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    var isTipDismissed by remember {
        mutableStateOf(defaultPrefs.getBoolean("dismissed_custom_events_tip", false))
    }

    val isOneMonthPassed = remember(context) {
        try {
            val installTime = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
            val oneMonth = TimeUnit.DAYS.toMillis(30)
            System.currentTimeMillis() - installTime >= oneMonth
        } catch (_: Exception) {
            true
        }
    }

    val accountHelper = remember(context) { AccountHelper(context) }
    val syncStatusPrefs = remember(context) {
        context.getSharedPreferences("sync_status_prefs", Context.MODE_PRIVATE)
    }

    // Start from the stored preference (cheap); the real account state is checked on a
    // background thread below. Calling AccountManager here would block composition with IPC.
    var isEnabled by remember { mutableStateOf(defaultPrefs.getBoolean(prefEnabledKey, false)) }
    var lastSyncTimestamp by remember {
        mutableLongStateOf(syncStatusPrefs.getLong("last_sync_timestamp", 0))
    }
    var currentTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var workInfo by remember { mutableStateOf<WorkInfo?>(null) }

    // Observe WorkManager periodic sync schedule
    DisposableEffect(lifecycleOwner) {
        val liveData = WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData("periodic_sync")
        val observer = androidx.lifecycle.Observer<List<WorkInfo>> { list ->
            workInfo = list.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
        }
        liveData.observe(lifecycleOwner, observer)
        onDispose {
            liveData.removeObserver(observer)
        }
    }

    // Refresh current time every 60s for relative time updates
    LaunchedEffect(Unit) {
        while (isActive) {
            currentTime = System.currentTimeMillis()
            delay(60.seconds)
        }
    }

    // SharedPreferences listener for last sync timestamp
    val prefChangeListener = remember {
        SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
            if (key == "last_sync_timestamp") {
                lastSyncTimestamp = sharedPreferences.getLong("last_sync_timestamp", 0)
            }
        }
    }

    DisposableEffect(syncStatusPrefs) {
        syncStatusPrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
        onDispose {
            syncStatusPrefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
        }
    }

    // Observe SyncStatusManager to update lastSyncTimestamp and currentTime when worker finishes
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.Observer<Boolean> { syncing ->
            if (!syncing) {
                lastSyncTimestamp = syncStatusPrefs.getLong("last_sync_timestamp", 0)
                currentTime = System.currentTimeMillis()
            }
        }
        SyncStatusManager.getInstance().isSyncing().observe(lifecycleOwner, observer)
        onDispose {
            SyncStatusManager.getInstance().isSyncing().removeObserver(observer)
        }
    }

    // Check account activation state when screen appears
    LaunchedEffect(Unit) {
        coroutineScope.launch(Dispatchers.IO) {
            val activated = accountHelper.isAccountActivated()
            launch(Dispatchers.Main) {
                isEnabled = activated
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val essentialPermissionsGranted = AccountHelper.REQUIRED_PERMISSIONS.all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }

        if (essentialPermissionsGranted) {
            coroutineScope.launch(Dispatchers.IO) {
                accountHelper.addAccountAndSync()
                launch(Dispatchers.Main) {
                    isEnabled = true
                    PreferenceManager.getDefaultSharedPreferences(context).edit {
                        putBoolean(prefEnabledKey, true)
                    }
                }
            }
        } else {
            isEnabled = false
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putBoolean(prefEnabledKey, false)
            }
            Toast.makeText(context, R.string.permission_denied, Toast.LENGTH_LONG).show()
        }
    }

    fun checkAndRequestPermissions() {
        val missingPermissions = AccountHelper.REQUIRED_PERMISSIONS.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isEmpty()) {
            coroutineScope.launch(Dispatchers.IO) {
                accountHelper.addAccountAndSync()
                launch(Dispatchers.Main) {
                    isEnabled = true
                    PreferenceManager.getDefaultSharedPreferences(context).edit {
                        putBoolean(prefEnabledKey, true)
                    }
                }
            }
        } else {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }

    val syncSummary = remember(lastSyncTimestamp, workInfo, isEnabled, currentTime) {
        // isEnabled mirrors the account state checked off the main thread
        buildSyncSummary(context, lastSyncTimestamp, workInfo, isEnabled)
    }

    var isFullVersion by remember { mutableStateOf(VersionHelper.isFullVersionUnlocked(context)) }

    DisposableEffect(context) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == VersionHelper.PREF_FULL_VERSION_PURCHASED) {
                isFullVersion = VersionHelper.isFullVersionUnlocked(context)
            }
        }
        defaultPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            defaultPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    val pm = remember(context) { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var isIgnoringBattery by remember {
        mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName))
    }
    var isAutoRevokeWhitelisted by remember {
        mutableStateOf(
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.packageManager.isAutoRevokeWhitelisted
            } else {
                true
            }
        )
    }

    val currentLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(currentLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    isAutoRevokeWhitelisted = context.packageManager.isAutoRevokeWhitelisted
                }
                coroutineScope.launch(Dispatchers.IO) {
                    val activated = accountHelper.isAccountActivated()
                    launch(Dispatchers.Main) {
                        isEnabled = activated
                        if (!activated) {
                            PreferenceManager.getDefaultSharedPreferences(context).edit {
                                putBoolean(prefEnabledKey, false)
                            }
                        }
                    }
                }
            }
        }
        currentLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            currentLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val hasReadContactsPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CONTACTS
    ) == PackageManager.PERMISSION_GRANTED

    var hasContactsEvents by remember { mutableStateOf<Boolean?>(null) }
    var hasCustomContactsEvents by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(isEnabled, lastSyncTimestamp, hasReadContactsPermission) {
        if (isEnabled && hasReadContactsPermission) {
            coroutineScope.launch(Dispatchers.IO) {
                // One pass over the contacts instead of two full scans
                val summary = fr.heinisch.birthdayadapter.service.BirthdayWorker.summarizeContactsEvents(context)
                val hasEvents = summary.hasEvents
                val hasCustom = summary.hasNonBirthdayEvents
                launch(Dispatchers.Main) {
                    hasContactsEvents = hasEvents
                    hasCustomContactsEvents = hasCustom
                    if (hasCustom == true && !defaultPrefs.getBoolean("dismissed_custom_events_tip", false)) {
                        defaultPrefs.edit { putBoolean("dismissed_custom_events_tip", true) }
                        isTipDismissed = true
                    }
                }
            }
        } else {
            hasContactsEvents = null
            hasCustomContactsEvents = null
        }
    }

    BasePreferenceScreenContent(
        isEnabled = isEnabled,
        hasReadContactsPermission = hasReadContactsPermission,
        hasContactsEvents = hasContactsEvents,
        hasCustomContactsEvents = hasCustomContactsEvents,
        isTipDismissed = isTipDismissed,
        isOneMonthPassed = isOneMonthPassed,
        syncSummary = syncSummary,
        isFullVersion = isFullVersion,
        isIgnoringBattery = isIgnoringBattery,
        isAutoRevokeWhitelisted = isAutoRevokeWhitelisted,
        onEnableChange = { checked ->
            if (checked) {
                checkAndRequestPermissions()
            } else {
                isEnabled = false
                defaultPrefs.edit { putBoolean(prefEnabledKey, false) }
                coroutineScope.launch(Dispatchers.IO) {
                    accountHelper.removeAccount()
                }
            }
        },
        onForceSync = {
            accountHelper.differentialSync()
        },
        onDismissTip = {
            defaultPrefs.edit { putBoolean("dismissed_custom_events_tip", true) }
            isTipDismissed = true
        }
    )
}

@Composable
internal fun BasePreferenceScreenContent(
    isEnabled: Boolean,
    hasReadContactsPermission: Boolean,
    hasContactsEvents: Boolean?,
    hasCustomContactsEvents: Boolean? = false,
    isTipDismissed: Boolean,
    isOneMonthPassed: Boolean,
    syncSummary: String,
    isFullVersion: Boolean,
    isIgnoringBattery: Boolean,
    isAutoRevokeWhitelisted: Boolean,
    onEnableChange: (Boolean) -> Unit,
    onForceSync: () -> Unit,
    onDismissTip: () -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // Status Category
        PreferenceCategoryHeader(title = stringResource(R.string.pref_enable))
        SwitchPreferenceItem(
            title = stringResource(R.string.pref_enable_switch),
            summary = stringResource(R.string.pref_enable_summary),
            iconRes = R.drawable.ic_cake,
            checked = isEnabled,
            onCheckedChange = onEnableChange
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // Contacts Category
        PreferenceCategoryHeader(title = stringResource(R.string.pref_contacts))
        ClickablePreferenceItem(
            title = stringResource(R.string.pref_contacts_open),
            summary = stringResource(R.string.pref_contacts_summary),
            iconRes = R.drawable.ic_contacts,
            onClick = {
                val intent = Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
                context.startActivityOrShowError(intent)
            }
        )

        if (isEnabled && hasReadContactsPermission && hasContactsEvents == false) {
            NoContactsEventsCard()
        }

        if (!isTipDismissed && isOneMonthPassed && isEnabled && hasReadContactsPermission && hasContactsEvents == true && hasCustomContactsEvents != true) {
            CustomEventsInfoCard(onDismiss = onDismissTip)
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // Calendar Category
        PreferenceCategoryHeader(title = stringResource(R.string.pref_calendar))
        ClickablePreferenceItem(
            title = stringResource(R.string.pref_calendar_open),
            summary = stringResource(R.string.pref_calendar_summary),
            iconRes = R.drawable.ic_calendar,
            onClick = {
                val builder = CalendarContract.CONTENT_URI.buildUpon()
                builder.appendPath("time")
                ContentUris.appendId(builder, Calendar.getInstance().timeInMillis)
                val intent = Intent(Intent.ACTION_VIEW).setData(builder.build())
                context.startActivityOrShowError(intent)
            }
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // Sync Category
        PreferenceCategoryHeader(title = stringResource(R.string.pref_sync))
        ClickablePreferenceItem(
            title = stringResource(R.string.pref_force_sync),
            summary = syncSummary,
            iconRes = R.drawable.ic_sync,
            onClick = onForceSync
        )

        if (isFullVersion) {
            val showBattery = !isIgnoringBattery
            val showAutoRevoke = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && !isAutoRevokeWhitelisted

            if (showBattery || showAutoRevoke) {
                BackgroundRestrictionSectionCard(
                    showBatteryOptimization = showBattery,
                    showAutoRevoke = showAutoRevoke,
                    onBatteryClick = {
                        try {
                            @SuppressLint("BatteryLife")
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = ("package:" + context.packageName).toUri()
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            try {
                                val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                context.startActivity(fallback)
                            } catch (_: Exception) {}
                        }
                    },
                    onAutoRevokeClick = {
                        try {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = ("package:" + context.packageName).toUri()
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    }
                )
            }
        }
    }
}

@Composable
internal fun BackgroundRestrictionSectionCard(
    showBatteryOptimization: Boolean,
    showAutoRevoke: Boolean,
    onBatteryClick: () -> Unit,
    onAutoRevokeClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.card_background_restriction_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (showBatteryOptimization) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.pref_ignore_battery_optimizations_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onBatteryClick,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(text = stringResource(R.string.pref_ignore_battery_optimizations_title))
                }
            }

            if (showBatteryOptimization && showAutoRevoke) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
            }

            if (showAutoRevoke) {
                Spacer(modifier = Modifier.height(if (showBatteryOptimization) 0.dp else 8.dp))
                Text(
                    text = stringResource(R.string.pref_disable_permission_monitoring_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onAutoRevokeClick,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(text = stringResource(R.string.card_auto_revoke_action))
                }
            }
        }
    }
}

@Composable
internal fun NoContactsEventsCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.card_no_contacts_data_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.card_no_contacts_data_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun CustomEventsInfoCard(onDismiss: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.card_custom_events_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                androidx.compose.material3.IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        painter = painterResource(android.R.drawable.ic_menu_close_clear_cancel),
                        contentDescription = stringResource(R.string.dismiss),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.card_custom_events_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Starts [intent], or tells the user when no app can handle it (e.g. no contacts or calendar app
 * on the device) instead of crashing with an ActivityNotFoundException.
 */
private fun Context.startActivityOrShowError(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.no_app_found, Toast.LENGTH_SHORT).show()
    }
}

internal fun buildSyncSummary(
    context: Context,
    lastSync: Long,
    workInfo: WorkInfo?,
    isAccountActivated: Boolean
): String {
    var summary: String = if (lastSync == 0L) {
        context.getString(R.string.last_sync_never)
    } else {
        context.getString(
            R.string.last_sync,
            DateUtils.getRelativeTimeSpanString(lastSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        )
    }

    if (isAccountActivated && workInfo != null &&
        workInfo.state == WorkInfo.State.ENQUEUED
    ) {
        val now = System.currentTimeMillis()
        val nextRun = workInfo.nextScheduleTimeMillis

        if (nextRun > now) {
            summary += "\n" + context.getString(
                R.string.next_sync,
                DateUtils.getRelativeTimeSpanString(nextRun, now, DateUtils.MINUTE_IN_MILLIS)
            )
        }
    }

    return summary
}

@Composable
private fun PreferenceCategoryHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun SwitchPreferenceItem(
    title: String,
    summary: String,
    iconRes: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        onClick = { onCheckedChange(!checked) },
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        }
    }
}

@Composable
private fun ClickablePreferenceItem(
    title: String,
    summary: String,
    iconRes: Int,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

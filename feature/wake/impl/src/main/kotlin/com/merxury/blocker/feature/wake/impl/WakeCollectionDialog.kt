// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.feature.wake.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.merxury.blocker.core.designsystem.component.BlockerFilterChip
import com.merxury.blocker.core.designsystem.component.BlockerTextButton
import com.merxury.blocker.core.designsystem.component.BlockerWarningAlertDialog
import com.merxury.blocker.core.model.preference.WakeCollection
import com.merxury.blocker.core.model.preference.WakeCollectionMode
import com.merxury.blocker.core.model.wake.WakeRowCounts
import com.merxury.blocker.feature.wake.api.R.string

@Composable
internal fun WakeCollectionDialog(
    saved: WakeCollection,
    rowCounts: WakeRowCounts,
    onSave: (WakeCollection) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by rememberSaveable(saved) { mutableStateOf(saved.mode) }
    var minutes by rememberSaveable(saved) { mutableIntStateOf(saved.intervalMinutes) }
    var limit by rememberSaveable(saved) { mutableIntStateOf(saved.recordLimit) }
    var confirmTrim by rememberSaveable(saved) { mutableStateOf(false) }
    val edited = WakeCollection(mode, minutes, limit)
    if (confirmTrim) {
        BlockerWarningAlertDialog(
            title = stringResource(string.feature_wake_api_collection_limit),
            text = stringResource(string.feature_wake_api_collection_trim, limit),
            onDismissRequest = { confirmTrim = false },
            onConfirmRequest = {
                onSave(edited)
                onDismiss()
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(string.feature_wake_api_collection)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeOptions(mode) { mode = it }
                if (mode == WakeCollectionMode.AUTOMATIC) {
                    NumberOptions(stringResource(string.feature_wake_api_collection_period), WakeCollection.intervals, minutes, { minutes = it }) {
                        wakeIntervalLabel(it)
                    }
                }
                if (mode != WakeCollectionMode.OFF) {
                    NumberOptions(stringResource(string.feature_wake_api_collection_limit), WakeCollection.recordLimits, limit, { limit = it }) {
                        it.toString()
                    }
                }
                val explanation = when (mode) {
                    WakeCollectionMode.AUTOMATIC -> string.feature_wake_api_collection_auto_help
                    WakeCollectionMode.MANUAL -> string.feature_wake_api_collection_manual_help
                    WakeCollectionMode.OFF -> string.feature_wake_api_collection_off_help
                }
                Text(stringResource(explanation), style = MaterialTheme.typography.bodyMedium)
                if (mode != WakeCollectionMode.AUTOMATIC) {
                    Text(stringResource(string.feature_wake_api_collection_rules), style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    text = stringResource(string.feature_wake_api_collection_rows, rowCounts.unchanged, rowCounts.written, rowCounts.removed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            BlockerTextButton(onClick = {
                if (limit < saved.recordLimit) {
                    confirmTrim = true
                } else {
                    if (edited != saved) onSave(edited)
                    onDismiss()
                }
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            BlockerTextButton(onClick = onDismiss) { Text(stringResource(string.feature_wake_api_cancel)) }
        },
    )
}

@Composable
private fun ModeOptions(mode: WakeCollectionMode, onMode: (WakeCollectionMode) -> Unit) {
    Column(Modifier.selectableGroup()) {
        WakeCollectionMode.entries.forEach { option ->
            val label = when (option) {
                WakeCollectionMode.AUTOMATIC -> string.feature_wake_api_collection_auto
                WakeCollectionMode.MANUAL -> string.feature_wake_api_collection_manual
                WakeCollectionMode.OFF -> string.feature_wake_api_collection_off
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = option == mode, role = Role.RadioButton, onClick = { onMode(option) }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(selected = mode == option, onClick = null)
                Text(stringResource(label))
            }
        }
    }
}

@Composable
private fun NumberOptions(
    heading: String,
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    label: @Composable (Int) -> String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                BlockerFilterChip(
                    selected = selected == option,
                    onSelectedChange = { onSelect(option) },
                ) {
                    Text(label(option))
                }
            }
        }
    }
}

@Composable
internal fun wakeIntervalLabel(minutes: Int): String = if (minutes < 60) {
    stringResource(string.feature_wake_api_collection_minutes, minutes)
} else {
    stringResource(string.feature_wake_api_collection_hours, minutes / 60)
}

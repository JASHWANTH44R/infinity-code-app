package com.infinitycode.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.infinitycode.R
import com.infinitycode.sync.SyncConflict
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Same-file conflict picker: both versions are preserved until the user chooses.
 * Dismiss requests are ignored (no silent default); the user must pick a side.
 */
@Composable
fun SyncConflictDialog(
    conflict: SyncConflict,
    onKeepMine: () -> Unit,
    onUseCloud: () -> Unit,
) {
    val formatter = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
    AlertDialog(
        onDismissRequest = { /* forced choice: never silently overwrite */ },
        title = { Text(stringResource(R.string.sync_conflict_title)) },
        text = {
            Text(
                stringResource(R.string.sync_conflict_body, conflict.relativePath) +
                    "\n\n" +
                    "• ${stringResource(R.string.sync_conflict_keep_mine)}: " +
                    "${formatBytes(conflict.localSizeBytes)} · ${formatter.format(Date(conflict.localUpdatedAtMs))}\n" +
                    "• ${stringResource(R.string.sync_conflict_use_cloud)}: " +
                    "${formatBytes(conflict.remoteSizeBytes)} · ${formatter.format(Date(conflict.remoteUpdatedAtMs))}",
                modifier = Modifier.testTag("sync_conflict_body"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onKeepMine,
                modifier = Modifier.testTag("sync_conflict_keep_mine_button"),
            ) {
                Text(stringResource(R.string.sync_conflict_keep_mine))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onUseCloud,
                modifier = Modifier.testTag("sync_conflict_use_cloud_button"),
            ) {
                Text(stringResource(R.string.sync_conflict_use_cloud))
            }
        },
        modifier = Modifier.testTag("sync_conflict_dialog"),
    )
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}

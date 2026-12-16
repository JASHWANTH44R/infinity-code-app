package com.infinitycode.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.infinitycode.announcements.AnnouncementNotice
import com.infinitycode.announcements.AnnouncementType
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import kotlinx.coroutines.delay

@Composable
fun HomeAnnouncementBannerStack(
    notices: List<AnnouncementNotice>,
    onDismissNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (notices.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("home_announcement_banner_stack"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        notices.forEach { notice ->
            AnnouncementBannerCard(
                notice = notice,
                onDismiss = { onDismissNotice(notice.id) },
            )
        }
    }
}

@Composable
fun AnnouncementBannerCard(
    notice: AnnouncementNotice,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accentColor = when (notice.type) {
        AnnouncementType.UPDATE -> SuccessGreen
        AnnouncementType.INFO -> MaterialTheme.colorScheme.primary
        AnnouncementType.MAINTENANCE -> WarningAmber
    }
    val icon = when (notice.type) {
        AnnouncementType.UPDATE -> Icons.Rounded.SystemUpdate
        AnnouncementType.INFO -> Icons.Rounded.Info
        AnnouncementType.MAINTENANCE -> Icons.Rounded.Build
    }
    val isDismissible = notice.type == AnnouncementType.UPDATE || notice.type == AnnouncementType.INFO

    Surface(
        shape = MaterialTheme.shapes.small,
        color = accentColor.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("announcement_banner_${notice.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (isDismissible) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = notice.type.id,
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = notice.title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("announcement_banner_title_${notice.id}"),
                )
                Text(
                    text = notice.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("announcement_banner_message_${notice.id}"),
                )
                notice.formattedEndsAtUtc()?.let { formattedEnd ->
                    if (notice.type == AnnouncementType.MAINTENANCE) {
                        Text(
                            text = "Until: $formattedEnd",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            modifier = Modifier.testTag("announcement_banner_end_${notice.id}"),
                        )
                    }
                }
            }
            if (isDismissible) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("announcement_dismiss_${notice.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss announcement",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun BlockingMaintenanceScreen(
    notice: AnnouncementNotice,
    isRefreshing: Boolean,
    onRetry: () -> Unit,
    onTickTimeWindow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Re-evaluate time window every second so the blocking screen automatically clears the instant
    // the maintenance window ends, even without pressing Retry.
    LaunchedEffect(notice.id, notice.endsAtMs) {
        while (true) {
            delay(1_000L)
            onTickTimeWindow()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier
            .fillMaxSize()
            .testTag("blocking_maintenance_screen"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.6f)),
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = WarningAmber.copy(alpha = 0.16f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = "Maintenance in progress",
                            tint = WarningAmber,
                            modifier = Modifier
                                .padding(14.dp)
                                .size(28.dp),
                        )
                    }

                    Text(
                        text = notice.title,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("blocking_maintenance_title"),
                    )

                    Text(
                        text = notice.message,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("blocking_maintenance_message"),
                    )

                    val endLabel = notice.formattedEndsAtUtc() ?: "When maintenance completes"
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ) {
                        Text(
                            text = "Estimated end: $endLabel",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("blocking_maintenance_end_time"),
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Button(
                        onClick = onRetry,
                        enabled = !isRefreshing,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("blocking_maintenance_retry_button"),
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking status…")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Retry")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PushAnnouncementPermissionDialog(
    onConfirmRequestPermission: () -> Unit,
    onDeclineKeepBannersOnly: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDeclineKeepBannersOnly,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Campaign,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text("Enable Announcement Notifications?") },
        text = {
            Text(
                "Allow notifications to receive Infinity Code update and maintenance announcements " +
                    "on the \"announcements\" topic. Announcement requests never include your sign-in, " +
                    "API keys, or personal data. If you decline, you will still see in-app announcement banners."
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmRequestPermission,
                modifier = Modifier.testTag("push_permission_rationale_allow_button"),
            ) {
                Text("Continue")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDeclineKeepBannersOnly,
                modifier = Modifier.testTag("push_permission_rationale_decline_button"),
            ) {
                Text("Keep In-App Banners Only")
            }
        },
        modifier = Modifier.testTag("push_permission_rationale_dialog"),
    )
}

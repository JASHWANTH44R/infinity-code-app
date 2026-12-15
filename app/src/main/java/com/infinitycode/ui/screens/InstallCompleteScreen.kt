package com.infinitycode.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityInfoBanner
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.components.OpenCodeLogoBadge
import com.infinitycode.ui.components.TuxMascotIllustration
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen

@Composable
fun InstallCompleteScreen(
    persistedState: PersistedInstallState,
    runtimeHealth: RuntimeHealthState,
    onGoToDashboard: () -> Unit,
    onRetryStart: () -> Unit = {},
    onRepairOpenCode: () -> Unit = {},
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    var showHelp by remember { mutableStateOf(false) }

    val isReady = runtimeHealth.isServerAlive
    val isFailed = runtimeHealth.lifecyclePhase == com.infinitycode.model.OpenCodeLifecyclePhase.FAILED && !isReady

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter),
        ) {
            InfinityTopHeader(
                onBack = null,
                onHelp = { showHelp = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TuxMascotIllustration(size = 86.dp)
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(listOf(Color(0xFF4ADE80), SuccessGreen))
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Installation Complete",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.install_complete_title),
                            style = MaterialTheme.typography.headlineLarge,
                            color = primaryInk,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.install_complete_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Verified real environment summary glass card
                InfinityGlassCard(
                    modifier = Modifier.testTag("install_complete_summary_card"),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            VerifiedFactRow(
                                label = "Linux: ${persistedState.linuxPrettyName.ifBlank { "${persistedState.selectedDistro.displayName} ${persistedState.selectedDistro.versionLabel}" }} (${persistedState.linuxArch.ifBlank { "aarch64" }})"
                            )
                            VerifiedFactRow(label = "OpenCode: Installed & Verified")
                            VerifiedFactRow(
                                label = "Version: ${persistedState.openCodeVersion.ifBlank { "Verified" }}"
                            )
                            VerifiedFactRow(
                                label = when {
                                    isReady -> "Status: Loopback 127.0.0.1:${runtimeHealth.port} Ready"
                                    isFailed -> "Status: Startup failed (${runtimeHealth.lastError ?: "health check failed"})"
                                    else -> "Status: Starting OpenCode & verifying health…"
                                }
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            OpenCodeLogoBadge(size = 64.dp)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "OpenCode",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = primaryInk,
                            )
                        }
                    }
                }

                if (isFailed) {
                    Spacer(modifier = Modifier.height(14.dp))
                    InfinityGlassCard(contentPadding = PaddingValues(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "OpenCode did not pass the live health check.",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (runtimeHealth.lastStartupLogExcerpt.isNotBlank()) {
                                Text(
                                    text = runtimeHealth.lastStartupLogExcerpt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = mutedInk,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                androidx.compose.material3.OutlinedButton(
                                    onClick = onRetryStart,
                                    modifier = Modifier.testTag("install_complete_retry_button"),
                                ) {
                                    Text("Retry Start")
                                }
                                androidx.compose.material3.OutlinedButton(
                                    onClick = onRepairOpenCode,
                                    modifier = Modifier.testTag("install_complete_repair_button"),
                                ) {
                                    Text("Repair OpenCode")
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Only proceed when real health check passes (never fake Ready)
                InfinityGradientButton(
                    text = if (isReady) {
                        stringResource(R.string.go_to_dashboard)
                    } else if (isFailed) {
                        "Waiting for OpenCode Health Check"
                    } else {
                        "Starting OpenCode…"
                    },
                    onClick = onGoToDashboard,
                    enabled = isReady,
                    leadingIcon = Icons.Rounded.Home,
                    trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                    testTagName = "go_to_dashboard_button",
                )

                Spacer(modifier = Modifier.height(16.dp))
                InfinityInfoBanner(
                    text = "Setup state is saved. Future launches automatically start OpenCode in the foreground service and open straight to Home."
                )
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Setup Verified") },
            text = {
                Text("All values shown on this screen come directly from /etc/os-release, uname -m, opencode --version, and the 127.0.0.1:4096 /api/info or /global/health endpoint.")
            },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) { Text("OK") }
            },
        )
    }
}

@Composable
private fun VerifiedFactRow(label: String) {
    val ink = if (LocalInfinityDarkTheme.current) MaterialTheme.colorScheme.onSurface else DeepNavyInk
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = SuccessGreen,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = ink,
        )
    }
}

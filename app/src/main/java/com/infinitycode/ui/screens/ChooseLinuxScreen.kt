package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.LinuxDistro
import com.infinitycode.ui.components.AlpineLogoBadge
import com.infinitycode.ui.components.DebianLogoBadge
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityInfoBanner
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.components.TuxMascotIllustration
import com.infinitycode.ui.components.UbuntuLogoBadge
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.ErrorRedSoft
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfinityPurple
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.ui.theme.WarningAmberSoft

@Composable
fun ChooseLinuxScreen(
    selectedDistro: LinuxDistro,
    preflight: DevicePreflight,
    onSelectDistro: (LinuxDistro) -> Unit,
    onRefreshPreflight: () -> Unit,
    onBack: () -> Unit,
    onInstallLinux: () -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val accentTint = if (isDark) MaterialTheme.colorScheme.primary else InfinityIndigo
    var showHelpDialog by remember { mutableStateOf(false) }

    LaunchedEffect(selectedDistro) {
        onRefreshPreflight()
    }

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter),
        ) {
            InfinityTopHeader(
                onBack = onBack,
                onHelp = { showHelpDialog = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TuxMascotIllustration(size = 86.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.choose_linux_title),
                            style = MaterialTheme.typography.displayMedium,
                            color = primaryInk,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.choose_linux_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = mutedInk,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Option 1: Ubuntu 24.04 LTS (Recommended)
                DistroOptionCard(
                    distro = LinuxDistro.UBUNTU_24_04,
                    selected = selectedDistro == LinuxDistro.UBUNTU_24_04,
                    onClick = { onSelectDistro(LinuxDistro.UBUNTU_24_04) },
                    testTagName = "distro_ubuntu_card",
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Option 2: Debian 13 Trixie (stable, PRoot-Distro build)
                DistroOptionCard(
                    distro = LinuxDistro.DEBIAN_13,
                    selected = selectedDistro == LinuxDistro.DEBIAN_13,
                    onClick = { onSelectDistro(LinuxDistro.DEBIAN_13) },
                    testTagName = "distro_debian_card",
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Option 3: Alpine Linux (Experimental)
                DistroOptionCard(
                    distro = LinuxDistro.ALPINE_EXPERIMENTAL,
                    selected = selectedDistro == LinuxDistro.ALPINE_EXPERIMENTAL,
                    onClick = { onSelectDistro(LinuxDistro.ALPINE_EXPERIMENTAL) },
                    testTagName = "distro_alpine_card",
                )

                if (selectedDistro == LinuxDistro.ALPINE_EXPERIMENTAL) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = if (isDark) Color(0xFF3A280A) else WarningAmberSoft,
                        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("alpine_experimental_warning_banner"),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Experimental: Alpine Linux (musl)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isDark) Color(0xFFFBBF24) else WarningAmber,
                            )
                            Text(
                                text = "Alpine uses musl libc instead of glibc. OpenCode musl builds have not passed all real-device Milestone 0 checks yet and may fail to launch. Choose Ubuntu 24.04 LTS for reliable OpenCode support.",
                                style = MaterialTheme.typography.bodySmall,
                                color = primaryInk,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Real Device Preflight Card (ABI, Android version, free storage, network, PRoot libs)
                InfinityGlassCard(
                    modifier = Modifier.testTag("device_preflight_card"),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Device Readiness Check",
                            style = MaterialTheme.typography.titleSmall,
                            color = primaryInk,
                        )
                        IconButton(
                            onClick = onRefreshPreflight,
                            modifier = Modifier.testTag("refresh_preflight_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Re-check device compatibility",
                                tint = accentTint,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    PreflightCheckRow(
                        passed = preflight.isArm64 || preflight.arch == com.infinitycode.model.DeviceArch.ARMV7,
                        label = when {
                            preflight.isArm64 ->
                                stringResource(
                                    com.infinitycode.R.string.choose_linux_arm64_row,
                                    preflight.supportedAbis.firstOrNull() ?: "arm64-v8a",
                                )
                            preflight.arch == com.infinitycode.model.DeviceArch.ARMV7 ->
                                stringResource(
                                    com.infinitycode.R.string.choose_linux_armv7_row,
                                    preflight.supportedAbis.firstOrNull() ?: "armeabi-v7a",
                                )
                            else ->
                                stringResource(
                                    com.infinitycode.R.string.choose_linux_wrong_abi,
                                    preflight.supportedAbis.joinToString(),
                                )
                        },
                    )
                    PreflightCheckRow(
                        passed = preflight.hasExecutableProot && preflight.hasExecutableLoader,
                        label = "Android ${preflight.androidVersion} (API ${preflight.sdkInt}) • PRoot native libs ${if (preflight.hasExecutableProot && preflight.hasExecutableLoader) "ready" else "missing"}",
                    )
                    PreflightCheckRow(
                        passed = preflight.hasEnoughStorage,
                        label = "Storage: ${DevicePreflightChecker.formatBytes(preflight.freeStorageBytes)} free (${DevicePreflightChecker.formatBytes(preflight.requiredStorageBytes)} min)",
                    )
                    PreflightCheckRow(
                        passed = preflight.hasNetwork,
                        label = if (preflight.hasNetwork) "Network connected" else "Offline — internet required to download image",
                    )
                }

                if (!preflight.canInstall) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = if (isDark) MaterialTheme.colorScheme.errorContainer else ErrorRedSoft,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("preflight_blocker_banner"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Cannot install yet:",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            preflight.blockingReasons.forEach { reason ->
                                Text(
                                    text = "• $reason",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isDark) MaterialTheme.colorScheme.onErrorContainer else DeepNavyInk,
                                )
                            }
                        }
                    }
                }

                if (!preflight.isArm64 && preflight.arch == com.infinitycode.model.DeviceArch.ARMV7) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("preflight_armv7_warning"),
                    ) {
                        Text(
                            text = stringResource(com.infinitycode.R.string.choose_linux_armv7_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                InfinityGradientButton(
                    text = stringResource(R.string.install_linux_button),
                    onClick = onInstallLinux,
                    enabled = preflight.canInstall,
                    leadingIcon = Icons.Rounded.RocketLaunch,
                    trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                    testTagName = "install_linux_button",
                )

                Spacer(modifier = Modifier.height(12.dp))
                InfinityInfoBanner(text = "This downloads official rootfs archives over HTTPS and verifies SHA-256 checksums. You can keep using your phone while our foreground service finishes.")
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("Ubuntu vs Debian vs Alpine") },
            text = {
                Text(
                    "Ubuntu 24.04 LTS (glibc) is recommended for OpenCode and standard Linux development tools.\n\n" +
                        "Debian 13 Trixie (glibc) is equally stable and uses the same apt tooling; the Termux PRoot-Distro archive is verified against its published SHA-256.\n\n" +
                        "Alpine Linux (musl) is smaller and faster to download, but labeled Experimental until verified on your device."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun DistroOptionCard(
    distro: LinuxDistro,
    selected: Boolean,
    onClick: () -> Unit,
    testTagName: String,
) {
    InfinityGlassCard(
        modifier = Modifier.testTag(testTagName),
        selected = selected,
        onClick = onClick,
        contentPadding = PaddingValues(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (distro) {
                LinuxDistro.UBUNTU_24_04 -> UbuntuLogoBadge(size = 66.dp)
                LinuxDistro.DEBIAN_13 -> DebianLogoBadge(size = 66.dp)
                else -> AlpineLogoBadge(size = 66.dp)
            }

            val isDark = LocalInfinityDarkTheme.current
            val cardInk = if (isDark) MaterialTheme.colorScheme.onSurface else DeepNavyInk
            val cardMuted = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
            val accentColor = if (isDark) MaterialTheme.colorScheme.primary else InfinityIndigo

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = distro.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    color = cardInk,
                )
                Text(
                    text = distro.versionLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (distro.isExperimental) cardMuted else accentColor,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = distro.tagline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cardMuted,
                )
                Spacer(modifier = Modifier.height(8.dp))

                val chipBg = when {
                    distro.isExperimental && isDark -> Color(0xFF3A280A)
                    distro.isExperimental -> WarningAmberSoft
                    isDark -> Color(0xFF2E1E4A)
                    else -> Color(0xFFEDE9FE)
                }
                val chipFg = when {
                    distro.isExperimental && isDark -> Color(0xFFFBBF24)
                    distro.isExperimental -> WarningAmber
                    isDark -> MaterialTheme.colorScheme.tertiary
                    else -> InfinityPurple
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(chipBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (distro.isExperimental) Icons.Rounded.Bolt else Icons.Rounded.Star,
                        contentDescription = null,
                        tint = chipFg,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = distro.badgeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = chipFg,
                    )
                }
            }

            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Selected",
                    tint = accentColor,
                    modifier = Modifier.size(28.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .border(2.dp, Color(0xFF94A3B8), CircleShape),
                )
            }
        }
    }
}

@Composable
private fun PreflightCheckRow(
    passed: Boolean,
    label: String,
) {
    val rowInk = if (LocalInfinityDarkTheme.current) MaterialTheme.colorScheme.onSurface else DeepNavyInk
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (passed) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
            contentDescription = if (passed) "Passed" else "Failed",
            tint = if (passed) SuccessGreen else ErrorRed,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = rowInk,
        )
    }
}

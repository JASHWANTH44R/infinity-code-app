package com.infinitycode.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.automation.DeviceShellAccess
import com.infinitycode.automation.shizuku.ShizukuShell
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.DeviceAccessDetector
import com.infinitycode.engine.DeviceAccessStatus
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * ADB Connect: reports which shell-access paths the device offers and opens the correct system
 * screens to set them up. Command execution over those paths is a later step.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdbConnectScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(DeviceAccessDetector.detect(context)) }
    val scope = rememberCoroutineScope()
    val prefsRepo = remember { InstallPreferencesRepository(context) }
    var shellEnabled by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        shellEnabled = prefsRepo.getSnapshot().automationShellAccessEnabled
        ShizukuShell.refresh()
    }
    val shizukuStatus by ShizukuShell.status.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.adb_connect_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.adb_connect_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("adb_connect_back")) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back_content_desc),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { status = DeviceAccessDetector.detect(context) },
                        modifier = Modifier.testTag("adb_connect_refresh"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mcp_refresh))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 720.dp)
                .testTag("adb_connect_screen"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                DeviceAccessModeCard(
                    icon = Icons.Rounded.Terminal,
                    title = stringResource(R.string.adb_root_title),
                    available = status.rootAvailable,
                    availableLabel = stringResource(R.string.adb_root_available),
                    missingLabel = stringResource(R.string.adb_root_missing),
                    description = stringResource(R.string.adb_root_description),
                    tag = "adb_root_card",
                )
            }
            item {
                DeviceAccessModeCard(
                    icon = Icons.Rounded.Security,
                    title = stringResource(R.string.adb_shizuku_title),
                    available = shizukuStatus.ready,
                    availableLabel = stringResource(R.string.adb_shizuku_ready, shizukuStatus.userLabel),
                    missingLabel = when {
                        !shizukuStatus.installed -> stringResource(R.string.adb_shizuku_missing)
                        !shizukuStatus.running -> stringResource(R.string.adb_shizuku_not_running)
                        else -> stringResource(R.string.adb_shizuku_no_permission)
                    },
                    description = stringResource(R.string.adb_shizuku_description),
                    tag = "adb_shizuku_card",
                    actionLabel = if (shizukuStatus.running && !shizukuStatus.granted) {
                        stringResource(R.string.adb_shizuku_grant)
                    } else {
                        stringResource(R.string.adb_open_shizuku)
                    },
                    onAction = {
                        if (shizukuStatus.running && !shizukuStatus.granted) {
                            ShizukuShell.requestPermission()
                        } else {
                            ShizukuShell.openShizuku(context)
                        }
                    },
                )
            }
            item {
                DeviceAccessModeCard(
                    icon = Icons.Rounded.Wifi,
                    title = stringResource(R.string.adb_wireless_title),
                    available = status.wirelessAdbEnabled,
                    availableLabel = stringResource(R.string.adb_wireless_enabled),
                    missingLabel = if (status.wirelessAdbSupported) {
                        stringResource(R.string.adb_wireless_disabled)
                    } else {
                        stringResource(R.string.adb_wireless_unsupported)
                    },
                    description = stringResource(R.string.adb_wireless_description),
                    tag = "adb_wireless_card",
                    actionLabel = stringResource(R.string.adb_open_developer_options),
                    onAction = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
            }
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(
                        1.dp,
                        (if (status.anyAccessAvailable) SuccessGreen else WarningAmber).copy(alpha = 0.6f),
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("adb_shell_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.adb_shell_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.adb_shell_toggle),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    text = DeviceShellAccess.describe(context),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (status.anyAccessAvailable) SuccessGreen else WarningAmber,
                                )
                            }
                            Switch(
                                checked = shellEnabled,
                                onCheckedChange = { enabled ->
                                    shellEnabled = enabled
                                    scope.launch { prefsRepo.setAutomationShellAccessEnabled(enabled) }
                                },
                                modifier = Modifier.testTag("adb_shell_toggle"),
                            )
                        }
                        Text(
                            text = stringResource(R.string.adb_shell_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = {
                                testing = true
                                testResult = null
                                scope.launch {
                                    val result = DeviceShellAccess.run(context, "id", 10)
                                    testResult = result.fold(
                                        onSuccess = { "exit=${it.exitCode}\n${it.output.trim()}" },
                                        onFailure = { it.message ?: it.javaClass.simpleName },
                                    )
                                    testing = false
                                }
                            },
                            enabled = !testing && shellEnabled,
                            modifier = Modifier.testTag("adb_shell_test"),
                        ) {
                            Text(
                                if (testing) {
                                    stringResource(R.string.adb_shell_testing)
                                } else {
                                    stringResource(R.string.adb_shell_test)
                                },
                            )
                        }
                        testResult?.let { result ->
                            Text(
                                text = result,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("adb_shell_test_result"),
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.adb_how_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = stringResource(R.string.adb_how_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.adb_not_yet),
                            style = MaterialTheme.typography.labelSmall,
                            color = WarningAmber,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceAccessModeCard(
    icon: ImageVector,
    title: String,
    available: Boolean,
    availableLabel: String,
    missingLabel: String,
    description: String,
    tag: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val tint = if (available) SuccessGreen else WarningAmber
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (available) availableLabel else missingLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                OutlinedButton(onClick = onAction) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(actionLabel)
                }
            }
        }
    }
}
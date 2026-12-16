package com.infinitycode.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.R
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.components.AndroidRobotIllustration
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityLogoMark
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.InfinityBrandGradient
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfoBlue
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.PlusJakartaSansFamily
import com.infinitycode.ui.theme.SlateSecondary
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    persistedState: PersistedInstallState,
    onNavigateToPermissions: () -> Unit,
    onNavigateToOpenCodeInstall: () -> Unit,
    onNavigateToDashboard: () -> Unit,
    deviceArch: com.infinitycode.model.DeviceArch = com.infinitycode.model.DeviceArch.fromSupportedAbis(
        android.os.Build.SUPPORTED_ABIS.toList(),
    ),
    // Mandatory Google sign-in gate: defaults keep previews/tests on the legacy routing.
    authState: com.infinitycode.auth.AuthUiState = com.infinitycode.auth.AuthUiState.SignedIn(
        uid = "preview",
        email = "preview@example.com",
    ),
    onNavigateToSignIn: () -> Unit = {},
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val infoTint = if (isDark) MaterialTheme.colorScheme.primary else InfoBlue

    // Keyed on the routing fields (not just isLoaded) so a launch-reconciliation flag reset
    // (stale "installed" claims cleared because the binary/rootfs is missing on disk) re-runs
    // the decision in this same launch and routes straight into the reinstall.
    LaunchedEffect(
        persistedState.isLoaded,
        persistedState.setupComplete,
        persistedState.linuxInstalled,
        persistedState.openCodeInstalled,
        authState,
    ) {
        // Mandatory sign-in gate runs before anything else (once auth resolves).
        when (val auth = authState) {
            is com.infinitycode.auth.AuthUiState.Initializing,
            is com.infinitycode.auth.AuthUiState.SigningIn,
            -> return@LaunchedEffect
            is com.infinitycode.auth.AuthUiState.SignedOut -> {
                onNavigateToSignIn()
                return@LaunchedEffect
            }
            is com.infinitycode.auth.AuthUiState.SignedIn -> Unit
        }
        if (!persistedState.isLoaded) return@LaunchedEffect
        // Brief transition after DataStore state is actually read so the user sees startup feedback.
        delay(450L)
        val openCodeSupported = deviceArch.isOpenCodeSupported
        when {
            persistedState.setupComplete ||
                (persistedState.linuxInstalled && !openCodeSupported) -> {
                // On 32-bit ARM there is no OpenCode build to install: Linux-only setup is complete.
                onNavigateToDashboard()
            }
            persistedState.linuxInstalled && !persistedState.openCodeInstalled -> onNavigateToOpenCodeInstall()
            else -> onNavigateToPermissions()
        }
    }

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp)
                .widthIn(max = 520.dp)
                .align(Alignment.Center)
                .testTag("splash_screen"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                InfinityLogoMark(width = 116.dp, height = 58.dp)
                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = primaryInk, fontWeight = FontWeight.Bold)) {
                            append("Infinity ")
                        }
                        withStyle(
                            SpanStyle(
                                brush = Brush.horizontalGradient(InfinityBrandGradient),
                                fontWeight = FontWeight.Bold,
                            )
                        ) {
                            append("Code")
                        }
                    },
                    fontFamily = PlusJakartaSansFamily,
                    fontSize = 28.sp,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.app_tagline_android),
                    style = MaterialTheme.typography.titleMedium,
                    color = primaryInk,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(0.85f),
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f), color = mutedInk.copy(alpha = 0.25f))
                    Text(
                        text = stringResource(R.string.app_pillars),
                        style = MaterialTheme.typography.bodyMedium,
                        color = mutedInk,
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f), color = mutedInk.copy(alpha = 0.25f))
                }

                Spacer(modifier = Modifier.height(18.dp))
                AndroidRobotIllustration(size = 88.dp)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // Indeterminate spinner only — no fake percentage bar while reading DataStore.
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("splash_spinner"),
                    strokeWidth = 3.5.dp,
                    color = InfinityIndigo,
                    trackColor = InfinityCyan.copy(alpha = 0.20f),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.splash_initializing),
                    style = MaterialTheme.typography.titleSmall,
                    color = primaryInk,
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = infoTint,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.splash_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedInk,
                )
            }
        }
    }
}

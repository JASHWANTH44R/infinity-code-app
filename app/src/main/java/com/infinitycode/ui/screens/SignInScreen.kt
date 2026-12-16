package com.infinitycode.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.R
import com.infinitycode.auth.AuthError
import com.infinitycode.auth.AuthUiState
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityLogoMark
import com.infinitycode.ui.theme.PlayfairDisplayFamily
import com.infinitycode.ui.theme.SuccessGreen

/**
 * Mandatory Google sign-in screen. There is deliberately no skip/back path: the app cannot
 * proceed past this screen without a successful sign-in (system Back is consumed; leaving
 * the app via Home is the only exit, and the next launch returns here).
 *
 * Layout follows the onboarding glass-card style: content anchored near the top (logo at
 * ~15% height) instead of floating centered, inside an elevated card, with Google's
 * official white branded sign-in button. Copy/logic are unchanged from the first version;
 * the sync scope is additionally summarized in two scannable rows under the paragraph.
 */
@Composable
fun SignInScreen(
    authState: AuthUiState,
    onSignInClick: () -> Unit,
    onSignedIn: () -> Unit,
) {
    BackHandler(enabled = true) { /* mandatory gate: stay until signed in */ }

    LaunchedEffect(authState) {
        if (authState is AuthUiState.SignedIn) {
            onSignedIn()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .testTag("signin_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(84.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            InfinityGlassCard(contentPadding = PaddingValues(24.dp)) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    InfinityLogoMark(width = 76.dp, height = 40.dp)
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.auth_signin_title),
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = PlayfairDisplayFamily,
                        fontSize = 22.sp,
                        lineHeight = 27.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    // Explicit ink like PermissionsScreen: the shared headline token carries a
                    // fixed dark color that is unreadable on the dark glass card.
                    color = if (com.infinitycode.ui.theme.LocalInfinityDarkTheme.current) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        com.infinitycode.ui.theme.DeepNavyInk
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("signin_title"),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.auth_signin_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 360.dp),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "✓",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SuccessGreen,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.auth_sync_row_syncs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "✕",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.auth_sync_row_never),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val error = (authState as? AuthUiState.SignedOut)?.error
            val errorDetail = (authState as? AuthUiState.SignedOut)?.detail
            if (error != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signin_error_card"),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = stringResource(
                                when (error) {
                                    AuthError.NO_GOOGLE_ACCOUNT -> R.string.auth_error_no_account
                                    AuthError.CANCELLED -> R.string.auth_error_cancelled
                                    AuthError.NO_NETWORK -> R.string.auth_error_no_network
                                    AuthError.PLAY_SERVICES_UNAVAILABLE -> R.string.auth_error_play_services
                                    AuthError.PROVIDER_NOT_ENABLED -> R.string.auth_error_provider_not_enabled
                                    AuthError.SESSION_EXPIRED -> R.string.auth_error_session_expired
                                    AuthError.UNKNOWN -> R.string.auth_error_unknown
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        if (!errorDetail.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = errorDetail,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.75f),
                                modifier = Modifier.testTag("signin_error_detail"),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
            GoogleSignInButton(
                signingIn = authState is AuthUiState.SigningIn,
                onClick = onSignInClick,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.auth_signin_reassurance),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Google-branded sign-in button (white surface, multicolor G logo, Google's button
 * guidance): white background and #1F1F1F text in both light and dark themes, subtle
 * #DADCE0 border, pill corners, 48dp touch target.
 */
@Composable
private fun GoogleSignInButton(
    signingIn: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = !signingIn,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, Color(0xFFDADCE0)),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = Color(0xFF1F1F1F),
            disabledContainerColor = Color(0xFFF0F0F0),
            disabledContentColor = Color(0xFF9E9E9E),
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("signin_button"),
    ) {
        if (signingIn) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp))
        } else {
            Image(
                painter = painterResource(R.drawable.google_g),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.size(12.dp))
        Text(
            text = stringResource(
                if (signingIn) R.string.auth_signin_signing_in else R.string.auth_signin_button,
            ),
        )
    }
}

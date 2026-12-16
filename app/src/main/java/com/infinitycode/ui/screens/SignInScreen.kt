package com.infinitycode.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.auth.AuthError
import com.infinitycode.auth.AuthUiState
import com.infinitycode.ui.components.InfinityLogoMark

/**
 * Mandatory Google sign-in screen. There is deliberately no skip/back path: the app cannot
 * proceed past this screen without a successful sign-in (system Back is consumed; leaving
 * the app via Home is the only exit, and the next launch returns here).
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
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp)
            .testTag("signin_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        InfinityLogoMark(modifier = Modifier.size(56.dp))
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.auth_signin_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.auth_signin_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )

        val error = (authState as? AuthUiState.SignedOut)?.error
        if (error != null) {
            Spacer(modifier = Modifier.height(18.dp))
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .testTag("signin_error_card"),
            ) {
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
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        val signingIn = authState is AuthUiState.SigningIn
        Button(
            onClick = onSignInClick,
            enabled = !signingIn,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .testTag("signin_button"),
        ) {
            if (signingIn) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(10.dp))
                Text(stringResource(R.string.auth_signin_signing_in))
            } else {
                Text(stringResource(R.string.auth_signin_button))
            }
        }
    }
}

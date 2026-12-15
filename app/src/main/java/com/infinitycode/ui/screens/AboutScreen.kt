package com.infinitycode.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.R
import com.infinitycode.ui.theme.InfinityBrandBlue
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo

internal const val DEVELOPER_GITHUB_URL = "https://github.com/AREPALLYJASHWANTH/"
internal const val DEVELOPER_TELEGRAM_URL = "https://t.me/Infinitycodesfree"

internal val GITHUB_APP_PACKAGES = listOf(
    "com.github.android",
)

internal val TELEGRAM_APP_PACKAGES = listOf(
    "org.telegram.messenger",
    "org.telegram.messenger.web",
    "org.thunderdog.challegram",
    "nekox.messenger",
)

private val TelegramBrandBlue = Color(0xFF26A5E4)

/**
 * Opens [url] in the first installed app from [candidatePackages], falling back to the default
 * web browser when none of the target apps are available.
 */
internal fun openExternalLinkPreferringApp(
    context: Context,
    url: String,
    candidatePackages: List<String>,
    intentLauncher: (Intent) -> Unit = { context.startActivity(it) },
): Boolean {
    val uri = Uri.parse(url)
    for (pkg in candidatePackages) {
        val appIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedInApp = runCatching {
            intentLauncher(appIntent)
            true
        }.getOrDefault(false)
        if (openedInApp) return true
    }
    val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        intentLauncher(browserIntent)
        true
    }.getOrDefault(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenUrl: ((url: String, candidatePackages: List<String>) -> Unit)? = null,
) {
    val context = LocalContext.current
    val githubIcon = remember { buildGitHubIcon() }
    val telegramIcon = remember { buildTelegramIcon() }

    val openLink: (String, List<String>) -> Unit = { url, packages ->
        if (onOpenUrl != null) {
            onOpenUrl(url, packages)
        } else {
            openExternalLinkPreferringApp(
                context = context,
                url = url,
                candidatePackages = packages,
            )
        }
    }

    val primaryGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.about_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("about_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back_content_desc),
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_developer_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(primaryGlow, Color.Transparent),
                                        center = Offset(size.width * 0.5f, 0f),
                                        radius = size.width * 0.75f,
                                    ),
                                    radius = size.width * 0.75f,
                                    center = Offset(size.width * 0.5f, 0f),
                                )
                            }
                            .padding(horizontal = 24.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            InfinityIndigo,
                                            InfinityBrandBlue,
                                            InfinityCyan,
                                        ),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "JA",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp,
                                ),
                                color = Color.White,
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = stringResource(R.string.about_developer_label).uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.4.sp,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = stringResource(R.string.about_developer_name),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("about_developer_name"),
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = stringResource(R.string.about_developer_role),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("about_developer_title"),
                        )
                    }
                }

                DeveloperLinkCard(
                    label = stringResource(R.string.about_github_label),
                    url = DEVELOPER_GITHUB_URL,
                    icon = githubIcon,
                    iconTint = MaterialTheme.colorScheme.onSurface,
                    iconContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentDesc = stringResource(R.string.about_github_content_desc),
                    tag = "about_github_button",
                    onClick = { openLink(DEVELOPER_GITHUB_URL, GITHUB_APP_PACKAGES) },
                )

                DeveloperLinkCard(
                    label = stringResource(R.string.about_telegram_label),
                    url = DEVELOPER_TELEGRAM_URL,
                    icon = telegramIcon,
                    iconTint = TelegramBrandBlue,
                    iconContainerColor = TelegramBrandBlue.copy(alpha = 0.14f),
                    contentDesc = stringResource(R.string.about_telegram_content_desc),
                    tag = "about_telegram_button",
                    onClick = { openLink(DEVELOPER_TELEGRAM_URL, TELEGRAM_APP_PACKAGES) },
                )
            }
        }
    }
}

@Composable
private fun DeveloperLinkCard(
    label: String,
    url: String,
    icon: ImageVector,
    iconTint: Color,
    iconContainerColor: Color,
    contentDesc: String,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .semantics {
                role = Role.Button
                contentDescription = contentDesc
            }
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(iconContainerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun buildGitHubIcon(): ImageVector =
    ImageVector.Builder(
        name = "GitHubMark",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 2f)
            curveTo(6.477f, 2f, 2f, 6.484f, 2f, 12.017f)
            curveTo(2f, 16.442f, 4.865f, 20.197f, 8.839f, 21.522f)
            curveTo(9.339f, 21.612f, 9.521f, 21.305f, 9.521f, 21.04f)
            curveTo(9.521f, 20.802f, 9.513f, 20.172f, 9.508f, 19.335f)
            curveTo(6.726f, 19.94f, 6.139f, 17.992f, 6.139f, 17.992f)
            curveTo(5.684f, 16.835f, 5.029f, 16.527f, 5.029f, 16.527f)
            curveTo(4.121f, 15.906f, 5.098f, 15.918f, 5.098f, 15.918f)
            curveTo(6.101f, 15.989f, 6.629f, 16.95f, 6.629f, 16.95f)
            curveTo(7.521f, 18.481f, 8.97f, 18.039f, 9.541f, 17.783f)
            curveTo(9.631f, 17.136f, 9.889f, 16.694f, 10.175f, 16.443f)
            curveTo(7.954f, 16.191f, 5.62f, 15.331f, 5.62f, 11.494f)
            curveTo(5.62f, 10.401f, 6.01f, 9.508f, 6.649f, 8.807f)
            curveTo(6.546f, 8.554f, 6.203f, 7.537f, 6.747f, 6.16f)
            curveTo(6.747f, 6.16f, 7.587f, 5.891f, 9.497f, 7.186f)
            curveTo(10.295f, 6.964f, 11.15f, 6.853f, 12f, 6.849f)
            curveTo(12.85f, 6.853f, 13.705f, 6.964f, 14.505f, 7.186f)
            curveTo(16.413f, 5.891f, 17.251f, 6.16f, 17.251f, 6.16f)
            curveTo(17.797f, 7.537f, 17.454f, 8.554f, 17.351f, 8.807f)
            curveTo(17.991f, 9.508f, 18.379f, 10.401f, 18.379f, 11.494f)
            curveTo(18.379f, 15.341f, 16.041f, 16.188f, 13.813f, 16.435f)
            curveTo(14.172f, 16.745f, 14.492f, 17.357f, 14.492f, 18.294f)
            curveTo(14.492f, 19.636f, 14.48f, 20.719f, 14.48f, 21.04f)
            curveTo(14.48f, 21.308f, 14.66f, 21.618f, 15.168f, 21.521f)
            curveTo(19.138f, 20.193f, 22f, 16.441f, 22f, 12.017f)
            curveTo(22f, 6.484f, 17.522f, 2f, 12f, 2f)
            close()
        }
    }.build()

private fun buildTelegramIcon(): ImageVector =
    ImageVector.Builder(
        name = "TelegramPlane",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(20.665f, 3.717f)
            lineTo(2.935f, 10.554f)
            curveTo(1.725f, 11.04f, 1.732f, 11.715f, 2.713f, 12.016f)
            lineTo(7.265f, 13.436f)
            lineTo(17.797f, 6.791f)
            curveTo(18.295f, 6.488f, 18.75f, 6.651f, 18.376f, 6.983f)
            lineTo(9.843f, 14.684f)
            lineTo(9.529f, 19.376f)
            curveTo(9.989f, 19.376f, 10.192f, 19.165f, 10.45f, 18.916f)
            lineTo(12.661f, 16.766f)
            lineTo(17.26f, 20.163f)
            curveTo(18.108f, 20.63f, 18.717f, 20.39f, 18.928f, 19.378f)
            lineTo(21.947f, 5.15f)
            curveTo(22.256f, 3.911f, 21.474f, 3.35f, 20.665f, 3.717f)
            close()
        }
    }.build()

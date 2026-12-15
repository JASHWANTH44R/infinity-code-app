package com.infinitycode.automation

import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.ui.theme.WarningAmber

/**
 * Translucent blocking confirmation Activity shown over ANY foreground app whenever
 * [AutomationPolicyEngine] requires explicit user approval in code.
 *
 * - Default button is ALWAYS Deny.
 * - Pressing Back, finishing, or losing the active request resolves as Deny.
 */
class AutomationConfirmationActivity : ComponentActivity() {

    companion object {
        const val EXTRA_REQUEST_ID = "automation_confirm_request_id"
    }

    private var decided = false
    private var requestId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent?.getStringExtra(EXTRA_REQUEST_ID)
        setFinishOnTouchOutside(false)

        setContent {
            val activeRequest by AutomationRuntimeBridge.confirmationGate.activeRequest.collectAsStateWithLifecycle()

            LaunchedEffect(activeRequest) {
                if (activeRequest == null) {
                    finish()
                }
            }

            InfinityCodeTheme {
                val req = activeRequest
                if (req != null) {
                    AutomationConfirmationDialogContent(
                        request = req,
                        onDeny = { completeAndFinish(req.requestId, approved = false) },
                        onAllow = { completeAndFinish(req.requestId, approved = true) },
                    )
                }
            }
        }
    }

    private fun completeAndFinish(id: String, approved: Boolean) {
        if (decided) return
        decided = true
        AutomationRuntimeBridge.confirmationGate.resolveDecision(id, approved)
        finish()
    }

    override fun onDestroy() {
        if (!decided) {
            val id = requestId ?: AutomationRuntimeBridge.confirmationGate.activeRequest.value?.requestId
            if (id != null) {
                AutomationRuntimeBridge.confirmationGate.resolveDecision(id, approved = false)
            }
        }
        super.onDestroy()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomationConfirmationDialogContent(
    request: ConfirmationRequest,
    onDeny: () -> Unit,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDeny)

    val cropBitmap = remember(request.screenshotCropBase64) {
        val raw = request.screenshotCropBase64
        if (raw.isNullOrBlank()) {
            null
        } else {
            runCatching {
                val bytes = Base64.decode(raw, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(20.dp)
            .testTag("automation_confirmation_dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 1.5.dp,
                color = if (request.isSessionPromptOnly) WarningAmber else ErrorRed,
            ),
            tonalElevation = 6.dp,
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (request.isSessionPromptOnly) Icons.Rounded.Shield else Icons.Rounded.WarningAmber,
                        contentDescription = if (request.isSessionPromptOnly) "Automation session approval required" else "High-risk automation confirmation required",
                        tint = if (request.isSessionPromptOnly) WarningAmber else ErrorRed,
                        modifier = Modifier.size(28.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (request.isSessionPromptOnly) {
                                "Agent wants to control your screen"
                            } else {
                                "Confirm sensitive phone action"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("automation_confirm_title"),
                        )
                        Text(
                            text = "Blocked in code · defaults to Deny",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider()

                // Tool + Target Package metadata
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Tool: ${request.toolName}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("automation_confirm_tool_name"),
                        )
                        Text(
                            text = "Target app: ${request.targetPackage}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("automation_confirm_target_pkg"),
                        )
                    }
                }

                // Preview (screenshot crop if API 30+, plus text preview)
                if (cropBitmap != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Image(
                            bitmap = cropBitmap,
                            contentDescription = "Cropped screenshot preview of the target area on screen",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 80.dp, max = 180.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .testTag("automation_confirm_crop_image"),
                        )
                    }
                }

                if (!request.textPreview.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Action preview",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = request.textPreview,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.testTag("automation_confirm_preview_text"),
                            )
                        }
                    }
                }

                // Code-enforced risk reasons
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Why this confirmation appeared:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    request.reasons.forEach { reason ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ErrorRed.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(
                                    text = reason.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ErrorRed,
                                )
                                Text(
                                    text = reason.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Default button is ALWAYS Deny (prominent filled button), Allow is secondary outlined.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onAllow,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics {
                                contentDescription = if (request.isSessionPromptOnly) {
                                    "Allow automation for this session"
                                } else {
                                    "Allow this single automation action"
                                }
                            }
                            .testTag("automation_confirm_allow_button"),
                    ) {
                        Icon(Icons.Rounded.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (request.isSessionPromptOnly) "Allow this session" else "Allow once")
                    }

                    Button(
                        onClick = onDeny,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ErrorRed,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics { contentDescription = "Deny automation action (default)" }
                            .testTag("automation_confirm_deny_button"),
                    ) {
                        Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Deny")
                    }
                }
            }
        }
    }
}

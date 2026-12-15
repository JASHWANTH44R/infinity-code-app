package com.infinitycode.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.announcements.AnnouncementNotice
import com.infinitycode.R
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.OpenCodeCommand
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.components.CustomAgentEditorDialog
import com.infinitycode.ui.components.HomeAnnouncementBannerStack
import com.infinitycode.ui.components.InfinityLogoMark
import com.infinitycode.ui.components.MarkdownMessageView
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.PlayfairDisplayFamily
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.FormAnswerValue
import com.infinitycode.viewmodel.ComposerAttachment
import com.infinitycode.viewmodel.ModelCatalogUiState

private fun checkpointTimeLabel(createdAtMs: Long): String =
    java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(createdAtMs))

private data class HomeSuggestion(
    val icon: ImageVector,
    val labelRes: Int,
    val promptRes: Int,
    val tag: String,
)

private val homeSuggestions = listOf(
    HomeSuggestion(Icons.Rounded.Code, R.string.home_suggestion_build, R.string.home_suggestion_build_prompt, "build"),
    HomeSuggestion(Icons.AutoMirrored.Rounded.MenuBook, R.string.home_suggestion_explain, R.string.home_suggestion_explain_prompt, "explain"),
    HomeSuggestion(Icons.Rounded.BugReport, R.string.home_suggestion_fix, R.string.home_suggestion_fix_prompt, "fix"),
    HomeSuggestion(Icons.Rounded.Science, R.string.home_suggestion_tests, R.string.home_suggestion_tests_prompt, "tests"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeChatScreen(
    persistedState: PersistedInstallState,
    runtimeHealth: RuntimeHealthState,
    chatState: ChatScreenUiState,
    providers: List<ProviderConfigEntity>,
    onComposerChange: (String) -> Unit,
    onVoiceResult: (String) -> Unit,
    onAttachFile: (Uri) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSetProjectTag: (String?) -> Unit,
    onSelectProvider: (String) -> Unit,
    onOpenProviderSetup: () -> Unit,
    onStartOpenCodeServer: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onRegenerate: () -> Unit,
    onContinueInNewSession: () -> Unit,
    modifier: Modifier = Modifier,
    modelCatalogState: ModelCatalogUiState = ModelCatalogUiState(),
    onSelectCatalogModel: (providerId: String, modelId: String) -> Unit = { _, _ -> },
    onRefreshModels: () -> Unit = {},
    onRememberModelPickerProvider: (String) -> Unit = {},
    onOpenModelSettings: () -> Unit = {},
    onRepairOpenCode: () -> Unit = {},
    onSelectAgentMode: (ChatAgentMode) -> Unit = {},
    onSelectPermissionPolicy: (ChatPermissionPolicy) -> Unit = {},
    onSelectCustomAgent: (String?) -> Unit = {},
    onSaveCustomAgent: (CustomAgentConfig) -> Unit = {},
    onDeleteCustomAgent: (String) -> Unit = {},
    onAttachmentError: (String) -> Unit = {},
    announcementNotices: List<AnnouncementNotice> = emptyList(),
    onDismissAnnouncement: (String) -> Unit = {},
    onOpenProviderSetupForModel: (providerId: String, providerName: String) -> Unit = { _, _ -> onOpenProviderSetup() },
    onSelectReasoningVariant: (String?) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onForkFromMessage: (messageId: String, customTitle: String) -> Unit = { _, _ -> },
    onRefreshSlashCommands: () -> Unit = {},
    onExecuteSlashCommand: (OpenCodeCommand, String) -> Unit = { _, _ -> },
    onPermissionReply: (decision: String) -> Unit = {},
    onRemoveQueuedPrompt: (Int) -> Unit = {},
    onLoadOlderMessages: () -> Unit = {},
    onPreviewCheckpoint: (String) -> Unit = {},
    onRestoreCheckpoint: (String) -> Unit = {},
    onDeleteCheckpoint: (String) -> Unit = {},
    onDismissCheckpointPreview: () -> Unit = {},
    onSubmitForm: (Map<String, FormAnswerValue>) -> Unit = {},
    onCancelForm: () -> Unit = {},
    onEditUserMessage: (String) -> Unit = {},
    onRegenerateFromMessage: (String) -> Unit = {},
    onToggleActiveChatAutomation: (Boolean) -> Unit = {},
    openCommandsNonce: Int = 0,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var showProjectTagDialog by remember { mutableStateOf(false) }
    var showModelPickerDialog by remember { mutableStateOf(false) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showCustomAgentDialog by remember { mutableStateOf(false) }
    var editingCustomAgent by remember { mutableStateOf<CustomAgentConfig?>(null) }
    var pendingCameraCaptureUri by remember { mutableStateOf<Uri?>(null) }
    var showUsageDetailsDialog by remember { mutableStateOf(false) }
    var showCheckpointsDialog by remember { mutableStateOf(false) }
    var showSlashPaletteDialog by remember { mutableStateOf(false) }
    var showFullModelDialog by remember { mutableStateOf(false) }
    var selectTextMessage by remember { mutableStateOf<ChatMessageEntity?>(null) }
    var messageToFork by remember { mutableStateOf<ChatMessageEntity?>(null) }

    LaunchedEffect(openCommandsNonce) {
        if (openCommandsNonce > 0) {
            showSlashPaletteDialog = true
            if (chatState.availableCommands.isEmpty() && !chatState.isLoadingCommands) {
                onRefreshSlashCommands()
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onAttachFile(uri)
    }

    // Zero-permission Android Photo Picker for selecting photos
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) onAttachFile(uri)
    }

    // Camera capture via FileProvider cache URI (zero storage permissions required)
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { captured ->
        val uri = pendingCameraCaptureUri
        pendingCameraCaptureUri = null
        if (captured && uri != null) {
            onAttachFile(uri)
        }
    }

    fun launchCameraCapture() {
        val uri = createTempCameraCaptureUri(context)
        if (uri == null) {
            onAttachmentError("Unable to prepare temporary file for camera capture.")
            return
        }
        pendingCameraCaptureUri = uri
        runCatching {
            takePictureLauncher.launch(uri)
        }.onFailure {
            pendingCameraCaptureUri = null
            onAttachmentError("No camera app is available on this device.")
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            onAttachmentError("Camera permission is required to capture photos.")
        }
    }

    fun requestCameraAndCapture() {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            launchCameraCapture()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Wire voice input ONLY when the Android device actually provides a speech recognizer activity.
    val speechIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your coding prompt")
        }
    }
    val hasSpeechRecognizer = remember(context) {
        speechIntent.resolveActivity(context.packageManager) != null
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                onVoiceResult(spoken)
            }
        }
    }

    val activeProvider = remember(providers, chatState.selectedProviderId) {
        providers.firstOrNull { it.id == chatState.selectedProviderId }
            ?: providers.firstOrNull { it.isDefault }
            ?: providers.firstOrNull()
    }

    val isTurnForThisChat = chatState.isStreaming && chatState.activeTurnChatId == chatState.activeChatId
    val isConversationActive = chatState.messages.isNotEmpty() || isTurnForThisChat
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    // Use derivedStateOf so HomeChatScreen does NOT recompose on every frame of the IME animation;
    // Modifier.imePadding() handles per-frame smooth resizing purely in the layout phase.
    val isImeVisible by remember(density, imeInsets) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    // Animate smoothly when a new message arrives, and pin without jitter during streaming deltas.
    LaunchedEffect(chatState.messages.size) {
        if (isConversationActive) {
            val total = chatState.messages.size + if (chatState.isStreaming) 1 else 0
            if (total > 0) {
                listState.animateScrollToItem(total - 1)
            }
        }
    }

    LaunchedEffect(chatState.streamingText.length, chatState.streamingReasoning.length, isImeVisible) {
        if (isConversationActive && (chatState.isStreaming || isImeVisible)) {
            val total = chatState.messages.size + if (chatState.isStreaming) 1 else 0
            if (total > 0) {
                listState.scrollToItem(total - 1)
            }
        }
    }

    if (showProjectTagDialog) {
        ProjectTagDialog(
            initialTag = chatState.pendingProjectName.orEmpty(),
            onDismiss = { showProjectTagDialog = false },
            onSave = { tag ->
                onSetProjectTag(tag)
                showProjectTagDialog = false
            },
        )
    }

    if (showModelPickerDialog) {
        ModelPickerSheet(
            modelCatalogState = modelCatalogState,
            savedProviders = providers,
            projectTag = chatState.pendingProjectName,
            selectedProviderId = chatState.selectedCatalogProviderId,
            selectedModelId = chatState.selectedCatalogModelId,
            rememberedProviderId = persistedState.modelPickerProviderId,
            defaultProviderId = modelCatalogState.defaultCatalogProviderId,
            defaultModelId = modelCatalogState.defaultCatalogModelId,
            hiddenProviderIds = persistedState.hiddenProviderIds,
            hiddenModelIds = persistedState.hiddenModelIds,
            runtimeHealth = runtimeHealth,
            onRefresh = onRefreshModels,
            onRememberProvider = onRememberModelPickerProvider,
            onSelectCatalogModel = { pid, mid ->
                showModelPickerDialog = false
                onSelectCatalogModel(pid, mid)
            },
            onSelectSavedProvider = { id ->
                showModelPickerDialog = false
                onSelectProvider(id)
            },
            onOpenModelSettings = {
                showModelPickerDialog = false
                onOpenModelSettings()
            },
            onOpenProviders = {
                showModelPickerDialog = false
                onOpenProviderSetup()
            },
            onOpenProjectTag = {
                showModelPickerDialog = false
                showProjectTagDialog = true
            },
            onDismiss = { showModelPickerDialog = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
        ) {
            if (persistedState.announcementBannersEnabled && announcementNotices.isNotEmpty()) {
                HomeAnnouncementBannerStack(
                    notices = announcementNotices,
                    onDismissNotice = onDismissAnnouncement,
                )
            }

            // Conditional real token usage chip (hidden completely when OpenCode returns no usage)
            SessionUsageBar(
                sessionUsage = chatState.sessionUsage,
                onOpenUsageDetails = { showUsageDetailsDialog = true },
            )

            // Per-chat phone control active banner (ONLY shown when user explicitly enabled it for THIS chat)
            if (chatState.activeSession?.automationEnabled == true) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = WarningAmber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .testTag("home_automation_active_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccessibilityNew,
                            contentDescription = "Phone control enabled for this chat",
                            tint = WarningAmber,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Phone control ON for this chat",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onToggleActiveChatAutomation(false) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("home_automation_turn_off_button"),
                        ) {
                            Text("Turn off")
                        }
                    }
                }
            }

            if (chatState.checkpoints.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = { showCheckpointsDialog = true },
                        modifier = Modifier.testTag("chat_checkpoints_button"),
                    ) {
                        Icon(Icons.Rounded.List, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Checkpoints (${chatState.checkpoints.size})")
                    }
                }
            }

            if (!isConversationActive) {
                // Calm Minimal Empty / New Chat Home Screen
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top,
                ) {
                    Spacer(modifier = Modifier.height(20.dp))

                    InfinityLogoMark(
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("home_empty_logo"),
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "What are you building\ntoday?",
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFamily = PlayfairDisplayFamily,
                            fontSize = 23.sp,
                            lineHeight = 29.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.testTag("home_greeting_title"),
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Describe an idea, write code, debug a project,\nor ask the agent to build something.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    Text(
                        text = stringResource(R.string.home_suggestion_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        homeSuggestions.forEach { suggestion ->
                            val label = stringResource(suggestion.labelRes)
                            val prompt = stringResource(suggestion.promptRes)
                            SuggestionChip(
                                onClick = { onComposerChange(prompt) },
                                label = { Text(label, maxLines = 1) },
                                icon = {
                                    Icon(
                                        imageVector = suggestion.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                modifier = Modifier.testTag("home_suggestion_${suggestion.tag}"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            } else {
                // Real Streaming Conversation Transcript
                val lastAssistantId = remember(chatState.messages) {
                    chatState.messages.lastOrNull { it.messageRole == MessageRole.ASSISTANT }?.id
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("chat_messages_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (chatState.hasOlderMessages) {
                        item(key = "load_older_messages") {
                            TextButton(
                                onClick = onLoadOlderMessages,
                                modifier = Modifier.fillMaxWidth().testTag("chat_load_older_button"),
                            ) {
                                Text("Load older messages")
                            }
                        }
                    }

                    if (chatState.isSessionMissingOnServer) {
                        item(key = "session_missing_banner") {
                            SessionMissingBanner(
                                message = chatState.missingSessionMessage
                                    ?: "OpenCode session is no longer available on the server.",
                                isBusy = chatState.isCreatingSession,
                                onContinueInNewSession = onContinueInNewSession,
                            )
                        }
                    }

                    items(chatState.messages, key = { it.id }) { msg ->
                        val isLastAssistant = msg.messageRole == MessageRole.ASSISTANT &&
                            msg.id == lastAssistantId
                        ChatMessageBubble(
                            message = msg,
                            showRegenerate = !chatState.isStreaming,
                            onRegenerate = { target -> onRegenerateFromMessage(target.id) },
                            onEditMessage = { target -> onEditUserMessage(target.id) },
                            onShare = { target ->
                                shareTextViaAndroidSheet(
                                    context = context,
                                    subject = chatState.activeSession?.title ?: "Infinity Code response",
                                    text = target.content,
                                )
                            },
                            onSelectText = { target -> selectTextMessage = target },
                            onDeleteMessage = onDeleteMessage,
                            onForkFromMessage = { target -> messageToFork = target },
                        )
                    }

                    if (isTurnForThisChat) {
                        item(key = "streaming_assistant_bubble") {
                            StreamingAssistantBubble(
                                streamingText = chatState.streamingText,
                                statusLabel = chatState.streamingStatus,
                                onStop = onStop,
                                streamingReasoning = chatState.streamingReasoning,
                                reasoningStartedAtMs = chatState.reasoningStartedAtMs,
                                toolCards = chatState.activeToolCards,
                            )
                        }
                    }
                }
            }

            // Real Error / Offline Banner with Retry
            if (!chatState.isOnline) {
                InlineAlertBanner(
                    icon = Icons.Rounded.WifiOff,
                    text = "Offline — reconnect to reach your AI provider.",
                    actionLabel = null,
                    onAction = {},
                    isError = false,
                    tag = "chat_offline_banner",
                )
            } else if (!chatState.errorMessage.isNullOrBlank()) {
                InlineAlertBanner(
                    icon = Icons.Rounded.ErrorOutline,
                    text = chatState.errorMessage,
                    actionLabel = if (chatState.canRetryLastPrompt) "Retry" else null,
                    onAction = onRetry,
                    isError = true,
                    tag = "chat_error_banner",
                )
            }

            // Prompts queued while the current turn runs: sent automatically when it ends.
            chatState.queuedPrompts.forEachIndexed { index, queued ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                        .testTag("queued_prompt_$index"),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Queued: ${queued.text.ifBlank { queued.attachments.joinToString(", ") { it.name } }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { onRemoveQueuedPrompt(index) },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("queued_prompt_remove_$index"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove queued prompt",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Permission the agent is paused on: answering it is the only way the turn can
            // continue, so it sits above the composer instead of inside the scrolling list.
            chatState.pendingPermission?.let { pending ->
                PendingPermissionBanner(
                    pending = pending,
                    onReply = onPermissionReply,
                )
            }

            // Show full status line only on the empty-state Home screen.
            // Inside an active conversation, hide it completely unless OpenCode becomes unhealthy/stopped/errored,
            // in which case show a compact inline alert banner instead.
            if (!isConversationActive) {
                RealStatusLine(
                    persistedState = persistedState,
                    runtimeHealth = runtimeHealth,
                    activeModelLabel = chatState.activeModelDisplayLabel
                        ?: activeProvider?.let { "${it.name} · ${it.modelId}" },
                    activeModelIsFree = chatState.activeModelIsFree,
                    onRetryStart = onStartOpenCodeServer,
                    onRepairOpenCode = onRepairOpenCode,
                )
            } else {
                val isRuntimeHealthy = runtimeHealth.isServerAlive &&
                    runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.READY &&
                    runtimeHealth.lastError.isNullOrBlank()
                if (!isRuntimeHealthy) {
                    CompactRuntimeAlertBanner(
                        runtimeHealth = runtimeHealth,
                        onRetryStart = onStartOpenCodeServer,
                        onRepairOpenCode = onRepairOpenCode,
                    )
                }
            }

            val activeCustomAgentName = remember(chatState.customAgents, chatState.selectedCustomAgentId) {
                chatState.customAgents.firstOrNull { it.id == chatState.selectedCustomAgentId }?.name
            }

            val resolvedActiveModelLabel = chatState.activeModelDisplayLabel
                ?: activeProvider?.let { "${it.name} · ${it.modelId}" }

            // Rounded Composer Card
            ComposerCard(
                text = chatState.composerText,
                attachments = chatState.attachments,
                projectTag = chatState.pendingProjectName,
                agentMode = chatState.agentMode,
                permissionPolicy = chatState.permissionPolicy,
                activeCustomAgentName = activeCustomAgentName,
                activeModelLabel = resolvedActiveModelLabel,
                activeModelIsFree = chatState.activeModelIsFree,
                isRefreshingModels = modelCatalogState.isRefreshing,
                isStreaming = isTurnForThisChat,
                hasSpeechRecognizer = hasSpeechRecognizer,
                onTextChange = onComposerChange,
                onOpenAttachMenu = { showAttachmentSheet = true },
                onRemoveAttachment = onRemoveAttachment,
                onOpenProjectTagDialog = { showProjectTagDialog = true },
                onOpenModelPicker = { showModelPickerDialog = true },
                onLaunchVoice = { voiceLauncher.launch(speechIntent) },
                onSend = onSend,
                onStop = onStop,
                activeModelVariants = chatState.activeModelVariants,
                activeModelSupportsReasoning = chatState.activeModelSupportsReasoning,
                selectedReasoningVariant = chatState.selectedReasoningVariant,
                onSelectReasoningVariant = onSelectReasoningVariant,
                onLongPressModel = {
                    if (!resolvedActiveModelLabel.isNullOrBlank()) {
                        showFullModelDialog = true
                    }
                },
                hasWebSearchTool = chatState.hasWebSearchTool,
                onWebSearchClick = {
                    val current = chatState.composerText.trim()
                    val next = if (current.isEmpty()) "Search the web for: " else "$current (use web search)"
                    onComposerChange(next)
                },
            )
        }
    }

    if (showCheckpointsDialog) {
        AlertDialog(
            onDismissRequest = { showCheckpointsDialog = false },
            title = { Text("Project checkpoints") },
            text = {
                if (chatState.checkpoints.isEmpty()) {
                    Text("No checkpoints yet. One is taken before each message in a project chat.")
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).testTag("checkpoints_dialog"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        chatState.checkpoints.forEach { checkpoint ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth().testTag("checkpoint_item_${checkpoint.id}"),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = if (checkpoint.isPreRestore) {
                                            "Before restore · " + checkpointTimeLabel(checkpoint.createdAtMs)
                                        } else {
                                            checkpointTimeLabel(checkpoint.createdAtMs)
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (checkpoint.promptPreview.isNotBlank()) {
                                        Text(
                                            text = checkpoint.promptPreview,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                        TextButton(
                                            onClick = { onDeleteCheckpoint(checkpoint.id) },
                                            modifier = Modifier.testTag("checkpoint_delete_${checkpoint.id}"),
                                        ) {
                                            Text("Delete", color = MaterialTheme.colorScheme.error)
                                        }
                                        TextButton(
                                            onClick = { onPreviewCheckpoint(checkpoint.id) },
                                            modifier = Modifier.testTag("checkpoint_restore_${checkpoint.id}"),
                                        ) {
                                            Text("Restore…")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCheckpointsDialog = false }) { Text("Close") }
            },
        )
    }

    chatState.checkpointPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = onDismissCheckpointPreview,
            title = { Text("Restore this checkpoint?") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).testTag("checkpoint_preview_dialog"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Project files will be replaced with this snapshot, and this chat will be rewound to " +
                            "before that message. A pre-restore checkpoint is taken first, so this can be undone.",
                    )
                    if (preview.modified.isNotEmpty()) {
                        Text("Modified (${preview.modified.size}):", style = MaterialTheme.typography.labelLarge)
                        preview.modified.take(30).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    if (preview.deleted.isNotEmpty()) {
                        Text("Will be recreated (${preview.deleted.size}):", style = MaterialTheme.typography.labelLarge)
                        preview.deleted.take(30).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    if (preview.recreated.isNotEmpty()) {
                        Text("Will be removed (${preview.recreated.size}):", style = MaterialTheme.typography.labelLarge)
                        preview.recreated.take(30).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    preview.warnings.forEach { warning ->
                        Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (preview.modified.isEmpty() && preview.deleted.isEmpty() && preview.recreated.isEmpty() && preview.warnings.isEmpty()) {
                        Text("No differences detected — files already match this checkpoint.")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRestoreCheckpoint(preview.checkpointId)
                        showCheckpointsDialog = false
                    },
                    modifier = Modifier.testTag("checkpoint_restore_confirm"),
                ) {
                    Text("Restore")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCheckpointPreview) { Text("Cancel") }
            },
        )
    }

    chatState.pendingForm?.takeIf { chatState.isStreaming }?.let { form ->
        PendingFormDialog(
            form = form,
            onSubmit = onSubmitForm,
            onCancel = onCancelForm,
        )
    }

    if (showUsageDetailsDialog && chatState.sessionUsage.hasAnyUsage) {
        SessionUsageDetailsDialog(
            usage = chatState.sessionUsage,
            onDismiss = { showUsageDetailsDialog = false },
        )
    }

    if (showSlashPaletteDialog) {
        SlashCommandPaletteDialog(
            commands = chatState.availableCommands,
            isLoading = chatState.isLoadingCommands,
            errorMessage = chatState.commandsError,
            onRefresh = onRefreshSlashCommands,
            onExecuteCommand = onExecuteSlashCommand,
            onInsertCommand = { cmd ->
                val prefix = "/${cmd.name} "
                val existing = chatState.composerText
                val updated = if (existing.isBlank()) prefix else "$prefix$existing"
                onComposerChange(updated)
            },
            onDismiss = { showSlashPaletteDialog = false },
        )
    }

    if (showFullModelDialog) {
        FullModelNameDialog(
            modelLabel = chatState.activeModelDisplayLabel
                ?: activeProvider?.let { "${it.name} · ${it.modelId}" }
                ?: "No model selected",
            providerId = chatState.selectedCatalogProviderId ?: activeProvider?.name,
            modelId = chatState.selectedCatalogModelId ?: activeProvider?.modelId,
            contextWindow = chatState.activeModelContextWindow,
            onDismiss = { showFullModelDialog = false },
        )
    }

    messageToFork?.let { target ->
        ForkChatDialog(
            defaultTitle = com.infinitycode.data.ChatRepository.defaultForkTitle(
                chatState.activeSession?.title ?: "New chat"
            ),
            subtitle = "Copies messages up to this point into a new chat with a fresh OpenCode session. The original chat stays untouched.",
            onDismiss = { messageToFork = null },
            onConfirm = { editedTitle ->
                messageToFork = null
                onForkFromMessage(target.id, editedTitle)
            },
        )
    }

    selectTextMessage?.let { msg ->
        SelectMessageTextDialog(
            content = msg.content,
            onDismiss = { selectTextMessage = null },
        )
    }

    if (showAttachmentSheet) {
        ComposerAttachmentBottomSheet(
            selectedMode = chatState.agentMode,
            selectedPermission = chatState.permissionPolicy,
            onDismiss = { showAttachmentSheet = false },
            onCameraClick = { requestCameraAndCapture() },
            onPhotosClick = {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onFilesClick = { filePickerLauncher.launch(arrayOf("*/*")) },
            onSelectMode = onSelectAgentMode,
            onSelectPermission = onSelectPermissionPolicy,
            customAgents = chatState.customAgents,
            selectedCustomAgentId = chatState.selectedCustomAgentId,
            onSelectCustomAgent = onSelectCustomAgent,
            onOpenCreateCustomAgent = {
                editingCustomAgent = null
                showCustomAgentDialog = true
            },
            onEditCustomAgent = { agent ->
                editingCustomAgent = agent
                showCustomAgentDialog = true
            },
        )
    }

    if (showCustomAgentDialog) {
        CustomAgentEditorDialog(
            initialAgent = editingCustomAgent,
            onDismiss = {
                showCustomAgentDialog = false
                editingCustomAgent = null
            },
            onSave = { saved ->
                onSaveCustomAgent(saved)
                showCustomAgentDialog = false
                editingCustomAgent = null
            },
            onDelete = editingCustomAgent?.let { target ->
                {
                    onDeleteCustomAgent(target.id)
                    showCustomAgentDialog = false
                    editingCustomAgent = null
                }
            },
        )
    }
}

private fun createTempCameraCaptureUri(context: Context): Uri? = runCatching {
    val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
    val imageFile = File(dir, "capture_${System.currentTimeMillis()}.jpg")
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", imageFile)
}.getOrNull()


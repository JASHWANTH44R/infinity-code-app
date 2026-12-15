package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.engine.GitBranchInfo
import com.infinitycode.engine.GitFileChange
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.GitUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitScreen(
    state: GitUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onInitRepo: () -> Unit,
    onCloneRepo: (String, String) -> Unit,
    onStageFile: (String) -> Unit,
    onStageAll: () -> Unit,
    onUnstageFile: (String) -> Unit,
    onCommit: (String) -> Unit,
    onCreateBranch: (String, Boolean) -> Unit,
    onSwitchBranch: (String) -> Unit,
    onRenameBranch: (String, String) -> Unit,
    onDeleteBranch: (String, Boolean) -> Unit,
    onPull: () -> Unit,
    onPush: (Boolean, Boolean) -> Unit,
    onHardReset: (String, Boolean) -> Unit,
    onSetIdentity: (String, String) -> Unit,
    onSetOriginUrl: (String) -> Unit,
    onSaveCredentials: (String, String) -> Unit,
    onClearCredentials: () -> Unit,
    onDismissMessages: () -> Unit,
) {
    var commitMessage by remember { mutableStateOf("") }
    var showCloneDialog by remember { mutableStateOf(false) }
    var showBranchDialog by remember { mutableStateOf(false) }
    var branchToRename by remember { mutableStateOf<GitBranchInfo?>(null) }
    var branchToDelete by remember { mutableStateOf<GitBranchInfo?>(null) }
    var showForcePushConfirm by remember { mutableStateOf(false) }
    var showHardResetConfirm by remember { mutableStateOf(false) }
    var showIdentityDialog by remember { mutableStateOf(false) }
    var showCredentialsDialog by remember { mutableStateOf(false) }
    var showRemoteDialog by remember { mutableStateOf(false) }

    if (showCloneDialog) {
        var url by remember { mutableStateOf("") }
        var subdir by remember { mutableStateOf(".") }
        AlertDialog(
            onDismissRequest = { showCloneDialog = false },
            title = { Text("Clone Repository into Workspace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Do not embed tokens in the URL. Configure a Keystore-encrypted PAT in Credentials first for private repos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Repository URL (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("git_clone_url_input"),
                    )
                    OutlinedTextField(
                        value = subdir,
                        onValueChange = { subdir = it },
                        label = { Text("Target subdirectory (relative to project)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCloneDialog = false
                        onCloneRepo(url, subdir)
                    },
                    enabled = url.isNotBlank(),
                    modifier = Modifier.testTag("git_clone_confirm_button"),
                ) { Text("Clone") }
            },
            dismissButton = {
                TextButton(onClick = { showCloneDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showBranchDialog) {
        var newBranchName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBranchDialog = false },
            title = { Text("Create Branch") },
            text = {
                OutlinedTextField(
                    value = newBranchName,
                    onValueChange = { newBranchName = it },
                    label = { Text("Branch name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("git_new_branch_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBranchDialog = false
                        onCreateBranch(newBranchName, true)
                    },
                    enabled = newBranchName.isNotBlank(),
                    modifier = Modifier.testTag("git_create_branch_confirm"),
                ) { Text("Create & Switch") }
            },
            dismissButton = {
                TextButton(onClick = { showBranchDialog = false }) { Text("Cancel") }
            },
        )
    }

    branchToRename?.let { br ->
        var renamed by remember(br.name) { mutableStateOf(br.name) }
        AlertDialog(
            onDismissRequest = { branchToRename = null },
            title = { Text("Rename Branch '${br.name}'") },
            text = {
                OutlinedTextField(
                    value = renamed,
                    onValueChange = { renamed = it },
                    label = { Text("New branch name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val old = br.name
                        branchToRename = null
                        onRenameBranch(old, renamed)
                    },
                    enabled = renamed.isNotBlank() && renamed != br.name,
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { branchToRename = null }) { Text("Cancel") } },
        )
    }

    branchToDelete?.let { br ->
        AlertDialog(
            onDismissRequest = { branchToDelete = null },
            title = { Text("Delete Branch '${br.name}'?") },
            text = { Text("This deletes the local Git branch reference.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = br.name
                        branchToDelete = null
                        onDeleteBranch(name, false)
                    },
                ) { Text("Delete", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { branchToDelete = null }) { Text("Cancel") } },
        )
    }

    if (showForcePushConfirm) {
        AlertDialog(
            onDismissRequest = { showForcePushConfirm = false },
            icon = { Icon(Icons.Rounded.Warning, contentDescription = null, tint = ErrorRed) },
            title = { Text("Confirm Force Push (--force-with-lease)?") },
            text = {
                Text(
                    "Force pushing rewrites remote branch history on '${state.status.branch}'. " +
                        "Collaborators may lose work or need to rebase. Continue only if you are sure."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showForcePushConfirm = false
                        onPush(true, true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    modifier = Modifier.testTag("git_confirm_force_push_button"),
                ) { Text("Force Push") }
            },
            dismissButton = { TextButton(onClick = { showForcePushConfirm = false }) { Text("Cancel") } },
        )
    }

    if (showHardResetConfirm) {
        AlertDialog(
            onDismissRequest = { showHardResetConfirm = false },
            icon = { Icon(Icons.Rounded.Warning, contentDescription = null, tint = ErrorRed) },
            title = { Text("Confirm Hard Reset (HEAD)?") },
            text = {
                Text(
                    "Running `git reset --hard HEAD` permanently discards all staged and unstaged edits " +
                        "in tracked files. Unsaved open tabs in the Code Editor will be flagged rather than silently overwritten."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showHardResetConfirm = false
                        onHardReset("HEAD", true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    modifier = Modifier.testTag("git_confirm_hard_reset_button"),
                ) { Text("Hard Reset") }
            },
            dismissButton = { TextButton(onClick = { showHardResetConfirm = false }) { Text("Cancel") } },
        )
    }

    if (showIdentityDialog) {
        var name by remember(state.identity.name) { mutableStateOf(state.identity.name) }
        var email by remember(state.identity.email) { mutableStateOf(state.identity.email) }
        AlertDialog(
            onDismissRequest = { showIdentityDialog = false },
            title = { Text("Git Author Identity") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("user.name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("git_identity_name_input"),
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("user.email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("git_identity_email_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showIdentityDialog = false
                        onSetIdentity(name, email)
                    },
                    enabled = name.isNotBlank() && email.isNotBlank(),
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showIdentityDialog = false }) { Text("Cancel") } },
        )
    }

    if (showCredentialsDialog) {
        var user by remember(state.savedUsername) { mutableStateOf(state.savedUsername) }
        var token by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCredentialsDialog = false },
            title = { Text("Git HTTPS Credentials") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Stored encrypted with Android Keystore and supplied to Git exclusively via an ephemeral chmod 700 GIT_ASKPASS script deleted immediately after each command.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("Username (or x-access-token)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text(if (state.hasSavedToken) "Replace PAT (${state.maskedTokenHint})" else "Personal Access Token (PAT)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.hasSavedToken) {
                        TextButton(
                            onClick = {
                                showCredentialsDialog = false
                                onClearCredentials()
                            },
                        ) { Text("Clear saved token", color = ErrorRed) }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCredentialsDialog = false
                        onSaveCredentials(user, token)
                    },
                ) { Text("Save Encrypted") }
            },
            dismissButton = { TextButton(onClick = { showCredentialsDialog = false }) { Text("Cancel") } },
        )
    }

    if (showRemoteDialog) {
        var url by remember(state.originUrl) { mutableStateOf(state.originUrl) }
        AlertDialog(
            onDismissRequest = { showRemoteDialog = false },
            title = { Text("Origin Remote URL") },
            text = {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("https://github.com/owner/repo.git") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRemoteDialog = false
                        onSetOriginUrl(url)
                    },
                    enabled = url.isNotBlank(),
                ) { Text("Save Remote") }
            },
            dismissButton = { TextButton(onClick = { showRemoteDialog = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("git_back_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Git", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        state.activeProject?.let { proj ->
                            Text(
                                text = proj.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showCredentialsDialog = true },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("git_credentials_button"),
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = "Git credentials")
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("git_refresh_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Git status")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.isBusy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Running Git command…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                state.bannerMessage?.let { msg ->
                    GitBanner(text = msg, isError = false, onDismiss = onDismissMessages)
                }
                state.errorMessage?.let { msg ->
                    GitBanner(text = msg, isError = true, onDismiss = onDismissMessages)
                }

                if (state.activeProject == null) {
                    GitCard(title = "No Active Project") {
                        Text(
                            text = "Open or create a project first. Git operations are strictly confined to the active project workspace root.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (!state.status.isGitRepo) {
                    GitCard(title = "Initialize or Clone") {
                        Text(
                            text = "Workspace root: ${state.activeProject.linuxGuestPath}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = onInitRepo,
                                modifier = Modifier.weight(1f).testTag("git_init_button"),
                            ) {
                                Text("git init")
                            }
                            OutlinedButton(
                                onClick = { showCloneDialog = true },
                                modifier = Modifier.weight(1f).testTag("git_clone_button"),
                            ) {
                                Text("Clone Repo")
                            }
                        }
                    }
                } else {
                    // Merge conflict warning banner
                    if (state.status.hasConflicts) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = ErrorRed.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, ErrorRed),
                            modifier = Modifier.fillMaxWidth().testTag("git_merge_conflict_banner"),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = ErrorRed)
                                    Text(
                                        text = "Merge Conflicts Detected (${state.status.conflictedFiles.size})",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = ErrorRed,
                                    )
                                }
                                state.status.conflictedFiles.forEach { file ->
                                    Text(
                                        text = "• ${file.path} (${file.statusBadge})",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    )
                                }
                                Text(
                                    text = "Resolve conflict markers in the Code Editor, then stage each resolved file and commit.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // Branch & Sync card
                    GitCard(title = "Branch & Sync") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = state.status.branch.ifBlank { "HEAD" },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.testTag("git_current_branch"),
                                )
                            }
                            Text(
                                text = "↑${state.status.aheadCount} ↓${state.status.behindCount}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.originUrl.isNotBlank()) {
                            Text(
                                text = "origin: ${state.originUrl}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = onPull, modifier = Modifier.weight(1f).testTag("git_pull_button")) {
                                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pull")
                            }
                            Button(onClick = { onPush(false, false) }, modifier = Modifier.weight(1f).testTag("git_push_button")) {
                                Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Push")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { showRemoteDialog = true }) { Text("Origin URL") }
                            TextButton(onClick = { showIdentityDialog = true }) {
                                Icon(Icons.Rounded.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(state.identity.name.ifBlank { "Set Identity" })
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { showForcePushConfirm = true }, modifier = Modifier.testTag("git_force_push_button")) {
                                Text("Force Push", color = ErrorRed)
                            }
                            TextButton(onClick = { showHardResetConfirm = true }, modifier = Modifier.testTag("git_hard_reset_button")) {
                                Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(16.dp))
                                Text("Reset", color = ErrorRed)
                            }
                        }
                    }

                    // Working Tree Status & Commit card
                    GitCard(title = "Changes (${state.status.files.size})") {
                        if (state.status.isClean) {
                            Text(
                                text = "Working tree clean.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SuccessGreen,
                            )
                        } else {
                            OutlinedButton(
                                onClick = onStageAll,
                                modifier = Modifier.fillMaxWidth().testTag("git_stage_all_button"),
                            ) {
                                Text("Stage All Changes")
                            }
                            state.status.files.forEach { change ->
                                GitFileChangeRow(
                                    change = change,
                                    onStage = { onStageFile(change.path) },
                                    onUnstage = { onUnstageFile(change.path) },
                                )
                            }
                        }

                        HorizontalDivider()

                        OutlinedTextField(
                            value = commitMessage,
                            onValueChange = { commitMessage = it },
                            label = { Text("Commit message") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("git_commit_message_input"),
                        )
                        Button(
                            onClick = {
                                val msg = commitMessage
                                commitMessage = ""
                                onCommit(msg)
                            },
                            enabled = commitMessage.isNotBlank() && !state.status.hasConflicts,
                            modifier = Modifier.fillMaxWidth().testTag("git_commit_button"),
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Commit Staged Changes")
                        }
                    }

                    // Branches card
                    GitCard(title = "Branches (${state.branches.size})") {
                        OutlinedButton(
                            onClick = { showBranchDialog = true },
                            modifier = Modifier.fillMaxWidth().testTag("git_new_branch_button"),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Branch")
                        }
                        state.branches.forEach { branch ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (branch.isCurrent) "${branch.name} (current)" else branch.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (branch.isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        ),
                                    )
                                    if (branch.shortCommit.isNotBlank()) {
                                        Text(
                                            text = branch.shortCommit,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (!branch.isCurrent) {
                                    TextButton(onClick = { onSwitchBranch(branch.name) }) { Text("Switch") }
                                }
                                IconButton(
                                    onClick = { branchToRename = branch },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Rename branch")
                                }
                                if (!branch.isCurrent) {
                                    IconButton(
                                        onClick = { branchToDelete = branch },
                                        modifier = Modifier.minimumInteractiveComponentSize(),
                                    ) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Delete branch", tint = ErrorRed)
                                    }
                                }
                            }
                        }
                    }

                    // History card
                    GitCard(title = "Commit History (${state.commits.size})") {
                        if (state.commits.isEmpty()) {
                            Text(
                                text = "No commits yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            val dateFormat = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
                            state.commits.take(25).forEach { entry ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        Icons.Rounded.History,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.subject,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val whenStr = if (entry.timestampEpochSec > 0L) {
                                            dateFormat.format(Date(entry.timestampEpochSec * 1000L))
                                        } else ""
                                        Text(
                                            text = "${entry.shortHash} · ${entry.authorName} · $whenStr",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun GitFileChangeRow(
    change: GitFileChange,
    onStage: () -> Unit,
    onUnstage: () -> Unit,
) {
    val badgeColor = when {
        change.isConflicted -> ErrorRed
        change.isStaged -> SuccessGreen
        else -> WarningAmber
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = change.path,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = change.statusBadge,
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
            )
        }
        if (change.isStaged) {
            IconButton(onClick = onUnstage, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Rounded.Remove, contentDescription = "Unstage ${change.path}")
            }
        }
        if (change.isUnstaged || change.isUntracked || change.isConflicted) {
            IconButton(onClick = onStage, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Rounded.Add, contentDescription = "Stage ${change.path}")
            }
        }
    }
}

@Composable
private fun GitCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
            content()
        }
    }
}

@Composable
private fun GitBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val accent = if (isError) ErrorRed else SuccessGreen
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

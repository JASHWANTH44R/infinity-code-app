package com.infinitycode.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.rea.ReaCatalog
import com.infinitycode.rea.ReaFamilySelection
import com.infinitycode.rea.ReaMode
import com.infinitycode.rea.ReaPinned
import com.infinitycode.rea.ReaRowState
import com.infinitycode.rea.ReaScreenLogic
import com.infinitycode.rea.ReaUninstallTarget
import com.infinitycode.rea.ReaViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReaScreen(
    viewModel: ReaViewModel,
    persistedState: PersistedInstallState,
    onAcknowledge: () -> Unit,
    onOpenMcpServers: () -> Unit,
    onBack: () -> Unit,
    archSupported: Boolean = true,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val distro = remember(persistedState.selectedDistro.id) { ReaScreenLogic.distroOf(persistedState.selectedDistro.id) }
    val acknowledged = persistedState.analysisAcknowledged

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    var checkedCsv by rememberSaveable { mutableStateOf("") }
    val checked = remember(checkedCsv) { checkedCsv.split(',').filter { it.isNotBlank() }.toSet() }
    var pendingInstall by rememberSaveable { mutableStateOf("") } // "required" | "selected"
    var pendingRemoval by rememberSaveable { mutableStateOf("") } // "rea" | "craft" | "all"
    var warningCsv by rememberSaveable { mutableStateOf("") }

    val rows = remember(state.installed, checked, distro, archSupported) {
        ReaScreenLogic.componentRows(state.installed, checked, distro, archSupported)
    }
    val gate = remember(acknowledged, state.running, checked, state.installed, distro, state.freeBytes, archSupported) {
        ReaScreenLogic.gate(acknowledged, state.running, checked, state.installed, distro, state.freeBytes, archSupported)
    }
    val status = remember(state.installed, distro, state.running, state.freeBytes) {
        ReaScreenLogic.statusData(
            persistedDistroId = persistedState.selectedDistro.id,
            reaInstalled = "rea" in state.installed,
            craftInstalled = "craft" in state.installed,
            running = state.running,
            freeBytes = state.freeBytes,
        )
    }
    val installPlanLines = remember(pendingInstall, checked, state.installed, distro) {
        val selection = if (pendingInstall == "required") ReaCatalog.requiredIds else checked
        ReaScreenLogic.planLines(selection, state.installed, distro)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rea_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back_content_desc))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!archSupported) {
                InfoCard(
                    title = stringResource(R.string.rea_unsupported_title),
                    body = stringResource(R.string.rea_unsupported_body),
                    tag = "rea_unsupported_card",
                )
            } else if (!acknowledged) {
                NoticeCard(onAcknowledge = onAcknowledge)
            }

            StatusCard(status = status, baseName = persistedState.selectedDistro.displayName)

            if (ReaScreenLogic.alpineCardVisible(distro)) {
                InfoCard(
                    title = stringResource(R.string.rea_alpine_title),
                    body = stringResource(R.string.rea_alpine_body),
                    tag = "rea_alpine_card",
                )
            }

            ComponentsCard(
                rows = rows,
                acknowledged = acknowledged,
                running = state.running,
                onToggle = { id ->
                    val next = checked.toMutableSet()
                    if (!next.add(id)) next.remove(id)
                    checkedCsv = next.joinToString(",")
                },
                onInstall = { id -> checkedCsv = id; pendingInstall = "selected" },
            )

            if (archSupported) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { pendingInstall = "required" },
                        enabled = acknowledged && !state.running,
                        modifier = Modifier.testTag("rea_install_required"),
                    ) { Text(stringResource(R.string.rea_install_required)) }
                    OutlinedButton(
                        onClick = { pendingInstall = "selected" },
                        enabled = gate.allowed && checked.isNotEmpty(),
                        modifier = Modifier.testTag("rea_install_selected"),
                    ) { Text(stringResource(R.string.rea_install_selected_count, checked.size)) }
                }
                if (acknowledged && !state.running && gate.reason == com.infinitycode.rea.ReaGateReason.NO_SPACE) {
                    Text(
                        text = stringResource(
                            R.string.rea_needed_free,
                            ReaScreenLogic.sizeLabel(gate.requiredBytes),
                            ReaScreenLogic.sizeLabel(gate.freeBytes),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (state.running || state.log.isNotEmpty()) {
                ProgressCard(
                    running = state.running,
                    progress = state.progress,
                    currentLabel = state.currentLabel,
                    log = state.log,
                    error = state.lastError,
                    onStop = viewModel::stop,
                    onRetry = { viewModel.install(checked) },
                    onCopy = { clipboard.setText(AnnotatedString(state.log.joinToString("\n"))) },
                )
            }

            if (archSupported) {
                DoctorCard(
                    doctor = state.doctor,
                    onRun = viewModel::runDoctor,
                    onCopy = {
                        val report = state.doctor
                        clipboard.setText(
                            AnnotatedString(
                                if (report == null) "" else "ok=${report.ok} missing=${report.missing.joinToString(",")} failed=${report.failed}",
                            ),
                        )
                    },
                )

                FamiliesCard(
                    selection = state.selection,
                    warningCsv = warningCsv,
                    onClickSave = { proposed ->
                        val current = state.selection
                        val warnings = ReaScreenLogic.warningFamilies(current, proposed)
                        if (warnings.isNotEmpty()) {
                            warningCsv = "${warnings.joinToString(",")}|${proposed.families.joinToString(",")}|${proposed.outputSchemaProfile}|${proposed.maxResponseBytes}"
                        } else {
                            viewModel.updateSelection(proposed)
                        }
                    },
                )

                CraftCard(
                    toolsets = state.craftToolsets,
                    onSave = viewModel::updateCraftToolsets,
                )

                SkillsCard(
                    installedEngines = state.installed,
                    installedSkills = state.installedSkills,
                    busy = state.skillsBusy,
                    onInstall = viewModel::installSkills,
                )

                AgentCard(
                    agent = state.agent ?: com.infinitycode.engine.ReverseEngineerAgentState(
                        status = com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.MISSING,
                        availability = com.infinitycode.rea.ReverseEngineerAgent.availability(
                            reaInstalled = "rea" in state.installed,
                            craftInstalled = "craft" in state.installed,
                        ),
                        slug = com.infinitycode.rea.ReverseEngineerAgent.SLUG,
                    ),
                    busy = state.agentBusy,
                    onCreate = { viewModel.createReverseEngineerAgent() },
                    onReset = { viewModel.createReverseEngineerAgent(reset = true) },
                )
            }

            if (state.installed.isNotEmpty()) {
                RemoveCard(
                    onRemove = { pendingRemoval = it },
                )
            }

            if (archSupported) {
                TextButton(onClick = onOpenMcpServers) { Text(stringResource(R.string.settings_mcp_servers)) }
            }
        }
    }

    if (pendingInstall.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pendingInstall = "" },
            title = { Text(stringResource(R.string.rea_confirm_title)) },
            text = { Text(installPlanLines.joinToString("\n")) },
            confirmButton = {
                TextButton(onClick = {
                    val selection = if (pendingInstall == "required") ReaCatalog.requiredIds else checked
                    pendingInstall = ""
                    viewModel.install(selection)
                }) { Text(stringResource(R.string.rea_install_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingInstall = "" }) { Text(stringResource(R.string.rea_cancel)) }
            },
        )
    }

    if (pendingRemoval.isNotEmpty()) {
        val target = when (pendingRemoval) {
            "rea" -> ReaUninstallTarget.REA
            "craft" -> ReaUninstallTarget.CRAFT
            else -> ReaUninstallTarget.ALL
        }
        val ids = when (target) {
            ReaUninstallTarget.REA -> setOf("rea", "node")
            ReaUninstallTarget.CRAFT -> setOf("craft")
            ReaUninstallTarget.ALL -> setOf("rea", "node", "craft")
        }
        AlertDialog(
            onDismissRequest = { pendingRemoval = "" },
            title = { Text(stringResource(R.string.rea_remove_confirm_title)) },
            text = {
                Text(
                    ReaScreenLogic.uninstallConfirmation(
                        target,
                        ReaScreenLogic.freedBytes(target, state.installed),
                    ).joinToString("\n"),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = ""
                    viewModel.uninstall(ids)
                }) { Text(stringResource(R.string.rea_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = "" }) { Text(stringResource(R.string.rea_cancel)) }
            },
        )
    }

    if (warningCsv.isNotEmpty()) {
        val parts = warningCsv.split('|')
        AlertDialog(
            onDismissRequest = { warningCsv = "" },
            title = { Text(stringResource(R.string.rea_changes_title)) },
            text = { Text(stringResource(R.string.rea_changes_body, parts[0].replace(',', ' '))) },
            confirmButton = {
                TextButton(onClick = {
                    val proposed = ReaFamilySelection(
                        families = parts.getOrElse(1) { "" }.split(',').filter { it.isNotBlank() }.toSet(),
                        outputSchemaProfile = parts.getOrElse(2) { "off" },
                        maxResponseBytes = parts.getOrNull(3)?.toLongOrNull() ?: ReaPinned.REA_MIN_RESPONSE_BYTES,
                    )
                    warningCsv = ""
                    viewModel.updateSelection(proposed)
                }) { Text(stringResource(R.string.rea_install_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { warningCsv = "" }) { Text(stringResource(R.string.rea_cancel)) }
            },
        )
    }
}

@Composable
private fun NoticeCard(onAcknowledge: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().testTag("rea_notice_card")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_notice_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.rea_notice_text), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onAcknowledge, modifier = Modifier.testTag("rea_notice_ack")) {
                Text(stringResource(R.string.rea_notice_ack))
            }
        }
    }
}

@Composable
private fun StatusCard(status: com.infinitycode.rea.ReaScreenLogic.ReaStatusData, baseName: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.rea_status_title), style = MaterialTheme.typography.titleMedium)
            Text(
                text = if (status.reaInstalled) {
                    stringResource(R.string.rea_status_rea, ReaPinned.reaAgents.version)
                } else {
                    stringResource(R.string.rea_status_not_installed)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = if (status.craftInstalled) {
                    stringResource(R.string.rea_craft_version, ReaPinned.craftAnything.version)
                } else {
                    stringResource(R.string.rea_craft_not_installed)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.rea_free_label, ReaScreenLogic.sizeLabel(status.freeBytes)),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.rea_base_label, baseName),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(if (status.running) R.string.rea_running_label else R.string.rea_idle_label),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String, tag: String) {
    Card(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ComponentsCard(
    rows: List<com.infinitycode.rea.ReaComponentRow>,
    acknowledged: Boolean,
    running: Boolean,
    onToggle: (String) -> Unit,
    onInstall: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_components_title), style = MaterialTheme.typography.titleMedium)
            rows.forEach { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (row.state == ReaRowState.AVAILABLE) {
                        Checkbox(
                            checked = row.checked,
                            onCheckedChange = { onToggle(row.id) },
                            enabled = acknowledged && !running,
                        )
                    } else {
                        Spacer(Modifier.width(48.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(row.label, style = MaterialTheme.typography.bodyLarge)
                        Text(row.description, style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = listOfNotNull(
                                row.sizeLabel,
                                stringResource(
                                    when (row.state) {
                                        ReaRowState.INSTALLED -> R.string.rea_component_installed
                                        ReaRowState.AVAILABLE -> R.string.rea_component_available
                                        ReaRowState.UNAVAILABLE -> R.string.rea_component_unavailable
                                    },
                                ),
                                stringResource(
                                    if (row.required) R.string.rea_component_required else R.string.rea_component_optional,
                                ),
                                row.dependencyHint?.let { stringResource(R.string.rea_also_installs, it) },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    when (row.state) {
                        ReaRowState.AVAILABLE -> TextButton(
                            onClick = { onInstall(row.id) },
                            enabled = acknowledged && !running,
                        ) { Text(stringResource(R.string.rea_install)) }
                        ReaRowState.INSTALLED -> TextButton(
                            onClick = { onInstall(row.id) },
                            enabled = acknowledged && !running,
                        ) { Text(stringResource(R.string.rea_reinstall)) }
                        ReaRowState.UNAVAILABLE -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressCard(
    running: Boolean,
    progress: Float,
    currentLabel: String?,
    log: List<String>,
    error: String?,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onCopy: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.rea_progress_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (running) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.testTag("rea_stop")) { Text(stringResource(R.string.rea_stop)) }
                } else if (error != null) {
                    OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.rea_retry)) }
                }
            }
            if (running) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            currentLabel?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val listState = rememberLazyListState()
            LaunchedEffect(log.size) {
                if (log.isNotEmpty()) listState.scrollToItem(log.size - 1)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .testTag("rea_log"),
            ) {
                items(log.size) { index ->
                    Text(
                        text = log[index],
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
            TextButton(onClick = onCopy) { Text(stringResource(R.string.rea_copy_log)) }
        }
    }
}

@Composable
private fun DoctorCard(doctor: com.infinitycode.rea.DoctorReport?, onRun: () -> Unit, onCopy: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.rea_doctor_title), style = MaterialTheme.typography.titleMedium)
            doctor?.let {
                Text(
                    text = when {
                        it.ok -> stringResource(R.string.rea_doctor_ok)
                        it.missing.isNotEmpty() -> stringResource(R.string.rea_doctor_missing, it.missing.joinToString(", "))
                        else -> stringResource(R.string.rea_doctor_failed)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRun, modifier = Modifier.testTag("rea_run_doctor")) {
                    Text(stringResource(R.string.rea_run_doctor))
                }
                TextButton(onClick = onCopy) { Text(stringResource(R.string.rea_copy_result)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FamiliesCard(
    selection: ReaFamilySelection,
    warningCsv: String,
    onClickSave: (ReaFamilySelection) -> Unit,
) {
    val key = "${selection.families}|${selection.outputSchemaProfile}|${selection.maxResponseBytes}"
    var draftCsv by rememberSaveable(key) {
        mutableStateOf(
            (if (selection.families.isEmpty()) ReaPinned.reaToolFamilies else selection.families).joinToString(","),
        )
    }
    var profile by rememberSaveable(key) { mutableStateOf(selection.outputSchemaProfile) }
    var maxBytes by rememberSaveable(key) { mutableLongStateOf(selection.maxResponseBytes) }
    val draft = ReaFamilySelection(draftCsv.split(',').filter { it.isNotBlank() }.toSet(), profile, maxBytes)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_families_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.rea_families_hint), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReaScreenLogic.familyChips(draft).forEach { chip ->
                    FilterChip(
                        selected = chip.selected,
                        onClick = {
                            val next = draftCsv.split(',').filter { it.isNotBlank() }.toMutableSet()
                            if (!next.add(chip.id)) next.remove(chip.id)
                            draftCsv = next.joinToString(",")
                        },
                        label = {
                            val marker = if (chip.changesThings) {
                                stringResource(R.string.rea_family_changes_marker)
                            } else {
                                ""
                            }
                            Text(chip.id + marker)
                        },
                    )
                }
            }
            Text(stringResource(R.string.rea_profile_title), style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReaPinned.reaOutputSchemaProfiles.forEach { option ->
                    FilterChip(selected = profile == option, onClick = { profile = option }, label = { Text(option) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(ReaPinned.REA_MIN_RESPONSE_BYTES, 32L * 1024L * 1024L, 64L * 1024L * 1024L).forEach { option ->
                    val label = stringResource(R.string.rea_mebibytes, option / 1024 / 1024)
                    FilterChip(selected = maxBytes == option, onClick = { maxBytes = option }, label = { Text(label) })
                }
            }
            Text(
                text = stringResource(
                    R.string.rea_cost,
                    stringResource(
                        R.string.rea_cost_value,
                        com.infinitycode.rea.ReaFamilyRules.estimateContextTokens(draft, ReaMode.DIRECT),
                        stringResource(R.string.rea_mode_direct),
                        profile,
                    ),
                ),
                style = MaterialTheme.typography.labelSmall,
            )
            Button(onClick = { onClickSave(draft) }, modifier = Modifier.testTag("rea_save_families")) {
                Text(stringResource(R.string.rea_save))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CraftCard(toolsets: List<String>, onSave: (List<String>) -> Unit) {
    var draftCsv by rememberSaveable(toolsets.joinToString(",")) { mutableStateOf(toolsets.joinToString(",")) }
    val draft = draftCsv.split(',').filter { it.isNotBlank() }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_craft_title), style = MaterialTheme.typography.titleMedium)
            if (toolsets.isEmpty()) {
                Text(stringResource(R.string.rea_craft_empty), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.rea_craft_hint), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    toolsets.forEach { toolset ->
                        FilterChip(
                            selected = toolset in draft,
                            onClick = {
                                val next = draft.toMutableList()
                                if (!next.remove(toolset)) next.add(toolset)
                                draftCsv = next.joinToString(",")
                            },
                            label = { Text(toolset) },
                        )
                    }
                }
                Button(onClick = { onSave(draft) }) { Text(stringResource(R.string.rea_save)) }
            }
        }
    }
}

@Composable
private fun SkillsCard(
    installedEngines: Set<String>,
    installedSkills: Set<String>,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    val rows = ReaScreenLogic.skillStatusRows(installedEngines, installedSkills)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_skills_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.rea_skills_hint), style = MaterialTheme.typography.bodySmall)
            rows.forEach { row ->
                val status = when {
                    !row.engineInstalled -> stringResource(R.string.rea_skills_engine_missing)
                    row.installed -> stringResource(R.string.rea_skills_installed)
                    else -> stringResource(R.string.rea_skills_not_installed)
                }
                Text(
                    text = stringResource(R.string.rea_skills_status, row.id, status),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(stringResource(R.string.rea_skills_new_chat), style = MaterialTheme.typography.labelSmall)
            Button(
                onClick = onInstall,
                enabled = !busy && ReaScreenLogic.skillsInstallable(installedEngines),
                modifier = Modifier.testTag("rea_install_skills"),
            ) {
                Text(stringResource(if (busy) R.string.rea_skills_installing else R.string.rea_skills_install))
            }
        }
    }
}

@Composable
private fun AgentCard(
    agent: com.infinitycode.engine.ReverseEngineerAgentState,
    busy: Boolean,
    onCreate: () -> Unit,
    onReset: () -> Unit,
) {
    val availability = when (agent.availability) {
        com.infinitycode.rea.ReverseEngineerAvailability.NONE -> stringResource(R.string.rea_agent_available_none)
        com.infinitycode.rea.ReverseEngineerAvailability.REA_ONLY -> stringResource(R.string.rea_agent_available_rea)
        com.infinitycode.rea.ReverseEngineerAvailability.CRAFT_ONLY -> stringResource(R.string.rea_agent_available_craft)
        com.infinitycode.rea.ReverseEngineerAvailability.BOTH -> stringResource(R.string.rea_agent_available_both)
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("rea_agent_card")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.rea_agent_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.rea_agent_hint), style = MaterialTheme.typography.bodySmall)
            Text(availability, style = MaterialTheme.typography.labelSmall)
            Text(
                text = stringResource(
                    when (agent.status) {
                        com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.MISSING -> R.string.rea_agent_status_missing
                        com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.DEFAULT -> R.string.rea_agent_status_default
                        com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.USER_EDITED -> R.string.rea_agent_status_edited
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            when {
                !agent.availability.ready -> Unit
                agent.status == com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.MISSING ->
                    Button(
                        onClick = onCreate,
                        enabled = !busy,
                        modifier = Modifier.testTag("rea_create_agent"),
                    ) { Text(stringResource(if (busy) R.string.rea_agent_working else R.string.rea_agent_create)) }
                agent.status == com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.USER_EDITED ->
                    OutlinedButton(
                        onClick = onReset,
                        enabled = !busy,
                        modifier = Modifier.testTag("rea_reset_agent"),
                    ) { Text(stringResource(if (busy) R.string.rea_agent_working else R.string.rea_agent_reset)) }
            }
            Text(
                text = stringResource(R.string.rea_agent_slug, agent.slug),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun RemoveCard(onRemove: (String) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rea_remove_title), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onRemove("rea") }) { Text(stringResource(R.string.rea_uninstall_rea)) }
                OutlinedButton(onClick = { onRemove("craft") }) { Text(stringResource(R.string.rea_uninstall_craft)) }
                OutlinedButton(onClick = { onRemove("all") }) { Text(stringResource(R.string.rea_remove_all)) }
            }
        }
    }
}
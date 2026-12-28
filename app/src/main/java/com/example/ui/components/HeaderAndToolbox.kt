package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.AiProvider
import com.example.data.model.ModelPreset
import com.example.ui.MainUiState
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurface

@Composable
fun OpenCodeHeader(
    state: MainUiState,
    isSignedIn: Boolean,
    userBadgeLabel: String?,
    onToggleTools: () -> Unit,
    onOpenKeyModal: () -> Unit,
    onOpenOllamaModal: () -> Unit,
    onOpenFreeModelModal: () -> Unit,
    onOpenBackupModal: () -> Unit,
    onCycleMode: () -> Unit,
) {
    val isOllama = state.activeProvider == AiProvider.OLLAMA
    val isFreeModel = state.activeProvider == AiProvider.FREEMODEL
    val statusReady = when {
        isOllama -> state.ollamaConfig.isConfigured
        isFreeModel -> state.freeModelConfig.isConfigured
        else -> state.apiKeys.isNotEmpty()
    }
    val statusText = when {
        isOllama -> if (state.ollamaConfig.isConfigured) "ollama" else "ollama!"
        isFreeModel -> if (state.freeModelConfig.isConfigured) "freemodel" else "fm key!"
        else -> when {
            state.apiKeys.isEmpty() -> "no key"
            state.apiKeys.size == 1 -> "key ready"
            else -> "${state.apiKeys.size} keys"
        }
    }
    val cdKey = when {
        isOllama -> stringResource(R.string.cd_ollama_setup)
        isFreeModel -> stringResource(R.string.cd_freemodel_setup)
        else -> stringResource(R.string.cd_api_key_status)
    }
    val cdTools = stringResource(R.string.cd_toggle_tools)
    val cdAccount = stringResource(R.string.cd_account_backup)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
    ) {
        val isCompact = maxWidth < 560.dp
        val modePillContent: @Composable () -> Unit = {
            ModePill(
                mode = state.permissionMode,
                onClick = onCycleMode,
                modifier = Modifier.testTag("header_mode_pill"),
            )
        }
        val keyPillContent: @Composable () -> Unit = {
            Surface(
                onClick = when {
                    isOllama -> onOpenOllamaModal
                    isFreeModel -> onOpenFreeModelModal
                    else -> onOpenKeyModal
                },
                shape = RoundedCornerShape(999.dp),
                color = OcBg,
                border = BorderStroke(
                    1.dp,
                    if (statusReady) OcOk.copy(alpha = 0.5f) else OcAccent.copy(alpha = 0.7f),
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("key_status_pill")
                    .semantics { contentDescription = cdKey },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = if (statusReady) OcOk else OcAccent,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = statusText,
                        color = if (statusReady) OcOk else OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
        val loginPillContent: @Composable () -> Unit = {
            ToolPillButton(
                label = if (isSignedIn) (userBadgeLabel ?: "synced") else "login",
                active = isSignedIn,
                onClick = onOpenBackupModal,
                modifier = Modifier
                    .testTag("account_backup_pill")
                    .semantics { contentDescription = cdAccount },
            )
        }
        val toolsPillContent: @Composable () -> Unit = {
            ToolPillButton(
                label = "${if (state.toolsExpanded) "▾" else "▸"} tools",
                active = state.toolsExpanded,
                onClick = onToggleTools,
                modifier = Modifier
                    .testTag("tools_toggle_button")
                    .semantics { contentDescription = cdTools },
            )
        }

        if (isCompact) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "✻ Open Code",
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    loginPillContent()
                    toolsPillContent()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    modePillContent()
                    keyPillContent()
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "✻ Open Code",
                    color = OcAccent,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.weight(1f))
                modePillContent()
                keyPillContent()
                loginPillContent()
                toolsPillContent()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolboxPanel(
    state: MainUiState,
    isSignedIn: Boolean,
    onSelectModel: (String) -> Unit,
    onCustomModelChange: (String) -> Unit,
    onOpenKeyModal: () -> Unit,
    onOpenOllamaModal: () -> Unit,
    onOpenFreeModelModal: () -> Unit,
    onOpenBackupModal: () -> Unit,
    onOpenFolderModal: () -> Unit,
    onUnlinkFolder: () -> Unit,
    onOpenAgentModal: () -> Unit,
    onToggleConfirmWrites: (Boolean) -> Unit,
    onOpenHistoryModal: () -> Unit,
    onOpenTerminalModal: () -> Unit,
    onNewChat: () -> Unit,
    onOpenBrainModal: () -> Unit,
    onOpenGitHubModal: () -> Unit,
    onOpenHackOverlay: () -> Unit,
    onAdjustFontSize: (Float) -> Unit,
    onRunCommand: (String) -> Unit,
    onOpenMemoryModal: () -> Unit,
    onCycleMode: () -> Unit,
) {
    AnimatedVisibility(visible = state.toolsExpanded) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            shape = RoundedCornerShape(12.dp),
            color = OcSurface,
            border = BorderStroke(1.dp, OcLine),
        ) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Model group
                ToolGroup(label = "MODEL") {
                    ModelDropdown(
                        selectedModel = state.selectedModel,
                        onSelect = onSelectModel,
                    )
                    if (state.selectedModel == "custom") {
                        Box(
                            modifier = Modifier
                                .widthIn(min = 160.dp, max = 230.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(OcBg)
                                .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            BasicTextField(
                                value = state.customModel,
                                onValueChange = onCustomModelChange,
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = OcInk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 12.sp,
                                ),
                                cursorBrush = SolidColor(OcAccent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("custom_model_input"),
                                decorationBox = { inner ->
                                    if (state.customModel.isEmpty()) {
                                        Text(
                                            text = "provider/model:free",
                                            color = OcDim,
                                            fontFamily = JetBrainsMonoFamily,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    inner()
                                },
                            )
                        }
                    }
                }

                // Project group
                ToolGroup(label = "PROJECT") {
                    ToolPillButton(
                        label = if (state.folderConnected) "/folder · ${state.folderName}" else "/folder",
                        active = state.folderConnected,
                        onClick = onOpenFolderModal,
                        modifier = Modifier.testTag("folder_button"),
                    )
                    if (state.folderConnected) {
                        ToolPillButton(
                            label = "/unlink",
                            active = false,
                            onClick = onUnlinkFolder,
                            modifier = Modifier.testTag("unlink_button"),
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                                .clickable { onToggleConfirmWrites(!state.confirmWrites) }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = state.confirmWrites,
                                onCheckedChange = onToggleConfirmWrites,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = OcAccent,
                                    uncheckedColor = OcMuted,
                                    checkmarkColor = OcBg,
                                ),
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "confirm writes",
                                color = OcMuted,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    ToolPillButton(
                        label = if (state.agentConfig.connected) "/agent · ${state.agentConfig.projectName}" else "/agent",
                        active = state.agentConfig.connected,
                        onClick = onOpenAgentModal,
                        modifier = Modifier.testTag("agent_button"),
                    )
                }

                // Session group
                ToolGroup(label = "SESSION") {
                    ToolPillButton(
                        label = "/key",
                        active = state.apiKeys.isNotEmpty(),
                        onClick = onOpenKeyModal,
                        modifier = Modifier.testTag("key_tool_button"),
                    )
                    ToolPillButton(
                        label = if (state.activeProvider == AiProvider.OLLAMA) "/ollama ✓" else "/ollama",
                        active = state.activeProvider == AiProvider.OLLAMA,
                        onClick = onOpenOllamaModal,
                        modifier = Modifier.testTag("ollama_tool_button"),
                    )
                    ToolPillButton(
                        label = if (state.activeProvider == AiProvider.FREEMODEL) "/freemodel ✓" else "/freemodel",
                        active = state.activeProvider == AiProvider.FREEMODEL,
                        onClick = onOpenFreeModelModal,
                        modifier = Modifier.testTag("freemodel_tool_button"),
                    )
                    ToolPillButton(
                        label = "/history",
                        active = false,
                        onClick = onOpenHistoryModal,
                        modifier = Modifier.testTag("history_button"),
                    )
                    ToolPillButton(
                        label = "/term",
                        active = false,
                        onClick = onOpenTerminalModal,
                        modifier = Modifier.testTag("term_button"),
                    )
                    ToolPillButton(
                        label = "/clear",
                        active = false,
                        onClick = onNewChat,
                        modifier = Modifier.testTag("clear_button"),
                    )
                    ToolPillButton(
                        label = "/brain",
                        active = state.brainConfig.isConfigured,
                        onClick = onOpenBrainModal,
                        modifier = Modifier.testTag("brain_button"),
                    )
                    ToolPillButton(
                        label = "/github",
                        active = state.githubConfig.isConfigured,
                        onClick = onOpenGitHubModal,
                        modifier = Modifier.testTag("github_button"),
                    )
                    ToolPillButton(
                        label = if (isSignedIn) "/backup ✓" else "/backup",
                        active = isSignedIn,
                        onClick = onOpenBackupModal,
                        modifier = Modifier.testTag("backup_tool_button"),
                    )
                    ToolPillButton(
                        label = "/hack",
                        active = false,
                        onClick = onOpenHackOverlay,
                        modifier = Modifier.testTag("hack_button"),
                    )
                }

                // Claude Code workflow commands group
                ToolGroup(label = "CLAUDE WORKFLOW") {
                    ToolPillButton(
                        label = "/mode · ${state.permissionMode.label}",
                        active = state.permissionMode != com.example.data.model.PermissionMode.DEFAULT,
                        onClick = onCycleMode,
                        modifier = Modifier.testTag("toolbox_mode_button"),
                    )
                    ToolPillButton(
                        label = if (state.changedFileCount > 0) "/diff (${state.changedFileCount})" else "/diff",
                        active = state.changedFileCount > 0,
                        onClick = { onRunCommand("/diff") },
                        modifier = Modifier.testTag("diff_button"),
                    )
                    ToolPillButton(
                        label = "/compact",
                        active = false,
                        onClick = { onRunCommand("/compact") },
                        modifier = Modifier.testTag("compact_button"),
                    )
                    ToolPillButton(
                        label = "/init",
                        active = false,
                        onClick = { onRunCommand("/init") },
                        modifier = Modifier.testTag("init_button"),
                    )
                    ToolPillButton(
                        label = if (state.claudeMdPresent) "/memory ✓" else "/memory",
                        active = state.claudeMdPresent,
                        onClick = onOpenMemoryModal,
                        modifier = Modifier.testTag("memory_button"),
                    )
                    ToolPillButton(
                        label = "/context",
                        active = false,
                        onClick = { onRunCommand("/context") },
                        modifier = Modifier.testTag("context_button"),
                    )
                    ToolPillButton(
                        label = "/status",
                        active = false,
                        onClick = { onRunCommand("/status") },
                        modifier = Modifier.testTag("status_button"),
                    )
                    ToolPillButton(
                        label = "/export",
                        active = false,
                        onClick = { onRunCommand("/export") },
                        modifier = Modifier.testTag("export_button"),
                    )
                }

                // Text size group
                ToolGroup(label = "TEXT SIZE") {
                    ToolPillButton(
                        label = "A−",
                        active = false,
                        onClick = { onAdjustFontSize(-2f) },
                        modifier = Modifier.testTag("font_down_button"),
                    )
                    ToolPillButton(
                        label = "A+",
                        active = false,
                        onClick = { onAdjustFontSize(2f) },
                        modifier = Modifier.testTag("font_up_button"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolGroup(
    label: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            color = OcDim,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 10.sp,
            letterSpacing = 1.4.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            content()
        }
    }
}

@Composable
fun ToolPillButton(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (active) OcAccent.copy(alpha = 0.16f) else OcBg,
        border = BorderStroke(1.dp, if (active) OcAccent else OcLine),
        modifier = modifier.minimumInteractiveComponentSize(),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (active) OcAccent else OcInk,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun ModelDropdown(
    selectedModel: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = ModelPreset.entries.firstOrNull { it.id == selectedModel }?.label ?: selectedModel

    Box {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(8.dp),
            color = OcBg,
            border = BorderStroke(1.dp, OcLine),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("model_dropdown"),
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = currentLabel,
                    color = OcInk,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                )
                Icon(
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = null,
                    tint = OcMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(OcSurface),
        ) {
            ModelPreset.entries.forEach { preset ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = preset.label,
                            color = if (preset.id == selectedModel) OcAccent else OcInk,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(preset.id)
                    },
                )
            }
        }
    }
}

@Composable
fun WelcomeEmptyState(
    state: MainUiState,
    onOpenKeyModal: () -> Unit,
    onOpenOllamaModal: () -> Unit,
    onOpenFreeModelModal: () -> Unit,
    onOpenBackupModal: () -> Unit,
    onOpenFolderModal: () -> Unit,
    onAttachFiles: () -> Unit,
    onRunHelp: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = OcBg,
            border = BorderStroke(1.dp, OcAccent),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = OcAccent)) { append("✻ ") }
                        append("Welcome to ")
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Open Code") }
                        append(" ")
                        withStyle(SpanStyle(color = OcMuted, fontSize = (state.fontSizeSp * 0.85f).sp)) {
                            append("v${com.example.BuildConfig.VERSION_NAME}")
                        }
                    },
                    color = OcInk,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = (state.fontSizeSp + 1f).sp,
                )
                Text(
                    text = "/help for commands, /key to paste your OpenRouter key",
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontStyle = FontStyle.Italic,
                    fontSize = (state.fontSizeSp * 0.88f).sp,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = buildAnnotatedString {
                        val welcomeKeyOk = when (state.activeProvider) {
                            AiProvider.OLLAMA -> state.ollamaConfig.isConfigured
                            AiProvider.FREEMODEL -> state.freeModelConfig.isConfigured
                            AiProvider.OPENROUTER -> state.apiKeys.isNotEmpty()
                        }
                        val welcomeKeyLabel = when (state.activeProvider) {
                            AiProvider.OLLAMA -> if (state.ollamaConfig.isConfigured) "ollama configured" else "not set (open /ollama)"
                            AiProvider.FREEMODEL -> if (state.freeModelConfig.isConfigured) "fm_ key ready" else "not set (open /freemodel)"
                            AiProvider.OPENROUTER -> if (state.apiKeys.isEmpty()) "not set (tap below to paste)"
                            else "${state.apiKeys.size} key${if (state.apiKeys.size > 1) "s" else ""} ready"
                        }
                        withStyle(SpanStyle(color = OcMuted)) { append("api key: ") }
                        withStyle(
                            SpanStyle(
                                color = if (welcomeKeyOk) OcOk else OcAccent,
                                fontWeight = FontWeight.Bold,
                            )
                        ) {
                            append(welcomeKeyLabel)
                        }
                        append("\n")
                        withStyle(SpanStyle(color = OcMuted)) { append("provider:") }
                        withStyle(SpanStyle(color = OcInk)) { append(" ${state.activeProvider.label}") }
                        append("\n")
                        withStyle(SpanStyle(color = OcMuted)) { append("model:   ") }
                        withStyle(SpanStyle(color = OcInk)) { append(state.activeModelId) }
                        append("\n")
                        withStyle(SpanStyle(color = OcMuted)) { append("cwd:     ") }
                        withStyle(SpanStyle(color = OcInk)) { append(state.folderName) }
                        append("\n")
                        withStyle(SpanStyle(color = OcMuted)) { append("mode:    ") }
                        withStyle(SpanStyle(color = OcInk)) { append(state.permissionMode.label) }
                        append(if (state.claudeMdPresent) " · CLAUDE.md loaded" else "")
                        append("\n")
                        withStyle(SpanStyle(color = OcMuted)) { append("fallback:") }
                        withStyle(SpanStyle(color = OcInk)) {
                            append(
                                if (state.brainConfig.isConfigured) {
                                    " custom brain (${state.brainConfig.model}), then offline brain"
                                } else {
                                    " offline brain"
                                }
                            )
                        }
                    },
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = (state.fontSizeSp * 0.86f).sp,
                    lineHeight = (state.fontSizeSp * 1.45f).sp,
                )

                val showPrimaryKeyCta = when (state.activeProvider) {
                    AiProvider.OLLAMA -> !state.ollamaConfig.isConfigured
                    AiProvider.FREEMODEL -> !state.freeModelConfig.isConfigured
                    AiProvider.OPENROUTER -> state.apiKeys.isEmpty()
                }
                if (showPrimaryKeyCta) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        onClick = when (state.activeProvider) {
                            AiProvider.OLLAMA -> onOpenOllamaModal
                            AiProvider.FREEMODEL -> onOpenFreeModelModal
                            AiProvider.OPENROUTER -> onOpenKeyModal
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = OcAccent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("welcome_paste_key_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Key,
                                contentDescription = null,
                                tint = OcBg,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = when (state.activeProvider) {
                                    AiProvider.OLLAMA -> "Configure Ollama"
                                    AiProvider.FREEMODEL -> "Paste FreeModel.in API Key"
                                    AiProvider.OPENROUTER -> "Paste OpenRouter API Key"
                                },
                                color = OcBg,
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.padding(start = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Tips for getting started:",
                color = OcMuted,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (state.fontSizeSp * 0.9f).sp,
            )
            TipRow(
                prefix = "1. Tap ",
                action = "/key",
                suffix = " to paste your OpenRouter API key (supports multi-key rotation)",
                fontSizeSp = state.fontSizeSp,
                onClick = onOpenKeyModal,
            )
            TipRow(
                prefix = "2. Run ",
                action = "/folder",
                suffix = " so I can read and write files in a workspace",
                fontSizeSp = state.fontSizeSp,
                onClick = onOpenFolderModal,
            )
            TipRow(
                prefix = "3. Tap ",
                action = "attach",
                suffix = " to include code, text, or images in your prompt",
                fontSizeSp = state.fontSizeSp,
                onClick = onAttachFiles,
            )
            TipRow(
                prefix = "4. Run ",
                action = "/ollama",
                suffix = " to use Ollama Cloud or a custom server (or 'pkg install ollama' in /term)",
                fontSizeSp = state.fontSizeSp,
                onClick = onOpenOllamaModal,
            )
            TipRow(
                prefix = "5. Run ",
                action = "/freemodel",
                suffix = " to paste your FreeModel.in API key (fm_...)",
                fontSizeSp = state.fontSizeSp,
                onClick = onOpenFreeModelModal,
            )
            TipRow(
                prefix = "6. Run ",
                action = "/backup",
                suffix = " to sign in with Google or export/import all data (.json)",
                fontSizeSp = state.fontSizeSp,
                onClick = onOpenBackupModal,
            )
            TipRow(
                prefix = "7. Run ",
                action = "/help",
                suffix = " to see all slash commands",
                fontSizeSp = state.fontSizeSp,
                onClick = onRunHelp,
            )
        }
    }
}

@Composable
private fun TipRow(
    prefix: String,
    action: String,
    suffix: String,
    fontSizeSp: Float,
    onClick: () -> Unit,
) {
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = OcMuted)) { append(prefix) }
            withStyle(SpanStyle(color = OcAccent, fontWeight = FontWeight.Bold)) { append(action) }
            withStyle(SpanStyle(color = OcMuted)) { append(suffix) }
        },
        fontFamily = JetBrainsMonoFamily,
        fontSize = (fontSizeSp * 0.88f).sp,
        lineHeight = (fontSizeSp * 1.45f).sp,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    )
}

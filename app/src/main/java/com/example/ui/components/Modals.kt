package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.ApiKeyEntry
import com.example.data.model.BrainConfig
import com.example.data.model.ChatHistorySummary
import com.example.data.model.GitHubConfig
import com.example.data.model.KeyHealthStatus
import com.example.data.model.TerminalLine
import com.example.data.model.TerminalLineKind
import com.example.ui.MainUiState
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcError
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurface
import com.example.ui.theme.OcSurfaceDeep
import com.example.ui.theme.OcWarn
import kotlinx.coroutines.delay

@Composable
private fun OcModalContainer(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 640.dp),
            shape = RoundedCornerShape(10.dp),
            color = OcSurface,
            border = BorderStroke(1.dp, OcLine),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            color = OcDim,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                        )
                    }
                }
                content()
            }
        }
    }
}

@Composable
private fun ocFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = OcInk,
    unfocusedTextColor = OcInk,
    focusedContainerColor = OcBg,
    unfocusedContainerColor = OcBg,
    focusedBorderColor = OcAccent,
    unfocusedBorderColor = OcLine,
    cursorColor = OcAccent,
    focusedPlaceholderColor = OcDim,
    unfocusedPlaceholderColor = OcDim,
)

@Composable
fun ApiKeyModal(
    existingEntries: List<ApiKeyEntry>,
    freeModelsOnly: Boolean,
    onSave: (List<String>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val editableKeys = remember(existingEntries) {
        mutableStateListOf<String>().apply {
            if (existingEntries.isEmpty()) add("") else existingEntries.forEach { add(it.key) }
        }
    }
    var freeOnly by remember(freeModelsOnly) { mutableStateOf(freeModelsOnly) }
    var revealedIndex by remember { mutableStateOf<Int?>(null) }

    OcModalContainer(
        title = "[ OPENROUTER API KEYS ]",
        subtitle = "${editableKeys.count { it.isNotBlank() }}/15",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Paste your OpenRouter API key (sk-or-v1-…) below. Keys are encrypted via Android Keystore (AES-256-GCM) and stored locally on your device. Add multiple keys for automatic round-robin rotation on 429/402.",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            editableKeys.forEachIndexed { idx, value ->
                val health = existingEntries.firstOrNull { it.key == value.trim() }?.status ?: KeyHealthStatus.READY
                val badgeColor = when (health) {
                    KeyHealthStatus.ACTIVE -> OcAccent
                    KeyHealthStatus.READY -> OcMuted
                    KeyHealthStatus.RATE_LIMITED, KeyHealthStatus.OUT_OF_CREDITS -> OcWarn
                    KeyHealthStatus.INVALID -> OcError
                }
                val isRevealed = revealedIndex == idx
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${idx + 1}.",
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                    OutlinedTextField(
                        value = value,
                        onValueChange = { editableKeys[idx] = it },
                        placeholder = { Text("sk-or-v1-...", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = if (isRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                        textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                        colors = ocFieldColors(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("api_key_input_$idx"),
                        trailingIcon = {
                            Row {
                                IconButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                                        if (clip.isNotEmpty()) editableKeys[idx] = clip
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentPaste,
                                        contentDescription = "Paste from clipboard",
                                        tint = OcMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { revealedIndex = if (isRevealed) null else idx },
                                ) {
                                    Icon(
                                        imageVector = if (isRevealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = stringResource(R.string.cd_toggle_key_visibility),
                                        tint = OcMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        },
                    )
                    if (value.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .border(1.dp, badgeColor, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = health.badge,
                                color = badgeColor,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (editableKeys.size > 1) {
                        IconButton(
                            onClick = { editableKeys.removeAt(idx) },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.cd_remove_key),
                                tint = OcMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        if (editableKeys.size < 15) {
            OutlinedButton(
                onClick = { editableKeys.add("") },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("+ Add another key", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { freeOnly = !freeOnly }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = freeOnly,
                onCheckedChange = { freeOnly = it },
                colors = CheckboxDefaults.colors(
                    checkedColor = OcAccent,
                    uncheckedColor = OcMuted,
                    checkmarkColor = OcBg,
                ),
            )
            Text(
                text = "Block paid models (allow only openrouter/free & :free)",
                color = OcMuted,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 12.sp,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    onSave(editableKeys.toList(), freeOnly)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("save_api_keys_button"),
            ) {
                Text("SAVE", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily)
            }
        }
    }
}

@Composable
fun FolderChoiceModal(
    folderConnected: Boolean,
    folderName: String,
    folderPreview: String,
    onRefreshPreview: () -> Unit,
    onPickExternalFolder: () -> Unit,
    onUseBuiltInWorkspace: () -> Unit,
    onUnlink: () -> Unit,
    onDismiss: () -> Unit,
) {
    OcModalContainer(
        title = "[ GOOGLE FILES / PROJECT FOLDER ]",
        subtitle = if (folderConnected) folderName else "unlinked",
        onDismiss = onDismiss,
    ) {
        Text(
            text = if (folderConnected) {
                "Connected to \"$folderName\". The AI can create directories and write code files directly into this folder (and /term syncs with it automatically)."
            } else {
                "Grant access to a folder in your Google Files / device storage so the AI can create directories, write code files, and run them in /term."
            },
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        if (folderConnected) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 70.dp, max = 160.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(OcSurfaceDeep)
                    .border(1.dp, OcLine, RoundedCornerShape(6.dp))
                    .padding(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "FILES IN $folderName",
                        color = OcDim,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "REFRESH",
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable(onClick = onRefreshPreview)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            text = folderPreview.ifBlank { "(empty folder)" },
                            color = OcInk,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onPickExternalFolder,
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pick_device_folder_button"),
            ) {
                Text("PICK GOOGLE FILES / DEVICE FOLDER", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onUseBuiltInWorkspace,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("use_builtin_workspace_button"),
            ) {
                Text("USE BUILT-IN APP WORKSPACE", color = OcInk, fontFamily = JetBrainsMonoFamily)
            }
            if (folderConnected) {
                OutlinedButton(
                    onClick = {
                        onUnlink()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("UNLINK FOLDER", color = OcError, fontFamily = JetBrainsMonoFamily)
                }
            }
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("CLOSE", color = OcMuted, fontFamily = JetBrainsMonoFamily)
            }
        }
    }
}

@Composable
fun HistoryModal(
    query: String,
    items: List<ChatHistorySummary>,
    totalCount: Int,
    currentChatId: String?,
    onQueryChange: (String) -> Unit,
    onSelectChat: (String) -> Unit,
    onDeleteChat: (String) -> Unit,
    onDeleteAll: () -> Unit,
    onOpenBackupModal: () -> Unit,
    onDismiss: () -> Unit,
) {
    var armedDeleteAll by remember { mutableStateOf(false) }
    val words = remember(query) { query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() } }

    LaunchedEffect(armedDeleteAll) {
        if (armedDeleteAll) {
            delay(3000)
            armedDeleteAll = false
        }
    }

    val countLabel = if (words.isNotEmpty()) "${items.size} of $totalCount" else "$totalCount saved"

    OcModalContainer(
        title = "[ CHAT HISTORY ]",
        subtitle = countLabel,
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Search your chats…", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp),
            colors = ocFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("history_search_input"),
        )

        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 18.dp),
            ) {
                Text(
                    text = if (totalCount > 0) {
                        "No chats match your search."
                    } else {
                        "No saved chats yet. Chats are saved locally in SQLite automatically."
                    },
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    val isCurrent = item.id == currentChatId
                    Surface(
                        onClick = { onSelectChat(item.id) },
                        shape = RoundedCornerShape(8.dp),
                        color = OcBg,
                        border = BorderStroke(1.dp, if (isCurrent) OcAccent else OcLine),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = highlightMatches(item.title, words),
                                    color = OcInk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val relTime = DateUtils.getRelativeTimeSpanString(
                                    item.ts,
                                    System.currentTimeMillis(),
                                    DateUtils.MINUTE_IN_MILLIS,
                                ).toString()
                                Text(
                                    text = "$relTime · ${item.userCount} ${if (item.userCount == 1) "message" else "messages"}${if (isCurrent) " · current" else ""}",
                                    color = OcDim,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 11.sp,
                                )
                                if (item.snippet.isNotEmpty()) {
                                    Text(
                                        text = highlightMatches(item.snippet, words),
                                        color = OcMuted,
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 12.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 3.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onDeleteChat(item.id) },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.cd_delete_chat),
                                    tint = OcMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onOpenBackupModal()
                },
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("history_backup_button"),
            ) {
                Text("Sync / Import", color = OcAccent, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = {
                    if (!armedDeleteAll) armedDeleteAll = true
                    else {
                        armedDeleteAll = false
                        onDeleteAll()
                    }
                },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = if (armedDeleteAll) "Tap again" else "Delete all",
                    color = if (armedDeleteAll) OcError else OcInk,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                )
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("Close", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }
    }
}

private fun highlightMatches(text: String, words: List<String>): AnnotatedString {
    if (words.isEmpty()) return AnnotatedString(text)
    val pattern = words.joinToString("|") { Regex.escape(it) }
    val regex = Regex("($pattern)", RegexOption.IGNORE_CASE)
    return buildAnnotatedString {
        var idx = 0
        for (m in regex.findAll(text)) {
            if (m.range.first > idx) append(text.substring(idx, m.range.first))
            withStyle(SpanStyle(background = OcAccent.copy(alpha = 0.35f), color = OcInk)) {
                append(m.value)
            }
            idx = m.range.last + 1
        }
        if (idx < text.length) append(text.substring(idx))
    }
}

@Composable
fun SandboxTerminalModal(
    lines: List<TerminalLine>,
    busy: Boolean,
    onRunCommand: (String) -> Unit,
    onResetFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var cmdInput by remember { mutableStateOf("") }
    var copiedOutput by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val followBottomConnection = rememberFollowBottomConnection(
        listState = listState,
        resetKey = lines.lastOrNull { it.kind == TerminalLineKind.COMMAND }?.id,
        active = lines.isNotEmpty(),
    )

    LaunchedEffect(copiedOutput) {
        if (copiedOutput) {
            delay(1500)
            copiedOutput = false
        }
    }

    OcModalContainer(
        title = "[ SANDBOX TERMINAL ]",
        subtitle = "pkg · python · java/sdk · ollama",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "On-device sandbox with built-in pkg manager (API keys are never exposed). Install python, nodejs/npm, curl, sqlite3, jq, ollama, or java + kotlin + android-sdk (project scaffold, XML/syntax validator & APK builds via /agent or GitHub Actions).",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp, max = 280.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(OcSurfaceDeep)
                .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                .padding(10.dp),
        ) {
            SelectionContainer {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.nestedScroll(followBottomConnection),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(lines, key = { it.id }) { line ->
                        val color = when (line.kind) {
                            TerminalLineKind.COMMAND -> OcAccent
                            TerminalLineKind.NORMAL -> OcInk
                            TerminalLineKind.META -> OcMuted
                            TerminalLineKind.ERROR -> OcError
                        }
                        Text(
                            text = line.text,
                            color = color,
                            fontFamily = JetBrainsMonoFamily,
                            fontWeight = if (line.kind == TerminalLineKind.COMMAND) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 12.sp,
                        )
                    }
                    bottomScrollAnchor(key = "terminal_bottom_anchor")
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val quickCmds = listOf(
                "pkg list",
                "pkg install java kotlin android-sdk",
                "android init DemoApp com.example.demo --kotlin",
                "android check DemoApp",
                "android ci DemoApp",
                "apkbuild",
                "sdkmanager --list",
                "pkg install ollama",
                "ollama list",
                "pkg install python",
                "pkg install nodejs",
                "pkg install all",
                "ls -la",
            )
            quickCmds.forEach { qc ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(OcBg)
                        .border(1.dp, OcLine, RoundedCornerShape(5.dp))
                        .clickable(enabled = !busy) { onRunCommand(qc) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = qc,
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                placeholder = { Text("e.g. pkg install python && python3 --version", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
                singleLine = true,
                textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                colors = ocFieldColors(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_command_input"),
            )
            Button(
                onClick = {
                    val toRun = cmdInput.trim()
                    if (toRun.isNotEmpty() && !busy) {
                        cmdInput = ""
                        onRunCommand(toRun)
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("terminal_run_button"),
            ) {
                Text(if (busy) "…" else "RUN", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onResetFolder, shape = RoundedCornerShape(6.dp)) {
                    Text("NEW FOLDER", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                }
                OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                    Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                }
            }
            IconButton(
                onClick = {
                    val allText = lines.joinToString("\n") { it.text }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("terminal", allText))
                    copiedOutput = true
                },
                modifier = Modifier.testTag("copy_terminal_button"),
            ) {
                Icon(
                    imageVector = if (copiedOutput) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_terminal),
                    tint = if (copiedOutput) OcOk else OcMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun LocalAgentModal(
    state: MainUiState,
    onConnect: (String, String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember(state.agentConfig.url) { mutableStateOf(state.agentConfig.url) }
    var token by remember { mutableStateOf(state.agentConfig.token) }

    OcModalContainer(
        title = "[ LOCAL AGENT ]",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Connect to local-agent/agent.py running on your computer. Use http://10.0.2.2:8765 on Android Emulator or your PC LAN IP on a phone. You approve every command.",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            placeholder = { Text("http://10.0.2.2:8765", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            placeholder = { Text("Token printed by agent.py", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.agentStatusMessage.isNotEmpty()) {
            Text(
                text = state.agentStatusMessage,
                color = if (state.agentStatusIsError) OcError else OcMuted,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 12.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onConnect(url, token) },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("CONNECT", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = onDisconnect, shape = RoundedCornerShape(6.dp)) {
                Text("DISCONNECT", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun CustomBrainModal(
    config: BrainConfig,
    onSave: (BrainConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember(config) { mutableStateOf(config.url) }
    var model by remember(config) { mutableStateOf(config.model) }
    var apiKey by remember(config) { mutableStateOf(config.apiKey) }
    var msg by remember { mutableStateOf("") }

    OcModalContainer(
        title = "[ CUSTOM BRAIN ]",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Used only when OpenRouter fails. Point it at any OpenAI-compatible endpoint such as local Ollama (http://10.0.2.2:11434/v1 on emulator). If empty or unreachable, the offline brain answers.",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            placeholder = { Text("Endpoint, e.g. http://10.0.2.2:11434/v1", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = model,
            onValueChange = { model = it },
            placeholder = { Text("Model, e.g. llama3.2", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            placeholder = { Text("API key (optional)", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        if (msg.isNotEmpty()) {
            Text(text = msg, color = OcMuted, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val u = url.trim()
                    val m = model.trim()
                    if (u.isNotEmpty() && ((!u.startsWith("http://") && !u.startsWith("https://")) || m.isEmpty())) {
                        msg = "Enter an http(s) endpoint and a model name, or clear both."
                    } else {
                        onSave(BrainConfig(u, m, apiKey.trim()))
                        msg = "Saved. The offline brain is always the last fallback."
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("SAVE", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = {
                    url = ""; model = ""; apiKey = ""
                    onSave(BrainConfig())
                    msg = "Cleared."
                },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("CLEAR", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun GitHubModal(
    config: GitHubConfig,
    onSave: (GitHubConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var token by remember(config) { mutableStateOf(config.token) }
    var allowed by remember(config) { mutableStateOf(config.allowedRepos) }
    var msg by remember { mutableStateOf("") }

    OcModalContainer(
        title = "[ GITHUB (READ-ONLY) ]",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Optional read-only GitHub Personal Access Token. Enables github_list_repos, search_code, get_file, list_issues, get_issue, and list_commits.",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            placeholder = { Text("GitHub PAT (github_pat_...)", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = allowed,
            onValueChange = { allowed = it },
            placeholder = { Text("Allowed repos: owner/repo, owner/* (optional)", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
            colors = ocFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        if (msg.isNotEmpty()) {
            Text(text = msg, color = OcMuted, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    onSave(GitHubConfig(token.trim(), allowed.trim()))
                    msg = "Saved."
                },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("SAVE", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = {
                    token = ""; allowed = ""
                    onSave(GitHubConfig())
                    msg = "Cleared."
                },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text("CLEAR", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun MemoryModal(
    claudeMdContent: String,
    claudeMdPresent: Boolean,
    folderName: String,
    onSave: (String) -> Unit,
    onRunInit: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(claudeMdContent) {
        mutableStateOf(
            claudeMdContent.ifBlank {
                "# CLAUDE.md — $folderName\n\n## Project Guidelines\n- \n"
            }
        )
    }

    OcModalContainer(
        title = "[ CLAUDE.MD MEMORY ]",
        subtitle = if (claudeMdPresent) "loaded" else "new",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Instructions saved in CLAUDE.md inside your workspace are automatically injected into every prompt so the agent remembers architecture, style rules, and test commands.",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            minLines = 7,
            maxLines = 14,
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, lineHeight = 18.sp),
            colors = ocFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("memory_editor_input"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSave(draft) },
                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("memory_save_button"),
            ) {
                Text("SAVE", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onRunInit()
                },
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.testTag("memory_init_button"),
            ) {
                Text("AUTO /init", color = OcAccent, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(6.dp)) {
                Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            }
        }
    }
}


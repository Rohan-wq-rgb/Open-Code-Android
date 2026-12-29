package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.local.ChatDatabase
import com.example.data.local.ChatHistoryRepository
import com.example.data.local.SettingsDataStore
import com.example.data.model.AttachedFile
import com.example.data.remote.CloudBackupRepository
import com.example.domain.AttachmentManager
import com.example.domain.ClaudeCodeHelper
import com.example.ui.CloudMirrorEvent
import com.example.ui.CloudSyncStatus
import com.example.ui.CloudSyncViewModel
import com.example.ui.MainUiState
import com.example.ui.MainViewModel
import com.example.ui.UiEvent
import com.example.ui.WriteApprovalChoice
import com.example.data.model.AiProvider
import com.example.ui.auth.attemptAutoSignIn
import com.example.ui.auth.findActivity
import com.example.ui.auth.signOutWithCleanup
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.example.ui.components.AccountBackupModal
import com.example.ui.components.bottomScrollAnchor
import com.example.ui.components.rememberFollowBottomConnection
import com.example.ui.components.ApiKeyModal
import com.example.ui.components.CustomBrainModal
import com.example.ui.components.FileMentionMenu
import com.example.ui.components.FolderChoiceModal
import com.example.ui.components.GitHubModal
import com.example.ui.components.HackModeOverlay
import com.example.ui.components.HistoryModal
import com.example.ui.components.LiveTodoBanner
import com.example.ui.components.LocalAgentModal
import com.example.ui.components.MemoryModal
import com.example.ui.components.FreeModelModal
import com.example.ui.components.OllamaModal
import com.example.ui.components.OpenCodeHeader
import com.example.ui.components.SandboxTerminalModal
import com.example.ui.components.SlashCommandMenu
import com.example.ui.components.ToolboxPanel
import com.example.ui.components.TurnItem
import com.example.ui.components.WelcomeEmptyState
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcError
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcWarn
import com.example.ui.theme.OpenCodeTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OpenCodeTheme {
                AppRoot(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun AppRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val firebaseAuth = remember {
        runCatching { Firebase.auth }.getOrNull()
    }
    var currentUser by remember(firebaseAuth) {
        mutableStateOf(runCatching { firebaseAuth?.currentUser }.getOrNull())
    }
    val credentialManager = remember(context) {
        runCatching { CredentialManager.create(context.findActivity() ?: context) }.getOrNull()
    }

    val autoSignInJob = remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    if (firebaseAuth != null) {
        DisposableEffect(firebaseAuth) {
            val listener = FirebaseAuth.AuthStateListener { auth ->
                currentUser = runCatching { auth.currentUser }.getOrNull()
            }
            runCatching { firebaseAuth.addAuthStateListener(listener) }
            onDispose { runCatching { firebaseAuth.removeAuthStateListener(listener) } }
        }

        LaunchedEffect(firebaseAuth) {
            // Defer silent credential check until after first frame for fast, crash-safe cold start.
            delay(400L)
            if (currentUser == null) {
                autoSignInJob.value = attemptAutoSignIn(
                    context = context,
                    credentialManager = credentialManager,
                    onAuthSuccess = { currentUser = runCatching { firebaseAuth.currentUser }.getOrNull() },
                    onUnauthenticated = {},
                    scope = scope,
                )
            }
        }
    }

    val user = currentUser
    val firestoreInstance = remember(user?.uid) {
        if (user == null) null
        else runCatching {
            val databaseId = context.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(databaseId)
        }.getOrNull()
    }

    if (user != null && firestoreInstance != null) {
        val uid = user.uid
        // Key composition & CloudSyncViewModel by authenticated uid so switching accounts
        // disposes old Firestore listeners and starts a fresh scoped sync session.
        key(uid) {
            val cloudSyncVm: CloudSyncViewModel = viewModel(
                key = uid,
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY]) {
                            "APPLICATION_KEY missing from CreationExtras"
                        }
                        CloudSyncViewModel(
                            cloudRepo = CloudBackupRepository(firestoreInstance),
                            localHistoryRepo = ChatHistoryRepository(ChatDatabase.getInstance(app).chatDao()),
                            settingsStore = SettingsDataStore(app),
                            currentUserId = uid,
                            displayName = user.displayName.orEmpty(),
                            email = user.email.orEmpty(),
                        )
                    }
                },
            )

            LaunchedEffect(cloudSyncVm) {
                viewModel.cloudMirrorEvents.collect { evt ->
                    when (evt) {
                        is CloudMirrorEvent.ChatSaved -> cloudSyncVm.mirrorLocalChatSave(evt.chatId)
                        is CloudMirrorEvent.ChatDeleted -> cloudSyncVm.mirrorLocalChatDelete(evt.chatId)
                        CloudMirrorEvent.PreferencesUpdated -> cloudSyncVm.mirrorLocalPreferences()
                    }
                }
            }

            val cloudChatsState by cloudSyncVm.cloudChatsState.collectAsStateWithLifecycle()
            val syncStatus by cloudSyncVm.syncStatus.collectAsStateWithLifecycle()

            OpenCodeApp(
                viewModel = viewModel,
                currentUser = user,
                cloudChatsState = cloudChatsState,
                syncStatus = syncStatus,
                onAuthSuccess = { currentUser = runCatching { firebaseAuth?.currentUser }.getOrNull() },
                onSyncNow = cloudSyncVm::syncNow,
                onRestoreFromCloud = cloudSyncVm::restoreFromCloud,
                onSignOut = {
                    autoSignInJob.value?.cancel()
                    signOutWithCleanup(
                        credentialManager = credentialManager,
                        scope = scope,
                        onPreSignOutCleanup = { cloudSyncVm.prepareForSignOut() },
                        onSignOutComplete = { currentUser = runCatching { firebaseAuth?.currentUser }.getOrNull() },
                    )
                },
                onCancelAutoSignIn = { autoSignInJob.value?.cancel() },
            )
        }
    } else {
        OpenCodeApp(
            viewModel = viewModel,
            currentUser = user,
            cloudChatsState = null,
            syncStatus = CloudSyncStatus(
                lastSyncMessage = if (user != null && firestoreInstance == null) {
                    "Cloud database unavailable offline; local SQLite and JSON backups remain active."
                } else "",
                isError = user != null && firestoreInstance == null,
            ),
            onAuthSuccess = { currentUser = runCatching { firebaseAuth?.currentUser }.getOrNull() },
            onSyncNow = {},
            onRestoreFromCloud = {},
            onSignOut = {
                autoSignInJob.value?.cancel()
                if (user != null) {
                    signOutWithCleanup(
                        credentialManager = credentialManager,
                        scope = scope,
                        onPreSignOutCleanup = {},
                        onSignOutComplete = { currentUser = runCatching { firebaseAuth?.currentUser }.getOrNull() },
                    )
                }
            },
            onCancelAutoSignIn = { autoSignInJob.value?.cancel() },
        )
    }
}

@Composable
private fun OpenCodeApp(
    viewModel: MainViewModel,
    currentUser: FirebaseUser?,
    cloudChatsState: com.example.ui.CloudUiState<List<com.example.data.local.ChatEntity>>?,
    syncStatus: CloudSyncStatus,
    onAuthSuccess: () -> Unit,
    onSyncNow: () -> Unit,
    onRestoreFromCloud: () -> Unit,
    onSignOut: () -> Unit,
    onCancelAutoSignIn: () -> Unit = {},
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val historyItems by viewModel.historyItems.collectAsStateWithLifecycle()
    val historyTotal by viewModel.historyTotalCount.collectAsStateWithLifecycle()

    val isSignedIn = currentUser != null
    val userBadgeLabel = remember(currentUser) {
        val raw = currentUser?.displayName?.trim()?.split(" ")?.firstOrNull()
            ?: currentUser?.email?.substringBefore("@")
            ?: ""
        raw.take(10).ifBlank { "synced" }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        viewModel.addAttachments(uris)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        viewModel.onExternalFolderPicked(uri)
    }

    val exportBackupPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        viewModel.onBackupExportUriPicked(uri)
    }

    val importBackupPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        viewModel.onBackupImportUriPicked(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                UiEvent.LaunchFilePicker -> filePicker.launch(arrayOf("*/*"))
                UiEvent.LaunchFolderPicker -> folderPicker.launch(null)
                is UiEvent.LaunchBackupExport -> exportBackupPicker.launch(event.suggestedFilename)
                UiEvent.LaunchBackupImport -> importBackupPicker.launch(arrayOf("application/json", "*/*"))
                is UiEvent.CopyToClipboard -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(event.label, event.text))
                    Toast.makeText(context, event.feedback, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OcBg),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            containerColor = OcBg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 980.dp),
                ) {
                    OpenCodeHeader(
                        state = state,
                        isSignedIn = isSignedIn,
                        userBadgeLabel = userBadgeLabel,
                        onToggleTools = { viewModel.setToolsExpanded(!state.toolsExpanded) },
                        onOpenKeyModal = { viewModel.setShowKeyModal(true) },
                        onOpenOllamaModal = { viewModel.setShowOllamaModal(true) },
                        onOpenFreeModelModal = { viewModel.setShowFreeModelModal(true) },
                        onOpenBackupModal = { viewModel.setShowBackupModal(true) },
                        onCycleMode = viewModel::cyclePermissionMode,
                    )

                    ToolboxPanel(
                        state = state,
                        isSignedIn = isSignedIn,
                        onSelectModel = viewModel::selectModel,
                        onCustomModelChange = viewModel::setCustomModel,
                        onOpenKeyModal = { viewModel.setShowKeyModal(true) },
                        onOpenOllamaModal = { viewModel.setShowOllamaModal(true) },
                        onOpenFreeModelModal = { viewModel.setShowFreeModelModal(true) },
                        onOpenBackupModal = { viewModel.setShowBackupModal(true) },
                        onOpenFolderModal = { viewModel.setShowFolderModal(true) },
                        onUnlinkFolder = viewModel::unlinkFolder,
                        onOpenAgentModal = { viewModel.setShowAgentModal(true) },
                        onToggleConfirmWrites = viewModel::setConfirmWrites,
                        onOpenHistoryModal = { viewModel.setShowHistoryModal(true) },
                        onOpenTerminalModal = { viewModel.setShowTerminalModal(true) },
                        onNewChat = viewModel::newChat,
                        onOpenBrainModal = { viewModel.setShowBrainModal(true) },
                        onOpenGitHubModal = { viewModel.setShowGitHubModal(true) },
                        onOpenHackOverlay = { viewModel.setShowHackOverlay(true) },
                        onAdjustFontSize = viewModel::adjustFontSize,
                        onRunCommand = viewModel::sendInput,
                        onOpenMemoryModal = { viewModel.setShowMemoryModal(true) },
                        onCycleMode = viewModel::cyclePermissionMode,
                    )

                    ChatFeed(
                        state = state,
                        onOpenKeyModal = { viewModel.setShowKeyModal(true) },
                        onOpenOllamaModal = { viewModel.setShowOllamaModal(true) },
                        onOpenFreeModelModal = { viewModel.setShowFreeModelModal(true) },
                        onOpenBackupModal = { viewModel.setShowBackupModal(true) },
                        onOpenFolderModal = { viewModel.setShowFolderModal(true) },
                        onAttachFiles = viewModel::requestFilePicker,
                        onRunHelp = { viewModel.sendInput("/help") },
                        onToggleThinking = viewModel::toggleThinkingExpanded,
                        onResolveWriteApproval = viewModel::resolveWriteApproval,
                        onResolveCommandApproval = viewModel::resolveCommandApproval,
                        modifier = Modifier.weight(1f),
                    )

                    if (!state.errorBanner.isNullOrBlank()) {
                        ErrorBanner(
                            message = state.errorBanner!!,
                            fontSizeSp = state.fontSizeSp,
                            onDismiss = viewModel::dismissError,
                        )
                    }

                    ChatComposer(
                        state = state,
                        onAttach = viewModel::requestFilePicker,
                        onRemoveAttachment = viewModel::removeAttachment,
                        onSend = viewModel::sendInput,
                        onStop = viewModel::interruptGeneration,
                        onCycleMode = viewModel::cyclePermissionMode,
                    )
                }
            }
        }

        if (state.showKeyModal) {
            ApiKeyModal(
                existingEntries = state.apiKeys,
                freeModelsOnly = state.freeModelsOnly,
                onSave = viewModel::saveApiKeys,
                onDismiss = { viewModel.setShowKeyModal(false) },
            )
        }

        if (state.showOllamaModal) {
            OllamaModal(
                config = state.ollamaConfig,
                activeProvider = state.activeProvider,
                availableModels = state.ollamaModels,
                busy = state.ollamaBusy,
                statusMessage = state.ollamaStatusMessage,
                statusIsError = state.ollamaStatusIsError,
                onSaveConfig = viewModel::saveOllamaConfig,
                onTestListModels = viewModel::testOllamaConnection,
                onLaunchAsMain = viewModel::launchOllamaModel,
                onUseOpenRouter = { viewModel.switchProvider(AiProvider.OPENROUTER) },
                onDismiss = { viewModel.setShowOllamaModal(false) },
            )
        }

        if (state.showFreeModelModal) {
            FreeModelModal(
                config = state.freeModelConfig,
                activeProvider = state.activeProvider,
                availableModels = state.freeModelModels,
                busy = state.freeModelBusy,
                statusMessage = state.freeModelStatusMessage,
                statusIsError = state.freeModelStatusIsError,
                onSaveConfig = viewModel::saveFreeModelConfig,
                onTestListModels = viewModel::testFreeModelConnection,
                onLaunchAsMain = viewModel::launchFreeModel,
                onUseOpenRouter = { viewModel.switchProvider(AiProvider.OPENROUTER) },
                onDismiss = { viewModel.setShowFreeModelModal(false) },
            )
        }

        if (state.showBackupModal) {
            AccountBackupModal(
                currentUser = currentUser,
                localChatCount = historyTotal,
                cloudChatsState = cloudChatsState,
                syncStatus = syncStatus,
                backupFeedback = state.backupFeedback,
                backupFeedbackIsError = state.backupFeedbackIsError,
                onAuthSuccess = onAuthSuccess,
                onSyncNow = onSyncNow,
                onRestoreFromCloud = onRestoreFromCloud,
                onSignOut = onSignOut,
                onExportJsonBackup = viewModel::requestBackupExport,
                onImportJsonBackup = viewModel::requestBackupImport,
                onDismiss = { viewModel.setShowBackupModal(false) },
                onBeforeSignInLaunch = onCancelAutoSignIn,
            )
        }

        if (state.showFolderModal) {
            FolderChoiceModal(
                folderConnected = state.folderConnected,
                folderName = state.folderName,
                folderPreview = state.folderFilesPreview,
                onRefreshPreview = viewModel::refreshFolderPreview,
                onPickExternalFolder = viewModel::requestExternalFolderPicker,
                onUseBuiltInWorkspace = viewModel::useBuiltInWorkspace,
                onUnlink = viewModel::unlinkFolder,
                onDismiss = { viewModel.setShowFolderModal(false) },
            )
        }

        if (state.showHistoryModal) {
            HistoryModal(
                query = state.historyQuery,
                items = historyItems,
                totalCount = historyTotal,
                currentChatId = state.currentChatId,
                onQueryChange = viewModel::updateHistoryQuery,
                onSelectChat = viewModel::loadSavedChat,
                onDeleteChat = viewModel::deleteSavedChat,
                onDeleteAll = viewModel::deleteAllSavedChats,
                onOpenBackupModal = { viewModel.setShowBackupModal(true) },
                onDismiss = { viewModel.setShowHistoryModal(false) },
            )
        }

        if (state.showTerminalModal) {
            SandboxTerminalModal(
                lines = state.terminalLines,
                busy = state.terminalBusy,
                onRunCommand = viewModel::runTerminalCommand,
                onResetFolder = viewModel::resetTerminalSession,
                onDismiss = viewModel::closeTerminalModal,
            )
        }

        if (state.showAgentModal) {
            LocalAgentModal(
                state = state,
                onConnect = viewModel::connectAgent,
                onDisconnect = viewModel::disconnectAgent,
                onDismiss = { viewModel.setShowAgentModal(false) },
            )
        }

        if (state.showBrainModal) {
            CustomBrainModal(
                config = state.brainConfig,
                onSave = viewModel::saveBrainConfig,
                onDismiss = { viewModel.setShowBrainModal(false) },
            )
        }

        if (state.showGitHubModal) {
            GitHubModal(
                config = state.githubConfig,
                onSave = viewModel::saveGitHubConfig,
                onDismiss = { viewModel.setShowGitHubModal(false) },
            )
        }

        if (state.showHackOverlay) {
            HackModeOverlay(
                onExit = { viewModel.setShowHackOverlay(false) },
            )
        }

        if (state.showMemoryModal) {
            MemoryModal(
                claudeMdContent = state.claudeMdContent,
                claudeMdPresent = state.claudeMdPresent,
                folderName = state.folderName,
                onSave = viewModel::saveClaudeMemory,
                onRunInit = { viewModel.sendInput("/init") },
                onDismiss = { viewModel.setShowMemoryModal(false) },
            )
        }
    }
}

@Composable
private fun ChatFeed(
    state: MainUiState,
    onOpenKeyModal: () -> Unit,
    onOpenOllamaModal: () -> Unit,
    onOpenFreeModelModal: () -> Unit,
    onOpenBackupModal: () -> Unit,
    onOpenFolderModal: () -> Unit,
    onAttachFiles: () -> Unit,
    onRunHelp: () -> Unit,
    onToggleThinking: (String, String) -> Unit,
    onResolveWriteApproval: (String, WriteApprovalChoice) -> Unit,
    onResolveCommandApproval: (String, com.example.ui.CommandApprovalChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val lastTurnId = state.turns.lastOrNull()?.id
    val followBottomConnection = rememberFollowBottomConnection(
        listState = listState,
        resetKey = lastTurnId,
        active = state.turns.isNotEmpty(),
    )

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(followBottomConnection),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) {
        if (state.turns.isEmpty()) {
            item(key = "empty_welcome") {
                WelcomeEmptyState(
                    state = state,
                    onOpenKeyModal = onOpenKeyModal,
                    onOpenOllamaModal = onOpenOllamaModal,
                    onOpenFreeModelModal = onOpenFreeModelModal,
                    onOpenBackupModal = onOpenBackupModal,
                    onOpenFolderModal = onOpenFolderModal,
                    onAttachFiles = onAttachFiles,
                    onRunHelp = onRunHelp,
                )
            }
        } else {
            items(state.turns, key = { it.id }) { turn ->
                TurnItem(
                    turn = turn,
                    fontSizeSp = state.fontSizeSp,
                    onToggleThinking = { blockId -> onToggleThinking(turn.id, blockId) },
                    onResolveWriteApproval = onResolveWriteApproval,
                    onResolveCommandApproval = onResolveCommandApproval,
                )
            }
            bottomScrollAnchor()
        }
    }
}

@Composable
private fun ErrorBanner(
    message: String,
    fontSizeSp: Float,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .drawBehind {
                drawLine(
                    color = OcError,
                    start = Offset(0f, 0f),
                    end = Offset(0f, size.height),
                    strokeWidth = 2.dp.toPx(),
                )
            }
            .padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = message,
            color = OcError,
            fontFamily = JetBrainsMonoFamily,
            fontSize = (fontSizeSp * 0.85f).sp,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onDismiss) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(R.string.cd_close_dialog),
                tint = OcError,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ChatComposer(
    state: MainUiState,
    onAttach: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onCycleMode: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val cdAttach = stringResource(R.string.cd_attach_files)
    val cdSend = if (state.isStreaming) stringResource(R.string.cd_stop_generation) else stringResource(R.string.cd_send_message)
    val slashSuggestions = remember(draft, state.isStreaming) {
        if (state.isStreaming) emptyList() else ClaudeCodeHelper.filterSlashCommands(draft)
    }
    val atQuery = remember(draft, state.isStreaming, state.folderConnected) {
        if (state.isStreaming || !state.folderConnected) null else ClaudeCodeHelper.findActiveAtQuery(draft)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
    ) {
        LiveTodoBanner(todos = state.todos)

        if (atQuery != null && state.workspaceFilesCache.isNotEmpty()) {
            FileMentionMenu(
                files = state.workspaceFilesCache,
                query = atQuery,
                onSelect = { path ->
                    draft = ClaudeCodeHelper.replaceActiveAtQuery(draft, path)
                },
            )
        } else if (slashSuggestions.isNotEmpty()) {
            SlashCommandMenu(
                commands = slashSuggestions,
                onSelect = { spec ->
                    if (spec.argsHint.isEmpty()) {
                        draft = ""
                        onSend(spec.command)
                    } else {
                        draft = "${spec.command} "
                    }
                },
            )
        }

        if (state.attachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.attachments.forEach { file ->
                    AttachmentChip(file = file, onRemove = { onRemoveAttachment(file.id) })
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                .background(OcBg)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = ">",
                color = OcAccent,
                fontFamily = JetBrainsMonoFamily,
                fontWeight = FontWeight.Bold,
                fontSize = state.fontSizeSp.sp,
            )

            Box(modifier = Modifier.weight(1f)) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    maxLines = 5,
                    textStyle = TextStyle(
                        color = OcInk,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = state.fontSizeSp.sp,
                        lineHeight = (state.fontSizeSp * 1.45f).sp,
                    ),
                    cursorBrush = SolidColor(OcAccent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("chat_input"),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) {
                            Text(
                                text = "Ask anything or type /help",
                                color = OcDim,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = state.fontSizeSp.sp,
                            )
                        }
                        inner()
                    },
                )
            }

            Surface(
                onClick = onAttach,
                shape = RoundedCornerShape(6.dp),
                color = OcBg,
                border = BorderStroke(1.dp, OcLine),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("attach_button")
                    .semantics { contentDescription = cdAttach },
            ) {
                Text(
                    text = "attach",
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }

            Surface(
                onClick = {
                    if (state.isStreaming) {
                        onStop()
                    } else {
                        val toSend = draft
                        draft = ""
                        onSend(toSend)
                    }
                },
                shape = RoundedCornerShape(6.dp),
                color = OcAccent,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("send_button")
                    .semantics { contentDescription = cdSend },
            ) {
                Text(
                    text = if (state.isStreaming) "stop" else "send",
                    color = OcBg,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val modeColor = when (state.permissionMode) {
                    com.example.data.model.PermissionMode.DEFAULT -> OcDim
                    com.example.data.model.PermissionMode.ACCEPT_EDITS -> OcOk
                    com.example.data.model.PermissionMode.PLAN -> OcWarn
                }
                Text(
                    text = if (state.isStreaming) "tap stop" else "? /commands · @files",
                    color = OcDim,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable { if (!state.isStreaming) onSend("/help") },
                )
                Text(
                    text = "· ${state.permissionMode.label}",
                    color = modeColor,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clickable(onClick = onCycleMode)
                        .testTag("composer_mode_pill"),
                )
            }
            val tokSuffix = if (state.sessionUsage.totalTokens > 0) {
                " · ${ClaudeCodeHelper.formatTokenCount(state.sessionUsage.totalTokens)} tok"
            } else {
                ""
            }
            Text(
                text = state.activeModelId +
                    (if (state.folderConnected) " · ${state.folderName}" else "") +
                    tokSuffix,
                color = OcDim,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AttachmentChip(
    file: AttachedFile,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .border(1.dp, OcLine, RoundedCornerShape(6.dp))
            .background(OcBg)
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = (if (file.isImage) "img " else "") + file.name,
            color = OcInk,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        Text(
            text = AttachmentManager.formatSize(file.sizeBytes) + if (file.truncated) " · cut" else "",
            color = OcMuted,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 10.sp,
        )
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(R.string.cd_remove_attachment),
                tint = OcMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppPreferences
import com.example.data.local.ChatEntity
import com.example.data.local.ChatHistoryRepository
import com.example.data.local.SettingsDataStore
import com.example.data.remote.CloudBackupRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CloudUiState<out T> {
    data object Loading : CloudUiState<Nothing>
    data class Success<T>(val data: T) : CloudUiState<T>
    data class Error(val message: String) : CloudUiState<Nothing>
}

data class CloudSyncStatus(
    val isSyncing: Boolean = false,
    val lastSyncMessage: String = "",
    val isError: Boolean = false,
)

class CloudSyncViewModel(
    private val cloudRepo: CloudBackupRepository,
    private val localHistoryRepo: ChatHistoryRepository,
    private val settingsStore: SettingsDataStore,
    private val currentUserId: String,
    private val displayName: String,
    private val email: String,
) : ViewModel() {

    val cloudChatsState: StateFlow<CloudUiState<List<ChatEntity>>> =
        cloudRepo.observeCloudChats(currentUserId)
            .map<List<ChatEntity>, CloudUiState<List<ChatEntity>>> { CloudUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing cloud chats", rootError)
                emit(CloudUiState.Error(rootError.message ?: "Failed to observe cloud chats"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = CloudUiState.Loading,
            )

    private val _syncStatus = MutableStateFlow(CloudSyncStatus())
    val syncStatus: StateFlow<CloudSyncStatus> = _syncStatus.asStateFlow()

    init {
        if (currentUserId.isNotBlank()) {
            viewModelScope.launch {
                cloudRepo.upsertUserProfile(currentUserId, displayName, email)
                syncAllWithCloud(restorePrefsIfLocalDefault = true)
            }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            syncAllWithCloud(restorePrefsIfLocalDefault = false)
        }
    }

    fun restoreFromCloud() {
        viewModelScope.launch {
            if (currentUserId.isBlank()) return@launch
            _syncStatus.update { it.copy(isSyncing = true, lastSyncMessage = "Restoring from cloud…", isError = false) }
            val chatsRes = cloudRepo.fetchAllChats(currentUserId)
            val prefsRes = cloudRepo.fetchPreferences(currentUserId)
            val errors = mutableListOf<String>()

            var restoredChats = 0
            chatsRes.onSuccess { remoteChats ->
                restoredChats = localHistoryRepo.mergeChats(remoteChats)
            }.onFailure { err ->
                errors.add(err.localizedMessage ?: "chat restore failed")
            }

            var restoredPrefs = false
            prefsRes.onSuccess { remotePrefs ->
                if (remotePrefs != null) {
                    val current = settingsStore.currentPreferences()
                    settingsStore.restorePreferences(
                        prefs = current.copy(
                            selectedModel = remotePrefs.selectedModel,
                            customModel = remotePrefs.customModel,
                            freeModelsOnly = remotePrefs.freeModelsOnly,
                            fontSizeSp = remotePrefs.fontSizeSp.toFloat().coerceIn(12f, 24f),
                            confirmWrites = remotePrefs.confirmWrites,
                            brainConfig = current.brainConfig.copy(
                                url = remotePrefs.brainUrl,
                                model = remotePrefs.brainModel,
                            ),
                            githubConfig = current.githubConfig.copy(
                                allowedRepos = remotePrefs.githubAllowedRepos,
                            ),
                            agentUrl = remotePrefs.agentUrl,
                        ),
                        restoreSecrets = false,
                    )
                    restoredPrefs = true
                }
            }.onFailure { err ->
                errors.add(err.localizedMessage ?: "settings restore failed")
            }

            _syncStatus.update {
                if (errors.isEmpty()) {
                    CloudSyncStatus(
                        isSyncing = false,
                        lastSyncMessage = "Restored $restoredChats chat(s)" + if (restoredPrefs) " + settings from cloud." else ".",
                        isError = false,
                    )
                } else {
                    CloudSyncStatus(
                        isSyncing = false,
                        lastSyncMessage = errors.joinToString("; "),
                        isError = true,
                    )
                }
            }
        }
    }

    fun mirrorLocalChatSave(chatId: String) {
        if (currentUserId.isBlank() || chatId.isBlank()) return
        viewModelScope.launch {
            val local = localHistoryRepo.getChatEntity(chatId) ?: return@launch
            cloudRepo.saveChat(currentUserId, local)
        }
    }

    fun mirrorLocalChatDelete(chatId: String) {
        if (currentUserId.isBlank() || chatId.isBlank()) return
        viewModelScope.launch {
            cloudRepo.deleteChat(currentUserId, chatId)
        }
    }

    fun mirrorLocalPreferences() {
        if (currentUserId.isBlank()) return
        viewModelScope.launch {
            val prefs = settingsStore.currentPreferences()
            cloudRepo.savePreferences(currentUserId, prefs)
        }
    }

    fun mirrorAllLocalChats() {
        if (currentUserId.isBlank()) return
        viewModelScope.launch {
            val locals = localHistoryRepo.getAllChats()
            for (chat in locals) {
                cloudRepo.saveChat(currentUserId, chat)
            }
            val prefs = settingsStore.currentPreferences()
            cloudRepo.savePreferences(currentUserId, prefs)
        }
    }

    suspend fun prepareForSignOut() {
        withContext(NonCancellable) {
            _syncStatus.update { CloudSyncStatus(isSyncing = false, lastSyncMessage = "", isError = false) }
        }
    }

    private suspend fun syncAllWithCloud(restorePrefsIfLocalDefault: Boolean) {
        if (currentUserId.isBlank()) return
        _syncStatus.update { it.copy(isSyncing = true, lastSyncMessage = "Syncing with cloud…", isError = false) }

        val remoteRes = cloudRepo.fetchAllChats(currentUserId)
        if (remoteRes.isFailure) {
            val err = remoteRes.exceptionOrNull()
            _syncStatus.update {
                CloudSyncStatus(
                    isSyncing = false,
                    lastSyncMessage = err?.localizedMessage ?: "Cloud sync failed.",
                    isError = true,
                )
            }
            return
        }

        val remoteChats = remoteRes.getOrDefault(emptyList())
        val localChats = localHistoryRepo.getAllChats()

        val remoteById = remoteChats.associateBy { it.id }
        val localById = localChats.associateBy { it.id }

        // Pull newer or missing remote chats into Room
        val toPull = remoteChats.filter { r ->
            val l = localById[r.id]
            l == null || r.ts > l.ts
        }
        val pulledCount = localHistoryRepo.mergeChats(toPull)

        // Push newer or missing local chats to Firestore
        val toPush = localChats.filter { l ->
            val r = remoteById[l.id]
            r == null || l.ts > r.ts
        }
        var pushedCount = 0
        var pushError: String? = null
        for (chat in toPush) {
            cloudRepo.saveChat(currentUserId, chat)
                .onSuccess { pushedCount++ }
                .onFailure { if (pushError == null) pushError = it.localizedMessage }
        }

        // Sync non-secret preferences
        val localPrefs = settingsStore.currentPreferences()
        val remotePrefs = cloudRepo.fetchPreferences(currentUserId).getOrNull()
        if (remotePrefs != null && restorePrefsIfLocalDefault && isDefaultNonSecretPrefs(localPrefs)) {
            settingsStore.restorePreferences(
                prefs = localPrefs.copy(
                    selectedModel = remotePrefs.selectedModel,
                    customModel = remotePrefs.customModel,
                    freeModelsOnly = remotePrefs.freeModelsOnly,
                    fontSizeSp = remotePrefs.fontSizeSp.toFloat().coerceIn(12f, 24f),
                    confirmWrites = remotePrefs.confirmWrites,
                    brainConfig = localPrefs.brainConfig.copy(
                        url = remotePrefs.brainUrl,
                        model = remotePrefs.brainModel,
                    ),
                    githubConfig = localPrefs.githubConfig.copy(
                        allowedRepos = remotePrefs.githubAllowedRepos,
                    ),
                    agentUrl = remotePrefs.agentUrl,
                ),
                restoreSecrets = false,
            )
        } else {
            cloudRepo.savePreferences(currentUserId, localPrefs)
        }

        _syncStatus.update {
            if (pushError != null) {
                CloudSyncStatus(
                    isSyncing = false,
                    lastSyncMessage = "Pulled $pulledCount, pushed $pushedCount (warning: $pushError)",
                    isError = true,
                )
            } else {
                val total = (remoteById.keys + localById.keys).size
                CloudSyncStatus(
                    isSyncing = false,
                    lastSyncMessage = "Synced ($total chats · ↑$pushedCount pushed · ↓$pulledCount restored)",
                    isError = false,
                )
            }
        }
    }

    private fun isDefaultNonSecretPrefs(prefs: AppPreferences): Boolean {
        return prefs.activeProvider == com.example.data.model.AiProvider.OPENROUTER &&
            prefs.selectedModel == "openrouter/free" &&
            prefs.customModel.isBlank() &&
            !prefs.freeModelsOnly &&
            prefs.fontSizeSp == 14f &&
            prefs.confirmWrites &&
            prefs.brainConfig.url.isBlank() &&
            prefs.brainConfig.model.isBlank() &&
            prefs.githubConfig.allowedRepos.isBlank() &&
            prefs.ollamaConfig.model == com.example.data.model.OllamaConfig.DEFAULT_MODEL &&
            prefs.freeModelConfig.model == com.example.data.model.FreeModelConfig.DEFAULT_MODEL
    }

    private companion object {
        const val TAG = "CloudSyncVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}

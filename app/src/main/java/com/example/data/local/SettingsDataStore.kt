package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AiProvider
import com.example.data.model.BrainConfig
import com.example.data.model.FreeModelConfig
import com.example.data.model.GitHubConfig
import com.example.data.model.OllamaConfig
import com.example.data.model.OllamaMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import org.json.JSONArray

private val Context.openCodeDataStore: DataStore<Preferences> by preferencesDataStore(name = "open_code_prefs")

data class AppPreferences(
    val apiKeys: List<String> = emptyList(),
    val selectedModel: String = "openrouter/free",
    val customModel: String = "",
    val freeModelsOnly: Boolean = false,
    val fontSizeSp: Float = 14f,
    val confirmWrites: Boolean = true,
    val toolsExpanded: Boolean? = null,
    val folderTreeUri: String = "",
    val useBuiltInWorkspace: Boolean = false,
    val brainConfig: BrainConfig = BrainConfig(),
    val githubConfig: GitHubConfig = GitHubConfig(),
    val agentUrl: String = "http://10.0.2.2:8765",
    val activeProvider: AiProvider = AiProvider.OPENROUTER,
    val ollamaConfig: OllamaConfig = OllamaConfig(),
    val freeModelConfig: FreeModelConfig = FreeModelConfig(),
)

class SettingsDataStore(
    private val context: Context,
    private val securePreferences: SecurePreferences = SecurePreferences(context),
) {

    private object Keys {
        // Legacy plaintext keys (migrated to SecurePreferences and removed)
        val LEGACY_API_KEYS_JSON = stringPreferencesKey("api_keys_json")
        val LEGACY_BRAIN_KEY = stringPreferencesKey("brain_key")
        val LEGACY_GH_TOKEN = stringPreferencesKey("gh_token")

        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val CUSTOM_MODEL = stringPreferencesKey("custom_model")
        val FREE_MODELS_ONLY = booleanPreferencesKey("free_models_only")
        val FONT_SIZE_SP = floatPreferencesKey("font_size_sp")
        val CONFIRM_WRITES = booleanPreferencesKey("confirm_writes")
        val TOOLS_EXPANDED = stringPreferencesKey("tools_expanded")
        val FOLDER_TREE_URI = stringPreferencesKey("folder_tree_uri")
        val USE_BUILTIN_WORKSPACE = booleanPreferencesKey("use_builtin_workspace")
        val BRAIN_URL = stringPreferencesKey("brain_url")
        val BRAIN_MODEL = stringPreferencesKey("brain_model")
        val GH_ALLOWED = stringPreferencesKey("gh_allowed")
        val AGENT_URL = stringPreferencesKey("agent_url")
        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val OLLAMA_MODE = stringPreferencesKey("ollama_mode")
        val OLLAMA_HOST_URL = stringPreferencesKey("ollama_host_url")
        val OLLAMA_MODEL = stringPreferencesKey("ollama_model")
        val FREEMODEL_BASE_URL = stringPreferencesKey("freemodel_base_url")
        val FREEMODEL_MODEL = stringPreferencesKey("freemodel_model")
    }

    private val migratedData = context.openCodeDataStore.data.onEach { p ->
        val legacyKeysRaw = p[Keys.LEGACY_API_KEYS_JSON]
        val legacyBrainKey = p[Keys.LEGACY_BRAIN_KEY]
        val legacyGhToken = p[Keys.LEGACY_GH_TOKEN]
        if (legacyKeysRaw != null || legacyBrainKey != null || legacyGhToken != null) {
            if (!legacyKeysRaw.isNullOrBlank() && securePreferences.getApiKeys().isEmpty()) {
                securePreferences.saveApiKeys(parseKeysJson(legacyKeysRaw))
            }
            if (!legacyBrainKey.isNullOrBlank() && securePreferences.secrets.value.brainApiKey.isEmpty()) {
                securePreferences.saveBrainApiKey(legacyBrainKey)
            }
            if (!legacyGhToken.isNullOrBlank() && securePreferences.secrets.value.githubToken.isEmpty()) {
                securePreferences.saveGitHubToken(legacyGhToken)
            }
            context.openCodeDataStore.edit { prefs ->
                prefs.remove(Keys.LEGACY_API_KEYS_JSON)
                prefs.remove(Keys.LEGACY_BRAIN_KEY)
                prefs.remove(Keys.LEGACY_GH_TOKEN)
            }
        }
    }

    val preferences: Flow<AppPreferences> = combine(
        migratedData,
        securePreferences.secrets,
    ) { p, secrets ->
        val expandedPref = when (p[Keys.TOOLS_EXPANDED]) {
            "1" -> true
            "0" -> false
            else -> null
        }
        AppPreferences(
            apiKeys = secrets.apiKeys,
            selectedModel = p[Keys.SELECTED_MODEL] ?: "openrouter/free",
            customModel = p[Keys.CUSTOM_MODEL].orEmpty(),
            freeModelsOnly = p[Keys.FREE_MODELS_ONLY] ?: false,
            fontSizeSp = (p[Keys.FONT_SIZE_SP] ?: 14f).coerceIn(12f, 24f),
            confirmWrites = p[Keys.CONFIRM_WRITES] ?: true,
            toolsExpanded = expandedPref,
            folderTreeUri = p[Keys.FOLDER_TREE_URI].orEmpty(),
            useBuiltInWorkspace = p[Keys.USE_BUILTIN_WORKSPACE] ?: false,
            brainConfig = BrainConfig(
                url = p[Keys.BRAIN_URL].orEmpty(),
                model = p[Keys.BRAIN_MODEL].orEmpty(),
                apiKey = secrets.brainApiKey,
            ),
            githubConfig = GitHubConfig(
                token = secrets.githubToken,
                allowedRepos = p[Keys.GH_ALLOWED].orEmpty(),
            ),
            agentUrl = p[Keys.AGENT_URL] ?: "http://10.0.2.2:8765",
            activeProvider = AiProvider.fromId(p[Keys.ACTIVE_PROVIDER]),
            ollamaConfig = OllamaConfig(
                mode = OllamaMode.fromId(p[Keys.OLLAMA_MODE]),
                hostUrl = p[Keys.OLLAMA_HOST_URL] ?: OllamaConfig.DEFAULT_CLOUD_HOST,
                model = p[Keys.OLLAMA_MODEL] ?: OllamaConfig.DEFAULT_MODEL,
                apiKey = secrets.ollamaApiKey,
            ),
            freeModelConfig = FreeModelConfig(
                baseUrl = p[Keys.FREEMODEL_BASE_URL] ?: FreeModelConfig.DEFAULT_BASE_URL,
                model = p[Keys.FREEMODEL_MODEL] ?: FreeModelConfig.DEFAULT_MODEL,
                apiKey = secrets.freeModelApiKey,
            ),
        )
    }

    suspend fun saveApiKeys(keys: List<String>) {
        securePreferences.saveApiKeys(keys)
    }

    suspend fun setSelectedModel(model: String) {
        context.openCodeDataStore.edit { it[Keys.SELECTED_MODEL] = model }
    }

    suspend fun setCustomModel(custom: String) {
        context.openCodeDataStore.edit { it[Keys.CUSTOM_MODEL] = custom }
    }

    suspend fun setFreeModelsOnly(freeOnly: Boolean) {
        context.openCodeDataStore.edit { it[Keys.FREE_MODELS_ONLY] = freeOnly }
    }

    suspend fun setFontSizeSp(size: Float) {
        context.openCodeDataStore.edit { it[Keys.FONT_SIZE_SP] = size.coerceIn(12f, 24f) }
    }

    suspend fun setConfirmWrites(confirm: Boolean) {
        context.openCodeDataStore.edit { it[Keys.CONFIRM_WRITES] = confirm }
    }

    suspend fun setToolsExpanded(expanded: Boolean) {
        context.openCodeDataStore.edit { it[Keys.TOOLS_EXPANDED] = if (expanded) "1" else "0" }
    }

    suspend fun setFolderTreeUri(uri: String) {
        context.openCodeDataStore.edit {
            it[Keys.FOLDER_TREE_URI] = uri
            if (uri.isNotEmpty()) {
                it[Keys.USE_BUILTIN_WORKSPACE] = false
            }
        }
    }

    suspend fun setUseBuiltInWorkspace(useBuiltIn: Boolean) {
        context.openCodeDataStore.edit {
            it[Keys.USE_BUILTIN_WORKSPACE] = useBuiltIn
            if (useBuiltIn) {
                it[Keys.FOLDER_TREE_URI] = ""
            }
        }
    }

    suspend fun setBrainConfig(config: BrainConfig) {
        securePreferences.saveBrainApiKey(config.apiKey)
        context.openCodeDataStore.edit {
            it[Keys.BRAIN_URL] = config.url.trim()
            it[Keys.BRAIN_MODEL] = config.model.trim()
        }
    }

    suspend fun setGitHubConfig(config: GitHubConfig) {
        securePreferences.saveGitHubToken(config.token)
        context.openCodeDataStore.edit {
            it[Keys.GH_ALLOWED] = config.allowedRepos.trim()
        }
    }

    suspend fun setAgentUrl(url: String) {
        context.openCodeDataStore.edit { it[Keys.AGENT_URL] = url.trim() }
    }

    suspend fun setActiveProvider(provider: AiProvider) {
        context.openCodeDataStore.edit { it[Keys.ACTIVE_PROVIDER] = provider.id }
    }

    suspend fun setOllamaConfig(config: OllamaConfig, saveApiKey: Boolean = true) {
        if (saveApiKey) {
            securePreferences.saveOllamaApiKey(config.apiKey)
        }
        context.openCodeDataStore.edit {
            it[Keys.OLLAMA_MODE] = config.mode.id
            it[Keys.OLLAMA_HOST_URL] = OllamaConfig.normalizeHost(
                if (config.mode == OllamaMode.CLOUD) OllamaConfig.DEFAULT_CLOUD_HOST else config.hostUrl
            )
            it[Keys.OLLAMA_MODEL] = config.model.trim().ifBlank { OllamaConfig.DEFAULT_MODEL }
        }
    }

    suspend fun saveOllamaApiKey(apiKey: String) {
        securePreferences.saveOllamaApiKey(apiKey)
    }

    suspend fun setFreeModelConfig(config: FreeModelConfig, saveApiKey: Boolean = true) {
        if (saveApiKey) {
            securePreferences.saveFreeModelApiKey(config.apiKey)
        }
        context.openCodeDataStore.edit {
            it[Keys.FREEMODEL_BASE_URL] = FreeModelConfig.normalizeBaseUrl(config.baseUrl)
            it[Keys.FREEMODEL_MODEL] = config.model.trim().ifBlank { FreeModelConfig.DEFAULT_MODEL }
        }
    }

    suspend fun currentPreferences(): AppPreferences {
        return preferences.firstOrNull() ?: AppPreferences()
    }

    suspend fun restorePreferences(prefs: AppPreferences, restoreSecrets: Boolean) {
        context.openCodeDataStore.edit { p ->
            p[Keys.SELECTED_MODEL] = prefs.selectedModel.trim().ifBlank { "openrouter/free" }
            p[Keys.CUSTOM_MODEL] = prefs.customModel.trim()
            p[Keys.FREE_MODELS_ONLY] = prefs.freeModelsOnly
            p[Keys.FONT_SIZE_SP] = prefs.fontSizeSp.coerceIn(12f, 24f)
            p[Keys.CONFIRM_WRITES] = prefs.confirmWrites
            p[Keys.BRAIN_URL] = prefs.brainConfig.url.trim()
            p[Keys.BRAIN_MODEL] = prefs.brainConfig.model.trim()
            p[Keys.GH_ALLOWED] = prefs.githubConfig.allowedRepos.trim()
            p[Keys.AGENT_URL] = prefs.agentUrl.trim().ifBlank { "http://10.0.2.2:8765" }
            p[Keys.ACTIVE_PROVIDER] = prefs.activeProvider.id
            p[Keys.OLLAMA_MODE] = prefs.ollamaConfig.mode.id
            p[Keys.OLLAMA_HOST_URL] = prefs.ollamaConfig.effectiveHost
            p[Keys.OLLAMA_MODEL] = prefs.ollamaConfig.model.trim().ifBlank { OllamaConfig.DEFAULT_MODEL }
            p[Keys.FREEMODEL_BASE_URL] = prefs.freeModelConfig.effectiveBaseUrl
            p[Keys.FREEMODEL_MODEL] = prefs.freeModelConfig.model.trim().ifBlank { FreeModelConfig.DEFAULT_MODEL }
            if (prefs.useBuiltInWorkspace && p[Keys.FOLDER_TREE_URI].isNullOrEmpty()) {
                p[Keys.USE_BUILTIN_WORKSPACE] = true
            }
        }
        if (restoreSecrets) {
            if (prefs.apiKeys.isNotEmpty()) {
                securePreferences.saveApiKeys(prefs.apiKeys)
            }
            if (prefs.brainConfig.apiKey.isNotBlank()) {
                securePreferences.saveBrainApiKey(prefs.brainConfig.apiKey)
            }
            if (prefs.githubConfig.token.isNotBlank()) {
                securePreferences.saveGitHubToken(prefs.githubConfig.token)
            }
            if (prefs.ollamaConfig.apiKey.isNotBlank()) {
                securePreferences.saveOllamaApiKey(prefs.ollamaConfig.apiKey)
            }
            if (prefs.freeModelConfig.apiKey.isNotBlank()) {
                securePreferences.saveFreeModelApiKey(prefs.freeModelConfig.apiKey)
            }
        }
    }

    private fun parseKeysJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

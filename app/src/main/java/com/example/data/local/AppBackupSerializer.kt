package com.example.data.local

import com.example.data.model.AiProvider
import com.example.data.model.ApiMessage
import com.example.data.model.BrainConfig
import com.example.data.model.FreeModelConfig
import com.example.data.model.GitHubConfig
import com.example.data.model.OllamaConfig
import com.example.data.model.OllamaMode
import com.example.data.model.optCleanString
import com.example.data.remote.CloudModelMapper
import org.json.JSONArray
import org.json.JSONObject

data class AppBackupBundle(
    val exportedAtMs: Long,
    val chats: List<ChatEntity>,
    val preferences: AppPreferences,
    val includesSecrets: Boolean,
)

object AppBackupSerializer {

    private const val FORMAT_ID = "opencode-backup"
    private const val FORMAT_VERSION = 1

    fun serialize(
        chats: List<ChatEntity>,
        preferences: AppPreferences,
        includeSecrets: Boolean,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val root = JSONObject()
        root.put("format", FORMAT_ID)
        root.put("version", FORMAT_VERSION)
        root.put("exportedAtMs", exportedAtMs)
        root.put("includesSecrets", includeSecrets)

        val prefsObj = JSONObject().apply {
            put("selectedModel", preferences.selectedModel)
            put("customModel", preferences.customModel)
            put("freeModelsOnly", preferences.freeModelsOnly)
            put("fontSizeSp", preferences.fontSizeSp.toDouble())
            put("confirmWrites", preferences.confirmWrites)
            put("useBuiltInWorkspace", preferences.useBuiltInWorkspace)
            put("brainUrl", preferences.brainConfig.url)
            put("brainModel", preferences.brainConfig.model)
            put("githubAllowedRepos", preferences.githubConfig.allowedRepos)
            put("agentUrl", preferences.agentUrl)
            put("activeProvider", preferences.activeProvider.id)
            put("ollamaMode", preferences.ollamaConfig.mode.id)
            put("ollamaHostUrl", preferences.ollamaConfig.effectiveHost)
            put("ollamaModel", preferences.ollamaConfig.model)
            put("freeModelBaseUrl", preferences.freeModelConfig.effectiveBaseUrl)
            put("freeModelModel", preferences.freeModelConfig.model)
            if (includeSecrets) {
                val keysArr = JSONArray()
                preferences.apiKeys.forEach { keysArr.put(it) }
                put("apiKeys", keysArr)
                put("brainApiKey", preferences.brainConfig.apiKey)
                put("githubToken", preferences.githubConfig.token)
                put("ollamaApiKey", preferences.ollamaConfig.apiKey)
                put("freeModelApiKey", preferences.freeModelConfig.apiKey)
            }
        }
        root.put("preferences", prefsObj)

        val chatsArr = JSONArray()
        for (chat in chats) {
            val msgs = ApiMessage.deserializeList(chat.msgsJson)
            val msgsArr = JSONArray()
            msgs.forEach { msgsArr.put(it.toJsonObject()) }
            chatsArr.put(
                JSONObject().apply {
                    put("id", CloudModelMapper.sanitizeDocId(chat.id))
                    put("title", chat.title)
                    put("ts", chat.ts)
                    put("userCount", chat.userCount)
                    put("messages", msgsArr)
                }
            )
        }
        root.put("chats", chatsArr)
        return root.toString(2)
    }

    fun deserialize(rawJson: String): Result<AppBackupBundle> {
        return try {
            val root = JSONObject(rawJson.trim())
            val fmt = root.optCleanString("format", "")
            if (fmt != FORMAT_ID) {
                return Result.failure(IllegalArgumentException("Unsupported file format. Expected an Open Code backup (.json)."))
            }
            val version = root.optInt("version", 0)
            if (version <= 0 || version > FORMAT_VERSION) {
                return Result.failure(IllegalArgumentException("Unsupported backup version: $version"))
            }

            val exportedAtMs = root.optLong("exportedAtMs", System.currentTimeMillis())
            val includesSecrets = root.optBoolean("includesSecrets", false)
            val prefsObj = root.optJSONObject("preferences") ?: JSONObject()

            val apiKeys = if (includesSecrets) {
                val arr = prefsObj.optJSONArray("apiKeys") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i, "").trim()
                        if (k.isNotEmpty()) add(k)
                    }
                }
            } else {
                emptyList()
            }

            val prefs = AppPreferences(
                apiKeys = apiKeys,
                selectedModel = prefsObj.optCleanString("selectedModel", "openrouter/free").ifBlank { "openrouter/free" },
                customModel = prefsObj.optCleanString("customModel", ""),
                freeModelsOnly = prefsObj.optBoolean("freeModelsOnly", false),
                fontSizeSp = prefsObj.optDouble("fontSizeSp", 14.0).toFloat().coerceIn(12f, 24f),
                confirmWrites = prefsObj.optBoolean("confirmWrites", true),
                useBuiltInWorkspace = prefsObj.optBoolean("useBuiltInWorkspace", false),
                brainConfig = BrainConfig(
                    url = prefsObj.optCleanString("brainUrl", ""),
                    model = prefsObj.optCleanString("brainModel", ""),
                    apiKey = if (includesSecrets) prefsObj.optCleanString("brainApiKey", "") else "",
                ),
                githubConfig = GitHubConfig(
                    token = if (includesSecrets) prefsObj.optCleanString("githubToken", "") else "",
                    allowedRepos = prefsObj.optCleanString("githubAllowedRepos", ""),
                ),
                agentUrl = prefsObj.optCleanString("agentUrl", "http://10.0.2.2:8765").ifBlank { "http://10.0.2.2:8765" },
                activeProvider = AiProvider.fromId(prefsObj.optCleanString("activeProvider", AiProvider.OPENROUTER.id)),
                ollamaConfig = OllamaConfig(
                    mode = OllamaMode.fromId(prefsObj.optCleanString("ollamaMode", OllamaMode.CLOUD.id)),
                    hostUrl = prefsObj.optCleanString("ollamaHostUrl", OllamaConfig.DEFAULT_CLOUD_HOST),
                    model = prefsObj.optCleanString("ollamaModel", OllamaConfig.DEFAULT_MODEL).ifBlank { OllamaConfig.DEFAULT_MODEL },
                    apiKey = if (includesSecrets) prefsObj.optCleanString("ollamaApiKey", "") else "",
                ),
                freeModelConfig = FreeModelConfig(
                    baseUrl = prefsObj.optCleanString("freeModelBaseUrl", FreeModelConfig.DEFAULT_BASE_URL),
                    model = prefsObj.optCleanString("freeModelModel", FreeModelConfig.DEFAULT_MODEL).ifBlank { FreeModelConfig.DEFAULT_MODEL },
                    apiKey = if (includesSecrets) prefsObj.optCleanString("freeModelApiKey", "") else "",
                ),
            )

            val chatsArr = root.optJSONArray("chats") ?: JSONArray()
            val chats = buildList {
                for (i in 0 until chatsArr.length()) {
                    val obj = chatsArr.optJSONObject(i) ?: continue
                    val id = CloudModelMapper.sanitizeDocId(obj.optCleanString("id", "imported_$i"))
                    val title = obj.optCleanString("title", "Imported Chat").ifBlank { "Imported Chat" }.take(200)
                    val ts = obj.optLong("ts", System.currentTimeMillis()).coerceAtLeast(0L)
                    val msgsArr = obj.optJSONArray("messages") ?: JSONArray()
                    val msgs = buildList {
                        for (j in 0 until msgsArr.length()) {
                            msgsArr.optJSONObject(j)?.let { add(ApiMessage.fromJsonObject(it)) }
                        }
                    }
                    if (msgs.isEmpty()) continue
                    val slimmed = msgs.map { it.slimForHistory() }
                    val body = buildString {
                        append(title)
                        for (m in slimmed) {
                            if (m.role != "tool") {
                                append('\n')
                                append(m.plainText())
                            }
                        }
                    }.lowercase()
                    val userCount = obj.optInt("userCount", slimmed.count { it.role == "user" }).coerceAtLeast(0)
                    add(
                        ChatEntity(
                            id = id,
                            title = title,
                            ts = ts,
                            msgsJson = ApiMessage.serializeList(slimmed),
                            bodyLower = body,
                            userCount = userCount,
                        )
                    )
                }
            }

            Result.success(
                AppBackupBundle(
                    exportedAtMs = exportedAtMs,
                    chats = chats,
                    preferences = prefs,
                    includesSecrets = includesSecrets,
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Could not parse backup JSON: ${e.message ?: "invalid file"}"))
        }
    }
}

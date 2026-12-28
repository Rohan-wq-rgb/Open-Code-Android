package com.example.data.model

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
    if (!has(key) || isNull(key)) return fallback
    return optString(key, fallback)
}

enum class KeyHealthStatus(val badge: String) {
    READY("READY"),
    ACTIVE("ACTIVE"),
    RATE_LIMITED("429"),
    OUT_OF_CREDITS("402"),
    INVALID("401"),
}

enum class PermissionMode(val id: String, val label: String, val description: String) {
    DEFAULT("default", "ask edits", "Ask before writing, editing, or deleting files"),
    ACCEPT_EDITS("acceptEdits", "auto-edit", "Auto-approve folder edits & writes"),
    PLAN("plan", "plan (read-only)", "Explore codebase and design a plan without modifying files"),
    ;

    fun next(): PermissionMode = when (this) {
        DEFAULT -> ACCEPT_EDITS
        ACCEPT_EDITS -> PLAN
        PLAN -> DEFAULT
    }
}

data class TodoItem(
    val id: String,
    val content: String,
    val status: String = "pending", // pending | in_progress | completed
)

data class TokenUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
) {
    operator fun plus(other: TokenUsage) = TokenUsage(
        promptTokens = promptTokens + other.promptTokens,
        completionTokens = completionTokens + other.completionTokens,
        totalTokens = totalTokens + other.totalTokens,
    )
}

data class ApiKeyEntry(
    val key: String,
    val status: KeyHealthStatus = KeyHealthStatus.READY,
    val cooldownUntilMs: Long = 0L,
)

data class AttachedFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val textContent: String = "",
    val truncated: Boolean = false,
    val imageDataUrl: String = "",
    val previewUri: Uri? = null,
)

data class ToolCallPayload(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

sealed class MessageContent {
    data class Text(val text: String) : MessageContent()
    data class Parts(val parts: List<ContentPart>) : MessageContent()
}

sealed class ContentPart {
    data class TextPart(val text: String) : ContentPart()
    data class ImageUrlPart(val url: String) : ContentPart()
}

data class ApiMessage(
    val role: String,
    val content: MessageContent,
    val toolCalls: List<ToolCallPayload> = emptyList(),
    val toolCallId: String? = null,
) {
    fun plainText(): String = when (content) {
        is MessageContent.Text -> content.text
        is MessageContent.Parts -> content.parts
            .filterIsInstance<ContentPart.TextPart>()
            .filter { it.text != "[image omitted]" }
            .joinToString("\n") { it.text }
    }

    fun slimForHistory(): ApiMessage = when (content) {
        is MessageContent.Text -> this
        is MessageContent.Parts -> copy(
            content = MessageContent.Parts(
                content.parts.map { part ->
                    when (part) {
                        is ContentPart.ImageUrlPart -> ContentPart.TextPart("[image omitted]")
                        is ContentPart.TextPart -> part
                    }
                }
            )
        )
    }

    fun userDisplayLabel(): String {
        val text = plainText()
        val fileRegex = Regex("""\[Attached file: ([^\]\n]+?)(?: \(truncated\))?\]""")
        val names = fileRegex.findAll(text).map { it.groupValues[1] }.toMutableList()
        val imgCount = when (content) {
            is MessageContent.Parts -> content.parts.count {
                it is ContentPart.ImageUrlPart || (it is ContentPart.TextPart && it.text == "[image omitted]")
            }
            is MessageContent.Text -> 0
        }
        repeat(imgCount) { names.add("image") }
        val head = if (text.startsWith("[Attached file: ")) "" else text.split("\n\n[Attached file: ")[0].trim()
        val base = head.ifEmpty { "(attachment)" }
        return if (names.isEmpty()) base else "$base  [${names.joinToString(", ")}]"
    }

    fun toJsonObject(): JSONObject {
        val obj = JSONObject()
        obj.put("role", role)
        when (content) {
            is MessageContent.Text -> obj.put("content", content.text)
            is MessageContent.Parts -> {
                val arr = JSONArray()
                for (p in content.parts) {
                    val po = JSONObject()
                    when (p) {
                        is ContentPart.TextPart -> {
                            po.put("type", "text")
                            po.put("text", p.text)
                        }
                        is ContentPart.ImageUrlPart -> {
                            po.put("type", "image_url")
                            po.put("image_url", JSONObject().put("url", p.url))
                        }
                    }
                    arr.put(po)
                }
                obj.put("content", arr)
            }
        }
        if (toolCalls.isNotEmpty()) {
            val arr = JSONArray()
            for (tc in toolCalls) {
                val safeArgs = com.example.data.remote.OpenRouterClient.sanitizeToolArgumentsJson(tc.argumentsJson)
                arr.put(
                    JSONObject()
                        .put("id", tc.id)
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", tc.name)
                                .put("arguments", safeArgs)
                        )
                )
            }
            obj.put("tool_calls", arr)
        }
        if (toolCallId != null) {
            obj.put("tool_call_id", toolCallId)
        }
        return obj
    }

    companion object {
        fun fromJsonObject(obj: JSONObject): ApiMessage {
            val role = obj.optString("role", "user")
            val rawContent = obj.opt("content")
            val content = when (rawContent) {
                is JSONArray -> {
                    val parts = buildList {
                        for (i in 0 until rawContent.length()) {
                            val po = rawContent.optJSONObject(i) ?: continue
                            when (po.optString("type")) {
                                "text" -> add(ContentPart.TextPart(po.optString("text", "")))
                                "image_url" -> {
                                    val url = po.optJSONObject("image_url")?.optString("url", "").orEmpty()
                                    if (url.isNotEmpty()) add(ContentPart.ImageUrlPart(url))
                                }
                            }
                        }
                    }
                    MessageContent.Parts(parts)
                }
                JSONObject.NULL, null -> MessageContent.Text("")
                else -> MessageContent.Text(rawContent.toString())
            }
            val tcArr = obj.optJSONArray("tool_calls")
            val calls = if (tcArr != null) {
                buildList {
                    for (i in 0 until tcArr.length()) {
                        val tc = tcArr.optJSONObject(i) ?: continue
                        val fn = tc.optJSONObject("function") ?: continue
                        val rawArgs = if (!fn.has("arguments") || fn.isNull("arguments")) "{}" else fn.optString("arguments", "{}")
                        val safeArgs = com.example.data.remote.OpenRouterClient.sanitizeToolArgumentsJson(rawArgs)
                        add(
                            ToolCallPayload(
                                id = if (!tc.has("id") || tc.isNull("id")) "call_$i" else tc.optString("id", "call_$i"),
                                name = if (!fn.has("name") || fn.isNull("name")) "" else fn.optString("name", ""),
                                argumentsJson = safeArgs,
                            )
                        )
                    }
                }
            } else {
                emptyList()
            }
            val callId = if (obj.has("tool_call_id") && !obj.isNull("tool_call_id")) {
                obj.optString("tool_call_id")
            } else {
                null
            }
            return ApiMessage(role = role, content = content, toolCalls = calls, toolCallId = callId)
        }

        fun serializeList(messages: List<ApiMessage>): String {
            val arr = JSONArray()
            messages.forEach { arr.put(it.toJsonObject()) }
            return arr.toString()
        }

        fun deserializeList(jsonStr: String): List<ApiMessage> {
            return try {
                val arr = JSONArray(jsonStr)
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(fromJsonObject(it)) }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

sealed class TurnBlock(open val id: String) {
    data class ThinkingBlock(
        override val id: String,
        val text: String,
        val isStreaming: Boolean,
        val expanded: Boolean = false,
    ) : TurnBlock(id)

    data class AssistantMarkdownBlock(
        override val id: String,
        val content: String,
        val isStreaming: Boolean,
        val startedAtMs: Long = System.currentTimeMillis(),
    ) : TurnBlock(id)

    data class ToolActionBlock(
        override val id: String,
        val toolName: String,
        val argsSummary: String,
        val resultSummary: String,
        val status: ToolActionStatus,
    ) : TurnBlock(id)

    data class WriteApprovalBlock(
        override val id: String,
        val path: String,
        val previewContent: String,
        val totalLines: Int,
        val exists: Boolean,
        val isEdit: Boolean = false,
        val isDelete: Boolean = false,
        val diffPreview: String = "",
    ) : TurnBlock(id)

    data class CommandApprovalBlock(
        override val id: String,
        val command: String,
        val targetLabel: String,
    ) : TurnBlock(id)

    data class TodoListBlock(
        override val id: String,
        val items: List<TodoItem>,
    ) : TurnBlock(id)
}

enum class ToolActionStatus {
    RUNNING,
    DONE,
    FAILED,
}

data class TurnUi(
    val id: String,
    val userPrompt: String,
    val blocks: List<TurnBlock> = emptyList(),
    val metaText: String = "",
)

data class BrainConfig(
    val url: String = "",
    val model: String = "",
    val apiKey: String = "",
) {
    val isConfigured: Boolean get() = url.isNotBlank() && model.isNotBlank()
}

enum class AiProvider(val id: String, val label: String) {
    OPENROUTER("openrouter", "openrouter"),
    OLLAMA("ollama", "ollama"),
    FREEMODEL("freemodel", "freemodel.in"),
    ;

    companion object {
        fun fromId(raw: String?): AiProvider =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: OPENROUTER
    }
}

enum class OllamaMode(val id: String, val label: String) {
    CLOUD("cloud", "Ollama Cloud"),
    CUSTOM("custom", "Custom Server"),
    ;

    companion object {
        fun fromId(raw: String?): OllamaMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: CLOUD
    }
}

data class OllamaConfig(
    val mode: OllamaMode = OllamaMode.CLOUD,
    val hostUrl: String = DEFAULT_CLOUD_HOST,
    val model: String = DEFAULT_MODEL,
    val apiKey: String = "",
) {
    val effectiveHost: String
        get() = normalizeHost(
            if (mode == OllamaMode.CLOUD) DEFAULT_CLOUD_HOST else hostUrl.ifBlank { DEFAULT_CUSTOM_HOST }
        )

    val isConfigured: Boolean
        get() = model.isNotBlank() && (
            (mode == OllamaMode.CLOUD && apiKey.isNotBlank()) ||
                (mode == OllamaMode.CUSTOM && effectiveHost.startsWith("http"))
            )

    fun openAiV1BaseUrl(): String {
        val base = effectiveHost
        return if (base.endsWith("/v1")) base else "$base/v1"
    }

    fun chatCompletionsUrl(): String = "${openAiV1BaseUrl()}/chat/completions"

    fun nativeApiBaseUrl(): String {
        val base = effectiveHost.removeSuffix("/v1")
        return if (base.endsWith("/api")) base else "$base/api"
    }

    companion object {
        const val DEFAULT_CLOUD_HOST = "https://ollama.com"
        const val DEFAULT_CUSTOM_HOST = "http://10.0.2.2:11434"
        const val DEFAULT_MODEL = "deepseek-v4.1-flash:1214-cloud"

        fun normalizeHost(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return DEFAULT_CLOUD_HOST
            if (!s.startsWith("http://") && !s.startsWith("https://")) {
                s = if (s.startsWith("localhost") || s.startsWith("127.") || s.startsWith("10.") || s.startsWith("192.168.")) {
                    "http://$s"
                } else {
                    "https://$s"
                }
            }
            s = s.removeSuffix("/chat/completions")
            s = s.removeSuffix("/api/chat")
            s = s.removeSuffix("/api/tags")
            s = s.removeSuffix("/api")
            s = s.removeSuffix("/v1")
            return s.trimEnd('/')
        }
    }
}

data class FreeModelConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL,
    val apiKey: String = "",
) {
    val effectiveBaseUrl: String get() = normalizeBaseUrl(baseUrl)

    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && model.isNotBlank() && effectiveBaseUrl.startsWith("http")

    fun chatCompletionsUrl(): String = "$effectiveBaseUrl/chat/completions"

    fun modelsUrl(): String = "$effectiveBaseUrl/models"

    companion object {
        const val DEFAULT_BASE_URL = "https://freemodel.in/v1"
        const val DEFAULT_MODEL = "deepseek-v4.1-flash-1017"

        fun normalizeBaseUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return DEFAULT_BASE_URL
            if (!s.startsWith("http://") && !s.startsWith("https://")) {
                s = "https://$s"
            }
            s = s.removeSuffix("/chat/completions")
            s = s.removeSuffix("/models")
            s = s.trimEnd('/')
            if (!s.endsWith("/v1")) {
                s = "$s/v1"
            }
            return s
        }
    }
}

data class GitHubConfig(
    val token: String = "",
    val allowedRepos: String = "",
) {
    val isConfigured: Boolean get() = token.isNotBlank()
}

data class AgentConfig(
    val url: String = "http://10.0.2.2:8765",
    val token: String = "",
    val connected: Boolean = false,
    val projectName: String = "",
    val autoApproveSession: Boolean = false,
)

data class TerminalLine(
    val id: String,
    val text: String,
    val kind: TerminalLineKind = TerminalLineKind.NORMAL,
)

enum class TerminalLineKind {
    COMMAND,
    NORMAL,
    META,
    ERROR,
}

data class ChatHistorySummary(
    val id: String,
    val title: String,
    val ts: Long,
    val userCount: Int,
    val snippet: String,
)

enum class ModelPreset(val id: String, val label: String, val isPaid: Boolean = false) {
    OPENROUTER_FREE("openrouter/free", "openrouter/free", false),
    OPENROUTER_AUTO("openrouter/auto", "openrouter/auto (paid)", true),
    DEEPSEEK_R1_FREE("deepseek/deepseek-r1:free", "deepseek/deepseek-r1:free", false),
    QWEN_CODER_FREE("qwen/qwen3-coder:free", "qwen/qwen3-coder:free", false),
    LLAMA_70B_FREE("meta-llama/llama-3.3-70b-instruct:free", "llama-3.3-70b:free", false),
    GEMMA_27B_FREE("google/gemma-3-27b-it:free", "gemma-3-27b-it:free", false),
    CUSTOM("custom", "custom…", false),
}

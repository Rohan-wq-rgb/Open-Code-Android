package com.example.data.remote

import com.example.data.model.ApiKeyEntry
import com.example.data.model.ApiMessage
import com.example.data.model.FreeModelConfig
import com.example.data.model.KeyHealthStatus
import com.example.data.model.OllamaConfig
import com.example.data.model.TokenUsage
import com.example.data.model.ToolCallPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.max

class ApiException(
    message: String,
    val statusCode: Int = 0,
    val isRateLimit: Boolean = false,
    val isInvalidKey: Boolean = false,
    val isHard: Boolean = false,
) : Exception(message)

data class StreamChunkUpdate(
    val contentDelta: String = "",
    val reasoningDelta: String = "",
    val usedModel: String? = null,
)

data class StreamResult(
    val content: String,
    val reasoning: String,
    val toolCalls: List<ToolCallPayload>,
    val usedModel: String,
    val usage: TokenUsage = TokenUsage(),
)

class KeyPoolManager {
    private val lock = Any()
    private var entries: MutableList<ApiKeyEntry> = mutableListOf()
    private var cursor = 0

    fun setKeys(rawKeys: List<String>) {
        synchronized(lock) {
            val prevMap = entries.associateBy { it.key }
            entries = rawKeys.map { k ->
                prevMap[k] ?: ApiKeyEntry(key = k)
            }.toMutableList()
            if (cursor >= entries.size) cursor = 0
        }
    }

    fun snapshot(): List<ApiKeyEntry> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            return entries.mapIndexed { idx, entry ->
                if (entry.cooldownUntilMs > now) {
                    entry
                } else {
                    val resetStatus = if (idx == cursor && entry.status == KeyHealthStatus.ACTIVE) {
                        KeyHealthStatus.ACTIVE
                    } else {
                        KeyHealthStatus.READY
                    }
                    entry.copy(status = resetStatus, cooldownUntilMs = 0L)
                }
            }
        }
    }

    fun orderedAvailableIndices(): List<Int> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val n = entries.size
            if (n == 0) return emptyList()
            return (0 until n).map { (cursor + it) % n }.filter { entries[it].cooldownUntilMs <= now }
        }
    }

    fun keyAt(index: Int): String? = synchronized(lock) { entries.getOrNull(index)?.key }

    fun markFailed(index: Int, statusCode: Int) {
        val now = System.currentTimeMillis()
        val cooldownSec = when (statusCode) {
            429 -> 60L
            402 -> 600L
            401 -> 3600L
            else -> 60L
        }
        val status = when (statusCode) {
            429 -> KeyHealthStatus.RATE_LIMITED
            402 -> KeyHealthStatus.OUT_OF_CREDITS
            401 -> KeyHealthStatus.INVALID
            else -> KeyHealthStatus.RATE_LIMITED
        }
        synchronized(lock) {
            if (index in entries.indices) {
                entries[index] = entries[index].copy(
                    status = status,
                    cooldownUntilMs = now + cooldownSec * 1000L,
                )
            }
        }
    }

    fun markActive(index: Int) {
        synchronized(lock) {
            cursor = index
            for (i in entries.indices) {
                if (i == index) {
                    entries[i] = entries[i].copy(status = KeyHealthStatus.ACTIVE, cooldownUntilMs = 0L)
                } else if (entries[i].status == KeyHealthStatus.ACTIVE) {
                    entries[i] = entries[i].copy(status = KeyHealthStatus.READY)
                }
            }
        }
    }

    fun minWaitSeconds(): Long {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (entries.isEmpty()) return 1L
            val earliest = entries.minOf { it.cooldownUntilMs }
            return max(1L, ((earliest - now) / 1000L) + 1L)
        }
    }
}

class OpenRouterClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeCall: Call? = null

    fun cancelActive() {
        activeCall?.cancel()
        activeCall = null
    }

    suspend fun streamOpenRouter(
        keyPool: KeyPoolManager,
        model: String,
        messages: List<ApiMessage>,
        toolsJson: JSONArray?,
        onUpdate: suspend (StreamChunkUpdate) -> Unit,
    ): StreamResult {
        val order = keyPool.orderedAvailableIndices()
        if (order.isEmpty()) {
            val all = keyPool.snapshot()
            if (all.isEmpty()) {
                throw ApiException("No OpenRouter API key configured. Tap the key badge or run /key to paste yours.")
            }
            throw ApiException(
                "All API keys are cooling down. Try again in ${keyPool.minWaitSeconds()}s.",
                statusCode = 429,
                isRateLimit = true,
            )
        }

        var lastStatus = 0
        for (idx in order) {
            currentCoroutineContext().ensureActive()
            val key = keyPool.keyAt(idx) ?: continue
            try {
                val res = executeStreamRequest(
                    url = "https://openrouter.ai/api/v1/chat/completions",
                    apiKey = key,
                    model = model,
                    messages = messages,
                    toolsJson = toolsJson,
                    isOpenRouter = true,
                    onUpdate = onUpdate,
                )
                keyPool.markActive(idx)
                return res
            } catch (e: ApiException) {
                if (e.statusCode in listOf(401, 402, 429)) {
                    keyPool.markFailed(idx, e.statusCode)
                    lastStatus = e.statusCode
                    continue
                }
                throw e
            }
        }

        val msg = if (lastStatus in listOf(429, 402)) {
            "All OpenRouter API keys are rate-limited or out of credits. Retry in ${keyPool.minWaitSeconds()}s."
        } else {
            "Your OpenRouter API key was rejected (401). Check your key in /key."
        }
        throw ApiException(
            message = msg,
            statusCode = if (lastStatus in listOf(429, 402)) 429 else 401,
            isRateLimit = lastStatus in listOf(429, 402),
            isInvalidKey = lastStatus == 401,
        )
    }

    suspend fun streamCustomEndpoint(
        endpointUrl: String,
        apiKey: String,
        model: String,
        messages: List<ApiMessage>,
        onUpdate: suspend (StreamChunkUpdate) -> Unit,
    ): StreamResult {
        val normalized = endpointUrl.trim().trimEnd('/').let { u ->
            if (u.endsWith("/chat/completions")) u else "$u/chat/completions"
        }
        return executeStreamRequest(
            url = normalized,
            apiKey = apiKey,
            model = model,
            messages = messages,
            toolsJson = null,
            isOpenRouter = false,
            onUpdate = onUpdate,
        )
    }

    suspend fun streamOllamaChat(
        config: OllamaConfig,
        modelOverride: String? = null,
        messages: List<ApiMessage>,
        toolsJson: JSONArray?,
        onUpdate: suspend (StreamChunkUpdate) -> Unit,
    ): StreamResult {
        val targetModel = modelOverride?.trim().takeUnless { it.isNullOrBlank() } ?: config.model.trim()
        if (targetModel.isBlank()) {
            throw ApiException("No Ollama model selected. Run 'ollama launch claude --model <name>' or configure /ollama.")
        }
        val url = config.chatCompletionsUrl()
        if (config.mode == com.example.data.model.OllamaMode.CLOUD && config.apiKey.isBlank()) {
            throw ApiException(
                "No Ollama Cloud API key configured. Run 'ollama login <key>' in /term or paste it in /ollama.",
                statusCode = 401,
                isInvalidKey = true,
            )
        }
        return try {
            executeStreamRequest(
                url = url,
                apiKey = config.apiKey,
                model = targetModel,
                messages = messages,
                toolsJson = toolsJson,
                isOpenRouter = false,
                onUpdate = onUpdate,
            )
        } catch (e: ApiException) {
            val lower = e.message.orEmpty().lowercase()
            val toolUnsupported = toolsJson != null && toolsJson.length() > 0 &&
                e.statusCode in listOf(400, 422, 501) &&
                ("tool" in lower || "function" in lower || "support" in lower)
            if (toolUnsupported) {
                executeStreamRequest(
                    url = url,
                    apiKey = config.apiKey,
                    model = targetModel,
                    messages = messages,
                    toolsJson = null,
                    isOpenRouter = false,
                    onUpdate = onUpdate,
                )
            } else {
                throw e
            }
        }
    }

    suspend fun listOllamaModels(config: OllamaConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            val tagsUrl = "${config.nativeApiBaseUrl()}/tags"
            val reqBuilder = Request.Builder()
                .url(tagsUrl)
                .get()
                .header("Accept", "application/json")
            if (config.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
            }
            val modelsFromTags = client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    if (resp.code == 401 || resp.code == 403) {
                        return@withContext Result.failure(ApiException("Ollama authentication failed (${resp.code}). Check your API key.", resp.code, isInvalidKey = true))
                    }
                    throw IOException(parseErrorMessage(errText) ?: "HTTP ${resp.code}")
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("models") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val name = arr.optJSONObject(i)?.optCleanString("name", "").orEmpty()
                            .ifBlank { arr.optJSONObject(i)?.optCleanString("model", "").orEmpty() }
                        if (name.isNotBlank()) add(name)
                    }
                }
            }
            if (modelsFromTags.isNotEmpty()) return@withContext Result.success(modelsFromTags)

            // Fallback to OpenAI-compatible /v1/models
            val v1Url = "${config.openAiV1BaseUrl()}/models"
            val v1Req = Request.Builder().url(v1Url).get().header("Accept", "application/json")
            if (config.apiKey.isNotBlank()) v1Req.header("Authorization", "Bearer ${config.apiKey}")
            client.newCall(v1Req.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(ApiException("Could not list models from ${config.effectiveHost} (HTTP ${resp.code})", resp.code))
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("data") ?: JSONArray()
                val ids = buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.optJSONObject(i)?.optCleanString("id", "").orEmpty()
                        if (id.isNotBlank()) add(id)
                    }
                }
                Result.success(ids)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(ApiException("Cannot reach ${config.effectiveHost}: ${e.message ?: "network error"}"))
        }
    }

    suspend fun streamFreeModelChat(
        config: FreeModelConfig,
        messages: List<ApiMessage>,
        toolsJson: JSONArray?,
        onUpdate: suspend (StreamChunkUpdate) -> Unit,
    ): StreamResult {
        val targetModel = config.model.trim().ifBlank { FreeModelConfig.DEFAULT_MODEL }
        if (config.apiKey.isBlank()) {
            throw ApiException(
                "No FreeModel.in API key configured. Paste your fm_ key in /freemodel.",
                statusCode = 401,
                isInvalidKey = true,
            )
        }
        val url = config.chatCompletionsUrl()
        return try {
            executeStreamRequest(
                url = url,
                apiKey = config.apiKey,
                model = targetModel,
                messages = messages,
                toolsJson = toolsJson,
                isOpenRouter = false,
                onUpdate = onUpdate,
            )
        } catch (e: ApiException) {
            val lower = e.message.orEmpty().lowercase()
            val toolUnsupported = toolsJson != null && toolsJson.length() > 0 &&
                e.statusCode in listOf(400, 422, 501) &&
                ("tool" in lower || "function" in lower || "support" in lower)
            if (toolUnsupported) {
                executeStreamRequest(
                    url = url,
                    apiKey = config.apiKey,
                    model = targetModel,
                    messages = messages,
                    toolsJson = null,
                    isOpenRouter = false,
                    onUpdate = onUpdate,
                )
            } else {
                throw e
            }
        }
    }

    suspend fun listFreeModelModels(config: FreeModelConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(ApiException("Paste your FreeModel.in API key first (starts with fm_).", 401, isInvalidKey = true))
        }
        try {
            val req = Request.Builder()
                .url(config.modelsUrl())
                .get()
                .header("Accept", "application/json")
                .header("Authorization", "Bearer ${config.apiKey}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    if (resp.code == 401 || resp.code == 403) {
                        return@withContext Result.failure(
                            ApiException("FreeModel.in authentication failed (${resp.code}). Check your fm_ API key.", resp.code, isInvalidKey = true),
                        )
                    }
                    return@withContext Result.failure(
                        ApiException(parseErrorMessage(errText) ?: "HTTP ${resp.code} from ${config.effectiveBaseUrl}", resp.code),
                    )
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("data") ?: JSONArray()
                val ids = buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.optJSONObject(i)?.optCleanString("id", "").orEmpty()
                        if (id.isNotBlank()) add(id)
                    }
                }
                Result.success(ids)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(ApiException("Cannot reach ${config.effectiveBaseUrl}: ${e.message ?: "network error"}"))
        }
    }

    private suspend fun executeStreamRequest(
        url: String,
        apiKey: String,
        model: String,
        messages: List<ApiMessage>,
        toolsJson: JSONArray?,
        isOpenRouter: Boolean,
        onUpdate: suspend (StreamChunkUpdate) -> Unit,
    ): StreamResult = withContext(Dispatchers.IO) {
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("stream", true)
            val msgsArr = JSONArray()
            messages.forEach { msgsArr.put(it.toJsonObject()) }
            put("messages", msgsArr)
            if (toolsJson != null && toolsJson.length() > 0) {
                put("tools", toolsJson)
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        if (isOpenRouter) {
            reqBuilder.header("X-Title", "Open Code")
            reqBuilder.header("HTTP-Referer", "https://opencode.android")
        }

        val call = client.newCall(reqBuilder.build())
        activeCall = call
        try {
            val response = call.execute()
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val rawErr = resp.body?.string().orEmpty()
                    val parsedMsg = parseErrorMessage(rawErr) ?: "HTTP ${resp.code}"
                    when (resp.code) {
                        429 -> throw ApiException("rate-limited (429): $parsedMsg", 429, isRateLimit = true)
                        402 -> throw ApiException("out of credits (402): $parsedMsg", 402, isRateLimit = true)
                        401 -> throw ApiException("API key rejected (401): $parsedMsg", 401, isInvalidKey = true)
                        403 -> throw ApiException(parsedMsg, 403, isHard = true)
                        else -> throw ApiException(parsedMsg, resp.code)
                    }
                }

                val source = resp.body?.source() ?: throw ApiException("Empty response stream")
                val contentBuilder = StringBuilder()
                val reasoningBuilder = StringBuilder()
                val callsList = mutableListOf<MutableToolCall>()
                val indexToSlot = mutableMapOf<Int, Int>()
                var usedModel = model
                var inThink = false
                var pendingTagBuffer = ""
                var usage = TokenUsage()

                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val rawLine = source.readUtf8Line() ?: break
                    val line = rawLine.trim()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val json = try {
                        JSONObject(data)
                    } catch (_: Exception) {
                        continue
                    }

                    if (json.has("error") && !json.isNull("error")) {
                        val errObj = json.optJSONObject("error")
                        val errMsg = errObj?.optCleanString("message").orEmpty().ifBlank { "Model error." }
                        val errCode = errObj?.optInt("code", 0) ?: 0
                        throw ApiException(
                            message = errMsg,
                            statusCode = errCode,
                            isRateLimit = errCode == 429 || errCode == 402,
                            isInvalidKey = errCode == 401,
                        )
                    }

                    val respModel = json.optCleanString("model", "")
                    if (respModel.isNotEmpty()) {
                        usedModel = respModel
                    }

                    json.optJSONObject("usage")?.let { u ->
                        val pt = u.optInt("prompt_tokens", 0)
                        val ct = u.optInt("completion_tokens", 0)
                        val tt = u.optInt("total_tokens", pt + ct)
                        if (pt > 0 || ct > 0 || tt > 0) {
                            usage = TokenUsage(promptTokens = pt, completionTokens = ct, totalTokens = tt)
                        }
                    }

                    val delta = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                        ?: continue

                    val reasoningDelta = when {
                        delta.has("reasoning") && !delta.isNull("reasoning") -> delta.optString("reasoning", "")
                        delta.has("reasoning_content") && !delta.isNull("reasoning_content") -> delta.optString("reasoning_content", "")
                        else -> ""
                    }
                    if (reasoningDelta.isNotEmpty()) {
                        reasoningBuilder.append(reasoningDelta)
                        onUpdate(StreamChunkUpdate(reasoningDelta = reasoningDelta, usedModel = usedModel))
                    }

                    val rawChunk = if (delta.has("content") && !delta.isNull("content")) {
                        delta.optString("content", "")
                    } else {
                        ""
                    }
                    if (rawChunk.isNotEmpty()) {
                        val combined = pendingTagBuffer + rawChunk
                        pendingTagBuffer = ""
                        // Hold back partial '<think' or '</think' tag at chunk boundary
                        val partialIdx = findPartialTagStart(combined)
                        val chunkToProcess = if (partialIdx >= 0) {
                            pendingTagBuffer = combined.substring(partialIdx)
                            combined.substring(0, partialIdx)
                        } else {
                            combined
                        }
                        if (chunkToProcess.isNotEmpty()) {
                            var cursor = 0
                            while (cursor < chunkToProcess.length) {
                                if (inThink) {
                                    val endIdx = chunkToProcess.indexOf("</think>", cursor)
                                    if (endIdx == -1) {
                                        val rPart = chunkToProcess.substring(cursor)
                                        reasoningBuilder.append(rPart)
                                        onUpdate(StreamChunkUpdate(reasoningDelta = rPart, usedModel = usedModel))
                                        cursor = chunkToProcess.length
                                    } else {
                                        val rPart = chunkToProcess.substring(cursor, endIdx)
                                        if (rPart.isNotEmpty()) {
                                            reasoningBuilder.append(rPart)
                                            onUpdate(StreamChunkUpdate(reasoningDelta = rPart, usedModel = usedModel))
                                        }
                                        inThink = false
                                        cursor = endIdx + "</think>".length
                                    }
                                } else {
                                    val startIdx = chunkToProcess.indexOf("<think>", cursor)
                                    if (startIdx == -1) {
                                        val cPart = chunkToProcess.substring(cursor)
                                        contentBuilder.append(cPart)
                                        onUpdate(StreamChunkUpdate(contentDelta = cPart, usedModel = usedModel))
                                        cursor = chunkToProcess.length
                                    } else {
                                        val cPart = chunkToProcess.substring(cursor, startIdx)
                                        if (cPart.isNotEmpty()) {
                                            contentBuilder.append(cPart)
                                            onUpdate(StreamChunkUpdate(contentDelta = cPart, usedModel = usedModel))
                                        }
                                        inThink = true
                                        cursor = startIdx + "<think>".length
                                    }
                                }
                            }
                        }
                    }

                    val tcArr = delta.optJSONArray("tool_calls")
                    if (tcArr != null) {
                        accumulateToolCalls(tcArr, callsList, indexToSlot)
                    }
                }

                if (pendingTagBuffer.isNotEmpty()) {
                    if (inThink) {
                        reasoningBuilder.append(pendingTagBuffer)
                        onUpdate(StreamChunkUpdate(reasoningDelta = pendingTagBuffer, usedModel = usedModel))
                    } else {
                        contentBuilder.append(pendingTagBuffer)
                        onUpdate(StreamChunkUpdate(contentDelta = pendingTagBuffer, usedModel = usedModel))
                    }
                }

                val toolCalls = finalizeToolCalls(callsList)

                StreamResult(
                    content = contentBuilder.toString(),
                    reasoning = reasoningBuilder.toString(),
                    toolCalls = toolCalls,
                    usedModel = usedModel,
                    usage = usage,
                )
            }
        } catch (e: IOException) {
            if (call.isCanceled()) throw e
            throw ApiException("cannot reach ${if (isOpenRouter) "openrouter.ai" else url} (${e.message ?: "network error"})")
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private fun findPartialTagStart(text: String): Int {
        val candidates = listOf("<think>", "</think>")
        for (tag in candidates) {
            for (len in (tag.length - 1) downTo 1) {
                if (text.endsWith(tag.substring(0, len))) {
                    return text.length - len
                }
            }
        }
        return -1
    }

    private fun parseErrorMessage(raw: String): String? {
        return try {
            val msg = JSONObject(raw).optJSONObject("error")?.optCleanString("message", "").orEmpty()
            msg.takeIf { it.isNotBlank() }?.take(500)
        } catch (_: Exception) {
            null
        }
    }

    private class MutableToolCall {
        var id: String = ""
        var name: String = ""
        val args = StringBuilder()
    }

    companion object {
        private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
            if (!has(key) || isNull(key)) return fallback
            return optString(key, fallback)
        }

        private fun accumulateToolCalls(
            tcArr: JSONArray,
            callsList: MutableList<MutableToolCall>,
            indexToSlot: MutableMap<Int, Int>,
        ) {
            for (i in 0 until tcArr.length()) {
                val tc = tcArr.optJSONObject(i) ?: continue
                val index = tc.optInt("index", i)
                val id = tc.optCleanString("id", "")
                var slot = indexToSlot[index]
                if (slot == null) {
                    callsList.add(MutableToolCall())
                    slot = callsList.lastIndex
                    indexToSlot[index] = slot
                } else if (id.isNotEmpty() && callsList[slot].id.isNotEmpty() && callsList[slot].id != id) {
                    callsList.add(MutableToolCall())
                    slot = callsList.lastIndex
                    indexToSlot[index] = slot
                }
                val entry = callsList[slot]
                if (id.isNotEmpty()) entry.id = id
                val fn = tc.optJSONObject("function") ?: continue
                val name = fn.optCleanString("name", "")
                if (name.isNotEmpty() && entry.name.isEmpty()) entry.name = name
                val args = when (val rawArgs = fn.opt("arguments")) {
                    null -> ""
                    JSONObject.NULL -> ""
                    is JSONObject -> rawArgs.toString()
                    else -> rawArgs.toString()
                }
                if (args.isNotEmpty()) entry.args.append(args)
            }
        }

        private fun finalizeToolCalls(callsList: List<MutableToolCall>): List<ToolCallPayload> {
            return callsList.mapIndexed { idx, v ->
                ToolCallPayload(
                    id = v.id.ifEmpty { "call_$idx" },
                    name = v.name,
                    argumentsJson = sanitizeToolArgumentsJson(v.args.toString()),
                )
            }.filter { it.name.isNotBlank() }
        }

        /**
         * Parses streamed SSE tool call delta chunks into a guaranteed valid JSON object string,
         * preventing "null{...}", empty strings, or concatenated objects from breaking follow-up turns.
         */
        fun parseStreamToolCallsFromLines(lines: List<String>): List<ToolCallPayload> {
            val callsList = mutableListOf<MutableToolCall>()
            val indexToSlot = mutableMapOf<Int, Int>()
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                val delta = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                val tcArr = delta.optJSONArray("tool_calls") ?: continue
                accumulateToolCalls(tcArr, callsList, indexToSlot)
            }
            return finalizeToolCalls(callsList)
        }

        fun sanitizeToolArgumentsJson(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "null") return "{}"
            while (trimmed.startsWith("null") && trimmed.length > 4 && (trimmed[4] == '{' || trimmed[4].isWhitespace())) {
                trimmed = trimmed.removePrefix("null").trimStart()
            }
            if (trimmed.isEmpty()) return "{}"
            try {
                val tok = org.json.JSONTokener(trimmed)
                val parsed = tok.nextValue()
                if (parsed is JSONObject && tok.nextClean() == '\u0000') {
                    return parsed.toString()
                }
            } catch (_: Exception) {
            }
            // Handle concatenated objects like `{}{"path":"a"}` by keeping the last valid JSON object
            var lastValid: String? = null
            var depth = 0
            var start = -1
            var inStr = false
            var escaped = false
            for (i in trimmed.indices) {
                val c = trimmed[i]
                if (inStr) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') inStr = false
                    continue
                }
                when (c) {
                    '"' -> inStr = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> {
                        if (depth > 0) depth--
                        if (depth == 0 && start >= 0) {
                            val candidate = trimmed.substring(start, i + 1)
                            try {
                                lastValid = JSONObject(candidate).toString()
                            } catch (_: Exception) {
                            }
                            start = -1
                        }
                    }
                }
            }
            return lastValid ?: "{}"
        }
    }
}

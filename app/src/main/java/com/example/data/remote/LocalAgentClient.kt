package com.example.data.remote

import com.example.data.model.optCleanString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentPingResult(
    val ok: Boolean,
    val projectName: String = "",
    val error: String = "",
)

data class AgentCommandResult(
    val code: Int = -1,
    val output: String = "",
    val timedOut: Boolean = false,
    val truncated: Boolean = false,
    val error: String? = null,
    val authFailed: Boolean = false,
)

class LocalAgentClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(310, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun ping(baseUrl: String, token: String): AgentPingResult = withContext(Dispatchers.IO) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return@withContext AgentPingResult(false, error = "Agent URL must start with http:// or https://")
        }
        if (token.isBlank()) {
            return@withContext AgentPingResult(false, error = "Paste the token printed by agent.py.")
        }
        try {
            val req = Request.Builder()
                .url("$cleanUrl/ping")
                .get()
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 401) {
                    return@withContext AgentPingResult(false, error = "Token rejected (401). Copy it again from the agent window.")
                }
                if (resp.code == 403) {
                    return@withContext AgentPingResult(false, error = "Agent rejected the Host/Origin header (403).")
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                if (json.optBoolean("ok", false)) {
                    AgentPingResult(true, projectName = json.optCleanString("name", "workspace").ifBlank { "workspace" })
                } else {
                    AgentPingResult(false, error = "Unexpected reply from the agent.")
                }
            }
        } catch (e: Exception) {
            AgentPingResult(
                false,
                error = "Could not reach agent at $cleanUrl (${e.message ?: "connection failed"}).",
            )
        }
    }

    suspend fun runCommand(
        baseUrl: String,
        token: String,
        command: String,
        timeoutSec: Int,
    ): AgentCommandResult = withContext(Dispatchers.IO) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        try {
            val payload = JSONObject()
                .put("command", command)
                .put("timeout", timeoutSec.coerceIn(1, 300))
            val req = Request.Builder()
                .url("$cleanUrl/run")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                if (resp.code == 401) {
                    return@withContext AgentCommandResult(
                        error = "The agent rejected the token. Reconnect with /agent.",
                        authFailed = true,
                    )
                }
                if (!resp.isSuccessful) {
                    val errMsg = json.optJSONObject("error")?.optCleanString("message", "")?.takeIf { it.isNotBlank() }
                        ?: "Agent answered ${resp.code}"
                    return@withContext AgentCommandResult(error = errMsg)
                }
                AgentCommandResult(
                    code = json.optInt("code", -1),
                    output = json.optCleanString("output", ""),
                    timedOut = json.optBoolean("timed_out", false),
                    truncated = json.optBoolean("truncated", false),
                )
            }
        } catch (e: Exception) {
            AgentCommandResult(error = "Could not reach local agent (${e.message ?: "error"}).")
        }
    }

    suspend fun cancel(baseUrl: String, token: String) = withContext(Dispatchers.IO) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        try {
            val req = Request.Builder()
                .url("$cleanUrl/cancel")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().close()
        } catch (_: Exception) {
        }
    }
}

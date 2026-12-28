package com.example.domain.sandbox

import com.example.data.model.OllamaConfig
import com.example.data.model.OllamaMode
import com.example.data.remote.OpenRouterClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

sealed interface OllamaCliAction {
    data class LaunchClaude(val model: String, val hostOverride: String? = null) : OllamaCliAction
    data class SaveApiKey(val apiKey: String) : OllamaCliAction
    data class SetHost(val mode: OllamaMode, val hostUrl: String) : OllamaCliAction
    data object Logout : OllamaCliAction
}

sealed interface ParsedOllamaCommand {
    data class LocalOutput(val exitCode: Int, val output: String, val action: OllamaCliAction? = null) : ParsedOllamaCommand
    data class ListModels(val hostOverride: String?) : ParsedOllamaCommand
    data class PullModel(val model: String, val hostOverride: String?) : ParsedOllamaCommand
    data class RunModel(val model: String, val prompt: String, val hostOverride: String?) : ParsedOllamaCommand
}

object OllamaCliHelper {

    const val VERSION = "0.9.0-android-client"

    val HELP_TEXT = """
        Ollama Client for Open Code ($VERSION)
        Connects to Ollama Cloud (https://ollama.com) or your custom Ollama server.

        Usage:
          ollama login <api-key>                     Save Ollama Cloud API key (encrypted)
          ollama host <url|cloud>                    Set custom server URL or reset to cloud
          ollama list                                List models from connected endpoint
          ollama run <model> [prompt]                Run a model prompt in the terminal
          ollama pull <model>                        Pull a model on your custom server
          ollama launch claude --model <model>       Switch main coding assistant to Ollama
          ollama status                              Show current provider & endpoint status
          ollama logout                              Remove saved Ollama API key
          ollama --version                           Show client version
    """.trimIndent()

    fun parseCommand(
        rawArgs: List<String>,
        env: Map<String, String> = emptyMap(),
        stdin: String = "",
        currentConfig: OllamaConfig,
    ): ParsedOllamaCommand {
        if (rawArgs.isEmpty()) {
            return ParsedOllamaCommand.LocalOutput(0, HELP_TEXT)
        }
        val args = rawArgs.toMutableList()
        var hostOverride: String? = env["OLLAMA_HOST"]?.takeIf { it.isNotBlank() }

        // Extract global --host flag if present
        val cleaned = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            when (val tok = args[i]) {
                "--host", "-H" -> {
                    hostOverride = args.getOrNull(++i)?.takeIf { it.isNotBlank() }
                }
                else -> if (tok.startsWith("--host=")) {
                    hostOverride = tok.removePrefix("--host=").takeIf { it.isNotBlank() }
                } else {
                    cleaned.add(tok)
                }
            }
            i++
        }
        if (cleaned.isEmpty()) {
            return ParsedOllamaCommand.LocalOutput(0, HELP_TEXT)
        }

        val sub = cleaned[0].lowercase()
        val rest = cleaned.drop(1)
        return when (sub) {
            "--version", "-v", "version" ->
                ParsedOllamaCommand.LocalOutput(0, "ollama version $VERSION (cloud + custom server)")

            "--help", "-h", "help" ->
                ParsedOllamaCommand.LocalOutput(0, HELP_TEXT)

            "status", "whoami" -> {
                val cfg = applyOverrides(currentConfig, hostOverride, env)
                val keyState = if (cfg.apiKey.isNotBlank()) "configured (encrypted)" else "not set"
                val text = buildString {
                    appendLine("Ollama mode:   ${cfg.mode.label}")
                    appendLine("Endpoint:      ${cfg.effectiveHost}")
                    appendLine("Default model: ${cfg.model}")
                    appendLine("API key:       $keyState")
                    append("Tip: run 'ollama launch claude --model ${cfg.model}' to start coding.")
                }
                ParsedOllamaCommand.LocalOutput(0, text)
            }

            "login", "signin" -> {
                val key = rest.firstOrNull()?.trim().orEmpty()
                    .ifBlank { env["OLLAMA_API_KEY"].orEmpty().trim() }
                if (key.isEmpty()) {
                    ParsedOllamaCommand.LocalOutput(
                        1,
                        "Usage: ollama login <api-key>\nGet a key from https://ollama.com/settings/keys and pass it here (stored encrypted in Android Keystore)."
                    )
                } else {
                    ParsedOllamaCommand.LocalOutput(
                        exitCode = 0,
                        output = "Saved Ollama API key securely (Android Keystore AES-256-GCM).\nNext: run 'ollama list' or 'ollama launch claude --model ${currentConfig.model}'.",
                        action = OllamaCliAction.SaveApiKey(key),
                    )
                }
            }

            "logout", "signout" -> {
                ParsedOllamaCommand.LocalOutput(
                    exitCode = 0,
                    output = "Cleared saved Ollama API key.",
                    action = OllamaCliAction.Logout,
                )
            }

            "host", "server", "endpoint" -> {
                val target = rest.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) {
                    ParsedOllamaCommand.LocalOutput(
                        0,
                        "Current endpoint: ${currentConfig.effectiveHost} (${currentConfig.mode.label})\nUsage: ollama host <http://host:11434|cloud>"
                    )
                } else if (target.equals("cloud", ignoreCase = true) || target.equals("https://ollama.com", ignoreCase = true)) {
                    ParsedOllamaCommand.LocalOutput(
                        exitCode = 0,
                        output = "Switched Ollama endpoint to Ollama Cloud (https://ollama.com).",
                        action = OllamaCliAction.SetHost(OllamaMode.CLOUD, OllamaConfig.DEFAULT_CLOUD_HOST),
                    )
                } else {
                    val normalized = OllamaConfig.normalizeHost(target)
                    ParsedOllamaCommand.LocalOutput(
                        exitCode = 0,
                        output = "Switched Ollama endpoint to Custom Server: $normalized\nRun 'ollama list' to verify connection.",
                        action = OllamaCliAction.SetHost(OllamaMode.CUSTOM, normalized),
                    )
                }
            }

            "list", "ls", "tags" ->
                ParsedOllamaCommand.ListModels(hostOverride = hostOverride)

            "pull" -> {
                val model = rest.firstOrNull { !it.startsWith("-") }?.trim().orEmpty()
                if (model.isEmpty()) {
                    ParsedOllamaCommand.LocalOutput(1, "Usage: ollama pull <model>")
                } else {
                    ParsedOllamaCommand.PullModel(model = model, hostOverride = hostOverride)
                }
            }

            "launch" -> {
                val target = rest.firstOrNull()?.lowercase().orEmpty()
                if (target != "claude" && target != "code" && target != "opencode") {
                    ParsedOllamaCommand.LocalOutput(
                        1,
                        "Usage: ollama launch claude --model <model>\nExample: ollama launch claude --model ${OllamaConfig.DEFAULT_MODEL}"
                    )
                } else {
                    val model = extractFlagValue(rest.drop(1), listOf("--model", "-m"))
                        ?: rest.drop(1).firstOrNull { !it.startsWith("-") }
                        ?: currentConfig.model.ifBlank { OllamaConfig.DEFAULT_MODEL }
                    val cfg = applyOverrides(currentConfig, hostOverride, env)
                    val note = if (cfg.mode == OllamaMode.CLOUD && cfg.apiKey.isBlank()) {
                        "\nNote: no Ollama Cloud API key set yet — run 'ollama login <key>' or paste it in /ollama to send requests."
                    } else ""
                    ParsedOllamaCommand.LocalOutput(
                        exitCode = 0,
                        output = "Launching Open Code with Ollama (${cfg.effectiveHost}) · model: $model$note",
                        action = OllamaCliAction.LaunchClaude(model = model.trim(), hostOverride = hostOverride),
                    )
                }
            }

            "use" -> {
                val model = rest.firstOrNull()?.trim().orEmpty()
                if (model.isEmpty()) {
                    ParsedOllamaCommand.LocalOutput(1, "Usage: ollama use <model>")
                } else {
                    ParsedOllamaCommand.LocalOutput(
                        exitCode = 0,
                        output = "Switched main coding assistant to Ollama model: $model",
                        action = OllamaCliAction.LaunchClaude(model = model, hostOverride = hostOverride),
                    )
                }
            }

            "run" -> {
                val model = rest.firstOrNull { !it.startsWith("-") }?.trim().orEmpty()
                if (model.isEmpty()) {
                    ParsedOllamaCommand.LocalOutput(
                        1,
                        "Usage: ollama run <model> [prompt]\nExample: ollama run ${OllamaConfig.DEFAULT_MODEL} \"Write a Python regex for emails\""
                    )
                } else {
                    val modelIdx = rest.indexOfFirst { it == model }
                    val trailingPrompt = rest.drop(modelIdx + 1).joinToString(" ").trim()
                    val prompt = trailingPrompt.ifBlank { stdin.trim() }
                    if (prompt.isEmpty()) {
                        ParsedOllamaCommand.LocalOutput(
                            0,
                            "Model '$model' ready on ${applyOverrides(currentConfig, hostOverride, env).effectiveHost}.\n" +
                                "Run a one-shot prompt:\n  ollama run $model \"your prompt here\"\n" +
                                "Or launch the full coding chat with this model:\n  ollama launch claude --model $model"
                        )
                    } else {
                        ParsedOllamaCommand.RunModel(
                            model = model,
                            prompt = prompt,
                            hostOverride = hostOverride,
                        )
                    }
                }
            }

            else -> ParsedOllamaCommand.LocalOutput(
                1,
                "Unknown ollama command '$sub'. Run 'ollama --help' for supported commands."
            )
        }
    }

    fun applyOverrides(
        base: OllamaConfig,
        hostOverride: String?,
        env: Map<String, String> = emptyMap(),
    ): OllamaConfig {
        val envKey = env["OLLAMA_API_KEY"]?.trim().takeUnless { it.isNullOrEmpty() }
        val apiKey = envKey ?: base.apiKey
        return if (!hostOverride.isNullOrBlank()) {
            val normalized = OllamaConfig.normalizeHost(hostOverride)
            val mode = if (normalized.equals(OllamaConfig.DEFAULT_CLOUD_HOST, ignoreCase = true)) {
                OllamaMode.CLOUD
            } else {
                OllamaMode.CUSTOM
            }
            base.copy(mode = mode, hostUrl = normalized, apiKey = apiKey)
        } else {
            base.copy(apiKey = apiKey)
        }
    }

    private fun extractFlagValue(args: List<String>, flags: List<String>): String? {
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a in flags) {
                return args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() }
            }
            for (f in flags) {
                if (a.startsWith("$f=")) {
                    return a.removePrefix("$f=").trim().takeIf { it.isNotEmpty() }
                }
            }
            i++
        }
        return null
    }

    fun pullCustomServerModel(config: OllamaConfig, model: String): ToolExecOutput {
        if (config.mode == OllamaMode.CLOUD || model.endsWith("-cloud") || model.endsWith(":cloud")) {
            return ToolExecOutput(
                0,
                "Cloud model '$model' runs remotely on ${config.effectiveHost} — no local download needed.\n" +
                    "Run it directly with:\n  ollama run $model \"hello\"\n" +
                    "or switch the coding assistant:\n  ollama launch claude --model $model"
            )
        }
        return try {
            val http = okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val bodyJson = JSONObject().put("name", model).put("stream", false)
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val reqBuilder = okhttp3.Request.Builder()
                .url("${config.nativeApiBaseUrl()}/pull")
                .post(bodyJson.toString().toRequestBody(mediaType))
                .header("Content-Type", "application/json")
            if (config.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    ToolExecOutput(1, "ollama pull failed (HTTP ${resp.code}): ${raw.take(300)}")
                } else {
                    ToolExecOutput(0, "Pull response from ${config.effectiveHost}: ${raw.ifBlank { "success" }.take(300)}")
                }
            }
        } catch (e: Exception) {
            ToolExecOutput(1, "ollama pull failed: ${e.message ?: "cannot reach ${config.effectiveHost}"}")
        }
    }

    suspend fun formatListOutput(client: OpenRouterClient, config: OllamaConfig): ToolExecOutput {
        val res = client.listOllamaModels(config)
        return res.fold(
            onSuccess = { models ->
                if (models.isEmpty()) {
                    ToolExecOutput(0, "No models returned by ${config.effectiveHost}.")
                } else {
                    val sb = StringBuilder("Models on ${config.effectiveHost} (${models.size}):\n")
                    models.take(50).forEach { m -> sb.appendLine("  $m") }
                    if (models.size > 50) sb.appendLine("  …and ${models.size - 50} more")
                    ToolExecOutput(0, sb.toString().trimEnd())
                }
            },
            onFailure = { err ->
                ToolExecOutput(1, err.message ?: "Failed to list models from ${config.effectiveHost}")
            }
        )
    }
}

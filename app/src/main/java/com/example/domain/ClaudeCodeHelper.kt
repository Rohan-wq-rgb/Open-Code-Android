package com.example.domain

import com.example.data.model.ApiMessage
import com.example.data.model.PermissionMode
import com.example.data.model.TodoItem
import com.example.data.model.TokenUsage
import com.example.data.model.TurnBlock
import com.example.data.model.TurnUi

data class SlashCommandSpec(
    val command: String,
    val argsHint: String = "",
    val description: String,
)

object ClaudeCodeHelper {

    val SLASH_COMMANDS: List<SlashCommandSpec> = listOf(
        SlashCommandSpec("/plan", "[prompt]", "Switch to read-only plan mode or plan a task"),
        SlashCommandSpec("/mode", "[default|edits|plan]", "Cycle or set file edit approval mode"),
        SlashCommandSpec("/diff", "", "Show unified diff of all edits in this session"),
        SlashCommandSpec("/compact", "[focus]", "Summarize older turns to free context space"),
        SlashCommandSpec("/context", "", "Inspect context window and token usage breakdown"),
        SlashCommandSpec("/status", "", "Show model, mode, workspace, memory, and sandbox"),
        SlashCommandSpec("/init", "", "Inspect workspace and create starter CLAUDE.md"),
        SlashCommandSpec("/memory", "[note]", "View, edit, or append a note to CLAUDE.md"),
        SlashCommandSpec("/export", "", "Copy the conversation transcript as Markdown"),
        SlashCommandSpec("/btw", "<question>", "Ask a side question without modifying history"),
        SlashCommandSpec("/model", "[id]", "View or switch the active model"),
        SlashCommandSpec("/ollama", "[model]", "Configure Ollama Cloud / custom server & launch model"),
        SlashCommandSpec("/freemodel", "[model]", "Configure FreeModel.in API key & model"),
        SlashCommandSpec("/provider", "[openrouter|ollama|freemodel]", "Switch active coding assistant provider"),
        SlashCommandSpec("/folder", "", "Connect Google Files folder or built-in workspace"),
        SlashCommandSpec("/term", "", "Open Android sandbox terminal (python, java/sdk, node, ollama)"),
        SlashCommandSpec("/key", "", "Manage OpenRouter API keys"),
        SlashCommandSpec("/brain", "", "Configure fallback Ollama / OpenAI endpoint"),
        SlashCommandSpec("/github", "", "Configure read-only GitHub repository tools"),
        SlashCommandSpec("/agent", "", "Connect to remote agent.py runner"),
        SlashCommandSpec("/history", "[query]", "Search and reopen saved chats"),
        SlashCommandSpec("/backup", "", "Google Sign-In cloud sync & export/import data (.json)"),
        SlashCommandSpec("/login", "", "Sign in with Google to sync & restore chats"),
        SlashCommandSpec("/import", "", "Attach code, text, or image files"),
        SlashCommandSpec("/clear", "", "Start a fresh conversation"),
        SlashCommandSpec("/help", "", "Show command reference"),
        SlashCommandSpec("/hack", "", "Open Ghostshell hacking overlay"),
    )

    fun filterSlashCommands(draft: String): List<SlashCommandSpec> {
        val trimmed = draft.trimStart()
        if (!trimmed.startsWith("/") || trimmed.contains(' ') || trimmed.contains('\n')) {
            return emptyList()
        }
        val query = trimmed.lowercase()
        return SLASH_COMMANDS.filter { it.command.startsWith(query) }.take(8)
    }

    /**
     * Detects an active `@partial/path` token at the end of the composer text.
     * Returns the partial query (without `@`) or null if none is active.
     */
    fun findActiveAtQuery(draft: String): String? {
        if (draft.isEmpty()) return null
        val match = Regex("""(?:^|\s)@([^\s@]*)$""").find(draft) ?: return null
        return match.groupValues[1]
    }

    fun replaceActiveAtQuery(draft: String, selectedPath: String): String {
        val regex = Regex("""(^|\s)@([^\s@]*)$""")
        return regex.replace(draft) { mr ->
            "${mr.groupValues[1]}@$selectedPath "
        }
    }

    fun extractMentionedPaths(text: String, knownFiles: List<String>, maxCount: Int = 5): List<String> {
        if (knownFiles.isEmpty()) return emptyList()
        val knownSet = knownFiles.toHashSet()
        val found = linkedSetOf<String>()
        val rx = Regex("""(?:^|\s)@([A-Za-z0-9_.\-/]+)""")
        for (m in rx.findAll(text)) {
            if (found.size >= maxCount) break
            val candidate = m.groupValues[1].trimStart('/')
            if (candidate in knownSet) {
                found.add(candidate)
            } else {
                val suffixMatch = knownFiles.firstOrNull {
                    it.equals(candidate, ignoreCase = true) || it.endsWith("/$candidate", ignoreCase = true)
                }
                if (suffixMatch != null) found.add(suffixMatch)
            }
        }
        return found.toList()
    }

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        return (text.length / 4.0).toInt().coerceAtLeast(1)
    }

    fun formatTokenCount(count: Int): String {
        return when {
            count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000.0)
            count >= 1_000 -> String.format("%.1fk", count / 1_000.0)
            else -> count.toString()
        }
    }

    fun buildStarterClaudeMd(
        workspaceName: String,
        files: List<String>,
        manifestSnippets: Map<String, String>,
    ): String {
        val extCounts = files
            .map { it.substringAfterLast('.', "").lowercase() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(6)

        val stacks = mutableListOf<String>()
        if (files.any { it.endsWith(".py") } || manifestSnippets.containsKey("requirements.txt") || manifestSnippets.containsKey("pyproject.toml")) {
            stacks.add("Python (test in `/term` with `python3` and `pip`)")
        }
        if (files.any { it.endsWith(".js") || it.endsWith(".ts") || it.endsWith(".tsx") } || manifestSnippets.containsKey("package.json")) {
            stacks.add("JavaScript / Node (`node` available in `/term`)")
        }
        if (files.any { it.endsWith(".kt") || it.endsWith(".kts") } || manifestSnippets.containsKey("build.gradle.kts")) {
            stacks.add("Kotlin / Gradle")
        }
        if (files.any { it.endsWith(".java") }) stacks.add("Java")
        if (files.any { it.endsWith(".rs") }) stacks.add("Rust")
        if (files.any { it.endsWith(".go") }) stacks.add("Go")
        if (files.any { it.endsWith(".html") || it.endsWith(".css") }) stacks.add("Web (HTML/CSS)")
        if (stacks.isEmpty()) stacks.add("General workspace")

        val sb = StringBuilder()
        sb.appendLine("# CLAUDE.md — $workspaceName")
        sb.appendLine()
        sb.appendLine("Project guide loaded automatically into every Open Code session.")
        sb.appendLine("Edit via `/memory` or directly in your workspace folder.")
        sb.appendLine()
        sb.appendLine("## Stack & Environment")
        stacks.forEach { sb.appendLine("- $it") }
        if (extCounts.isNotEmpty()) {
            sb.appendLine("- File mix: ${extCounts.joinToString(", ") { ".${it.key} (${it.value})" }}")
        }
        sb.appendLine()
        sb.appendLine("## Workspace Layout (${files.size} files)")
        if (files.isEmpty()) {
            sb.appendLine("- *(empty workspace — ready for new files)*")
        } else {
            files.take(25).forEach { sb.appendLine("- `$it`") }
            if (files.size > 25) sb.appendLine("- … and ${files.size - 25} more files")
        }
        if (manifestSnippets.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("## Detected Manifests")
            manifestSnippets.forEach { (name, content) ->
                val summary = content.lines().filter { it.isNotBlank() }.take(8).joinToString(" | ").take(240)
                sb.appendLine("- **$name**: $summary")
            }
        }
        sb.appendLine()
        sb.appendLine("## Working Rules")
        sb.appendLine("- Read files with `read_file` before modifying them.")
        sb.appendLine("- Prefer surgical `edit_file` updates over full-file rewrites when modifying existing files.")
        sb.appendLine("- Use `glob_files` and `grep_files` to locate symbols across the codebase.")
        sb.appendLine("- Track multi-step tasks with `todo_write` and verify changes with `run_command` when applicable.")
        return sb.toString().trimEnd() + "\n"
    }

    fun buildStatusReport(
        modelId: String,
        permissionMode: PermissionMode,
        folderConnected: Boolean,
        folderName: String,
        fileCount: Int,
        changedFileCount: Int,
        claudeMdPresent: Boolean,
        todos: List<TodoItem>,
        usage: TokenUsage,
        keyCount: Int,
        agentConnected: Boolean,
        agentProject: String,
        githubConfigured: Boolean,
        sandboxInstalled: List<String>,
    ): String {
        val completedTodos = todos.count { it.status == "completed" }
        return buildString {
            appendLine("**Session Status (v${com.example.BuildConfig.VERSION_NAME})**")
            appendLine()
            appendLine("- **Model:** `$modelId`")
            appendLine("- **Permission Mode:** `${permissionMode.label}` (${permissionMode.description})")
            appendLine(
                "- **Workspace:** " + if (folderConnected) {
                    "`$folderName` ($fileCount indexed files, $changedFileCount modified this session)"
                } else {
                    "not connected (run `/folder`)"
                }
            )
            appendLine("- **CLAUDE.md Memory:** ${if (claudeMdPresent) "loaded" else "not found (run `/init` to create)"}")
            appendLine("- **OpenRouter Keys:** $keyCount configured")
            appendLine("- **Tokens Used:** ${formatTokenCount(usage.totalTokens)} total (${formatTokenCount(usage.promptTokens)} in · ${formatTokenCount(usage.completionTokens)} out)")
            if (todos.isNotEmpty()) {
                appendLine("- **Tasks:** $completedTodos/${todos.size} completed")
            }
            if (sandboxInstalled.isNotEmpty()) {
                appendLine("- **Sandbox Packages:** ${sandboxInstalled.joinToString(", ") { "`$it`" }}")
            }
            if (agentConnected) {
                appendLine("- **Remote Agent:** connected to `$agentProject`")
            }
            if (githubConfigured) {
                appendLine("- **GitHub:** read-only PAT active")
            }
        }.trimEnd()
    }

    fun buildContextReport(
        modelId: String,
        systemPrompt: String?,
        claudeMdContent: String,
        history: List<ApiMessage>,
        lastPromptTokens: Int,
        sessionUsage: TokenUsage,
        contextLimit: Int = 128_000,
    ): String {
        val systemTokens = estimateTokens(systemPrompt.orEmpty())
        val memoryTokens = estimateTokens(claudeMdContent)
        val userTokens = history.filter { it.role == "user" }.sumOf { estimateTokens(it.plainText()) }
        val assistantTokens = history.filter { it.role == "assistant" }.sumOf {
            estimateTokens(it.plainText()) + it.toolCalls.sumOf { tc -> estimateTokens(tc.name + tc.argumentsJson) }
        }
        val toolTokens = history.filter { it.role == "tool" }.sumOf { estimateTokens(it.plainText()) }
        val estimatedTotal = (systemTokens + userTokens + assistantTokens + toolTokens).coerceAtLeast(lastPromptTokens)
        val pct = ((estimatedTotal * 100.0) / contextLimit).coerceIn(0.0, 100.0)
        val filled = (pct / 5.0).toInt().coerceIn(0, 20)
        val bar = "█".repeat(filled) + "░".repeat(20 - filled)

        return buildString {
            appendLine("**Context Window Usage**")
            appendLine()
            appendLine("`[$bar]` **${String.format("%.1f", pct)}%** (${formatTokenCount(estimatedTotal)} / ${formatTokenCount(contextLimit)} est. tokens on `$modelId`)")
            appendLine()
            appendLine("- **System + Tools:** ~${formatTokenCount((systemTokens - memoryTokens).coerceAtLeast(0))} tok")
            appendLine("- **CLAUDE.md Memory:** ~${formatTokenCount(memoryTokens)} tok")
            appendLine("- **User Messages (${history.count { it.role == "user" }}):** ~${formatTokenCount(userTokens)} tok")
            appendLine("- **Assistant Turns (${history.count { it.role == "assistant" }}):** ~${formatTokenCount(assistantTokens)} tok")
            appendLine("- **Tool Outputs (${history.count { it.role == "tool" }}):** ~${formatTokenCount(toolTokens)} tok")
            appendLine("- **Cumulative Session API Usage:** ${formatTokenCount(sessionUsage.totalTokens)} tok")
            appendLine()
            append("Tip: Run `/compact` to summarize older turns when context grows large.")
        }
    }

    fun buildExtractiveSummary(messages: List<ApiMessage>, focus: String): String {
        val sb = StringBuilder()
        sb.appendLine("Compacted summary of ${messages.size} earlier messages:")
        if (focus.isNotBlank()) {
            sb.appendLine("Focus: $focus")
        }
        var count = 0
        for (m in messages) {
            if (m.role == "user" || m.role == "assistant") {
                val snippet = m.plainText().replace(Regex("\\s+"), " ").trim()
                if (snippet.isNotEmpty()) {
                    val tag = if (m.role == "user") "User" else "Assistant"
                    sb.appendLine("- **$tag:** ${snippet.take(180)}${if (snippet.length > 180) "…" else ""}")
                    count++
                }
                if (m.toolCalls.isNotEmpty()) {
                    sb.appendLine("- **Tools called:** ${m.toolCalls.joinToString(", ") { it.name }}")
                }
                if (count >= 12) break
            }
        }
        return sb.toString().trimEnd()
    }

    fun formatConversationAsMarkdown(
        turns: List<TurnUi>,
        modelId: String,
        folderName: String,
    ): String {
        return buildString {
            appendLine("# Open Code Session Export")
            appendLine("- Model: `$modelId`")
            appendLine("- Workspace: `$folderName`")
            appendLine()
            for ((idx, turn) in turns.withIndex()) {
                appendLine("## Turn ${idx + 1}")
                appendLine("> ${turn.userPrompt}")
                appendLine()
                for (block in turn.blocks) {
                    when (block) {
                        is TurnBlock.ThinkingBlock -> {
                            appendLine("<details><summary>Thinking</summary>")
                            appendLine()
                            appendLine(block.text)
                            appendLine("</details>")
                            appendLine()
                        }
                        is TurnBlock.ToolActionBlock -> {
                            appendLine("- **Tool `${block.toolName}`** (`${block.argsSummary}`): ${block.resultSummary.replace("\n", " / ")}")
                        }
                        is TurnBlock.TodoListBlock -> {
                            block.items.forEach { todo ->
                                val mark = when (todo.status) {
                                    "completed" -> "[x]"
                                    "in_progress" -> "[~]"
                                    else -> "[ ]"
                                }
                                appendLine("- $mark ${todo.content}")
                            }
                        }
                        is TurnBlock.AssistantMarkdownBlock -> {
                            if (block.content.isNotBlank()) {
                                appendLine()
                                appendLine(block.content)
                                appendLine()
                            }
                        }
                        is TurnBlock.WriteApprovalBlock, is TurnBlock.CommandApprovalBlock -> Unit
                    }
                }
                if (turn.metaText.isNotEmpty()) {
                    appendLine("_${turn.metaText}_")
                    appendLine()
                }
            }
        }.trimEnd()
    }
}

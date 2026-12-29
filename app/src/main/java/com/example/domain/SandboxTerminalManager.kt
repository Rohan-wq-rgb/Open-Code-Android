package com.example.domain

import android.content.Context
import com.example.domain.sandbox.AndroidSdkHelper
import com.example.domain.sandbox.OllamaCliAction
import com.example.domain.sandbox.PythonZipModule
import com.example.domain.sandbox.SandboxToolkit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SandboxExecResult(
    val code: Int,
    val output: String,
    val timedOut: Boolean,
    val truncated: Boolean,
    val error: String? = null,
    val pendingActions: List<OllamaCliAction> = emptyList(),
)

data class OllamaTerminalReply(
    val code: Int,
    val output: String,
    val action: OllamaCliAction? = null,
)

class SandboxTerminalManager(
    private val context: Context,
    private val workspaceManager: WorkspaceManager? = null,
    private val ollamaExecutor: (suspend (args: List<String>, env: Map<String, String>, stdin: String) -> OllamaTerminalReply)? = null,
    private val remoteAgentExecutor: (suspend (command: String, timeoutSeconds: Int) -> SandboxExecResult?)? = null,
    private val isRemoteAgentConnected: () -> Boolean = { false },
) {

    private val lock = Any()
    private val envRoot = File(context.filesDir, "sandbox_env")
    private val toolkit = SandboxToolkit(envRoot)
    private var rootSessionDir: File? = null
    private var currentDir: File? = null

    fun ensureSession(): File {
        synchronized(lock) {
            val existing = currentDir
            if (existing != null && existing.exists()) return existing
            val base = File(context.filesDir, "sandbox_home")
            if (!base.exists()) base.mkdirs()
            val dir = File(base, "default").apply { mkdirs() }
            rootSessionDir = dir
            currentDir = dir
            return dir
        }
    }

    fun resetSession(): File {
        synchronized(lock) {
            val base = File(context.filesDir, "sandbox_home")
            rootSessionDir?.deleteRecursively()
            val fresh = File(base, "session_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
            rootSessionDir = fresh
            currentDir = fresh
            return fresh
        }
    }

    fun installedPackageIds(): List<String> = toolkit.installedPackageIds()

    fun isPackageInstalled(pkgId: String): Boolean = toolkit.isInstalled(pkgId)

    fun closeSession() {
        synchronized(lock) {
            currentDir = null
        }
    }

    suspend fun runCommand(command: String, timeoutSeconds: Int = 60): SandboxExecResult = withContext(Dispatchers.IO) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            return@withContext SandboxExecResult(-1, "", false, false, error = "command is required.")
        }
        if (trimmed.length > 8000) {
            return@withContext SandboxExecResult(-1, "", false, false, error = "command is longer than 8000 characters.")
        }

        val dir = ensureSession()
        val syncRoot = rootSessionDir ?: dir
        val timeout = timeoutSeconds.coerceIn(1, 120).toLong()

        try {
            val beforeSnapshot = if (workspaceManager?.isConnected == true) {
                workspaceManager.syncWorkspaceToDir(syncRoot)
            } else {
                emptyMap()
            }

            val prehandledHeredoc = tryHandleHeredocWrite(trimmed, dir, timeout)
                ?: tryHandleCommandHeredoc(trimmed, timeout)
            if (prehandledHeredoc != null) {
                if (workspaceManager?.isConnected == true) {
                    pushChangesToWorkspace(syncRoot, beforeSnapshot)
                }
                return@withContext prehandledHeredoc
            }

            val (lastCode, combinedText, anyTimedOut, actions) = executeChainString(trimmed, timeout)

            if (workspaceManager?.isConnected == true) {
                pushChangesToWorkspace(syncRoot, beforeSnapshot)
            }

            val (capped, truncated) = capOutput(combinedText)
            SandboxExecResult(
                code = lastCode,
                output = capped,
                timedOut = anyTimedOut,
                truncated = truncated,
                pendingActions = actions,
            )
        } catch (e: Exception) {
            SandboxExecResult(-1, "", false, false, error = e.message ?: "Failed to execute command")
        }
    }

    private data class ChainResult(
        val code: Int,
        val output: String,
        val timedOut: Boolean,
        val actions: List<OllamaCliAction>,
    )

    private suspend fun executeChainString(cmdStr: String, timeout: Long): ChainResult {
        val combined = StringBuilder()
        val collectedActions = mutableListOf<OllamaCliAction>()
        var lastCode = 0
        var anyTimedOut = false

        val chain = splitCommandChain(cmdStr)
        for ((connector, segment) in chain) {
            if (connector == "&&" && lastCode != 0) continue
            if (connector == "||" && lastCode == 0) continue
            val step = executePipelineSegment(segment, timeout)
            if (step.output.isNotEmpty()) {
                if (combined.isNotEmpty() && !combined.endsWith("\n")) combined.append('\n')
                combined.append(step.output)
            }
            if (step.pendingActions.isNotEmpty()) {
                collectedActions.addAll(step.pendingActions)
            }
            lastCode = step.code
            if (step.timedOut) {
                anyTimedOut = true
                break
            }
        }
        return ChainResult(lastCode, combined.toString(), anyTimedOut, collectedActions)
    }

    private suspend fun pushChangesToWorkspace(
        syncRoot: File,
        beforeSnapshot: Map<String, ByteArray>,
        maxBytesPerFile: Int = 1_048_576,
    ) {
        val wm = workspaceManager ?: return
        val dirsCreated = mutableListOf<String>()
        val filesToWrite = mutableListOf<Pair<String, ByteArray>>()

        fun scan(dir: File, prefix: String, depth: Int) {
            if (depth > 5) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.name == ".git" || child.name == "node_modules" || child.name == ".tmp") continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    if (child.listFiles().isNullOrEmpty()) dirsCreated.add(rel)
                    scan(child, rel, depth + 1)
                } else if (child.isFile && child.length() <= maxBytesPerFile) {
                    val bytes = child.readBytes()
                    val prev = beforeSnapshot[rel]
                    if (prev == null || !prev.contentEquals(bytes)) {
                        filesToWrite.add(rel to bytes)
                    }
                }
            }
        }

        scan(syncRoot, "", 0)
        for (d in dirsCreated) wm.createDirectory(d)
        for ((rel, bytes) in filesToWrite) wm.writeBytes(rel, bytes)
    }

    private suspend fun tryHandleHeredocWrite(cmd: String, dir: File, timeoutSec: Long): SandboxExecResult? {
        val headerRegex = Regex("""^cat\s+<<-?\s*['"]?([A-Za-z0-9_]+)['"]?\s*(>>?)\s*("(?:[^"\\]|\\.)*"|'(?:[^']*)'|\S+)([^\n]*)\n([\s\S]*)$""")
        val m = headerRegex.matchEntire(cmd) ?: return null
        val marker = m.groupValues[1]
        val redir = m.groupValues[2]
        val targetPath = unquoteToken(m.groupValues[3])
        val headerRest = m.groupValues[4].trim()
        val restLines = m.groupValues[5].lines()

        var endIdx = -1
        var markerLineTail = ""
        for (idx in restLines.indices) {
            val t = restLines[idx].trim()
            if (t == marker) {
                endIdx = idx
                break
            }
            if (t.startsWith(marker) && t.length > marker.length) {
                val nextCh = t[marker.length]
                if (nextCh.isWhitespace() || nextCh == '&' || nextCh == ';' || nextCh == '|') {
                    endIdx = idx
                    markerLineTail = t.substring(marker.length).trim()
                    break
                }
            }
        }
        if (endIdx < 0) return null

        val content = restLines.take(endIdx).joinToString("\n") + "\n"
        val file = resolveSafeDir(dir, targetPath) ?: return SandboxExecResult(1, "Permission denied: $targetPath", false, false)
        file.parentFile?.mkdirs()
        if (redir == ">>") file.appendText(content) else file.writeText(content)

        val trailingParts = buildList {
            stripLeadingSuccessConnector(headerRest)?.let { if (it.isNotEmpty()) add(it) }
            stripLeadingSuccessConnector(markerLineTail)?.let { if (it.isNotEmpty()) add(it) }
            val afterLines = restLines.drop(endIdx + 1).joinToString("\n").trim()
            if (afterLines.isNotEmpty()) add(afterLines)
        }
        val trailing = trailingParts.joinToString("\n")
        if (trailing.isEmpty()) {
            return SandboxExecResult(0, "", false, false)
        }
        val (lastCode, combinedText, anyTimedOut, actions) = executeChainString(trailing, timeoutSec)
        val (capped, truncated) = capOutput(combinedText)
        return SandboxExecResult(lastCode, capped, anyTimedOut, truncated, pendingActions = actions)
    }

    private suspend fun tryHandleCommandHeredoc(cmd: String, timeoutSec: Long): SandboxExecResult? {
        // Support: python3 << 'EOF'\n...\nEOF  |  python3 - << 'EOF'...  |  cat << 'EOF' | python3
        // Also allow optional leading chain like: pkg install python && python3 << 'EOF'\n...\nEOF
        val firstNewline = cmd.indexOf('\n')
        if (firstNewline < 0) return null
        val firstLine = cmd.substring(0, firstNewline)
        if (!firstLine.contains("<<")) return null

        val chainBeforeNewline = splitCommandChain(firstLine)
        if (chainBeforeNewline.isEmpty()) return null
        val prefixChain = chainBeforeNewline.dropLast(1)
        val (lastConn, heredocLine) = chainBeforeNewline.last()

        val catPipeRegex = Regex("""^cat\s+<<-?\s*['"]?([A-Za-z0-9_]+)['"]?\s*\|\s*(.+)$""")
        val directCmdRegex = Regex("""^(.+?)\s+<<-?\s*['"]?([A-Za-z0-9_]+)['"]?(?:\s*(>>?)\s*("(?:[^"\\]|\\.)*"|'(?:[^']*)'|\S+))?(.*)$""")

        val marker: String
        val targetPipeline: String
        val trailingHeader: String
        val catMatch = catPipeRegex.matchEntire(heredocLine)
        if (catMatch != null) {
            marker = catMatch.groupValues[1]
            targetPipeline = catMatch.groupValues[2].trim()
            trailingHeader = ""
        } else {
            val dirMatch = directCmdRegex.matchEntire(heredocLine) ?: return null
            val cmdPart = dirMatch.groupValues[1].trim()
            marker = dirMatch.groupValues[2]
            val redirOp = dirMatch.groupValues[3]
            val redirTarget = dirMatch.groupValues[4]
            val restOnLine = dirMatch.groupValues[5].trim()
            val redirSuffix = if (redirOp.isNotEmpty() && redirTarget.isNotEmpty()) " $redirOp $redirTarget" else ""
            targetPipeline = cmdPart + redirSuffix
            trailingHeader = restOnLine
        }

        // Only intercept here if targetPipeline targets a built-in sandbox tool (like python3/node/sqlite3/jq)
        val firstTargetCmd = tokenizeShellArgs(splitOutsideQuotes(targetPipeline, '|').firstOrNull().orEmpty())
            .dropWhile { ENV_ASSIGN_REGEX.matches(it) }
            .firstOrNull().orEmpty()
        if (toolkit.resolvePackageForCommand(firstTargetCmd) == null) return null

        val restLines = cmd.substring(firstNewline + 1).lines()
        var endIdx = -1
        var markerLineTail = ""
        for (idx in restLines.indices) {
            val t = restLines[idx].trim()
            if (t == marker) {
                endIdx = idx
                break
            }
            if (t.startsWith(marker) && t.length > marker.length) {
                val nextCh = t[marker.length]
                if (nextCh.isWhitespace() || nextCh == '&' || nextCh == ';' || nextCh == '|') {
                    endIdx = idx
                    markerLineTail = t.substring(marker.length).trim()
                    break
                }
            }
        }
        if (endIdx < 0) return null

        val bodyContent = restLines.take(endIdx).joinToString("\n")
        val combined = StringBuilder()
        var lastCode = 0
        var anyTimedOut = false

        for ((connector, segment) in prefixChain) {
            if (connector == "&&" && lastCode != 0) continue
            if (connector == "||" && lastCode == 0) continue
            val step = executePipelineSegment(segment, timeoutSec)
            if (step.output.isNotEmpty()) {
                if (combined.isNotEmpty() && !combined.endsWith("\n")) combined.append('\n')
                combined.append(step.output)
            }
            lastCode = step.code
            if (step.timedOut) { anyTimedOut = true; break }
        }

        val shouldRunTarget = !anyTimedOut && when (lastConn) {
            "&&" -> lastCode == 0
            "||" -> lastCode != 0
            else -> true
        }
        if (shouldRunTarget) {
            val step = executePipelineSegment(targetPipeline, timeoutSec, initialStdin = bodyContent)
            if (step.output.isNotEmpty()) {
                if (combined.isNotEmpty() && !combined.endsWith("\n")) combined.append('\n')
                combined.append(step.output)
            }
            lastCode = step.code
            if (step.timedOut) anyTimedOut = true
        }

        val trailingParts = buildList {
            stripLeadingSuccessConnector(trailingHeader)?.let { if (it.isNotEmpty()) add(it) }
            stripLeadingSuccessConnector(markerLineTail)?.let { if (it.isNotEmpty()) add(it) }
            val afterLines = restLines.drop(endIdx + 1).joinToString("\n").trim()
            if (afterLines.isNotEmpty()) add(afterLines)
        }
        val trailing = trailingParts.joinToString("\n")
        if (!anyTimedOut && trailing.isNotEmpty()) {
            for ((connector, segment) in splitCommandChain(trailing)) {
                if (connector == "&&" && lastCode != 0) continue
                if (connector == "||" && lastCode == 0) continue
                val step = executePipelineSegment(segment, timeoutSec)
                if (step.output.isNotEmpty()) {
                    if (combined.isNotEmpty() && !combined.endsWith("\n")) combined.append('\n')
                    combined.append(step.output)
                }
                lastCode = step.code
                if (step.timedOut) { anyTimedOut = true; break }
            }
        }

        val (capped, truncated) = capOutput(combined.toString())
        return SandboxExecResult(lastCode, capped, anyTimedOut, truncated)
    }

    private fun stripLeadingSuccessConnector(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        return when {
            t.startsWith("&&") -> t.removePrefix("&&").trim()
            t.startsWith(";") -> t.removePrefix(";").trim()
            t.startsWith("||") -> {
                // Heredoc write succeeded (code 0), so skip the || branch up to any subsequent && or ;
                val chain = splitCommandChain("true $t")
                chain.drop(1).filter { it.first != "||" }.joinToString(" ; ") { it.second }.trim().ifEmpty { null }
            }
            else -> t
        }
    }

    private fun unquoteToken(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"')) || (t.startsWith('\'') && t.endsWith('\'')))) {
            return t.substring(1, t.length - 1)
        }
        return t
    }

    private suspend fun executePipelineSegment(
        segment: String,
        timeoutSec: Long,
        initialStdin: String = "",
    ): SandboxExecResult {
        val (cleanSeg, redirectInfo) = extractRedirection(segment)
        val pipeParts = splitOutsideQuotes(cleanSeg, '|')
        var stdinData = initialStdin
        val collectedActions = mutableListOf<OllamaCliAction>()
        var lastResult = SandboxExecResult(0, "", false, false)

        for (part in pipeParts) {
            val trimmedPart = part.trim()
            if (trimmedPart.isEmpty()) continue
            val rawTokens = tokenizeShellArgs(trimmedPart)
            if (rawTokens.isEmpty()) continue
            val envPrefix = mutableMapOf<String, String>()
            var firstCmdIdx = 0
            while (firstCmdIdx < rawTokens.size && ENV_ASSIGN_REGEX.matches(rawTokens[firstCmdIdx])) {
                val eq = rawTokens[firstCmdIdx].indexOf('=')
                if (eq > 0) {
                    envPrefix[rawTokens[firstCmdIdx].substring(0, eq)] = rawTokens[firstCmdIdx].substring(eq + 1)
                }
                firstCmdIdx++
            }
            val strippedEnvTokens = rawTokens.drop(firstCmdIdx)
            val tokens = if (strippedEnvTokens.isNotEmpty() && toolkit.resolvePackageForCommand(strippedEnvTokens[0]) != null) {
                strippedEnvTokens
            } else {
                rawTokens
            }

            val cmdName = tokens[0]
            val args = tokens.drop(1)
            val workDir = ensureSession()

            lastResult = when {
                cmdName == "cd" -> {
                    val target = args.firstOrNull() ?: "."
                    val resolved = resolveSafeDir(workDir, target)
                    if (resolved != null && resolved.exists() && resolved.isDirectory) {
                        synchronized(lock) { currentDir = resolved }
                        SandboxExecResult(0, "", false, false)
                    } else {
                        SandboxExecResult(1, "cd: $target: No such directory in sandbox", false, false)
                    }
                }
                cmdName == "pwd" -> SandboxExecResult(0, workDir.absolutePath, false, false)
                cmdName == "which" -> {
                    val q = args.firstOrNull().orEmpty()
                    val pkg = toolkit.resolvePackageForCommand(q)
                    if (pkg != null && toolkit.isInstalled(pkg.id)) {
                        SandboxExecResult(0, "/sandbox/bin/$q (${pkg.id} ${pkg.version})", false, false)
                    } else if (q == "pkg" || q == "zip" || q == "unzip") {
                        SandboxExecResult(0, "/sandbox/bin/$q", false, false)
                    } else {
                        runSystemShell("which $q", workDir, timeoutSec, "")
                    }
                }
                cmdName == "help" && args.isEmpty() -> {
                    SandboxExecResult(
                        0,
                        "Built-in sandbox commands: pkg, python3, pip, node, npm, npx, curl, sqlite3, jq, ollama, java, javac, keytool, kotlin, kotlinc, android, sdkmanager, gradle, apkbuild, aapt2, d8, zipalign, apksigner, bundletool, adb, zip, unzip, cd, pwd, which.\n" +
                            "Run 'pkg list' to view packages, 'pkg install java kotlin android-sdk' to scaffold/validate Android apps & bridge APK builds via /agent or GitHub Actions.",
                        false,
                        false,
                    )
                }
                cmdName == "zip" -> {
                    val r = PythonZipModule.runZipCli(args, workDir) { raw -> resolveSafeDir(workDir, raw) }
                    SandboxExecResult(r.exitCode, r.output, false, false)
                }
                cmdName == "unzip" -> {
                    val r = PythonZipModule.runUnzipCli(args, workDir) { raw -> resolveSafeDir(workDir, raw) }
                    SandboxExecResult(r.exitCode, r.output, false, false)
                }
                cmdName == "pkg" -> {
                    val r = toolkit.runPkgCommand(args)
                    SandboxExecResult(r.exitCode, r.output, false, false)
                }
                cmdName == "npm" || cmdName == "npx" -> {
                    if (!toolkit.isInstalled("node")) {
                        SandboxExecResult(
                            127,
                            "$cmdName is not installed yet.\nRun 'pkg install nodejs' (or 'pkg install npm' / 'pkg install node') to enable Node.js-compat + pure-JS npm in this sandbox.",
                            false,
                            false,
                        )
                    } else {
                        val installer = com.example.domain.sandbox.NpmPackageInstaller(
                            globalNodeModulesDir = toolkit.globalNodeModulesDir,
                            manifestFile = File(File(context.filesDir, "sandbox_env"), "npm_manifest.json"),
                            workingDir = workDir,
                            sandboxRoot = rootSessionDir ?: workDir,
                        )
                        val r = if (cmdName == "npx") installer.resolveNpx(args) else installer.runNpm(args)
                        if (r.scriptToRun != null) {
                            val chain = executeChainString(r.scriptToRun, timeoutSec)
                            val merged = buildString {
                                if (r.output.isNotEmpty()) appendLine(r.output)
                                if (chain.output.isNotEmpty()) append(chain.output)
                            }
                            SandboxExecResult(chain.code, merged, chain.timedOut, false, pendingActions = chain.actions)
                        } else {
                            SandboxExecResult(r.exitCode, r.output, false, false)
                        }
                    }
                }
                cmdName == "ollama" -> {
                    if (!toolkit.isInstalled("ollama")) {
                        SandboxExecResult(
                            127,
                            "ollama is not installed yet.\nRun 'pkg install ollama' (or tap the quick chip) to install the Ollama client in this sandbox.",
                            false,
                            false,
                        )
                    } else {
                        val exec = ollamaExecutor
                        if (exec == null) {
                            SandboxExecResult(
                                1,
                                "Ollama client is installed. Run commands inside the app /term window to connect to Ollama Cloud or your custom server.",
                                false,
                                false,
                            )
                        } else {
                            val r = exec(args, envPrefix, stdinData)
                            r.action?.let { collectedActions.add(it) }
                            SandboxExecResult(
                                code = r.code,
                                output = r.output,
                                timedOut = false,
                                truncated = false,
                                pendingActions = collectedActions.toList(),
                            )
                        }
                    }
                }
                toolkit.resolvePackageForCommand(cmdName) != null -> {
                    val pkg = toolkit.resolvePackageForCommand(cmdName)!!
                    val agentConnected = isRemoteAgentConnected()
                    val remoteExec = remoteAgentExecutor
                    if (pkg.id in setOf("java", "kotlin", "android-sdk") &&
                        agentConnected &&
                        remoteExec != null &&
                        AndroidSdkHelper.isRemoteForwardable(cmdName, args)
                    ) {
                        val remoteCmd = AndroidSdkHelper.resolveRemoteCommandLine(cmdName, args, trimmedPart)
                        val buildTimeout = if (cmdName in setOf("gradle", "gradlew", "./gradlew", "apkbuild", "bundletool")) 180 else timeoutSec.toInt()
                        remoteExec(remoteCmd, buildTimeout)
                            ?: SandboxExecResult(1, "Remote /agent did not return a result.", false, false)
                    } else {
                        val syncRoot = rootSessionDir ?: workDir
                        val r = toolkit.executeTool(
                            cmdName,
                            args,
                            workDir,
                            stdinData,
                            sandboxRoot = syncRoot,
                            agentConnected = agentConnected,
                        )
                        SandboxExecResult(r.exitCode, r.output, false, false)
                    }
                }
                else -> runSystemShell(trimmedPart, workDir, timeoutSec, stdinData)
            }
            stdinData = lastResult.output
        }

        if (collectedActions.isNotEmpty() && lastResult.pendingActions.isEmpty()) {
            lastResult = lastResult.copy(pendingActions = collectedActions.toList())
        }

        if (redirectInfo != null) {
            val (append, outPath) = redirectInfo
            if (outPath == "/dev/null") {
                return lastResult.copy(output = "")
            }
            val targetFile = resolveSafeDir(ensureSession(), outPath)
                ?: return SandboxExecResult(1, "Permission denied: redirect path escapes sandbox: $outPath", false, false)
            targetFile.parentFile?.mkdirs()
            val textToWrite = if (lastResult.output.isNotEmpty() && !lastResult.output.endsWith("\n")) {
                lastResult.output + "\n"
            } else {
                lastResult.output
            }
            if (append) targetFile.appendText(textToWrite) else targetFile.writeText(textToWrite)
            return lastResult.copy(output = "")
        }

        return lastResult
    }

    private fun runSystemShell(
        cmd: String,
        dir: File,
        timeout: Long,
        stdinData: String,
    ): SandboxExecResult {
        var process: Process? = null
        return try {
            val syncRoot = rootSessionDir ?: dir
            val sandboxTmp = File(syncRoot, ".tmp").apply { mkdirs() }
            val rewrittenCmd = rewriteVirtualTmpPaths(cmd, sandboxTmp)
                ?: return SandboxExecResult(1, "Permission denied: /tmp path escapes sandbox", false, false)

            val androidShell = File("/system/bin/sh").exists()
            val shellBin = if (androidShell) "/system/bin/sh" else "/bin/sh"
            val pb = ProcessBuilder(shellBin, "-c", rewrittenCmd)
            pb.directory(dir)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env.clear()
            env["PATH"] = if (androidShell) "/system/bin:/system/xbin:/sbin" else "/bin:/usr/bin"
            env["HOME"] = syncRoot.absolutePath
            env["TMPDIR"] = sandboxTmp.absolutePath
            env["LANG"] = "C.UTF-8"
            env["TERM"] = "dumb"
            env["CI"] = "1"
            env["NO_COLOR"] = "1"

            process = pb.start()
            if (stdinData.isNotEmpty()) {
                process.outputStream.write(stdinData.toByteArray(Charsets.UTF_8))
                process.outputStream.flush()
            }
            process.outputStream.close()

            val outputChunks = StringBuilder()
            val readerThread = Thread {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { br ->
                        val buf = CharArray(4096)
                        var read = br.read(buf)
                        while (read != -1) {
                            if (outputChunks.length < 120_000) {
                                outputChunks.append(buf, 0, read)
                            }
                            read = br.read(buf)
                        }
                    }
                } catch (_: Exception) {
                }
            }
            readerThread.start()

            val finished = process.waitFor(timeout, TimeUnit.SECONDS)
            var timedOut = false
            if (!finished) {
                timedOut = true
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            readerThread.join(1500)

            val (capped, truncated) = capOutput(outputChunks.toString())
            val code = if (timedOut) -1 else try { process.exitValue() } catch (_: Exception) { -1 }
            SandboxExecResult(code = code, output = capped, timedOut = timedOut, truncated = truncated)
        } catch (e: Exception) {
            SandboxExecResult(-1, "", false, false, error = e.message ?: "Failed to execute command")
        } finally {
            try {
                process?.destroyForcibly()
            } catch (_: Exception) {
            }
        }
    }

    private fun rewriteVirtualTmpPaths(cmd: String, sandboxTmp: File, sandboxRoot: File = sandboxTmp.parentFile ?: sandboxTmp): String? {
        val tmpCanon = runCatching { sandboxTmp.canonicalFile }.getOrNull() ?: return cmd
        val rootCanon = runCatching { sandboxRoot.canonicalFile }.getOrNull() ?: tmpCanon
        // Replace /tmp or /tmp/<subpath> references while rejecting traversal like /tmp/../../etc/passwd
        // and leaving paths already pointing inside sandboxRoot untouched (e.g. JVM/Robolectric temp dirs).
        val rx = Regex("""(^|[\s"'=><:])/tmp(?=/|$|[\s"'|;&><)])([^\s"'|;&><)]*)""")
        var escaped = false
        val rewritten = rx.replace(cmd) { mr ->
            val prefix = mr.groupValues[1]
            val suffix = mr.groupValues[2]
            val full = "/tmp$suffix"
            if (full == rootCanon.path || full.startsWith("${rootCanon.path}${File.separator}")) {
                mr.value
            } else {
                val rel = suffix.removePrefix("/")
                val candidate = if (rel.isEmpty()) tmpCanon else File(tmpCanon, rel)
                val candCanon = runCatching { candidate.canonicalFile }.getOrNull()
                if (candCanon == null || (candCanon.path != tmpCanon.path && !candCanon.path.startsWith("${tmpCanon.path}${File.separator}"))) {
                    escaped = true
                    mr.value
                } else {
                    "$prefix${tmpCanon.absolutePath}$suffix"
                }
            }
        }
        return if (escaped) null else rewritten
    }

    private fun resolveSafeDir(current: File, rawPath: String): File? {
        val base = File(context.filesDir, "sandbox_home").canonicalFile
        val root = (rootSessionDir ?: base).canonicalFile
        val tmpRoot = File(root, ".tmp")
        val raw = rawPath.trim()
        val isAlreadyInsideRoot = raw == root.path || raw.startsWith("${root.path}${File.separator}")
        val isTmpVirtual = !isAlreadyInsideRoot && (raw == "/tmp" || raw.startsWith("/tmp/"))
        val expanded = raw
            .replace("\${HOME}", root.absolutePath)
            .replace("\$HOME", root.absolutePath)
            .replace("\${TMPDIR}", tmpRoot.absolutePath)
            .replace("\$TMPDIR", tmpRoot.absolutePath)
        val target = when {
            isTmpVirtual -> {
                val rel = raw.removePrefix("/tmp").removePrefix("/")
                if (rel.isEmpty()) tmpRoot else File(tmpRoot, rel)
            }
            expanded == "~" -> root
            expanded.startsWith("~/") -> File(root, expanded.removePrefix("~/"))
            expanded.startsWith("/") -> File(expanded)
            else -> File(current, expanded)
        }
        val canon = runCatching { target.canonicalFile }.getOrNull() ?: return null
        val allowedRoot = if (isTmpVirtual) runCatching { tmpRoot.canonicalFile }.getOrNull() ?: return null else root
        return if (canon.path == allowedRoot.path || canon.path.startsWith("${allowedRoot.path}${File.separator}")) canon else null
    }

    private fun extractRedirection(cmd: String): Pair<String, Pair<Boolean, String>?> {
        // Strip fd-duplication tokens like 2>&1, 1>&2, >&1, >&2 outside quotes so they never turn into bogus file writes
        val strippedFd = stripUnquotedFdDup(cmd)
        var q: Char? = null
        var lastRedirectIdx = -1
        var lastPrefixStart = -1
        var lastAppend = false
        var i = 0
        while (i < strippedFd.length) {
            val c = strippedFd[i]
            if (q != null) {
                if (c == '\\' && q == '"' && i + 1 < strippedFd.length) { i += 2; continue }
                if (c == q) q = null
            } else {
                if (c == '\'' || c == '"') {
                    q = c
                } else if (c == '>') {
                    val hasPrefix = i > 0 && strippedFd[i - 1] in charArrayOf('1', '2', '&') &&
                        (i == 1 || strippedFd[i - 2].isWhitespace())
                    val prefixStart = if (hasPrefix) i - 1 else i
                    val append = i + 1 < strippedFd.length && strippedFd[i + 1] == '>'
                    val afterRaw = strippedFd.substring(i + if (append) 2 else 1).trim()
                    if (afterRaw.isNotEmpty() && !afterRaw.startsWith("&")) {
                        val parsedTarget = tokenizeShellArgs(afterRaw)
                        if (parsedTarget.size == 1 && !afterRaw.contains('|')) {
                            lastRedirectIdx = i
                            lastPrefixStart = prefixStart
                            lastAppend = append
                        }
                    }
                    if (append) i++
                }
            }
            i++
        }
        if (lastRedirectIdx >= 0) {
            val after = strippedFd.substring(lastRedirectIdx + if (lastAppend) 2 else 1).trim()
            val targetTokens = tokenizeShellArgs(after)
            if (targetTokens.size == 1) {
                val left = strippedFd.substring(0, lastPrefixStart).trim()
                return left to (lastAppend to targetTokens[0])
            }
        }
        return strippedFd to null
    }

    private fun stripUnquotedFdDup(cmd: String): String {
        val sb = StringBuilder()
        var q: Char? = null
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            if (q != null) {
                sb.append(c)
                if (c == '\\' && q == '"' && i + 1 < cmd.length) sb.append(cmd[++i])
                else if (c == q) q = null
                i++
                continue
            }
            if (c == '\'' || c == '"') {
                q = c
                sb.append(c)
                i++
                continue
            }
            val rest = cmd.substring(i)
            val m = Regex("""^(?:[12]?>&[12])(?=$|\s|\|)""").find(rest)
            if (m != null && (i == 0 || cmd[i - 1].isWhitespace())) {
                i += m.value.length
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString().trim()
    }

    private fun splitCommandChain(input: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val cur = StringBuilder()
        var nextConn = ""
        var q: Char? = null
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (q != null) {
                cur.append(c)
                if (c == '\\' && q == '"' && i + 1 < input.length) {
                    cur.append(input[++i])
                } else if (c == q) {
                    q = null
                }
                i++
                continue
            }
            if (c == '\'' || c == '"') {
                q = c
                cur.append(c)
                i++
                continue
            }
            if ((c == '&' && i + 1 < input.length && input[i + 1] == '&') ||
                (c == '|' && i + 1 < input.length && input[i + 1] == '|')
            ) {
                val seg = cur.toString().trim()
                if (seg.isNotEmpty()) out.add(nextConn to seg)
                cur.clear()
                nextConn = input.substring(i, i + 2)
                i += 2
                continue
            }
            if (c == ';' || c == '\n') {
                val seg = cur.toString().trim()
                if (seg.isNotEmpty()) out.add(nextConn to seg)
                cur.clear()
                nextConn = ";"
                i++
                continue
            }
            cur.append(c)
            i++
        }
        val tail = cur.toString().trim()
        if (tail.isNotEmpty()) out.add(nextConn to tail)
        return out
    }

    private fun splitOutsideQuotes(input: String, delimiter: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var q: Char? = null
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (q != null) {
                cur.append(c)
                if (c == '\\' && q == '"' && i + 1 < input.length) cur.append(input[++i])
                else if (c == q) q = null
            } else if (c == '\'' || c == '"') {
                q = c
                cur.append(c)
            } else if (c == delimiter) {
                out.add(cur.toString())
                cur.clear()
            } else {
                cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    private fun tokenizeShellArgs(cmd: String): List<String> {
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var hasToken = false
        var q: Char? = null
        var ansiCQuote = false
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            if (q != null) {
                if (ansiCQuote) {
                    if (c == '\\' && i + 1 < cmd.length) {
                        val next = cmd[++i]
                        cur.append(
                            when (next) {
                                'n' -> '\n'
                                't' -> '\t'
                                'r' -> '\r'
                                '\\' -> '\\'
                                '\'' -> '\''
                                '"' -> '"'
                                else -> "\\$next"
                            }
                        )
                    } else if (c == '\'') {
                        q = null
                        ansiCQuote = false
                    } else {
                        cur.append(c)
                    }
                } else if (c == '\\' && q == '"' && i + 1 < cmd.length) {
                    val next = cmd[++i]
                    when (next) {
                        '"', '\\', '$', '`' -> cur.append(next)
                        '\n' -> Unit // POSIX line continuation inside double quotes
                        else -> cur.append('\\').append(next)
                    }
                } else if (c == q) {
                    q = null
                } else {
                    cur.append(c)
                }
                hasToken = true
            } else when {
                c.isWhitespace() -> if (hasToken) { tokens.add(cur.toString()); cur.clear(); hasToken = false }
                c == '$' && i + 1 < cmd.length && cmd[i + 1] == '\'' -> {
                    q = '\''
                    ansiCQuote = true
                    hasToken = true
                    i++
                }
                c == '\'' || c == '"' -> { q = c; ansiCQuote = false; hasToken = true }
                c == '\\' && i + 1 < cmd.length -> { cur.append(cmd[++i]); hasToken = true }
                else -> { cur.append(c); hasToken = true }
            }
            i++
        }
        if (hasToken) tokens.add(cur.toString())
        return tokens
    }

    private fun capOutput(text: String): Pair<String, Boolean> {
        val maxOut = 30_000
        if (text.length <= maxOut) return text to false
        val half = maxOut / 2
        val cut = text.length - maxOut
        return (text.take(half) + "\n…[$cut characters cut]…\n" + text.takeLast(half)) to true
    }

    companion object {
        private val ENV_ASSIGN_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_]*=.*$""")

        fun runCommandToolSchema(description: String): JSONObject {
            return JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "run_command")
                        .put("description", description)
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("command", JSONObject().put("type", "string").put("description", "The shell command to run."))
                                        .put("timeout", JSONObject().put("type", "integer").put("description", "Seconds before it is stopped (default 60, max 300)."))
                                )
                                .put("required", JSONArray(listOf("command")))
                        )
                )
        }
    }
}

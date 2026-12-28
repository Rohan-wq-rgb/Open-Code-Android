package com.example.domain.sandbox

import android.database.sqlite.SQLiteDatabase
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Function as RhinoFunction
import org.mozilla.javascript.ScriptableObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SandboxPkgDef(
    val id: String,
    val version: String,
    val summary: String,
    val binaries: List<String>,
)

data class ToolExecOutput(
    val exitCode: Int,
    val output: String,
)

class SandboxToolkit(private val envRoot: File) {

    private val installedFile = File(envRoot, "installed_tools.json")
    val sitePackagesDir = File(envRoot, "site-packages")
    private val pipManifestFile = File(envRoot, "pip_manifest.json")

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val catalog: List<SandboxPkgDef> = listOf(
        SandboxPkgDef("python", "3.11.9", "Python 3 interpreter + pip pure-Python PyPI installer", listOf("python", "python3", "pip", "pip3")),
        SandboxPkgDef("node", "18.20-rhino", "JavaScript / Node-style runtime (ES6 via bundled Rhino)", listOf("node", "nodejs", "js")),
        SandboxPkgDef("curl", "8.6.0-okhttp", "HTTP/HTTPS client supporting -X, -H, -d, -i, -I, -o, -w, -f, /dev/null & /tmp", listOf("curl")),
        SandboxPkgDef("sqlite3", "3.45.0-android", "SQLite CLI for local .db files & :memory:", listOf("sqlite3")),
        SandboxPkgDef("jq", "1.7-oc", "Command-line JSON processor & formatter", listOf("jq")),
        SandboxPkgDef("ollama", OllamaCliHelper.VERSION, "Ollama Cloud & custom-server CLI (run, list, launch claude)", listOf("ollama")),
        SandboxPkgDef("java", AndroidSdkHelper.JAVA_VERSION, "Java syntax checker + remote /agent JDK 17 bridge (javac, java)", AndroidSdkHelper.JAVA_BINARIES),
        SandboxPkgDef("android-sdk", AndroidSdkHelper.SDK_VERSION, "Android project scaffold, XML validator & APK CI / /agent build bridge", AndroidSdkHelper.ANDROID_SDK_BINARIES),
    )

    private fun loadInstalledIds(): MutableSet<String> {
        envRoot.mkdirs()
        if (!installedFile.exists()) return linkedSetOf()
        return runCatching {
            val arr = JSONArray(installedFile.readText())
            (0 until arr.length()).mapTo(linkedSetOf()) { arr.getString(it) }
        }.getOrDefault(linkedSetOf())
    }

    private fun saveInstalledIds(ids: Set<String>) {
        envRoot.mkdirs()
        installedFile.writeText(JSONArray(ids.toList()).toString(2))
    }

    fun isInstalled(pkgId: String): Boolean = pkgId in loadInstalledIds()

    fun installedPackageIds(): List<String> = loadInstalledIds().sorted()

    fun resolvePackageForCommand(cmd: String): SandboxPkgDef? {
        return catalog.firstOrNull { cmd in it.binaries }
    }

    fun runPkgCommand(args: List<String>): ToolExecOutput {
        val sub = args.firstOrNull()?.lowercase() ?: "help"
        val installed = loadInstalledIds()
        return when (sub) {
            "list", "search" -> {
                val sb = StringBuilder("Available sandbox packages:\n")
                for (pkg in catalog) {
                    val mark = if (pkg.id in installed) "[installed]" else "[available]"
                    sb.append("  ${pkg.id.padEnd(10)} ${pkg.version.padEnd(15)} $mark  ${pkg.summary}\n")
                }
                sb.append("\nInstall with: pkg install python  (or: pkg install all)")
                ToolExecOutput(0, sb.toString())
            }
            "status" -> {
                if (installed.isEmpty()) ToolExecOutput(0, "No optional packages installed yet. Run 'pkg install python' or 'pkg list'.")
                else ToolExecOutput(0, "Installed packages: ${installed.sorted().joinToString(", ")}")
            }
            "install", "add" -> {
                val targets = args.drop(1).map { normalizePkgAlias(it) }
                if (targets.isEmpty()) return ToolExecOutput(1, "Usage: pkg install <python|node|curl|sqlite3|jq|ollama|java|android-sdk|all>")
                val toInstall = if ("all" in targets) catalog.map { it.id } else targets
                val sb = StringBuilder()
                var code = 0
                for (t in toInstall) {
                    val def = catalog.firstOrNull { it.id == t }
                    if (def == null) {
                        sb.appendLine("E: Unable to locate package '$t'. Run 'pkg list' to see available packages.")
                        code = 1
                    } else if (t in installed) {
                        sb.appendLine("${def.id} (${def.version}) is already installed.")
                    } else {
                        installed.add(t)
                        if (t == "python") sitePackagesDir.mkdirs()
                        sb.appendLine("Installing ${def.id} (${def.version})...")
                        sb.appendLine("Setting up ${def.binaries.joinToString(", ")}... done.")
                    }
                }
                saveInstalledIds(installed)
                ToolExecOutput(code, sb.toString().trimEnd())
            }
            "remove", "uninstall" -> {
                val targets = args.drop(1).map { normalizePkgAlias(it) }
                if (targets.isEmpty()) return ToolExecOutput(1, "Usage: pkg remove <package>")
                val sb = StringBuilder()
                for (t in targets) {
                    if (installed.remove(t)) sb.appendLine("Removed $t.")
                    else sb.appendLine("Package '$t' is not installed.")
                }
                saveInstalledIds(installed)
                ToolExecOutput(0, sb.toString().trimEnd())
            }
            "update" -> ToolExecOutput(0, "Package catalog is up to date (${catalog.size} bundled runtimes available).")
            else -> ToolExecOutput(0, PKG_HELP)
        }
    }

    private fun normalizePkgAlias(raw: String): String = when (raw.lowercase()) {
        "python3", "py", "pip", "pip3" -> "python"
        "nodejs", "js", "javascript" -> "node"
        "sqlite" -> "sqlite3"
        "ollama-cli" -> "ollama"
        "jdk", "openjdk", "javac", "javap", "jar" -> "java"
        "sdk", "sdkmanager", "android", "gradle", "gradlew", "adb", "apkbuild", "aapt2", "d8", "apksigner" -> "android-sdk"
        else -> raw.lowercase()
    }

    fun executeTool(
        cmd: String,
        args: List<String>,
        workingDir: File,
        stdin: String = "",
        sandboxRoot: File = workingDir,
        agentConnected: Boolean = false,
    ): ToolExecOutput {
        val pkg = resolvePackageForCommand(cmd) ?: return ToolExecOutput(127, "$cmd: command not found")
        if (!isInstalled(pkg.id)) {
            return ToolExecOutput(
                127,
                "$cmd is not installed yet.\nRun 'pkg install ${pkg.id}' (or tap the quick chip) to install it in this sandbox."
            )
        }
        return when (pkg.id) {
            "python" -> if (cmd == "pip" || cmd == "pip3") {
                val res = PipPackageInstaller(sitePackagesDir, pipManifestFile, workingDir).runPip(args)
                ToolExecOutput(res.exitCode, res.output)
            } else {
                runPython(args, workingDir, stdin, sandboxRoot)
            }
            "node" -> runNode(args, workingDir, sandboxRoot)
            "curl" -> runCurl(args, workingDir, sandboxRoot)
            "sqlite3" -> runSqlite3(args, workingDir, stdin, sandboxRoot)
            "jq" -> runJq(args, workingDir, stdin, sandboxRoot)
            "java", "android-sdk" -> AndroidSdkHelper.runLocalCommand(cmd, args, workingDir, sandboxRoot, agentConnected)
            else -> ToolExecOutput(127, "$cmd: command not found")
        }
    }

    private fun runPython(
        rawArgs: List<String>,
        workingDir: File,
        stdin: String = "",
        sandboxRoot: File = workingDir,
    ): ToolExecOutput {
        val args = mutableListOf<String>()
        var idx = 0
        var stopFlagStrip = false
        while (idx < rawArgs.size) {
            val a = rawArgs[idx]
            if (!stopFlagStrip) {
                when {
                    a in setOf("-u", "-B", "-E", "-s", "-O", "-OO", "-I", "-q", "-v") -> { idx++; continue }
                    a == "-W" || a == "-X" -> { idx += 2; continue }
                    a.startsWith("-W") || a.startsWith("-X") -> { idx++; continue }
                    else -> stopFlagStrip = true
                }
            }
            args.add(a)
            idx++
        }

        if (args.isEmpty()) {
            if (stdin.isNotEmpty()) {
                val res = PythonInterpreter(workingDir, sitePackagesDir, listOf("<stdin>")).execute(stdin)
                return ToolExecOutput(res.exitCode, res.output.trimEnd('\n'))
            }
            return ToolExecOutput(0, "Python 3.11.9 (OpenCode Android Sandbox)\nUsage: python3 <script.py> | python3 -c \"<code>\" | python3 -m pip list")
        }
        return when (args[0]) {
            "--version", "-V" -> ToolExecOutput(0, "Python 3.11.9")
            "-" -> {
                val res = PythonInterpreter(workingDir, sitePackagesDir, listOf("-") + args.drop(1)).execute(stdin)
                ToolExecOutput(res.exitCode, res.output.trimEnd('\n'))
            }
            "-c" -> {
                val code = args.getOrNull(1) ?: return ToolExecOutput(2, "Argument expected for the -c option")
                val res = PythonInterpreter(workingDir, sitePackagesDir, listOf("-c") + args.drop(2)).execute(code)
                ToolExecOutput(res.exitCode, res.output.trimEnd('\n'))
            }
            "-m" -> {
                val mod = args.getOrNull(1) ?: return ToolExecOutput(2, "Argument expected for the -m option")
                val rest = args.drop(2)
                when (mod) {
                    "pip" -> {
                        val r = PipPackageInstaller(sitePackagesDir, pipManifestFile, workingDir).runPip(rest)
                        ToolExecOutput(r.exitCode, r.output)
                    }
                    "json.tool" -> {
                        val raw = rest.firstOrNull()
                        val file = raw?.let { resolveSafeToolPath(workingDir, it, sandboxRoot) }
                        if (raw == null || file == null || !file.exists()) {
                            ToolExecOutput(1, "Usage: python3 -m json.tool <file.json>")
                        } else runCatching {
                            val txt = file.readText().trim()
                            val formatted = if (txt.startsWith("[")) JSONArray(txt).toString(2) else JSONObject(txt).toString(2)
                            ToolExecOutput(0, formatted)
                        }.getOrElse { ToolExecOutput(1, "Invalid JSON: ${it.message}") }
                    }
                    else -> {
                        val relMod = "${mod.replace('.', '/')}.py"
                        val modFile = resolveSafeToolPath(workingDir, relMod, sandboxRoot)?.takeIf { it.exists() }
                            ?: File(sitePackagesDir, relMod).takeIf { it.exists() }
                            ?: File(sitePackagesDir, "${mod.replace('.', '/')}/__main__.py").takeIf { it.exists() }
                        if (modFile != null) {
                            val res = PythonInterpreter(workingDir, sitePackagesDir, listOf(modFile.absolutePath) + rest).execute(modFile.readText())
                            ToolExecOutput(res.exitCode, res.output.trimEnd('\n'))
                        } else {
                            ToolExecOutput(1, "No module named $mod")
                        }
                    }
                }
            }
            else -> {
                val scriptFile = resolveSafeToolPath(workingDir, args[0], sandboxRoot)
                if (scriptFile == null || !scriptFile.exists() || !scriptFile.isFile) {
                    ToolExecOutput(2, "python3: can't open file '${args[0]}': [Errno 2] No such file or directory")
                } else {
                    val res = PythonInterpreter(workingDir, sitePackagesDir, args).execute(scriptFile.readText())
                    ToolExecOutput(res.exitCode, res.output.trimEnd('\n'))
                }
            }
        }
    }

    private fun resolveSafeToolPath(
        workingDir: File,
        rawPath: String,
        sandboxRoot: File = workingDir,
    ): File? {
        val raw = rawPath.trim()
        if (raw.isEmpty()) return null
        val rootCanon = runCatching { sandboxRoot.canonicalFile }.getOrNull() ?: return null
        val workCanon = runCatching { workingDir.canonicalFile }.getOrNull() ?: return null
        val tmpRoot = File(rootCanon, ".tmp")
        val isTmpVirtual = raw == "/tmp" || raw.startsWith("/tmp/")
        val expanded = expandEnvTokens(raw, rootCanon, tmpRoot)
        val target = when {
            isTmpVirtual -> {
                val rel = raw.removePrefix("/tmp").removePrefix("/")
                if (rel.isEmpty()) tmpRoot else File(tmpRoot, rel)
            }
            expanded == "~" -> rootCanon
            expanded.startsWith("~/") -> File(rootCanon, expanded.removePrefix("~/"))
            expanded.startsWith("/") -> File(expanded)
            else -> File(workCanon, expanded)
        }
        val targetCanon = runCatching { target.canonicalFile }.getOrNull() ?: return null
        val allowedRoot = if (isTmpVirtual) runCatching { tmpRoot.canonicalFile }.getOrNull() ?: return null else rootCanon
        return if (targetCanon.path == allowedRoot.path || targetCanon.path.startsWith("${allowedRoot.path}${File.separator}")) {
            targetCanon
        } else {
            null
        }
    }

    private fun expandEnvTokens(raw: String, homeDir: File, tmpDir: File): String {
        return raw
            .replace("\${HOME}", homeDir.absolutePath)
            .replace("\$HOME", homeDir.absolutePath)
            .replace("\${TMPDIR}", tmpDir.absolutePath)
            .replace("\$TMPDIR", tmpDir.absolutePath)
    }

    private fun runNode(
        args: List<String>,
        workingDir: File,
        sandboxRoot: File = workingDir,
    ): ToolExecOutput {
        if (args.isEmpty()) return ToolExecOutput(0, "Node/Rhino JS v18.20-compat\nUsage: node <script.js> | node -e \"<code>\"")
        if (args[0] == "-v" || args[0] == "--version") return ToolExecOutput(0, "v18.20.0 (OpenCode Rhino)")
        val (script, scriptName) = if (args[0] == "-e" || args[0] == "--eval") {
            (args.getOrNull(1) ?: "") to "<eval>"
        } else {
            val f = resolveSafeToolPath(workingDir, args[0], sandboxRoot)
            if (f == null || !f.exists()) return ToolExecOutput(1, "Error: Cannot find module '${args[0]}'")
            f.readText() to f.name
        }
        val out = StringBuilder()
        val rhino = RhinoContext.enter()
        return try {
            rhino.optimizationLevel = -1 // Required on Android ART (interpreted mode only, no bytecode emission)
            rhino.languageVersion = RhinoContext.VERSION_ES6
            val scope: ScriptableObject = rhino.initStandardObjects()
            val helper = JsRuntimeBridge(workingDir, out)
            ScriptableObject.putProperty(scope, "__bridge", RhinoContext.javaToJS(helper, scope))
            ScriptableObject.putProperty(scope, "__argv", RhinoContext.javaToJS(args.toTypedArray(), scope))
            val prelude = """
                var console = {
                    log: function() { __bridge.log(Array.prototype.slice.call(arguments).map(function(x){ return typeof x === 'object' ? JSON.stringify(x) : String(x); }).join(' ')); },
                    error: function() { __bridge.log(Array.prototype.slice.call(arguments).map(String).join(' ')); },
                    warn: function() { __bridge.log(Array.prototype.slice.call(arguments).map(String).join(' ')); }
                };
                var process = { argv: Array.prototype.slice.call(__argv), cwd: function() { return __bridge.cwd(); }, env: { TERM: 'dumb' } };
                function require(name) {
                    if (name === 'fs') return {
                        readFileSync: function(p) { return String(__bridge.readFile(String(p))); },
                        writeFileSync: function(p, c) { __bridge.writeFile(String(p), String(c)); },
                        existsSync: function(p) { return Boolean(__bridge.exists(String(p))); }
                    };
                    if (name === 'path') return {
                        join: function() { return Array.prototype.slice.call(arguments).join('/').replace(/\/+/g, '/'); },
                        basename: function(p) { var s = String(p).split('/'); return s[s.length - 1]; }
                    };
                    throw new Error("Module not built-in in sandbox: " + name);
                }
            """.trimIndent()
            rhino.evaluateString(scope, prelude, "<prelude>", 1, null)
            val result = rhino.evaluateString(scope, script, scriptName, 1, null)
            if (args[0] == "-p" && result != null && result !== org.mozilla.javascript.Undefined.instance) {
                out.appendLine(RhinoContext.toString(result))
            }
            ToolExecOutput(0, out.toString().trimEnd('\n'))
        } catch (e: Exception) {
            ToolExecOutput(1, "JS Error: ${e.message ?: "execution failed"}")
        } finally {
            RhinoContext.exit()
        }
    }

    class JsRuntimeBridge(private val workingDir: File, private val out: StringBuilder) {
        fun log(msg: String) { out.appendLine(msg) }
        fun cwd(): String = workingDir.absolutePath
        private fun safeFile(p: String): File {
            val f = File(workingDir, p).canonicalFile
            val root = workingDir.canonicalPath
            require(f.path == root || f.path.startsWith("$root${File.separator}")) { "Path escapes sandbox" }
            return f
        }
        fun readFile(p: String): String = safeFile(p).readText()
        fun writeFile(p: String, c: String) { val f = safeFile(p); f.parentFile?.mkdirs(); f.writeText(c) }
        fun exists(p: String): Boolean = runCatching { safeFile(p).exists() }.getOrDefault(false)
    }

    private fun runCurl(
        args: List<String>,
        workingDir: File,
        sandboxRoot: File = workingDir,
    ): ToolExecOutput {
        if (args.isEmpty() || "--help" in args || "-h" in args) {
            return ToolExecOutput(
                0,
                "curl 8.6.0-okhttp\nUsage: curl [-X METHOD] [-H 'K: V'] [-d 'body'] [-i] [-I] [-f] [-o file|/dev/null] [-w format] <url>"
            )
        }
        if ("--version" in args || "-V" in args) return ToolExecOutput(0, "curl 8.6.0 (Android Sandbox OkHttp)")
        var method = "GET"
        val headers = mutableListOf<Pair<String, String>>()
        var bodyData: String? = null
        var outFile: String? = null
        var writeOutFormat: String? = null
        var includeHeaders = false
        var failOnHttpError = false
        var url: String? = null

        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "-X" || a == "--request" -> { method = args.getOrNull(++i)?.uppercase(Locale.US) ?: "GET" }
                a.startsWith("--request=") -> { method = a.removePrefix("--request=").uppercase(Locale.US).ifEmpty { "GET" } }
                a.startsWith("-X") && a.length > 2 -> { method = a.removePrefix("-X").uppercase(Locale.US) }
                a == "-H" || a == "--header" -> {
                    val h = args.getOrNull(++i).orEmpty()
                    val idx = h.indexOf(':')
                    if (idx > 0) headers.add(h.substring(0, idx).trim() to h.substring(idx + 1).trim())
                }
                a.startsWith("--header=") -> {
                    val h = a.removePrefix("--header=")
                    val idx = h.indexOf(':')
                    if (idx > 0) headers.add(h.substring(0, idx).trim() to h.substring(idx + 1).trim())
                }
                a == "-d" || a == "--data" || a == "--data-raw" -> {
                    bodyData = args.getOrNull(++i).orEmpty()
                    if (method == "GET") method = "POST"
                }
                a.startsWith("--data=") || a.startsWith("--data-raw=") -> {
                    bodyData = a.substringAfter('=')
                    if (method == "GET") method = "POST"
                }
                a == "-o" || a == "--output" -> { outFile = args.getOrNull(++i) }
                a.startsWith("--output=") -> { outFile = a.removePrefix("--output=") }
                a.startsWith("-o") && a.length > 2 -> { outFile = a.removePrefix("-o") }
                a == "-w" || a == "--write-out" -> { writeOutFormat = args.getOrNull(++i) }
                a.startsWith("--write-out=") -> { writeOutFormat = a.removePrefix("--write-out=") }
                a.startsWith("-w") && a.length > 2 -> { writeOutFormat = a.removePrefix("-w") }
                a == "-i" || a == "--include" -> includeHeaders = true
                a == "-I" || a == "--head" -> {
                    method = "HEAD"
                    includeHeaders = true
                }
                a == "-f" || a == "--fail" -> failOnHttpError = true
                a == "--silent" || a == "--location" || a == "--show-error" || a == "--insecure" -> Unit
                a.startsWith("-") && !a.startsWith("--") && a.length > 1 -> {
                    // Support combined short flags like -sS, -sL, -fsSL, -sLo /dev/null
                    val flags = a.substring(1)
                    var consumedInline = false
                    for (idx in flags.indices) {
                        when (flags[idx]) {
                            's', 'S', 'L', 'k' -> Unit
                            'i' -> includeHeaders = true
                            'I' -> {
                                method = "HEAD"
                                includeHeaders = true
                            }
                            'f' -> failOnHttpError = true
                            'o' -> {
                                val rest = flags.substring(idx + 1)
                                outFile = rest.ifEmpty { args.getOrNull(++i) }
                                consumedInline = true
                                break
                            }
                            'w' -> {
                                val rest = flags.substring(idx + 1)
                                writeOutFormat = rest.ifEmpty { args.getOrNull(++i) }
                                consumedInline = true
                                break
                            }
                            'X' -> {
                                val rest = flags.substring(idx + 1)
                                method = (rest.ifEmpty { args.getOrNull(++i) } ?: "GET").uppercase(Locale.US)
                                consumedInline = true
                                break
                            }
                            else -> Unit
                        }
                    }
                    if (!consumedInline && flags.isEmpty()) url = a
                }
                !a.startsWith("-") -> url = a
            }
            i++
        }
        if (url == null) return ToolExecOutput(2, "curl: no URL specified")
        val targetUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val builder = Request.Builder().url(targetUrl).header("User-Agent", "curl/8.6.0-OpenCode")
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        if (bodyData != null && method != "HEAD") {
            val ct = headers.firstOrNull { it.first.equals("content-type", true) }?.second ?: "application/json"
            builder.method(method, bodyData.toRequestBody(ct.toMediaType()))
        } else {
            builder.method(method, if (method in listOf("POST", "PUT", "PATCH")) "".toRequestBody(null) else null)
        }

        // Validate output path before making network call (except /dev/null which discards output safely)
        val discardOutput = outFile == "/dev/null"
        val resolvedOutFile = if (outFile != null && !discardOutput) {
            resolveSafeToolPath(workingDir, outFile, sandboxRoot)
                ?: return ToolExecOutput(1, "curl: output path escapes sandbox: $outFile")
        } else null

        val startMs = System.currentTimeMillis()
        return runCatching {
            http.newCall(builder.build()).execute().use { resp ->
                val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val bodyBytes = if (method == "HEAD") ByteArray(0) else (resp.body?.bytes() ?: ByteArray(0))
                val body = bodyBytes.toString(Charsets.UTF_8)
                val exitCode = if (failOnHttpError && !resp.isSuccessful) 22 else 0
                val formattedWriteOut = writeOutFormat?.let {
                    formatCurlWriteOut(it, resp, bodyBytes.size, elapsedMs)
                }

                when {
                    discardOutput -> {
                        ToolExecOutput(exitCode, formattedWriteOut.orEmpty())
                    }
                    resolvedOutFile != null -> {
                        resolvedOutFile.parentFile?.mkdirs()
                        resolvedOutFile.writeBytes(bodyBytes)
                        val msg = formattedWriteOut ?: "Saved ${bodyBytes.size} bytes to $outFile (HTTP ${resp.code})"
                        ToolExecOutput(exitCode, msg)
                    }
                    else -> {
                        val sb = StringBuilder()
                        if (includeHeaders) {
                            sb.appendLine("HTTP/1.1 ${resp.code} ${resp.message}")
                            resp.headers.forEach { (k, v) -> sb.appendLine("$k: $v") }
                            sb.appendLine()
                        }
                        sb.append(body)
                        if (formattedWriteOut != null) {
                            sb.append(formattedWriteOut)
                        }
                        ToolExecOutput(exitCode, sb.toString())
                    }
                }
            }
        }.getOrElse { ToolExecOutput(7, "curl: ${it.message ?: "request failed"}") }
    }

    private fun formatCurlWriteOut(
        format: String,
        resp: okhttp3.Response,
        sizeDownload: Int,
        elapsedMs: Long,
    ): String {
        var redirectCount = 0
        var prior = resp.priorResponse
        while (prior != null) {
            redirectCount++
            prior = prior.priorResponse
        }
        val replaced = format
            .replace("%{http_code}", resp.code.toString())
            .replace("%{response_code}", resp.code.toString())
            .replace("%{content_type}", resp.header("Content-Type").orEmpty())
            .replace("%{size_download}", sizeDownload.toString())
            .replace("%{url_effective}", resp.request.url.toString())
            .replace("%{redirect_url}", resp.header("Location").orEmpty())
            .replace("%{time_total}", String.format(Locale.US, "%.6f", elapsedMs / 1000.0))
            .replace("%{http_version}", resp.protocol.toString().removePrefix("http/"))
            .replace("%{num_redirects}", redirectCount.toString())
        val sb = StringBuilder(replaced.length)
        var i = 0
        while (i < replaced.length) {
            val c = replaced[i]
            if (c == '\\' && i + 1 < replaced.length) {
                when (val next = replaced[++i]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '\\' -> sb.append('\\')
                    else -> sb.append('\\').append(next)
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun runSqlite3(
        args: List<String>,
        workingDir: File,
        stdin: String,
        sandboxRoot: File = workingDir,
    ): ToolExecOutput {
        if ("--version" in args) return ToolExecOutput(0, "3.45.0 (Android SQLite)")
        val dbArg = args.firstOrNull { !it.startsWith("-") } ?: ":memory:"
        val sqlArg = args.filterNot { it.startsWith("-") }.drop(1).joinToString(" ").ifBlank { stdin }
        if (sqlArg.isBlank()) return ToolExecOutput(0, "Usage: sqlite3 <db_file|:memory:> \"SELECT ...\"")

        val db = if (dbArg == ":memory:") {
            SQLiteDatabase.create(null)
        } else {
            val dbFile = resolveSafeToolPath(workingDir, dbArg, sandboxRoot)
                ?: return ToolExecOutput(1, "Error: database path escapes sandbox: $dbArg")
            dbFile.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        }

        return try {
            val out = StringBuilder()
            val statements = splitSqlStatements(sqlArg)
            for (stmt in statements) {
                val expanded = when (stmt.lowercase(Locale.US)) {
                    ".tables" -> "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name"
                    ".schema" -> "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL"
                    else -> stmt
                }
                val upper = expanded.uppercase(Locale.US)
                if (upper.startsWith("SELECT") || upper.startsWith("PRAGMA") || upper.startsWith("WITH")) {
                    db.rawQuery(expanded, null).use { c ->
                        while (c.moveToNext()) {
                            val row = (0 until c.columnCount).joinToString("|") { c.getString(it) ?: "" }
                            out.appendLine(row)
                        }
                    }
                } else {
                    db.execSQL(expanded)
                }
            }
            ToolExecOutput(0, out.toString().trimEnd('\n'))
        } catch (e: Exception) {
            ToolExecOutput(1, "Error: ${e.message ?: "SQL error"}")
        } finally {
            db.close()
        }
    }

    private fun splitSqlStatements(sql: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            if (quote != null) {
                cur.append(c)
                if (c == quote) {
                    if (i + 1 < sql.length && sql[i + 1] == quote) {
                        cur.append(sql[++i])
                    } else {
                        quote = null
                    }
                }
            } else {
                when (c) {
                    '\'', '"' -> { quote = c; cur.append(c) }
                    ';' -> {
                        val s = cur.toString().trim()
                        if (s.isNotEmpty()) out.add(s)
                        cur.clear()
                    }
                    else -> cur.append(c)
                }
            }
            i++
        }
        val tail = cur.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private fun runJq(
        args: List<String>,
        workingDir: File,
        stdin: String,
        sandboxRoot: File = workingDir,
    ): ToolExecOutput {
        if ("--version" in args) return ToolExecOutput(0, "jq-1.7-opencode")
        val rawOutput = args.any { it == "-r" || it == "--raw-output" }
        val compactOutput = args.any { it == "-c" || it == "--compact-output" }
        val cleanArgs = args.filterNot { it.startsWith("-") }
        val filter = cleanArgs.firstOrNull() ?: "."
        val filePath = cleanArgs.getOrNull(1)
        val rawJson = when {
            filePath != null -> {
                val f = resolveSafeToolPath(workingDir, filePath, sandboxRoot)
                if (f == null || !f.exists()) return ToolExecOutput(2, "jq: error: Could not open file $filePath")
                f.readText()
            }
            stdin.isNotBlank() -> stdin
            else -> return ToolExecOutput(1, "Usage: jq '<filter>' <file.json>  or pipe JSON into jq")
        }.trim()

        return runCatching {
            val parsed: Any = if (rawJson.startsWith("[")) JSONArray(rawJson) else JSONObject(rawJson)
            val stages = filter.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            var currentVals = listOf<Any?>(parsed)
            if (stages.isEmpty()) {
                currentVals = evalJqFilter(parsed, ".")
            } else {
                for (stage in stages) {
                    currentVals = currentVals.flatMap { evalJqFilter(it, stage) }
                }
            }
            val rendered = currentVals.joinToString("\n") { formatJqVal(it, rawOutput, compactOutput) }
            ToolExecOutput(0, rendered)
        }.getOrElse { ToolExecOutput(5, "jq: parse/eval error: ${it.message}") }
    }

    private fun evalJqFilter(root: Any?, filter: String): List<Any?> {
        if (filter == "." || filter.isEmpty()) return listOf(root)
        if (filter == "keys" || filter == "keys_unsorted") {
            return when (root) {
                is JSONObject -> {
                    val keys = root.keys().asSequence().toList().let { if (filter == "keys") it.sorted() else it }
                    listOf(JSONArray(keys))
                }
                is JSONArray -> listOf(JSONArray((0 until root.length()).toList()))
                else -> listOf(JSONArray())
            }
        }
        if (filter == "length") {
            val len = when (root) {
                is JSONObject -> root.length()
                is JSONArray -> root.length()
                is String -> root.length
                else -> 0
            }
            return listOf(len)
        }
        var current: List<Any?> = listOf(root)
        val segments = filter.removePrefix(".").split('.').filter { it.isNotEmpty() }
        for (seg in segments) {
            val next = mutableListOf<Any?>()
            val arrExpand = seg.endsWith("[]")
            val key = seg.removeSuffix("[]").substringBefore("[")
            val idxMatch = Regex("""\[(\d+)]$""").find(seg)
            for (item in current) {
                val target = if (key.isEmpty()) item else (item as? JSONObject)?.opt(key)
                when {
                    arrExpand && target is JSONArray -> for (i in 0 until target.length()) next.add(target.get(i))
                    idxMatch != null && target is JSONArray -> {
                        val idx = idxMatch.groupValues[1].toInt()
                        if (idx in 0 until target.length()) next.add(target.get(idx))
                    }
                    else -> next.add(target)
                }
            }
            current = next
        }
        return current
    }

    private fun formatJqVal(v: Any?, rawOutput: Boolean, compactOutput: Boolean): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> if (compactOutput) v.toString() else v.toString(2)
        is JSONArray -> if (compactOutput) v.toString() else v.toString(2)
        is String -> if (rawOutput) v else JSONObject.quote(v)
        else -> v.toString()
    }

    companion object {
        private const val PKG_HELP = """
pkg — OpenCode Sandbox Package Manager

Commands:
  pkg list                  List available & installed packages
  pkg install <name...>     Install package(s) (python, node, curl, sqlite3, jq, ollama, java, android-sdk, all)
  pkg remove <name...>      Uninstall package(s)
  pkg status                Show currently installed packages
"""
    }
}

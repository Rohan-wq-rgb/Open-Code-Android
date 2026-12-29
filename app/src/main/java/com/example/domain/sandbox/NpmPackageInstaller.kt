package com.example.domain.sandbox

import com.example.data.model.optCleanString
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class NpmResult(
    val exitCode: Int,
    val output: String,
    /** Non-null when `npm run <script>` / `npm test` resolves a shell command to execute. */
    val scriptToRun: String? = null,
)

/**
 * Pure-JS npm registry client compliant with Android W^X & Google Play System Integrity.
 * Downloads `.tgz` tarballs from registry.npmjs.org and extracts only pure JS/JSON/doc files
 * into `node_modules/`; blocks native `.node`/`.so`/`.dll`/`.exe`/`.dex`/`.jar` binaries.
 */
class NpmPackageInstaller(
    private val globalNodeModulesDir: File,
    private val manifestFile: File,
    private val workingDir: File,
    private val sandboxRoot: File = workingDir,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val localNodeModulesDir: File get() = File(workingDir, "node_modules")
    private val packageJsonFile: File get() = File(workingDir, "package.json")

    fun runNpm(args: List<String>): NpmResult {
        if (args.isEmpty() || args[0] == "--help" || args[0] == "-h" || args[0] == "help") {
            return NpmResult(0, HELP_TEXT)
        }
        return when (args[0]) {
            "-v", "--version", "version" -> NpmResult(0, NPM_VERSION)
            "init" -> initPackageJson(args.drop(1))
            "install", "i", "add" -> installCommand(args.drop(1))
            "uninstall", "remove", "rm", "un" -> uninstallCommand(args.drop(1))
            "list", "ls" -> listInstalled()
            "view", "info", "show" -> viewPackage(args.getOrNull(1))
            "run", "run-script" -> resolveScript(args.getOrNull(1))
            "test", "t" -> resolveScript("test")
            "start" -> resolveScript("start")
            else -> NpmResult(
                1,
                "npm: unknown command '${args[0]}'.\n" +
                    "Supported: init, install, uninstall, list, view, run, test, start, --version, --help."
            )
        }
    }

    fun resolveNpx(args: List<String>): NpmResult {
        val pkg = args.firstOrNull()
        if (pkg.isNullOrBlank() || pkg == "-h" || pkg == "--help") {
            return NpmResult(0, "Usage: npx <package> [args...]\nRuns a bin script installed in node_modules/.bin or package.json 'bin'.")
        }
        val pkgArgs = args.drop(1)
        val searchRoots = listOf(localNodeModulesDir, File(sandboxRoot, "node_modules"), globalNodeModulesDir)
        for (nm in searchRoots) {
            val pkgDir = File(nm, pkg)
            val pkgJson = File(pkgDir, "package.json")
            if (!pkgJson.exists()) continue
            val obj = runCatching { JSONObject(pkgJson.readText()) }.getOrNull() ?: continue
            val binRel = when (val bin = obj.opt("bin")) {
                is String -> bin
                is JSONObject -> bin.optCleanString(pkg).ifEmpty {
                    bin.keys().asSequence().firstOrNull()?.let { bin.optCleanString(it) }.orEmpty()
                }
                else -> ""
            }
            if (binRel.isNotEmpty()) {
                val target = File(pkgDir, binRel).canonicalFile
                if (target.path.startsWith(pkgDir.canonicalPath) && target.exists()) {
                    val quotedArgs = pkgArgs.joinToString(" ") { shellQuote(it) }
                    val cmd = "node ${shellQuote(target.absolutePath)}" + if (quotedArgs.isNotEmpty()) " $quotedArgs" else ""
                    return NpmResult(0, "", scriptToRun = cmd)
                }
            }
        }
        return NpmResult(
            127,
            "npx: '$pkg' is not installed locally with a runnable pure-JS 'bin' entry.\n" +
                "Run 'npm install $pkg' first (pure-JS only), or use Termux / connect '/agent' for full npm/npx packages."
        )
    }

    private fun initPackageJson(args: List<String>): NpmResult {
        if (packageJsonFile.exists() && "-y" !in args && "--yes" !in args) {
            return NpmResult(0, "package.json already exists at ${packageJsonFile.name}.")
        }
        val projName = workingDir.name.lowercase().replace(Regex("[^a-z0-9._-]"), "-").ifEmpty { "opencode-project" }
        val obj = JSONObject()
            .put("name", projName)
            .put("version", "1.0.0")
            .put("description", "")
            .put("main", "index.js")
            .put("scripts", JSONObject().put("test", "echo \"Error: no test specified\" && exit 1"))
            .put("dependencies", JSONObject())
        packageJsonFile.parentFile?.mkdirs()
        packageJsonFile.writeText(obj.toString(2) + "\n")
        return NpmResult(0, "Wrote ${packageJsonFile.name}:\n${obj.toString(2)}")
    }

    private fun listInstalled(): NpmResult {
        val manifest = loadManifest()
        val localDirs = localNodeModulesDir.listFiles()?.flatMap { f ->
            if (f.isDirectory && f.name.startsWith("@")) {
                f.listFiles()?.filter { it.isDirectory }?.map { "${f.name}/${it.name}" } ?: emptyList()
            } else if (f.isDirectory && !f.name.startsWith(".")) {
                listOf(f.name)
            } else {
                emptyList()
            }
        }?.sorted().orEmpty()

        if (localDirs.isEmpty() && manifest.length() == 0) {
            return NpmResult(0, "(empty — run 'npm install <pure-js-pkg>' to install from registry.npmjs.org)")
        }
        val sb = StringBuilder()
        val shown = linkedSetOf<String>()
        for (name in localDirs) {
            val ver = runCatching {
                JSONObject(File(localNodeModulesDir, "$name/package.json").readText()).optCleanString("version", "?")
            }.getOrDefault("?")
            sb.appendLine("├── $name@$ver")
            shown.add(name)
        }
        val globalNames = manifest.keys().asSequence().sorted().filter { it !in shown }.toList()
        for (name in globalNames) {
            val ver = manifest.optJSONObject(name)?.optCleanString("version", "?") ?: "?"
            sb.appendLine("├── $name@$ver (sandbox global)")
        }
        return NpmResult(0, sb.toString().trimEnd())
    }

    private fun viewPackage(rawSpec: String?): NpmResult {
        if (rawSpec.isNullOrBlank()) return NpmResult(1, "Usage: npm view <package>")
        val (pkgName, _) = parseSpec(rawSpec)
        val meta = fetchPackageMeta(pkgName)
            ?: return NpmResult(1, "npm error 404 Not found: $pkgName (or device is offline)")
        val latest = meta.optJSONObject("dist-tags")?.optCleanString("latest", "?") ?: "?"
        val verObj = meta.optJSONObject("versions")?.optJSONObject(latest)
        val desc = meta.optCleanString("description")
        val license = meta.optCleanString("license")
        val main = verObj?.optCleanString("main").orEmpty()
        return NpmResult(
            0,
            buildString {
                appendLine("$pkgName@$latest" + if (license.isNotEmpty()) " | $license" else "")
                if (desc.isNotEmpty()) appendLine(desc)
                if (main.isNotEmpty()) appendLine("main: $main")
            }.trimEnd()
        )
    }

    private fun resolveScript(name: String?): NpmResult {
        if (name.isNullOrBlank()) {
            if (!packageJsonFile.exists()) return NpmResult(1, "npm error Missing package.json")
            val scripts = runCatching { JSONObject(packageJsonFile.readText()).optJSONObject("scripts") }.getOrNull()
            if (scripts == null || scripts.length() == 0) return NpmResult(0, "No scripts defined in package.json.")
            val list = scripts.keys().asSequence().sorted().joinToString("\n") { "  $it: ${scripts.optCleanString(it)}" }
            return NpmResult(0, "Available scripts:\n$list")
        }
        if (!packageJsonFile.exists()) {
            return NpmResult(1, "npm error Could not read package.json in ${workingDir.name}")
        }
        val scripts = runCatching { JSONObject(packageJsonFile.readText()).optJSONObject("scripts") }.getOrNull()
        val cmd = scripts?.optCleanString(name).orEmpty()
        if (cmd.isEmpty()) {
            return NpmResult(1, "npm error Missing script: \"$name\"")
        }
        return NpmResult(0, "> $name\n> $cmd", scriptToRun = cmd)
    }

    private fun uninstallCommand(args: List<String>): NpmResult {
        val names = args.filterNot { it.startsWith("-") }
        if (names.isEmpty()) return NpmResult(1, "Usage: npm uninstall <package...>")
        val manifest = loadManifest()
        val pkgJson = if (packageJsonFile.exists()) runCatching { JSONObject(packageJsonFile.readText()) }.getOrNull() else null
        val out = StringBuilder()
        var removed = 0
        for (raw in names) {
            val (name, _) = parseSpec(raw)
            val localDir = File(localNodeModulesDir, name)
            val globalDir = File(globalNodeModulesDir, name)
            var found = false
            if (localDir.exists()) { localDir.deleteRecursively(); found = true }
            if (globalDir.exists()) { globalDir.deleteRecursively(); found = true }
            if (manifest.has(name)) { manifest.remove(name); found = true }
            pkgJson?.optJSONObject("dependencies")?.remove(name)
            pkgJson?.optJSONObject("devDependencies")?.remove(name)
            if (found) {
                removed++
                out.appendLine("removed $name")
            } else {
                out.appendLine("not installed: $name")
            }
        }
        saveManifest(manifest)
        if (pkgJson != null && removed > 0) {
            packageJsonFile.writeText(pkgJson.toString(2) + "\n")
        }
        return NpmResult(0, out.toString().trimEnd().ifEmpty { "up to date" })
    }

    private fun installCommand(args: List<String>): NpmResult {
        val isGlobal = args.any { it == "-g" || it == "--global" }
        val isDev = args.any { it == "-D" || it == "--save-dev" }
        val specs = args.filterNot { it.startsWith("-") }.toMutableList()
        if (specs.isEmpty()) {
            if (!packageJsonFile.exists()) {
                return NpmResult(1, "Usage: npm install <package...> (or run inside a folder containing package.json)")
            }
            val pkgJson = runCatching { JSONObject(packageJsonFile.readText()) }.getOrNull()
                ?: return NpmResult(1, "npm error Invalid package.json")
            pkgJson.optJSONObject("dependencies")?.let { deps ->
                deps.keys().forEach { k -> specs.add("$k@${deps.optCleanString(k)}") }
            }
            pkgJson.optJSONObject("devDependencies")?.let { deps ->
                deps.keys().forEach { k -> specs.add("$k@${deps.optCleanString(k)}") }
            }
            if (specs.isEmpty()) return NpmResult(0, "up to date (no dependencies in package.json)")
        }

        val targetRoot = if (isGlobal) globalNodeModulesDir else localNodeModulesDir
        targetRoot.mkdirs()
        val manifest = loadManifest()
        val visited = hashSetOf<String>()
        val log = StringBuilder()
        var addedCount = 0
        var anyFailed = false
        var anyNativeSkipped = false
        val pkgJsonUpdates = linkedMapOf<String, String>()

        if (isGlobal) {
            log.appendLine("Note: -g installs into sandbox-local global node_modules (no system root binaries).")
        }

        for (spec in specs) {
            val res = installRecursive(spec, targetRoot, manifest, visited, log, depth = 0)
            if (res.installedVersion != null) {
                addedCount++
                if (!isGlobal) pkgJsonUpdates[res.name] = "^${res.installedVersion}"
            }
            if (res.skippedNative) anyNativeSkipped = true
            if (!res.ok) anyFailed = true
        }

        saveManifest(manifest)

        if (!isGlobal && pkgJsonUpdates.isNotEmpty() && packageJsonFile.exists()) {
            runCatching {
                val obj = JSONObject(packageJsonFile.readText())
                val key = if (isDev) "devDependencies" else "dependencies"
                val deps = obj.optJSONObject(key) ?: JSONObject().also { obj.put(key, it) }
                pkgJsonUpdates.forEach { (k, v) -> deps.put(k, v) }
                packageJsonFile.writeText(obj.toString(2) + "\n")
            }
        }

        log.appendLine("added $addedCount package(s) in pure-JS mode.")
        if (anyNativeSkipped) {
            log.appendLine("WARNING: Native binaries (.node/.so/.dll) were skipped for Android W^X safety. Connect /agent or use Termux for native addons.")
        }
        return NpmResult(if (anyFailed) 1 else 0, log.toString().trimEnd())
    }

    private data class InstallStep(
        val name: String,
        val ok: Boolean,
        val installedVersion: String? = null,
        val skippedNative: Boolean = false,
    )

    private fun installRecursive(
        rawSpec: String,
        targetRoot: File,
        manifest: JSONObject,
        visited: MutableSet<String>,
        log: StringBuilder,
        depth: Int,
    ): InstallStep {
        val (pkgName, requestedVer) = parseSpec(rawSpec)
        if (pkgName.isBlank()) return InstallStep(rawSpec, false)
        if (depth > 4) return InstallStep(pkgName, true)
        if (!visited.add(pkgName)) return InstallStep(pkgName, true)

        val existingDir = File(targetRoot, pkgName)
        if (File(existingDir, "package.json").exists() && requestedVer == null) {
            val ver = runCatching { JSONObject(File(existingDir, "package.json").readText()).optCleanString("version") }.getOrDefault("")
            log.appendLine("up to date: $pkgName" + if (ver.isNotEmpty()) "@$ver" else "")
            return InstallStep(pkgName, true, installedVersion = null)
        }

        val meta = fetchPackageMeta(pkgName) ?: run {
            log.appendLine("npm error 404 Could not fetch '$pkgName' from registry.npmjs.org (or device is offline).")
            return InstallStep(pkgName, false)
        }

        val versionsObj = meta.optJSONObject("versions") ?: JSONObject()
        val latestTag = meta.optJSONObject("dist-tags")?.optCleanString("latest").orEmpty()
        val chosenVersion = pickBestVersion(versionsObj, latestTag, requestedVer) ?: run {
            log.appendLine("npm error No matching version found for '$rawSpec'.")
            return InstallStep(pkgName, false)
        }

        val verObj = versionsObj.optJSONObject(chosenVersion) ?: return InstallStep(pkgName, false)
        val tarballUrl = verObj.optJSONObject("dist")?.optCleanString("tarball").orEmpty()
        if (tarballUrl.isEmpty()) {
            log.appendLine("npm error Missing tarball URL for $pkgName@$chosenVersion.")
            return InstallStep(pkgName, false)
        }

        log.appendLine("fetching $pkgName@$chosenVersion...")
        val tgzBytes = fetchBytes(tarballUrl) ?: run {
            log.appendLine("npm error Failed downloading $tarballUrl")
            return InstallStep(pkgName, false)
        }

        val pkgDir = File(targetRoot, pkgName).canonicalFile
        val rootCanon = targetRoot.canonicalFile
        if (!pkgDir.path.startsWith("${rootCanon.path}${File.separator}")) {
            log.appendLine("npm error Invalid package name '$pkgName'.")
            return InstallStep(pkgName, false)
        }
        pkgDir.mkdirs()

        val (extractedCount, skippedNative) = extractTarGz(tgzBytes, pkgDir)
        if (extractedCount == 0 && skippedNative) {
            pkgDir.deleteRecursively()
            log.appendLine("npm error '$pkgName@$chosenVersion' contains only native binaries, which cannot run in the Android sandbox.")
            return InstallStep(pkgName, false, skippedNative = true)
        }

        manifest.put(
            pkgName,
            JSONObject()
                .put("version", chosenVersion)
                .put("main", verObj.optCleanString("main", "index.js"))
                .put("path", pkgDir.absolutePath)
        )

        var anyChildNative = skippedNative
        val deps = verObj.optJSONObject("dependencies")
        if (deps != null) {
            deps.keys().forEach { depName ->
                val depVer = deps.optCleanString(depName)
                val step = installRecursive("$depName@$depVer", targetRoot, manifest, visited, log, depth + 1)
                if (step.skippedNative) anyChildNative = true
            }
        }
        return InstallStep(pkgName, true, installedVersion = chosenVersion, skippedNative = anyChildNative)
    }

    /** Minimal POSIX ustar `.tar.gz` extractor with strict path traversal & native-binary guards. */
    private fun extractTarGz(tgzBytes: ByteArray, destDir: File): Pair<Int, Boolean> {
        val destCanon = destDir.canonicalPath
        var extracted = 0
        var skippedNative = false

        GZIPInputStream(BufferedInputStream(ByteArrayInputStream(tgzBytes))).use { gzis ->
            val header = ByteArray(512)
            while (readFully(gzis, header) == 512) {
                if (header.all { it == 0.toByte() }) break
                val rawName = readCString(header, 0, 100)
                val prefix = readCString(header, 345, 155)
                val fullName = (if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName).replace('\\', '/')
                val sizeStr = readCString(header, 124, 12).trim()
                val size = sizeStr.toLongOrNull(8) ?: 0L
                val typeFlag = header[156].toInt().toChar()

                // npm tarballs wrap contents inside a top-level "package/" folder
                val stripped = fullName.substringAfter('/', missingDelimiterValue = "").trimStart('/')
                val lower = stripped.lowercase()
                val isFile = typeFlag == '0' || typeFlag == '\u0000'

                if (isFile && stripped.isNotEmpty() && !stripped.contains("..")) {
                    if (isBlockedNativeFile(lower)) {
                        skippedNative = true
                        skipFully(gzis, size)
                    } else if (isAllowedJsFile(lower)) {
                        val outFile = File(destDir, stripped).canonicalFile
                        if (outFile.path.startsWith("$destCanon${File.separator}")) {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { fos -> copyExact(gzis, fos, size) }
                            extracted++
                        } else {
                            skipFully(gzis, size)
                        }
                    } else {
                        skipFully(gzis, size)
                    }
                } else {
                    skipFully(gzis, size)
                }

                val rem = (512L - (size % 512L)) % 512L
                if (rem > 0L) skipFully(gzis, rem)
            }
        }
        return extracted to skippedNative
    }

    private fun isBlockedNativeFile(lower: String): Boolean =
        lower.endsWith(".node") || lower.endsWith(".so") || lower.endsWith(".dll") ||
            lower.endsWith(".exe") || lower.endsWith(".dylib") || lower.endsWith(".dex") ||
            lower.endsWith(".jar") || lower.endsWith(".apk") || lower.endsWith(".wasm")

    private fun isAllowedJsFile(lower: String): Boolean =
        lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs") ||
            lower.endsWith(".json") || lower.endsWith(".txt") || lower.endsWith(".md") ||
            lower.endsWith(".ts") || lower.endsWith(".map") ||
            lower == "license" || lower.startsWith("license.") || lower == "readme"

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val trash = ByteArray(4096)
        while (left > 0L) {
            val toRead = minOf(left, trash.size.toLong()).toInt()
            val n = input.read(trash, 0, toRead)
            if (n <= 0) break
            left -= n
        }
    }

    private fun copyExact(input: InputStream, out: java.io.OutputStream, count: Long) {
        var left = count
        val buf = ByteArray(4096)
        while (left > 0L) {
            val toRead = minOf(left, buf.size.toLong()).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun readCString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = (offset + len).coerceAtMost(buf.size)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseSpec(raw: String): Pair<String, String?> {
        val s = raw.trim()
        return if (s.startsWith("@")) {
            val secondAt = s.indexOf('@', startIndex = 1)
            if (secondAt > 0) s.substring(0, secondAt) to s.substring(secondAt + 1)
            else s to null
        } else {
            val at = s.indexOf('@')
            if (at > 0) s.substring(0, at) to s.substring(at + 1)
            else s to null
        }
    }

    private fun pickBestVersion(versionsObj: JSONObject, latestTag: String, requested: String?): String? {
        if (requested.isNullOrBlank() || requested == "latest" || requested == "*") {
            return latestTag.takeIf { versionsObj.has(it) } ?: versionsObj.keys().asSequence().lastOrNull()
        }
        val clean = requested.trim().trimStart('^', '~', '=', 'v')
        if (versionsObj.has(clean)) return clean
        val majorPrefix = clean.substringBefore('.').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        if (majorPrefix != null) {
            val matched = versionsObj.keys().asSequence().filter { it.startsWith("$majorPrefix.") }.lastOrNull()
            if (matched != null) return matched
        }
        return latestTag.takeIf { versionsObj.has(it) }
    }

    private fun fetchPackageMeta(pkgName: String): JSONObject? {
        val encoded = if (pkgName.startsWith("@")) pkgName.replace("/", "%2F") else pkgName
        val url = "https://registry.npmjs.org/$encoded"
        val txt = fetchString(url) ?: return null
        return runCatching { JSONObject(txt) }.getOrNull()
    }

    private fun fetchString(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "OpenCode-Android-Npm/1.0").build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }.getOrNull()

    private fun fetchBytes(url: String): ByteArray? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "OpenCode-Android-Npm/1.0").build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.bytes()
        }
    }.getOrNull()

    private fun loadManifest(): JSONObject {
        if (!manifestFile.exists()) return JSONObject()
        return runCatching { JSONObject(manifestFile.readText()) }.getOrDefault(JSONObject())
    }

    private fun saveManifest(obj: JSONObject) {
        manifestFile.parentFile?.mkdirs()
        manifestFile.writeText(obj.toString(2))
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    companion object {
        const val NPM_VERSION = "10.9.0-opencode (pure-JS registry client)"

        private const val HELP_TEXT = """
npm (OpenCode Pure-JS Sandbox Registry Client)

Usage:
  npm init -y                 Create a package.json file
  npm install <pkg...>        Install pure-JS package(s) from registry.npmjs.org
  npm install                 Install dependencies listed in package.json
  npm uninstall <pkg...>      Remove package(s) from node_modules
  npm list                    List installed packages
  npm view <pkg>              Show package metadata from npm
  npm run <script>            Run a script from package.json
  npm test                    Run scripts.test from package.json
  npm -v, --version           Show version

Note: Extracts pure JS/JSON only into node_modules/ (Rhino ES6 compatible).
Native addons (.node/.so/.dll), V8/ESM-only bundles, and browser/DOM tools still require Termux ('pkg install nodejs') or connecting '/agent'.
"""
    }
}

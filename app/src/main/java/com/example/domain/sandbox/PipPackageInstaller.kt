package com.example.domain.sandbox

import com.example.data.model.optCleanString
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class PipResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Pure-Python PyPI wheel installer compliant with Android W^X & Play System Integrity.
 * Extracts only .py source and metadata into sandbox_env/site-packages; blocks native .so/.pyd/.dex/.jar.
 */
class PipPackageInstaller(
    private val sitePackagesDir: File,
    private val manifestFile: File,
    private val workingDir: File,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun runPip(args: List<String>): PipResult {
        if (args.isEmpty() || args[0] == "--help" || args[0] == "-h") {
            return PipResult(0, HELP_TEXT)
        }
        return when (args[0]) {
            "--version", "-V" -> PipResult(0, "pip 24.2 from ${sitePackagesDir.absolutePath} (python 3.11)")
            "list" -> listInstalled()
            "show" -> showPackage(args.getOrNull(1))
            "uninstall" -> uninstallPackages(args.drop(1).filterNot { it.startsWith("-") })
            "install" -> installCommand(args.drop(1))
            else -> PipResult(1, "ERROR: unknown pip subcommand '${args[0]}'. Try 'pip list', 'pip install <pkg>', 'pip show <pkg>', or 'pip uninstall <pkg>'.")
        }
    }

    private fun listInstalled(): PipResult {
        val manifest = loadManifest()
        if (manifest.length() == 0) {
            return PipResult(0, "Package    Version\n---------- -------\n(none installed; run 'pip install <pure-python-pkg>')")
        }
        val sb = StringBuilder("Package                  Version\n------------------------ ----------\n")
        val names = manifest.keys().asSequence().sorted().toList()
        for (name in names) {
            val ver = manifest.optJSONObject(name)?.optCleanString("version", "?") ?: "?"
            sb.append(name.padEnd(25)).append(ver).append('\n')
        }
        return PipResult(0, sb.toString().trimEnd())
    }

    private fun showPackage(name: String?): PipResult {
        if (name.isNullOrBlank()) return PipResult(1, "ERROR: Please provide a package name.")
        val key = normalizeName(name)
        val obj = loadManifest().optJSONObject(key) ?: return PipResult(1, "WARNING: Package(s) not found: $name")
        return PipResult(
            0,
            buildString {
                appendLine("Name: ${obj.optCleanString("name", key)}")
                appendLine("Version: ${obj.optCleanString("version")}")
                appendLine("Summary: ${obj.optCleanString("summary")}")
                appendLine("Location: ${sitePackagesDir.absolutePath}")
            }.trimEnd()
        )
    }

    private fun uninstallPackages(names: List<String>): PipResult {
        if (names.isEmpty()) return PipResult(1, "ERROR: You must give at least one requirement to uninstall.")
        val manifest = loadManifest()
        val out = StringBuilder()
        for (raw in names) {
            val key = normalizeName(raw)
            val entry = manifest.optJSONObject(key)
            if (entry == null) {
                out.appendLine("WARNING: Skipping $raw as it is not installed.")
                continue
            }
            val files = entry.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val rel = files.optString(i)
                if (rel.isNotEmpty()) File(sitePackagesDir, rel).delete()
            }
            manifest.remove(key)
            out.appendLine("Successfully uninstalled $raw-${entry.optString("version")}")
        }
        saveManifest(manifest)
        return PipResult(0, out.toString().trimEnd())
    }

    private fun installCommand(args: List<String>): PipResult {
        val specs = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "-r" || a == "--requirement" -> {
                    val reqFile = args.getOrNull(++i) ?: return PipResult(1, "ERROR: -r requires a file path")
                    val f = File(workingDir, reqFile)
                    if (!f.exists()) return PipResult(1, "ERROR: Could not open requirements file: $reqFile")
                    f.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { specs.add(it) }
                }
                a.startsWith("-") -> Unit
                else -> specs.add(a)
            }
            i++
        }
        if (specs.isEmpty()) return PipResult(1, "ERROR: You must give at least one requirement to install.")

        sitePackagesDir.mkdirs()
        val manifest = loadManifest()
        val visited = hashSetOf<String>()
        val log = StringBuilder()
        var anyFailed = false

        for (spec in specs) {
            val ok = installRecursive(spec, manifest, visited, log, depth = 0)
            if (!ok) anyFailed = true
        }
        saveManifest(manifest)
        return PipResult(if (anyFailed) 1 else 0, log.toString().trimEnd())
    }

    private fun installRecursive(
        spec: String,
        manifest: JSONObject,
        visited: MutableSet<String>,
        log: StringBuilder,
        depth: Int,
    ): Boolean {
        if (depth > 4) return true
        val parsedName = spec.split(Regex("[=<>!~\\[]"), limit = 2)[0].trim()
        val pinnedVer = if ("==" in spec) spec.substringAfter("==").substringBefore(";").trim() else null
        val norm = normalizeName(parsedName)
        if (!visited.add(norm)) return true

        if (norm in BUILTIN_STDLIB_MODULES) {
            log.appendLine("Requirement already satisfied: $parsedName is part of Python 3.11's built-in standard library.")
            return true
        }

        val existing = manifest.optJSONObject(norm)
        if (existing != null && (pinnedVer == null || existing.optCleanString("version") == pinnedVer)) {
            log.appendLine("Requirement already satisfied: $parsedName (${existing.optCleanString("version")})")
            return true
        }

        val apiUrl = if (pinnedVer != null) "https://pypi.org/pypi/$norm/$pinnedVer/json" else "https://pypi.org/pypi/$norm/json"
        log.appendLine("Collecting $spec")
        val metaJson = fetchString(apiUrl) ?: run {
            log.appendLine("ERROR: Could not find package '$parsedName' on PyPI (or device is offline).")
            return false
        }

        val root = try { JSONObject(metaJson) } catch (_: Exception) {
            log.appendLine("ERROR: Invalid PyPI response for '$parsedName'.")
            return false
        }
        val info = root.optJSONObject("info") ?: JSONObject()
        val version = info.optCleanString("version", pinnedVer ?: "0.0.0")
        val summary = info.optCleanString("summary", "")
        val urls = root.optJSONArray("urls") ?: JSONArray()
        var wheelUrl: String? = null
        var wheelName = ""
        for (idx in 0 until urls.length()) {
            val u = urls.optJSONObject(idx) ?: continue
            val fn = u.optCleanString("filename")
            if (fn.endsWith("-none-any.whl")) {
                wheelUrl = u.optCleanString("url")
                wheelName = fn
                break
            }
        }
        if (wheelUrl == null) {
            log.appendLine("ERROR: '$parsedName' ($version) requires native C/shared-library binaries (no pure-Python *-none-any.whl wheel). Connect /agent to your computer for native packages.")
            return false
        }

        log.appendLine("  Downloading $wheelName")
        val bytes = fetchBytes(wheelUrl) ?: run {
            log.appendLine("ERROR: Failed downloading $wheelUrl")
            return false
        }

        val extractedFiles = JSONArray()
        var skippedNative = false
        val rootCanon = sitePackagesDir.canonicalPath
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val entryName = entry.name.replace('\\', '/')
                    if (!entryName.contains("..")) {
                        val lower = entryName.lowercase()
                        if (lower.endsWith(".so") || lower.endsWith(".pyd") || lower.endsWith(".dll") ||
                            lower.endsWith(".dex") || lower.endsWith(".jar") || lower.endsWith(".apk")
                        ) {
                            skippedNative = true
                        } else if (isAllowedWheelFile(lower)) {
                            val dest = File(sitePackagesDir, entryName).canonicalFile
                            if (dest.path.startsWith("$rootCanon${File.separator}")) {
                                dest.parentFile?.mkdirs()
                                dest.writeBytes(zis.readBytes())
                                extractedFiles.put(entryName)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (skippedNative && extractedFiles.length() == 0) {
            log.appendLine("ERROR: '$parsedName' contains only native binaries, which are blocked in the Android sandbox.")
            return false
        }

        manifest.put(
            norm,
            JSONObject()
                .put("name", info.optCleanString("name", parsedName))
                .put("version", version)
                .put("summary", summary)
                .put("files", extractedFiles)
        )
        log.appendLine("Successfully installed $parsedName-$version")
        if (skippedNative) {
            log.appendLine("WARNING: Skipped native binaries (.so/.pyd/.dll) in '$parsedName'; parts requiring compiled extensions may fail in the sandbox.")
        }

        val requiresDist = info.optJSONArray("requires_dist") ?: JSONArray()
        for (rIdx in 0 until requiresDist.length()) {
            val req = requiresDist.optString(rIdx)
            if (req.isNotBlank() && ";" !in req) {
                installRecursive(req, manifest, visited, log, depth + 1)
            }
        }
        return true
    }

    private fun isAllowedWheelFile(lower: String): Boolean {
        return lower.endsWith(".py") || lower.endsWith(".pyi") || lower.endsWith(".txt") ||
            lower.endsWith(".json") || lower.endsWith(".cfg") || lower.endsWith(".toml") ||
            lower.endsWith(".md") || lower.endsWith("/metadata") || lower.endsWith("/record") ||
            lower.endsWith("/top_level.txt")
    }

    private fun fetchString(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "OpenCode-Android-Pip/1.0").build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }.getOrNull()

    private fun fetchBytes(url: String): ByteArray? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "OpenCode-Android-Pip/1.0").build()).execute().use { resp ->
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

    private fun normalizeName(raw: String): String = raw.lowercase().replace('_', '-').replace('.', '-')

    companion object {
        private val BUILTIN_STDLIB_MODULES = setOf(
            "re", "math", "json", "sys", "os", "random", "time", "datetime",
            "hashlib", "base64", "statistics", "string", "collections", "urllib", "sqlite3",
            "zipfile", "shutil", "platform",
        )

        private const val HELP_TEXT = """
pip (OpenCode Pure-Python Sandbox Installer)

Usage:
  pip install <package> [...]      Install pure-Python packages from PyPI
  pip install -r requirements.txt  Install from requirements file
  pip list                         List installed packages
  pip show <package>               Show package info
  pip uninstall <package>          Remove a package
  pip --version                    Show pip version
"""
    }
}

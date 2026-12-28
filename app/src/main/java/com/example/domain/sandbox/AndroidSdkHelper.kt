package com.example.domain.sandbox

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

object AndroidSdkHelper {

    const val JAVA_VERSION = "17-bridge"
    const val SDK_VERSION = "35-bridge"

    val JAVA_BINARIES = listOf("java", "javac", "javap", "jar")
    val ANDROID_SDK_BINARIES = listOf(
        "android",
        "sdkmanager",
        "gradle",
        "gradlew",
        "./gradlew",
        "adb",
        "apkbuild",
        "aapt2",
        "d8",
        "apksigner",
    )

    private val PACKAGE_ID_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$""")
    private val PROJECT_NAME_REGEX = Regex("""^[A-Za-z0-9._-]+$""")
    private val CLASS_DECL_REGEX = Regex("""\b(class|interface|enum|record)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val PACKAGE_DECL_REGEX = Regex("""(?m)^\s*package\s+([a-zA-Z_][a-zA-Z0-9_.]*)\s*;?""")

    fun isRemoteForwardable(cmdName: String, args: List<String>): Boolean {
        val normalized = normalizeCmd(cmdName)
        if (normalized in JAVA_BINARIES) return true
        return when (normalized) {
            "gradle", "gradlew", "sdkmanager", "adb", "aapt2", "d8", "apksigner" -> true
            "apkbuild" -> {
                val sub = args.firstOrNull()?.lowercase() ?: "debug"
                sub in setOf("debug", "release", "build", "assembledebug", "assemblerelease", "clean")
            }
            else -> false
        }
    }

    fun resolveRemoteCommandLine(cmdName: String, args: List<String>, rawSegment: String): String {
        val normalized = normalizeCmd(cmdName)
        if (normalized == "apkbuild") {
            val variant = when (args.firstOrNull()?.lowercase()) {
                "release", "assemblerelease" -> "assembleRelease"
                "clean" -> "clean assembleDebug"
                else -> "assembleDebug"
            }
            return "if [ -x ./gradlew ]; then ./gradlew $variant; else gradle $variant; fi"
        }
        return rawSegment
    }

    fun normalizeCmd(raw: String): String = when (raw) {
        "./gradlew" -> "gradlew"
        else -> raw
    }

    fun runLocalCommand(
        cmdName: String,
        args: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        val cmd = normalizeCmd(cmdName)
        return when (cmd) {
            "android" -> runAndroidCommand(args, workingDir, sandboxRoot, agentConnected)
            "apkbuild" -> runApkBuildLocal(args, workingDir, sandboxRoot, agentConnected)
            "javac" -> runJavacLocal(args, workingDir, sandboxRoot, agentConnected)
            "java" -> runJavaLocal(args, agentConnected)
            "javap", "jar" -> ToolExecOutput(
                1,
                unavailableBuildToolMessage(cmd, agentConnected),
            )
            "sdkmanager" -> runSdkManagerLocal(args, agentConnected)
            "gradle", "gradlew" -> runGradleLocal(cmd, args, workingDir, sandboxRoot, agentConnected)
            "adb" -> runAdbLocal(args, agentConnected)
            "aapt2", "d8", "apksigner" -> ToolExecOutput(
                1,
                unavailableBuildToolMessage(cmd, agentConnected),
            )
            else -> ToolExecOutput(127, "$cmdName: command not found")
        }
    }

    private fun runAndroidCommand(
        args: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        val sub = args.firstOrNull()?.lowercase() ?: "help"
        return when (sub) {
            "init", "new", "create" -> {
                val rest = args.drop(1)
                val useKotlin = rest.any { it == "--kotlin" || it == "-k" }
                val positional = rest.filterNot { it.startsWith("-") }
                val projectDirName = positional.getOrNull(0)
                    ?: return ToolExecOutput(1, "Usage: android init <ProjectDir> [com.example.myapp] [--kotlin]")
                val packageId = positional.getOrNull(1)
                    ?: "com.example.${projectDirName.lowercase().replace(Regex("[^a-z0-9]"), "").ifEmpty { "myapp" }}"
                scaffoldAndroidProject(workingDir, sandboxRoot, projectDirName, packageId, useKotlin)
            }
            "check", "validate", "lint" -> {
                val projectDirName = args.getOrNull(1) ?: "."
                validateAndroidProject(workingDir, sandboxRoot, projectDirName)
            }
            "ci", "workflow" -> {
                val projectDirName = args.getOrNull(1) ?: "."
                writeGitHubWorkflow(workingDir, sandboxRoot, projectDirName)
            }
            "env", "doctor", "status" -> ToolExecOutput(0, formatEnvironmentReport(agentConnected))
            "version", "--version", "-v" -> ToolExecOutput(
                0,
                "android-sdk helper $SDK_VERSION (local scaffolding/validation + remote /agent & GitHub Actions APK builds)",
            )
            else -> ToolExecOutput(0, ANDROID_HELP)
        }
    }

    private fun runApkBuildLocal(
        args: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        val sub = args.firstOrNull()?.lowercase() ?: "status"
        return when (sub) {
            "init" -> runAndroidCommand(args, workingDir, sandboxRoot, agentConnected)
            "check", "validate" -> runAndroidCommand(args, workingDir, sandboxRoot, agentConnected)
            "ci", "workflow" -> runAndroidCommand(args, workingDir, sandboxRoot, agentConnected)
            "help", "--help", "-h" -> ToolExecOutput(0, APKBUILD_HELP)
            else -> {
                val targetArg = args.firstOrNull { !it.startsWith("-") && it.lowercase() !in setOf("debug", "release", "build", "assembledebug", "assemblerelease", "clean") } ?: "."
                val checkTarget = resolveSafePath(workingDir, targetArg, sandboxRoot)
                val checkSection = if (checkTarget != null && checkTarget.exists()) {
                    val v = validateAndroidProject(workingDir, sandboxRoot, targetArg)
                    "Pre-flight validation:\n${v.output}\n\n"
                } else {
                    ""
                }
                val variant = if (sub.contains("release")) "assembleRelease" else "assembleDebug"
                ToolExecOutput(
                    1,
                    checkSection + buildString {
                        appendLine("Local APK compilation is unavailable directly inside an unrooted Android app:")
                        appendLine("  - Android 10+ (W^X) blocks executing downloaded javac/aapt2/d8/apksigner binaries.")
                        appendLine("  - Google Play Policy prohibits downloading/executing external .jar, .dex, or .so code at runtime.")
                        appendLine()
                        appendLine("Compile a real signed APK using either:")
                        appendLine("  1. Connect your PC via /agent (with JDK 17 + Android SDK installed), then run:")
                        appendLine("       apkbuild ${if (variant == "assembleRelease") "release" else "debug"}   (or ./gradlew $variant)")
                        appendLine("  2. Push your project to GitHub using the generated CI workflow:")
                        appendLine("       android ci <ProjectDir>   -> creates .github/workflows/build-apk.yml")
                        appendLine("     GitHub Actions builds the real APK and uploads it as an artifact.")
                    }.trimEnd(),
                )
            }
        }
    }

    private fun runJavacLocal(
        args: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        if (args.isEmpty() || args.first() in setOf("-version", "--version")) {
            return ToolExecOutput(
                0,
                "javac $JAVA_VERSION (local static syntax checker; full bytecode compile requires /agent PC with JDK 17+)",
            )
        }
        if (args.first() in setOf("-help", "--help", "-h")) {
            return ToolExecOutput(
                0,
                "Usage: javac <File.java...>\n" +
                    "  Offline mode: runs real static syntax/brace/package checks on .java files.\n" +
                    "  Connected /agent mode: runs real host javac to compile .class bytecode.",
            )
        }
        val files = args.filterNot { it.startsWith("-") }
        if (files.isEmpty()) {
            return ToolExecOutput(1, "javac: no source files specified")
        }
        return checkJavaFiles(files, workingDir, sandboxRoot, agentConnected)
    }

    private fun runJavaLocal(args: List<String>, agentConnected: Boolean): ToolExecOutput {
        if (args.isEmpty() || args.first() in setOf("-version", "--version")) {
            return ToolExecOutput(
                0,
                "java $JAVA_VERSION (local checker mode; full JVM execution requires /agent PC with JDK 17+)",
            )
        }
        return ToolExecOutput(1, unavailableBuildToolMessage("java", agentConnected))
    }

    private fun runSdkManagerLocal(args: List<String>, agentConnected: Boolean): ToolExecOutput {
        val first = args.firstOrNull()?.lowercase() ?: "--help"
        return when (first) {
            "--version", "-v" -> ToolExecOutput(0, "sdkmanager $SDK_VERSION (local helper)")
            "--list", "list" -> ToolExecOutput(
                0,
                buildString {
                    appendLine("Local Android SDK Sandbox Helper ($SDK_VERSION)")
                    appendLine("  Installed locally (on-device, policy-compliant):")
                    appendLine("    - android init       Scaffold valid Gradle + Manifest + CI Android project")
                    appendLine("    - android check      XML + Gradle + Java/Kotlin static validator")
                    appendLine("    - android ci         Generate .github/workflows/build-apk.yml")
                    appendLine("    - javac <file.java>  Local Java syntax/brace/package checker")
                    appendLine()
                    appendLine("  Requires connected /agent PC or GitHub Actions (not downloadable in-app):")
                    appendLine("    - platforms;android-35")
                    appendLine("    - build-tools;35.0.0 (aapt2, d8, zipalign, apksigner)")
                    appendLine("    - platform-tools (adb)")
                    appendLine("    - OpenJDK 17 (javac, java, jar)")
                    appendLine()
                    append(if (agentConnected) "Status: /agent connected — sdkmanager commands will forward automatically." else "Status: local-only mode. Run /agent to connect a PC with Android SDK.")
                }.trimEnd(),
            )
            else -> ToolExecOutput(1, unavailableBuildToolMessage("sdkmanager", agentConnected))
        }
    }

    private fun runGradleLocal(
        cmd: String,
        args: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        val first = args.firstOrNull()?.lowercase() ?: "--help"
        return when (first) {
            "--version", "-v" -> ToolExecOutput(0, "$cmd $SDK_VERSION (local project validator; full builds require /agent or GitHub Actions)")
            "init" -> runAndroidCommand(listOf("init") + args.drop(1), workingDir, sandboxRoot, agentConnected)
            "check" -> validateAndroidProject(workingDir, sandboxRoot, ".")
            else -> ToolExecOutput(
                1,
                unavailableBuildToolMessage(cmd, agentConnected) +
                    "\nTip: run 'android check .' to validate project files locally, or 'android ci .' for GitHub Actions APK builds.",
            )
        }
    }

    private fun runAdbLocal(args: List<String>, agentConnected: Boolean): ToolExecOutput {
        if (args.firstOrNull() in setOf("version", "--version", "-v")) {
            return ToolExecOutput(0, "adb $SDK_VERSION (requires /agent PC for device bridge)")
        }
        return ToolExecOutput(1, unavailableBuildToolMessage("adb", agentConnected))
    }

    fun scaffoldAndroidProject(
        workingDir: File,
        sandboxRoot: File,
        projectDirName: String,
        packageId: String,
        useKotlin: Boolean = false,
    ): ToolExecOutput {
        val cleanName = projectDirName.trim().removeSuffix("/")
        if (cleanName.isEmpty() || cleanName.contains("..") || !PROJECT_NAME_REGEX.matches(cleanName)) {
            return ToolExecOutput(
                1,
                "Invalid project directory '$projectDirName'. Use simple letters, numbers, '.', '_', or '-' without path traversal.",
            )
        }
        val cleanPkg = packageId.trim()
        if (!PACKAGE_ID_REGEX.matches(cleanPkg)) {
            return ToolExecOutput(
                1,
                "Invalid package ID '$packageId'. Example: com.example.myapp",
            )
        }
        val projectDir = resolveSafePath(workingDir, cleanName, sandboxRoot)
            ?: return ToolExecOutput(1, "Permission denied: '$projectDirName' escapes the sandbox.")

        if (projectDir.exists() && !projectDir.listFiles().isNullOrEmpty()) {
            return ToolExecOutput(1, "Directory '$cleanName' already exists and is not empty.")
        }

        val pkgRelPath = cleanPkg.replace('.', '/')
        val srcExt = if (useKotlin) "kt" else "java"
        val srcDir = File(projectDir, "app/src/main/java/$pkgRelPath")
        val resValuesDir = File(projectDir, "app/src/main/res/values")
        val workflowDir = File(projectDir, ".github/workflows")

        srcDir.mkdirs()
        resValuesDir.mkdirs()
        workflowDir.mkdirs()

        val appLabel = cleanName.replace('-', ' ').replace('_', ' ')
        File(projectDir, "settings.gradle.kts").writeText(settingsGradleTemplate(cleanName))
        File(projectDir, "build.gradle.kts").writeText(rootBuildGradleTemplate(useKotlin))
        File(projectDir, "gradle.properties").writeText(gradlePropertiesTemplate())
        File(projectDir, "app/build.gradle.kts").writeText(appBuildGradleTemplate(cleanPkg, useKotlin))
        File(projectDir, "app/src/main/AndroidManifest.xml").writeText(manifestTemplate())
        File(resValuesDir, "strings.xml").writeText(stringsXmlTemplate(appLabel))
        File(resValuesDir, "themes.xml").writeText(themesXmlTemplate(cleanName))
        File(srcDir, "MainActivity.$srcExt").writeText(
            if (useKotlin) mainActivityKotlinTemplate(cleanPkg, appLabel)
            else mainActivityJavaTemplate(cleanPkg, appLabel),
        )
        File(workflowDir, "build-apk.yml").writeText(githubWorkflowTemplate())

        val lang = if (useKotlin) "Kotlin" else "Java"
        return ToolExecOutput(
            0,
            buildString {
                appendLine("Created Android $lang project '$cleanName' ($cleanPkg):")
                appendLine("  $cleanName/settings.gradle.kts")
                appendLine("  $cleanName/build.gradle.kts")
                appendLine("  $cleanName/gradle.properties")
                appendLine("  $cleanName/app/build.gradle.kts")
                appendLine("  $cleanName/app/src/main/AndroidManifest.xml")
                appendLine("  $cleanName/app/src/main/res/values/strings.xml")
                appendLine("  $cleanName/app/src/main/res/values/themes.xml")
                appendLine("  $cleanName/app/src/main/java/$pkgRelPath/MainActivity.$srcExt")
                appendLine("  $cleanName/.github/workflows/build-apk.yml")
                appendLine()
                appendLine("Next steps:")
                appendLine("  1. Validate locally:  android check $cleanName")
                appendLine("  2. Build real APK:    connect /agent PC (JDK 17 + Android SDK) & run 'cd $cleanName && apkbuild debug'")
                appendLine("                        OR push '$cleanName' to GitHub to build via Actions artifact.")
            }.trimEnd(),
        )
    }

    fun writeGitHubWorkflow(
        workingDir: File,
        sandboxRoot: File,
        projectDirName: String,
    ): ToolExecOutput {
        val projectDir = resolveSafePath(workingDir, projectDirName, sandboxRoot)
            ?: return ToolExecOutput(1, "Permission denied: '$projectDirName' escapes the sandbox.")
        if (!projectDir.exists() || !projectDir.isDirectory) {
            return ToolExecOutput(1, "Directory '$projectDirName' does not exist in sandbox.")
        }
        val wfFile = File(projectDir, ".github/workflows/build-apk.yml")
        wfFile.parentFile?.mkdirs()
        wfFile.writeText(githubWorkflowTemplate())
        return ToolExecOutput(
            0,
            "Wrote GitHub Actions APK build workflow: $projectDirName/.github/workflows/build-apk.yml\n" +
                "Push this project to GitHub to compile app-debug.apk automatically (JDK 17 + Android SDK + Gradle 8.10.2).",
        )
    }

    fun validateAndroidProject(
        workingDir: File,
        sandboxRoot: File,
        projectDirName: String,
    ): ToolExecOutput {
        val projectDir = resolveSafePath(workingDir, projectDirName, sandboxRoot)
            ?: return ToolExecOutput(1, "Permission denied: '$projectDirName' escapes the sandbox.")
        if (!projectDir.exists() || !projectDir.isDirectory) {
            return ToolExecOutput(1, "Directory '$projectDirName' does not exist in sandbox.")
        }

        val issues = mutableListOf<String>()
        val checksPassed = mutableListOf<String>()

        val settingsFile = listOf("settings.gradle.kts", "settings.gradle")
            .map { File(projectDir, it) }
            .firstOrNull { it.isFile }
        if (settingsFile == null) {
            issues.add("Missing settings.gradle.kts (or settings.gradle)")
        } else {
            checkBalancedSyntax(settingsFile.readText(), isKotlin = settingsFile.name.endsWith(".kts"))
                ?.let { issues.add("${settingsFile.name}: $it") }
                ?: checksPassed.add(settingsFile.name)
        }

        val appGradle = listOf("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts", "build.gradle")
            .map { File(projectDir, it) }
            .firstOrNull { it.isFile }
        if (appGradle == null) {
            issues.add("Missing app/build.gradle.kts (or app/build.gradle)")
        } else {
            val rel = appGradle.relativeTo(projectDir).path
            val text = appGradle.readText()
            checkBalancedSyntax(text, isKotlin = appGradle.name.endsWith(".kts"))
                ?.let { issues.add("$rel: $it") }
                ?: checksPassed.add(rel)
            if (rel.startsWith("app/") && !text.contains("applicationId")) {
                issues.add("$rel: missing applicationId declaration")
            }
        }

        val manifestFile = listOf("app/src/main/AndroidManifest.xml", "AndroidManifest.xml")
            .map { File(projectDir, it) }
            .firstOrNull { it.isFile }
        if (manifestFile == null) {
            issues.add("Missing app/src/main/AndroidManifest.xml")
        } else {
            val rel = manifestFile.relativeTo(projectDir).path
            validateManifestXml(manifestFile, rel, issues, checksPassed)
        }

        val stringsFile = listOf("app/src/main/res/values/strings.xml", "res/values/strings.xml")
            .map { File(projectDir, it) }
            .firstOrNull { it.isFile }
        if (stringsFile != null) {
            val rel = stringsFile.relativeTo(projectDir).path
            validatePlainXml(stringsFile, rel, issues, checksPassed)
        }

        val srcFiles = projectDir.walkTopDown()
            .onEnter { it.name !in setOf(".git", "build", ".gradle", ".tmp") }
            .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }
            .toList()
        if (srcFiles.isEmpty()) {
            issues.add("No .java or .kt source files found")
        } else {
            for (sf in srcFiles) {
                val rel = sf.relativeTo(projectDir).path
                val srcErr = validateSourceFile(sf, rel)
                if (srcErr != null) issues.add(srcErr)
                else checksPassed.add(rel)
            }
        }

        val workflowExists = File(projectDir, ".github/workflows/build-apk.yml").isFile
        if (workflowExists) {
            checksPassed.add(".github/workflows/build-apk.yml")
        }

        val report = buildString {
            appendLine("Android project check: ${projectDir.name}")
            if (checksPassed.isNotEmpty()) {
                appendLine("  Passed (${checksPassed.size}): ${checksPassed.joinToString(", ")}")
            }
            if (issues.isEmpty()) {
                append("Result: OK — ready to compile with /agent (JDK 17 + Android SDK) or GitHub Actions.")
            } else {
                appendLine("  Issues (${issues.size}):")
                issues.forEach { appendLine("    - $it") }
                append("Result: FAILED — fix the issues above before building.")
            }
        }
        return ToolExecOutput(if (issues.isEmpty()) 0 else 1, report)
    }

    fun checkJavaFiles(
        rawFiles: List<String>,
        workingDir: File,
        sandboxRoot: File,
        agentConnected: Boolean,
    ): ToolExecOutput {
        val issues = mutableListOf<String>()
        val ok = mutableListOf<String>()
        for (raw in rawFiles) {
            val file = resolveSafePath(workingDir, raw, sandboxRoot)
            if (file == null) {
                issues.add("$raw: permission denied (path escapes sandbox)")
                continue
            }
            if (!file.exists() || !file.isFile) {
                issues.add("$raw: file not found")
                continue
            }
            val err = validateSourceFile(file, raw)
            if (err != null) issues.add(err)
            else ok.add(raw)
        }
        val sb = StringBuilder()
        if (ok.isNotEmpty()) {
            sb.appendLine("Static syntax check passed: ${ok.joinToString(", ")}")
        }
        if (issues.isNotEmpty()) {
            sb.appendLine("Errors found:")
            issues.forEach { sb.appendLine("  - $it") }
        }
        sb.appendLine()
        sb.append(
            if (agentConnected) {
                "Note: /agent is connected; bytecode compilation runs directly on your host machine."
            } else {
                "Note: Bytecode (.class/.dex) compilation is offline-disabled on unrooted Android (W^X & Play Policy).\n" +
                    "Connect a PC via /agent with JDK 17+ to compile and run Java bytecode."
            },
        )
        return ToolExecOutput(if (issues.isEmpty()) 0 else 1, sb.toString().trimEnd())
    }

    private fun validateSourceFile(file: File, label: String): String? {
        val text = runCatching { file.readText() }.getOrElse { return "$label: unreadable (${it.message})" }
        val isKotlin = file.extension == "kt"
        checkBalancedSyntax(text, isKotlin)?.let { return "$label: $it" }
        if (!CLASS_DECL_REGEX.containsMatchIn(text) && !(isKotlin && Regex("""\bfun\s+[A-Za-z_][A-Za-z0-9_]*""").containsMatchIn(text))) {
            return "$label: no class, interface, enum, record, or function declaration found"
        }
        if (file.extension == "java") {
            val pkgMatch = PACKAGE_DECL_REGEX.find(text)
            if (pkgMatch != null) {
                val pkgLine = text.substring(pkgMatch.range.first, text.indexOf('\n', pkgMatch.range.first).takeIf { it >= 0 } ?: text.length)
                if (!pkgLine.trimEnd().endsWith(";")) {
                    return "$label: package declaration is missing trailing semicolon ';'"
                }
            }
        }
        return null
    }

    internal fun checkBalancedSyntax(text: String, isKotlin: Boolean): String? {
        val stack = ArrayDeque<Pair<Char, Int>>()
        var line = 1
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            val next = if (i + 1 < n) text[i + 1] else '\u0000'
            when {
                c == '\n' -> { line++; i++ }
                c == '/' && next == '/' -> {
                    while (i < n && text[i] != '\n') i++
                }
                c == '/' && next == '*' -> {
                    val startLine = line
                    i += 2
                    var closed = false
                    while (i < n) {
                        if (text[i] == '\n') line++
                        if (text[i] == '*' && i + 1 < n && text[i + 1] == '/') {
                            i += 2
                            closed = true
                            break
                        }
                        i++
                    }
                    if (!closed) return "unclosed block comment starting at line $startLine"
                }
                isKotlin && c == '"' && next == '"' && i + 2 < n && text[i + 2] == '"' -> {
                    val startLine = line
                    i += 3
                    var closed = false
                    while (i < n) {
                        if (text[i] == '\n') line++
                        if (text[i] == '"' && i + 1 < n && text[i + 1] == '"' && i + 2 < n && text[i + 2] == '"') {
                            i += 3
                            closed = true
                            break
                        }
                        i++
                    }
                    if (!closed) return "unclosed raw string starting at line $startLine"
                }
                c == '"' || c == '\'' -> {
                    val quote = c
                    val startLine = line
                    i++
                    var closed = false
                    while (i < n) {
                        val sc = text[i]
                        if (sc == '\\' && i + 1 < n) {
                            if (text[i + 1] == '\n') line++
                            i += 2
                            continue
                        }
                        if (sc == quote) {
                            i++
                            closed = true
                            break
                        }
                        if (sc == '\n') {
                            return "unclosed string/char literal at line $startLine"
                        }
                        i++
                    }
                    if (!closed) return "unclosed string/char literal at line $startLine"
                }
                c == '{' || c == '(' || c == '[' -> {
                    stack.addLast(c to line)
                    i++
                }
                c == '}' || c == ')' || c == ']' -> {
                    val expected = when (c) {
                        '}' -> '{'
                        ')' -> '('
                        else -> '['
                    }
                    if (stack.isEmpty()) return "unexpected '$c' at line $line"
                    val (open, openLine) = stack.removeLast()
                    if (open != expected) {
                        return "mismatched '$c' at line $line (opened '$open' at line $openLine)"
                    }
                    i++
                }
                else -> i++
            }
        }
        if (stack.isNotEmpty()) {
            val (open, openLine) = stack.last()
            return "unclosed '$open' starting at line $openLine"
        }
        return null
    }

    private fun secureDocumentBuilderFactory(): DocumentBuilderFactory {
        return DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
    }

    private fun validateManifestXml(
        file: File,
        label: String,
        issues: MutableList<String>,
        passed: MutableList<String>,
    ) {
        val doc = try {
            secureDocumentBuilderFactory().newDocumentBuilder().parse(file)
        } catch (e: Exception) {
            issues.add("$label: invalid XML (${e.message ?: "parse error"})")
            return
        }
        val root = doc.documentElement
        if (root?.tagName != "manifest") {
            issues.add("$label: root element must be <manifest>")
            return
        }
        val apps = doc.getElementsByTagName("application")
        if (apps.length == 0) {
            issues.add("$label: missing <application> element")
            return
        }
        val activities = doc.getElementsByTagName("activity")
        if (activities.length == 0) {
            issues.add("$label: missing <activity> entry point")
            return
        }
        var foundExportIssue = false
        for (idx in 0 until activities.length) {
            val node = activities.item(idx) as? org.w3c.dom.Element ?: continue
            val hasFilter = node.getElementsByTagName("intent-filter").length > 0
            val exported = node.getAttribute("android:exported")
            if (hasFilter && exported.isBlank()) {
                val actName = node.getAttribute("android:name").ifBlank { "activity[$idx]" }
                issues.add("$label: '$actName' has <intent-filter> but is missing android:exported")
                foundExportIssue = true
            }
        }
        if (!foundExportIssue) passed.add(label)
    }

    private fun validatePlainXml(
        file: File,
        label: String,
        issues: MutableList<String>,
        passed: MutableList<String>,
    ) {
        try {
            secureDocumentBuilderFactory().newDocumentBuilder().parse(file)
            passed.add(label)
        } catch (e: Exception) {
            issues.add("$label: invalid XML (${e.message ?: "parse error"})")
        }
    }

    private fun resolveSafePath(workingDir: File, rawPath: String, sandboxRoot: File): File? {
        val raw = rawPath.trim()
        if (raw.isEmpty()) return null
        val rootCanon = runCatching { sandboxRoot.canonicalFile }.getOrNull() ?: return null
        val workCanon = runCatching { workingDir.canonicalFile }.getOrNull() ?: return null
        val tmpRoot = File(rootCanon, ".tmp")
        val isTmpVirtual = raw == "/tmp" || raw.startsWith("/tmp/")
        val expanded = raw
            .replace("\${HOME}", rootCanon.absolutePath)
            .replace("\$HOME", rootCanon.absolutePath)
            .replace("\${TMPDIR}", tmpRoot.absolutePath)
            .replace("\$TMPDIR", tmpRoot.absolutePath)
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

    private fun unavailableBuildToolMessage(cmd: String, agentConnected: Boolean): String = buildString {
        appendLine("'$cmd' cannot execute natively inside an unrooted Android app:")
        appendLine("  - Android 10+ (W^X) prevents running downloaded native JDK/SDK binaries from app storage.")
        appendLine("  - Google Play Policy prohibits downloading/executing external .jar, .dex, or .so files at runtime.")
        appendLine()
        if (agentConnected) {
            append("Tip: /agent is connected — run '$cmd' as a standalone command to forward it to your computer.")
        } else {
            appendLine("To run real '$cmd' and compile APKs:")
            appendLine("  1. Connect your computer via /agent (with JDK 17 + Android SDK installed).")
            appendLine("  2. Or run 'android ci <ProjectDir>' and build automatically on GitHub Actions.")
        }
    }.trimEnd()

    private fun formatEnvironmentReport(agentConnected: Boolean): String = buildString {
        appendLine("Java & Android SDK Sandbox Status")
        appendLine("  Mode:        ${if (agentConnected) "Remote /agent connected (real builds enabled)" else "On-device helper (scaffold & validate)"}")
        appendLine("  JAVA_HOME:   ${if (agentConnected) "Uses host machine JAVA_HOME (JDK 17+ recommended)" else "Not executable on-device (W^X / Play Policy)"}")
        appendLine("  ANDROID_HOME:${if (agentConnected) "Uses host machine ANDROID_HOME (API 35+)" else " Not executable on-device (use /agent or GitHub Actions)"}")
        appendLine("  Local tools: android init, android check, android ci, javac (syntax check)")
    }.trimEnd()

    private fun settingsGradleTemplate(projectName: String): String = """
        pluginManagement {
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                google()
                mavenCentral()
            }
        }
        rootProject.name = "$projectName"
        include(":app")
    """.trimIndent() + "\n"

    private fun rootBuildGradleTemplate(useKotlin: Boolean): String = if (useKotlin) {
        """
            plugins {
                id("com.android.application") version "8.7.3" apply false
                id("org.jetbrains.kotlin.android") version "2.0.21" apply false
            }
        """.trimIndent() + "\n"
    } else {
        """
            plugins {
                id("com.android.application") version "8.7.3" apply false
            }
        """.trimIndent() + "\n"
    }

    private fun gradlePropertiesTemplate(): String = """
        org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
        android.useAndroidX=true
        android.nonTransitiveRClass=true
    """.trimIndent() + "\n"

    private fun appBuildGradleTemplate(packageId: String, useKotlin: Boolean): String = if (useKotlin) {
        """
            plugins {
                id("com.android.application")
                id("org.jetbrains.kotlin.android")
            }

            android {
                namespace = "$packageId"
                compileSdk = 35

                defaultConfig {
                    applicationId = "$packageId"
                    minSdk = 24
                    targetSdk = 35
                    versionCode = 1
                    versionName = "1.0"
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                kotlinOptions {
                    jvmTarget = "17"
                }
            }

            dependencies {
                implementation("androidx.appcompat:appcompat:1.7.0")
            }
        """.trimIndent() + "\n"
    } else {
        """
            plugins {
                id("com.android.application")
            }

            android {
                namespace = "$packageId"
                compileSdk = 35

                defaultConfig {
                    applicationId = "$packageId"
                    minSdk = 24
                    targetSdk = 35
                    versionCode = 1
                    versionName = "1.0"
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
            }

            dependencies {
                implementation("androidx.appcompat:appcompat:1.7.0")
            }
        """.trimIndent() + "\n"
    }

    private fun manifestTemplate(): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android">

            <application
                android:allowBackup="true"
                android:label="@string/app_name"
                android:supportsRtl="true"
                android:theme="@style/AppTheme">
                <activity
                    android:name=".MainActivity"
                    android:exported="true">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                        <category android:name="android.intent.category.LAUNCHER" />
                    </intent-filter>
                </activity>
            </application>

        </manifest>
    """.trimIndent() + "\n"

    private fun stringsXmlTemplate(appLabel: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
            <string name="app_name">$appLabel</string>
        </resources>
    """.trimIndent() + "\n"

    private fun themesXmlTemplate(projectName: String): String {
        val safeTheme = projectName.replace(Regex("[^A-Za-z0-9_]"), "")
        return """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <style name="AppTheme" parent="Theme.AppCompat.DayNight.DarkActionBar" />
                <style name="AppTheme.$safeTheme" parent="AppTheme" />
            </resources>
        """.trimIndent() + "\n"
    }

    private fun mainActivityJavaTemplate(packageId: String, appLabel: String): String = """
        package $packageId;

        import android.os.Bundle;
        import android.view.Gravity;
        import android.widget.TextView;
        import androidx.appcompat.app.AppCompatActivity;

        public class MainActivity extends AppCompatActivity {
            @Override
            protected void onCreate(Bundle savedInstanceState) {
                super.onCreate(savedInstanceState);
                TextView tv = new TextView(this);
                tv.setText("Hello from $appLabel!");
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(20f);
                setContentView(tv);
            }
        }
    """.trimIndent() + "\n"

    private fun mainActivityKotlinTemplate(packageId: String, appLabel: String): String = """
        package $packageId

        import android.os.Bundle
        import android.view.Gravity
        import android.widget.TextView
        import androidx.appcompat.app.AppCompatActivity

        class MainActivity : AppCompatActivity() {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                val tv = TextView(this).apply {
                    text = "Hello from $appLabel!"
                    gravity = Gravity.CENTER
                    textSize = 20f
                }
                setContentView(tv)
            }
        }
    """.trimIndent() + "\n"

    private fun githubWorkflowTemplate(): String = """
        name: Build Android APK

        on:
          push:
            branches: [ main, master ]
          workflow_dispatch:

        jobs:
          build-debug:
            runs-on: ubuntu-latest
            steps:
              - name: Checkout repository
                uses: actions/checkout@v4

              - name: Set up JDK 17
                uses: actions/setup-java@v4
                with:
                  distribution: temurin
                  java-version: "17"

              - name: Set up Android SDK
                uses: android-actions/setup-android@v3

              - name: Set up Gradle
                uses: gradle/actions/setup-gradle@v4
                with:
                  gradle-version: "8.10.2"

              - name: Compile debug APK
                run: gradle assembleDebug --no-daemon

              - name: Upload APK artifact
                uses: actions/upload-artifact@v4
                with:
                  name: app-debug-apk
                  path: app/build/outputs/apk/debug/*.apk
    """.trimIndent() + "\n"

    private const val ANDROID_HELP = """
android — OpenCode Android SDK Sandbox Helper

Commands:
  android init <Dir> [pkg.id] [--kotlin]   Scaffold a ready-to-build Android Gradle project + CI workflow
  android check [Dir]                      Validate Manifest XML, strings.xml, Gradle files, and Java/Kotlin syntax
  android ci [Dir]                         Write .github/workflows/build-apk.yml for cloud APK builds
  android env                              Show Java/Android SDK mode (local helper vs connected /agent)
  android version                          Show helper version

Real APK compilation runs via connected /agent PC (JDK 17 + Android SDK) or GitHub Actions CI.
"""

    private const val APKBUILD_HELP = """
apkbuild — Android APK Build Bridge

Commands:
  apkbuild debug                 Compile debug APK (via connected /agent PC)
  apkbuild release               Compile release APK (via connected /agent PC)
  apkbuild init <Dir> [pkg.id]   Scaffold a new Android Gradle project + GitHub Actions CI
  apkbuild check [Dir]           Run local static validation on project files
  apkbuild ci [Dir]              Generate .github/workflows/build-apk.yml
"""
}

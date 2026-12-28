package com.example.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

class WorkspaceManager(private val context: Context) {

    private var treeUri: Uri? = null
    private var useBuiltIn: Boolean = false

    val isConnected: Boolean
        get() = useBuiltIn || treeUri != null

    val isExternalSaf: Boolean
        get() = !useBuiltIn && treeUri != null

    val displayName: String
        get() = when {
            useBuiltIn -> "app-workspace"
            treeUri != null -> resolveTreeDisplayName(treeUri!!)
            else -> "not connected"
        }

    fun configure(uriString: String, builtIn: Boolean) {
        useBuiltIn = builtIn
        treeUri = if (!builtIn && uriString.isNotBlank()) Uri.parse(uriString) else null
    }

    fun hasActiveWritePermission(): Boolean {
        if (useBuiltIn) return true
        val uri = treeUri ?: return false
        return try {
            val perms = context.contentResolver.persistedUriPermissions
            if (perms.isEmpty()) true else perms.any { it.uri == uri && it.isWritePermission }
        } catch (_: Exception) {
            true
        }
    }

    private fun builtInRoot(): File {
        val dir = File(context.filesDir, "workspace")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun resolveTreeDisplayName(uri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val clean = docId.substringAfterLast(':').substringAfterLast('/')
            clean.ifBlank { "folder" }
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast(':') ?: "folder"
        }
    }

    private fun normalizeParts(rawPath: String?): List<String> {
        val parts = rawPath.orEmpty().replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw IllegalArgumentException("Paths must stay inside the project folder.")
        return parts
    }

    suspend fun listFiles(subPath: String?): String = withContext(Dispatchers.IO) {
        try {
            val parts = normalizeParts(subPath)
            if (useBuiltIn) {
                val root = builtInRoot()
                var target = root
                for (p in parts) target = File(target, p)
                if (!target.exists() || !target.isDirectory) return@withContext "Error: Folder not found."
                val out = mutableListOf<String>()
                val prefix = if (parts.isEmpty()) "" else parts.joinToString("/") + "/"
                walkLocal(target, prefix, 0, out)
                return@withContext if (out.isEmpty()) "(empty folder)" else out.joinToString("\n")
            }
            val uri = treeUri ?: return@withContext "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            val startDocId = if (parts.isEmpty()) rootDocId else navigateSafDocId(uri, rootDocId, parts)
                ?: return@withContext "Error: Folder not found."
            val out = mutableListOf<String>()
            val prefix = if (parts.isEmpty()) "" else parts.joinToString("/") + "/"
            walkSaf(uri, startDocId, prefix, 0, out)
            if (out.isEmpty()) "(empty folder)" else out.joinToString("\n")
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not list files."}"
        }
    }

    suspend fun readFile(rawPath: String): String = withContext(Dispatchers.IO) {
        try {
            val parts = normalizeParts(rawPath)
            if (parts.isEmpty()) return@withContext "Error: A file path is required."
            if (useBuiltIn) {
                var target = builtInRoot()
                for (p in parts) target = File(target, p)
                if (!target.exists() || !target.isFile) return@withContext "Error: File not found: ${parts.joinToString("/")}"
                val bytes = target.readBytes()
                if (bytes.take(4096).any { it == 0.toByte() }) return@withContext "Error: Binary file cannot be read as text."
                val text = bytes.toString(Charsets.UTF_8)
                return@withContext if (text.length > 40_000) text.take(40_000) + "\n…[truncated]" else text
            }
            val uri = treeUri ?: return@withContext "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            val fileDocId = navigateSafDocId(uri, rootDocId, parts)
                ?: return@withContext "Error: File not found: ${parts.joinToString("/")}"
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, fileDocId)
            val bytes = context.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                ?: return@withContext "Error: Could not open ${parts.joinToString("/")}"
            if (bytes.take(4096).any { it == 0.toByte() }) return@withContext "Error: Binary file cannot be read as text."
            val text = bytes.toString(Charsets.UTF_8)
            if (text.length > 40_000) text.take(40_000) + "\n…[truncated]" else text
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not read file."}"
        }
    }

    suspend fun readFileForTool(rawPath: String, offset: Int = 1, limit: Int = 400): String = withContext(Dispatchers.IO) {
        val raw = readFile(rawPath)
        if (raw.startsWith("Error:")) return@withContext raw
        val lines = raw.split("\n")
        val startLine = offset.coerceAtLeast(1)
        val count = limit.coerceIn(1, 2000)
        val startIdx = (startLine - 1).coerceAtMost(lines.size)
        val endIdx = (startIdx + count).coerceAtMost(lines.size)
        if (startIdx >= lines.size) {
            return@withContext "File ${rawPath.trim()} has only ${lines.size} lines (offset $startLine is past EOF)."
        }
        val sb = StringBuilder()
        for (i in startIdx until endIdx) {
            sb.append((i + 1).toString().padStart(4)).append(" | ").append(lines[i])
            if (i + 1 < endIdx) sb.append('\n')
        }
        if (endIdx < lines.size) {
            sb.append("\n…[${lines.size - endIdx} more lines; call read_file with offset=${endIdx + 1}]")
        }
        sb.toString()
    }

    data class EditPreparation(
        val ok: Boolean,
        val error: String? = null,
        val beforeContent: String = "",
        val afterContent: String = "",
        val diffPreview: String = "",
        val replacements: Int = 0,
    )

    suspend fun prepareEdit(
        rawPath: String,
        oldString: String,
        newString: String,
        replaceAll: Boolean = false,
    ): EditPreparation = withContext(Dispatchers.IO) {
        if (oldString.isEmpty()) {
            return@withContext EditPreparation(ok = false, error = "Error: old_string cannot be empty (use write_file to create a new file).")
        }
        val rel = try {
            normalizeParts(rawPath).joinToString("/")
        } catch (e: Exception) {
            return@withContext EditPreparation(ok = false, error = "Error: ${e.message}")
        }
        if (rel.isEmpty()) return@withContext EditPreparation(ok = false, error = "Error: A file path is required.")
        if (rel.startsWith(".git/") || rel == ".git") return@withContext EditPreparation(ok = false, error = "Error: Editing inside .git is not allowed.")

        val current = readFile(rel)
        if (current.startsWith("Error:")) return@withContext EditPreparation(ok = false, error = current)

        var matchCount = 0
        var searchFrom = 0
        while (true) {
            val hit = current.indexOf(oldString, searchFrom)
            if (hit < 0) break
            matchCount++
            searchFrom = hit + oldString.length
        }
        if (matchCount == 0) {
            return@withContext EditPreparation(
                ok = false,
                error = "Error: old_string not found in $rel. Call read_file first to verify exact whitespace and indentation.",
            )
        }
        if (matchCount > 1 && !replaceAll) {
            return@withContext EditPreparation(
                ok = false,
                error = "Error: old_string matched $matchCount times in $rel. Include more surrounding context or pass replace_all=true.",
            )
        }
        val updated = if (replaceAll) current.replace(oldString, newString) else {
            val idx = current.indexOf(oldString)
            current.substring(0, idx) + newString + current.substring(idx + oldString.length)
        }
        val diff = SessionFileDiffTracker.computeUnifiedDiff(rel, current, updated)
        EditPreparation(
            ok = true,
            beforeContent = current,
            afterContent = updated,
            diffPreview = diff,
            replacements = matchCount,
        )
    }

    suspend fun deleteFile(rawPath: String): String = withContext(Dispatchers.IO) {
        try {
            val parts = normalizeParts(rawPath)
            if (parts.isEmpty()) return@withContext "Error: A file path is required."
            if (parts[0] == ".git") return@withContext "Error: Deleting inside .git is not allowed."
            val relPath = parts.joinToString("/")
            if (useBuiltIn) {
                var target = builtInRoot()
                for (p in parts) target = File(target, p)
                if (!target.exists()) return@withContext "Error: File not found: $relPath"
                if (target.isDirectory && !target.listFiles().isNullOrEmpty()) {
                    return@withContext "Error: Directory $relPath is not empty."
                }
                if (!target.delete()) return@withContext "Error: Could not delete $relPath"
                return@withContext "Deleted $relPath."
            }
            val uri = treeUri ?: return@withContext "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            val docId = navigateSafDocId(uri, rootDocId, parts)
                ?: return@withContext "Error: File not found: $relPath"
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            val ok = DocumentsContract.deleteDocument(context.contentResolver, docUri)
            if (ok) "Deleted $relPath." else "Error: Could not delete $relPath"
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not delete file."}"
        }
    }

    suspend fun moveFile(
        sourcePath: String,
        destinationPath: String,
        overwrite: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        try {
            val srcParts = normalizeParts(sourcePath)
            val dstParts = normalizeParts(destinationPath)
            if (srcParts.isEmpty()) return@withContext "Error: A source path is required."
            if (dstParts.isEmpty()) return@withContext "Error: A destination path is required."
            if (srcParts[0] == ".git" || dstParts[0] == ".git") {
                return@withContext "Error: Moving files inside .git is not allowed."
            }
            val srcRel = srcParts.joinToString("/")
            val dstRel = dstParts.joinToString("/")
            if (srcParts == dstParts) {
                return@withContext "Error: Source and destination are the same path ($srcRel)."
            }
            if (dstParts.size > srcParts.size && dstParts.take(srcParts.size) == srcParts) {
                return@withContext "Error: Cannot move '$srcRel' into its own subdirectory '$dstRel'."
            }

            if (useBuiltIn) {
                val rootCanon = builtInRoot().canonicalFile
                var srcFile = rootCanon
                for (p in srcParts) srcFile = File(srcFile, p)
                var dstFile = rootCanon
                for (p in dstParts) dstFile = File(dstFile, p)
                val srcCanon = srcFile.canonicalFile
                val dstCanon = dstFile.canonicalFile
                if (!srcCanon.path.startsWith("${rootCanon.path}${File.separator}") ||
                    !dstCanon.path.startsWith("${rootCanon.path}${File.separator}")
                ) {
                    return@withContext "Error: Path escapes the workspace root."
                }
                if (!srcCanon.exists()) {
                    return@withContext "Error: Source not found: $srcRel"
                }
                if (dstCanon.exists()) {
                    if (!overwrite) {
                        return@withContext "Error: Destination already exists: $dstRel. Pass overwrite=true to replace it."
                    }
                    if (dstCanon.isDirectory && srcCanon.isFile) {
                        return@withContext "Error: Cannot replace directory '$dstRel' with file '$srcRel'."
                    }
                    if (dstCanon.isFile && srcCanon.isDirectory) {
                        return@withContext "Error: Cannot replace file '$dstRel' with directory '$srcRel'."
                    }
                    if (dstCanon.isDirectory && !dstCanon.listFiles().isNullOrEmpty()) {
                        return@withContext "Error: Destination directory '$dstRel' is not empty."
                    }
                    if (!dstCanon.delete()) {
                        return@withContext "Error: Could not overwrite existing '$dstRel'."
                    }
                }
                dstCanon.parentFile?.mkdirs()
                val renamed = srcCanon.renameTo(dstCanon)
                if (!renamed) {
                    if (srcCanon.isDirectory) {
                        srcCanon.copyRecursively(dstCanon, overwrite = true)
                        srcCanon.deleteRecursively()
                    } else {
                        srcCanon.inputStream().use { input ->
                            dstCanon.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        if (!srcCanon.delete()) {
                            return@withContext "Error: Copied '$srcRel' to '$dstRel' but failed to remove source."
                        }
                    }
                }
                return@withContext "Moved $srcRel -> $dstRel."
            }

            val uri = treeUri ?: return@withContext "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            val srcParentId = navigateSafDocId(uri, rootDocId, srcParts.dropLast(1))
                ?: return@withContext "Error: Source parent not found: $srcRel"
            val srcEntry = findChildDoc(uri, srcParentId, srcParts.last())
                ?: return@withContext "Error: Source not found: $srcRel"
            val (srcDocId, srcIsDir) = srcEntry

            var dstParentId = rootDocId
            for (folderName in dstParts.dropLast(1)) {
                val existing = findChildDoc(uri, dstParentId, folderName)
                dstParentId = if (existing != null) {
                    if (!existing.second) {
                        return@withContext "Error: A file named '$folderName' blocks destination '$dstRel'."
                    }
                    existing.first
                } else {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, dstParentId)
                    val created = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        folderName,
                    ) ?: return@withContext "Error: Could not create directory '$folderName'."
                    DocumentsContract.getDocumentId(created)
                }
            }

            val dstName = dstParts.last()
            val existingDst = findChildDoc(uri, dstParentId, dstName)
            if (existingDst != null) {
                if (!overwrite) {
                    return@withContext "Error: Destination already exists: $dstRel. Pass overwrite=true to replace it."
                }
                if (existingDst.second) {
                    return@withContext "Error: Cannot overwrite directory '$dstRel'."
                }
                val existingUri = DocumentsContract.buildDocumentUriUsingTree(uri, existingDst.first)
                if (!DocumentsContract.deleteDocument(context.contentResolver, existingUri)) {
                    return@withContext "Error: Could not overwrite existing '$dstRel'."
                }
            }

            val srcUri = DocumentsContract.buildDocumentUriUsingTree(uri, srcDocId)
            if (srcParentId == dstParentId) {
                val renamedUri = DocumentsContract.renameDocument(context.contentResolver, srcUri, dstName)
                    ?: return@withContext "Error: Could not rename '$srcRel' to '$dstRel'."
                if (renamedUri.toString().isEmpty()) {
                    return@withContext "Error: Could not rename '$srcRel' to '$dstRel'."
                }
                return@withContext "Moved $srcRel -> $dstRel."
            }

            val movedUri = runCatching {
                val srcParentUri = DocumentsContract.buildDocumentUriUsingTree(uri, srcParentId)
                val dstParentUri = DocumentsContract.buildDocumentUriUsingTree(uri, dstParentId)
                DocumentsContract.moveDocument(context.contentResolver, srcUri, srcParentUri, dstParentUri)
            }.getOrNull()

            if (movedUri != null) {
                if (srcParts.last() != dstName) {
                    DocumentsContract.renameDocument(context.contentResolver, movedUri, dstName)
                        ?: return@withContext "Error: Moved '$srcRel' but failed to rename it to '$dstName'."
                }
                return@withContext "Moved $srcRel -> $dstRel."
            }

            if (srcIsDir) {
                return@withContext "Error: This folder provider does not support moving directories."
            }
            val bytes = context.contentResolver.openInputStream(srcUri)?.use { it.readBytes() }
                ?: return@withContext "Error: Could not read source file '$srcRel'."
            val dstParentUri = DocumentsContract.buildDocumentUriUsingTree(uri, dstParentId)
            val newDocUri = DocumentsContract.createDocument(
                context.contentResolver,
                dstParentUri,
                guessMimeType(dstName),
                dstName,
            ) ?: return@withContext "Error: Could not create destination file '$dstRel'."
            openSafOutputStream(newDocUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return@withContext "Error: Could not write destination file '$dstRel'."
            if (!DocumentsContract.deleteDocument(context.contentResolver, srcUri)) {
                return@withContext "Error: Copied '$srcRel' to '$dstRel' but failed to delete source."
            }
            "Moved $srcRel -> $dstRel."
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not move file."}"
        }
    }

    suspend fun listAllFilePaths(maxFiles: Int = 500): List<String> = withContext(Dispatchers.IO) {
        if (!isConnected) return@withContext emptyList()
        val files = mutableListOf<String>()
        if (useBuiltIn) {
            collectFilesLocal(builtInRoot(), "", 0, maxFiles, files)
            return@withContext files
        }
        val uri = treeUri ?: return@withContext emptyList()
        val rootDocId = DocumentsContract.getTreeDocumentId(uri)
        collectFilesSaf(uri, rootDocId, "", 0, maxFiles, files)
        files
    }

    suspend fun globFiles(pattern: String, subPath: String? = null): String = withContext(Dispatchers.IO) {
        val cleanPattern = pattern.trim().ifEmpty { "*" }
        val baseParts = try {
            normalizeParts(subPath)
        } catch (e: Exception) {
            return@withContext "Error: ${e.message}"
        }
        val regex = SessionFileDiffTracker.globToRegex(cleanPattern)
        val all = listAllFilePaths(1200)
        val prefix = if (baseParts.isEmpty()) "" else baseParts.joinToString("/") + "/"
        val matches = all.filter { rel ->
            if (prefix.isNotEmpty() && !rel.startsWith(prefix)) return@filter false
            val targetRel = if (prefix.isNotEmpty()) rel.removePrefix(prefix) else rel
            regex.matches(targetRel) || (!cleanPattern.contains('/') && regex.matches(targetRel.substringAfterLast('/')))
        }.take(250)
        if (matches.isEmpty()) "(no files matched '$cleanPattern')" else matches.joinToString("\n")
    }

    suspend fun grepFiles(
        pattern: String,
        subPath: String? = null,
        globFilter: String? = null,
        ignoreCase: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        if (pattern.isEmpty()) return@withContext "Error: pattern is required."
        val regex = try {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        } catch (e: Exception) {
            return@withContext "Error: Invalid regex '$pattern': ${e.message}"
        }
        val baseParts = try {
            normalizeParts(subPath)
        } catch (e: Exception) {
            return@withContext "Error: ${e.message}"
        }
        val globRx = globFilter?.trim()?.takeIf { it.isNotEmpty() }?.let { SessionFileDiffTracker.globToRegex(it) }
        val prefix = if (baseParts.isEmpty()) "" else baseParts.joinToString("/") + "/"
        val candidates = listAllFilePaths(600).filter { rel ->
            if (prefix.isNotEmpty() && !rel.startsWith(prefix)) return@filter false
            if (globRx != null) {
                val targetRel = if (prefix.isNotEmpty()) rel.removePrefix(prefix) else rel
                if (!globRx.matches(targetRel) && !globRx.matches(targetRel.substringAfterLast('/'))) return@filter false
            }
            true
        }
        val hits = mutableListOf<String>()
        for (rel in candidates) {
            if (hits.size >= 150) break
            val content = readFile(rel)
            if (content.startsWith("Error:")) continue
            val lines = content.split("\n")
            for ((idx, line) in lines.withIndex()) {
                if (regex.containsMatchIn(line)) {
                    hits.add("$rel:${idx + 1}: ${line.take(220)}")
                    if (hits.size >= 150) break
                }
            }
        }
        if (hits.isEmpty()) "(no matches for '$pattern')" else hits.joinToString("\n")
    }

    suspend fun fileExists(rawPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val parts = normalizeParts(rawPath)
            if (parts.isEmpty()) return@withContext false
            if (useBuiltIn) {
                var target = builtInRoot()
                for (p in parts) target = File(target, p)
                return@withContext target.exists()
            }
            val uri = treeUri ?: return@withContext false
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            navigateSafDocId(uri, rootDocId, parts) != null
        } catch (_: Exception) {
            false
        }
    }

    suspend fun createDirectory(rawPath: String): String = withContext(Dispatchers.IO) {
        try {
            val parts = normalizeParts(rawPath)
            if (parts.isEmpty()) return@withContext "Error: A directory path is required."
            if (parts[0] == ".git") return@withContext "Error: Modifying .git is not allowed."
            val relPath = parts.joinToString("/")

            if (useBuiltIn) {
                var dir = builtInRoot()
                for (p in parts) dir = File(dir, p)
                if (!dir.exists() && !dir.mkdirs()) {
                    return@withContext "Error: Could not create directory $relPath."
                }
                return@withContext "Created directory $relPath/."
            }

            val uri = treeUri ?: return@withContext "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            var currentDirId = rootDocId
            for (folderName in parts) {
                val existing = findChildDoc(uri, currentDirId, folderName)
                currentDirId = if (existing != null) {
                    if (!existing.second) return@withContext "Error: A file named '$folderName' already exists."
                    existing.first
                } else {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, currentDirId)
                    val created = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        folderName,
                    ) ?: return@withContext "Error: Could not create directory $folderName"
                    DocumentsContract.getDocumentId(created)
                }
            }
            "Created directory $relPath/."
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not create directory."}"
        }
    }

    suspend fun writeFile(rawPath: String, content: String): String = withContext(Dispatchers.IO) {
        writeBytesInternal(rawPath, content.toByteArray(Charsets.UTF_8), content.split("\n").size)
    }

    suspend fun writeBytes(rawPath: String, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        writeBytesInternal(rawPath, bytes, lineCount = null)
    }

    private fun writeBytesInternal(rawPath: String, bytes: ByteArray, lineCount: Int?): String {
        return try {
            val parts = normalizeParts(rawPath)
            if (parts.isEmpty()) return "Error: A file path is required."
            if (parts[0] == ".git") return "Error: Writing inside .git is not allowed."
            val relPath = parts.joinToString("/")

            if (useBuiltIn) {
                var dir = builtInRoot()
                for (p in parts.dropLast(1)) {
                    dir = File(dir, p)
                    if (!dir.exists()) dir.mkdirs()
                }
                val file = File(dir, parts.last())
                file.writeBytes(bytes)
                return if (lineCount != null) "Saved $relPath ($lineCount lines)." else "Saved $relPath (${bytes.size} bytes)."
            }

            val uri = treeUri ?: return "Error: No folder connected."
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            var currentDirId = rootDocId
            for (folderName in parts.dropLast(1)) {
                val existing = findChildDoc(uri, currentDirId, folderName)
                currentDirId = if (existing != null) {
                    existing.first
                } else {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, currentDirId)
                    val created = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        folderName,
                    ) ?: return "Error: Could not create folder $folderName"
                    DocumentsContract.getDocumentId(created)
                }
            }

            val fileName = parts.last()
            val existingFile = findChildDoc(uri, currentDirId, fileName)
            val fileUri = if (existingFile != null) {
                DocumentsContract.buildDocumentUriUsingTree(uri, existingFile.first)
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, currentDirId)
                DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    guessMimeType(fileName),
                    fileName,
                ) ?: return "Error: Could not create file $fileName"
            }

            openSafOutputStream(fileUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return "Error: Could not open output stream for $relPath"

            if (lineCount != null) "Saved $relPath ($lineCount lines)." else "Saved $relPath (${bytes.size} bytes)."
        } catch (e: Exception) {
            "Error: ${e.message ?: "Could not write file."}"
        }
    }

    /**
     * Copies files from the connected workspace (Google Files SAF or built-in) into [targetDir]
     * so sandbox terminal commands (`python3`, `node`, `ls`, etc.) operate directly on the user's project.
     * Returns a map of relative path -> byte length / lastModified snapshot for detecting changes back.
     */
    suspend fun syncWorkspaceToDir(targetDir: File, maxBytesPerFile: Int = 1_048_576): Map<String, ByteArray> =
        withContext(Dispatchers.IO) {
            val snapshot = linkedMapOf<String, ByteArray>()
            if (!isConnected) return@withContext snapshot
            targetDir.mkdirs()

            if (useBuiltIn) {
                val root = builtInRoot()
                copyLocalToMirror(root, "", targetDir, maxBytesPerFile, snapshot)
                return@withContext snapshot
            }

            val uri = treeUri ?: return@withContext snapshot
            val rootDocId = DocumentsContract.getTreeDocumentId(uri)
            copySafToMirror(uri, rootDocId, "", targetDir, 0, maxBytesPerFile, snapshot)
            snapshot
        }

    private fun copyLocalToMirror(
        src: File,
        prefix: String,
        mirrorRoot: File,
        maxBytes: Int,
        snapshot: MutableMap<String, ByteArray>,
        depth: Int = 0,
    ) {
        if (depth > 5) return
        val children = src.listFiles() ?: return
        for (child in children) {
            if (child.name == ".git" || child.name == "node_modules") continue
            val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) {
                File(mirrorRoot, rel).mkdirs()
                copyLocalToMirror(child, rel, mirrorRoot, maxBytes, snapshot, depth + 1)
            } else if (child.isFile && child.length() <= maxBytes) {
                val bytes = child.readBytes()
                val dest = File(mirrorRoot, rel)
                dest.parentFile?.mkdirs()
                dest.writeBytes(bytes)
                snapshot[rel] = bytes
            }
        }
    }

    private fun copySafToMirror(
        treeUri: Uri,
        dirDocId: String,
        prefix: String,
        mirrorRoot: File,
        depth: Int,
        maxBytes: Int,
        snapshot: MutableMap<String, ByteArray>,
    ) {
        if (depth > 5) return
        val children = listSafChildren(treeUri, dirDocId)
        for (child in children) {
            if (child.name == ".git" || child.name == "node_modules") continue
            val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDir) {
                File(mirrorRoot, rel).mkdirs()
                copySafToMirror(treeUri, child.docId, rel, mirrorRoot, depth + 1, maxBytes, snapshot)
            } else {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.docId)
                val bytes = runCatching {
                    context.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                }.getOrNull() ?: continue
                if (bytes.size <= maxBytes) {
                    val dest = File(mirrorRoot, rel)
                    dest.parentFile?.mkdirs()
                    dest.writeBytes(bytes)
                    snapshot[rel] = bytes
                }
            }
        }
    }

    private fun openSafOutputStream(fileUri: Uri): OutputStream? {
        val modes = listOf("wt", "w", "rwt")
        for (m in modes) {
            try {
                val s = context.contentResolver.openOutputStream(fileUri, m)
                if (s != null) return s
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun walkLocal(dir: File, prefix: String, depth: Int, out: MutableList<String>) {
        val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
        for (f in children) {
            if (out.size >= 300) return
            if (f.name == "node_modules" || f.name == ".git") continue
            if (f.isDirectory) {
                out.add("$prefix${f.name}/")
                if (depth < 3) walkLocal(f, "$prefix${f.name}/", depth + 1, out)
            } else {
                out.add("$prefix${f.name}")
            }
        }
    }

    private fun collectFilesLocal(dir: File, prefix: String, depth: Int, maxFiles: Int, out: MutableList<String>) {
        if (depth > 5 || out.size >= maxFiles) return
        val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
        for (f in children) {
            if (out.size >= maxFiles) return
            if (f.name == "node_modules" || f.name == ".git" || f.name == "build" || f.name == ".gradle") continue
            val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
            if (f.isDirectory) {
                collectFilesLocal(f, rel, depth + 1, maxFiles, out)
            } else {
                out.add(rel)
            }
        }
    }

    private fun collectFilesSaf(treeUri: Uri, dirDocId: String, prefix: String, depth: Int, maxFiles: Int, out: MutableList<String>) {
        if (depth > 5 || out.size >= maxFiles) return
        val children = listSafChildren(treeUri, dirDocId).sortedBy { it.name.lowercase() }
        for (child in children) {
            if (out.size >= maxFiles) return
            if (child.name == "node_modules" || child.name == ".git" || child.name == "build" || child.name == ".gradle") continue
            val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDir) {
                collectFilesSaf(treeUri, child.docId, rel, depth + 1, maxFiles, out)
            } else {
                out.add(rel)
            }
        }
    }

    private fun walkSaf(treeUri: Uri, dirDocId: String, prefix: String, depth: Int, out: MutableList<String>) {
        val children = listSafChildren(treeUri, dirDocId).sortedBy { it.name.lowercase() }
        for (child in children) {
            if (out.size >= 300) return
            if (child.name == "node_modules" || child.name == ".git") continue
            if (child.isDir) {
                out.add("$prefix${child.name}/")
                if (depth < 3) walkSaf(treeUri, child.docId, "$prefix${child.name}/", depth + 1, out)
            } else {
                out.add("$prefix${child.name}")
            }
        }
    }

    private fun navigateSafDocId(treeUri: Uri, rootDocId: String, parts: List<String>): String? {
        var cur = rootDocId
        for (segment in parts) {
            val found = findChildDoc(treeUri, cur, segment) ?: return null
            cur = found.first
        }
        return cur
    }

    private fun findChildDoc(treeUri: Uri, parentDocId: String, name: String): Pair<String, Boolean>? {
        return listSafChildren(treeUri, parentDocId)
            .firstOrNull { it.name == name }
            ?.let { it.docId to it.isDir }
    }

    private data class SafChild(val docId: String, val name: String, val isDir: Boolean)

    private fun listSafChildren(treeUri: Uri, parentDocId: String): List<SafChild> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val result = mutableListOf<SafChild>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getString(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                result.add(SafChild(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR))
            }
        }
        return result
    }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        return when (ext) {
            "txt" -> "text/plain"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "js", "mjs", "cjs" -> "text/javascript"
            "md" -> "text/markdown"
            "xml" -> "text/xml"
            "py" -> "text/x-python"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    companion object {
        fun folderToolSchemas(readOnly: Boolean = false): JSONArray {
            val arr = JSONArray()
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", "list_files")
                            .put("description", "List files and directories in the user's connected device/Google Files project folder (up to 3 levels deep). Skips node_modules and .git.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject().put(
                                            "path",
                                            JSONObject().put("type", "string").put("description", "Subfolder relative to root. Omit for root.")
                                        )
                                    )
                            )
                    )
            )
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", "read_file")
                            .put("description", "Read a text file with line numbers from the connected project folder. Supports optional 1-based offset and limit for large files.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject()
                                            .put("path", JSONObject().put("type", "string"))
                                            .put("offset", JSONObject().put("type", "integer").put("description", "1-based starting line number (optional)."))
                                            .put("limit", JSONObject().put("type", "integer").put("description", "Max lines to read (optional, default 400)."))
                                    )
                                    .put("required", JSONArray(listOf("path")))
                            )
                    )
            )
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", "glob_files")
                            .put("description", "Find files matching a glob pattern (e.g. '**/*.py', 'src/*.kt') inside the connected folder.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject()
                                            .put("pattern", JSONObject().put("type", "string"))
                                            .put("path", JSONObject().put("type", "string").put("description", "Optional subfolder filter."))
                                    )
                                    .put("required", JSONArray(listOf("pattern")))
                            )
                    )
            )
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", "grep_files")
                            .put("description", "Search text/regex patterns across files in the connected folder. Returns file:line: match.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject()
                                            .put("pattern", JSONObject().put("type", "string").put("description", "Regex pattern to search for."))
                                            .put("path", JSONObject().put("type", "string").put("description", "Optional subfolder filter."))
                                            .put("glob", JSONObject().put("type", "string").put("description", "Optional file glob filter (e.g. '*.py')."))
                                            .put("ignore_case", JSONObject().put("type", "boolean"))
                                    )
                                    .put("required", JSONArray(listOf("pattern")))
                            )
                    )
            )
            if (!readOnly) {
                arr.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "edit_file")
                                .put("description", "Surgical search-and-replace inside an existing file. Prefer edit_file over write_file for modifications to existing files.")
                                .put(
                                    "parameters",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("path", JSONObject().put("type", "string"))
                                                .put("old_string", JSONObject().put("type", "string").put("description", "Exact text to replace (must be unique unless replace_all is true)."))
                                                .put("new_string", JSONObject().put("type", "string").put("description", "Replacement text."))
                                                .put("replace_all", JSONObject().put("type", "boolean"))
                                        )
                                        .put("required", JSONArray(listOf("path", "old_string", "new_string")))
                                )
                        )
                )
                arr.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "write_file")
                                .put("description", "Create or overwrite a code/text file inside the user's connected device/Google Files folder. Parent directories are created automatically.")
                                .put(
                                    "parameters",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("path", JSONObject().put("type", "string"))
                                                .put("content", JSONObject().put("type", "string"))
                                        )
                                        .put("required", JSONArray(listOf("path", "content")))
                                )
                        )
                )
                arr.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "delete_file")
                                .put("description", "Delete a file or empty directory inside the connected project folder.")
                                .put(
                                    "parameters",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject().put("path", JSONObject().put("type", "string"))
                                        )
                                        .put("required", JSONArray(listOf("path")))
                                )
                        )
                )
                arr.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "create_directory")
                                .put("description", "Create a new directory (and any parent directories) inside the user's connected device/Google Files folder.")
                                .put(
                                    "parameters",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject().put(
                                                "path",
                                                JSONObject().put("type", "string").put("description", "Relative directory path to create, e.g. 'src/utils'")
                                            )
                                        )
                                        .put("required", JSONArray(listOf("path")))
                                )
                        )
                )
                arr.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "move_file")
                                .put("description", "Move or rename a file or directory inside the connected project folder. Automatically creates missing destination parent directories.")
                                .put(
                                    "parameters",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put(
                                                    "source",
                                                    JSONObject().put("type", "string").put("description", "Current relative path of the file or directory to move/rename, e.g. 'old.py'"),
                                                )
                                                .put(
                                                    "destination",
                                                    JSONObject().put("type", "string").put("description", "New relative path or name, e.g. 'src/new.py'"),
                                                )
                                                .put(
                                                    "overwrite",
                                                    JSONObject().put("type", "boolean").put("description", "Replace an existing file at destination if true (default false)."),
                                                )
                                        )
                                        .put("required", JSONArray(listOf("source", "destination")))
                                )
                        )
                )
            }
            return arr
        }

        fun todoToolSchema(): JSONObject {
            return JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "todo_write")
                        .put("description", "Create or update the visible task checklist for multi-step coding work so the user can track progress.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject().put(
                                        "todos",
                                        JSONObject()
                                            .put("type", "array")
                                            .put(
                                                "items",
                                                JSONObject()
                                                    .put("type", "object")
                                                    .put(
                                                        "properties",
                                                        JSONObject()
                                                            .put("id", JSONObject().put("type", "string"))
                                                            .put("content", JSONObject().put("type", "string"))
                                                            .put("status", JSONObject().put("type", "string").put("enum", JSONArray(listOf("pending", "in_progress", "completed"))))
                                                    )
                                                    .put("required", JSONArray(listOf("content", "status")))
                                            )
                                    )
                                )
                                .put("required", JSONArray(listOf("todos")))
                        )
                )
        }
    }
}

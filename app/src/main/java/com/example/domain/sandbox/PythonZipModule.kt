package com.example.domain.sandbox

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile as JZipFile
import java.util.zip.ZipOutputStream

internal object PythonZipModule {

    const val ZIP_STORED = 0
    const val ZIP_DEFLATED = 8
    const val ZIP_BZIP2 = 12
    const val ZIP_LZMA = 14

    private data class BufferedEntry(
        val name: String,
        val bytes: ByteArray,
        val isDir: Boolean,
        val compressType: Int,
        val timeMillis: Long,
        val crc: Long,
        val compressedSize: Long,
    )

    fun buildModule(
        workingDir: File,
        out: StringBuilder,
        badZipFileClass: PyClass,
        largeZipFileClass: PyClass,
        resolveSandboxPath: (String) -> File,
        toIterable: (PyVal) -> List<PyVal>,
    ): PyModule {
        val zipInfoClass = PyClass("ZipInfo")

        fun makeZipInfo(
            name: String,
            fileSize: Long = 0L,
            compressSize: Long = 0L,
            compressType: Int = ZIP_STORED,
            crc: Long = 0L,
            timeMillis: Long = System.currentTimeMillis(),
            dateTimeOverride: PyTuple? = null,
        ): PyInstance {
            val dt = dateTimeOverride ?: run {
                val cal = Calendar.getInstance().apply { timeInMillis = timeMillis }
                PyTuple(
                    listOf(
                        PyInt(cal.get(Calendar.YEAR).toLong()),
                        PyInt((cal.get(Calendar.MONTH) + 1).toLong()),
                        PyInt(cal.get(Calendar.DAY_OF_MONTH).toLong()),
                        PyInt(cal.get(Calendar.HOUR_OF_DAY).toLong()),
                        PyInt(cal.get(Calendar.MINUTE).toLong()),
                        PyInt(cal.get(Calendar.SECOND).toLong()),
                    ),
                )
            }
            val inst = PyInstance(zipInfoClass)
            inst.attrs["filename"] = PyStr(name)
            inst.attrs["file_size"] = PyInt(fileSize)
            inst.attrs["compress_size"] = PyInt(compressSize)
            inst.attrs["compress_type"] = PyInt(compressType.toLong())
            inst.attrs["CRC"] = PyInt(crc)
            inst.attrs["date_time"] = dt
            inst.attrs["is_dir"] = PyBuiltin("is_dir") { _, _ ->
                PyBool(pyStr(inst.attrs["filename"] ?: PyStr("")).endsWith("/"))
            }
            return inst
        }

        fun normalizeArcName(raw: String, forceDir: Boolean = false): String {
            val cleaned = raw.replace('\\', '/').trimStart('/')
            val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." }) {
                throw PyRuntimeError("ValueError: unsafe archive member path '$raw'", "ValueError")
            }
            val joined = parts.joinToString("/")
            return if (forceDir && joined.isNotEmpty() && !joined.endsWith("/")) "$joined/" else joined
        }

        fun resolveSafeExtractTarget(baseDir: File, memberName: String): File {
            val norm = memberName.replace('\\', '/')
            if (norm.startsWith("/") || norm.contains(Regex("""^[A-Za-z]:"""))) {
                throw PyRuntimeError("ValueError: unsafe absolute archive entry '$memberName'", "ValueError")
            }
            val baseCanon = baseDir.canonicalFile
            val targetCanon = File(baseCanon, norm).canonicalFile
            if (targetCanon.path != baseCanon.path && !targetCanon.path.startsWith("${baseCanon.path}${File.separator}")) {
                throw PyRuntimeError("PermissionError: archive entry escapes extraction directory: $memberName", "OSError")
            }
            return targetCanon
        }

        fun loadExistingEntries(zipFile: File, defaultCompression: Int): LinkedHashMap<String, BufferedEntry> {
            val map = linkedMapOf<String, BufferedEntry>()
            val jzf = try {
                JZipFile(zipFile)
            } catch (e: Exception) {
                throw PyRuntimeError("BadZipFile: File is not a zip file (${e.message ?: "invalid archive"})", badZipFileClass.name)
            }
            jzf.use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val entry = en.nextElement()
                    val name = entry.name.replace('\\', '/')
                    val data = if (entry.isDirectory) ByteArray(0) else zf.getInputStream(entry).use { it.readBytes() }
                    val crcVal = if (entry.crc >= 0L) entry.crc else computeCrc(data)
                    val method = if (entry.method == ZipEntry.STORED) ZIP_STORED else ZIP_DEFLATED
                    val t = if (entry.time >= 0L) entry.time else System.currentTimeMillis()
                    map[name] = BufferedEntry(
                        name = name,
                        bytes = data,
                        isDir = entry.isDirectory,
                        compressType = if (method == ZIP_STORED && entry.isDirectory) defaultCompression else method,
                        timeMillis = t,
                        crc = crcVal,
                        compressedSize = if (entry.compressedSize >= 0L) entry.compressedSize else data.size.toLong(),
                    )
                }
            }
            return map
        }

        fun writeArchiveToDisk(targetFile: File, entries: Map<String, BufferedEntry>) {
            targetFile.parentFile?.mkdirs()
            val tmpFile = File(targetFile.parentFile ?: workingDir, ".${targetFile.name}.${System.nanoTime()}.tmp")
            try {
                ZipOutputStream(tmpFile.outputStream().buffered()).use { zos ->
                    for (entry in entries.values) {
                        val ze = ZipEntry(entry.name).apply {
                            time = entry.timeMillis
                        }
                        if (entry.isDir) {
                            ze.method = ZipEntry.STORED
                            ze.size = 0L
                            ze.compressedSize = 0L
                            ze.crc = 0L
                            zos.putNextEntry(ze)
                            zos.closeEntry()
                        } else if (entry.compressType == ZIP_STORED) {
                            val crc = computeCrc(entry.bytes)
                            ze.method = ZipEntry.STORED
                            ze.size = entry.bytes.size.toLong()
                            ze.compressedSize = entry.bytes.size.toLong()
                            ze.crc = crc
                            zos.putNextEntry(ze)
                            zos.write(entry.bytes)
                            zos.closeEntry()
                        } else {
                            ze.method = ZipEntry.DEFLATED
                            zos.putNextEntry(ze)
                            zos.write(entry.bytes)
                            zos.closeEntry()
                        }
                    }
                }
                if (targetFile.exists() && !targetFile.delete()) {
                    throw PyRuntimeError("OSError: Cannot replace existing archive ${targetFile.name}", "OSError")
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.inputStream().use { inp -> targetFile.outputStream().use { outS -> inp.copyTo(outS) } }
                    tmpFile.delete()
                }
            } finally {
                if (tmpFile.exists()) tmpFile.delete()
            }
        }

        val zipFileClass = PyClass("ZipFile")

        fun createZipFileInstance(args: List<PyVal>, kwargs: Map<String, PyVal>): PyInstance {
            val fileArg = args.getOrNull(0) ?: kwargs["file"]
                ?: throw PyRuntimeError("TypeError: ZipFile() missing 1 required positional argument: 'file'", "TypeError")
            val rawMode = (args.getOrNull(1) ?: kwargs["mode"])?.let { pyStr(it) } ?: "r"
            val mode = rawMode.trim().ifEmpty { "r" }
            if (mode !in setOf("r", "w", "a", "x")) {
                throw PyRuntimeError("ValueError: ZipFile requires mode 'r', 'w', 'x', or 'a'", "ValueError")
            }
            val compression = (args.getOrNull(2) ?: kwargs["compression"])?.let { pyNum(it).toInt() } ?: ZIP_STORED
            if (compression != ZIP_STORED && compression != ZIP_DEFLATED) {
                throw PyRuntimeError(
                    "NotImplementedError: Only ZIP_STORED (0) and ZIP_DEFLATED (8) are supported in this sandbox",
                    "NotImplementedError",
                )
            }

            val targetFile = resolveSandboxPath(pyStr(fileArg))
            val entries: LinkedHashMap<String, BufferedEntry> = when (mode) {
                "r" -> {
                    if (!targetFile.exists() || !targetFile.isFile) {
                        throw PyRuntimeError("FileNotFoundError: [Errno 2] No such file or directory: '${pyStr(fileArg)}'", "FileNotFoundError")
                    }
                    loadExistingEntries(targetFile, compression)
                }
                "x" -> {
                    if (targetFile.exists()) {
                        throw PyRuntimeError("FileExistsError: [Errno 17] File exists: '${pyStr(fileArg)}'", "OSError")
                    }
                    linkedMapOf()
                }
                "a" -> {
                    if (targetFile.exists() && targetFile.isFile && targetFile.length() > 0L) {
                        loadExistingEntries(targetFile, compression)
                    } else {
                        linkedMapOf()
                    }
                }
                else -> linkedMapOf() // "w"
            }

            var closed = false
            var dirty = (mode == "w" || mode == "x")

            fun ensureOpen() {
                if (closed) {
                    throw PyRuntimeError("ValueError: Attempt to use ZIP archive that was already closed", "ValueError")
                }
            }

            fun ensureWritable() {
                ensureOpen()
                if (mode == "r") {
                    throw PyRuntimeError("ValueError: write() requires mode 'w', 'x', or 'a'", "ValueError")
                }
            }

            val inst = PyInstance(zipFileClass)
            inst.attrs["filename"] = PyStr(targetFile.absolutePath)
            inst.attrs["mode"] = PyStr(mode)
            inst.attrs["compression"] = PyInt(compression.toLong())

            fun flushIfNeeded() {
                if (dirty && mode != "r") {
                    writeArchiveToDisk(targetFile, entries)
                    dirty = false
                }
            }

            inst.attrs["write"] = PyBuiltin("write") { a, kw ->
                ensureWritable()
                val rawSrc = a.getOrNull(0) ?: kw["filename"]
                    ?: throw PyRuntimeError("TypeError: write() missing 1 required positional argument: 'filename'", "TypeError")
                val srcFile = resolveSandboxPath(pyStr(rawSrc))
                if (!srcFile.exists()) {
                    throw PyRuntimeError("FileNotFoundError: [Errno 2] No such file or directory: '${pyStr(rawSrc)}'", "FileNotFoundError")
                }
                val rawArc = (a.getOrNull(1) ?: kw["arcname"])?.takeIf { it !is PyNone }?.let { pyStr(it) }
                    ?: run {
                        val rel = srcFile.relativeToOrSelf(workingDir).path
                        if (rel.startsWith("..")) srcFile.name else rel
                    }
                val cType = (a.getOrNull(2) ?: kw["compress_type"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() } ?: compression
                if (cType != ZIP_STORED && cType != ZIP_DEFLATED) {
                    throw PyRuntimeError("NotImplementedError: Unsupported compress_type $cType", "NotImplementedError")
                }
                val isDir = srcFile.isDirectory
                val arcName = normalizeArcName(rawArc, forceDir = isDir)
                if (arcName.isEmpty()) return@PyBuiltin PyNone
                val data = if (isDir) ByteArray(0) else srcFile.readBytes()
                entries[arcName] = BufferedEntry(
                    name = arcName,
                    bytes = data,
                    isDir = isDir,
                    compressType = cType,
                    timeMillis = srcFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                    crc = computeCrc(data),
                    compressedSize = data.size.toLong(),
                )
                dirty = true
                PyNone
            }

            inst.attrs["writestr"] = PyBuiltin("writestr") { a, kw ->
                ensureWritable()
                val first = a.getOrNull(0) ?: kw["zinfo_or_arcname"]
                    ?: throw PyRuntimeError("TypeError: writestr() missing 'zinfo_or_arcname'", "TypeError")
                val dataArg = a.getOrNull(1) ?: kw["data"]
                    ?: throw PyRuntimeError("TypeError: writestr() missing 'data'", "TypeError")
                val rawName = if (first is PyInstance && first.klass === zipInfoClass) {
                    pyStr(first.attrs["filename"] ?: PyStr(""))
                } else {
                    pyStr(first)
                }
                val cType = (a.getOrNull(2) ?: kw["compress_type"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                    ?: (first as? PyInstance)?.attrs?.get("compress_type")?.let { pyNum(it).toInt() }
                    ?: compression
                val arcName = normalizeArcName(rawName, forceDir = rawName.endsWith("/"))
                val data = pyStr(dataArg).toByteArray(Charsets.UTF_8)
                entries[arcName] = BufferedEntry(
                    name = arcName,
                    bytes = data,
                    isDir = arcName.endsWith("/") && data.isEmpty(),
                    compressType = cType,
                    timeMillis = System.currentTimeMillis(),
                    crc = computeCrc(data),
                    compressedSize = data.size.toLong(),
                )
                dirty = true
                PyNone
            }

            inst.attrs["namelist"] = PyBuiltin("namelist") { _, _ ->
                ensureOpen()
                PyList(entries.keys.map { PyStr(it) }.toMutableList())
            }

            inst.attrs["infolist"] = PyBuiltin("infolist") { _, _ ->
                ensureOpen()
                PyList(entries.values.map { e ->
                    makeZipInfo(e.name, e.bytes.size.toLong(), e.compressedSize, e.compressType, e.crc, e.timeMillis)
                }.toMutableList())
            }

            inst.attrs["getinfo"] = PyBuiltin("getinfo") { a, _ ->
                ensureOpen()
                val name = pyStr(a[0]).replace('\\', '/')
                val e = entries[name]
                    ?: throw PyRuntimeError("KeyError: \"There is no item named '$name' in the archive\"", "KeyError")
                makeZipInfo(e.name, e.bytes.size.toLong(), e.compressedSize, e.compressType, e.crc, e.timeMillis)
            }

            inst.attrs["read"] = PyBuiltin("read") { a, _ ->
                ensureOpen()
                val member = a[0]
                val name = if (member is PyInstance && member.klass === zipInfoClass) {
                    pyStr(member.attrs["filename"] ?: PyStr(""))
                } else {
                    pyStr(member)
                }.replace('\\', '/')
                val e = entries[name]
                    ?: throw PyRuntimeError("KeyError: \"There is no item named '$name' in the archive\"", "KeyError")
                PyStr(e.bytes.toString(Charsets.UTF_8))
            }

            fun extractOne(entry: BufferedEntry, destBase: File): File {
                val outFile = resolveSafeExtractTarget(destBase, entry.name)
                if (entry.isDir) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.writeBytes(entry.bytes)
                }
                return outFile
            }

            inst.attrs["extract"] = PyBuiltin("extract") { a, kw ->
                ensureOpen()
                val member = a.getOrNull(0) ?: kw["member"]
                    ?: throw PyRuntimeError("TypeError: extract() missing 'member'", "TypeError")
                val name = if (member is PyInstance && member.klass === zipInfoClass) {
                    pyStr(member.attrs["filename"] ?: PyStr(""))
                } else {
                    pyStr(member)
                }.replace('\\', '/')
                val e = entries[name]
                    ?: throw PyRuntimeError("KeyError: \"There is no item named '$name' in the archive\"", "KeyError")
                val destArg = (a.getOrNull(1) ?: kw["path"])?.takeIf { it !is PyNone }?.let { pyStr(it) }
                val destBase = if (destArg != null) resolveSandboxPath(destArg) else workingDir
                destBase.mkdirs()
                PyStr(extractOne(e, destBase).absolutePath)
            }

            inst.attrs["extractall"] = PyBuiltin("extractall") { a, kw ->
                ensureOpen()
                val destArg = (a.getOrNull(0) ?: kw["path"])?.takeIf { it !is PyNone }?.let { pyStr(it) }
                val destBase = if (destArg != null) resolveSandboxPath(destArg) else workingDir
                destBase.mkdirs()
                val membersArg = (a.getOrNull(1) ?: kw["members"])?.takeIf { it !is PyNone }
                val selected = if (membersArg != null) {
                    toIterable(membersArg).map { m ->
                        val n = if (m is PyInstance && m.klass === zipInfoClass) pyStr(m.attrs["filename"] ?: PyStr("")) else pyStr(m)
                        entries[n.replace('\\', '/')]
                            ?: throw PyRuntimeError("KeyError: \"There is no item named '$n' in the archive\"", "KeyError")
                    }
                } else {
                    entries.values.toList()
                }
                selected.forEach { extractOne(it, destBase) }
                PyNone
            }

            inst.attrs["testzip"] = PyBuiltin("testzip") { _, _ ->
                ensureOpen()
                flushIfNeeded()
                for (e in entries.values) {
                    if (computeCrc(e.bytes) != e.crc) return@PyBuiltin PyStr(e.name)
                }
                PyNone
            }

            inst.attrs["printdir"] = PyBuiltin("printdir") { _, _ ->
                ensureOpen()
                out.append(String.format(Locale.US, "%-46s %19s %12s\n", "File Name", "Modified", "Size"))
                val cal = Calendar.getInstance()
                for (e in entries.values) {
                    cal.timeInMillis = e.timeMillis
                    val dateStr = String.format(
                        Locale.US,
                        "%04d-%02d-%02d %02d:%02d:%02d",
                        cal.get(Calendar.YEAR),
                        cal.get(Calendar.MONTH) + 1,
                        cal.get(Calendar.DAY_OF_MONTH),
                        cal.get(Calendar.HOUR_OF_DAY),
                        cal.get(Calendar.MINUTE),
                        cal.get(Calendar.SECOND),
                    )
                    out.append(String.format(Locale.US, "%-46s %19s %12d\n", e.name, dateStr, e.bytes.size))
                }
                PyNone
            }

            inst.attrs["close"] = PyBuiltin("close") { _, _ ->
                if (!closed) {
                    flushIfNeeded()
                    closed = true
                }
                PyNone
            }

            inst.attrs["__enter__"] = PyBuiltin("__enter__") { _, _ -> inst }
            inst.attrs["__exit__"] = PyBuiltin("__exit__") { _, _ ->
                if (!closed) {
                    flushIfNeeded()
                    closed = true
                }
                PyBool(false)
            }

            return inst
        }

        return PyModule("zipfile").apply {
            attrs["ZIP_STORED"] = PyInt(ZIP_STORED.toLong())
            attrs["ZIP_DEFLATED"] = PyInt(ZIP_DEFLATED.toLong())
            attrs["ZIP_BZIP2"] = PyInt(ZIP_BZIP2.toLong())
            attrs["ZIP_LZMA"] = PyInt(ZIP_LZMA.toLong())
            attrs["BadZipFile"] = badZipFileClass
            attrs["BadZipfile"] = badZipFileClass
            attrs["LargeZipFile"] = largeZipFileClass
            attrs["ZipInfo"] = PyBuiltin("ZipInfo") { a, kw ->
                val fn = (a.getOrNull(0) ?: kw["filename"])?.let { pyStr(it) } ?: "NoName"
                val dt = (a.getOrNull(1) ?: kw["date_time"]) as? PyTuple
                makeZipInfo(fn, dateTimeOverride = dt)
            }
            attrs["ZipFile"] = PyBuiltin("ZipFile") { a, kw -> createZipFileInstance(a, kw) }
            attrs["is_zipfile"] = PyBuiltin("is_zipfile") { a, _ ->
                val raw = a.firstOrNull()?.let { pyStr(it) } ?: return@PyBuiltin PyBool(false)
                val valid = runCatching {
                    val f = resolveSandboxPath(raw)
                    if (!f.exists() || !f.isFile || f.length() == 0L) false
                    else JZipFile(f).use { it.size() >= 0 }
                }.getOrDefault(false)
                PyBool(valid)
            }
        }
    }

    fun runZipCli(
        args: List<String>,
        workingDir: File,
        resolveSafe: (String) -> File?,
    ): ToolExecOutput {
        var recursive = false
        var quiet = false
        val positional = mutableListOf<String>()
        for (a in args) {
            when {
                a == "--help" || a == "-h" -> return ToolExecOutput(0, "Usage: zip [-r] [-q] <archive.zip> <file_or_dir...>")
                a.startsWith("-") && a.length > 1 && !a.startsWith("--") -> {
                    for (ch in a.drop(1)) {
                        when (ch) {
                            'r' -> recursive = true
                            'q' -> quiet = true
                            else -> return ToolExecOutput(1, "zip: unsupported option '-$ch'")
                        }
                    }
                }
                else -> positional.add(a)
            }
        }
        if (positional.size < 2) {
            return ToolExecOutput(1, "Usage: zip [-r] [-q] <archive.zip> <file_or_dir...>")
        }
        val archiveFile = resolveSafe(positional[0])
            ?: return ToolExecOutput(1, "zip: path escapes sandbox: ${positional[0]}")
        val inputs = positional.drop(1)
        val outLines = StringBuilder()
        return try {
            val collected = linkedMapOf<String, File>()
            val workCanon = workingDir.canonicalFile
            for (raw in inputs) {
                val src = resolveSafe(raw) ?: return ToolExecOutput(1, "zip: path escapes sandbox: $raw")
                if (!src.exists()) {
                    return ToolExecOutput(1, "zip: $raw: No such file or directory")
                }
                if (src.isDirectory) {
                    if (!recursive) {
                        val relDir = src.canonicalFile.relativeToOrSelf(workCanon).path.replace('\\', '/').trimEnd('/') + "/"
                        collected[relDir] = src
                    } else {
                        src.walkTopDown().forEach { f ->
                            if (f.canonicalFile == archiveFile.canonicalFile) return@forEach
                            val rel = f.canonicalFile.relativeToOrSelf(workCanon).path.replace('\\', '/')
                            if (rel.isNotEmpty() && !rel.startsWith("..")) {
                                collected[if (f.isDirectory && !rel.endsWith("/")) "$rel/" else rel] = f
                            }
                        }
                    }
                } else {
                    val rel = src.canonicalFile.relativeToOrSelf(workCanon).path.replace('\\', '/')
                    collected[if (rel.startsWith("..")) src.name else rel] = src
                }
            }
            archiveFile.parentFile?.mkdirs()
            val tmp = File(archiveFile.parentFile ?: workingDir, ".${archiveFile.name}.${System.nanoTime()}.tmp")
            try {
                ZipOutputStream(tmp.outputStream().buffered()).use { zos ->
                    for ((entryName, file) in collected) {
                        val ze = ZipEntry(entryName).apply {
                            time = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
                        }
                        if (file.isDirectory) {
                            ze.method = ZipEntry.STORED
                            ze.size = 0L; ze.compressedSize = 0L; ze.crc = 0L
                            zos.putNextEntry(ze)
                            zos.closeEntry()
                        } else {
                            ze.method = ZipEntry.DEFLATED
                            zos.putNextEntry(ze)
                            file.inputStream().buffered().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                        if (!quiet) outLines.appendLine("  adding: $entryName")
                    }
                }
                if (archiveFile.exists()) archiveFile.delete()
                if (!tmp.renameTo(archiveFile)) {
                    tmp.inputStream().use { inp -> archiveFile.outputStream().use { outS -> inp.copyTo(outS) } }
                    tmp.delete()
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
            ToolExecOutput(0, outLines.toString().trimEnd())
        } catch (e: Exception) {
            ToolExecOutput(1, "zip: ${e.message ?: "failed to create archive"}")
        }
    }

    fun runUnzipCli(
        args: List<String>,
        workingDir: File,
        resolveSafe: (String) -> File?,
    ): ToolExecOutput {
        var listOnly = false
        var quiet = false
        var destRaw: String? = null
        val positional = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when (a) {
                "-l" -> listOnly = true
                "-q" -> quiet = true
                "-o" -> Unit
                "-d" -> {
                    destRaw = args.getOrNull(i + 1) ?: return ToolExecOutput(1, "unzip: -d requires a directory")
                    i++
                }
                "-h", "--help" -> return ToolExecOutput(0, "Usage: unzip [-l] [-o] [-q] <archive.zip> [-d <dest_dir>]")
                else -> positional.add(a)
            }
            i++
        }
        val archiveArg = positional.firstOrNull()
            ?: return ToolExecOutput(1, "Usage: unzip [-l] [-o] [-q] <archive.zip> [-d <dest_dir>]")
        val archiveFile = resolveSafe(archiveArg)
            ?: return ToolExecOutput(1, "unzip: path escapes sandbox: $archiveArg")
        if (!archiveFile.exists() || !archiveFile.isFile) {
            return ToolExecOutput(1, "unzip: cannot find '$archiveArg'")
        }
        val destDir = if (destRaw != null) {
            resolveSafe(destRaw) ?: return ToolExecOutput(1, "unzip: destination escapes sandbox: $destRaw")
        } else {
            workingDir
        }
        val sb = StringBuilder()
        return try {
            JZipFile(archiveFile).use { zf ->
                if (!quiet) sb.appendLine("Archive:  ${archiveFile.name}")
                val en = zf.entries()
                val destCanon = destDir.canonicalFile
                if (!listOnly) destCanon.mkdirs()
                while (en.hasMoreElements()) {
                    val entry = en.nextElement()
                    val name = entry.name.replace('\\', '/')
                    if (listOnly) {
                        sb.appendLine(String.format(Locale.US, "%9d  %s", entry.size.coerceAtLeast(0L), name))
                        continue
                    }
                    if (name.startsWith("/") || name.contains(Regex("""^[A-Za-z]:"""))) {
                        return ToolExecOutput(1, "unzip: unsafe archive entry '$name'")
                    }
                    val target = File(destCanon, name).canonicalFile
                    if (target.path != destCanon.path && !target.path.startsWith("${destCanon.path}${File.separator}")) {
                        return ToolExecOutput(1, "unzip: blocked path traversal entry '$name'")
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        zf.getInputStream(entry).use { inp ->
                            target.outputStream().buffered().use { outS -> inp.copyTo(outS) }
                        }
                    }
                    if (!quiet) sb.appendLine("  inflating: $name")
                }
            }
            ToolExecOutput(0, sb.toString().trimEnd())
        } catch (e: Exception) {
            ToolExecOutput(1, "unzip: ${e.message ?: "invalid zip archive"}")
        }
    }

    private fun computeCrc(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }
}

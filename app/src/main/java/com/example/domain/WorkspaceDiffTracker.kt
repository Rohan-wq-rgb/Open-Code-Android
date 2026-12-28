package com.example.domain

/**
 * Computes compact unified diffs and tracks baseline vs modified file contents during a chat session
 * so `/diff` and Edit approval cards behave like Claude Code.
 */
class SessionFileDiffTracker {
    private val baselines = linkedMapOf<String, String?>() // null => file did not exist before session
    private val latestContents = linkedMapOf<String, String?>() // null => file was deleted

    fun recordBeforeChange(path: String, existedBefore: Boolean, originalContent: String?) {
        val norm = path.replace('\\', '/').trimStart('/')
        if (!baselines.containsKey(norm)) {
            baselines[norm] = if (existedBefore) (originalContent ?: "") else null
        }
    }

    fun recordAfterChange(path: String, newContent: String?) {
        val norm = path.replace('\\', '/').trimStart('/')
        latestContents[norm] = newContent
    }

    fun clear() {
        baselines.clear()
        latestContents.clear()
    }

    fun changedFileCount(): Int = latestContents.keys.count { path ->
        baselines[path] != latestContents[path]
    }

    fun renderSessionDiff(): String {
        val entries = latestContents.entries.filter { (path, current) ->
            baselines[path] != current
        }
        if (entries.isEmpty()) return ""
        val sb = StringBuilder()
        for ((path, current) in entries) {
            val before = baselines[path]
            val diff = computeUnifiedDiff(path, before, current)
            if (diff.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append(diff)
            }
        }
        return sb.toString()
    }

    companion object {
        fun globToRegex(glob: String): Regex {
            val clean = glob.trim().replace('\\', '/').trimStart('/')
            val sb = StringBuilder("^")
            var i = 0
            while (i < clean.length) {
                val c = clean[i]
                when {
                    c == '*' && i + 1 < clean.length && clean[i + 1] == '*' -> {
                        if (i + 2 < clean.length && clean[i + 2] == '/') {
                            sb.append("(?:.*/)?")
                            i += 3
                            continue
                        }
                        sb.append(".*")
                        i += 2
                        continue
                    }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    c == '.' || c == '(' || c == ')' || c == '+' || c == '|' || c == '^' || c == '$' || c == '@' || c == '%' || c == '{' || c == '}' || c == '[' || c == ']' || c == '\\' -> {
                        sb.append('\\').append(c)
                    }
                    else -> sb.append(c)
                }
                i++
            }
            sb.append('$')
            return Regex(sb.toString())
        }

        fun computeUnifiedDiff(
            path: String,
            before: String?,
            after: String?,
            contextLines: Int = 2,
            maxHunkLines: Int = 120,
        ): String {
            if (before == null && after == null) return ""
            if (before == after) return ""
            val oldLines = before?.split("\n") ?: emptyList()
            val newLines = after?.split("\n") ?: emptyList()

            val header = buildString {
                appendLine("--- ${if (before == null) "/dev/null" else "a/$path"}")
                appendLine("+++ ${if (after == null) "/dev/null" else "b/$path"}")
            }

            if (before == null) {
                val shown = newLines.take(maxHunkLines)
                val body = buildString {
                    append(header)
                    appendLine("@@ -0,0 +1,${newLines.size} @@")
                    shown.forEach { appendLine("+$it") }
                    if (newLines.size > maxHunkLines) appendLine("… (+${newLines.size - maxHunkLines} more added lines)")
                }
                return body.trimEnd()
            }

            if (after == null) {
                val shown = oldLines.take(maxHunkLines)
                val body = buildString {
                    append(header)
                    appendLine("@@ -1,${oldLines.size} +0,0 @@")
                    shown.forEach { appendLine("-$it") }
                    if (oldLines.size > maxHunkLines) appendLine("… (-${oldLines.size - maxHunkLines} more deleted lines)")
                }
                return body.trimEnd()
            }

            // Trim common prefix & suffix for compact focused hunks
            var prefix = 0
            val minLen = minOf(oldLines.size, newLines.size)
            while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
                prefix++
            }
            var suffix = 0
            while (suffix < (minLen - prefix) &&
                oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
            ) {
                suffix++
            }

            val oldStart = (prefix - contextLines).coerceAtLeast(0)
            val oldEnd = (oldLines.size - suffix + contextLines).coerceAtMost(oldLines.size)
            val newStart = (prefix - contextLines).coerceAtLeast(0)
            val newEnd = (newLines.size - suffix + contextLines).coerceAtMost(newLines.size)

            val sb = StringBuilder()
            sb.append(header)
            sb.appendLine("@@ -${oldStart + 1},${(oldEnd - oldStart).coerceAtLeast(0)} +${newStart + 1},${(newEnd - newStart).coerceAtLeast(0)} @@")

            var emitted = 0
            for (idx in oldStart until prefix) {
                if (emitted++ >= maxHunkLines) break
                sb.appendLine(" ${oldLines[idx]}")
            }
            for (idx in prefix until (oldLines.size - suffix)) {
                if (emitted++ >= maxHunkLines) break
                sb.appendLine("-${oldLines[idx]}")
            }
            for (idx in prefix until (newLines.size - suffix)) {
                if (emitted++ >= maxHunkLines) break
                sb.appendLine("+${newLines[idx]}")
            }
            val tailStart = oldLines.size - suffix
            for (idx in tailStart until oldEnd) {
                if (emitted++ >= maxHunkLines) break
                sb.appendLine(" ${oldLines[idx]}")
            }
            if (emitted >= maxHunkLines) {
                sb.appendLine("… (diff preview truncated)")
            }
            return sb.toString().trimEnd()
        }
    }
}

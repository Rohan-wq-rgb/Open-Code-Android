package com.example.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.example.data.model.AttachedFile
import com.example.data.model.ContentPart
import com.example.data.model.MessageContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

class AttachmentManager(private val context: Context) {

    companion object {
        const val MAX_FILES = 8
        const val MAX_TEXT_CHARS = 100_000
        const val MAX_TOTAL_TEXT_CHARS = 200_000
        const val MAX_IMAGE_BYTES = 3_000_000L

        fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1_048_576 -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.1f MB", bytes / 1_048_576.0)
        }

        fun buildMessageContent(userText: String, attachments: List<AttachedFile>): MessageContent {
            var body = userText
            for (f in attachments.filter { !it.isImage }) {
                val backtickRuns = Regex("`+").findAll(f.textContent).map { it.value.length }.maxOrNull() ?: 0
                val fence = "`".repeat(maxOf(3, backtickRuns + 1))
                val trunc = if (f.truncated) " (truncated)" else ""
                body += (if (body.isNotEmpty()) "\n\n" else "") +
                    "[Attached file: ${f.name}$trunc]\n$fence\n${f.textContent}\n$fence"
            }
            val images = attachments.filter { it.isImage }
            if (images.isEmpty()) return MessageContent.Text(body)
            val parts = mutableListOf<ContentPart>()
            parts.add(ContentPart.TextPart(body.ifEmpty { "Describe the attached image." }))
            images.forEach { parts.add(ContentPart.ImageUrlPart(it.imageDataUrl)) }
            return MessageContent.Parts(parts)
        }
    }

    suspend fun readAttachments(
        uris: List<Uri>,
        existing: List<AttachedFile>,
    ): Pair<List<AttachedFile>, String?> = withContext(Dispatchers.IO) {
        val added = mutableListOf<AttachedFile>()
        var currentCount = existing.size
        var currentTextTotal = existing.sumOf { it.textContent.length }
        var lastError: String? = null

        for (uri in uris) {
            if (currentCount >= MAX_FILES) {
                lastError = "Max $MAX_FILES files per message."
                break
            }
            try {
                val meta = queryMeta(uri)
                val mime = context.contentResolver.getType(uri).orEmpty()
                val isImage = mime.startsWith("image/") ||
                    meta.first.lowercase().let {
                        it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".webp")
                    }

                if (isImage) {
                    val dataUrl = readImageAsDataUrl(uri)
                    added.add(
                        AttachedFile(
                            id = UUID.randomUUID().toString(),
                            name = meta.first.ifBlank { "image.jpg" },
                            sizeBytes = meta.second,
                            isImage = true,
                            imageDataUrl = dataUrl,
                            previewUri = uri,
                        )
                    )
                    currentCount++
                } else {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Could not read ${meta.first}")
                    if (bytes.take(8192).any { it == 0.toByte() }) {
                        throw IllegalArgumentException("${meta.first} looks binary. Only text, code and images are supported.")
                    }
                    var text = bytes.toString(Charsets.UTF_8)
                    var cut = false
                    if (text.length > MAX_TEXT_CHARS) {
                        text = text.take(MAX_TEXT_CHARS)
                        cut = true
                    }
                    if (currentTextTotal + text.length > MAX_TOTAL_TEXT_CHARS) {
                        throw IllegalArgumentException("Too much text attached (200 KB max in total). Remove a file first.")
                    }
                    added.add(
                        AttachedFile(
                            id = UUID.randomUUID().toString(),
                            name = meta.first.ifBlank { "file.txt" },
                            sizeBytes = bytes.size.toLong(),
                            isImage = false,
                            textContent = text,
                            truncated = cut,
                        )
                    )
                    currentTextTotal += text.length
                    currentCount++
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Failed to attach file."
            }
        }
        added to lastError
    }

    private fun readImageAsDataUrl(uri: Uri): String {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not read image.")
        val mime = context.contentResolver.getType(uri).orEmpty()
        if (raw.size <= MAX_IMAGE_BYTES && (mime == "image/png" || mime == "image/jpeg" || mime == "image/webp")) {
            val b64 = Base64.encodeToString(raw, Base64.NO_WRAP)
            return "data:$mime;base64,$b64"
        }
        val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
            ?: throw IllegalArgumentException("Unsupported image format.")
        val maxDim = 1600
        val scaled = if (bitmap.width > maxDim || bitmap.height > maxDim) {
            val ratio = minOf(maxDim.toFloat() / bitmap.width, maxDim.toFloat() / bitmap.height)
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        val outBytes = baos.toByteArray()
        if (outBytes.size > MAX_IMAGE_BYTES) {
            throw IllegalArgumentException("Image exceeds 3 MB even after compression.")
        }
        val b64 = Base64.encodeToString(outBytes, Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    private fun queryMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0) name = cursor.getString(nIdx) ?: name
                if (sIdx >= 0) size = cursor.getLong(sIdx)
            }
        }
        return name to size
    }
}

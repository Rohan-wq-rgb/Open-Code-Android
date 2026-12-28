package com.example.data.remote

import androidx.annotation.Keep
import com.example.data.local.AppPreferences
import com.example.data.local.ChatEntity
import com.example.data.model.ApiMessage
import com.example.data.model.ContentPart
import com.example.data.model.MessageContent
import com.example.data.model.ToolCallPayload
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties

@Keep
@IgnoreExtraProperties
data class CloudChatItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val ts: Long = 0L,
    val userCount: Long = 0L,
    val messages: List<Map<String, Any?>> = emptyList(),
    @com.google.firebase.firestore.ServerTimestamp val createdAt: Timestamp? = null,
    @com.google.firebase.firestore.ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudPreferencesItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val selectedModel: String = "openrouter/free",
    val customModel: String = "",
    val freeModelsOnly: Boolean = false,
    val fontSizeSp: Double = 14.0,
    val confirmWrites: Boolean = true,
    val brainUrl: String = "",
    val brainModel: String = "",
    val githubAllowedRepos: String = "",
    val agentUrl: String = "http://10.0.2.2:8765",
    @com.google.firebase.firestore.ServerTimestamp val createdAt: Timestamp? = null,
    @com.google.firebase.firestore.ServerTimestamp val updatedAt: Timestamp? = null,
)

object CloudModelMapper {

    private val VALID_DOC_ID_REGEX = Regex("[^a-zA-Z0-9_\\-]")

    fun sanitizeDocId(raw: String): String {
        val cleaned = VALID_DOC_ID_REGEX.replace(raw.trim(), "_").take(120)
        return cleaned.ifBlank { "chat_${System.currentTimeMillis()}" }
    }

    fun chatToCreateMap(uid: String, entity: ChatEntity): Map<String, Any> {
        val payload = baseChatMutableFields(entity).toMutableMap()
        payload["userId"] = uid
        payload["createdAt"] = FieldValue.serverTimestamp()
        payload["updatedAt"] = FieldValue.serverTimestamp()
        return payload
    }

    fun chatToUpdateMap(entity: ChatEntity): Map<String, Any> {
        val payload = baseChatMutableFields(entity).toMutableMap()
        payload["updatedAt"] = FieldValue.serverTimestamp()
        return payload
    }

    private fun baseChatMutableFields(entity: ChatEntity): Map<String, Any> {
        val msgs = ApiMessage.deserializeList(entity.msgsJson)
        val slimmed = trimMessagesForFirestore(msgs)
        val encodedMessages = slimmed.map { apiMessageToMap(it) }
        val safeTitle = entity.title.trim().ifBlank { "Untitled" }.take(200)
        val safeTs = entity.ts.coerceIn(0L, 9_999_999_999_999L)
        val safeUserCount = entity.userCount.coerceIn(0, 10_000).toLong()
        return mapOf(
            "title" to safeTitle,
            "ts" to safeTs,
            "userCount" to safeUserCount,
            "messages" to encodedMessages,
        )
    }

    private fun trimMessagesForFirestore(msgs: List<ApiMessage>): List<ApiMessage> {
        val tail = if (msgs.size > 250) msgs.takeLast(250) else msgs
        val maxTotalChars = 650_000
        var totalChars = 0
        val out = mutableListOf<ApiMessage>()
        for (m in tail.asReversed()) {
            val slim = m.slimForHistory()
            val text = slim.plainText()
            val remaining = (maxTotalChars - totalChars).coerceAtLeast(0)
            if (remaining <= 0) break
            val capped = if (text.length > remaining) {
                val cut = text.take(remaining.coerceAtMost(24_000)) + "\n…[truncated for cloud sync]"
                slim.copy(content = MessageContent.Text(cut))
            } else {
                slim
            }
            totalChars += capped.plainText().length + capped.toolCalls.sumOf { it.argumentsJson.length }
            out.add(capped)
        }
        return out.asReversed()
    }

    fun apiMessageToMap(msg: ApiMessage): Map<String, Any> {
        val map = linkedMapOf<String, Any>()
        map["role"] = msg.role
        when (val c = msg.content) {
            is MessageContent.Text -> {
                map["contentType"] = "text"
                map["text"] = c.text
            }
            is MessageContent.Parts -> {
                map["contentType"] = "parts"
                map["parts"] = c.parts.map { part ->
                    when (part) {
                        is ContentPart.TextPart -> mapOf("type" to "text", "text" to part.text)
                        is ContentPart.ImageUrlPart -> mapOf("type" to "image_url", "url" to "[image omitted]")
                    }
                }
            }
        }
        if (msg.toolCalls.isNotEmpty()) {
            map["toolCalls"] = msg.toolCalls.map { tc ->
                mapOf(
                    "id" to tc.id,
                    "name" to tc.name,
                    "argumentsJson" to OpenRouterClient.sanitizeToolArgumentsJson(tc.argumentsJson),
                )
            }
        }
        if (msg.toolCallId != null) {
            map["toolCallId"] = msg.toolCallId
        }
        return map
    }

    fun cloudItemToChatEntity(item: CloudChatItem): ChatEntity? {
        if (item.id.isBlank()) return null
        val msgs = item.messages.mapNotNull { mapToApiMessage(it) }
        val safeTitle = item.title.ifBlank { "Untitled" }.take(200)
        val body = buildString {
            append(safeTitle)
            for (m in msgs) {
                if (m.role != "tool") {
                    append('\n')
                    append(m.plainText())
                }
            }
        }.lowercase()
        val resolvedTs = if (item.ts > 0L) {
            item.ts
        } else {
            item.updatedAt?.toDate()?.time ?: item.createdAt?.toDate()?.time ?: System.currentTimeMillis()
        }
        val userCount = if (item.userCount > 0L) {
            item.userCount.toInt()
        } else {
            msgs.count { it.role == "user" }
        }
        return ChatEntity(
            id = item.id,
            title = safeTitle,
            ts = resolvedTs,
            msgsJson = ApiMessage.serializeList(msgs),
            bodyLower = body,
            userCount = userCount,
        )
    }

    @Suppress("UNCHECKED_CAST")
    fun mapToApiMessage(raw: Map<String, Any?>): ApiMessage? {
        val role = (raw["role"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val contentType = (raw["contentType"] as? String) ?: "text"
        val content: MessageContent = if (contentType == "parts") {
            val rawParts = (raw["parts"] as? List<*>)?.mapNotNull { entry ->
                val pMap = entry as? Map<*, *> ?: return@mapNotNull null
                val type = pMap["type"] as? String ?: return@mapNotNull null
                when (type) {
                    "text" -> ContentPart.TextPart((pMap["text"] as? String).orEmpty())
                    "image_url" -> ContentPart.TextPart("[image omitted]")
                    else -> null
                }
            } ?: emptyList()
            MessageContent.Parts(rawParts)
        } else {
            MessageContent.Text((raw["text"] as? String).orEmpty())
        }

        val rawToolCalls = (raw["toolCalls"] as? List<*>)?.mapNotNull { entry ->
            val tMap = entry as? Map<*, *> ?: return@mapNotNull null
            val name = (tMap["name"] as? String).orEmpty()
            if (name.isBlank()) return@mapNotNull null
            ToolCallPayload(
                id = (tMap["id"] as? String).orEmpty().ifBlank { "call_0" },
                name = name,
                argumentsJson = OpenRouterClient.sanitizeToolArgumentsJson((tMap["argumentsJson"] as? String).orEmpty()),
            )
        } ?: emptyList()

        val toolCallId = raw["toolCallId"] as? String
        return ApiMessage(
            role = role,
            content = content,
            toolCalls = rawToolCalls,
            toolCallId = toolCallId,
        )
    }

    fun prefsToCreateMap(uid: String, prefs: AppPreferences): Map<String, Any> {
        val map = prefsToUpdateMap(prefs).toMutableMap()
        map["userId"] = uid
        map["createdAt"] = FieldValue.serverTimestamp()
        return map
    }

    fun prefsToUpdateMap(prefs: AppPreferences): Map<String, Any> {
        return mapOf(
            "selectedModel" to prefs.selectedModel.trim().ifBlank { "openrouter/free" }.take(120),
            "customModel" to prefs.customModel.trim().take(200),
            "freeModelsOnly" to prefs.freeModelsOnly,
            "fontSizeSp" to prefs.fontSizeSp.coerceIn(12f, 24f).toDouble(),
            "confirmWrites" to prefs.confirmWrites,
            "brainUrl" to prefs.brainConfig.url.trim().take(300),
            "brainModel" to prefs.brainConfig.model.trim().take(120),
            "githubAllowedRepos" to prefs.githubConfig.allowedRepos.trim().take(500),
            "agentUrl" to prefs.agentUrl.trim().take(300),
            "updatedAt" to FieldValue.serverTimestamp(),
        )
    }
}

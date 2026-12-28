package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.ApiMessage
import com.example.data.model.ChatHistorySummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "chats")
data class ChatEntity(
    @PrimaryKey val id: String,
    val title: String,
    val ts: Long,
    val msgsJson: String,
    val bodyLower: String,
    val userCount: Int,
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY ts DESC LIMIT 200")
    fun observeRecentChats(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats ORDER BY ts DESC LIMIT 2000")
    suspend fun getAllChats(): List<ChatEntity>

    @Query("SELECT COUNT(*) FROM chats")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT * FROM chats WHERE id = :id LIMIT 1")
    suspend fun getChatById(id: String): ChatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChat(chat: ChatEntity)

    @Query("DELETE FROM chats WHERE id NOT IN (SELECT id FROM chats ORDER BY ts DESC LIMIT 2000)")
    suspend fun pruneOldChats()

    @Query("DELETE FROM chats WHERE id = :id")
    suspend fun deleteChatById(id: String)

    @Query("DELETE FROM chats")
    suspend fun deleteAllChats()
}

@Database(entities = [ChatEntity::class], version = 1, exportSchema = false)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    companion object {
        @Volatile
        private var INSTANCE: ChatDatabase? = null

        fun getInstance(context: Context): ChatDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ChatDatabase::class.java,
                    "chats.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

class ChatHistoryRepository(private val dao: ChatDao) {

    val recentChats: Flow<List<ChatEntity>> = dao.observeRecentChats()
    val totalCount: Flow<Int> = dao.observeTotalCount()

    fun searchChats(query: String): Flow<List<ChatHistorySummary>> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(8)
        return recentChats.map { list ->
            list.filter { entity ->
                words.isEmpty() || words.all { w -> entity.bodyLower.contains(w) }
            }.map { entity ->
                val msgs = ApiMessage.deserializeList(entity.msgsJson)
                ChatHistorySummary(
                    id = entity.id,
                    title = entity.title,
                    ts = entity.ts,
                    userCount = entity.userCount,
                    snippet = buildSnippet(msgs, words),
                )
            }
        }
    }

    suspend fun getAllChats(): List<ChatEntity> = dao.getAllChats()

    suspend fun getChatEntity(id: String): ChatEntity? = dao.getChatById(id)

    suspend fun loadChat(id: String): Pair<ChatEntity, List<ApiMessage>>? {
        val entity = dao.getChatById(id) ?: return null
        return entity to ApiMessage.deserializeList(entity.msgsJson)
    }

    suspend fun saveChat(id: String, title: String, messages: List<ApiMessage>): ChatEntity? {
        if (messages.isEmpty()) return null
        val slimmed = messages.map { it.slimForHistory() }
        val safeTitle = title.ifBlank { "Untitled" }.take(200)
        val body = buildString {
            append(safeTitle)
            for (m in slimmed) {
                if (m.role != "tool") {
                    append('\n')
                    append(m.plainText())
                }
            }
        }.lowercase()
        val userCount = slimmed.count { it.role == "user" }
        val entity = ChatEntity(
            id = id,
            title = safeTitle,
            ts = System.currentTimeMillis(),
            msgsJson = ApiMessage.serializeList(slimmed),
            bodyLower = body,
            userCount = userCount,
        )
        dao.upsertChat(entity)
        dao.pruneOldChats()
        return entity
    }

    suspend fun mergeChats(incoming: List<ChatEntity>): Int {
        var mergedCount = 0
        for (chat in incoming) {
            val existing = dao.getChatById(chat.id)
            if (existing == null || chat.ts > existing.ts) {
                dao.upsertChat(chat)
                mergedCount++
            }
        }
        if (mergedCount > 0) {
            dao.pruneOldChats()
        }
        return mergedCount
    }

    suspend fun deleteChat(id: String) = dao.deleteChatById(id)

    suspend fun deleteAll() = dao.deleteAllChats()

    private fun buildSnippet(msgs: List<ApiMessage>, words: List<String>): String {
        if (words.isEmpty()) {
            for (m in msgs.asReversed()) {
                if (m.role == "assistant") {
                    val t = m.plainText().replace(Regex("\\s+"), " ").trim()
                    if (t.isNotEmpty()) return t.take(110)
                }
            }
            return ""
        }
        val firstWord = words[0]
        for (m in msgs) {
            if (m.role == "tool") continue
            val t = m.plainText()
            val idx = t.lowercase().indexOf(firstWord)
            if (idx >= 0) {
                val start = (idx - 40).coerceAtLeast(0)
                val end = (idx + 90).coerceAtMost(t.length)
                val prefix = if (idx > 40) "…" else ""
                return prefix + t.substring(start, end).replace(Regex("\\s+"), " ").trim()
            }
        }
        return ""
    }
}

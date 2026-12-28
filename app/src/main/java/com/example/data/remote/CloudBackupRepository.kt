package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.local.AppPreferences
import com.example.data.local.ChatEntity
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class CloudBackupRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        check(!uid.isNullOrBlank()) { "User must be signed in with Google before accessing Firestore." }
        return uid
    }

    suspend fun upsertUserProfile(userId: String, displayName: String, email: String): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user write." }
            val safeName = displayName.trim().take(120)
            val safeEmail = email.trim().take(200)
            val docRef = db.collection("users").document(userId)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "displayName" to safeName,
                        "email" to safeEmail,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                docRef.update(
                    mapOf(
                        "displayName" to safeName,
                        "email" to safeEmail,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeCloudChats(userId: String): Flow<List<ChatEntity>> {
        if (userId.isBlank() || auth.currentUser?.uid != userId) return emptyFlow()
        val path = "users/$userId/chats"
        return db.collection("users").document(userId).collection("chats")
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(CloudChatItem::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .mapNotNull { CloudModelMapper.cloudItemToChatEntity(it) }
                    .sortedByDescending { it.ts }
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                throw error
            }
    }

    suspend fun fetchAllChats(userId: String): Result<List<ChatEntity>> {
        val path = "users/$userId/chats"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user read." }
            val snapshot = db.collection("users").document(userId).collection("chats").get().await()
            val entities = snapshot
                .toObjects(CloudChatItem::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                .mapNotNull { CloudModelMapper.cloudItemToChatEntity(it) }
                .sortedByDescending { it.ts }
            Result.success(entities)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun saveChat(userId: String, chat: ChatEntity): Result<Unit> {
        val safeChatId = CloudModelMapper.sanitizeDocId(chat.id)
        val path = "users/$userId/chats/$safeChatId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user write." }
            val docRef = db.collection("users").document(userId).collection("chats").document(safeChatId)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                docRef.set(CloudModelMapper.chatToCreateMap(uid, chat)).await()
            } else {
                docRef.update(CloudModelMapper.chatToUpdateMap(chat)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteChat(userId: String, chatId: String): Result<Unit> {
        val safeChatId = CloudModelMapper.sanitizeDocId(chatId)
        val path = "users/$userId/chats/$safeChatId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user delete." }
            db.collection("users").document(userId).collection("chats").document(safeChatId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun savePreferences(userId: String, prefs: AppPreferences): Result<Unit> {
        val path = "users/$userId/settings/app"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user write." }
            val docRef = db.collection("users").document(userId).collection("settings").document("app")
            val snap = docRef.get().await()
            if (!snap.exists()) {
                docRef.set(CloudModelMapper.prefsToCreateMap(uid, prefs)).await()
            } else {
                docRef.update(CloudModelMapper.prefsToUpdateMap(prefs)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun fetchPreferences(userId: String): Result<CloudPreferencesItem?> {
        val path = "users/$userId/settings/app"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user read." }
            val snap = db.collection("users").document(userId).collection("settings").document("app").get().await()
            if (!snap.exists()) {
                Result.success(null)
            } else {
                val item = snap.toObject(CloudPreferencesItem::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                Result.success(item)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }
}

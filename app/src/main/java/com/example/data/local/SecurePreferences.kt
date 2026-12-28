package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyCipher {
    fun encrypt(associatedData: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray>
    fun decrypt(associatedData: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray
}

class AndroidKeystoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : KeyCipher {

    private val lock = Any()

    override fun encrypt(associatedData: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        synchronized(lock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val ciphertext = cipher.doFinal(plaintext)
            return cipher.iv to ciphertext
        }
    }

    override fun decrypt(associatedData: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray {
        synchronized(lock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            return cipher.doFinal(ciphertext)
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "open_code_master_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

data class SecureSecrets(
    val apiKeys: List<String> = emptyList(),
    val brainApiKey: String = "",
    val githubToken: String = "",
    val ollamaApiKey: String = "",
    val freeModelApiKey: String = "",
)

/**
 * Encrypted key-value store backed by Android Keystore (AES-256-GCM with per-entry AAD)
 * and private SharedPreferences. Excludes plaintext secrets from SharedPreferences XML.
 */
class SecurePreferences(
    context: Context,
    prefsName: String = PREFS_FILE_NAME,
    private val keyCipher: KeyCipher = testCipherFactory?.invoke() ?: AndroidKeystoreCipher(),
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val lock = Any()

    private val _secrets = MutableStateFlow(readAllSecrets())
    val secrets: StateFlow<SecureSecrets> = _secrets.asStateFlow()

    fun getString(key: String): String? {
        synchronized(lock) {
            val encoded = prefs.getString(key, null) ?: return null
            if (!encoded.startsWith(FORMAT_PREFIX)) {
                prefs.edit().remove(key).apply()
                return null
            }
            val payload = encoded.removePrefix(FORMAT_PREFIX)
            val parts = payload.split(":", limit = 2)
            if (parts.size != 2) {
                prefs.edit().remove(key).apply()
                return null
            }
            return try {
                val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
                val plaintext = keyCipher.decrypt(key.toByteArray(Charsets.UTF_8), iv, ciphertext)
                plaintext.toString(Charsets.UTF_8)
            } catch (_: Exception) {
                // Keystore key invalidated or entry tampered with: clear corrupted secret safely
                prefs.edit().remove(key).apply()
                null
            }
        }
    }

    fun putString(key: String, value: String?) {
        synchronized(lock) {
            try {
                if (value.isNullOrEmpty()) {
                    prefs.edit().remove(key).commit()
                } else {
                    val (iv, ciphertext) = keyCipher.encrypt(
                        associatedData = key.toByteArray(Charsets.UTF_8),
                        plaintext = value.toByteArray(Charsets.UTF_8),
                    )
                    val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
                    val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
                    prefs.edit().putString(key, "$FORMAT_PREFIX$ivB64:$ctB64").commit()
                }
            } catch (_: Exception) {
                // Keep app running even if Android Keystore temporarily rejects key operations
            }
            refreshFlowLocked()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            prefs.edit().remove(key).commit()
            refreshFlowLocked()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            prefs.edit().clear().commit()
            refreshFlowLocked()
        }
    }

    fun saveApiKeys(keys: List<String>) {
        val cleaned = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(15)
        if (cleaned.isEmpty()) {
            remove(KEY_OPENROUTER_API_KEYS)
        } else {
            val arr = JSONArray()
            cleaned.forEach { arr.put(it) }
            putString(KEY_OPENROUTER_API_KEYS, arr.toString())
        }
    }

    fun getApiKeys(): List<String> {
        val raw = getString(KEY_OPENROUTER_API_KEYS).orEmpty()
        return parseKeysJson(raw)
    }

    fun saveBrainApiKey(apiKey: String) {
        putString(KEY_BRAIN_API_KEY, apiKey.trim().ifEmpty { null })
    }

    fun saveGitHubToken(token: String) {
        putString(KEY_GITHUB_TOKEN, token.trim().ifEmpty { null })
    }

    fun saveOllamaApiKey(apiKey: String) {
        putString(KEY_OLLAMA_API_KEY, apiKey.trim().ifEmpty { null })
    }

    fun saveFreeModelApiKey(apiKey: String) {
        putString(KEY_FREEMODEL_API_KEY, apiKey.trim().ifEmpty { null })
    }

    private fun readAllSecrets(): SecureSecrets {
        return try {
            SecureSecrets(
                apiKeys = getApiKeys(),
                brainApiKey = getString(KEY_BRAIN_API_KEY).orEmpty(),
                githubToken = getString(KEY_GITHUB_TOKEN).orEmpty(),
                ollamaApiKey = getString(KEY_OLLAMA_API_KEY).orEmpty(),
                freeModelApiKey = getString(KEY_FREEMODEL_API_KEY).orEmpty(),
            )
        } catch (_: Exception) {
            SecureSecrets()
        }
    }

    private fun refreshFlowLocked() {
        _secrets.value = readAllSecrets()
    }

    private fun parseKeysJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val PREFS_FILE_NAME = "open_code_secure_prefs"
        const val KEY_OPENROUTER_API_KEYS = "openrouter_api_keys_json"
        const val KEY_BRAIN_API_KEY = "custom_brain_api_key"
        const val KEY_GITHUB_TOKEN = "github_pat_token"
        const val KEY_OLLAMA_API_KEY = "ollama_cloud_api_key"
        const val KEY_FREEMODEL_API_KEY = "freemodel_api_key"
        private const val FORMAT_PREFIX = "v1:"

        @Volatile
        internal var testCipherFactory: (() -> KeyCipher)? = null
    }
}

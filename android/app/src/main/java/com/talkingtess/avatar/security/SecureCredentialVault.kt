package com.talkingtess.avatar.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pure JVM-testable credential store for optional cloud acceleration API keys.
 * Secrets are never logged, never included in diagnostics, and never committed to git.
 */
interface CredentialStore {
    fun getCloudApiKey(): String
    fun setCloudApiKey(key: String)
    fun clearCloudApiKey()
    fun hasCloudApiKey(): Boolean = getCloudApiKey().isNotBlank()
    fun maskedSummary(): String = maskKey(getCloudApiKey())

    companion object {
        fun maskKey(raw: String): String {
            val k = raw.trim()
            if (k.isEmpty()) return "Not configured"
            if (k.length <= 8) return "••••" + k.takeLast(2)
            return "${k.take(4)}••••${k.takeLast(4)}"
        }
    }
}

class InMemoryCredentialStore(initialKey: String = "") : CredentialStore {
    @Volatile
    private var apiKey: String = initialKey.trim()

    override fun getCloudApiKey(): String = apiKey
    override fun setCloudApiKey(key: String) {
        apiKey = key.trim()
    }
    override fun clearCloudApiKey() {
        apiKey = ""
    }
}

/**
 * AES-256-GCM credential vault backed by AndroidKeyStore (API 26+).
 * Degrades gracefully if hardware keystore is unavailable on a given emulator/device
 * without crashing the app or writing keys to logs.
 */
class AndroidKeystoreCredentialVault(context: Context) : CredentialStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun getCloudApiKey(): String {
        val ivB64 = prefs.getString(KEY_IV, null) ?: return ""
        val ctB64 = prefs.getString(KEY_CT, null) ?: return ""
        if (ivB64.isEmpty() || ctB64.isEmpty()) return ""
        return runCatching {
            val secretKey = getOrCreateSecretKey() ?: return ""
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.onFailure { err ->
            TessDiagnostics.record("VAULT-WARN", "Failed to decrypt cloud key: ${err.javaClass.simpleName}")
        }.getOrDefault("")
    }

    @Synchronized
    override fun setCloudApiKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            clearCloudApiKey()
            return
        }
        runCatching {
            val secretKey = getOrCreateSecretKey() ?: error("Keystore unavailable")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val ct = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
            prefs.edit()
                .putString(KEY_IV, ivB64)
                .putString(KEY_CT, ctB64)
                .apply()
            TessDiagnostics.record("VAULT", "Updated encrypted cloud API key")
        }.onFailure { err ->
            TessDiagnostics.record("VAULT-ERR", "Could not store cloud key securely: ${err.javaClass.simpleName}")
        }
    }

    @Synchronized
    override fun clearCloudApiKey() {
        prefs.edit().remove(KEY_IV).remove(KEY_CT).apply()
        TessDiagnostics.record("VAULT", "Cleared stored cloud API key")
    }

    private fun getOrCreateSecretKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "talkingtess_cloud_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_NAME = "talkingtess_secure_vault"
        private const val KEY_IV = "cloud_key_iv"
        private const val KEY_CT = "cloud_key_ct"
    }
}

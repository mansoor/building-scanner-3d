package com.buildingscanner.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.buildingscanner.core.ai.ClaudeScanAi
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The app's few settings. The Anthropic API key is encrypted with a key that lives in the
 * Android Keystore, so it cannot be read from a copy of the app's files.
 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var model: String
        get() = prefs.getString(KEY_MODEL, null)?.takeIf { it in ClaudeScanAi.MODELS } ?: ClaudeScanAi.DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    /** How many photos of a scan are sent to Claude when looking for items. */
    var maxPhotos: Int
        get() = prefs.getInt(KEY_MAX_PHOTOS, 40)
        set(value) = prefs.edit().putInt(KEY_MAX_PHOTOS, value).apply()

    /** Upper limit for the saved 3D model's triangle count; bigger is sharper but slower to show. */
    var maxTriangles: Int
        get() = prefs.getInt(KEY_MAX_TRIANGLES, 600_000)
        set(value) = prefs.edit().putInt(KEY_MAX_TRIANGLES, value).apply()

    /**
     * Whether each scan keeps the depth images it was built from. They make the scan's zip a few
     * megabytes larger, and let a scan that came out badly be examined and rebuilt.
     */
    var keepRecording: Boolean
        get() = prefs.getBoolean(KEY_KEEP_RECORDING, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_RECORDING, value).apply()

    val hasApiKey: Boolean get() = prefs.contains(KEY_API_KEY)

    var apiKey: String?
        get() {
            val stored = prefs.getString(KEY_API_KEY, null) ?: return null
            return try {
                val bytes = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
                String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE), Charsets.UTF_8)
            } catch (e: Exception) {
                // The Keystore key is gone (for example after a restore to another phone); ask again.
                prefs.edit().remove(KEY_API_KEY).apply()
                null
            }
        }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_API_KEY).apply()
                return
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
            prefs.edit().putString(KEY_API_KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
        }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY_MODEL = "model"
        const val KEY_MAX_PHOTOS = "max_photos"
        const val KEY_MAX_TRIANGLES = "max_triangles"
        const val KEY_KEEP_RECORDING = "keep_recording"
        const val KEY_API_KEY = "api_key"
        const val KEYSTORE_ALIAS = "building_scanner_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

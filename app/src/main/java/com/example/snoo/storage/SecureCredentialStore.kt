package com.example.snoo.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.snoo.model.SnooCredentials
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.lullPilotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "lullpilot_secure_prefs",
)

interface CredentialCrypto {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String?
}

/**
 * Hardware-backed AES-256-GCM encryption via Android Keystore.
 * Each encryption generates a fresh 12-byte IV stored alongside the ciphertext.
 */
class AndroidKeystoreCrypto(
    private val keyAlias: String = KEY_ALIAS,
) : CredentialCrypto {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existingKey = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existingKey != null) return existingKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(1 + iv.size + encrypted.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(cipherText: String): String? {
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLength = combined[0].toInt() and 0xFF
            if (ivLength < 12 || combined.size <= 1 + ivLength) return null
            val iv = combined.copyOfRange(1, 1 + ivLength)
            val encrypted = combined.copyOfRange(1 + ivLength, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "lullpilot_credentials_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

interface CredentialStore {
    suspend fun saveCredentials(credentials: SnooCredentials)
    suspend fun loadCredentials(): SnooCredentials?
    suspend fun saveSelectedDevice(serialNumber: String, name: String)
    suspend fun loadSelectedDeviceSerial(): String?
    suspend fun saveHoldPreference(enabled: Boolean)
    suspend fun loadHoldPreference(): Boolean
    suspend fun saveSleepytimeTimeoutMinutes(minutes: Int)
    suspend fun loadSleepytimeTimeoutMinutes(): Int
    suspend fun clearAll()
}

/**
 * Local DataStore-backed credential and device preference store.
 * Sensitive credentials and tokens are encrypted at rest with Android Keystore AES-256-GCM.
 */
class SecureCredentialStore(
    context: Context,
    private val crypto: CredentialCrypto = AndroidKeystoreCrypto(),
) : CredentialStore {

    private val dataStore = context.applicationContext.lullPilotDataStore
    private val cryptoMutex = Mutex()

    override suspend fun saveCredentials(credentials: SnooCredentials) {
        cryptoMutex.withLock {
            val encEmail = crypto.encrypt(credentials.email.trim())
            val encPassword = crypto.encrypt(credentials.password)
            val encAccess = credentials.accessToken?.takeIf { it.isNotBlank() }?.let(crypto::encrypt)
            val encId = credentials.idToken?.takeIf { it.isNotBlank() }?.let(crypto::encrypt)
            val encRefresh = credentials.refreshToken?.takeIf { it.isNotBlank() }?.let(crypto::encrypt)

            dataStore.edit { prefs ->
                prefs[KEY_ENC_EMAIL] = encEmail
                prefs[KEY_ENC_PASSWORD] = encPassword
                if (encAccess != null) prefs[KEY_ENC_ACCESS_TOKEN] = encAccess else prefs.remove(KEY_ENC_ACCESS_TOKEN)
                if (encId != null) prefs[KEY_ENC_ID_TOKEN] = encId else prefs.remove(KEY_ENC_ID_TOKEN)
                if (encRefresh != null) prefs[KEY_ENC_REFRESH_TOKEN] = encRefresh else prefs.remove(KEY_ENC_REFRESH_TOKEN)
                prefs[KEY_EXPIRES_AT] = credentials.expiresAtEpochMs
            }
        }
    }

    override suspend fun loadCredentials(): SnooCredentials? {
        return cryptoMutex.withLock {
            val prefs = dataStore.data.first()
            val encEmail = prefs[KEY_ENC_EMAIL] ?: return@withLock null
            val encPassword = prefs[KEY_ENC_PASSWORD] ?: return@withLock null

            val email = crypto.decrypt(encEmail) ?: return@withLock null
            val password = crypto.decrypt(encPassword) ?: return@withLock null
            val accessToken = prefs[KEY_ENC_ACCESS_TOKEN]?.let(crypto::decrypt)
            val idToken = prefs[KEY_ENC_ID_TOKEN]?.let(crypto::decrypt)
            val refreshToken = prefs[KEY_ENC_REFRESH_TOKEN]?.let(crypto::decrypt)
            val expiresAt = prefs[KEY_EXPIRES_AT] ?: 0L

            SnooCredentials(
                email = email,
                password = password,
                accessToken = accessToken,
                idToken = idToken,
                refreshToken = refreshToken,
                expiresAtEpochMs = expiresAt,
            )
        }
    }

    override suspend fun saveSelectedDevice(serialNumber: String, name: String) {
        dataStore.edit { prefs ->
            prefs[KEY_SELECTED_SERIAL] = serialNumber
            prefs[KEY_SELECTED_NAME] = name
        }
    }

    override suspend fun loadSelectedDeviceSerial(): String? {
        return dataStore.data.first()[KEY_SELECTED_SERIAL]
    }

    override suspend fun saveHoldPreference(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HOLD_ENABLED] = enabled
        }
    }

    override suspend fun loadHoldPreference(): Boolean {
        return dataStore.data.first()[KEY_HOLD_ENABLED] ?: true
    }

    override suspend fun saveSleepytimeTimeoutMinutes(minutes: Int) {
        val normalized = normalizeSleepytimeTimeoutMinutes(minutes)
        dataStore.edit { prefs ->
            prefs[KEY_SLEEPYTIME_TIMEOUT_MINUTES] = normalized
        }
    }

    override suspend fun loadSleepytimeTimeoutMinutes(): Int {
        val stored = dataStore.data.first()[KEY_SLEEPYTIME_TIMEOUT_MINUTES]
            ?: DEFAULT_SLEEPYTIME_TIMEOUT_MINUTES
        return normalizeSleepytimeTimeoutMinutes(stored)
    }

    override suspend fun clearAll() {
        cryptoMutex.withLock {
            dataStore.edit { it.clear() }
        }
    }

    companion object {
        const val MIN_SLEEPYTIME_TIMEOUT_MINUTES = 5
        const val MAX_SLEEPYTIME_TIMEOUT_MINUTES = 180
        const val SLEEPYTIME_TIMEOUT_STEP_MINUTES = 5
        const val DEFAULT_SLEEPYTIME_TIMEOUT_MINUTES = 15

        fun normalizeSleepytimeTimeoutMinutes(minutes: Int): Int {
            val clamped = minutes.coerceIn(
                MIN_SLEEPYTIME_TIMEOUT_MINUTES,
                MAX_SLEEPYTIME_TIMEOUT_MINUTES,
            )
            val steps = (clamped + SLEEPYTIME_TIMEOUT_STEP_MINUTES / 2) /
                SLEEPYTIME_TIMEOUT_STEP_MINUTES
            return (steps * SLEEPYTIME_TIMEOUT_STEP_MINUTES).coerceIn(
                MIN_SLEEPYTIME_TIMEOUT_MINUTES,
                MAX_SLEEPYTIME_TIMEOUT_MINUTES,
            )
        }

        private val KEY_ENC_EMAIL = stringPreferencesKey("enc_email")
        private val KEY_ENC_PASSWORD = stringPreferencesKey("enc_password")
        private val KEY_ENC_ACCESS_TOKEN = stringPreferencesKey("enc_access_token")
        private val KEY_ENC_ID_TOKEN = stringPreferencesKey("enc_id_token")
        private val KEY_ENC_REFRESH_TOKEN = stringPreferencesKey("enc_refresh_token")
        private val KEY_EXPIRES_AT = longPreferencesKey("token_expires_at")
        private val KEY_SELECTED_SERIAL = stringPreferencesKey("selected_device_serial")
        private val KEY_SELECTED_NAME = stringPreferencesKey("selected_device_name")
        private val KEY_HOLD_ENABLED = booleanPreferencesKey("hold_enabled_default")
        private val KEY_SLEEPYTIME_TIMEOUT_MINUTES = intPreferencesKey("sleepytime_timeout_minutes")
    }
}

package com.dsmobile.app.crypto

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LocalDeviceIdentity(
    val deviceId: String,
    val publicKey: String,
    val privateKey: String,
    val accessToken: String,
)

@Serializable
data class PairedHostConfig(
    val serverURL: String,
    val lanServerURL: String? = null,
    val hostDeviceId: String,
    val hostPublicKey: String,
    val hostName: String,
    val pendingPairingCode: String? = null,
)

class SecureKeyStore(context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "ds_mobile_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (_: Exception) {
        context.getSharedPreferences("ds_mobile_fallback_prefs", Context.MODE_PRIVATE)
    }

    companion object {
        private const val KEY_IDENTITY = "local_device_identity_v1"
        private const val KEY_HOST = "paired_host_config_v1"
    }

    fun loadOrCreateIdentity(): LocalDeviceIdentity {
        prefs.getString(KEY_IDENTITY, null)?.let { raw ->
            runCatching { json.decodeFromString<LocalDeviceIdentity>(raw) }.getOrNull()?.let { return it }
        }
        val (privB64, pubB64) = NoiseIKInitiator.generateKeyPair()
        val identity = LocalDeviceIdentity(
            deviceId = DeviceIdentityHelper.deviceId(pubB64),
            publicKey = pubB64,
            privateKey = privB64,
            accessToken = DeviceIdentityHelper.randomToken(32),
        )
        prefs.edit().putString(KEY_IDENTITY, json.encodeToString(identity)).apply()
        return identity
    }

    fun loadPairedHost(): PairedHostConfig? {
        val raw = prefs.getString(KEY_HOST, null) ?: return null
        return runCatching { json.decodeFromString<PairedHostConfig>(raw) }.getOrNull()
    }

    fun savePairedHost(config: PairedHostConfig) {
        prefs.edit().putString(KEY_HOST, json.encodeToString(config)).apply()
    }

    fun clearPairedHost() {
        prefs.edit().remove(KEY_HOST).apply()
    }
}

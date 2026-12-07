package dev.personal.app.location

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class LocationHistoryStore(context: Context, deviceId: String) {
    private val alias = "personal_device_location_${UUID.fromString(deviceId)}"
    private val preferences = context.getSharedPreferences(alias, Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun read(now: Long = System.currentTimeMillis()): List<LocationPoint> {
        val record = preferences.getString("record", null) ?: return emptyList()
        return try {
            require(record.length <= 131_072)
            val bytes = Base64.decode(record, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(alias.toByteArray(Charsets.UTF_8))
            val points = Json.decodeFromString<List<LocationPoint>>(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
            require(points.size <= LocationPolicy.MAX_POINTS)
            LocationPolicy.retain(points, now).also { if (it != points) write(it) }
        } catch (_: Exception) {
            clear()
            throw IllegalStateException("Unreadable location history was cleared.")
        }
    }
    @Synchronized fun append(point: LocationPoint, now: Long = System.currentTimeMillis()): List<LocationPoint> {
        require(LocationPolicy.valid(point))
        return LocationPolicy.retain(read(now) + point, now).also(::write)
    }
    private fun write(points: List<LocationPoint>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(alias.toByteArray(Charsets.UTF_8))
        val bytes = cipher.iv + cipher.doFinal(Json.encodeToString(points).toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString("record", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }
    @Synchronized fun clear() { check(preferences.edit().remove("record").commit()) }
}
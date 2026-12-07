package dev.personal.app.security

import androidx.test.platform.app.InstrumentationRegistry
import dev.personal.contracts.Tokens
import dev.personal.app.location.LocationHistoryStore
import dev.personal.app.location.LocationPoint
import java.security.KeyStore
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class KeystoreSessionStoreTest {
    @Test fun locationHistoryIsEncryptedDeviceScopedAndFailsClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deviceId = UUID.randomUUID().toString()
        val alias = "personal_device_location_$deviceId"
        val store = LocationHistoryStore(context, deviceId)
        val point = LocationPoint(17.43219, 78.45678, 30f, System.currentTimeMillis())
        try {
            store.append(point)
            assertEquals(listOf(point), LocationHistoryStore(context, deviceId).read())
            val raw = context.getSharedPreferences(alias, 0).getString("record", "").orEmpty()
            assertFalse(raw.contains("17.43219"))
            assertFalse(raw.contains("78.45678"))
            context.getSharedPreferences(alias, 0).edit().putString("record", "tampered").commit()
            try { store.read(); fail("Tampered location history accepted") }
            catch (_: IllegalStateException) { }
            assertTrue(store.read().isEmpty())
        } finally {
            store.clear()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
    @Test fun encryptsPersistsAndClearsSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KeystoreSessionStore(context)
        store.clear()
        val tokens = Tokens("test-access-sensitive", "test-refresh-sensitive", 123)
        try {
            store.write(tokens)
            assertEquals(tokens, KeystoreSessionStore(context).read())
            val raw = context.getSharedPreferences("encrypted_session", 0).getString("record", "").orEmpty()
            assertFalse(raw.contains(tokens.accessToken))
            assertFalse(raw.contains(tokens.refreshToken))
            store.clear()
            assertNull(store.read())
        } finally { store.clear() }
    }
    @Test fun tamperedCiphertextFailsClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KeystoreSessionStore(context)
        store.write(Tokens("test", "refresh", 0))
        context.getSharedPreferences("encrypted_session", 0).edit().putString("record", "tampered").commit()
        assertNull(store.read())
    }
}
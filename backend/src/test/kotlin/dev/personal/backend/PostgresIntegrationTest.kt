package dev.personal.backend

import dev.personal.contracts.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class PostgresIntegrationTest {
    @Test fun realPostgresPersistsAndRevokesSessions() {
        val url = System.getenv("POSTGRES_TEST_URL")
        assumeTrue("Set POSTGRES_TEST_URL to a disposable PostgreSQL database", !url.isNullOrBlank())
        val database = Database(requireNotNull(url), requireNotNull(System.getenv("POSTGRES_TEST_USER")), requireNotNull(System.getenv("POSTGRES_TEST_PASSWORD")))
        var time = System.currentTimeMillis()
        val service = IdentityService(database, "integration-invite", { time })
        val tokens = service.register(Credentials("${UUID.randomUUID()}@example.com", "integration test password", "integration-invite"))
        val owner = service.authenticate(tokens.accessToken)
        try {
            val input = DeviceInput(UUID.randomUUID().toString(), "Test", "Vivo", "V27", "13", null, "offline")
            val device = service.registerDevice(owner, input)
            assertEquals(device.id, service.devices(owner).single().id)
            database.transaction {
                assertEquals(Long.MAX_VALUE, rows("SELECT refresh_expires_at FROM sessions WHERE refresh_hash = ?", Security.hash(tokens.refreshToken)) { it.getLong(1) }.single())
            }
            time += 1_576_800_000_000L
            val renewed = service.refresh(tokens.refreshToken)
            val renewedOwner = service.authenticate(renewed.accessToken)
            assertEquals(device.id, renewedOwner.deviceId)
            service.revoke(renewedOwner, device.id)
            try { service.authenticate(renewed.accessToken); fail("Revoked session accepted") }
            catch (failure: ApiFailure) { assertEquals(401, failure.status) }
            try { service.refresh(renewed.refreshToken); fail("Revoked refresh accepted") }
            catch (failure: ApiFailure) { assertEquals(401, failure.status) }
        } finally { service.deleteAccount(owner) }
    }
}
package dev.personal.app.location

import org.junit.Assert.*
import org.junit.Test

class LocationPolicyTest {
    private val now = 1_800_000_000_000L
    private fun point(time: Long = now) = LocationPoint(17.4, 78.4, 100f, time)
    @Test fun invalidCoordinatesAccuracyAndTimestampsAreRejected() {
        listOf(point().copy(latitude = Double.NaN), point().copy(latitude = 91.0),
            point().copy(longitude = Double.POSITIVE_INFINITY), point().copy(longitude = -181.0),
            point().copy(accuracyMeters = -1f), point().copy(accuracyMeters = Float.NaN), point(0)).forEach {
            assertFalse(LocationPolicy.valid(it))
        }
        assertTrue(LocationPolicy.valid(point().copy(latitude = -90.0, longitude = 180.0, accuracyMeters = 0f)))
    }
    @Test fun onlyFreshMonotonicallyNewFixesAreAccepted() {
        assertTrue(LocationPolicy.accept(point(), now, now - 1))
        assertFalse(LocationPolicy.accept(point(), now, now))
        assertFalse(LocationPolicy.accept(point(now - 60_001), now, 0))
        assertFalse(LocationPolicy.accept(point(now + 5_001), now, 0))
    }
    @Test fun historyIsBoundedSortedAndDeduplicated() {
        val points = (1L..250).map { point(now - it) } + point(now - 1)
        val retained = LocationPolicy.retain(points, now)
        assertEquals(200, retained.size)
        assertEquals(now - 200, retained.first().capturedAt)
        assertEquals(now - 1, retained.last().capturedAt)
    }
    @Test fun oldAndInvalidHistoryIsRemoved() {
        assertEquals(listOf(point()), LocationPolicy.retain(listOf(point(now - LocationPolicy.RETENTION_MS - 1),
            point(now + 5_001), point().copy(latitude = 100.0), point()), now))
    }
    @Test fun backgroundPausesButNeverAutoStarts() {
        assertEquals(LocationCaptureState.PAUSED, LocationPolicy.onBackground(LocationCaptureState.RUNNING))
        assertEquals(LocationCaptureState.PAUSED, LocationPolicy.onBackground(LocationCaptureState.PAUSED))
        assertEquals(LocationCaptureState.STOPPED, LocationPolicy.onBackground(LocationCaptureState.STOPPED))
    }
}
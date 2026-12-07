package dev.personal.app.location

import kotlinx.serialization.Serializable

@Serializable
data class LocationPoint(val latitude: Double, val longitude: Double, val accuracyMeters: Float, val capturedAt: Long, val simulated: Boolean = false)

enum class LocationCaptureState { STOPPED, RUNNING, PAUSED }

object LocationPolicy {
    const val MAX_POINTS = 200
    const val RETENTION_MS = 604_800_000L
    fun valid(point: LocationPoint): Boolean = point.latitude.isFinite() && point.latitude in -90.0..90.0 &&
        point.longitude.isFinite() && point.longitude in -180.0..180.0 && point.accuracyMeters.isFinite() &&
        point.accuracyMeters >= 0f && point.capturedAt > 0
    fun accept(point: LocationPoint, now: Long, lastCapturedAt: Long): Boolean = valid(point) &&
        point.capturedAt in (now - 60_000)..(now + 5_000) && point.capturedAt > lastCapturedAt
    fun retain(points: List<LocationPoint>, now: Long): List<LocationPoint> = points.filter {
        valid(it) && it.capturedAt in (now - RETENTION_MS)..(now + 5_000)
    }.distinctBy { it.capturedAt }.sortedBy { it.capturedAt }.takeLast(MAX_POINTS)
    fun onBackground(state: LocationCaptureState): LocationCaptureState =
        if (state == LocationCaptureState.RUNNING) LocationCaptureState.PAUSED else state
}
package com.skywatch360.gcs.terrain

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

enum class TerrainStatus { VALID, STALE, UNAVAILABLE, WARNING }

const val TERRAIN_LIMITATION =
    "Terrain elevation model only. It does NOT detect trees, wires, towers, buildings, vehicles or other obstacles."

data class TerrainSample(
    val position: LatLon,
    val elevationM: Double,
    val resolutionM: Double?,
    val source: String,
    val fetchedMs: Long,
)

data class TerrainAssessment(
    val status: TerrainStatus = TerrainStatus.UNAVAILABLE,
    val aircraft: TerrainSample? = null,
    val followPoint: TerrainSample? = null,
    val followPointClearanceM: Double? = null,
    val aircraftAglM: Double? = null,
    val source: String = "none",
    val message: String = "No terrain data",
    val limitation: String = TERRAIN_LIMITATION,
)

interface ElevationProvider {
    val name: String
    val available: Boolean
    val unavailableReason: String
    suspend fun elevations(points: List<LatLon>, nowMs: Long): Result<List<TerrainSample>>
}

class UnavailableElevationProvider(override val unavailableReason: String) : ElevationProvider {
    override val name = "none"
    override val available = false
    override suspend fun elevations(points: List<LatLon>, nowMs: Long): Result<List<TerrainSample>> =
        Result.failure(IllegalStateException(unavailableReason))
}

/**
 * Simulation profile only: flat terrain at the home elevation, so follow gating can be exercised
 * against the Windows simulator without an API key. Its source string marks it as simulated.
 */
class SimulatedFlatElevationProvider(private val homeAltMsl: () -> Double?) : ElevationProvider {
    override val name = "SIMULATED flat terrain (home elevation)"
    override val available = true
    override val unavailableReason = ""
    override suspend fun elevations(points: List<LatLon>, nowMs: Long): Result<List<TerrainSample>> {
        val h = homeAltMsl() ?: return Result.failure(IllegalStateException("home altitude unknown"))
        return Result.success(points.map { TerrainSample(it, h, null, name, nowMs) })
    }
}

/**
 * Google Maps Elevation API (https://developers.google.com/maps/documentation/elevation). Needs
 * an API key with the Elevation API enabled; usage is billed and subject to Google's terms
 * (including caching limits). Elevations are relative to mean sea level.
 */
class GoogleElevationProvider(private val apiKey: String) : ElevationProvider {
    override val name = "Google Elevation API"
    override val available = apiKey.isNotBlank()
    override val unavailableReason = if (apiKey.isBlank()) "No elevation API key configured" else ""

    override suspend fun elevations(points: List<LatLon>, nowMs: Long): Result<List<TerrainSample>> = withContext(Dispatchers.IO) {
        runCatching {
            require(available) { unavailableReason }
            val loc = points.joinToString("|") { String.format(Locale.US, "%.7f,%.7f", it.lat, it.lon) }
            val url = URL("https://maps.googleapis.com/maps/api/elevation/json?locations=" +
                URLEncoder.encode(loc, "UTF-8") + "&key=" + URLEncoder.encode(apiKey, "UTF-8"))
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
            }
            try {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parse(body, name, nowMs)
            } finally {
                conn.disconnect()
            }
        }
    }

    companion object {
        fun parse(body: String, source: String, nowMs: Long): List<TerrainSample> {
            val json = JSONObject(body)
            val status = json.optString("status")
            check(status == "OK") { "Elevation API status $status ${json.optString("error_message")}" }
            val results = json.getJSONArray("results")
            return (0 until results.length()).map { i ->
                val r = results.getJSONObject(i)
                val l = r.getJSONObject("location")
                TerrainSample(
                    LatLon(l.getDouble("lat"), l.getDouble("lng")), r.getDouble("elevation"),
                    r.optDouble("resolution").takeIf { !it.isNaN() }, source, nowMs,
                )
            }
        }
    }
}

object TerrainAssessor {
    fun assess(
        nowMs: Long,
        aircraft: TerrainSample?,
        followPoint: TerrainSample?,
        aircraftAltMslM: Double?,
        homeAltMslM: Double?,
        followAltRelM: Double,
        minClearanceM: Double,
        maxAgeMs: Long,
        providerAvailable: Boolean,
        providerReason: String,
        lastError: String?,
    ): TerrainAssessment {
        if (!providerAvailable) return TerrainAssessment(message = providerReason)
        if (followPoint == null) return TerrainAssessment(aircraft = aircraft, message = lastError ?: "No terrain sample at follow point")
        val agl = if (aircraft != null && aircraftAltMslM != null) aircraftAltMslM - aircraft.elevationM else null
        val stale = nowMs - followPoint.fetchedMs > maxAgeMs
        val clearance = homeAltMslM?.let { it + followAltRelM - followPoint.elevationM }
        val (status, msg) = when {
            stale -> TerrainStatus.STALE to "Terrain sample is ${(nowMs - followPoint.fetchedMs) / 1000} s old"
            clearance == null -> TerrainStatus.WARNING to "Home altitude unknown; clearance not computed"
            clearance < minClearanceM -> TerrainStatus.WARNING to "Follow point terrain clearance %.0f m < %.0f m".format(clearance, minClearanceM)
            else -> TerrainStatus.VALID to "Follow point clearance %.0f m".format(clearance)
        }
        return TerrainAssessment(status, aircraft, followPoint, clearance, agl, followPoint.source, msg)
    }
}

/** Caches samples and only re-queries the provider when points move or samples age. */
class TerrainService(var provider: ElevationProvider, private val refreshDistanceM: Double = 30.0, private val refreshMs: Long = 30_000) {
    private val _aircraft = MutableStateFlow<TerrainSample?>(null)
    val aircraft: StateFlow<TerrainSample?> = _aircraft.asStateFlow()
    private val _followPoint = MutableStateFlow<TerrainSample?>(null)
    val followPoint: StateFlow<TerrainSample?> = _followPoint.asStateFlow()
    @Volatile var lastError: String? = null
        private set

    suspend fun refresh(aircraftPos: LatLon?, followPos: LatLon?, nowMs: Long) {
        if (!provider.available) return
        val need = listOfNotNull(
            aircraftPos?.takeIf { needs(_aircraft.value, it, nowMs) }?.let { 0 to it },
            followPos?.takeIf { needs(_followPoint.value, it, nowMs) }?.let { 1 to it },
        )
        if (need.isEmpty()) return
        provider.elevations(need.map { it.second }, nowMs)
            .onSuccess { samples ->
                lastError = null
                need.forEachIndexed { idx, (which, _) ->
                    val s = samples.getOrNull(idx) ?: return@forEachIndexed
                    if (which == 0) _aircraft.value = s else _followPoint.value = s
                }
            }
            .onFailure { lastError = it.message }
    }

    private fun needs(prev: TerrainSample?, p: LatLon, nowMs: Long) =
        prev == null || nowMs - prev.fetchedMs > refreshMs || Geo.distanceM(prev.position, p) > refreshDistanceM
}

enum class ObstacleSourceStatus(val label: String) { NO_SOURCE("No obstacle sensor or validated obstacle dataset integrated") }

/** Integration point for a real obstacle sensor/dataset. The default reports that none exists. */
interface ObstacleMonitor {
    val status: ObstacleSourceStatus
    val obstaclesDetected: Boolean?
}

object NoObstacleMonitor : ObstacleMonitor {
    override val status = ObstacleSourceStatus.NO_SOURCE
    override val obstaclesDetected: Boolean? = null
}

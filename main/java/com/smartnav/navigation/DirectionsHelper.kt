package com.smartnav.navigation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 🆓 Free directions + search using:
 *
 *   - OSRM (Open Source Routing Machine) at router.project-osrm.org
 *     • Free, no key, walking + driving directions
 *   - Photon at photon.komoot.io
 *     • Free, no key, OpenStreetMap-based geocoding/autocomplete
 *
 * Both are public OpenStreetMap-community services. They're rate-limited
 * (~1 request/second), which is fine for our use case.
 */
class DirectionsHelper {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Step(val instruction: String, val distanceText: String, val endLocation: GeoPoint)
    data class Route(val polyline: List<GeoPoint>, val steps: List<Step>, val totalDistance: String)

    data class SearchResult(
        val name: String,
        val description: String,
        val location: GeoPoint
    )

    // ====================================================================
    //                 OSRM ROUTING (free, no API key)
    // ====================================================================

    suspend fun fetchRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        mode: String = "foot"  // "foot" for walking, "car" for driving
    ): Route? = withContext(Dispatchers.IO) {
        try {
            // OSRM URL format:
            //   https://router.project-osrm.org/route/v1/{profile}/{lon1},{lat1};{lon2},{lat2}?...
            val url = buildString {
                append("https://router.project-osrm.org/route/v1/")
                append(mode)
                append("/")
                append("${origin.longitude},${origin.latitude}")
                append(";")
                append("${destination.longitude},${destination.latitude}")
                append("?overview=full&geometries=geojson&steps=true")
            }

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "SmartNavigation/1.0")
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return@withContext null
            parseOsrmRoute(body)
        } catch (e: Exception) {
            android.util.Log.e("DirectionsHelper", "OSRM request failed", e)
            null
        }
    }

    private fun parseOsrmRoute(json: String): Route? {
        val root = JSONObject(json)
        if (root.optString("code") != "Ok") return null

        val routes = root.getJSONArray("routes")
        if (routes.length() == 0) return null
        val route0 = routes.getJSONObject(0)

        // Extract polyline from GeoJSON geometry
        val geometry = route0.getJSONObject("geometry")
        val coords = geometry.getJSONArray("coordinates")
        val polyline = mutableListOf<GeoPoint>()
        for (i in 0 until coords.length()) {
            val c = coords.getJSONArray(i)
            // GeoJSON is [lon, lat] — note the order!
            polyline.add(GeoPoint(c.getDouble(1), c.getDouble(0)))
        }

        // Total distance in meters
        val distMeters = route0.getDouble("distance")
        val totalDistance = formatDistance(distMeters)

        // Steps from the first leg
        val steps = mutableListOf<Step>()
        val legs = route0.getJSONArray("legs")
        if (legs.length() > 0) {
            val stepArr = legs.getJSONObject(0).getJSONArray("steps")
            for (i in 0 until stepArr.length()) {
                val step = stepArr.getJSONObject(i)
                val maneuver = step.getJSONObject("maneuver")
                val location = maneuver.getJSONArray("location")
                val endLoc = GeoPoint(location.getDouble(1), location.getDouble(0))

                val instruction = buildInstruction(step, maneuver)
                val stepDist = formatDistance(step.getDouble("distance"))

                steps.add(Step(instruction, stepDist, endLoc))
            }
        }

        return Route(polyline, steps, totalDistance)
    }

    /** Build a human-readable instruction from an OSRM step. */
    private fun buildInstruction(step: JSONObject, maneuver: JSONObject): String {
        val type = maneuver.optString("type", "")
        val modifier = maneuver.optString("modifier", "")
        val name = step.optString("name", "")

        val direction = when (modifier) {
            "left"        -> "left"
            "right"       -> "right"
            "sharp left"  -> "sharp left"
            "sharp right" -> "sharp right"
            "slight left" -> "slight left"
            "slight right"-> "slight right"
            "straight"    -> "straight"
            "uturn"       -> "make a U-turn"
            else          -> ""
        }

        val road = if (name.isNotBlank()) " onto $name" else ""

        return when (type) {
            "depart"        -> "Head ${if (direction.isNotBlank()) direction else "out"}$road"
            "turn"          -> "Turn $direction$road"
            "new name"      -> "Continue$road"
            "merge"         -> "Merge $direction$road"
            "on ramp"       -> "Take the ramp$road"
            "off ramp"      -> "Take the exit$road"
            "fork"          -> "Keep $direction$road"
            "end of road"   -> "Turn $direction at the end of the road$road"
            "continue"      -> "Continue $direction$road"
            "roundabout",
            "rotary"        -> "Enter the roundabout"
            "exit roundabout",
            "exit rotary"   -> "Exit the roundabout$road"
            "arrive"        -> "You have arrived at your destination"
            else            -> if (direction.isNotBlank()) "Turn $direction$road" else "Continue$road"
        }
    }

    private fun formatDistance(meters: Double): String {
        return if (meters < 1000) "${meters.toInt()} meters"
               else "%.1f km".format(meters / 1000.0)
    }

    // ====================================================================
    //              PHOTON GEOCODING (free, no API key)
    // ====================================================================

    /**
     * Search for places matching a query. Used by the search bar.
     * Photon is the OSM-based search service used by Komoot — completely free.
     */
    suspend fun searchPlaces(
        query: String,
        nearLat: Double? = null,
        nearLon: Double? = null
    ): List<SearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            val url = buildString {
                append("https://photon.komoot.io/api/?q=")
                append(URLEncoder.encode(query, "UTF-8"))
                append("&limit=8")
                if (nearLat != null && nearLon != null) {
                    append("&lat=$nearLat&lon=$nearLon")
                }
            }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "SmartNavigation/1.0")
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return@withContext emptyList()
            parsePhotonResults(body)
        } catch (e: Exception) {
            android.util.Log.e("DirectionsHelper", "Photon request failed", e)
            emptyList()
        }
    }

    private fun parsePhotonResults(json: String): List<SearchResult> {
        val root = JSONObject(json)
        val features = root.getJSONArray("features")
        val results = mutableListOf<SearchResult>()
        for (i in 0 until features.length()) {
            val f = features.getJSONObject(i)
            val geom = f.getJSONObject("geometry")
            val coords = geom.getJSONArray("coordinates")
            val lon = coords.getDouble(0)
            val lat = coords.getDouble(1)

            val props = f.getJSONObject("properties")
            val name = props.optString("name", props.optString("street", "Unknown"))
            val city = props.optString("city", "")
            val country = props.optString("country", "")
            val descParts = listOfNotNull(
                props.optString("street").takeIf { it.isNotBlank() },
                city.takeIf { it.isNotBlank() },
                country.takeIf { it.isNotBlank() }
            )
            val description = descParts.joinToString(", ")

            results.add(SearchResult(name, description, GeoPoint(lat, lon)))
        }
        return results
    }
}

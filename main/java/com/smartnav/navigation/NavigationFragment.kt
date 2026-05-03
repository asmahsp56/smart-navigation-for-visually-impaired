package com.smartnav.navigation

import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.smartnav.databinding.FragmentNavigationBinding
import com.smartnav.tts.VoiceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay

/**
 * 🆓 OpenStreetMap navigation screen.
 *
 *  - osmdroid MapView for tile rendering (free OSM tiles)
 *  - MyLocationNewOverlay for the user dot (no Google Play Services needed)
 *  - DirectionsHelper for OSRM routing + Photon search (both free)
 *  - VoiceManager for turn-by-turn TTS
 *
 * Search flow:
 *   User types in EditText → debounced 400ms → Photon API call →
 *   show suggestions in a dropdown → user taps → route is computed
 */
class NavigationFragment : Fragment() {

    companion object { private const val TAG = "NavigationFragment" }

    private var _binding: FragmentNavigationBinding? = null
    private val binding get() = _binding!!

    private lateinit var directionsHelper: DirectionsHelper
    private var voice: VoiceManager? = null
    private var locationOverlay: MyLocationNewOverlay? = null
    private var routePolyline: Polyline? = null
    private var destinationMarker: Marker? = null

    private var currentRoute: DirectionsHelper.Route? = null
    private var nextStepIndex: Int = 0
    private var lastLocation: GeoPoint? = null
    private var alreadyAnnouncedDistance = false
    private var offRouteCount = 0

    // Search debounce
    private var searchJob: Job? = null
    private var lastSearchResults: List<DirectionsHelper.SearchResult> = emptyList()

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startLocation()
        else voice?.speak("Location permission required for navigation.", flush = true)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNavigationBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        voice = VoiceManager(requireContext())
        directionsHelper = DirectionsHelper()

        // ----- Set up the OSM map -----
        binding.mapView.setTileSource(TileSourceFactory.MAPNIK)
        binding.mapView.setMultiTouchControls(true)
        binding.mapView.controller.setZoom(15.0)
        binding.mapView.minZoomLevel = 5.0
        binding.mapView.maxZoomLevel = 20.0

        // Default view — fall back to Lahore, Pakistan if no location yet
        binding.mapView.controller.setCenter(GeoPoint(31.5204, 74.3587))

        // ----- Search bar wiring -----
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                searchJob?.cancel()
                if (q.length < 3) {
                    binding.searchSuggestions.adapter = null
                    binding.searchSuggestions.visibility = View.GONE
                    return
                }
                // Debounce: wait 400ms before searching
                searchJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(400)
                    runSearch(q)
                }
            }
        })

        binding.searchSuggestions.setOnItemClickListener { _, _, position, _ ->
            val pick = lastSearchResults.getOrNull(position) ?: return@setOnItemClickListener
            binding.searchInput.setText(pick.name)
            binding.searchSuggestions.visibility = View.GONE
            startNavigation(pick.location, pick.name)
        }

        // ----- Permissions / location -----
        if (hasLocationPermission()) startLocation()
        else locationPermissionLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        binding.mapView.onPause()
    }

    private fun hasLocationPermission(): Boolean {
        return androidx.core.content.ContextCompat.checkSelfPermission(
            requireContext(), android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun startLocation() {
        // Built-in osmdroid GPS overlay — no Google Play Services needed
        val provider = GpsMyLocationProvider(requireContext())
        provider.locationUpdateMinTime = 1500L
        provider.locationUpdateMinDistance = 2f

        locationOverlay = MyLocationNewOverlay(provider, binding.mapView).apply {
            enableMyLocation()
            enableFollowLocation()
            runOnFirstFix {
                requireActivity().runOnUiThread {
                    val loc = myLocation
                    if (loc != null) {
                        lastLocation = GeoPoint(loc.latitude, loc.longitude)
                        binding.mapView.controller.setCenter(lastLocation)
                        binding.mapView.controller.setZoom(17.0)
                    }
                }
            }
        }
        binding.mapView.overlays.add(locationOverlay)
        binding.mapView.invalidate()

        // Listen to location updates for route progress checks
        provider.startLocationProvider { location, _ ->
            location?.let {
                val gp = GeoPoint(it.latitude, it.longitude)
                lastLocation = gp
                checkRouteProgress(gp)
            }
        }
    }

    private fun runSearch(query: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val results = directionsHelper.searchPlaces(
                query,
                lastLocation?.latitude,
                lastLocation?.longitude
            )
            lastSearchResults = results
            if (results.isEmpty()) {
                binding.searchSuggestions.visibility = View.GONE
                return@launch
            }
            val labels = results.map {
                if (it.description.isNotBlank()) "${it.name} — ${it.description}" else it.name
            }
            val adapter = ArrayAdapter(
                requireContext(),
                android.R.layout.simple_list_item_1,
                labels
            )
            binding.searchSuggestions.adapter = adapter
            binding.searchSuggestions.visibility = View.VISIBLE
        }
    }

    private fun startNavigation(destination: GeoPoint, name: String) {
        val origin = lastLocation
        if (origin == null) {
            voice?.speak("Waiting for your location, please try again in a moment.", flush = true)
            return
        }
        voice?.speak("Calculating route to $name", flush = true)

        viewLifecycleOwner.lifecycleScope.launch {
            val route = directionsHelper.fetchRoute(origin, destination, mode = "foot")
            if (route == null) {
                voice?.speak("Could not get directions. Check your internet connection.", flush = true)
                return@launch
            }
            currentRoute = route
            nextStepIndex = 0
            alreadyAnnouncedDistance = false
            offRouteCount = 0
            drawRoute(route, destination, name)
            val firstStep = route.steps.firstOrNull()?.instruction ?: ""
            voice?.speak("Route ready. Total distance ${route.totalDistance}. $firstStep", flush = true)
        }
    }

    private fun drawRoute(route: DirectionsHelper.Route, destination: GeoPoint, destName: String) {
        // Remove old overlays (keep location overlay)
        routePolyline?.let { binding.mapView.overlays.remove(it) }
        destinationMarker?.let { binding.mapView.overlays.remove(it) }

        // Add new route polyline
        val poly = Polyline().apply {
            outlinePaint.color = Color.parseColor("#1E88E5")
            outlinePaint.strokeWidth = 12f
            setPoints(route.polyline)
        }
        binding.mapView.overlays.add(poly)
        routePolyline = poly

        // Destination marker
        val marker = Marker(binding.mapView).apply {
            position = destination
            title = destName
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        binding.mapView.overlays.add(marker)
        destinationMarker = marker

        // Zoom to show the full route
        if (route.polyline.isNotEmpty()) {
            binding.mapView.controller.animateTo(route.polyline.first())
            binding.mapView.controller.setZoom(16.5)
        }
        binding.mapView.invalidate()
    }

    private fun checkRouteProgress(current: GeoPoint) {
        val route = currentRoute ?: return
        if (nextStepIndex >= route.steps.size) {
            voice?.speak("You have arrived at your destination.")
            currentRoute = null
            return
        }
        val nextStep = route.steps[nextStepIndex]
        val dist = current.distanceToAsDouble(nextStep.endLocation)

        if (dist < 30) {
            voice?.speak(nextStep.instruction)
            nextStepIndex++
            alreadyAnnouncedDistance = false
        } else if (dist < 100 && !alreadyAnnouncedDistance) {
            voice?.speak("In about ${dist.toInt()} meters, ${nextStep.instruction}")
            alreadyAnnouncedDistance = true
        }

        // Off-route detection — debounced
        val minToRoute = route.polyline.minOf { current.distanceToAsDouble(it) }
        if (minToRoute > 50) {
            offRouteCount++
            if (offRouteCount >= 3) {
                voice?.speak("You appear to be off route. Recalculating.", flush = true)
                val dest = route.polyline.lastOrNull() ?: return
                offRouteCount = 0
                currentRoute = null
                nextStepIndex = 0
                alreadyAnnouncedDistance = false
                startNavigation(dest, "destination")
            }
        } else {
            offRouteCount = 0
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchJob?.cancel()
        locationOverlay?.disableMyLocation()
        binding.mapView.onDetach()
        voice?.shutdown()
        voice = null
        _binding = null
    }
}

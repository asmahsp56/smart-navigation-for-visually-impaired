package com.smartnav.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*

/**
 * Thin wrapper around FusedLocationProviderClient.
 * Pushes location updates to a callback the consumer provides.
 */
class LocationHelper(private val context: Context) {

    private val client: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    private var listener: ((Location) -> Unit)? = null

    private val request = LocationRequest.Builder(
        Priority.PRIORITY_HIGH_ACCURACY, 2_000L  // every 2s
    ).setMinUpdateIntervalMillis(1_000L).build()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { listener?.invoke(it) }
        }
    }

    fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun start(onLocation: (Location) -> Unit) {
        if (!hasPermission()) return
        listener = onLocation
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        client.lastLocation.addOnSuccessListener { it?.let(onLocation) }
    }

    fun stop() {
        client.removeLocationUpdates(callback)
        listener = null
    }
}

package neth.iecal.curbox.utils

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat

/**
 * Keeps the phone's latest known position for location based app groups.
 *
 * The last fix is saved and never cleared, so turning location off or revoking the permission
 * freezes the position instead of escaping a block. Updates run only while [start] is active.
 */
class LocationMonitor(
    private val context: Context,
    private val onLocationChanged: () -> Unit,
) {
    companion object {
        private const val TAG = "LocationMonitor"
        private const val PREFS = "location_monitor"
        private const val KEY_LAT = "lat"
        private const val KEY_LON = "lon"
        private const val KEY_TIME = "time"
        private const val UPDATE_INTERVAL_MS = 60_000L
        private const val MIN_DISTANCE_METERS = 25f

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager?

    @Volatile var latitude: Double? = null
        private set
    @Volatile var longitude: Double? = null
        private set
    private var fixTimeMs = 0L
    private var isRunning = false

    private val listener = LocationListenerCompat { location -> accept(location) }

    init {
        if (prefs.contains(KEY_LAT)) {
            latitude = Double.fromBits(prefs.getLong(KEY_LAT, 0L))
            longitude = Double.fromBits(prefs.getLong(KEY_LON, 0L))
            fixTimeMs = prefs.getLong(KEY_TIME, 0L)
        }
    }

    /** Starts updates when needed. Safe to call again, for example after a permission grant. */
    @SuppressLint("MissingPermission")
    fun start() {
        val manager = locationManager ?: return
        if (!hasPermission(context)) {
            Log.w(TAG, "No location permission, keeping the last known position")
            return
        }
        if (isRunning) return
        val request = LocationRequestCompat.Builder(UPDATE_INTERVAL_MS)
            .setMinUpdateDistanceMeters(MIN_DISTANCE_METERS)
            .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
            .build()
        try {
            for (provider in providers(manager)) {
                manager.getLastKnownLocation(provider)?.let(::accept)
                LocationManagerCompat.requestLocationUpdates(
                    manager, provider, request, listener, Looper.getMainLooper()
                )
            }
            isRunning = true
        } catch (e: SecurityException) {
            Log.w(TAG, "Location permission was revoked", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Location provider unavailable", e)
        }
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        locationManager?.let { LocationManagerCompat.removeUpdates(it, listener) }
    }

    private fun providers(manager: LocationManager): List<String> {
        val all = manager.allProviders
        // The fused provider already blends GPS and network, so it is enough on its own.
        val primary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            LocationManager.FUSED_PROVIDER in all
        ) {
            listOf(LocationManager.FUSED_PROVIDER)
        } else {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in all }
        }
        return primary + listOf(LocationManager.PASSIVE_PROVIDER).filter { it in all }
    }

    private fun accept(location: Location) {
        if (location.time < fixTimeMs) return
        val changed = location.latitude != latitude || location.longitude != longitude
        latitude = location.latitude
        longitude = location.longitude
        fixTimeMs = location.time
        prefs.edit {
            putLong(KEY_LAT, location.latitude.toRawBits())
            putLong(KEY_LON, location.longitude.toRawBits())
            putLong(KEY_TIME, location.time)
        }
        if (changed) onLocationChanged()
    }
}

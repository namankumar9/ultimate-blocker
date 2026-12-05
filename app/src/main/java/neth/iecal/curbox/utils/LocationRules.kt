package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.LocationBlockMode
import neth.iecal.curbox.data.models.SavedPlace
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val EARTH_RADIUS_METERS = 6_371_000.0

/** Great circle distance in meters. Plain math so it also runs in JVM unit tests. */
fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

fun SavedPlace.contains(latitude: Double, longitude: Double): Boolean =
    distanceMeters(this.latitude, this.longitude, latitude, longitude) <= radiusMeters

/**
 * Whether the group may block at this position. A config that is not in effect never holds a
 * group back. An unknown position counts as being at none of the places.
 */
fun AppGroupLocationConfig.allowsBlockingAt(latitude: Double?, longitude: Double?): Boolean {
    if (!isInEffect) return true
    val atAnyPlace = latitude != null && longitude != null &&
        places.any { it.contains(latitude, longitude) }
    return when (mode) {
        LocationBlockMode.Inside -> atAnyPlace
        LocationBlockMode.Outside -> !atAnyPlace
    }
}

/**
 * Parses "lat, long" as copied from most map apps, for example "48.8584, 2.2945".
 * Returns null when the text is not a valid coordinate pair.
 */
fun parseCoordinates(text: String): Pair<Double, Double>? {
    val parts = text.trim().removePrefix("(").removeSuffix(")")
        .split(',', ' ', ';').filter { it.isNotBlank() }
    if (parts.size != 2) return null
    val lat = parts[0].toDoubleOrNull() ?: return null
    val lon = parts[1].toDoubleOrNull() ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return lat to lon
}
